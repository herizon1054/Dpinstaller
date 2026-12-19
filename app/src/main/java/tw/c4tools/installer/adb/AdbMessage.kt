package tw.c4tools.installer.adb

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * ADB 封包格式（對照 AOSP system/core/adb/protocol.txt 與 adb.h）。
 *
 * 每個封包 = 24 bytes 標頭 + 可選的 payload，全部 little-endian：
 *   uint32 command
 *   uint32 arg0
 *   uint32 arg1
 *   uint32 data_length
 *   uint32 data_check   （payload 每個 byte 加總；版本 >= 0x01000001 時 adbd 不檢查）
 *   uint32 magic        （command XOR 0xffffffff）
 *
 * 這個檔案不依賴任何 Android API，可以在一般 JVM 上做單元測試。
 */
class AdbMessage(
    val command: Int,
    val arg0: Int,
    val arg1: Int,
    val payload: ByteArray = EMPTY,
) {
    fun headerBytes(): ByteArray {
        val bb = ByteBuffer.allocate(HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(command)
        bb.putInt(arg0)
        bb.putInt(arg1)
        bb.putInt(payload.size)
        bb.putInt(checksum(payload))
        bb.putInt(command xor -1)
        return bb.array()
    }

    /** 給 log 用的一行摘要：指令、arg0、arg1、長度，以及 payload 開頭的可讀預覽。 */
    fun describe(): String {
        val sb = StringBuilder()
        sb.append(commandName(command))
        sb.append(" arg0=0x").append(hex32(arg0))
        sb.append(" arg1=0x").append(hex32(arg1))
        sb.append(" len=").append(payload.size)
        if (command == A_AUTH) sb.append(" (").append(authTypeName(arg0)).append(")")
        if (payload.isNotEmpty() && command != A_AUTH) {
            sb.append(" data=\"").append(preview(payload, 80)).append("\"")
        }
        return sb.toString()
    }

    companion object {
        const val HEADER_SIZE = 24

        // 指令代碼（ASCII 四字元，little-endian 讀成 int）
        const val A_SYNC = 0x434e5953
        const val A_CNXN = 0x4e584e43
        const val A_OPEN = 0x4e45504f
        const val A_OKAY = 0x59414b4f
        const val A_CLSE = 0x45534c43
        const val A_WRTE = 0x45545257
        const val A_AUTH = 0x48545541
        const val A_STLS = 0x534c5453

        // 協定版本
        const val A_VERSION_MIN = 0x01000000
        const val A_VERSION_SKIP_CHECKSUM = 0x01000001
        const val A_VERSION = A_VERSION_SKIP_CHECKSUM

        // AUTH 子型別（arg0）
        const val AUTH_TOKEN = 1
        const val AUTH_SIGNATURE = 2
        const val AUTH_RSAPUBLICKEY = 3

        /** 我們在 CNXN 宣告的最大 payload。實際用 min(我們, 裝置回報)。 */
        const val MAX_PAYLOAD = 256 * 1024
        /** 舊版 adbd（版本 0x01000000）的上限。 */
        const val MAX_PAYLOAD_V1 = 4096

        val EMPTY = ByteArray(0)

        fun checksum(data: ByteArray): Int {
            var sum = 0
            for (b in data) sum += (b.toInt() and 0xff)
            return sum
        }

        /**
         * 解析 24 bytes 標頭。回傳 (command, arg0, arg1, length)；
         * magic 不符時回傳 null（代表資料流錯位或收到雜訊）。
         */
        fun parseHeader(buf: ByteArray, offset: Int = 0): IntArray? {
            if (buf.size - offset < HEADER_SIZE) return null
            val bb = ByteBuffer.wrap(buf, offset, HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
            val cmd = bb.int
            val a0 = bb.int
            val a1 = bb.int
            val len = bb.int
            val check = bb.int
            val magic = bb.int
            if (magic != (cmd xor -1)) return null
            return intArrayOf(cmd, a0, a1, len, check)
        }

        fun commandName(cmd: Int): String = when (cmd) {
            A_SYNC -> "SYNC"
            A_CNXN -> "CNXN"
            A_OPEN -> "OPEN"
            A_OKAY -> "OKAY"
            A_CLSE -> "CLSE"
            A_WRTE -> "WRTE"
            A_AUTH -> "AUTH"
            A_STLS -> "STLS"
            else -> "?0x" + hex32(cmd)
        }

        fun authTypeName(t: Int): String = when (t) {
            AUTH_TOKEN -> "TOKEN"
            AUTH_SIGNATURE -> "SIGNATURE"
            AUTH_RSAPUBLICKEY -> "RSAPUBLICKEY"
            else -> "type=$t"
        }

        fun hex32(v: Int): String = String.format("%08x", v)

        /** 十六進位字串（每 byte 兩字元，每 4 bytes 一個空格，方便對照標頭欄位）。 */
        fun hex(b: ByteArray, off: Int = 0, len: Int = b.size - off): String {
            val n = minOf(len, b.size - off).coerceAtLeast(0)
            val sb = StringBuilder(n * 2 + n / 4)
            for (i in 0 until n) {
                if (i > 0 && i % 4 == 0) sb.append(' ')
                sb.append(String.format("%02x", b[off + i].toInt() and 0xff))
            }
            return sb.toString()
        }

        fun preview(data: ByteArray, max: Int): String {
            val n = minOf(data.size, max)
            val sb = StringBuilder()
            for (i in 0 until n) {
                val c = data[i].toInt() and 0xff
                when {
                    c == 0x0a -> sb.append("\\n")
                    c == 0x0d -> sb.append("\\r")
                    c == 0 -> sb.append("\\0")
                    c in 0x20..0x7e -> sb.append(c.toChar())
                    else -> sb.append('.')
                }
            }
            if (data.size > max) sb.append("…(+").append(data.size - max).append(")")
            return sb.toString()
        }
    }
}
