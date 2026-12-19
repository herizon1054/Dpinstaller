package tw.c4tools.installer.net

import tw.c4tools.installer.c4.Dev
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import tw.c4tools.installer.adb.AdbChannel
import tw.c4tools.installer.adb.AdbConnection
import tw.c4tools.installer.adb.AdbException

/**
 * 讓 C4 經手機上網的 HTTP CONNECT 代理（設計文件 §5.4，方案 A2）。
 *
 *   C4: git → 127.0.0.1:18080（adbd 監聽，由 reverse:forward 開出來）
 *       adbd → OPEN "tcp:18080" → 手機（AdbConnection 收到，交給這裡）
 *   手機：讀 "CONNECT github.com:443 HTTP/1.1" → 用手機網路連過去 → 回 200 → 雙向轉送
 *   TLS 在 C4 和網站之間，手機看不到內容。
 *
 * 規則：只接受 CONNECT，而且只接受 [allowedPorts]（預設只有 443）。每個主機、位元組數都記錄。
 */
class ReverseProxy(
    private val conn: AdbConnection,
    private val log: (String) -> Unit,
    val port: Int = 18080,
    private val allowedPorts: Set<Int> = setOf(443),
    private val connector: (host: String, port: Int) -> Socket = ::defaultConnect,
) {
    class HostStat(val host: String) {
        val connections = AtomicInteger()
        val up = AtomicLong()
        val down = AtomicLong()
        val failures = AtomicInteger()
    }

    val hosts = ConcurrentHashMap<String, HostStat>()
    val active = AtomicInteger()
    val totalUp = AtomicLong()
    val totalDown = AtomicLong()
    @Volatile var running = false; private set
    @Volatile var lastError: String? = null; private set

    /** 送出 reverse:forward，成功後 C4 的 127.0.0.1:[port] 就通到手機。 */
    fun start() {
        conn.incomingOpenFilter = { dest -> running && dest == "tcp:$port" }
        conn.onChannel = { ch -> handle(ch) }
        running = true
        try {
            conn.serviceRequest("reverse:forward:tcp:$port;tcp:$port")
            log("-- 反向通道已開：${Dev.n} 的 127.0.0.1:$port → 手機代理")
        } catch (e: Exception) {
            running = false
            conn.incomingOpenFilter = null
            conn.onChannel = null
            lastError = e.message
            throw AdbException("無法開啟反向通道（E-PROXY）：${e.message}")
        }
    }

    /** 關掉 C4 上的監聽埠（best effort），不再接受新的連線。 */
    fun stop() {
        if (!running) return
        running = false
        try { if (conn.connected) conn.serviceRequest("reverse:killforward-all", 5000) } catch (e: Exception) {
            log("-- 關閉反向通道時：${e.message}")
        }
        conn.incomingOpenFilter = null
        conn.onChannel = null
    }

    fun summary(): String = buildString {
        append("代理：上傳 ${fmt(totalUp.get())}、下載 ${fmt(totalDown.get())}，進行中 ${active.get()} 條")
        for (h in hosts.values.sortedByDescending { it.down.get() }) {
            append("\n  ${h.host}：${h.connections.get()} 次連線，下載 ${fmt(h.down.get())}，上傳 ${fmt(h.up.get())}")
            if (h.failures.get() > 0) append("，失敗 ${h.failures.get()} 次")
        }
    }

    // ------------------------------------------------------------------

    internal fun handle(ch: AdbChannel) {
        active.incrementAndGet()
        var sock: Socket? = null
        var stat: HostStat? = null
        try {
            val (header, leftover) = readRequestHeader(ch) ?: return
            val first = header.substringBefore("\r\n").substringBefore('\n').trim()
            val parts = first.split(' ')
            if (parts.size < 2 || !parts[0].equals("CONNECT", ignoreCase = true)) {
                log("!! 代理拒絕（不是 CONNECT）：${first.take(80)}")
                reply(ch, "405 Method Not Allowed")
                return
            }
            val (host, p) = parseHostPort(parts[1]) ?: run {
                reply(ch, "400 Bad Request"); return
            }
            if (p !in allowedPorts) {
                log("!! 代理拒絕 $host:$p（只允許 ${allowedPorts.joinToString()}）")
                reply(ch, "403 Forbidden")
                return
            }
            stat = hosts.getOrPut(host) { HostStat(host) }
            stat.connections.incrementAndGet()
            sock = try { connector(host, p) } catch (e: Exception) {
                stat.failures.incrementAndGet()
                lastError = "連不到 $host:$p：${e.message}"
                log("!! 代理：手機連不到 $host:$p（${e.javaClass.simpleName}: ${e.message}）")
                reply(ch, "502 Bad Gateway")
                return
            }
            ch.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray(Charsets.US_ASCII))
            val out = sock.getOutputStream()
            if (leftover.isNotEmpty()) { out.write(leftover); out.flush(); stat.up.addAndGet(leftover.size.toLong()); totalUp.addAndGet(leftover.size.toLong()) }

            val s = sock
            val st = stat
            // 網站 → C4：另一條執行緒
            val down = Thread({
                val buf = ByteArray(64 * 1024)
                val input: InputStream = s.getInputStream()
                try {
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        if (n == 0) continue
                        ch.write(buf, 0, n)
                        st.down.addAndGet(n.toLong()); totalDown.addAndGet(n.toLong())
                    }
                } catch (_: Exception) {
                } finally {
                    ch.close()
                    try { s.shutdownOutput() } catch (_: Exception) {}
                }
            }, "proxy-down-${ch.localId}")
            down.isDaemon = true
            down.start()
            // C4 → 網站：這條執行緒
            try {
                while (true) {
                    val d = ch.read() ?: break
                    out.write(d)
                    out.flush()
                    st.up.addAndGet(d.size.toLong()); totalUp.addAndGet(d.size.toLong())
                }
            } catch (_: Exception) {
            }
            try { s.shutdownOutput() } catch (_: Exception) {}
            down.join(120_000)
        } catch (e: Exception) {
            log("!! 代理通道 ${ch.localId} 錯誤：${e.javaClass.simpleName}: ${e.message}")
        } finally {
            try { sock?.close() } catch (_: Exception) {}
            ch.close()
            active.decrementAndGet()
        }
    }

    private fun reply(ch: AdbChannel, status: String) {
        try {
            ch.write("HTTP/1.1 $status\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
        } catch (_: Exception) {}
    }

    /** 讀到空行為止（最多 8 KB）。回傳 (標頭文字, 標頭後面多讀到的位元組)。C4 先關掉時回傳 null。 */
    private fun readRequestHeader(ch: AdbChannel): Pair<String, ByteArray>? {
        var acc = ByteArray(0)
        while (true) {
            val d = ch.read(30_000) ?: return null
            acc += d
            val end = indexOf(acc, CRLFCRLF).let { if (it >= 0) it + 4 else indexOf(acc, LFLF).let { j -> if (j >= 0) j + 2 else -1 } }
            if (end > 0) return String(acc, 0, end, Charsets.ISO_8859_1) to acc.copyOfRange(end, acc.size)
            if (acc.size > 8192) { reply(ch, "431 Request Header Fields Too Large"); return null }
        }
    }

    companion object {
        private val CRLFCRLF = "\r\n\r\n".toByteArray()
        private val LFLF = "\n\n".toByteArray()

        fun defaultConnect(host: String, port: Int): Socket {
            val s = Socket()
            s.tcpNoDelay = true
            s.connect(InetSocketAddress(host, port), 15_000)
            return s
        }

        fun parseHostPort(hp: String): Pair<String, Int>? {
            val t = hp.trim()
            if (t.startsWith("[")) {   // [IPv6]:port
                val close = t.indexOf(']')
                if (close < 0) return null
                val port = t.substring(close + 1).removePrefix(":").toIntOrNull() ?: return null
                return t.substring(1, close) to port
            }
            val i = t.lastIndexOf(':')
            if (i <= 0) return null
            val port = t.substring(i + 1).toIntOrNull() ?: return null
            val host = t.substring(0, i)
            if (host.isBlank() || host.any { it.isWhitespace() }) return null
            return host to port
        }

        fun indexOf(a: ByteArray, pat: ByteArray): Int {
            outer@ for (i in 0..a.size - pat.size) {
                for (j in pat.indices) if (a[i + j] != pat[j]) continue@outer
                return i
            }
            return -1
        }

        fun fmt(b: Long): String = when {
            b >= 1L shl 30 -> "%.2f GB".format(b / 1073741824.0)
            b >= 1L shl 20 -> "%.1f MB".format(b / 1048576.0)
            b >= 1024 -> "%.0f KB".format(b / 1024.0)
            else -> "$b B"
        }
    }
}
