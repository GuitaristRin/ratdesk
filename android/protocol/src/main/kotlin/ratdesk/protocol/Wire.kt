package ratdesk.protocol

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

class ConnectionClosedException(msg: String) : IOException(msg)

/** 与 PC 端 ratdesk.py 的 send_msg/recv_msg 一致的长度前缀消息层。 */
object Wire {

    /** 读满 n 字节（对端关闭抛 ConnectionClosedException）。 */
    fun readExact(inp: InputStream, n: Int): ByteArray {
        val buf = ByteArray(n)
        var got = 0
        while (got < n) {
            val r = inp.read(buf, got, n - got)
            if (r < 0) throw ConnectionClosedException("连接被对端关闭")
            got += r
        }
        return buf
    }

    /** 一个包 = 4 字节大端长度 + 载荷。 */
    fun readPacket(inp: InputStream): ByteArray {
        val h = readExact(inp, 4)
        val n = ((h[0].toInt() and 0xFF) shl 24) or ((h[1].toInt() and 0xFF) shl 16) or
                ((h[2].toInt() and 0xFF) shl 8) or (h[3].toInt() and 0xFF)
        if (n > 512 * 1024 * 1024) throw IOException("包过大: $n")
        if (n == 0) return ByteArray(0)
        return readExact(inp, n)
    }

    fun writePacket(out: OutputStream, payload: ByteArray) {
        val n = payload.size
        // 长度头与载荷合并为一次 write：避免 TCP_NODELAY 下拆成 2 个 TLS 记录与 2 个 TCP 分段
        val buf = ByteArray(4 + n)
        buf[0] = ((n ushr 24) and 0xFF).toByte()
        buf[1] = ((n ushr 16) and 0xFF).toByte()
        buf[2] = ((n ushr 8) and 0xFF).toByte()
        buf[3] = (n and 0xFF).toByte()
        System.arraycopy(payload, 0, buf, 4, n)
        out.write(buf)
        out.flush()
    }

    /** 一次写出多条消息（如 mm+md+mu+ack），合并成单个 TLS 记录降低往返与包头开销。 */
    fun writePackets(out: OutputStream, payloads: List<ByteArray>) {
        if (payloads.isEmpty()) return
        if (payloads.size == 1) {
            writePacket(out, payloads[0])
            return
        }
        var total = 0
        for (p in payloads) total += 4 + p.size
        val buf = ByteArray(total)
        var off = 0
        for (p in payloads) {
            val n = p.size
            buf[off] = ((n ushr 24) and 0xFF).toByte()
            buf[off + 1] = ((n ushr 16) and 0xFF).toByte()
            buf[off + 2] = ((n ushr 8) and 0xFF).toByte()
            buf[off + 3] = (n and 0xFF).toByte()
            System.arraycopy(p, 0, buf, off + 4, n)
            off += 4 + n
        }
        out.write(buf)
        out.flush()
    }

    fun u16(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xFF) shl 8) or (b[off + 1].toInt() and 0xFF)

    fun u32(b: ByteArray, off: Int): Long =
        ((b[off].toInt() and 0xFF).toLong() shl 24) or ((b[off + 1].toInt() and 0xFF).toLong() shl 16) or
        ((b[off + 2].toInt() and 0xFF).toLong() shl 8) or (b[off + 3].toInt() and 0xFF).toLong()
}
