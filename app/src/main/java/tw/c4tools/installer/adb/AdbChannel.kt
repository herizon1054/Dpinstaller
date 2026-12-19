package tw.c4tools.installer.adb

import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/**
 * 由裝置主動開啟的 ADB 通道（adb reverse：C4 上的程式連到 127.0.0.1:<埠>，adbd 就送 OPEN 過來）。
 *
 * 和 [AdbStream] 不同的地方：
 * - 讀取執行緒只負責把封包放進佇列或釋放號誌，**絕不在讀取執行緒送封包**。
 * - 可以同時有一條執行緒在讀（[read]）、另一條在寫（[write]），給雙向轉送用。
 *
 * 流量控制（ADB 協定）：
 * - 裝置送 WRTE 後，要等我們回 OKAY 才會送下一個 → 我們在資料「真的交給下游」之後才回 OKAY，
 *   所以佇列裡最多只有一個未處理的 WRTE，不會無限制吃記憶體。
 * - 我們送 WRTE 後，要等裝置回 OKAY 才能送下一個 → 用號誌等。
 */
class AdbChannel internal constructor(
    private val conn: AdbConnection,
    val localId: Int,
    val remoteId: Int,
    val destination: String,
) {
    private val rxQueue = LinkedBlockingQueue<ByteArray>()
    private val okay = Semaphore(0)
    @Volatile var closedByPeer = false; private set
    @Volatile private var closed = false
    /** 上一次 [read] 交出去、還沒回 OKAY 的資料。 */
    @Volatile private var pendingAck = false

    @Volatile var bytesFromDevice = 0L; private set
    @Volatile var bytesToDevice = 0L; private set

    /** 讀取執行緒呼叫：只做排隊，不送封包。 */
    internal fun deliver(msg: AdbMessage) {
        when (msg.command) {
            AdbMessage.A_WRTE -> rxQueue.put(msg.payload)
            AdbMessage.A_OKAY -> okay.release()
            AdbMessage.A_CLSE -> {
                closedByPeer = true
                rxQueue.put(EOF)
                okay.release(1000) // 叫醒正在等 OKAY 的寫入端
            }
        }
    }

    /**
     * 讀下一段裝置送來的資料。回傳 null = 裝置已關閉通道。
     * 呼叫端處理完上一段之後才呼叫下一次；這時我們才回 OKAY 給裝置（背壓）。
     */
    fun read(timeoutMs: Long = Long.MAX_VALUE): ByteArray? {
        ackPrevious()
        val d = if (timeoutMs == Long.MAX_VALUE) rxQueue.take() else rxQueue.poll(timeoutMs, TimeUnit.MILLISECONDS)
            ?: throw AdbException("逾時：通道 $localId ${timeoutMs}ms 內沒有資料")
        if (d === EOF) { rxQueue.put(EOF); return null }
        bytesFromDevice += d.size
        pendingAck = true
        return d
    }

    /** 把上一段資料的 OKAY 送出去（read 下一段前、或關閉前呼叫）。 */
    fun ackPrevious() {
        if (pendingAck && !closed && !closedByPeer) {
            pendingAck = false
            conn.send(AdbMessage(AdbMessage.A_OKAY, localId, remoteId))
        } else pendingAck = false
    }

    /** 寫資料給裝置：切成 ≤ maxData 的 WRTE，每個都等 OKAY。裝置已關閉時丟例外。 */
    fun write(data: ByteArray, off: Int = 0, len: Int = data.size, timeoutMs: Long = 120000) {
        var p = off
        val end = off + len
        val max = conn.maxData
        while (p < end) {
            if (closedByPeer || closed) throw AdbException("通道 $localId 已關閉")
            val n = minOf(max, end - p)
            conn.send(AdbMessage(AdbMessage.A_WRTE, localId, remoteId, data.copyOfRange(p, p + n)))
            if (!okay.tryAcquire(timeoutMs, TimeUnit.MILLISECONDS)) throw AdbException("逾時：通道 $localId 送出 WRTE 後沒有收到 OKAY")
            if (closedByPeer) throw AdbException("通道 $localId 寫入途中被裝置關閉")
            bytesToDevice += n
            p += n
        }
    }

    /** 關閉通道（裝置還沒關就送 CLSE）。可以重複呼叫。 */
    fun close() {
        if (closed) return
        closed = true
        if (!closedByPeer && conn.connected) {
            try { conn.send(AdbMessage(AdbMessage.A_CLSE, localId, remoteId)) } catch (_: Exception) {}
        }
        rxQueue.put(EOF)
        okay.release(1000)
        conn.unregisterChannel(localId)
    }

    companion object {
        private val EOF = ByteArray(0)
    }
}
