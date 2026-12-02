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
) {
    interface Listener {
        fun onFrame(s: DesktopSession) {}
        fun onPaused(s: DesktopSession, reason: String, msg: String) {}
        fun onResumed(s: DesktopSession) {}
        fun onCursor(s: DesktopSession, shape: String) {}
        fun onCursorState(s: DesktopSession, shape: String, x: Int, y: Int, visible: Boolean) {}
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
    private var selfClose = false

    private val input: RatClient.DataConn
    private val stream: RatClient.DataConn
    private val reader: Thread
    private val json = Json { ignoreUnknownKeys = true }

    // ---- 输入发送：所有上行键鼠事件经专用线程写出（主线程禁止网络 IO）----
    private sealed class OutItem {
        class AbsMove(var x: Int, var y: Int) : OutItem()
        class RelMove(var dx: Int, var dy: Int) : OutItem()
        class Raw(val json: JsonObject) : OutItem()
    }
    private val qLock = ReentrantLock()
    private val qCond = qLock.newCondition()
    private val outQueue = ArrayDeque<OutItem>()
    private val sender: Thread

    init {
        // 把控制端屏幕宽度告诉服务端：它据此不要发超过屏幕分辨率的帧（手机上省一半解码）
        val r = if (viewW > 0) client.call("desktop_begin", "quality" to quality, "view_w" to viewW)
               else client.call("desktop_begin", "quality" to quality)
        val tok = r["token"].toString().trim('"')
        if (tok.isEmpty()) throw RemoteError("desktop_begin 未返回 token")
        token = tok
        this.quality = r["quality"]?.toString()?.trim('"') ?: quality
        val monArr = (r["monitors"] as? kotlinx.serialization.json.JsonArray) ?: kotlinx.serialization.json.JsonArray(emptyList())
        monitors = monArr.mapNotNull { m ->
            (m as? JsonObject) ?: return@mapNotNull null
            fun i(k: String) = m[k]?.toString()?.trim('"')?.toIntOrNull() ?: 0
            Monitor(i("x"), i("y"), i("w"), i("h"), m["primary"].toString() == "true")
        }
        input = client.openDataConn()
        input.sendJson(buildJsonObject {
            put("token", token); put("mode", "desktop_input")
        })
        stream = client.openDataConn()
        stream.sendJson(buildJsonObject {
            put("token", token); put("mode", "desktop_stream")
        })
        // 输入发送线程：所有上行键鼠事件都经它写出（主线程禁止网络 IO）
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
            }
        }, "ratdesk-stream")
        reader.isDaemon = true
        reader.start()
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

    private fun senderLoop() {
        while (!closed) {
            val item: OutItem = qLock.withLock {
                while (outQueue.isEmpty() && !closed) {
                    try {
                        qCond.await()
                    } catch (_: InterruptedException) {
                        return
                    }
                }
                if (closed || outQueue.isEmpty()) return
                outQueue.removeFirst()
            }
            val obj = when (item) {
                is OutItem.AbsMove -> buildJsonObject {
                    put("op", "mm"); put("x", item.x); put("y", item.y)
                }
                is OutItem.RelMove -> {
                    if (item.dx == 0 && item.dy == 0) continue
                    buildJsonObject {
                        put("op", "mr"); put("dx", item.dx); put("dy", item.dy)
                    }
                }
                is OutItem.Raw -> item.json
            }
            writeSocket(obj)
        }
    }

    private fun writeSocket(obj: JsonObject) {
        try {
            input.sendJson(obj)
            val op = obj["op"]?.toString()?.trim('"')
            if (op != "mm" && op != "mr") {
                System.err.println("RatDeskIn: sent: $obj")
            }
        } catch (e: Exception) {
            System.err.println("RatDeskIn: send FAILED: $obj -> $e")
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

        // 收齐并解压所有块（手机端单线程解压即可：720p 全帧 ~3ms）
        val raw = ByteArray(rawTotal)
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
                val inf = Inflater()
                inf.setInput(blk, 8, compLen)
                val n = inf.inflate(raw, rawOff, rawLen)
                inf.end()
                if (n != rawLen) throw IllegalStateException("解压长度不符 $n != $rawLen")
                rawOff += rawLen
            }
        }
        if (rawOff != rawTotal) throw IllegalStateException("块总量不符 $rawOff != $rawTotal")

        frameLock.withLock {
            if (pixels.size != sw * sh) {
                w = sw
                h = sh
                pixels = IntArray(sw * sh)
                scale = head[6].toInt() and 0xFF
            }
            // BGRX 字节流 → ARGB int 数组。
            // 小端读出的 int 是 0xXXRRGGBB（byte0=B 在最低位）；ARGB 要 0xAARRGGBB，
            // 所以只需把高 8 位换成 0xFF。用 IntBuffer 批量读，省掉逐字节的 4 次 get + 拼装。
            val rawInts = java.nio.ByteBuffer.wrap(raw)
                .order(java.nio.ByteOrder.LITTLE_ENDIAN).asIntBuffer()
            var pos = 0                                  // 像素索引（raw 内）
            for (r in 0 until nrect) {
                val x = Wire.u16(head, 9 + r * 8)
                val y = Wire.u16(head, 11 + r * 8)
                val rw = Wire.u16(head, 13 + r * 8)
                val rh = Wire.u16(head, 15 + r * 8)
                for (i in 0 until rh) {
                    var dst = (y + i) * sw + x
                    for (c in 0 until rw) {
                        pixels[dst] = (rawInts.get(pos) and 0x00FFFFFF) or 0xFF000000.toInt()
                        dst++
                        pos++
                    }
                }
            }
            frames++
            bytesIn += wire
            lastDecodeMs = (System.nanoTime() - tDecStart) / 1_000_000.0
            val now = System.currentTimeMillis()
            if (now - lastPerfLog > 2000) {
                lastPerfLog = now
                System.err.println(String.format(java.util.Locale.US,
                    "RatDeskPerf: %dx%d scale=%d dec=%.1fms wire=%dKB/frame",
                    w, h, scale, lastDecodeMs, wire / 1024))
            }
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

    class Snapshot(val pixels: IntArray, val w: Int, val h: Int, val scale: Int, val gen: Int)

    fun close() {
        if (closed) return
        selfClose = true
        // 先把 bye 直接写出（此时还在调用线程，不能走队列：closed 一置位队列就不再接收）
        try { input.sendJson(buildJsonObject { put("op", "bye") }) } catch (_: Exception) {}
        closed = true
        qLock.withLock { qCond.signalAll() }
        sender.interrupt()
        try { stream.close() } catch (_: Exception) {}
        try { input.close() } catch (_: Exception) {}
    }
}
