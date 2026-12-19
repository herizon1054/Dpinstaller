package tw.c4tools.installer.usb

import android.content.Context
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build

/** 連線前的手機端檢查（設計文件 §7.1）。 */
object UsbLink {
    const val C4_VID = 0x04d8
    const val C4_PID = 0x1234

    /**
     * 高通 EDL（緊急下載）模式的 USB ID：comma 4 是 3801:9008，comma 3/3X 是 05c6:9008
     * （取自 flash.comma.ai 原始碼）。這支 App 只「認出來」並告訴使用者怎麼辦，不在手機上刷 EDL。
     */
    val EDL_IDS = setOf(0x3801 to 0x9008, 0x05c6 to 0x9008)

    enum class Role { PHONE_IS_HOST, PHONE_IS_DEVICE, NOT_CONNECTED, UNKNOWN }
    class RoleInfo(val role: Role, val raw: String)

    /** 讀系統的黏性廣播 USB_STATE：connected=true 且 host_connected=false → 手機被當成裝置（E-ROLE）。 */
    fun phoneRole(ctx: Context): RoleInfo {
        return try {
            val f = IntentFilter("android.hardware.usb.action.USB_STATE")
            val i = if (Build.VERSION.SDK_INT >= 33) ctx.registerReceiver(null, f, Context.RECEIVER_EXPORTED) else ctx.registerReceiver(null, f)
            val ex = i?.extras ?: return RoleInfo(Role.UNKNOWN, "沒有 USB_STATE")
            val connected = ex.getBoolean("connected", false)
            val host = ex.getBoolean("host_connected", false)
            val raw = "connected=$connected host_connected=$host"
            when {
                host -> RoleInfo(Role.PHONE_IS_HOST, raw)
                connected -> RoleInfo(Role.PHONE_IS_DEVICE, raw)
                else -> RoleInfo(Role.NOT_CONNECTED, raw)
            }
        } catch (e: Exception) { RoleInfo(Role.UNKNOWN, "讀取失敗：${e.message}") }
    }

    fun findC4(usb: UsbManager): UsbDevice? {
        val all = usb.deviceList.values
        return all.firstOrNull { it.vendorId == C4_VID && it.productId == C4_PID }
            ?: all.firstOrNull { UsbAdbTransport.findAdbInterface(it) != null }
    }

    fun findEdl(usb: UsbManager): UsbDevice? =
        usb.deviceList.values.firstOrNull { (it.vendorId to it.productId) in EDL_IDS }

    fun describe(d: UsbDevice) = "%04x:%04x %s".format(d.vendorId, d.productId, d.productName ?: "")
}
