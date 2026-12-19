package tw.c4tools.installer.adb

import tw.c4tools.installer.c4.Dev
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** 傳輸層抽象：USB bulk 端點（app 內）或 TCP socket（單元測試用假 adbd）。 */
interface AdbTransport {
    /** OUT 端點的 max packet size，用來判斷要不要補送零長度封包（ZLP）。 */
    val maxPacketSize: Int

    /** 寫出 data[0, len)。回傳實際寫出 bytes，<0 代表失敗。 */
    fun write(data: ByteArray, len: Int, timeoutMs: Int): Int

    /** 最多讀 len bytes 到 buf。回傳讀到的 bytes（0 = 收到 ZLP），<0 代表逾時或錯誤。 */
    fun read(buf: ByteArray, len: Int, timeoutMs: Int): Int

    fun close()
}

fun interface AdbLogger {
    fun log(line: String)
}

open class AdbException(message: String) : IOException(message)

/** v0.6：要送的 OPEN（服務名稱／shell 指令）比對方 adbd 一次能收的 maxdata 還長。沒有送出任何東西。 */
class AdbPayloadTooLong(val bytes: Int, val max: Int) : AdbException("指令太長（$bytes bytes），超過 ${Dev.n} 的 adbd 一次能收的 $max bytes；沒有送出")

/** 認證走了哪條路（寫進報告）。 */
enum class AuthPath(val label: String) {
    NOT_STARTED("尚未連線"),
    NONE("不需認證（送出 CNXN 後直接收到 CNXN）"),
    SIGNATURE_ACCEPTED("需認證，簽章直接通過（${Dev.n} 已認得這把金鑰）"),
    PUBKEY_ACCEPTED("需認證，簽章不被接受 → 送公鑰 → 被允許"),
    PUBKEY_TIMEOUT("需認證，送出公鑰後沒有被允許（逾時）"),
    SIGNATURE_TIMEOUT("需認證，送出簽章後沒有回應（逾時）"),
    PUBKEY_REJECTED("需認證，公鑰被拒絕"),
    NO_RESPONSE("CNXN 完全沒有回應"),
}

/** 連線統計：每次診斷都會寫進報告。 */
class AdbStats {
    val packetsSent = AtomicLong()
    val packetsRecv = AtomicLong()
    val bytesSent = AtomicLong()
    val bytesRecv = AtomicLong()
    val bulkReads = AtomicLong()
    val bulkReadNoData = AtomicLong()
    val bulkWrites = AtomicLong()
    val zlpRecv = AtomicLong()
    val zlpSent = AtomicLong()
    val resyncDroppedBytes = AtomicLong()
    val unroutedPackets = AtomicLong()
    val lateCloses = AtomicLong()

    override fun toString(): String =
        "送出封包 ${packetsSent.get()} 個（${bytesSent.get()} bytes，bulk 寫入 ${bulkWrites.get()} 次，ZLP ${zlpSent.get()} 次）；" +
            "收到封包 ${packetsRecv.get()} 個（${bytesRecv.get()} bytes，bulk 讀取 ${bulkReads.get()} 次，" +
            "其中無資料/逾時 ${bulkReadNoData.get()} 次，ZLP ${zlpRecv.get()} 次）；" +
            "重新對齊丟棄 ${resyncDroppedBytes.get()} bytes；無對應 stream 的封包 ${unroutedPackets.get()} 個；晚到的重複 CLSE ${lateCloses.get()} 個"
}

/**
 * 最小的 ADB 主機端實作（相當於電腦上的 adb server 對單一裝置的那一段）。
 *
 * 流程：CNXN →（AUTH TOKEN → AUTH SIGNATURE → 必要時 AUTH RSAPUBLICKEY）→ CNXN 回覆
 *      → OPEN "<service>" → OKAY → WRTE…（雙向，每個 WRTE 都要等對方 OKAY）→ CLSE
 *
 * 執行緒模型：一條背景讀取執行緒解析封包，依 arg1（我方 local id）分送到各 stream 的佇列；
 * CNXN / AUTH 與連線前的封包放進主佇列。connect() 與 stream 操作在呼叫端執行緒同步等待。
 * 不要在 UI 執行緒呼叫。
 */
