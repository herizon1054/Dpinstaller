package tw.c4tools.installer.adb

import java.io.File
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher

/**
 * ADB 認證用的 RSA 2048 金鑰。
 *
 * - 私鑰以 PKCS#8 DER、公鑰以 X.509 DER 存在 app 私有目錄（filesDir），不會離開手機。
 * - AUTH TOKEN（20 bytes）的簽章方式和 adb 主機端相同：把 token 當成「已經算好的 SHA-1 雜湊」，
 *   前面接上 SHA-1 DigestInfo 前綴，再做 RSA PKCS#1 v1.5 簽章（block type 1）。
 * - 公鑰以 Android adb 的 RSAPublicKey 二進位結構編碼後 base64，即 adb_keys 檔案裡每一行的格式。
 *
 * 不依賴 Android API。java.util.Base64 在 Android API 26 才有，所以 base64 自己實作（encodeBase64）。
 */
class AdbCrypto private constructor(val keyPair: KeyPair) {

    /** 對 AUTH TOKEN 簽章，回傳 256 bytes 簽章。 */
    fun sign(token: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.ENCRYPT_MODE, keyPair.private)
        cipher.update(SHA1_DIGEST_INFO_PREFIX)
        return cipher.doFinal(token)
    }

    /** adb_keys 格式的公鑰（base64 + 空格 + 註記），不含結尾 NUL。 */
    fun publicKeyLine(comment: String): String =
        encodeBase64(androidPublicKeyStruct(keyPair.public as RSAPublicKey)) + " " + comment

    /** AUTH RSAPUBLICKEY 封包的 payload：公鑰行 + NUL。 */
    fun publicKeyPayload(comment: String): ByteArray =
        (publicKeyLine(comment) + "\u0000").toByteArray(Charsets.US_ASCII)

    companion object {
        private const val KEY_BITS = 2048
        private const val MODULUS_BYTES = KEY_BITS / 8
        private const val MODULUS_WORDS = MODULUS_BYTES / 4

        /** ASN.1 DigestInfo 前綴（SHA-1），與 AOSP adb 的 RSA_sign(NID_sha1, ...) 相同。 */
        val SHA1_DIGEST_INFO_PREFIX = byteArrayOf(
            0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14,
        )

        /** 從 dir 讀取金鑰；不存在或讀取失敗就產生新的並寫回。回傳 (crypto, 是否為新產生)。 */
        fun loadOrCreate(dir: File): Pair<AdbCrypto, Boolean> {
            val priv = File(dir, "adbkey.pk8")
            val pub = File(dir, "adbkey.x509")
            if (priv.exists() && pub.exists()) {
                try {
                    val kf = KeyFactory.getInstance("RSA")
                    val privKey = kf.generatePrivate(PKCS8EncodedKeySpec(priv.readBytes()))
                    val pubKey = kf.generatePublic(X509EncodedKeySpec(pub.readBytes()))
                    return Pair(AdbCrypto(KeyPair(pubKey, privKey)), false)
                } catch (e: Exception) {
                    // 檔案損毀就重新產生
                }
            }
            val gen = KeyPairGenerator.getInstance("RSA")
            gen.initialize(KEY_BITS)
            val kp = gen.generateKeyPair()
            dir.mkdirs()
            priv.writeBytes(kp.private.encoded)
            pub.writeBytes(kp.public.encoded)
            return Pair(AdbCrypto(kp), true)
        }

        /** 單元測試用：直接包一組金鑰。 */
        fun fromKeyPair(kp: KeyPair) = AdbCrypto(kp)

        /**
         * Android adb 的公鑰結構（AOSP libcrypto_utils android_pubkey.c）：
         *   uint32 modulus_size_words (= 64)
         *   uint32 n0inv              (= -1 / n mod 2^32)
         *   uint8  modulus[256]       (little-endian)
         *   uint8  rr[256]            (= (2^2048)^2 mod n，little-endian)
         *   uint32 exponent
         */
        fun androidPublicKeyStruct(key: RSAPublicKey): ByteArray {
            val n = key.modulus
            val r32 = BigInteger.ONE.shiftLeft(32)
            val n0inv = r32.subtract(n.mod(r32).modInverse(r32))
            val rr = BigInteger.ONE.shiftLeft(KEY_BITS).pow(2).mod(n)

            val bb = ByteBuffer.allocate(4 + 4 + MODULUS_BYTES * 2 + 4).order(ByteOrder.LITTLE_ENDIAN)
            bb.putInt(MODULUS_WORDS)
            bb.putInt(n0inv.toInt())
            bb.put(toLittleEndian(n, MODULUS_BYTES))
            bb.put(toLittleEndian(rr, MODULUS_BYTES))
            bb.putInt(key.publicExponent.toInt())
            return bb.array()
        }

        private fun toLittleEndian(v: BigInteger, len: Int): ByteArray {
            val be = v.toByteArray() // big-endian，可能多一個 0x00 符號位元組
            val out = ByteArray(len)
            for (i in 0 until len) {
                val src = be.size - 1 - i
                out[i] = if (src >= 0) be[src] else 0
            }
            return out
        }

        private const val B64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

        /** 標準 base64（含 = 補齊、不換行）。自己實作以支援 API 24/25。 */
        fun encodeBase64(data: ByteArray): String {
            val sb = StringBuilder((data.size + 2) / 3 * 4)
            var i = 0
            while (i < data.size) {
                val b0 = data[i].toInt() and 0xff
                val b1 = if (i + 1 < data.size) data[i + 1].toInt() and 0xff else 0
                val b2 = if (i + 2 < data.size) data[i + 2].toInt() and 0xff else 0
                sb.append(B64[b0 shr 2])
                sb.append(B64[((b0 and 0x03) shl 4) or (b1 shr 4)])
                sb.append(if (i + 1 < data.size) B64[((b1 and 0x0f) shl 2) or (b2 shr 6)] else '=')
                sb.append(if (i + 2 < data.size) B64[b2 and 0x3f] else '=')
                i += 3
            }
            return sb.toString()
        }
    }
}
