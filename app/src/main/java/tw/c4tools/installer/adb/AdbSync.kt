package tw.c4tools.installer.adb

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * ADB sync 協定（"sync:" 服務，也就是 adb push / pull 用的那一套），v1 指令。
 * 對照 AOSP adb/file_sync_protocol.h：
 *   每個請求 = 4 bytes id + uint32 長度（little-endian）+ 資料
 *   STAT path        → "STAT" mode size mtime（各 uint32）
 *   SEND "path,mode" → DATA len bytes … → DONE mtime → 裝置回 OKAY 0 或 FAIL len msg
 *   RECV path        → 裝置回 DATA len bytes … DONE 0，或 FAIL len msg
 *   QUIT 0           → 裝置關閉 stream
 * 不依賴 Android API。
 */
class AdbSync(conn: AdbConnection, private val timeoutMs: Long = 20000) : AutoCloseable {
    private val stream = conn.openStream("sync:", timeoutMs)
    private val maxWrite = conn.maxData
    private val out = ByteArrayOutputStream()

    data class Stat(val mode: Int, val size: Long, val mtime: Long) {
        val exists get() = mode != 0
        override fun toString() = "mode=0%s size=%d mtime=%d".format(Integer.toOctalString(mode), size, mtime)
    }

    private fun id(s: String) = s.toByteArray(Charsets.US_ASCII)

    private fun req(idStr: String, len: Int) {
        out.write(id(idStr))
        out.write(le32(len))
        if (out.size() >= maxWrite) flushFull()
    }

    private fun put(data: ByteArray, off: Int = 0, len: Int = data.size) {
        out.write(data, off, len)
        if (out.size() >= maxWrite) flushFull()
    }

    /** 送出緩衝中滿 maxWrite 的部分（像電腦端 adb 一樣把多個 sync 訊息塞進同一個 WRTE）。 */
    private fun flushFull() {
        val all = out.toByteArray()
        var off = 0
        while (all.size - off >= maxWrite) {
            stream.write(all.copyOfRange(off, off + maxWrite), timeoutMs)
            off += maxWrite
        }
        out.reset()
        out.write(all, off, all.size - off)
    }

    private fun flush() {
        if (out.size() == 0) return
        val all = out.toByteArray()
        out.reset()
        stream.write(all, timeoutMs)
    }

    private fun readHeader(): Pair<String, Int> {
        val h = stream.readExactly(8, timeoutMs)
        val idStr = String(h, 0, 4, Charsets.US_ASCII)
        val v = ByteBuffer.wrap(h, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
        return Pair(idStr, v)
    }

    private fun failMessage(len: Int): String =
        String(stream.readExactly(len.coerceIn(0, 64 * 1024), timeoutMs), Charsets.UTF_8)

    fun stat(path: String): Stat {
        val p = path.toByteArray(Charsets.UTF_8)
        req("STAT", p.size); put(p); flush()
        val r = stream.readExactly(16, timeoutMs)
        val idStr = String(r, 0, 4, Charsets.US_ASCII)
        if (idStr != "STAT") throw AdbException("STAT 回應不正確：$idStr")
        val bb = ByteBuffer.wrap(r, 4, 12).order(ByteOrder.LITTLE_ENDIAN)
        return Stat(bb.int, bb.int.toLong() and 0xffffffffL, bb.int.toLong() and 0xffffffffL)
    }

    /** 上傳 data 到 path。mode 是權限（例如 0644）。 */
    fun push(path: String, data: ByteArray, mode: Int = "644".toInt(8), mtime: Long = System.currentTimeMillis() / 1000) {
        val spec = "$path,${0x8000 or mode}".toByteArray(Charsets.UTF_8) // S_IFREG | mode，與電腦端 adb 相同
        req("SEND", spec.size); put(spec)
        var off = 0
        while (off < data.size) {
            val n = minOf(SYNC_DATA_MAX, data.size - off)
            req("DATA", n); put(data, off, n)
            off += n
        }
        req("DONE", mtime.toInt())
        flush()
        val (idStr, len) = readHeader()
        when (idStr) {
            "OKAY" -> return
            "FAIL" -> throw AdbException("push 失敗：" + failMessage(len))
            else -> throw AdbException("push 回應不正確：$idStr")
        }
    }

    /** 下載 path 的完整內容。 */
    fun pull(path: String): ByteArray {
        val p = path.toByteArray(Charsets.UTF_8)
        req("RECV", p.size); put(p); flush()
        val buf = ByteArrayOutputStream()
        while (true) {
            val (idStr, len) = readHeader()
            when (idStr) {
                "DATA" -> {
                    if (len < 0 || len > SYNC_DATA_MAX) throw AdbException("pull：DATA 長度不合理 $len")
                    buf.write(stream.readExactly(len, timeoutMs))
                }
                "DONE" -> return buf.toByteArray()
                "FAIL" -> throw AdbException("pull 失敗：" + failMessage(len))
                else -> throw AdbException("pull 回應不正確：$idStr")
            }
        }
    }

    /** 送 QUIT 並關閉 stream。 */
    override fun close() {
        try {
            req("QUIT", 0); flush()
            stream.readUntilClose(3000)
        } catch (_: Exception) {
        } finally {
            stream.close()
        }
    }

    companion object {
        /** 單一 DATA 區塊上限（AOSP SYNC_DATA_MAX）。 */
        const val SYNC_DATA_MAX = 64 * 1024

        fun le32(v: Int): ByteArray = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array()
    }
}