class AdbConnection(
    private val transport: AdbTransport,
    private val crypto: AdbCrypto,
    private val logger: AdbLogger,
    private val publicKeyComment: String = "c4installer@android",
) {

    /** 單一 bulk transfer 的上限。Android API 28 以前 bulkTransfer 一次最多 16384 bytes。 */
    private val chunk = 16384

    private val mainQueue = LinkedBlockingQueue<AdbMessage>()
    private val streams = ConcurrentHashMap<Int, AdbStream>()

    /** 最近關閉的 local id。comma 的 adbd 每個 stream 會回 2–3 次 CLSE（第一次實測），晚到的 CLSE 只計數、不寫日誌。 */
    private val recentlyClosed = object : LinkedHashMap<Int, Boolean>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, Boolean>?) = size > 256
    }
    private fun markClosed(localId: Int) = synchronized(recentlyClosed) { recentlyClosed[localId] = true }
    private fun wasClosed(localId: Int) = synchronized(recentlyClosed) { recentlyClosed.containsKey(localId) }
    /** 由裝置主動開啟的通道（adb reverse 用），key = 我方 local id。 */
    private val channels = ConcurrentHashMap<Int, AdbChannel>()

    /**
     * 裝置主動送 OPEN 時（例如 C4 上的程式連到 adb reverse 開的埠）要怎麼處理。
     * 回傳 true = 接受（連線層會回 OKAY 並建立 [AdbChannel] 交給 [onChannel]）；false = 回 CLSE 拒絕。
     * 在讀取執行緒呼叫，不可以做耗時工作。沒設定時一律拒絕。
     */
    @Volatile var incomingOpenFilter: ((destination: String) -> Boolean)? = null
    /** 接受的通道交給誰處理（會在另一條執行緒呼叫，可以阻塞）。 */
    @Volatile var onChannel: ((AdbChannel) -> Unit)? = null
    private val channelExecutor = java.util.concurrent.Executors.newCachedThreadPool { r ->
        Thread(r, "adb-channel").apply { isDaemon = true }
    }
    @Volatile private var running = false
    private var readerThread: Thread? = null

    var peerVersion = 0; private set
    var peerMaxData = 0; private set
    var maxData = AdbMessage.MAX_PAYLOAD_V1; private set
    var banner = ""; private set
    @Volatile var connected = false; private set
    var authPath = AuthPath.NOT_STARTED; private set
    var cnxnRetried = false; private set
    /** 上一次 connect() 從送出 CNXN 到收到 CNXN 的時間（ms）。 */
    var lastConnectMs = 0L; private set

    val stats = AdbStats()

    /** 封包追蹤：每個封包額外印出 24 bytes 標頭與 payload 開頭的十六進位。 */
    @Volatile var traceHex = false
    /** 追蹤時 payload 印出的 bytes 數。 */
    @Volatile var tracePayloadBytes = 32
    /** 大量資料傳輸時暫時不逐一記錄 WRTE/OKAY（統計照樣累計）。 */
    @Volatile var quietData = false

    @Volatile private var lastSendNanos = 0L
    @Volatile private var lastRecvNanos = 0L

    private val nextLocalId = AtomicInteger(1)

    // ---------------------------------------------------------------- 讀取執行緒

    fun startReader() {
        if (running) return
        running = true
        val t = Thread({ readLoop() }, "adb-usb-reader")
        t.isDaemon = true
        readerThread = t
        t.start()
    }

    private fun readLoop() {
        val mps = transport.maxPacketSize.coerceAtLeast(64)
        val readBuf = ByteArray(chunk)
        var stream = ByteArray(0)
        while (running) {
            // 算出還差多少 bytes 才能組出下一個完整封包，向上取整到 max packet size，
            // 這樣「payload 剛好是 maxPacket 倍數、裝置沒送 ZLP」時也不會卡住。
            val need = bytesNeeded(stream)
            val req = minOf(chunk, roundUp(need, mps))
            val n = try { transport.read(readBuf, req, 500) } catch (e: Exception) { -1 }
            if (!running) break
            stats.bulkReads.incrementAndGet()
            if (n < 0) { stats.bulkReadNoData.incrementAndGet(); continue } // 逾時（沒有資料）或錯誤
            if (n == 0) {
                val z = stats.zlpRecv.incrementAndGet()
                if (z <= 5 || z % 100 == 0L) logger.log("<< (ZLP 零長度封包 #$z)")
                continue
            }
            stream = stream + readBuf.copyOf(n)
            // 解析所有完整封包
            while (true) {
                if (stream.size < AdbMessage.HEADER_SIZE) break
                var h = validHeader(stream, 0)
                if (h == null) {
                    // 資料流錯位（例如上一個連線殘留的半截資料）：往後逐 byte 找下一個合法標頭
                    var skip = 1
                    while (skip + AdbMessage.HEADER_SIZE <= stream.size && validHeader(stream, skip) == null) skip++
                    val found = skip + AdbMessage.HEADER_SIZE <= stream.size
                    val drop = if (found) skip else maxOf(0, stream.size - (AdbMessage.HEADER_SIZE - 1))
                    if (drop == 0) break
                    logger.log("!! 標頭不合法，丟棄 $drop bytes 重新對齊: " + AdbMessage.hex(stream, 0, minOf(drop, 32)))
                    stats.resyncDroppedBytes.addAndGet(drop.toLong())
                    stream = stream.copyOfRange(drop, stream.size)
                    if (!found) break
                    h = validHeader(stream, 0) ?: break
                }
                val total = AdbMessage.HEADER_SIZE + h[3]
                if (stream.size < total) break
                val header = stream.copyOfRange(0, AdbMessage.HEADER_SIZE)
                val payload = stream.copyOfRange(AdbMessage.HEADER_SIZE, total)
                stream = stream.copyOfRange(total, stream.size)
                val msg = AdbMessage(h[0], h[1], h[2], payload)
                if (peerVersion in 1 until AdbMessage.A_VERSION_SKIP_CHECKSUM &&
                    AdbMessage.checksum(payload) != h[4]) {
                    logger.log("!! checksum 不符（舊版協定才會檢查）")
                }
                stats.packetsRecv.incrementAndGet()
                stats.bytesRecv.addAndGet(total.toLong())
                logRecv(msg, header)
                route(msg)
            }
        }
    }

    private fun logRecv(msg: AdbMessage, header: ByteArray) {
        // 已關閉 stream 的重複 CLSE（comma adbd 會送 2–3 次）不寫日誌，只在 route() 計數
        if (msg.command == AdbMessage.A_CLSE && streams[msg.arg1] == null && channels[msg.arg1] == null && wasClosed(msg.arg1)) return
        val now = System.nanoTime()
        val sinceSend = if (lastSendNanos != 0L) (now - lastSendNanos) / 1e6 else -1.0
        val sinceRecv = if (lastRecvNanos != 0L) (now - lastRecvNanos) / 1e6 else -1.0
        lastRecvNanos = now
        if (quietData && msg.command in DATA_CMDS) return
        logger.log("<< " + msg.describe() + String.format(" [距上次送出 %.1fms，距上次收到 %.1fms]", sinceSend, sinceRecv))
        if (traceHex) logHex("<<", header, msg.payload)
    }

    private fun logHex(dir: String, header: ByteArray, payload: ByteArray) {
        val sb = StringBuilder("   $dir hdr=").append(AdbMessage.hex(header))
        if (payload.isNotEmpty()) {
            sb.append(" | data[0..${minOf(payload.size, tracePayloadBytes)}]=")
                .append(AdbMessage.hex(payload, 0, tracePayloadBytes))
        }
        logger.log(sb.toString())
    }

    /** 依 arg1（我方 local id）把 stream 相關封包分送到對應 stream；其餘放主佇列。 */
    private fun route(msg: AdbMessage) {
        when (msg.command) {
            AdbMessage.A_OKAY, AdbMessage.A_WRTE, AdbMessage.A_CLSE -> {
                val ch = channels[msg.arg1]
                if (ch != null) { ch.deliver(msg); return }
                val s = streams[msg.arg1]
                if (s != null) { s.inbox.put(msg); return }
                if (connected && msg.command == AdbMessage.A_CLSE && wasClosed(msg.arg1)) {
                    stats.lateCloses.incrementAndGet()
                    return
                }
                if (connected) {
                    stats.unroutedPackets.incrementAndGet()
                    logger.log("-- 收到不屬於任何開啟中 stream 的 ${AdbMessage.commandName(msg.command)}（local=${msg.arg1}），略過")
                    return
                }
                mainQueue.put(msg)
            }
            AdbMessage.A_CNXN -> {
                if (connected) {
                    // 已連線狀態下又收到 CNXN：adbd 重設了這條連線，所有 stream 都失效
                    connected = false
                    for (s in streams.values) s.inbox.put(msg)
                    for (c in channels.values) c.deliver(AdbMessage(AdbMessage.A_CLSE, 0, c.localId))
                }
                mainQueue.put(msg)
            }
            AdbMessage.A_OPEN -> {
                if (connected && msg.arg0 != 0 && msg.arg1 == 0) handleIncomingOpen(msg) else mainQueue.put(msg)
            }
            else -> mainQueue.put(msg)
        }
    }

    /** 裝置主動 OPEN：在讀取執行緒只做登記，回覆封包交給另一條執行緒送，避免讀取執行緒被 USB 寫入卡住。 */
    private fun handleIncomingOpen(msg: AdbMessage) {
        val dest = String(msg.payload, Charsets.UTF_8).trimEnd('\u0000')
        val remote = msg.arg0
        val accept = try { incomingOpenFilter?.invoke(dest) == true } catch (_: Exception) { false }
        if (!accept) {
            logger.log("-- 裝置要求開啟「$dest」（remote=$remote），不在允許清單，拒絕")
            channelExecutor.execute { try { send(AdbMessage(AdbMessage.A_CLSE, 0, remote)) } catch (_: Exception) {} }
            return
        }
        val localId = nextLocalId.getAndIncrement()
        val ch = AdbChannel(this, localId, remote, dest)
        channels[localId] = ch
        logger.log("-- 裝置開啟通道「$dest」：local=$localId remote=$remote")
        channelExecutor.execute {
            try {
                send(AdbMessage(AdbMessage.A_OKAY, localId, remote))
                onChannel?.invoke(ch) ?: ch.close()
            } catch (e: Exception) {
                logger.log("!! 通道 $localId 處理失敗：${e.javaClass.simpleName}: ${e.message}")
                ch.close()
            }
        }
    }

    internal fun unregisterChannel(localId: Int) { channels.remove(localId); markClosed(localId) }

    /** 目前開著的反向通道數。 */
    fun openChannelCount(): Int = channels.size

    /** magic 正確、指令是已知的指令之一、長度合理，才當作合法標頭。 */
    private fun validHeader(buf: ByteArray, off: Int): IntArray? {
        val h = AdbMessage.parseHeader(buf, off) ?: return null
        if (AdbMessage.commandName(h[0]).startsWith("?")) return null
        if (h[3] < 0 || h[3] > 1024 * 1024) return null
        return h
    }

    private fun bytesNeeded(stream: ByteArray): Int {
        if (stream.size < AdbMessage.HEADER_SIZE) return AdbMessage.HEADER_SIZE - stream.size
        val h = validHeader(stream, 0) ?: return 1
        return (AdbMessage.HEADER_SIZE + h[3] - stream.size).coerceAtLeast(1)
    }

    private fun roundUp(v: Int, m: Int) = ((v + m - 1) / m) * m

    // ---------------------------------------------------------------- 送出

    @Synchronized
    fun send(msg: AdbMessage) {
        val header = msg.headerBytes()
        if (!(quietData && msg.command in DATA_CMDS)) {
            logger.log(">> " + msg.describe())
            if (traceHex) logHex(">>", header, msg.payload)
        }
        lastSendNanos = System.nanoTime()
        // 標頭和 payload 分兩次 bulk transfer：新版 adbd（functionfs）要求標頭單獨成一個 transfer。
        writeFully(header)
        if (msg.payload.isNotEmpty()) {
            writeFully(msg.payload)
            if (msg.payload.size % transport.maxPacketSize == 0) {
                // 長度剛好是 max packet size 的倍數時補一個零長度封包，讓裝置端知道這次傳輸結束。
                val r = transport.write(ByteArray(0), 0, 1000)
                stats.zlpSent.incrementAndGet()
                if (!quietData) logger.log(">> (ZLP 零長度封包, 結果=$r)")
            }
        }
        stats.packetsSent.incrementAndGet()
        stats.bytesSent.addAndGet((AdbMessage.HEADER_SIZE + msg.payload.size).toLong())
    }

    private fun writeFully(data: ByteArray) {
        var off = 0
        while (off < data.size) {
            val len = minOf(chunk, data.size - off)
            val part = if (off == 0 && len == data.size) data else data.copyOfRange(off, off + len)
            val n = transport.write(part, len, 2000)
            stats.bulkWrites.incrementAndGet()
            if (n <= 0) throw AdbException("USB 寫入失敗（bulkTransfer 回傳 $n，位移 $off/${data.size}）")
            off += n
        }
    }

    // ---------------------------------------------------------------- 連線與認證

    /**
     * 送出 CNXN 並完成認證。成功回傳裝置的 banner（例如 "device::ro.product.name=...;features=..."）。
     * 已連線時再呼叫一次，等於模擬電腦端 adb 重新連線（adbd 會重設這條連線、關掉所有 stream）。
     * @param authAcceptWaitMs 送出公鑰後，等待裝置端允許的時間。
     */
    fun connect(timeoutMs: Long = 5000, authAcceptWaitMs: Long = 60000): String {
        startReader()
        mainQueue.clear()
        val t0 = System.nanoTime()
        val bannerOut = "host::\u0000".toByteArray(Charsets.US_ASCII)
        send(AdbMessage(AdbMessage.A_CNXN, AdbMessage.A_VERSION, AdbMessage.MAX_PAYLOAD, bannerOut))

        var sentSignature = false
        var sentPublicKey = false
        cnxnRetried = false
        var deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            val left = deadline - System.currentTimeMillis()
            val msg = if (left > 0) mainQueue.poll(left, TimeUnit.MILLISECONDS) else null
            if (msg == null) {
                // v0.4：不再自動重送 CNXN。實測 comma 的 adbd 在同一個 USB 連線上收到第二個 CNXN 會卡死，
                // 之後手機和電腦都連不上，要重開 C4（或 systemctl restart adbd）才恢復。
                if (ALLOW_CNXN_RETRY && !sentSignature && !cnxnRetried) {
                    // 第一次沒回應：可能 adbd 還卡在上一個連線，重送一次 CNXN
                    cnxnRetried = true
                    logger.log("-- ${timeoutMs}ms 內沒有回應，重送一次 CNXN")
                    send(AdbMessage(AdbMessage.A_CNXN, AdbMessage.A_VERSION, AdbMessage.MAX_PAYLOAD, bannerOut))
                    deadline = System.currentTimeMillis() + timeoutMs
                    continue
                }
                val stage = when {
                    sentPublicKey -> {
                        authPath = AuthPath.PUBKEY_TIMEOUT
                        "已送出公鑰，等待裝置允許（${Dev.n} 沒有確認畫面時，需要把公鑰加進 adbd 讀取的 adb_keys）"
                    }
                    sentSignature -> { authPath = AuthPath.SIGNATURE_TIMEOUT; "已送出簽章，等待裝置回覆" }
                    else -> { authPath = AuthPath.NO_RESPONSE; "已送出 CNXN，裝置完全沒有回應" }
                }
                throw AdbException("逾時：$stage")
            }
            when (msg.command) {
                AdbMessage.A_CNXN -> {
                    peerVersion = msg.arg0
                    peerMaxData = msg.arg1
                    maxData = minOf(AdbMessage.MAX_PAYLOAD, if (peerMaxData > 0) peerMaxData else AdbMessage.MAX_PAYLOAD_V1)
                    banner = String(msg.payload, Charsets.UTF_8).trimEnd('\u0000')
                    authPath = when {
                        sentPublicKey -> AuthPath.PUBKEY_ACCEPTED
                        sentSignature -> AuthPath.SIGNATURE_ACCEPTED
                        else -> AuthPath.NONE
                    }
                    lastConnectMs = (System.nanoTime() - t0) / 1_000_000
                    connected = true
                    logger.log("-- 連線成功（$lastConnectMs ms）：版本=0x${AdbMessage.hex32(peerVersion)} maxdata=$peerMaxData（使用 $maxData）")
                    logger.log("-- 認證路徑：${authPath.label}")
                    logger.log("-- banner: $banner")
                    return banner
                }
                AdbMessage.A_AUTH -> {
                    if (msg.arg0 != AdbMessage.AUTH_TOKEN) {
                        logger.log("-- 未預期的 AUTH 型別 ${msg.arg0}，略過")
                        continue
                    }
                    if (!sentSignature) {
                        logger.log("-- 裝置要求認證（收到 ${msg.payload.size} bytes token），用本機金鑰簽章")
                        val sig = crypto.sign(msg.payload)
                        send(AdbMessage(AdbMessage.A_AUTH, AdbMessage.AUTH_SIGNATURE, 0, sig))
                        sentSignature = true
                        deadline = System.currentTimeMillis() + timeoutMs
                    } else if (!sentPublicKey) {
                        logger.log("-- 簽章未被接受（裝置不認得這把金鑰），改送公鑰")
                        send(AdbMessage(AdbMessage.A_AUTH, AdbMessage.AUTH_RSAPUBLICKEY, 0,
                            crypto.publicKeyPayload(publicKeyComment)))
                        sentPublicKey = true
                        logger.log("-- 已送出公鑰，等待裝置允許，最多 ${authAcceptWaitMs / 1000} 秒")
                        deadline = System.currentTimeMillis() + authAcceptWaitMs
                    } else {
                        authPath = AuthPath.PUBKEY_REJECTED
                        throw AdbException("裝置在收到公鑰後仍再次要求 token：公鑰被拒絕")
                    }
                }
                AdbMessage.A_STLS -> throw AdbException("裝置要求 TLS（無線 adb 才會用），這個測試 app 不支援")
                else -> logger.log("-- 連線前收到 ${AdbMessage.commandName(msg.command)}，可能是上一個連線殘留，略過")
            }
        }
    }

    /** banner 裡 features= 後面的清單。 */
    fun features(): List<String> =
        parseBanner(banner)["features"]?.split(',')?.filter { it.isNotEmpty() } ?: emptyList()

    // ---------------------------------------------------------------- stream

    /**
     * 開一個 stream（例如 "shell:ls"、"sync:"），等到裝置回 OKAY。
     * 被拒（OPEN 後直接收到 CLSE）或逾時會丟 AdbException。
     */
    fun openStream(service: String, timeoutMs: Long = 10000): AdbStream {
        if (!connected) throw AdbException("尚未連線")
        // v0.6：OPEN 的內容（服務名稱，shell: 就是整段指令）一次送出，不能切。
        // 超過對方 adbd 的 maxdata（AGNOS 18.4 的舊 adbd 只有 4096）會讓連線斷掉，所以送出前就擋下。
        val payload = "$service\u0000".toByteArray(Charsets.UTF_8)
        if (payload.size > maxData) throw AdbPayloadTooLong(payload.size, maxData)
        val localId = nextLocalId.getAndIncrement()
        val s = AdbStream(this, localId, service)
        streams[localId] = s
        try {
            send(AdbMessage(AdbMessage.A_OPEN, localId, 0, payload))
            s.awaitOpen(timeoutMs)
            logger.log("-- stream 已開啟：local=$localId remote=${s.remoteId}")
            return s
        } catch (e: Exception) {
            streams.remove(localId); markClosed(localId)
            throw e
        }
    }

    internal fun unregister(localId: Int) { streams.remove(localId); markClosed(localId) }

    internal fun log(line: String) = logger.log(line)

    /**
     * 送一個「回覆 OKAY / FAIL」型的服務請求（例如 reverse:forward:…），讀完整個回覆。
     * 成功回傳 OKAY 後面的內容（通常是空字串）；失敗丟 AdbException（含裝置給的訊息）。
     */
    fun serviceRequest(service: String, timeoutMs: Long = 10000): String {
        val s = openStream(service, timeoutMs)
        try {
            // adb 的慣例：先回 4 bytes 狀態（OKAY / FAIL），FAIL 後面接 4 位十六進位長度＋訊息。
            // 不等裝置關閉 stream（有的版本回完不會馬上關），讀到狀態就結束。
            val status = String(s.readExactly(4, timeoutMs), Charsets.US_ASCII)
            return when (status) {
                "OKAY" -> ""
                "FAIL" -> {
                    val msg = try {
                        val len = String(s.readExactly(4, timeoutMs), Charsets.US_ASCII).toInt(16)
                        String(s.readExactly(len, timeoutMs), Charsets.UTF_8)
                    } catch (_: Exception) { "" }
                    throw AdbException("裝置拒絕「$service」：${msg.ifBlank { "（沒有訊息）" }}")
                }
                else -> throw AdbException("「$service」回覆格式不明：$status")
            }
        } finally { s.close() }
    }

    /** v0.6：這個服務名稱能不能用一個 OPEN 送出（不超過對方 adbd 的 maxdata）。 */
    fun fitsOpen(service: String): Boolean = "$service\u0000".toByteArray(Charsets.UTF_8).size <= maxData

    /** 目前開著的 stream 數（給報告用）。 */
    fun openStreamCount(): Int = streams.size

    /**
     * 開一個 "shell:<cmd>" stream，收集全部輸出直到裝置關閉 stream。
     * @param onOutput 每收到一段輸出就呼叫（可用來即時顯示）
     */
    fun shell(cmd: String, timeoutMs: Long = 15000, onOutput: ((String) -> Unit)? = null): String {
        val s = openStream("shell:$cmd", timeoutMs)
        try {
            val out = s.readUntilClose(timeoutMs) { bytes -> onOutput?.invoke(String(bytes, Charsets.UTF_8)) }
            val text = String(out, Charsets.UTF_8)
            logger.log("-- 裝置關閉 stream ${s.localId}，輸出共 ${text.length} 字元")
            return text
        } finally {
            s.close()
        }
    }

    // ---------------------------------------------------------------- 關閉

    /** 乾淨關閉：對還開著的 stream 送 CLSE，停止讀取執行緒，最後關掉傳輸層（釋放 USB 介面）。 */
    fun close() {
        try {
            for (s in streams.values.toList()) {
                try { s.close() } catch (_: Exception) {}
            }
            streams.clear()
            for (c in channels.values.toList()) {
                try { c.close() } catch (_: Exception) {}
            }
            channels.clear()
        } finally {
            channelExecutor.shutdownNow()
            running = false
            connected = false
            try { readerThread?.join(1500) } catch (_: InterruptedException) {}
            readerThread = null
            transport.close()
            logger.log("-- 已關閉連線並釋放介面")
        }
    }

    /** 不乾淨關閉（只給穩定性測試用）：不送 CLSE，直接停止讀取並釋放介面，模擬 app 被強制停止。 */
    fun abortWithoutClose() {
        streams.clear()
        for (c in channels.values.toList()) c.deliver(AdbMessage(AdbMessage.A_CLSE, 0, c.localId))
        channels.clear()
        channelExecutor.shutdownNow()
        running = false
        connected = false
        try { readerThread?.join(1500) } catch (_: InterruptedException) {}
        readerThread = null
        transport.close()
        logger.log("-- 已直接釋放介面（刻意沒有送 CLSE）")
    }

    companion object {
        /** 是否允許在沒回應時重送 CNXN（comma adbd 會因此卡死，預設關閉）。 */
        @JvmStatic var ALLOW_CNXN_RETRY = false
        private val DATA_CMDS = setOf(AdbMessage.A_WRTE, AdbMessage.A_OKAY)

        /** 解析 "device::k=v;k=v;features=a,b" → map（含 "state" = device）。 */
        fun parseBanner(b: String): Map<String, String> {
            val m = LinkedHashMap<String, String>()
            val idx = b.indexOf("::")
            if (idx < 0) { m["state"] = b; return m }
            m["state"] = b.substring(0, idx)
            for (part in b.substring(idx + 2).split(';')) {
                if (part.isEmpty()) continue
                val eq = part.indexOf('=')
                if (eq < 0) m[part] = "" else m[part.substring(0, eq)] = part.substring(eq + 1)
            }
            return m
        }
    }
}

