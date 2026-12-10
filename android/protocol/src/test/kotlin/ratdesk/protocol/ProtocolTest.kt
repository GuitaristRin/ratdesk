package ratdesk.protocol

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.KeyStore
import java.security.SecureRandom
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.zip.Deflater
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Android 协议层确定性单元测试（零外部被控端依赖，全部走本机回环 mock，严格无 Thread.sleep）。
 */
class ProtocolTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun wirePacketBatchAndEndianHelpers() {
        val baos = ByteArrayOutputStream()
        val p1 = "hello-中文-\\path\nline2".toByteArray(Charsets.UTF_8)
        val p2 = "second-packet".toByteArray(Charsets.UTF_8)
        Wire.writePacket(baos, p1)
        Wire.writePackets(baos, emptyList())
        Wire.writePackets(baos, listOf(p2))
        Wire.writePackets(baos, listOf(p1, p2))
        Wire.writePacket(baos, ByteArray(0))

        val inp = ByteArrayInputStream(baos.toByteArray())
        assertContentEquals(p1, Wire.readPacket(inp))
        assertContentEquals(p2, Wire.readPacket(inp))
        assertContentEquals(p1, Wire.readPacket(inp))
        assertContentEquals(p2, Wire.readPacket(inp))
        assertEquals(0, Wire.readPacket(inp).size)
        assertFailsWith<ConnectionClosedException> { Wire.readPacket(inp) }

        val hugeHead = byteArrayOf(0x3F, 0x00, 0x00, 0x00)
        assertFailsWith<IOException> { Wire.readPacket(ByteArrayInputStream(hugeHead)) }

