package tw.c4tools.installer.usb

import tw.c4tools.installer.c4.Dev
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.hardware.usb.UsbRequest
import android.os.Build
import java.nio.ByteBuffer
import tw.c4tools.installer.adb.AdbException
import tw.c4tools.installer.adb.AdbTransport

/** 用 Android USB Host API 的 bulk 端點實作 AdbTransport。 */
class UsbAdbTransport private constructor(
    private val conn: UsbDeviceConnection,
    private val intf: UsbInterface,
    private val epIn: UsbEndpoint,
    private val epOut: UsbEndpoint,
    private val log: (String) -> Unit,
) : AdbTransport {

    override val maxPacketSize: Int get() = epOut.maxPacketSize

    /** 第一次寫入失敗時跑一輪救援（v0.3），之後就不再重試，避免卡太久。 */
    @Volatile private var recoveryDone = false

    override fun write(data: ByteArray, len: Int, timeoutMs: Int): Int {
        val n = conn.bulkTransfer(epOut, data, len, timeoutMs)
        if (n >= 0 || recoveryDone || closed) return n
        recoveryDone = true
        log("!! bulkTransfer OUT 回傳 $n（$len bytes，逾時 $timeoutMs ms），開始救援嘗試")
        return recoverWrite(data, len)
    }

    private fun clearHalt(ep: UsbEndpoint): Int =
        // CLEAR_FEATURE(ENDPOINT_HALT)：bmRequestType=0x02（標準、端點），bRequest=0x01，wValue=0，wIndex=端點位址
        conn.controlTransfer(0x02, 0x01, 0, ep.address, null, 0, 1000)

    /** 讀取 GET_STATUS(端點)，bit0=1 代表端點被 halt（stall）。 */
    private fun endpointStatus(ep: UsbEndpoint): String {
        val b = ByteArray(2)
        val r = conn.controlTransfer(0x82, 0x00, 0, ep.address, b, 2, 1000)
        return if (r < 0) "讀取失敗($r)" else "0x%02x%02x（halt=${b[0].toInt() and 1}）".format(b[1], b[0])
    }

    private fun recoverWrite(data: ByteArray, len: Int): Int {
        log("-- 端點狀態：OUT=${endpointStatus(epOut)} IN=${endpointStatus(epIn)}")
        // R-A：先試著讀 IN，看 C4 是否先送了東西過來
        run {
            val buf = ByteArray(16384)
            val r = conn.bulkTransfer(epIn, buf, buf.size, 500)
            log("-- [A] 先讀 IN 500 ms：回傳 $r" + if (r > 0) "，前 24 bytes=" + buf.copyOf(minOf(r, 24)).joinToString(" ") { "%02x".format(it) } else "")
        }
        // R-B：清除兩個端點的 halt 再寫
        log("-- [B] CLEAR_FEATURE(ENDPOINT_HALT)：OUT=${clearHalt(epOut)} IN=${clearHalt(epIn)}")
        var n = conn.bulkTransfer(epOut, data, len, 3000)
        log("-- [B] 清 halt 後重寫：回傳 $n")
        if (n >= 0) return n
        // R-C：SET_INTERFACE alt 0（會重置端點的 data toggle）
        log("-- [C] setInterface(alt 0)：${conn.setInterface(intf)}")
        n = conn.bulkTransfer(epOut, data, len, 3000)
        log("-- [C] 重寫：回傳 $n")
        if (n >= 0) return n
        // R-D：放開再重新 claim 介面
        val rel = conn.releaseInterface(intf)
        val cl = conn.claimInterface(intf, true)
        log("-- [D] releaseInterface=$rel claimInterface=$cl")
        n = conn.bulkTransfer(epOut, data, len, 3000)
        log("-- [D] 重寫：回傳 $n")
        if (n >= 0) return n
        // R-E：非同步 UsbRequest，等 8 秒
        if (Build.VERSION.SDK_INT >= 26) {
            val req = UsbRequest()
            try {
                if (!req.initialize(conn, epOut)) {
                    log("-- [E] UsbRequest.initialize 失敗")
                } else {
                    val bb = ByteBuffer.allocate(len).put(data, 0, len); bb.flip()
                    val q = req.queue(bb)
                    val t0 = System.nanoTime()
                    val done = try { conn.requestWait(8000) } catch (e: Exception) { log("-- [E] requestWait：${e.javaClass.simpleName}"); null }
                    val ms = (System.nanoTime() - t0) / 1_000_000
                    if (done === req) {
                        log("-- [E] 非同步寫入完成（$ms ms），position=${bb.position()}")
                        return len
                    }
                    log("-- [E] 非同步寫入 queue=$q，$ms ms 內沒完成")
                    try { req.cancel() } catch (_: Exception) {}
                }
            } finally { try { req.close() } catch (_: Exception) {} }
        }
        // R-F：最後一次，用 10 秒逾時
        n = conn.bulkTransfer(epOut, data, len, 10000)
        log("-- [F] 10 秒逾時重寫：回傳 $n")
        if (n < 0) log("!! 救援全部失敗：${Dev.n} 的 adbd 沒有在 OUT 端點收資料，原因要看 ${Dev.n} 端紀錄（dmesg / journal）")
        log("-- 端點狀態（救援後）：OUT=${endpointStatus(epOut)} IN=${endpointStatus(epIn)}")
        return n
    }

    override fun read(buf: ByteArray, len: Int, timeoutMs: Int): Int =
        conn.bulkTransfer(epIn, buf, len, timeoutMs)

    @Volatile private var closed = false

    override fun close() {
        if (closed) return
        closed = true
        try { conn.releaseInterface(intf) } catch (_: Exception) {}
        try { conn.close() } catch (_: Exception) {}
    }

    companion object {
        /** 找出 ADB 介面（class 0xFF / subclass 0x42 / protocol 0x01）。 */
        fun findAdbInterface(device: UsbDevice): UsbInterface? {
            for (i in 0 until device.interfaceCount) {
                val itf = device.getInterface(i)
                if (itf.interfaceClass == UsbConstants.USB_CLASS_VENDOR_SPEC &&
                    itf.interfaceSubclass == 0x42 && itf.interfaceProtocol == 0x01) return itf
            }
            return null
        }

        /** 開啟裝置、claim ADB 介面、找出兩個 bulk 端點。需要先取得 USB 權限。 */
        fun open(manager: UsbManager, device: UsbDevice, log: (String) -> Unit): UsbAdbTransport {
            val itf = findAdbInterface(device)
                ?: throw AdbException("找不到 ADB 介面（class ff / subclass 42 / protocol 01）")
            var epIn: UsbEndpoint? = null
            var epOut: UsbEndpoint? = null
            for (e in 0 until itf.endpointCount) {
                val ep = itf.getEndpoint(e)
                if (ep.type != UsbConstants.USB_ENDPOINT_XFER_BULK) continue
                if (ep.direction == UsbConstants.USB_DIR_IN) epIn = ep else epOut = ep
            }
            if (epIn == null || epOut == null) throw AdbException("ADB 介面缺少 bulk IN/OUT 端點")
            val conn = manager.openDevice(device) ?: throw AdbException("openDevice 失敗（權限被拒或裝置已拔除）")
            if (!conn.claimInterface(itf, true)) {
                conn.close()
                throw AdbException("claimInterface 失敗（可能有別的 app 正在使用這個介面）")
            }
            log("-- 已 claim 介面 #${itf.id}，IN=0x%02x OUT=0x%02x maxPacket=%d/%d".format(
                epIn.address, epOut.address, epIn.maxPacketSize, epOut.maxPacketSize))
            // v0.3：連線前先清掉兩個端點的 halt，並把 IN 端殘留的資料讀乾淨
            log("-- 連線前 CLEAR_FEATURE(ENDPOINT_HALT)：OUT=%d IN=%d".format(
                conn.controlTransfer(0x02, 0x01, 0, epOut.address, null, 0, 1000),
                conn.controlTransfer(0x02, 0x01, 0, epIn.address, null, 0, 1000)))
            run {
                val buf = ByteArray(16384); var total = 0; var k = 0
                while (k++ < 20) { val r = conn.bulkTransfer(epIn, buf, buf.size, 100); if (r <= 0) break; total += r }
                log("-- 連線前清空 IN：讀到 $total bytes")
            }
            return UsbAdbTransport(conn, itf, epIn, epOut, log)
        }
    }
}
