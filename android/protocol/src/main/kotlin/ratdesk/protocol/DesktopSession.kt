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
) {
    interface Listener {
        fun onFrame(s: DesktopSession) {}
        fun onPaused(s: DesktopSession, reason: String, msg: String) {}
        fun onResumed(s: DesktopSession) {}
        fun onCursor(s: DesktopSession, shape: String) {}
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
    @Volatile var closed = false
        private set
    @Volatile var err: String? = null
        private set
    private var selfClose = false

    private val input: RatClient.DataConn
    private val stream: RatClient.DataConn
    private val reader: Thread
    private val json = Json { ignoreUnknownKeys = true }

    init {
        val r = client.call("desktop_begin", "quality" to quality)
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

    /** 鼠标移动（帧空间坐标）。 */
    fun mouseMove(x: Int, y: Int) = sendOp(buildJsonObject {
        put("op", "mm"); put("x", x); put("y", y)
    })

    /** btn: 1=左 2=右 3=中。 */
    fun mouseDown(btn: Int) = sendOp(buildJsonObject {
        put("op", "md"); put("btn", btn)
    })

    fun mouseUp(btn: Int) = sendOp(buildJsonObject {
        put("op", "mu"); put("btn", btn)
    })

    /** 垂直滚轮，d>0 向上。 */
    fun wheel(d: Int) = sendOp(buildJsonObject {
        put("op", "wh"); put("d", d)
    })

    fun wheelH(d: Int) = sendOp(buildJsonObject {
        put("op", "whh"); put("d", d)
    })

    fun keyDown(vk: Int) = sendOp(buildJsonObject {
        put("op", "kd"); put("vk", vk)
    })

    fun keyUp(vk: Int) = sendOp(buildJsonObject {
        put("op", "ku"); put("vk", vk)
    })

    fun setQuality(q: String) = sendOp(buildJsonObject {
        put("op", "quality"); put("q", q)
    })

    fun resync() = sendOp(buildJsonObject { put("op", "resync") })

    fun setMonitor(i: Int) = sendOp(buildJsonObject {
        put("op", "mon"); put("i", i)
    })

    fun releaseAll() = sendOp(buildJsonObject { put("op", "release") })

    fun setViewOnly(ro: Boolean) = sendOp(buildJsonObject {
        put("op", "view"); put("ro", ro)
    })

    fun setClipSync(on: Boolean) = sendOp(buildJsonObject {
        put("op", "clipsync"); put("on", on)
    })

    private fun sendOp(obj: JsonObject) {
        if (closed) return
        try {
            input.sendJson(obj)
        } catch (_: Exception) {
        }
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
            var pos = 0
            for (r in 0 until nrect) {
                val x = Wire.u16(head, 9 + r * 8)
                val y = Wire.u16(head, 11 + r * 8)
                val rw = Wire.u16(head, 13 + r * 8)
                val rh = Wire.u16(head, 15 + r * 8)
                for (i in 0 until rh) {
                    var src = pos + i * rw * 4
                    var dst = (y + i) * sw + x
                    for (c in 0 until rw) {
                        val b = raw[src].toInt() and 0xFF
                        val g = raw[src + 1].toInt() and 0xFF
                        val rr = raw[src + 2].toInt() and 0xFF
                        pixels[dst] = (0xFF shl 24) or (rr shl 16) or (g shl 8) or b
                        src += 4
                        dst++
                    }
                }
                pos += rw * rh * 4
            }
            frames++
            bytesIn += wire
        }
        gen.incrementAndGet()
        listener?.onFrame(this)
    }

    /** UI 侧取走当前帧（浅拷贝引用 + 尺寸），在 frameLock 内完成一致性快照。 */
    fun snapshot(): Snapshot {
        frameLock.withLock {
            return Snapshot(pixels, w, h, scale, gen.get())
        }
    }

    class Snapshot(val pixels: IntArray, val w: Int, val h: Int, val scale: Int, val gen: Int)

    fun close() {
        selfClose = true
        closed = true
        sendOp(buildJsonObject { put("op", "bye") })
        try { stream.close() } catch (_: Exception) {}
        try { input.close() } catch (_: Exception) {}
    }
}