        val raw = byteArrayOf(0x12, 0x34, 0x00, 0x01, 0x02, 0x03)
        assertEquals(0x1234, Wire.u16(raw, 0))
        assertEquals(0x00010203L, Wire.u32(raw, 2))
    }

    @Test
    fun cryptoVectorsAndHexRoundtrip() {
        val salt = Crypto.fromHex("00112233445566778899aabbccddeeff")
        val k1 = Crypto.deriveKey("RatDeskTest!", salt)
        val k2 = Crypto.deriveKey("RatDeskTest!", salt)
        assertEquals(32, k1.size)
        assertContentEquals(k1, k2)
        assertEquals("00112233445566778899aabbccddeeff", Crypto.toHex(salt))

        val h1 = Crypto.hmacHex(k1, "msg1".toByteArray())
        val h2 = Crypto.hmacHex(k1, "msg2".toByteArray())
        assertEquals(64, h1.length)
        assertNotEquals(h1, h2)
        assertEquals(64, Crypto.sha256Hex("hello".toByteArray()).length)
    }

    @Test
    fun ratClientAuthErrorsPingFallbackAndDataConn() {
        val sslCtx = createSelfSignedServerContext()
        val srv = sslCtx.serverSocketFactory.createServerSocket(0) as SSLServerSocket
        val port = srv.localPort
        val pw = "Secret#2026"

        val srvThread = Thread({
            // 1) auth1 拒绝
            (srv.accept() as SSLSocket).use { s ->
                s.startHandshake()
                Wire.readPacket(s.getInputStream())
                Wire.writePacket(s.getOutputStream(), """{"ok":false,"error":"locked"}""".toByteArray())
            }
            // 2) auth1 缺少 salt
            (srv.accept() as SSLSocket).use { s ->
                s.startHandshake()
                Wire.readPacket(s.getInputStream())
                Wire.writePacket(s.getOutputStream(), """{"ok":true}""".toByteArray())
            }
            // 3) auth2 proof 错误
            (srv.accept() as SSLSocket).use { s ->
                s.startHandshake()
                Wire.readPacket(s.getInputStream())
                val salt = ByteArray(16) { 2 }
                Wire.writePacket(s.getOutputStream(), buildJsonObject {
                    put("ok", true); put("salt", Crypto.toHex(salt))
                }.toString().toByteArray())
                Wire.readPacket(s.getInputStream())
                Wire.writePacket(s.getOutputStream(), buildJsonObject {
                    put("ok", true); put("proof", "0".repeat(64)); put("ver", 2)
                }.toString().toByteArray())
            }
            // 4) 协议版本不匹配
            (srv.accept() as SSLSocket).use { s ->
                s.startHandshake()
                val m1 = json.parseToJsonElement(Wire.readPacket(s.getInputStream()).toString(Charsets.UTF_8)) as JsonObject
                val nc = Crypto.fromHex(m1["nc"].toString().trim('"'))
                val salt = ByteArray(16) { 3 }
                Wire.writePacket(s.getOutputStream(), buildJsonObject {
                    put("ok", true); put("salt", Crypto.toHex(salt))
                }.toString().toByteArray())
                Wire.readPacket(s.getInputStream())
                val key = Crypto.deriveKey(pw, salt)
                val ps = Crypto.hmacHex(key, "ratdesk-s".toByteArray() + salt + nc)
                Wire.writePacket(s.getOutputStream(), buildJsonObject {
                    put("ok", true); put("proof", ps); put("ver", 99)
                }.toString().toByteArray())
            }
            // 5) 正常控制连接：支持 call / ping 失败自动回退 pwd / openDataConn / bye
            val ctl = srv.accept() as SSLSocket
            ctl.startHandshake()
            val dataTh = ArrayList<Thread>()
            ctl.use { s ->
                val inp = s.getInputStream()
                val out = s.getOutputStream()
                val m1 = json.parseToJsonElement(Wire.readPacket(inp).toString(Charsets.UTF_8)) as JsonObject
                val nc = Crypto.fromHex(m1["nc"].toString().trim('"'))
                val salt = ByteArray(16) { 4 }
                Wire.writePacket(out, buildJsonObject {
                    put("ok", true); put("salt", Crypto.toHex(salt))
                }.toString().toByteArray())
                Wire.readPacket(inp)
                val key = Crypto.deriveKey(pw, salt)
                val ps = Crypto.hmacHex(key, "ratdesk-s".toByteArray() + salt + nc)
                Wire.writePacket(out, buildJsonObject {
                    put("ok", true); put("proof", ps); put("host", "WIN-BOX"); put("user", "alice")
                    put("cwd", "/home/alice"); put("ver", 2); put("app", "1.18.2")
                }.toString().toByteArray())

                while (true) {
                    val req = try {
                        json.parseToJsonElement(Wire.readPacket(inp).toString(Charsets.UTF_8)) as JsonObject
                    } catch (_: Exception) { break }
                    when (req["op"].toString().trim('"')) {
                        "custom" -> Wire.writePacket(out, """{"ok":true}""".toByteArray())
                        "fail_op" -> Wire.writePacket(out, """{"ok":false,"error":"denied"}""".toByteArray())
                        "ping" -> Wire.writePacket(out, """{"ok":false,"error":"unsupported"}""".toByteArray())
                        "pwd" -> Wire.writePacket(out, """{"ok":true,"cwd":"/home/alice"}""".toByteArray())
                        "open_dc" -> {
                            Wire.writePacket(out, """{"ok":true}""".toByteArray())
                            val dt = Thread({
                                (srv.accept() as SSLSocket).use { ds ->
                                    ds.startHandshake()
                                    val p1 = Wire.readPacket(ds.getInputStream())
                                    val p2 = Wire.readPacket(ds.getInputStream())
                                    Wire.writePacket(ds.getOutputStream(), p1)
                                    Wire.writePacket(ds.getOutputStream(), p2)
                                }
                            }, "mock-dc").apply { isDaemon = true; start() }
                            dataTh.add(dt)
                        }
                        "bye" -> {
                            Wire.writePacket(out, """{"ok":true}""".toByteArray())
                            break
                        }
                    }
                }
            }
            dataTh.forEach { it.join(2000) }
        }, "mock-rat-srv").apply { isDaemon = true; start() }

        try {
            assertFailsWith<RemoteError> { RatClient("127.0.0.1", port, pw).connect(3000) }
            assertFailsWith<RemoteError> { RatClient("127.0.0.1", port, pw).connect(3000) }
            assertFailsWith<RemoteError> { RatClient("127.0.0.1", port, pw).connect(3000) }
            assertFailsWith<RemoteError> { RatClient("127.0.0.1", port, pw).connect(3000) }

            val client = RatClient("127.0.0.1", port, pw)
            client.connect(3000)
            assertEquals("WIN-BOX", client.peerHost)
            assertEquals("alice", client.peerUser)
            assertEquals("1.18.2", client.peerApp)
            assertEquals("/home/alice", client.cwd)
            assertEquals(64, client.fingerprint?.length)

            client.call("custom", "s" to "v", "n" to 12, "b" to true, "nil" to null)
            assertFailsWith<RemoteError> { client.call("fail_op") }

            // ping 失败自动回退到 pwd
            assertNotNull(client.pingMs())

            // openDataConn + sendJson + sendJsonBatch + readPacket
            client.call("open_dc")
            val dc = client.openDataConn(lowLatency = false)
            try {
                dc.sendJsonBatch(emptyList())
                dc.sendJson(buildJsonObject { put("k", 1) })
                dc.sendJsonBatch(listOf(buildJsonObject { put("k", 2) }))
                assertTrue(dc.readPacket().toString(Charsets.UTF_8).contains("\"k\":1"))
                assertTrue(dc.readPacket().toString(Charsets.UTF_8).contains("\"k\":2"))
            } finally {
                dc.close()
            }

            client.close()
            client.close() // 幂等
            assertNull(client.pingMs())
        } finally {
            try { srv.close() } catch (_: Exception) {}
            srvThread.join(3000)
        }
    }

    @Test
    fun desktopSessionFullHybridJpegZlibGamepadAndControlFlow() {
        val sslCtx = createSelfSignedServerContext()
        val srv = sslCtx.serverSocketFactory.createServerSocket(0) as SSLServerSocket
        val port = srv.localPort
        val pw = "Secret#2026"
        val receivedOps = LinkedBlockingQueue<JsonObject>()
        val serverDone = CountDownLatch(1)

        val srvThread = Thread({
            try {
                val ctl = srv.accept() as SSLSocket
                ctl.startHandshake()
                val ctlThread = Thread({
                    ctl.use { s ->
                        val inp = s.getInputStream()
                        val out = s.getOutputStream()
                        val m1 = json.parseToJsonElement(Wire.readPacket(inp).toString(Charsets.UTF_8)) as JsonObject
                        val nc = Crypto.fromHex(m1["nc"].toString().trim('"'))
                        val salt = ByteArray(16) { 9 }
                        Wire.writePacket(out, buildJsonObject {
                            put("ok", true); put("salt", Crypto.toHex(salt))
                        }.toString().toByteArray())
                        Wire.readPacket(inp)
                        val key = Crypto.deriveKey(pw, salt)
                        val ps = Crypto.hmacHex(key, "ratdesk-s".toByteArray() + salt + nc)
                        Wire.writePacket(out, buildJsonObject {
                            put("ok", true); put("proof", ps); put("ver", 2)
                        }.toString().toByteArray())

                        while (true) {
                            val req = try {
                                json.parseToJsonElement(Wire.readPacket(inp).toString(Charsets.UTF_8)) as JsonObject
                            } catch (_: Exception) { break }
                            when (req["op"].toString().trim('"')) {
                                "desktop_begin" -> Wire.writePacket(out, buildJsonObject {
                                    put("ok", true); put("token", "tok-v2"); put("quality", "hd"); put("ack", true)
                                    put("monitors", buildJsonArray {
                                        add(buildJsonObject { put("x", 0); put("y", 0); put("w", 4); put("h", 4); put("primary", true) })
                                        add(buildJsonObject { put("x", 4); put("y", 0); put("w", 4); put("h", 4); put("primary", false) })
                                    })
                                }.toString().toByteArray())
                                "ping" -> Wire.writePacket(out, """{"ok":true}""".toByteArray())
                                "bye" -> {
                                    Wire.writePacket(out, """{"ok":true}""".toByteArray())
                                    break
                                }
                            }
                        }
                    }
                }, "mock-ds-ctl").apply { isDaemon = true; start() }

                val d1 = srv.accept() as SSLSocket
                d1.startHandshake()
                val d2 = srv.accept() as SSLSocket
                d2.startHandshake()
                val h1 = json.parseToJsonElement(Wire.readPacket(d1.getInputStream()).toString(Charsets.UTF_8)) as JsonObject
                Wire.readPacket(d2.getInputStream())
                val (inSock, stSock) = if (h1["mode"].toString().trim('"') == "desktop_input") d1 to d2 else d2 to d1
                val releaseSeen = CountDownLatch(1)
                val inThread = Thread({
                    val inInp = inSock.getInputStream()
                    while (true) {
                        val m = try {
                            json.parseToJsonElement(Wire.readPacket(inInp).toString(Charsets.UTF_8)) as JsonObject
                        } catch (_: Exception) { break }
                        receivedOps.offer(m)
                        val op = m["op"].toString().trim('"')
                        if (op == "release") releaseSeen.countDown()
                        if (op == "bye") break
                    }
                }, "mock-ds-in").apply { isDaemon = true; start() }

                val stOut = stSock.getOutputStream()
                // 全部下行控制事件
                Wire.writePacket(stOut, """{"op":"cursor","shape":"hand","x":2,"y":3,"vis":true}""".toByteArray())
                Wire.writePacket(stOut, """{"op":"clip","text":"clip-hello"}""".toByteArray())
                Wire.writePacket(stOut, """{"op":"pad_status","id":0,"ok":true,"backend":"vigem","msg":"ready"}""".toByteArray())
                Wire.writePacket(stOut, """{"op":"rumble","id":0,"lm":120,"sm":80}""".toByteArray())
                Wire.writePacket(stOut, """{"op":"paused","reason":"locked","msg":"锁屏"}""".toByteArray())
                Wire.writePacket(stOut, """{"op":"resumed"}""".toByteArray())
                // 3 帧：第 1 帧 zlib 压缩蓝色，第 2 帧未压缩局部红色，第 3 帧混合 JPEG 标志位(flags=2)
                sendTestFrame(stOut, 4, 4, 0, 0, 4, 4, b = 0xFF, g = 0x00, r = 0x00, compress = true)
                sendTestFrame(stOut, 4, 4, 1, 1, 2, 2, b = 0x00, g = 0x00, r = 0xFF, compress = false)
                sendJpegTestFrame(stOut, 4, 4, 0, 0, 2, 2, byteArrayOf(0x01, 0x02, 0x03, 0x04))
                // 等待客户端上行输入（含 release 与 ACK）抵达后再发 stream_end，确保无竞态
                releaseSeen.await(5, TimeUnit.SECONDS)
                Wire.writePacket(stOut, """{"op":"stream_end","msg":"测试完成"}""".toByteArray())
                try { stSock.close() } catch (_: Exception) {}
                try { inSock.close() } catch (_: Exception) {}
                inThread.join(2000)
                ctlThread.join(2000)
            } finally {
                serverDone.countDown()
            }
        }, "mock-ds-srv").apply { isDaemon = true; start() }

        try {
            val client = RatClient("127.0.0.1", port, pw)
            client.connect(3000)

            val cursorStateGot = LinkedBlockingQueue<String>()
            val clipGot = LinkedBlockingQueue<String>()
            val padStatusGot = LinkedBlockingQueue<String>()
            val rumbleGot = LinkedBlockingQueue<Pair<Int, Int>>()
            val pausedGot = LinkedBlockingQueue<String>()
            val resumedLatch = CountDownLatch(1)
            val framesGot = LinkedBlockingQueue<Long>()
            val endedGot = LinkedBlockingQueue<String>()

            val ds = DesktopSession(
                client = client,
                quality = "hd",
                clipSync = true,
                viewW = 1080,
                jpegDecoder = { _, _, dst, sw, x, y, rw, rh ->
                    for (yy in y until y + rh) {
                        for (xx in x until x + rw) {
                            dst[yy * sw + xx] = 0xFF00FF00.toInt()
                        }
                    }
                    true
                },
                listener = object : DesktopSession.Listener {
                    override fun onCursorState(s: DesktopSession, shape: String, x: Int, y: Int, visible: Boolean) {
                        cursorStateGot.offer("$shape@$x,$y:$visible")
                    }
                    override fun onClip(s: DesktopSession, text: String) { clipGot.offer(text) }
                    override fun onGamepadStatus(s: DesktopSession, slot: Int, ok: Boolean, backend: String, msg: String) {
                        padStatusGot.offer("$slot:$ok:$backend")
                    }
                    override fun onRumble(s: DesktopSession, slot: Int, largeMotor: Int, smallMotor: Int) {
                        rumbleGot.offer(largeMotor to smallMotor)
                    }
                    override fun onPaused(s: DesktopSession, reason: String, msg: String) { pausedGot.offer("$reason:$msg") }
                    override fun onResumed(s: DesktopSession) { resumedLatch.countDown() }
                    override fun onFrame(s: DesktopSession) { framesGot.offer(s.frames) }
                    override fun onEnded(s: DesktopSession, msg: String) { endedGot.offer(msg) }
                },
            )

            assertEquals(2, ds.monitors.size)
            assertTrue(ds.monitors[0].toString().contains("主"))
            // 覆盖所有上行键鼠、外设相对移动、手柄合并与会话控制方法
            ds.mouseMove(1, 2)
            ds.mouseMove(3, 4)
            ds.mouseMoveRel(0, 0)
            ds.mouseMoveRel(5, -2)
            ds.mouseMoveRel(1, 3)
            ds.mouseDown(1)
            ds.mouseUp(1)
            ds.wheel(120)
            ds.wheelH(-120)
            ds.keyDown(65)
            ds.keyUp(65)
            ds.gamepadAdd(0, "Xbox")
            ds.gamepadState(0, 1, 10, 20, 100, 200, -100, -200)
            ds.gamepadState(0, 1, 30, 40, 150, 250, -150, -250)
            ds.gamepadState(0, 2, 0, 0, 0, 0, 0, 0)
            ds.gamepadRemove(0)
            ds.setQuality("fluent")
            ds.resync()
            ds.setMonitor(1)
            ds.setViewOnly(true)

            assertEquals("hand@2,3:true", cursorStateGot.poll(5, TimeUnit.SECONDS))
            assertEquals("clip-hello", clipGot.poll(5, TimeUnit.SECONDS))
            assertEquals("0:true:vigem", padStatusGot.poll(5, TimeUnit.SECONDS))
            assertEquals(120 to 80, rumbleGot.poll(5, TimeUnit.SECONDS))
            assertEquals("locked:锁屏", pausedGot.poll(5, TimeUnit.SECONDS))
            assertTrue(resumedLatch.await(5, TimeUnit.SECONDS))
            assertNotNull(framesGot.poll(5, TimeUnit.SECONDS))
            assertNotNull(framesGot.poll(5, TimeUnit.SECONDS))
            assertNotNull(framesGot.poll(5, TimeUnit.SECONDS))
            ds.releaseAll()
            assertEquals("测试完成", endedGot.poll(5, TimeUnit.SECONDS))

            // 快照与脏区消费接口
            val snap = ds.snapshot()
            assertEquals(4, snap.w)
            assertEquals(4, snap.h)
            assertEquals(0xFF00FF00.toInt(), snap.pixels[0])
            var dirtyHit = 0
            ds.consumeDirtyPixels(false) { _, _, _, _, _, rw, rh -> dirtyHit = rw * rh }
            assertTrue(dirtyHit > 0)
            ds.consumeDirtyPixels(false) { _, _, _, _, _, _, _ -> dirtyHit = -1 }
            assertTrue(dirtyHit > 0)
            var fullHit = 0
            ds.consumeDirtyPixels(true) { _, w, h, _, _, _, _ -> fullHit = w * h }
            assertEquals(16, fullHit)
            assertEquals(4, ds.withFrameLock { ds.w })

            ds.close()
            ds.close()
            client.close()
            assertTrue(serverDone.await(5, TimeUnit.SECONDS))
            val ops = ArrayList<JsonObject>()
            receivedOps.drainTo(ops)
            assertTrue(ops.any { it["op"].toString().trim('"') == "ack" })
            assertTrue(ops.any { it["op"].toString().trim('"') == "pad" })
            assertTrue(ops.any { it["op"].toString().trim('"') == "mr" })
        } finally {
            try { srv.close() } catch (_: Exception) {}
            srvThread.join(2000)
        }
    }

    @Test
    fun desktopSessionUnknownPacketTriggersOnError() {
        val sslCtx = createSelfSignedServerContext()
        val srv = sslCtx.serverSocketFactory.createServerSocket(0) as SSLServerSocket
        val port = srv.localPort
        val pw = "Secret#2026"
        val errGot = LinkedBlockingQueue<String>()

        val srvThread = Thread({
            val ctl = srv.accept() as SSLSocket
            ctl.startHandshake()
            val ctlTh = Thread({
                ctl.use { s ->
                    val inp = s.getInputStream()
                    val out = s.getOutputStream()
                    val m1 = json.parseToJsonElement(Wire.readPacket(inp).toString(Charsets.UTF_8)) as JsonObject
                    val nc = Crypto.fromHex(m1["nc"].toString().trim('"'))
                    val salt = ByteArray(16) { 5 }
                    Wire.writePacket(out, buildJsonObject { put("ok", true); put("salt", Crypto.toHex(salt)) }.toString().toByteArray())
                    Wire.readPacket(inp)
                    val key = Crypto.deriveKey(pw, salt)
                    val ps = Crypto.hmacHex(key, "ratdesk-s".toByteArray() + salt + nc)
                    Wire.writePacket(out, buildJsonObject { put("ok", true); put("proof", ps); put("ver", 2) }.toString().toByteArray())
                    while (true) {
                        val req = try { json.parseToJsonElement(Wire.readPacket(inp).toString(Charsets.UTF_8)) as JsonObject } catch (_: Exception) { break }
                        when (req["op"].toString().trim('"')) {
                            "desktop_begin" -> Wire.writePacket(out, """{"ok":true,"token":"t-err","quality":"auto","monitors":[]}""".toByteArray())
                            "ping" -> Wire.writePacket(out, """{"ok":true}""".toByteArray())
                            "bye" -> { Wire.writePacket(out, """{"ok":true}""".toByteArray()); break }
                        }
                    }
                }
            }, "mock-err-ctl").apply { isDaemon = true; start() }

            val d1 = srv.accept() as SSLSocket; d1.startHandshake()
            val d2 = srv.accept() as SSLSocket; d2.startHandshake()
            val h1 = json.parseToJsonElement(Wire.readPacket(d1.getInputStream()).toString(Charsets.UTF_8)) as JsonObject
            Wire.readPacket(d2.getInputStream())
            val (inSock, stSock) = if (h1["mode"].toString().trim('"') == "desktop_input") d1 to d2 else d2 to d1
            Wire.writePacket(stSock.getOutputStream(), byteArrayOf(0x7F))
            try { stSock.close() } catch (_: Exception) {}
            try { inSock.close() } catch (_: Exception) {}
            ctlTh.join(2000)
        }, "mock-err-srv").apply { isDaemon = true; start() }

        try {
            val client = RatClient("127.0.0.1", port, pw)
            client.connect(3000)
            val ds = DesktopSession(client, "auto", false, object : DesktopSession.Listener {
                override fun onError(s: DesktopSession, err: String) { errGot.offer(err) }
            })
            val err = errGot.poll(5, TimeUnit.SECONDS)
            assertNotNull(err)
            assertTrue(err.contains("未知"))
            ds.close()
            client.close()
        } finally {
            try { srv.close() } catch (_: Exception) {}
            srvThread.join(2000)
        }
    }

    private fun sendTestFrame(
        out: java.io.OutputStream,
        sw: Int, sh: Int,
        rx: Int, ry: Int, rw: Int, rh: Int,
        b: Int, g: Int, r: Int,
        compress: Boolean,
    ) {
        val raw = ByteArray(rw * rh * 4)
        for (i in 0 until rw * rh) {
            raw[i * 4] = b.toByte()
            raw[i * 4 + 1] = g.toByte()
            raw[i * 4 + 2] = r.toByte()
            raw[i * 4 + 3] = 0
        }
        val head = ByteArray(9 + 8 + 8)
        head[0] = 0x02
        head[1] = ((sw ushr 8) and 0xFF).toByte(); head[2] = (sw and 0xFF).toByte()
        head[3] = ((sh ushr 8) and 0xFF).toByte(); head[4] = (sh and 0xFF).toByte()
        head[5] = 1; head[6] = 1; head[7] = 0; head[8] = 1
        head[9] = ((rx ushr 8) and 0xFF).toByte(); head[10] = (rx and 0xFF).toByte()
        head[11] = ((ry ushr 8) and 0xFF).toByte(); head[12] = (ry and 0xFF).toByte()
        head[13] = ((rw ushr 8) and 0xFF).toByte(); head[14] = (rw and 0xFF).toByte()
        head[15] = ((rh ushr 8) and 0xFF).toByte(); head[16] = (rh and 0xFF).toByte()
        head[20] = 1
        val rt = raw.size
        head[21] = ((rt ushr 24) and 0xFF).toByte(); head[22] = ((rt ushr 16) and 0xFF).toByte()
        head[23] = ((rt ushr 8) and 0xFF).toByte(); head[24] = (rt and 0xFF).toByte()
        Wire.writePacket(out, head)

        val comp = if (compress) {
            val def = Deflater()
            def.setInput(raw); def.finish()
            val tmp = ByteArray(raw.size + 64)
            val n = def.deflate(tmp); def.end()
            tmp.copyOf(n)
        } else raw
        val blk = ByteArray(8 + comp.size)
        val cl = comp.size
        blk[0] = ((cl ushr 24) and 0xFF).toByte(); blk[1] = ((cl ushr 16) and 0xFF).toByte()
        blk[2] = ((cl ushr 8) and 0xFF).toByte(); blk[3] = (cl and 0xFF).toByte()
        blk[4] = ((rt ushr 24) and 0xFF).toByte(); blk[5] = ((rt ushr 16) and 0xFF).toByte()
        blk[6] = ((rt ushr 8) and 0xFF).toByte(); blk[7] = (rt and 0xFF).toByte()
        System.arraycopy(comp, 0, blk, 8, comp.size)
        Wire.writePacket(out, blk)
    }

    private fun sendJpegTestFrame(
        out: java.io.OutputStream,
        sw: Int, sh: Int,
        rx: Int, ry: Int, rw: Int, rh: Int,
        jpg: ByteArray,
    ) {
        val head = ByteArray(9 + 8 + 8)
        head[0] = 0x02
        head[1] = ((sw ushr 8) and 0xFF).toByte(); head[2] = (sw and 0xFF).toByte()
        head[3] = ((sh ushr 8) and 0xFF).toByte(); head[4] = (sh and 0xFF).toByte()
        head[5] = 3; head[6] = 1; head[7] = 0; head[8] = 1 // flags = full(1) | jpeg(2)
        head[9] = ((rx ushr 8) and 0xFF).toByte(); head[10] = (rx and 0xFF).toByte()
        head[11] = ((ry ushr 8) and 0xFF).toByte(); head[12] = (ry and 0xFF).toByte()
        head[13] = ((rw ushr 8) and 0xFF).toByte(); head[14] = (rw and 0xFF).toByte()
        head[15] = ((rh ushr 8) and 0xFF).toByte(); head[16] = (rh and 0xFF).toByte()
        head[20] = 1
        val rt = jpg.size
        head[21] = ((rt ushr 24) and 0xFF).toByte(); head[22] = ((rt ushr 16) and 0xFF).toByte()
        head[23] = ((rt ushr 8) and 0xFF).toByte(); head[24] = (rt and 0xFF).toByte()
        Wire.writePacket(out, head)

        val blk = ByteArray(8 + jpg.size)
        blk[0] = ((rt ushr 24) and 0xFF).toByte(); blk[1] = ((rt ushr 16) and 0xFF).toByte()
        blk[2] = ((rt ushr 8) and 0xFF).toByte(); blk[3] = (rt and 0xFF).toByte()
        blk[4] = ((rt ushr 24) and 0xFF).toByte(); blk[5] = ((rt ushr 16) and 0xFF).toByte()
        blk[6] = ((rt ushr 8) and 0xFF).toByte(); blk[7] = (rt and 0xFF).toByte()
        System.arraycopy(jpg, 0, blk, 8, jpg.size)
        Wire.writePacket(out, blk)
    }

    private fun createSelfSignedServerContext(): SSLContext {
        val ksFile = java.io.File.createTempFile("ratdesk-test-", ".p12")
        ksFile.delete()
        try {
            val pass = "changeit"
            val keytool = java.io.File(System.getProperty("java.home"), "bin/keytool").absolutePath
            val proc = ProcessBuilder(
                keytool, "-genkeypair", "-alias", "test",
                "-keyalg", "RSA", "-keysize", "2048",
                "-dname", "CN=localhost",
                "-validity", "1",
                "-storetype", "PKCS12",
                "-keystore", ksFile.absolutePath,
                "-storepass", pass, "-keypass", pass,
            ).redirectErrorStream(true).start()
            val ok = proc.waitFor(15, TimeUnit.SECONDS) && proc.exitValue() == 0
            assertTrue(ok, "keytool 生成测试证书失败: ${proc.inputStream.bufferedReader().readText()}")

            val ks = KeyStore.getInstance("PKCS12")
            ksFile.inputStream().use { ks.load(it, pass.toCharArray()) }
            val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
            kmf.init(ks, pass.toCharArray())
            return SSLContext.getInstance("TLS").apply {
                init(kmf.keyManagers, null, SecureRandom())
            }
        } finally {
            ksFile.delete()
        }
    }
}
