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
        val h = byteArrayOf(
            ((payload.size ushr 24) and 0xFF).toByte(),
            ((payload.size ushr 16) and 0xFF).toByte(),
            ((payload.size ushr 8) and 0xFF).toByte(),
            (payload.size and 0xFF).toByte())
        out.write(h)
        out.write(payload)
        out.flush()
    }

    fun u16(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xFF) shl 8) or (b[off + 1].toInt() and 0xFF)

    fun u32(b: ByteArray, off: Int): Long =
        ((b[off].toInt() and 0xFF).toLong() shl 24) or ((b[off + 1].toInt() and 0xFF).toLong() shl 16) or
        ((b[off + 2].toInt() and 0xFF).toLong() shl 8) or (b[off + 3].toInt() and 0xFF).toLong()
}
