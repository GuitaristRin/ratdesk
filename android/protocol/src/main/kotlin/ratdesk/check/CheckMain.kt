package ratdesk.check

import ratdesk.protocol.DesktopSession
import ratdesk.protocol.RatClient
import java.awt.MouseInfo
import kotlin.system.exitProcess

/**
 * JVM 协议自测：对一台真实被控端完整走一遍
 *   TLS → auth → desktop_begin → 帧流解码 → 鼠标/键盘注入 → bye
 *
 * 用法: ratdesk.check.CheckMain <host> <port> <password> [quality]
 * 鼠标精度验证只在"自连本机"时有意义（用 MouseInfo 读回光标）；
 * 连远端时该步自动跳过。
 */
object CheckMain {

    @JvmStatic
    fun main(args: Array<String>) {
        if (args.size < 3) {
            println("用法: CheckMain <host> <port> <password> [quality]")
            exitProcess(2)
        }
        val host = args[0]
        val port = args[1].toInt()
        val pw = args[2]
        val quality = if (args.size > 3) args[3] else "hd"
        val self = host == "127.0.0.1" || host == "localhost"
        var pass = 0
        var fail = 0
        fun check(name: String, ok: Boolean, detail: String) {
            if (ok) { pass++; println("[PASS] $name  $detail") }
            else { fail++; println("[FAIL] $name  $detail") }
        }

        val t0 = System.currentTimeMillis()
        val client = RatClient(host, port, pw)
        try {
            client.connect()
            check("connect+auth", true, "%dms fp=%s peer=%s@%s app=%s".format(
                System.currentTimeMillis() - t0,
                client.fingerprint?.take(12) + "…",
                client.peerUser, client.peerHost, client.peerApp))

            val ds = DesktopSession(client, quality, false, object : DesktopSession.Listener {
                override fun onPaused(s: DesktopSession, reason: String, msg: String) {
                    println("       [paused] $reason $msg")
                }

                override fun onEnded(s: DesktopSession, msg: String) {
                    println("       [ended] $msg")
                }
            })
            Thread.sleep(3000)
            check("stream", ds.frames > 0 && !ds.closed,
                  "frames=${ds.frames} ${ds.w}x${ds.h} scale=${ds.scale} err=${ds.err}")

            // 让画面动起来：注入鼠标移动会触发服务端追帧
            ds.mouseMove(ds.w / 2, ds.h / 3)
            Thread.sleep(1500)
            check("stream-after-input", !ds.closed, "frames=${ds.frames}")

            if (self) {
                // MouseInfo 是 DPI 不感知的：在 150% 缩放的机器上读回的是逻辑坐标
                // （物理/1.5）。所以先标定比例，再验证"线性 + 无偏移"——这才是映射
                // 正确性的本质（注入物理 (100,100) → 读回 (67,67) 即 1/1.5）。
                repeat(4) { ds.mouseMove(100, 100) }
                Thread.sleep(500)
                val cal = MouseInfo.getPointerInfo()?.location
                val rx = (cal?.x ?: 0) / 100.0
                val ry = (cal?.y ?: 0) / 100.0
                // 标定比例已包含 scale 与 DPI 两层换算，期望值 = 帧坐标 × 比例
                for ((fx, fy) in listOf(400 to 300, (ds.w - 100) to (ds.h - 80))) {
                    repeat(4) { ds.mouseMove(fx, fy) }
                    Thread.sleep(400)
                    val loc = MouseInfo.getPointerInfo()?.location
                    val ex = fx * rx
                    val ey = fy * ry
                    val ok = loc != null &&
                            Math.abs(loc.x - ex) <= Math.max(3.0, ex * 0.01) &&
                            Math.abs(loc.y - ey) <= Math.max(3.0, ey * 0.01)
                    check("mouse($fx,$fy)", ok,
                          "expect=($ex,$ey) actual=(${loc?.x},${loc?.y}) cal=($rx,$ry) frame=${ds.w}x${ds.h}")
                }
            } else {
                ds.mouseMove(ds.w / 2, ds.h / 2)
                Thread.sleep(300)
                check("mouse-remote", true, "已发送（远端无法读回，仅验证无错误）")
            }

            // 相对鼠标移动：在当前位置基础上偏移（外接鼠标指针捕获路径）
            if (self) {
                val before = MouseInfo.getPointerInfo()?.location
                ds.mouseMoveRel(30, 20)
                Thread.sleep(300)
                val after = MouseInfo.getPointerInfo()?.location
                val relOk = before != null && after != null &&
                        after.x > before.x && after.y > before.y
                check("mouse-rel(+30,+20)", relOk,
                      "before=(${before?.x},${before?.y}) after=(${after?.x},${after?.y})")
            } else {
                ds.mouseMoveRel(20, 10)
                Thread.sleep(200)
                check("mouse-rel-remote", !ds.closed, "已发送相对位移")
            }

            // 键盘：左右修饰键按下/抬起（服务端无回读，仅验证链路不报错）
            ds.keyDown(0xA0)
            Thread.sleep(150)
            ds.keyUp(0xA0)
            check("keyboard", !ds.closed, "lshift down/up 已发送")

            // 虚拟 Xbox 手柄链路自测（pad_add → pad → pad_del）
            ds.gamepadAdd(0, "CheckMain Xbox Pad")
            Thread.sleep(200)
            ds.gamepadState(0, 0x1000, 128, 64, 8000, -4000, 0, 0)
            Thread.sleep(100)
            ds.gamepadState(0, 0, 0, 0, 0, 0, 0, 0)
            ds.gamepadRemove(0)
            check("gamepad", !ds.closed, "pad_add/pad/pad_del 已发送")

            // 画质切换 + 重同步
            ds.setQuality("fluent")
            Thread.sleep(800)
            ds.setQuality(quality)
            ds.resync()
            Thread.sleep(800)
            check("quality+resync", !ds.closed && ds.frames > 0, "frames=${ds.frames} err=${ds.err}")

            ds.close()
            client.close()
        } catch (e: Exception) {
            println("[FAIL] ${e.javaClass.simpleName}: ${e.message}")
            e.printStackTrace()
            fail++
        }
        println("----")
        println(if (fail == 0) "ALL PASS ($pass)" else "FAILED: pass=$pass fail=$fail")
        exitProcess(if (fail == 0) 0 else 1)
    }
}
