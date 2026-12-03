package ratdesk.protocol

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import java.util.zip.Inflater
import kotlin.concurrent.withLock

/**
 * 远程桌面会话：desktop_begin 拿令牌 → input（上行键鼠）+ stream（下行帧）。
 *
 * 帧格式（PROTO_VER=2，与 PC 端 _apply_frame 一一对应）：
 *   帧头包: 0x02 | u16 sw | u16 sh | u8 flags | u8 scale | u16 nrect
 *           | nrect × (u16 x,y,w,h) | u32 nchunk | u32 raw_total
 *   随后 nchunk 个包：u32 comp_len | u32 raw_len | 数据（comp_len==raw_len 为未压缩）
 *   raw 为各 rect 紧凑行主序 BGRX 数据，依次写回整幅缓冲。
 *
 * 鼠标坐标一律用"帧空间"（0..sw-1 / 0..sh-1）——服务端会乘 cur_scale
 * 还原成物理坐标（实测验证：帧空间(400,300) → 物理(800,600)，scale=2）。
 */
class DesktopSession(
    private val client: RatClient,
    quality: String = "auto",
    clipSync: Boolean = true,
    private val listener: Listener? = null,
    viewW: Int = 0,
    /** 可选原生 JPEG 解码回调（Android 侧传入 BitmapFactory NEON 硬件解码）：把单矩形 JPEG 直接写入 dstPixels。 */
    private val jpegDecoder: ((jpg: ByteArray, len: Int, dstPixels: IntArray, sw: Int, x: Int, y: Int, rw: Int, rh: Int) -> Boolean)? = null,
) {
    interface Listener {
        fun onFrame(s: DesktopSession) {}
        fun onPaused(s: DesktopSession, reason: String, msg: String) {}
        fun onResumed(s: DesktopSession) {}
        fun onCursor(s: DesktopSession, shape: String) {}
        fun onCursorState(s: DesktopSession, shape: String, x: Int, y: Int, visible: Boolean) {}
        fun onGamepadStatus(s: DesktopSession, slot: Int, ok: Boolean, backend: String, msg: String) {}
        fun onRumble(s: DesktopSession, slot: Int, largeMotor: Int, smallMotor: Int) {}
        fun onClip(s: DesktopSession, text: String) {}
        fun onEnded(s: DesktopSession, msg: String) {}
        fun onError(s: DesktopSession, err: String) {}
    }

    class Monitor(val x: Int, val y: Int, val w: Int, val h: Int, val primary: Boolean) {
        override fun toString(): String = "${w}x${h}@($x,$y)" + if (primary) " 主" else ""
    }

    val token: String
    val quality: String
    val monitors: List<Monitor>

    // ---- 帧状态（reader 线程写，UI 线程持 frameLock 读） ----
    private val frameLock = ReentrantLock()
    /** ARGB_8888 像素（每帧把 BGRX 转成 ARGB，直接喂 Bitmap）。 */
    var pixels: IntArray = IntArray(0)
        private set
    var w = 0
        private set
    var h = 0
        private set
    var scale = 1
        private set
    val gen = AtomicInteger(0)
    @Volatile var frames = 0L
        private set
    @Volatile var bytesIn = 0L
        private set
    @Volatile var paused: Pair<String, String>? = null
    @Volatile var cursorShape = "arrow"
        private set
    @Volatile var cursorX = -1
        private set
    @Volatile var cursorY = -1
        private set
    @Volatile var cursorVisible = true
        private set
    @Volatile var closed = false
        private set
    @Volatile var err: String? = null
        private set
    @Volatile var rttMs: Double? = null
        private set
    @Volatile var jitterMs = 0.0
        private set
    @Volatile var rttFail = 0
        private set
    private var selfClose = false
    private val useAck: Boolean
    private var recvSeq = 0L

    // 脏区外接框（frameLock 保护）：渲染线程按需只上传变化区域到 Bitmap
    private var dirtyValid = false
    private var dirtyX0 = 0
    private var dirtyY0 = 0
    private var dirtyX1 = 0
    private var dirtyY1 = 0

    // 复用解压缓冲与原生 Inflater（避免每帧分配数 MB 数组及每块新建 JNI Inflater）
    private var rawBuf = ByteArray(0)
    private val inflater = Inflater()

    private val input: RatClient.DataConn
    private val stream: RatClient.DataConn
    private val reader: Thread
    private val pinger: Thread
    private val json = Json { ignoreUnknownKeys = true }

    // ---- 输入发送：所有上行键鼠与帧 ACK 经专用线程合并写出（主线程禁止网络 IO）----
    private sealed class OutItem {
        class AbsMove(var x: Int, var y: Int) : OutItem()
        class RelMove(var dx: Int, var dy: Int) : OutItem()
        class PadState(
            val id: Int, var buttons: Int, var lt: Int, var rt: Int,
            var lx: Int, var ly: Int, var rx: Int, var ry: Int,
        ) : OutItem()
        class Raw(val json: JsonObject) : OutItem()
    }
    private val qLock = ReentrantLock()
    private val qCond = qLock.newCondition()
    private val outQueue = ArrayDeque<OutItem>()
    /** 待回传的最新帧序号（0 = 无），与 outQueue 同一把锁保护，合并后只发一次。 */
    private var pendingAckSeq = 0L
    private val sender: Thread

    init {
        // 把控制端屏幕宽度告诉服务端，并协商 ACK 流控与原生 JPEG 混合编码
        val wantJpeg = jpegDecoder != null
        val r = if (viewW > 0) client.call("desktop_begin", "quality" to quality, "view_w" to viewW, "ack" to true, "jpeg" to wantJpeg)
               else client.call("desktop_begin", "quality" to quality, "ack" to true, "jpeg" to wantJpeg)
        val tok = r["token"].toString().trim('"')
        if (tok.isEmpty()) throw RemoteError("desktop_begin 未返回 token")
        token = tok
        this.quality = r["quality"]?.toString()?.trim('"') ?: quality
        useAck = r["ack"]?.toString() == "true"
        val monArr = (r["monitors"] as? kotlinx.serialization.json.JsonArray) ?: kotlinx.serialization.json.JsonArray(emptyList())
        monitors = monArr.mapNotNull { m ->
            (m as? JsonObject) ?: return@mapNotNull null
            fun i(k: String) = m[k]?.toString()?.trim('"')?.toIntOrNull() ?: 0
            Monitor(i("x"), i("y"), i("w"), i("h"), m["primary"].toString() == "true")
        }
        input = client.openDataConn(lowLatency = true)
        input.sendJson(buildJsonObject {
            put("token", token); put("mode", "desktop_input")
        })
        stream = client.openDataConn(lowLatency = true)
        stream.sendJson(buildJsonObject {
            put("token", token); put("mode", "desktop_stream")
        })
        // 输入发送线程：所有上行键鼠事件与帧 ACK 都经它合并写出
        sender = Thread({ senderLoop() }, "ratdesk-input").also {
            it.isDaemon = true
            it.start()
        }
        setClipSync(clipSync)
        reader = Thread({
            try {
                readLoop()
            } catch (e: Exception) {
                if (!selfClose) {
                    err = e.message ?: e.javaClass.simpleName
                    listener?.onError(this, err ?: "?")
                }
            } finally {
                closed = true
                try { inflater.end() } catch (_: Exception) {}
            }
        }, "ratdesk-stream")
        reader.isDaemon = true
        reader.start()
        pinger = Thread({ pingLoop() }, "ratdesk-ping").also {
            it.isDaemon = true
            it.start()
        }
    }

    // ============================ 输入（上行） ============================
    //
    // 关键：Android 禁止在主线程做网络 IO（NetworkOnMainThreadException）。
    // 输入事件来自 UI 线程的触摸/外设回调，所以这里只入队，
    // 由专用发送线程串行写 socket —— 既合规又严格保序。
    // 队尾连续的 mm 覆盖为最新位置，连续的 mr 累加位移（不丢外接鼠标行程），
    // 一旦有按键/滚轮入队就自然切分，保证“先移动到位再点击”。

    /** UI 线程调用：投递一个普通输入事件（按键/滚轮/控制）。 */
    private fun enqueue(obj: JsonObject) {
        if (closed) return
        qLock.withLock {
            outQueue.addLast(OutItem.Raw(obj))
            qCond.signalAll()
        }
    }

    /** 帧已消费：只保留最新确认序号，由发送线程并进下一次批量写出。 */
    private fun enqueueAck(seq: Long) {
        if (closed) return
        qLock.withLock {
            pendingAckSeq = seq
            qCond.signalAll()
        }
    }

    private fun senderLoop() {
        val batch = ArrayList<JsonObject>(8)
        while (!closed) {
            val items: List<OutItem> = qLock.withLock {
                while (outQueue.isEmpty() && pendingAckSeq == 0L && !closed) {
                    try {
                        qCond.await()
                    } catch (_: InterruptedException) {
                        return
                    }
                }
                if (closed) return
                val drained = ArrayList<OutItem>(outQueue.size)
                while (outQueue.isNotEmpty()) drained.add(outQueue.removeFirst())
                drained
            }
            batch.clear()
            for (item in items) {
                when (item) {
                    is OutItem.AbsMove -> batch.add(buildJsonObject {
                        put("op", "mm"); put("x", item.x); put("y", item.y)
                    })
                    is OutItem.RelMove -> {
                        if (item.dx == 0 && item.dy == 0) continue
                        batch.add(buildJsonObject {
                            put("op", "mr"); put("dx", item.dx); put("dy", item.dy)
                        })
                    }
                    is OutItem.PadState -> batch.add(buildJsonObject {
                        put("op", "pad"); put("id", item.id); put("b", item.buttons)
                        put("lt", item.lt); put("rt", item.rt)
                        put("lx", item.lx); put("ly", item.ly)
                        put("rx", item.rx); put("ry", item.ry)
                    })
                    is OutItem.Raw -> batch.add(item.json)
                }
            }
            val ack = qLock.withLock {
                val a = pendingAckSeq
                pendingAckSeq = 0L
                a
            }
            if (ack > 0L) batch.add(buildJsonObject { put("op", "ack"); put("seq", ack) })
            if (batch.isEmpty()) continue
            try {
                // 一次 TLS 写入把本批事件（mm/mr + 按键 + ACK）全部发出：
                // 省去每条消息的 TLS 记录头与 TCP 分段，轻点 = 1 个包而不是 3~6 个
                input.sendJsonBatch(batch)
            } catch (e: Exception) {
                System.err.println("RatDeskIn: send FAILED: $e")
            }
        }
    }

    private fun writeSocket(obj: JsonObject) {
        try {
            input.sendJson(obj)
            val op = obj["op"]?.toString()?.trim('"')
            if (op != "mm" && op != "mr" && op != "pad") {
                System.err.println("RatDeskIn: sent: $obj")
            }
        } catch (e: Exception) {
            System.err.println("RatDeskIn: send FAILED: $obj -> $e")
        }
    }

    /** 每秒测一次控制通道 RTT，供右上角延迟与网络质量 HUD 使用。 */
    private fun pingLoop() {
        var prev: Double? = null
        while (!closed) {
            val ms = client.pingMs()
            if (ms != null) {
                rttFail = 0
                if (prev != null) {
                    jitterMs = jitterMs * 0.6 + kotlin.math.abs(ms - prev) * 0.4
                }
                prev = ms
                rttMs = ms
            } else {
                rttFail++
            }
            try {
                Thread.sleep(1000)
            } catch (_: InterruptedException) {
                break
            }
        }
    }

    /** 鼠标绝对移动（帧空间坐标）。 */
    fun mouseMove(x: Int, y: Int) {
        if (closed) return
        qLock.withLock {
            val tail = outQueue.lastOrNull()
            if (tail is OutItem.AbsMove) {
                tail.x = x; tail.y = y
            } else {
                outQueue.addLast(OutItem.AbsMove(x, y))
            }
            qCond.signalAll()
        }
    }

    /** 鼠标相对移动（外接鼠标指针捕获 / 游戏视角）。 */
    fun mouseMoveRel(dx: Int, dy: Int) {
        if (closed || (dx == 0 && dy == 0)) return
        qLock.withLock {
            val tail = outQueue.lastOrNull()
            if (tail is OutItem.RelMove) {
                tail.dx += dx; tail.dy += dy
            } else {
                outQueue.addLast(OutItem.RelMove(dx, dy))
            }
            qCond.signalAll()
        }
    }

    /** btn: 1=左 2=右 3=中 4=X1(后退) 5=X2(前进)。 */
    fun mouseDown(btn: Int) = enqueue(buildJsonObject {
        put("op", "md"); put("btn", btn)
    })

    fun mouseUp(btn: Int) = enqueue(buildJsonObject {
        put("op", "mu"); put("btn", btn)
    })

    /** 垂直滚轮，d>0 向上。 */
    fun wheel(d: Int) = enqueue(buildJsonObject {
        put("op", "wh"); put("d", d)
    })

    fun wheelH(d: Int) = enqueue(buildJsonObject {
        put("op", "whh"); put("d", d)
    })

    fun keyDown(vk: Int) = enqueue(buildJsonObject {
        put("op", "kd"); put("vk", vk)
    })

    fun keyUp(vk: Int) = enqueue(buildJsonObject {
        put("op", "ku"); put("vk", vk)
    })

    /** 接入虚拟 Xbox 360 手柄（slot: 0..3）。 */
    fun gamepadAdd(id: Int, name: String = "") = enqueue(buildJsonObject {
        put("op", "pad_add"); put("id", id); put("name", name)
    })

    /** 拔出虚拟 Xbox 360 手柄。 */
    fun gamepadRemove(id: Int) = enqueue(buildJsonObject {
        put("op", "pad_del"); put("id", id)
    })

    /**
     * 发送 Xbox 360 手柄状态快照：
     * - buttons: XUSB 位掩码；lt/rt: 0..255；lx/ly/rx/ry: -32768..32767（ly/ry 向上为正）。
     * - 仅在队尾同槽位且按键位掩码未变时覆盖摇杆/扳机，防止快速连点被吞。
     */
    fun gamepadState(
        id: Int, buttons: Int, lt: Int, rt: Int, lx: Int, ly: Int, rx: Int, ry: Int
    ) {
        if (closed) return
        qLock.withLock {
            val tail = outQueue.lastOrNull()
            if (tail is OutItem.PadState && tail.id == id && tail.buttons == buttons) {
                tail.lt = lt; tail.rt = rt
                tail.lx = lx; tail.ly = ly
                tail.rx = rx; tail.ry = ry
            } else {
                outQueue.addLast(OutItem.PadState(id, buttons, lt, rt, lx, ly, rx, ry))
            }
            qCond.signalAll()
        }
    }

    fun setQuality(q: String) = enqueue(buildJsonObject {
        put("op", "quality"); put("q", q)
    })

    fun resync() = enqueue(buildJsonObject { put("op", "resync") })

    fun setMonitor(i: Int) = enqueue(buildJsonObject {
        put("op", "mon"); put("i", i)
    })

    fun releaseAll() = enqueue(buildJsonObject { put("op", "release") })

    fun setViewOnly(ro: Boolean) = enqueue(buildJsonObject {
        put("op", "view"); put("ro", ro)
    })

    fun setClipSync(on: Boolean) = enqueue(buildJsonObject {
        put("op", "clipsync"); put("on", on)
    })

    /** 会话建立后调用一次：按顺序发送初始控制消息。 */
    private fun startSender(initial: List<JsonObject>) {
        for (o in initial) enqueue(o)
    }

    // ============================ 帧接收（下行） ============================

    private fun readLoop() {
        while (true) {
            val pkt = stream.readPacket()
            if (pkt.isEmpty()) continue
            when (pkt[0].toInt() and 0xFF) {
                '{'.code -> handleJson(pkt)
                0x02 -> applyFrame(pkt)
                else -> throw IllegalStateException("未知的画面消息类型 0x%02x".format(pkt[0].toInt() and 0xFF))
            }
        }
    }

    private fun handleJson(pkt: ByteArray) {
        val m = json.parseToJsonElement(pkt.toString(Charsets.UTF_8)) as? JsonObject ?: return
        fun s(k: String) = m[k]?.toString()?.trim('"') ?: ""
        when (s("op")) {
            "cursor" -> {
                cursorShape = s("shape").ifEmpty { "arrow" }
                val cx = m["x"]?.toString()?.trim('"')?.toIntOrNull()
                val cy = m["y"]?.toString()?.trim('"')?.toIntOrNull()
                val cvis = m["vis"]?.toString()?.trim('"')?.let { it == "true" } ?: true
                if (cx != null && cy != null) {
                    cursorX = cx
                    cursorY = cy
                    cursorVisible = cvis
                    listener?.onCursorState(this, cursorShape, cx, cy, cvis)
                }
                listener?.onCursor(this, cursorShape)
            }
            "clip" -> listener?.onClip(this, s("text"))
            "pad_status" -> {
                val id = m["id"]?.toString()?.trim('"')?.toIntOrNull() ?: 0
                val ok = m["ok"]?.toString()?.trim('"') == "true"
                listener?.onGamepadStatus(this, id, ok, s("backend"), s("msg"))
            }
            "rumble" -> {
                val id = m["id"]?.toString()?.trim('"')?.toIntOrNull() ?: 0
                val lm = m["lm"]?.toString()?.trim('"')?.toIntOrNull() ?: 0
                val sm = m["sm"]?.toString()?.trim('"')?.toIntOrNull() ?: 0
                listener?.onRumble(this, id, lm, sm)
            }
            "paused" -> {
                paused = Pair(s("reason").ifEmpty { "paused" }, s("msg"))
                listener?.onPaused(this, paused!!.first, paused!!.second)
            }
            "resumed" -> {
                paused = null
                listener?.onResumed(this)
            }
            "stream_end" -> {
                err = s("msg").ifEmpty { "被控端已结束画面流" }
                closed = true
                listener?.onEnded(this, err ?: "?")
                return
            }
        }
    }

    private fun applyFrame(head: ByteArray) {
        val tDecStart = System.nanoTime()
        val sw = Wire.u16(head, 1)
        val sh = Wire.u16(head, 3)
        val flags = head[5].toInt() and 0xFF
        val nrect = Wire.u16(head, 7)
        if (sw <= 0 || sh <= 0 || sw * sh > 64 * 1024 * 1024) throw IllegalStateException("帧尺寸异常 ${sw}x$sh")
        var p = 9 + nrect * 8
        val nch = Wire.u32(head, p).toInt()
        val rawTotal = Wire.u32(head, p + 4).toInt()
        p += 8
        if (nch > 65536 || rawTotal > 512 shl 20) throw IllegalStateException("帧头异常")

        // 复用解压缓冲与单个 Inflater：避免每帧分配数 MB ByteArray 及反复建/毁 JNI 对象
        if (rawBuf.size < rawTotal) rawBuf = ByteArray(rawTotal)
        val raw = rawBuf
        var rawOff = 0
        var wire = head.size
        repeat(nch) {
            val blk = stream.readPacket()
            wire += blk.size + 4
            if (blk.size < 8) throw IllegalStateException("数据块过短")
            val compLen = Wire.u32(blk, 0).toInt()
            val rawLen = Wire.u32(blk, 4).toInt()
            if (compLen + 8 != blk.size) throw IllegalStateException("数据块长度不符")
            if (compLen == rawLen) {
                System.arraycopy(blk, 8, raw, rawOff, rawLen)
                rawOff += rawLen
            } else {
                inflater.reset()
                inflater.setInput(blk, 8, compLen)
                var got = 0
                while (got < rawLen && !inflater.finished()) {
                    val n = inflater.inflate(raw, rawOff + got, rawLen - got)
                    if (n == 0) {
                        if (inflater.needsInput() || inflater.needsDictionary()) break
                    }
                    got += n
                }
                if (got != rawLen) throw IllegalStateException("解压长度不符 $got != $rawLen")
                rawOff += rawLen
            }
        }
        if (rawOff != rawTotal) throw IllegalStateException("块总量不符 $rawOff != $rawTotal")

        val isJpeg = (flags and 2) != 0
        frameLock.withLock {
            val resized = pixels.size != sw * sh
            if (resized) {
                w = sw
                h = sh
                pixels = IntArray(sw * sh)
                scale = head[6].toInt() and 0xFF
                dirtyValid = true
                dirtyX0 = 0; dirtyY0 = 0; dirtyX1 = sw; dirtyY1 = sh
            }
            if (isJpeg && nrect > 0) {
                val x = Wire.u16(head, 9)
                val y = Wire.u16(head, 11)
                val rw = Wire.u16(head, 13)
                val rh = Wire.u16(head, 15)
                val dec = jpegDecoder ?: throw IllegalStateException("收到 JPEG 帧但未提供解码器")
                if (!dec(raw, rawTotal, pixels, sw, x, y, rw, rh)) {
                    throw IllegalStateException("JPEG 解码失败 ${rw}x$rh")
                }
                if (!dirtyValid) {
                    dirtyValid = true
                    dirtyX0 = x; dirtyY0 = y; dirtyX1 = x + rw; dirtyY1 = y + rh
                } else {
                    if (x < dirtyX0) dirtyX0 = x
                    if (y < dirtyY0) dirtyY0 = y
                    if (x + rw > dirtyX1) dirtyX1 = x + rw
                    if (y + rh > dirtyY1) dirtyY1 = y + rh
                }
            } else {
                // BGRX 字节流 → ARGB int 数组（按行批量读取 IntBuffer，比逐像素 get(pos) 快 3~4 倍）。
                val rawInts = java.nio.ByteBuffer.wrap(raw, 0, rawTotal)
                    .order(java.nio.ByteOrder.LITTLE_ENDIAN).asIntBuffer()
                for (r in 0 until nrect) {
                    val x = Wire.u16(head, 9 + r * 8)
                    val y = Wire.u16(head, 11 + r * 8)
                    val rw = Wire.u16(head, 13 + r * 8)
                    val rh = Wire.u16(head, 15 + r * 8)
                    if (!dirtyValid) {
                        dirtyValid = true
                        dirtyX0 = x; dirtyY0 = y; dirtyX1 = x + rw; dirtyY1 = y + rh
                    } else {
                        if (x < dirtyX0) dirtyX0 = x
                        if (y < dirtyY0) dirtyY0 = y
                        if (x + rw > dirtyX1) dirtyX1 = x + rw
                        if (y + rh > dirtyY1) dirtyY1 = y + rh
                    }
                    for (i in 0 until rh) {
                        val dst = (y + i) * sw + x
                        rawInts.get(pixels, dst, rw)
                        val end = dst + rw
                        var k = dst
                        while (k < end) {
                            pixels[k] = pixels[k] or 0xFF000000.toInt()
                            k++
                        }
                    }
                }
            }
            frames++
            bytesIn += wire
            lastDecodeMs = (System.nanoTime() - tDecStart) / 1_000_000.0
            val now = System.currentTimeMillis()
            if (now - lastPerfLog > 5000) {
                lastPerfLog = now
                System.err.println(String.format(java.util.Locale.US,
                    "RatDeskPerf: %dx%d scale=%d %s dec=%.1fms rtt=%s wire=%dKB/frame",
                    w, h, scale, if (isJpeg) "JPEG" else "ZLIB", lastDecodeMs,
                    rttMs?.let { "%.0fms".format(it) } ?: "--", wire / 1024))
            }
        }
        if (useAck) {
            recvSeq++
            enqueueAck(recvSeq)
        }
        gen.incrementAndGet()
        listener?.onFrame(this)
    }

    /** 最近一帧的解码耗时（含解压 + 转换），ms。给 UI 看性能用。 */
    @Volatile var lastDecodeMs = 0.0
        private set
    private var lastPerfLog = 0L

    /** UI 侧取走当前帧（浅拷贝引用 + 尺寸），在 frameLock 内完成一致性快照。 */
    fun snapshot(): Snapshot {
        frameLock.withLock {
            return Snapshot(pixels, w, h, scale, gen.get())
        }
    }

    /** 在帧锁内执行一段读取像素的代码（渲染线程拷贝 Bitmap 时用，避免撕裂帧）。 */
    fun <T> withFrameLock(block: () -> T): T = frameLock.withLock { block() }

    /** 在帧锁内读取自上次渲染以来的脏区（或整帧），并清零脏区标记。 */
    fun consumeDirtyPixels(
        forceFull: Boolean,
        block: (pixels: IntArray, w: Int, h: Int, x0: Int, y0: Int, rw: Int, rh: Int) -> Unit,
    ) {
        frameLock.withLock {
            if (w <= 0 || h <= 0 || pixels.size < w * h) return
            if (forceFull) {
                dirtyValid = false
                block(pixels, w, h, 0, 0, w, h)
                return
            }
            if (!dirtyValid) return
            val x0 = dirtyX0.coerceIn(0, w - 1)
            val y0 = dirtyY0.coerceIn(0, h - 1)
            val x1 = dirtyX1.coerceIn(x0 + 1, w)
            val y1 = dirtyY1.coerceIn(y0 + 1, h)
            dirtyValid = false
            block(pixels, w, h, x0, y0, x1 - x0, y1 - y0)
        }
    }

    class Snapshot(val pixels: IntArray, val w: Int, val h: Int, val scale: Int, val gen: Int)

    fun close() {
        if (closed) return
        selfClose = true
        // 先把 bye 直接写出（此时还在调用线程，不能走队列：closed 一置位队列就不再接收）
        try { input.sendJson(buildJsonObject { put("op", "bye") }) } catch (_: Exception) {}
        closed = true
        qLock.withLock { qCond.signalAll() }
        sender.interrupt()
        pinger.interrupt()
        try { stream.close() } catch (_: Exception) {}
        try { input.close() } catch (_: Exception) {}
    }
}