/**
 * 一條 ADB stream，由 AdbConnection.openStream() 建立。
 * 寫入：每個 WRTE 送出後等對方 OKAY 才送下一個（ADB 流量控制）。
 * 讀取：收到 WRTE 就回 OKAY，資料放進緩衝。
 */
class AdbStream internal constructor(
    private val conn: AdbConnection,
    val localId: Int,
    val service: String,
) {
    internal val inbox = LinkedBlockingQueue<AdbMessage>()
    var remoteId = 0; private set
    var closedByPeer = false; private set
    private var closedByUs = false
    private var ackPending = false
    private val rx = ByteArrayOutputStream()     // 新收到、還沒整理的資料
    private var rxBuf = ByteArray(0)             // 已整理的資料
    private var rxOff = 0

    /** readUntilClose 逾時前已收到的資料（給報告用）。 */
    var lastPartial: ByteArray = ByteArray(0); private set

    /** 處理一個屬於本 stream 的封包。 */
    private fun handle(msg: AdbMessage) {
        when (msg.command) {
            AdbMessage.A_CNXN -> throw AdbException("裝置重新送出 CNXN：adbd 已重設這條連線")
            AdbMessage.A_OKAY -> if (remoteId == 0) remoteId = msg.arg0 else ackPending = false
            AdbMessage.A_WRTE -> {
                if (remoteId == 0) remoteId = msg.arg0
                rx.write(msg.payload)
                // 流量控制：每個 WRTE 都要回 OKAY，裝置才會送下一段
                conn.send(AdbMessage(AdbMessage.A_OKAY, localId, remoteId))
            }
            AdbMessage.A_CLSE -> {
                if (remoteId == 0) throw AdbException("裝置拒絕開啟 stream（OPEN 後直接收到 CLSE），服務名稱可能不被支援")
                closedByPeer = true
            }
            else -> conn.log("-- stream 中收到未預期的 ${AdbMessage.commandName(msg.command)}")
        }
    }

    private fun poll(deadline: Long, what: () -> String) {
        val left = deadline - System.currentTimeMillis()
        val msg = (if (left > 0) inbox.poll(left, TimeUnit.MILLISECONDS) else null) ?: throw AdbException(what())
        handle(msg)
    }

    internal fun awaitOpen(timeoutMs: Long) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (remoteId == 0) poll(deadline) { "逾時：送出 OPEN 後裝置沒有回 OKAY" }
    }

    /** 送出資料：切成 ≤ maxData 的 WRTE，每個都等對方 OKAY。 */
    fun write(data: ByteArray, timeoutMs: Long = 10000) {
        var off = 0
        val max = conn.maxData
        while (off < data.size) {
            if (closedByPeer) throw AdbException("stream 已被裝置關閉，無法寫入")
            val n = minOf(max, data.size - off)
            ackPending = true
            conn.send(AdbMessage(AdbMessage.A_WRTE, localId, remoteId, data.copyOfRange(off, off + n)))
            val deadline = System.currentTimeMillis() + timeoutMs
            while (ackPending) {
                if (closedByPeer) throw AdbException("寫入途中 stream 被裝置關閉")
                poll(deadline) { "逾時：送出 WRTE 後 ${timeoutMs}ms 內沒有收到 OKAY" }
            }
            off += n
        }
    }

    private fun available(): Int = rxBuf.size - rxOff + rx.size()

    private fun compact() {
        if (rx.size() > 0) {
            rxBuf = rxBuf.copyOfRange(rxOff, rxBuf.size) + rx.toByteArray()
            rxOff = 0
            rx.reset()
        }
    }

    /** 讀剛好 n bytes（sync 協定用）。 */
    fun readExactly(n: Int, timeoutMs: Long = 10000): ByteArray {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (available() < n) {
            if (closedByPeer) throw AdbException("stream 被裝置關閉（還差 ${n - available()} bytes）")
            poll(deadline) { "逾時：等待 $n bytes，只收到 ${available()} bytes" }
        }
        compact()
        val out = rxBuf.copyOfRange(rxOff, rxOff + n)
        rxOff += n
        return out
    }

    /** 一直讀到裝置關閉 stream，回傳全部資料。逾時丟例外（呼叫端 close() 會送 CLSE）。 */
    fun readUntilClose(timeoutMs: Long, onData: ((ByteArray) -> Unit)? = null): ByteArray {
        val deadline = System.currentTimeMillis() + timeoutMs
        val all = ByteArrayOutputStream()
        compact()
        if (rxOff < rxBuf.size) {
            val rest = rxBuf.copyOfRange(rxOff, rxBuf.size)
            all.write(rest); onData?.invoke(rest)
        }
        rxBuf = ByteArray(0); rxOff = 0
        while (!closedByPeer) {
            try {
                poll(deadline) { "逾時：指令 ${timeoutMs / 1000} 秒內沒有結束（已收到 ${all.size() + rx.size()} bytes）" }
            } catch (e: AdbException) {
                all.write(rx.toByteArray()); rx.reset()
                lastPartial = all.toByteArray()
                throw e
            }
            if (rx.size() > 0) {
                val chunk = rx.toByteArray(); rx.reset()
                all.write(chunk)
                onData?.invoke(chunk)
            }
        }
        return all.toByteArray()
    }

    /** 乾淨關閉：對方還沒關就送 CLSE。 */
    fun close() {
        if (!closedByPeer && !closedByUs && remoteId != 0 && conn.connected) {
            closedByUs = true
            try { conn.send(AdbMessage(AdbMessage.A_CLSE, localId, remoteId)) } catch (_: Exception) {}
        }
        conn.unregister(localId)
    }
}
