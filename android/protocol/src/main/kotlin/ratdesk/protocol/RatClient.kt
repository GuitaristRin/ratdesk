package ratdesk.protocol

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.locks.ReentrantLock
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager
import kotlin.concurrent.withLock

class RemoteError(msg: String) : Exception(msg)

/**
 * RatDesk 控制端：直连一台被控端（IP:端口 + 密码）。
 *
 * 协议与 PC 端 ratdesk.py 完全一致（PROTO_VER=2）：
 *  1. TLS 连接（自签名证书，指纹供上层做 TOFU）
 *  2. auth1/auth2 双向 HMAC 挑战
 *  3. 控制连接上收发 JSON（4 字节大端长度前缀）
 *  4. desktop_begin 拿令牌 → 开两条数据连接（stream / input）
 */
class RatClient(
    val host: String,
    val port: Int,
    private val password: String,
    private val appVersion: String = "android-0.1",
) {
    companion object {
        const val PROTO_VER = 2

        /** 自签名证书 + 指纹由上层校验（和 PC 端 CERT_NONE + pin 一致）。 */
        private fun trustingFactory(): SSLSocketFactory {
            val tm = object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
                override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {}
                override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
            }
            val ctx = SSLContext.getInstance("TLS")
            ctx.init(null, arrayOf(tm), SecureRandom())
            return ctx.socketFactory
        }
    }

    private val factory = trustingFactory()
    var fingerprint: String? = null
        private set
    var peerHost: String? = null
        private set
    var peerUser: String? = null
        private set
    var peerApp: String? = null
        private set
    var cwd: String? = null
        private set

    private var sock: SSLSocket? = null
    private var inp: InputStream? = null
    private var out: OutputStream? = null
    private val ctlLock = ReentrantLock()
    private val json = Json { ignoreUnknownKeys = true }
    @Volatile var closed = false
        private set

    /** 建立控制连接并完成认证。 */
    fun connect(timeoutMs: Int = 8000) {
        val s = factory.createSocket() as SSLSocket
        s.tcpNoDelay = true
        try {
            s.receiveBufferSize = 4 * 1024 * 1024
            s.sendBufferSize = 4 * 1024 * 1024
        } catch (_: Exception) {
        }
        s.connect(InetSocketAddress(host, port), timeoutMs)
        s.soTimeout = timeoutMs
        s.startHandshake()
        val cert = s.session.peerCertificates.first() as X509Certificate
        fingerprint = Crypto.sha256Hex(cert.encoded)
        sock = s
        inp = s.getInputStream()
        out = s.getOutputStream()
        auth()
        s.soTimeout = 1800_000
    }

    private fun auth() {
        val nc = ByteArray(16).also { SecureRandom().nextBytes(it) }
        sendJson(buildJsonObject {
            put("op", "auth1")
            put("nc", Crypto.toHex(nc))
            put("ver", PROTO_VER)
            put("app", appVersion)
        })
        val r1 = recvJson()
        if (!r1.ok) throw RemoteError(r1.err("服务器拒绝"))
        val salt = Crypto.fromHex(r1.obj("salt")?.toString()?.trim('"') ?: "")
        if (salt.isEmpty()) throw RemoteError("auth1 响应缺少 salt")
        val key = Crypto.deriveKey(password, salt)

        sendJson(buildJsonObject {
            put("op", "auth2")
            put("proof", Crypto.hmacHex(key, "ratdesk-c".toByteArray() + nc + salt))
        })
        val r2 = recvJson()
        if (!r2.ok) throw RemoteError(r2.err("认证失败（密码错误？）"))
        val expect = Crypto.hmacHex(key, "ratdesk-s".toByteArray() + salt + nc)
        val got = r2.obj("proof")?.toString()?.trim('"') ?: ""
        if (!expect.equals(got, ignoreCase = true)) throw RemoteError("服务器身份校验失败")
        peerHost = str(r2, "host")
        peerUser = str(r2, "user")
        peerApp = str(r2, "app")
        cwd = str(r2, "cwd")
        val ver = r2.obj("ver")?.toString()?.trim('"')?.toIntOrNull() ?: 0
        if (ver != PROTO_VER) throw RemoteError("协议版本不一致（服务端 v$ver，本端 v$PROTO_VER）")
    }

    /** 控制调用：发送 {op,...} 并等待一个响应。 */
    fun call(op: String, vararg args: Pair<String, Any?>): JsonObject {
        ctlLock.withLock {
            sendJson(buildJsonObject {
                put("op", op)
                for ((k, v) in args) {
                    when (v) {
                        null -> {}
                        is String -> put(k, v)
                        is Number -> put(k, v)
                        is Boolean -> put(k, v)
                    }
                }
            })
            val r = recvJson()
            if (!r.ok) throw RemoteError(r.err("操作失败"))
            return r.raw
        }
    }

    private fun sendJson(obj: JsonObject) {
        Wire.writePacket(out ?: throw IOException("未连接"), obj.toString().toByteArray(Charsets.UTF_8))
    }

    private class Resp(val raw: JsonObject) {
        val ok: Boolean get() = raw["ok"]?.toString()?.toBooleanStrictOrNull() ?: false
        fun err(def: String): String {
            val e = raw["error"]?.toString()?.trim('"')
            return if (e.isNullOrEmpty()) def else e
        }
        fun obj(k: String) = raw[k]
    }

    private fun recvJson(): Resp {
        val pkt = Wire.readPacket(inp ?: throw IOException("未连接"))
        if (pkt.isEmpty()) return Resp(JsonObject(emptyMap()))
        val txt = if (pkt[0] == '{'.code.toByte()) pkt.toString(Charsets.UTF_8)
                  else pkt.toString(Charsets.UTF_8)
        return Resp(json.parseToJsonElement(txt) as? JsonObject
            ?: throw IOException("响应不是 JSON"))
    }

    private fun str(r: Resp, k: String): String? = r.obj(k)?.toString()?.trim('"')

    private var pingOp = "ping"

    /** 测一次控制通道往返延迟（ms）；兼容老版服务端（无 op_ping 时自动回退 pwd）。 */
    fun pingMs(): Double? {
        if (closed) return null
        val t0 = System.nanoTime()
        return try {
            val r = ctlLock.withLock {
                if (closed) return null
                sendJson(buildJsonObject { put("op", pingOp) })
                recvJson()
            }
            val ms = (System.nanoTime() - t0) / 1_000_000.0
            if (!r.ok && pingOp == "ping") {
                pingOp = "pwd"
                pingMs()
            } else if (r.ok) ms else null
        } catch (_: Exception) {
            null
        }
    }

    /** 开一条新的 TLS 数据连接（复用认证），返回其读写流。lowLatency=true 用于桌面流/键鼠（256KB 缓冲，避免积压）。 */
    fun openDataConn(lowLatency: Boolean = false): DataConn {
        val s = factory.createSocket() as SSLSocket
        s.tcpNoDelay = true
        val bufSz = if (lowLatency) 256 * 1024 else 4 * 1024 * 1024
        try {
            s.receiveBufferSize = bufSz
            s.sendBufferSize = bufSz
        } catch (_: Exception) {
        }
        s.connect(InetSocketAddress(host, port), 8000)
        s.soTimeout = 1800_000
        s.startHandshake()
        val fp = Crypto.sha256Hex((s.session.peerCertificates.first() as X509Certificate).encoded)
        if (fingerprint != null && fp != fingerprint) {
            s.close()
            throw RemoteError("数据通道证书指纹与控制通道不一致")
        }
        return DataConn(s)
    }

    fun close() {
        if (closed) return
        closed = true
        // 只尝试发 bye，但不无限等响应：如果另一个线程正持锁在 call() 里阻塞，
        // 原来的 withLock 会永远卡住。用 tryLock(短超时) 兜底。
        val locked = try { ctlLock.tryLock(500, java.util.concurrent.TimeUnit.MILLISECONDS) } catch (_: InterruptedException) { false }
        if (locked) {
            try {
                sock?.soTimeout = 500
                val i = inp
                if (i != null) {
                    sendJson(buildJsonObject { put("op", "bye") })
                    Wire.readPacket(i)
                }
            } catch (_: Exception) {
            } finally {
                ctlLock.unlock()
            }
        }
        try { sock?.close() } catch (_: Exception) {}
    }

    /** 一条数据连接（首条消息 {"token","mode"} 之后就是裸消息流）。 */
    class DataConn(private val sock: SSLSocket) {
        val inp: InputStream = java.io.BufferedInputStream(sock.getInputStream(), 65536)
        val out: OutputStream = sock.getOutputStream()

        fun sendJson(obj: JsonObject) {
            Wire.writePacket(out, obj.toString().toByteArray(Charsets.UTF_8))
        }

        fun sendJsonBatch(objs: List<JsonObject>) {
            if (objs.isEmpty()) return
            Wire.writePackets(out, objs.map { it.toString().toByteArray(Charsets.UTF_8) })
        }

        fun readPacket(): ByteArray = Wire.readPacket(inp)

        fun close() {
            try { sock.close() } catch (_: Exception) {}
        }
    }
}
