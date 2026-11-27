package ratdesk.protocol

import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** 与 PC 端一致的口令派生 / HMAC / 证书指纹。 */
object Crypto {

    const val PBKDF_ITERS = 200_000      // ratdesk.py: PBKDF_ITERS = 200_000

    /** key = PBKDF2-HMAC-SHA256(password, salt, 200000, 32 字节)。 */
    fun deriveKey(password: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(password.toCharArray(), salt, PBKDF_ITERS, 256)
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(spec).encoded
    }

    fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(javax.crypto.spec.SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    fun hmacHex(key: ByteArray, data: ByteArray): String =
        toHex(hmacSha256(key, data))

    fun sha256(b: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(b)

    fun sha256Hex(b: ByteArray): String = toHex(sha256(b))

    fun toHex(b: ByteArray): String {
        val sb = StringBuilder(b.size * 2)
        for (x in b) {
            sb.append("0123456789abcdef"[(x.toInt() ushr 4) and 0xF])
            sb.append("0123456789abcdef"[x.toInt() and 0xF])
        }
        return sb.toString()
    }

    fun fromHex(s: String): ByteArray {
        val out = ByteArray(s.length / 2)
        for (i in out.indices) {
            out[i] = s.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return out
    }
}
