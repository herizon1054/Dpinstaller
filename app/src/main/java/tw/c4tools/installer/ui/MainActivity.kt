package tw.c4tools.installer.ui
import tw.c4tools.installer.L

import tw.c4tools.installer.c4.Dev
import tw.c4tools.installer.c4.BackupInfo
import tw.c4tools.installer.c4.DeviceModel
import tw.c4tools.installer.c4.BranchPolicy
import tw.c4tools.installer.c4.BranchChoice
import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import tw.c4tools.installer.adb.AdbConnection
import tw.c4tools.installer.adb.AdbCrypto
import tw.c4tools.installer.adb.AdbLogger
import tw.c4tools.installer.c4.AgnosConsent
import tw.c4tools.installer.c4.AgnosPolicy
import tw.c4tools.installer.c4.AgnosSwapConsent
import tw.c4tools.installer.c4.AssetSource
import tw.c4tools.installer.c4.C4Session
import tw.c4tools.installer.c4.DevcheckResult
import tw.c4tools.installer.c4.DowngradeAck
import tw.c4tools.installer.c4.InstallJob
import tw.c4tools.installer.c4.InstallPlan
import tw.c4tools.installer.c4.JobStatus
import tw.c4tools.installer.c4.Preflight
import tw.c4tools.installer.c4.SlotClearConsent
import tw.c4tools.installer.c4.SpareInfo
import tw.c4tools.installer.net.ForkResolver
import tw.c4tools.installer.net.ReverseProxy
import tw.c4tools.installer.usb.UsbAdbTransport
import tw.c4tools.installer.usb.UsbLink

/**
 * OpenPilot安裝器主畫面（設計文件 §8：S0 首頁 → S1 連線 → S2 C4 資訊 → S3 選擇軟體 → S4 確認 → S5 安裝中
 * → S6 重開機與驗證 → S7 完成；S8 備份與還原）。單一 Activity，用程式碼換畫面。
 *
 * 執行緒：所有 ADB 動作都在 [worker]（單一執行緒，依序執行）；查 GitHub 在 [net]；畫面只在主執行緒改。
 */
class MainActivity : Activity() {

    companion object {
        const val ACTION_USB_PERMISSION = "tw.c4tools.installer.USB_PERMISSION"
        const val PROXY_PORT = 18080
        const val POLL_MS = 2000L
        /** v0.12：按下切換後按鈕停用的時間。 */
        const val SWITCH_GUARD_MS = 15000L
        const val APP_VERSION = "0.31"
        /** v0.21：作者 herizon1054（Merlin 提供）。 */
        const val AUTHOR = "herizon1054"
        const val COPYRIGHT = "© 2026 herizon1054"
        /** v0.28：圖示版權（Merlin 提供）。 */
        val ICON_COPYRIGHT: String get() = L.t("圖示版權：eFiniLan", "Icon copyright: eFiniLan")
        val PRESETS_DEFAULT = listOf("https://github.com/dragonpilot/dragonpilot/tree/pre-build", "commaai/release3", "commaai/nightly")
    }

    private lateinit var usb: UsbManager
    private lateinit var ui: Ui
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "c4-worker").apply { isDaemon = true } }
    private val net = Executors.newSingleThreadExecutor { r -> Thread(r, "c4-net").apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())
    private val logBuf = ArrayDeque<String>()
    private val assetSrc = AssetSource { name -> assets.open(name).use { it.readBytes() } }
    private val resolver = ForkResolver()

    private var crypto: AdbCrypto? = null
    @Volatile private var adb: AdbConnection? = null
    @Volatile private var adbDevice: UsbDevice? = null
    private var session: C4Session? = null
    private var job: InstallJob? = null
    @Volatile private var proxy: ReverseProxy? = null
    private var pre: Preflight? = null
        set(v) { field = v; if (v != null) Dev.model = v.device }   // v0.9：畫面和訊息用這台的機型
    private var branchChoice: BranchChoice? = null

    // S3/S4 的選擇
    private var target: ForkResolver.Target? = null
    private var refs: List<ForkResolver.Ref> = emptyList()
    /** v0.16：sha → 分支最後 commit 時間（epoch 秒）；查不到就是空的。 */
    private var branchDates: Map<String, Long> = emptyMap()
    private var resolved: ForkResolver.Resolved? = null
    private var plan: InstallPlan? = null
    /** v0.22：清槽畫面最後讀到的狀態還在跑（離開程式時擋下）。 */
    private var slotClearActive = false
    private var consent: AgnosConsent? = null
    private var forceAgnos = false
    /**
     * v0.10：只有確認頁給的同意（下載完自動刷）放在這裡；降版、下載後才發現要刷、重試這三個按鈕自己啟動，不經過自動開始。
     * v0.9 兩邊都會啟動同一個同意，按「降版」時送出兩次，第二次被擋下而誤報失敗。
     */
    @Volatile private var autoAgnos: AgnosConsent? = null
    /** v0.10：刷 AGNOS 一律暫停 openpilot（不再是選項），這裡只顯示說明。 */
    private fun pauseNote(u: Ui) = u.small(L.t("刷 AGNOS 時會暫停 openpilot，結束後自動恢復。", "openpilot is paused while AGNOS flashes, and resumes automatically when done."))

    private var screen = ""
    private var polling = false
    @Volatile private var pollBusy = false
    private var lastStatus: JobStatus? = null
    private var permissionCallback: ((Boolean) -> Unit)? = null

    // ------------------------------------------------------------------ 生命週期

    private var rootScroll: ScrollView? = null
    /** v0.11：等版面排好再捲到最下面。 */
    private fun scrollToBottom() { rootScroll?.let { sv -> sv.post { sv.getChildAt(0)?.let { sv.scrollTo(0, it.height) } } } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // v0.28：跟隨系統語言，非中文就用英文介面
        tw.c4tools.installer.L.en = !Locale.getDefault().language.equals("zh", ignoreCase = true)
        usb = getSystemService(Context.USB_SERVICE) as UsbManager
        val scroll = ScrollView(this).also { rootScroll = it }
        scroll.isFillViewport = true   // v0.24：讓首頁可以把「離開程式」頂到底部
        scroll.setBackgroundColor(Ui.BG)   // v0.19：淡灰頁面、白色卡片
        window.decorView.setBackgroundColor(Ui.BG)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val pad = (16 * resources.displayMetrics.density).toInt()
        col.setPadding(pad, pad, pad, pad)
        scroll.addView(col, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(scroll)
        // targetSdk 35 預設 edge-to-edge：把狀態列、導覽列的高度留給內容（v0.3 修過畫面被蓋住的問題）
        scroll.setOnApplyWindowInsetsListener { v, insets ->
            @Suppress("DEPRECATION")
            v.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            insets
        }
        ui = Ui(this, col)
        loadPlan()
        registerReceivers()
        showHome()
        if (intent?.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) startConnect()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent?.action == UsbManager.ACTION_USB_DEVICE_ATTACHED && adb == null && screen in setOf("home", "connect")) startConnect()
    }

    override fun onDestroy() {
        polling = false
        try { unregisterReceiver(permissionReceiver) } catch (_: Exception) {}
        try { unregisterReceiver(detachReceiver) } catch (_: Exception) {}
        worker.execute { closeAdb() }
        worker.shutdown()
        net.shutdownNow()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when (screen) {
            "home" -> exitApp()   // v0.22：跟「離開程式」一樣先檢查 C4 上的工作
            "progress" -> showInfoRefresh()
            "about" -> showHome()
            "choose", "backups", "verify", "log", "help", "slotclear", "slotclear-run" -> if (adb != null) showInfoRefresh() else showHome()
            "confirm" -> showChoose()
            else -> showHome()
        }
    }

    // ------------------------------------------------------------------ 記錄

    private val logger = AdbLogger { line -> log(line) }

    private fun log(line: String) {
        val ts = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())
        synchronized(logBuf) {
            logBuf.addLast("$ts $line")
            while (logBuf.size > 5000) logBuf.removeFirst()
        }
    }

    private fun logText(): String = synchronized(logBuf) { logBuf.joinToString("\n") }

    private fun ui(block: () -> Unit) = main.post { if (!isFinishing) block() }

    /** 在 worker 執行 ADB 動作；例外統一記錄並顯示。 */
    private fun bg(what: String, block: () -> Unit) {
        worker.execute {
            try { block() } catch (e: Exception) {
                log(L.t("!! $what 失敗：${e.javaClass.simpleName}: ${e.message}", "!! $what failed: ${e.javaClass.simpleName}: ${e.message}"))
                ui { ui.info(L.t("$what 失敗", "$what failed"), e.message ?: e.javaClass.simpleName) }
                if (adb?.connected != true) ui { onDisconnected(L.t("連線已中斷", "Disconnected")) }
            }
        }
    }

    // ------------------------------------------------------------------ S0 首頁

    /**
     * v0.18：Merlin 實測可靠的連線流程（C4 的 adbd 被連兩次會卡住，關開 ADB + 重開機最穩）。
     * 首頁、看不到裝置、連線失敗、中斷、說明頁都顯示同一份。
     */
    private fun connectSteps(): String =
        L.t("連線方式（兩種任一）：\n", "Two ways to connect (either one):\n") +
            L.t("【一般】已裝好的 ${Dev.n}：\n", "[Normal] ${Dev.n} already set up:\n") +
            L.t("1. ${Dev.n} 開機後接上手機\n", "1. Boot ${Dev.n}, then plug in the phone\n") +
            L.t("2. ${Dev.n} 設定 → 開發人員 → 打開 ADB（已開就關掉再打開）\n", "2. ${Dev.n} Settings -> Developer -> turn on ADB (if already on, turn off then on)\n") +
            L.t("3. ${Dev.n} 設定 → 裝置 → 重開機，開好後按「接上」\n", "3. ${Dev.n} Settings -> Device -> Reboot, then tap \"Connect\" once up\n") +
            L.t("【全新／重灌】裝置停在系統安裝「Connect to Wi-Fi」設定畫面時：\n", "[New / reflashed] on the system setup \"Connect to Wi-Fi\" screen:\n") +
            L.t("4. 選好 Wi-Fi、輸入密碼、按 Continue（可連手機熱點）\n", "4. Pick Wi-Fi, enter the password, tap Continue (a phone hotspot works)\n") +
            L.t("5. 直接接上手機、按「接上」，不用把設定走完\n", "5. Plug in the phone and tap \"Connect\"; no need to finish setup\n") +
            L.t("手機「USB 控制方」要選「這部裝置」。", "On the phone set \"USB controlled by\" to \"This device\".")

    private fun showHome() {
        screen = "home"; polling = false
        ui.clear()
        // v0.20（Merlin：首頁太長要下滑）：介紹移到「關於」，按鈕一排三個，上次安裝縮成一行；一屏放完
        ui.header(L.t("DP安裝器", "DP Installer"), L.t("關於", "About")) { showAbout() }
        val c = ui.card()
        c.tagRow(L.t("連線", "Connection"), if (adb?.connected == true) L.t("已連線", "Connected") else L.t("未連線", "Not connected"), if (adb?.connected == true) Ui.GREEN else Ui.MUTED)
        c.small(connectSteps())
        plan?.let { c.small(L.t("上次安裝：${it.branch} @${it.expectSha.take(7)}", "Last install: ${it.branch} @${it.expectSha.take(7)}")) }
        ui.tiles(listOf(Ui.Tile("⇄", L.t("接上 ${Dev.n}", "Connect ${Dev.n}"), L.t("手機 USB 連線", "Phone USB connection"), wide = true) { startConnect() }))
        ui.tiles(listOf(
            Ui.Tile("?", L.t("說明", "Help")) { showHelp() },
            Ui.Tile(Ui.DOC, L.t("儲存報告", "Save report")) { saveReport() },
        ))
        // v0.24（Merlin：離開程式靠底部、底下留白不貼導覽列）：中間留白把這一列頂到底部
        ui.spacerFill()
        ui.wideBar("✕", L.t("離開程式", "Exit app"), Ui.RED) { exitApp() }
    }

    /** v0.20：關於（原本首頁底下的介紹）＋版權。 */
    private fun showAbout() {
        screen = "about"
        ui.clear()
        ui.header(L.t("關於", "About"), L.t("回首頁", "Home")) { showHome() }
        val c = ui.card()
        c.tagRow(L.t("DP安裝器", "DP Installer"), "v$APP_VERSION")
        c.p(L.t("用手機 USB 把 openpilot 或 fork 裝到 C3 TICI、C3X TIZI、C4 MICI。", "Install openpilot or a fork onto a C3 TICI, C3X TIZI or C4 MICI over phone USB."))
        c.small(L.t("作者：$AUTHOR\n套件：tw.c4tools.installer", "Author: $AUTHOR\nPackage: tw.c4tools.installer"))
        val r = ui.card()
        r.text(L.t("版權", "Copyright"), 16f, bold = true)
        r.p(COPYRIGHT)
        r.small(ICON_COPYRIGHT)
        r.small(L.t("openpilot 是 comma.ai 的開源專案（MIT 授權）。本程式不是 comma.ai 的產品。", "openpilot is comma.ai's open-source project (MIT license). This app is not a comma.ai product."))
    }

    /** v0.22：C4 上還有工作在跑嗎？true = 不能離開（刷寫、切換、還原、清槽），false = 問一下再離開。 */
    private fun exitBusy(): Pair<Boolean, String>? {
        if (adb?.connected != true) return null
        if (slotClearActive) return true to L.t("正在清除舊系統槽", "Clearing the old system slot")
        val st = lastStatus
        if (switchStarting() || (st != null && st.stage == "SWITCH" && st.unitActive)) return true to L.t("正在切換", "Switching")
        if (st?.agnosUnitActive == true) return true to L.t("AGNOS 正在刷寫備用槽", "AGNOS is flashing the spare slot")
        if (st != null && st.stage == "RESTORE" && st.unitActive) return true to L.t("正在還原", "Restoring")
        if (st != null && (st.unitActive || st.devcheckUnitActive)) return false to L.t("正在下載安裝", "Downloading and installing")
        return null
    }

    /** v0.22（Merlin：離開程式按鈕）。刷寫、切換中擋下；下載中問一下（下載在 ${Dev.n} 上會繼續跑）。 */
    private fun exitApp() {
        val b = exitBusy()
        when {
            b == null -> finishAndRemoveTask()
            b.first -> ui.info(L.t("現在不能離開", "Can't exit right now"), L.t("${b.second}，完成前請不要離開程式。", "${b.second} Please don't exit before it finishes."))
            else -> ui.confirm("${b.second}", L.t("離開後 ${Dev.n} 上的下載會繼續跑，重新連線可以看進度。", "After exiting, the download on ${Dev.n} keeps running; reconnect to see progress."), L.t("離開", "Exit")) { finishAndRemoveTask() }
        }
    }

    private fun showHelp() {
        screen = "help"
        ui.clear()
        ui.header(L.t("說明", "Help"), L.t("回首頁", "Home")) { showHome() }
        ui.card().p(
            L.t("流程：\n", "How it works:\n") +
                L.t("1. 接上 ${Dev.n}，App 先做唯讀檢查。\n", "1. Connect ${Dev.n}; the app runs a read-only check first.\n") +
                L.t("2. 選要裝的軟體，App 用手機查 GitHub 分支和需要的 AGNOS。\n", "2. Pick what to install; the app uses the phone to look up the GitHub branch and required AGNOS.\n") +
                L.t("3. ${Dev.n} 自己用 git 下載到暫存，目前的 openpilot 不動。\n", "3. ${Dev.n} downloads it with git to a staging area; your current openpilot is untouched.\n") +
                L.t("4. 需要別版 AGNOS 時，經你同意刷到備用槽。\n", "4. If a different AGNOS is needed, it is flashed to the spare slot with your consent.\n") +
                L.t("5. 按「切換」換上新版，再重開機。\n", "5. Tap \"Switch\" to move to the new version, then reboot.\n") +
                L.t("6. 有問題可在「備份與還原」換回舊版。\n\n", "6. If there's a problem, roll back in \"Backup & restore\".\n\n") +
                L.t("注意：\n", "Notes:\n") +
                L.t("• 請保持 App 在前景，不要拔 USB 線。\n", "- Keep the app in the foreground; don't unplug the USB cable.\n") +
                L.t("• 連不上時照下面的連線步驟做一次。\n", "- If it won't connect, run through the connection steps below once.\n") +
                L.t("• 裝置停在系統安裝「Connect to Wi-Fi」設定畫面時，選好 Wi-Fi、輸入密碼就能直接接手機安裝（ADB 已開、下載走 ${Dev.n} 的 Wi-Fi）。\n", "- On the system setup \"Connect to Wi-Fi\" screen, pick Wi-Fi and enter the password, then plug in the phone and install directly (ADB is on; the download goes over ${Dev.n}'s Wi-Fi).\n") +
                L.t("• ${Dev.n} 在 EDL 模式時，請用電腦開 flash.comma.ai 重灌（資料會清空）。\n\n", "- If ${Dev.n} is in EDL mode, reflash from a computer at flash.comma.ai (data is wiped).\n\n") + connectSteps()
        )
        ui.button(L.t("回首頁", "Home")) { showHome() }
    }

    // ------------------------------------------------------------------ S1 連線

    private fun startConnect() {
        screen = "connect"; polling = false
        ui.clear()
        ui.header(L.t("連線", "Connection"), L.t("回首頁", "Home")) { showHome() }
        val lines = ui.card().p(L.t("檢查中…", "Checking..."))
        val role = UsbLink.phoneRole(this)
        log("-- USB_STATE：${role.raw}")
        val edl = UsbLink.findEdl(usb)
        if (edl != null) {
            lines.text = L.t("看到一台在 EDL（緊急下載）模式的裝置：${UsbLink.describe(edl)}。\n\n", "Found a device in EDL (emergency download) mode: ${UsbLink.describe(edl)}.\n\n") +
                L.t("${Dev.n} 進入 EDL 模式通常代表系統開不起來。這支 App 不在手機上刷 EDL。請用電腦的 Chrome 開 flash.comma.ai 依指示重灌（會清除 ${Dev.n} 上的所有資料，包含 /data）。", "${Dev.n} entering EDL mode usually means the system won't boot. This app does not flash EDL from the phone. Use Chrome on a computer to open flash.comma.ai and reflash as instructed (this wipes all data on ${Dev.n}, including /data).")
            ui.button(L.t("回首頁", "Home")) { showHome() }
            return
        }
        val dev = UsbLink.findC4(usb)
        if (dev == null) {
            lines.text = if (role.role == UsbLink.Role.PHONE_IS_DEVICE)
                L.t("✗ 手機目前被 ${Dev.n} 當成裝置（${role.raw}）。\n\n請下拉通知欄，點「USB 偏好設定」，把「USB 控制方」改成「這部裝置」，再按重試。", "✗ The phone is currently treated as a device by ${Dev.n} (${role.raw}).\n\nPull down the notification shade, tap \"USB preferences\", set \"USB controlled by\" to \"This device\", then retry.")
            else L.t("✓ 手機角色：${role.raw}\n✗ 看不到 ${Dev.n} 的 ADB。", "✓ Phone role: ${role.raw}\n✗ Can't see ${Dev.n}'s ADB.")
            ui.button(L.t("重試", "Retry")) { startConnect() }
            ui.button(L.t("回首頁", "Home")) { showHome() }
            if (role.role != UsbLink.Role.PHONE_IS_DEVICE) ui.card().small(connectSteps())   // v0.19：按鈕在上、步驟在下
            return
        }
        lines.text = L.t("✓ 找到 ${Dev.n}：${UsbLink.describe(dev)}\n… 取得 USB 權限", "✓ Found ${Dev.n}: ${UsbLink.describe(dev)}\n... getting USB permission")
        withPermission(dev) { granted ->
            if (!granted) {
                lines.text = L.t("✗ 沒有取得 USB 權限。App 需要權限才能用 ADB 和 ${Dev.n} 溝通。", "✗ USB permission not granted. The app needs permission to talk to ${Dev.n} over ADB.")
                ui.button(L.t("重試", "Retry")) { startConnect() }
                return@withPermission
            }
            lines.text = L.t("✓ 找到 ${Dev.n}：${UsbLink.describe(dev)}\n✓ USB 權限\n… ADB 連線中", "✓ Found ${Dev.n}: ${UsbLink.describe(dev)}\n✓ USB permission\n... connecting ADB")
            worker.execute { doConnect(dev, lines) }
        }
    }

    private fun doConnect(dev: UsbDevice, lines: android.widget.TextView) {
        closeAdb()
        try {
            val c = crypto ?: AdbCrypto.loadOrCreate(filesDir).first.also { crypto = it }
            val t = UsbAdbTransport.open(usb, dev) { log(it) }
            val conn = AdbConnection(t, c, logger, "c4installer@" + Build.MODEL.replace(' ', '_'))
            conn.quietData = true
            adb = conn; adbDevice = dev
            conn.connect(timeoutMs = 5000)
            val s = C4Session(conn) { log(it) }
            session = s; job = InstallJob(s)
            ui { lines.text = L.t("✓ 找到 ${Dev.n}\n✓ USB 權限\n✓ ADB 已連線\n… 安裝前檢查（唯讀）", "✓ Found ${Dev.n}\n✓ USB permission\n✓ ADB connected\n... pre-install check (read-only)") }
            var p = Preflight.run(s, assetSrc)
            // v0.18（Merlin：連上手機時直接自動校正，不要選項）：差超過 10 分鐘且 offroad 才改；onroad 不動
            if (kotlin.math.abs(p.timeDiffSec) > 600) {
                if (p.onroad) log(L.t("-- ${Dev.n} 時間差 ${p.timeDiffSec / 60} 分鐘，行駛中不校正", "-- ${Dev.n} clock is off by ${p.timeDiffSec / 60} min; not correcting while driving"))
                else try { fixClock(); p = Preflight.run(s, assetSrc) } catch (e: Exception) { log(L.t("!! 自動校正時間失敗：${e.message}", "!! Auto clock correction failed: ${e.message}")) }
            }
            pre = p
            log(L.t("-- 安裝前檢查：", "-- Pre-install check:") + p.kv.filterKeys { !it.endsWith("_b64") }.entries.joinToString("; ") { "${it.key}=${it.value}" })
            if (getPrefs().getBoolean("adbwatch1", true) && p.uidRoot && !p.adbwatchActive && !p.onroad) startAdbwatch(quiet = true)
            ui { showInfo() }
        } catch (e: Exception) {
            log(L.t("!! 連線失敗：${e.javaClass.simpleName}: ${e.message}", "!! Connection failed: ${e.javaClass.simpleName}: ${e.message}"))
            closeAdb()
            val m = e.message ?: ""
            val wedged = m.contains("USB 寫入失敗") || m.contains("完全沒有回應")
            ui {
                lines.text = if (wedged)
                    L.t("✗ ${Dev.n} 的 ADB 沒有回應。進行中的安裝不受影響，它在 ${Dev.n} 上獨立執行。", "✗ ${Dev.n}'s ADB is not responding. Any install in progress is unaffected; it runs independently on ${Dev.n}.")
                else L.t("✗ 連線失敗：$m", "✗ Connection failed: $m")
                ui.button(L.t("重新連線", "Reconnect")) { startConnect() }
                ui.button(L.t("回首頁", "Home")) { showHome() }
                ui.card().small(connectSteps())   // v0.19：按鈕在上、步驟在下
            }
        }
    }

    private fun closeAdb() {
        polling = false
        try { proxy?.stop() } catch (_: Exception) {}
        proxy = null
        try { adb?.close() } catch (_: Exception) {}
        adb = null; adbDevice = null; session = null; job = null
    }

    /** v0.19：剛送出切換後的重開機，而且要編譯；斷線畫面顯示編譯提醒（顯示一次，重新連線時清掉）。 */
    private var buildNoticePending = false

    private fun onDisconnected(why: String) {
        worker.execute { closeAdb() }
        val buildAfterBoot = buildNoticePending
        buildNoticePending = false
        if (screen == "home" && !buildAfterBoot) return
        ui.clear()
        screen = "home"
        ui.header(if (buildAfterBoot) L.t("重開機中", "Rebooting") else L.t("連線中斷", "Disconnected"))
        val c = ui.card()
        if (buildAfterBoot) {
            c.p("$why。")
            c.p(L.t("第一次開機要編譯，可能需要較長時間，畫面會停在開機或編譯中。\n編譯完成前請勿重開機或拔電。", "The first boot has to compile, which can take a while; the screen stays on boot or \"compiling\".\nDon't reboot or cut power before compiling finishes."), Ui.RED)
                .setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
            c.small(L.t("開好後照下面步驟接上，按「重開機後驗證」看編譯進度。", "Once it's up, connect using the steps below and tap \"Verify after reboot\" to see compile progress."))
        } else c.p(L.t("$why。\n${Dev.n} 上的工作會繼續跑；經手機上網的下載會失敗，接回後可重試。", "$why\nWork on ${Dev.n} keeps running; a download over the phone will fail and can be retried after reconnecting."))
        ui.button(L.t("重新連線", "Reconnect")) { startConnect() }
        ui.button(L.t("回首頁", "Home")) { showHome() }
        ui.card().small(connectSteps())
    }

    // ------------------------------------------------------------------ S2 C4 資訊

    private fun showInfoRefresh() {
        bg(L.t("重新檢查", "Re-check")) {
            val s = session ?: throw IllegalStateException(L.t("尚未連線", "Not connected yet"))
            pre = Preflight.run(s, assetSrc)
            ui { showInfo() }
        }
    }

    private fun showInfo() {
        screen = "info"; polling = false
        val p = pre ?: return showHome()
        ui.clear()
        // v0.19：動作（方塊按鈕）在上面，檢查結果收在下面的卡片
        ui.header(Dev.n, L.t("重新檢查", "Re-check")) { showInfoRefresh() }
        val items = p.items()
        val blocks = items.count { it.level == Preflight.Level.BLOCK }
        val warns = items.count { it.level == Preflight.Level.WARN }
        val tiles = ArrayList<Ui.Tile>()
        val rebooted = p.stateStage in setOf("SWITCHED", "RESTORED") && p.rebootedSinceState
        if (p.stateStage in setOf("SWITCHED", "RESTORED"))
            tiles += Ui.Tile("✓", L.t("重開機後驗證", "Verify after reboot"), if (rebooted) L.t("已重開機，可以驗證", "Rebooted, ready to verify") else L.t("重開機後再按", "Tap again after reboot"), wide = true, iconColor = Ui.GREEN) { showVerify() }
        if (p.hasJob || p.stateStage in setOf("FAILED", "SWITCHED", "RESTORED", "CANCELLED"))
            tiles += Ui.Tile("▶", L.t("查看安裝進度", "View install progress"), if (p.hasJob) L.t("${Dev.n} 上有工作在跑", "${Dev.n} has a job running") else null, wide = true) { showProgress() }
        tiles += Ui.Tile("↓", L.t("選擇要安裝的軟體", "Choose what to install"),
            when { p.blocked -> L.t("下面有 ✗ 要先解決", "Resolve the ✗ items first"); p.hasJob -> L.t("工作跑完才能裝", "Can't install until the job finishes"); else -> L.t("openpilot 或 fork", "openpilot or a fork") },
            wide = true, enabled = !p.blocked && !p.hasJob) { showChoose() }
        tiles += Ui.Tile("↺", L.t("備份與還原", "Backup & restore"), L.t("${p.backups.size} 份備份", "${p.backups.size} backups"), wide = true) { showBackups() }   // v0.26：改整行，標題不截斷
        tiles += Ui.Tile("⌫", L.t("清除舊系統槽", "Clear old system slot"), L.t("進階", "Advanced"), wide = true, iconColor = Ui.RED, enabled = !p.hasJob) { showSlotClear() }   // v0.26：改整行，標題不截斷
        ui.tiles(tiles)
        val chk = ui.card()
        chk.tagRow(L.t("檢查結果", "Check results"), when { blocks > 0 -> L.t("$blocks 項要處理", "$blocks to resolve"); warns > 0 -> L.t("$warns 個提醒", "$warns notices"); else -> L.t("全部正常", "All good") },
            when { blocks > 0 -> Ui.RED; warns > 0 -> Ui.ORANGE; else -> Ui.GREEN })
        for (it in items) {
            val mark = when (it.level) { Preflight.Level.OK -> "✓"; Preflight.Level.INFO -> "•"; Preflight.Level.WARN -> "!"; Preflight.Level.BLOCK -> "✗" }
            val color = when (it.level) { Preflight.Level.WARN -> Ui.ORANGE; Preflight.Level.BLOCK -> Ui.RED; else -> null }
            chk.p("$mark ${it.title}：${it.detail}", color, 13f)   // v0.25：檢查結果內文縮小
        }
        val aw = ui.card()
        aw.tagRow("adbwatch", if (p.adbwatchActive) L.t("執行中", "Running") else L.t("沒在跑", "Not running"), if (p.adbwatchActive) Ui.GREEN else Ui.MUTED)
        aw.small(L.t("拔線時自動重設 ADB，換接電腦不用切開關。只在這次開機有效。", "Auto-resets ADB when unplugged, so you don't flip a switch when moving to a computer. Only for this boot."))
        aw.check(L.t("每次連上 ${Dev.n} 時自動啟動（沒在跑才啟動）", "Auto-start each time ${Dev.n} connects (only if not already running)"), getPrefs().getBoolean("adbwatch1", true)) {
            getPrefs().edit().putBoolean("adbwatch1", it).apply()
        }
        if (!p.adbwatchActive) aw.button(L.t("現在啟動 adbwatch", "Start adbwatch now")) { bg(L.t("啟動 adbwatch", "Start adbwatch")) { startAdbwatch(quiet = false) } }
        ui.tiles(listOf(
            Ui.Tile("≡", L.t("查看日誌", "View log")) { showLog() },
            Ui.Tile(Ui.DOC, L.t("儲存報告", "Save report")) { saveReport() },
            Ui.Tile("⏻", L.t("中斷連線", "Disconnect"), wide = true, iconColor = Ui.RED) { worker.execute { closeAdb() }; showHome() },
        ))
    }

    private fun startAdbwatch(quiet: Boolean) {
        val s = session ?: return
        try {
            s.deployScripts(assetSrc)
            val r = job!!.ensureAdbwatch()
            log("-- adbwatch：rc=${r.rc} ${r.out.trim()}")
            if (!quiet) { pre = Preflight.run(s, assetSrc); ui { showInfo() } }
        } catch (e: Exception) {
            log(L.t("!! adbwatch 啟動失敗（E-WATCH，不影響安裝）：${e.message}", "!! adbwatch failed to start (E-WATCH, install unaffected): ${e.message}"))
            if (!quiet) ui { ui.info(L.t("adbwatch 沒有啟動", "adbwatch didn't start"), L.t("自動重設 ADB 沒有啟動，交替接電腦時仍需手動切 ADB。\n\n${e.message}", "ADB auto-reset didn't start; you'll still flip ADB manually when swapping to a computer.\n\n${e.message}")) }
        }
    }

    // ------------------------------------------------------------------ S3 選擇軟體

    private fun showChoose() {
        screen = "choose"; polling = false
        c4NetRecheck = null   // v0.27：重新進到選軟體時，連網狀態改用最新的裝置檢查值
        ui.clear()
        ui.header(L.t("選擇軟體", "Choose software"), L.t("返回", "Back")) { showInfo() }
        val pc = ui.card()
        pc.tagRow(L.t("預設安裝位置", "Default install location"), L.t("點一下查詢", "Tap to look up"))
        for (preset in presets()) pc.button(preset) { lookup(preset) }
        val cc = ui.card()
        cc.tagRow(L.t("自訂位置", "Custom location"), "GitHub")
        val inp = cc.input(L.t("使用者/分支、GitHub 網址，或 installer.comma.ai/使用者/分支", "user/branch, a GitHub URL, or installer.comma.ai/user/branch"), getPrefs().getString("lastInput", "") ?: "")
        cc.button(L.t("查詢分支", "Look up branches")) { lookup(inp.text.toString()) }
        cc.check(L.t("把這個輸入加到預設清單", "Add this input to the default list")) { if (it) addPreset(inp.text.toString()) }
        val nc = ui.card()
        nc.tagRow(L.t("網路", "Network"), L.t("下載來源", "Download source"))
        nc.small(L.t("下載一律走 ${Dev.n} 自己的 Wi-Fi（可以連手機熱點），不用手機 USB 分享。安裝前確認頁會檢查 ${Dev.n} 有沒有連網，沒連網不能安裝。", "Downloads always go over ${Dev.n}'s own Wi-Fi (a phone hotspot works), not phone USB sharing. The pre-install page checks whether ${Dev.n} is online; it can't install if offline."))
    }

    private fun lookup(input: String) {
        if (input.isBlank()) return
        getPrefs().edit().putString("lastInput", input.trim()).apply()
        val t = try { resolver.parseInput(input) } catch (e: Exception) { ui.info(L.t("輸入不正確", "Invalid input"), e.message ?: ""); return }
        target = t
        ui.clear(); screen = "choose"
        ui.header(L.t("查詢中…", "Looking up..."))
        ui.card().apply { tagRow(L.t("分支", "Branch"), L.t("讀取中", "Reading")); small(t.url + (t.notes.joinToString("\n", prefix = "\n"))) }
        net.execute {
            try {
                val r = resolver.listBranches(t.url)
                refs = r
                // v0.16：查每個分支的最後更新日期（失敗不影響選分支，只是沒有日期）
                branchDates = if (t.branch != null) emptyMap() else try {
                    ui { ui.small(L.t("讀取 ${r.size} 個分支的更新日期…", "Reading update dates for ${r.size} branches...")) }
                    resolver.branchDates(t.url, r).also { log(L.t("-- 分支更新日期：讀到 ${it.size} 個", "-- Branch update dates: read ${it.size}")) }
                } catch (e: Exception) { log(L.t("-- 分支更新日期讀不到：${e.message}", "-- Couldn't read branch update dates: ${e.message}")); emptyMap() }
                ui {
                    if (t.branch != null) resolveBranch(t.branch) else showBranchList(t, r, "")
                }
            } catch (e: Exception) {
                ui { ui.info(L.t("查詢失敗", "Lookup failed"), L.t("${e.message}\n\n手機要有網路才能查詢。", "${e.message}\n\nThe phone needs internet to look this up.")); showChoose() }
            }
        }
    }

    private fun showBranchList(t: ForkResolver.Target, r: List<ForkResolver.Ref>, filter: String) {
        ui.clear(); screen = "choose"
        ui.header(L.t("選擇分支", "Choose branch"), L.t("返回", "Back")) { showChoose() }
        val dated = branchDates.isNotEmpty()
        val fc = ui.card()
        fc.tagRow(L.t("${r.size} 個分支", "${r.size} branches"), if (dated) L.t("新→舊", "New->old") else L.t("依名稱", "By name"))
        fc.small(t.url)
        val f = fc.input(L.t("篩選", "Filter"), filter)
        fc.button(L.t("篩選", "Filter")) { showBranchList(t, r, f.text.toString()) }
        val list = r.filter { filter.isBlank() || it.name.contains(filter.trim(), ignoreCase = true) }
            .sortedWith(if (dated) compareByDescending<ForkResolver.Ref> { branchDates[it.sha] ?: Long.MIN_VALUE }.thenBy { it.name }
                else compareBy({ DeviceModel.branchModel(it.name).let { m -> m == null || m != Dev.model } }, { !it.name.startsWith("release") }, { it.name }))
        val df = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        for (ref in list.take(80)) {
            val d = branchDates[ref.sha]?.let { df.format(Date(it * 1000)) }
            ui.button(if (d != null) "${ref.name}　$d" else ref.name) { resolveBranch(ref.name) }
        }
        if (list.size > 80) ui.small(L.t("還有 ${list.size - 80} 個，請用篩選。", "${list.size - 80} more; please use the filter."))
        ui.button(L.t("回上一頁", "Back")) { showChoose() }
    }

    private fun resolveBranch(branch: String) {
        val t = target ?: return
        ui.clear(); screen = "choose"
        ui.header(L.t("查詢 $branch", "Looking up $branch"))
        ui.card().apply { tagRow("AGNOS", L.t("讀取中", "Reading")); small(L.t("讀取 AGNOS 版本、manifest、映像大小", "Reading AGNOS version, manifest and image size")) }
        net.execute {
            try {
                // v0.9：依機型轉換分支（和官方安裝程式相同），轉換後的分支要真的存在才換
                val ch = BranchPolicy.choose(branch, Dev.model) { b -> refs.any { it.name == b } }
                for (n in ch.notes + ch.warnings) log(L.t("-- 分支：$n", "-- Branch: $n"))
                branchChoice = ch
                val res = resolver.resolve(t, ch.branch, refs)
                resolved = res
                ui { showConfirm() }
            } catch (e: Exception) {
                ui { ui.info(L.t("查詢失敗", "Lookup failed"), e.message ?: ""); showBranchList(t, refs, "") }
            }
        }
    }

    // ------------------------------------------------------------------ S4 安裝前確認

    private fun showConfirm() {
        screen = "confirm"
        val r = resolved ?: return showChoose()
        val p = pre ?: return showHome()
        ui.clear()
        // v0.19：要看的重點（版本、AGNOS 同意）在上面，「開始安裝」緊接在後，補充說明和其他選項放在按鈕下面
        ui.header(L.t("安裝前確認", "Pre-install check"), L.t("返回", "Back")) { showChoose() }
        val tc = ui.card()
        tc.tagRow(r.branch, when (r.prebuilt) { true -> "prebuilt"; false -> L.t("要編譯", "Needs compiling"); null -> "?" },
            when (r.prebuilt) { false -> Ui.ORANGE; else -> Ui.MUTED })
        tc.small("${r.target.url}\ncommit ${r.sha.take(12)}")
        branchChoice?.takeIf { it.branch == r.branch }?.let { ch ->
            for (n in ch.notes) tc.p("✓ $n", Ui.GREEN)
            for (w in ch.warnings) tc.p("! $w", Ui.ORANGE)
        }
        if (r.prebuilt == false) tc.p(L.t("沒有 prebuilt：第一次開機要在 ${Dev.n} 上編譯，可能需要較長時間。", "No prebuilt: the first boot has to compile on ${Dev.n}, which can take a while."), Ui.ORANGE)
        for (w in r.warnings) tc.p("! $w", Ui.ORANGE)
        val useProxy = false   // v0.27：一律走 ${Dev.n} 自己的 Wi-Fi，不用手機 USB 分享
        // v0.27：${Dev.n} 自己連網才放行；狀態卡放在上面、可即時重新檢查
        var c4NetOk = c4NetRecheck ?: p.c4HasNet
        var netChecking = false
        val nc = ui.card()

        // AGNOS（§9.1 規則、§15.8 畫面）
        val ac = ui.card()
        val cur = p.agnos
        val tgt = r.agnosVersion
        val agnosNeeded = tgt.isNotEmpty() && tgt != cur
        val manifestBad = r.agnos?.problems?.isNotEmpty() == true
        var agree = false
        var force = false
        var allowDg = false
        val downgrade = agnosNeeded && AgnosPolicy.isDowngrade(cur, tgt)
        val dl = r.agnos?.downloadBytes ?: -1L
        val dlText = if (dl > 0) ReverseProxy.fmt(dl) else L.t("（查不到大小，約 0.5–1 GB）", "(size unknown, about 0.5-1 GB)")
        val start = arrayOfNulls<android.widget.Button>(1)
        fun refresh() {
            val ok = c4NetOk && !manifestBad && (if (downgrade) allowDg else (!agnosNeeded || agree))
            start[0]?.isEnabled = ok && !(force && manifestBad)
        }
        fun renderNet() {
            nc.root.removeAllViews()
            nc.tagRow(L.t("網路", "Network"), if (c4NetOk) L.t("已連網", "Online") else L.t("未連網", "Offline"), if (c4NetOk) Ui.GREEN else Ui.RED)
            if (c4NetOk) nc.p(L.t("✓ ${Dev.n} 已連上網路，下載會走 ${Dev.n} 自己的 Wi-Fi。", "✓ ${Dev.n} is online; the download will go over ${Dev.n}'s own Wi-Fi."), Ui.GREEN)
            else {
                nc.p(L.t("✗ ${Dev.n} 沒有連上網路，不能安裝。", "✗ ${Dev.n} is not online, so it can't install."), Ui.RED)
                nc.p(L.t("請先讓 ${Dev.n} 連上 Wi-Fi（可以連手機熱點），下載會走 ${Dev.n} 的 Wi-Fi，不要用手機 USB 分享。連上後按下面重新檢查。", "First connect ${Dev.n} to Wi-Fi (a phone hotspot works); the download goes over ${Dev.n}'s Wi-Fi, not phone USB sharing. Once connected, tap re-check below."), Ui.ORANGE)
            }
            nc.button(if (netChecking) L.t("檢查中…", "Checking...") else L.t("重新檢查網路", "Re-check network")) {
                if (netChecking) return@button
                netChecking = true; renderNet()
                bg(L.t("檢查網路", "Checking network")) {
                    val ok = checkC4Net()
                    ui { netChecking = false; c4NetOk = ok; c4NetRecheck = ok; renderNet(); refresh() }
                }
            }
        }
        renderNet()
        ac.tagRow("AGNOS", when { tgt.isEmpty() -> L.t("讀不到", "unknown"); !agnosNeeded -> L.t("相同", "same"); downgrade -> L.t("降版", "downgrade"); else -> L.t("要刷", "needs flash") },
            when { tgt.isEmpty() -> Ui.ORANGE; !agnosNeeded -> Ui.GREEN; downgrade -> Ui.RED; else -> Ui.ORANGE })
        when {
            tgt.isEmpty() -> ac.p(L.t("讀不到需要的 AGNOS 版本，下載完會再檢查。", "Can't read the required AGNOS version; it'll be checked again after downloading."), Ui.ORANGE)
            !agnosNeeded -> ac.p(L.t("✓ 需要 AGNOS $tgt，和 ${Dev.n} 目前的版本相同。", "✓ Needs AGNOS $tgt, same as ${Dev.n}'s current version."))
            downgrade -> {
                ac.p(L.t("✗ 需要 AGNOS $tgt，比目前 $cur 舊，預設不安裝。", "✗ Needs AGNOS $tgt, older than the current $cur; not installed by default."), Ui.RED)
                if (manifestBad) ac.p(L.t("✗ 這個 fork 的 AGNOS manifest 不符合安全規則，進階降版也不能用：\n", "✗ This fork's AGNOS manifest doesn't meet the safety rules, so advanced downgrade can't be used either:\n") + r.agnos!!.problems.joinToString("\n"), Ui.RED)
                ac.small(L.t("進階降版：先下載、自動唯讀檢查，通過後按「降版 $tgt」才刷。", "Advanced downgrade: download first, auto read-only check, then tap \"Downgrade $tgt\" to flash."))
                // v0.7：風險說明直接寫在開關上方，勾了就打開（不再跳對話框）；打開也只是先下載，刷寫要到後面按「降版 <版本>」
                ac.p(AgnosPolicy.downgradeWarning(cur, tgt), Ui.RED)
                ac.check(L.t("開啟進階降版（$cur → $tgt）", "Enable advanced downgrade ($cur -> $tgt)")) { on -> allowDg = on; refresh() }
            }
            else -> {
                ac.p(L.t("需要 AGNOS $tgt，目前 ${cur.ifBlank { "讀不到" }}。下載完刷到備用槽（下載 $dlText，約 5–15 分鐘），目前的槽不動。", "Needs AGNOS $tgt, currently ${cur.ifBlank { "unknown" }}. After downloading it flashes to the spare slot (download $dlText, about 5-15 min); the current slot is untouched."))
                if (manifestBad) ac.p(L.t("✗ 這個 fork 的 AGNOS manifest 不符合安全規則，不能安裝：\n", "✗ This fork's AGNOS manifest doesn't meet the safety rules and can't be installed:\n") + r.agnos!!.problems.joinToString("\n"), Ui.RED)
                ac.check(L.t("我同意把 AGNOS $tgt 刷到備用系統槽", "I agree to flash AGNOS $tgt to the spare system slot")) { agree = it; refresh() }
            }
        }
        if (agnosNeeded || downgrade) pauseNote(ac)

        ui.p(L.t("安裝期間不要拔電源。", "Don't cut power during installation."), Ui.ORANGE)
        var atBoot = p.adbwatchAtBoot
        start[0] = ui.danger(L.t("開始安裝", "Start install")) {
            val pl = InstallPlan(r.target.url, r.branch, r.sha, useProxy, PROXY_PORT, atBoot, allowDowngrade = downgrade && allowDg)
            consent = when {
                downgrade -> null   // v0.3：降版不在這裡同意；下載完、裝置檢查通過、按「降版 <版本>」確認後才建立
                agnosNeeded -> AgnosConsent(tgt, cur, false, dl)
                force -> AgnosConsent(tgt, cur, true, dl)
                else -> null
            }
            autoAgnos = consent
            forceAgnos = force
            plan = pl
            savePlan(pl)
            beginInstall(pl)
        }

        // 以下是補充與選項（按鈕下面）
        val oc = ui.card()
        oc.tagRow(L.t("其他", "More"), L.t("選項", "Options"))
        for (n in r.target.notes) oc.small(n)
        Dev.model?.let { d -> if (!d.tested) oc.small(L.t("${d.tag} 還沒實測過。", "${d.tag} hasn't been tested yet.")) }
        oc.small(L.t("網路：${Dev.n} 自己上網（下載走 ${Dev.n} 的 Wi-Fi，不用手機 USB 分享）", "Network: ${Dev.n} connects itself (download over ${Dev.n}'s Wi-Fi, not phone USB sharing)") +
            L.t("\n舊版會搬到 /data/c4i/backup/（不刪除），可以在「備份與還原」換回。", "\nThe old version is moved to /data/c4i/backup/ (not deleted); roll back in \"Backup & restore\"."))
        if (!agnosNeeded && tgt.isNotEmpty()) {
            oc.small(L.t("懷疑 AGNOS 損壞時可勾選強制重刷。切換後還會再問一次才切槽。", "If you suspect AGNOS is corrupt, tick force reflash. It asks once more before switching slots."))
            oc.check(L.t("強制重刷 AGNOS $tgt（版本相同也重刷）", "Force reflash AGNOS $tgt (reflash even if the version matches)")) { force = it; refresh() }
            pauseNote(oc)
        }
        oc.check(L.t("開機自動啟動 adbwatch（會在 /data/continue.sh 加 3 行）", "Auto-start adbwatch at boot (adds 3 lines to /data/continue.sh)"), atBoot) { atBoot = it }
        refresh()
    }

    /**
     * v0.11：啟動中（推腳本、啟動服務）不讀進度。v0.10 以前，進度輪詢可能排在啟動前面，
     * 讀到上一次留下的狀態（例如「已切換」）或剛刪掉的空狀態，畫面會閃一下別的內容再變回「安裝中」。
     */
    @Volatile private var installStarting = false

    /** v0.27：${Dev.n} 端唯讀連網檢查（curl github.com，回 HTTP 狀態碼）；下載一律走 ${Dev.n} 自己的 Wi-Fi。 */
    private fun checkC4Net(): Boolean {
        val s = session ?: return false
        return try {
            val code = s.text("curl -sS -o /dev/null -w '%{http_code}' --max-time 6 https://github.com 2>/dev/null", 12000).trim()
            log(L.t("-- ${Dev.n} 連網檢查：github.com → ${code.ifBlank { "（無回應）" }}", "-- ${Dev.n} network check: github.com -> ${code.ifBlank { "(no response)" }}"))
            code.length == 3 && code[0] in '1'..'5'
        } catch (e: Exception) { log(L.t("-- ${Dev.n} 連網檢查失敗：${e.message}", "-- ${Dev.n} network check failed: ${e.message}")); false }
    }

    private fun beginInstall(p: InstallPlan) {
        if (installStarting) return   // v0.12：連按兩次只啟動一次
        installStarting = true
        renderedActionsKey = ""
        showProgress()
        bg(L.t("開始安裝", "Start install")) {
            try {
                val s = session ?: throw IllegalStateException(L.t("尚未連線", "Not connected yet"))
                s.deployScripts(assetSrc)
                fixClock()
                if (p.useProxy) ensureProxy()
                job!!.startInstall(p)
                log(L.t("-- 已啟動安裝：${p.url} ${p.branch} proxy=${p.useProxy}", "-- Install started: ${p.url} ${p.branch} proxy=${p.useProxy}"))
            } finally { installStarting = false }
        }
    }

    /** v0.18：裝置時間差太多（常見於重開機後沒網路）會讓 HTTPS 憑證失敗，下載和刷寫前先自動校正成手機時間。 */
    private fun fixClock() {
        val d = job?.fixClockIfOff(System.currentTimeMillis() / 1000) ?: 0L
        if (d != 0L) log(L.t("-- ${Dev.n} 時間和手機差 ${d / 60} 分鐘，已自動校正成手機時間", "-- ${Dev.n} clock was off from the phone by ${d / 60} min; auto-corrected to phone time"))
    }

    private fun ensureProxy() {
        val conn = adb ?: return
        if (proxy?.running == true) return
        val px = ReverseProxy(conn, { log(it) }, PROXY_PORT)
        px.start()
        proxy = px
    }

    // ------------------------------------------------------------------ S5 安裝中 / S6 切換與重開機

    private var c4NetRecheck: Boolean? = null   // v0.27：安裝前確認頁的即時連網檢查結果

    private var progressViews: ProgressViews? = null

    private class ProgressViews(
        val stages: android.widget.TextView,
        val bar: android.widget.ProgressBar,
        val detail: android.widget.TextView,
        val agnos: android.widget.TextView,
        val proxy: android.widget.TextView,
        val log: android.widget.TextView,
        val actions: LinearLayout,
    )

    private fun showProgress() {
        screen = "progress"
        ui.clear()
        ui.header(L.t("安裝進度", "Install progress"), L.t("日誌", "Log")) { showLog() }
        val sc = ui.card()
        val stages = sc.p("", size = 12f)   // v0.26：步驟清單字體縮小
        val bar = sc.progress()
        // v0.19（Merlin：使用者不知道下面還有按鈕，傻傻的等）：動作區（警語＋按鈕）放在步驟清單正下方、日誌上面
        val actions = ui.card().root.apply {
            visibility = android.view.View.GONE
            setOnHierarchyChangeListener(object : android.view.ViewGroup.OnHierarchyChangeListener {
                fun upd() { visibility = if (childCount > 0) android.view.View.VISIBLE else android.view.View.GONE }
                override fun onChildViewAdded(parent: android.view.View?, child: android.view.View?) = upd()
                override fun onChildViewRemoved(parent: android.view.View?, child: android.view.View?) = upd()
            })
        }
        // v0.13：執行狀況、日誌各自一個固定高度的框，可以單獨上下滑
        ui.h2(L.t("執行狀況", "Status"))
        val statusPanel = ui.panel(170)
        val detail = statusPanel.text(13f).also { it.text = L.t("讀取狀態…", "Reading status...") }   // v0.26：執行狀況字體縮小
        val agnos = statusPanel.text(11f, monospace = true)   // v0.26：縮小
        val px = statusPanel.text(11f).also { it.setTextColor(Ui.MUTED) }   // v0.26：縮小
        ui.h2(L.t("日誌", "Log"))
        val logPanel = ui.panel(170)   // v0.26：日誌框高度改成跟執行狀況一樣
        val lg = logPanel.text(11f, monospace = true)
        ui.button(L.t("回 ${Dev.n} 資訊", "Back to ${Dev.n} info")) { showInfoRefresh() }
        progressViews = ProgressViews(stages, bar, detail, agnos, px, lg, actions)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        polling = true
        pollOnce()
    }

    private fun pollOnce() {
        if (!polling || screen != "progress") { window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); return }
        if (!pollBusy) {
            pollBusy = true
            worker.execute {
                try {
                    val j = job
                    if (j != null && adb?.connected == true && !installStarting) {
                        val st = j.status()
                        // 重新接上時：job.env 要經手機上網而代理還沒開 → 補開（拔線後原本的反向通道已失效）
                        val p = plan
                        if (p != null && p.useProxy && st.stage in setOf("PREPARE", "FETCH", "CHECKOUT", "SUBMODULE", "LFS") && st.unitActive) {
                            try { ensureProxy() } catch (e: Exception) { log(L.t("!! 補開代理失敗：${e.message}", "!! Failed to reopen proxy: ${e.message}")) }
                        }
                        if (p != null && p.useProxy && st.stage == "READY" && consent != null) {
                            try { ensureProxy() } catch (e: Exception) { log(L.t("!! 補開代理失敗：${e.message}", "!! Failed to reopen proxy: ${e.message}")) }
                        }
                        logTransitions(lastStatus, st)
                        lastStatus = st
                        autoAdvance(st)
                        ui { renderStatus(st) }
                    }
                } catch (e: Exception) {
                    log(L.t("!! 讀取進度失敗：${e.message}", "!! Failed to read progress: ${e.message}"))
                    if (adb?.connected != true) ui { onDisconnected(L.t("連線中斷", "Disconnected")) }
                } finally { pollBusy = false }
            }
        }
        main.postDelayed({ pollOnce() }, POLL_MS)
    }

    /** READY 之後需要刷 AGNOS 而且使用者已同意 → 自動開始（同意是在確認畫面給的）。 */
    private fun autoAdvance(st: JobStatus) {
        val c = autoAgnos ?: return
        val p = plan ?: return
        if (st.stage == "READY" && !st.agnosUnitActive && st.agnosStage.isEmpty()) {
            // 以 C4 上下載下來的 launch_env.sh 為準：和同意時的版本不同就不自動開始
            val stageTgt = st.stageInfo["AGNOS_TARGET"].orEmpty()
            if (stageTgt.isNotEmpty() && stageTgt != c.targetVersion) {
                log(L.t("-- 下載下來的版本要 AGNOS $stageTgt，和同意的 ${c.targetVersion} 不同，不自動刷寫", "-- The downloaded version needs AGNOS $stageTgt, different from the agreed ${c.targetVersion}; not flashing automatically"))
                consent = null; autoAgnos = null
                return
            }
            log(L.t("-- 下載完成，開始把 AGNOS ${c.targetVersion} 刷到備用槽（mode=${if (c.force) "force" else "auto"}）", "-- Download complete; flashing AGNOS ${c.targetVersion} to the spare slot (mode=${if (c.force) "force" else "auto"})"))
            startAgnos(c, p)
            autoAgnos = null
        }
    }

    /** v0.10：唯一的啟動入口（在 worker 執行）。已經在刷就只記一行，不當成失敗。 */
    private fun startAgnos(c: AgnosConsent, p: InstallPlan) {
        fixClock()
        if (p.useProxy) ensureProxy()
        if (!job!!.startAgnosFlash(c, p)) log(L.t("-- AGNOS 刷寫已經在進行中，不重複啟動", "-- AGNOS flash already in progress; not starting again"))
    }

    private fun stageLine(name: String, label: String, st: JobStatus): String {
        val order = listOf("PREPARE", "FETCH", "CHECKOUT", "SUBMODULE", "LFS", "VERIFY", "READY", "SWITCH", "SWITCHED")
        val cur = if (st.failed) st.failedStage else st.stage
        val ci = order.indexOf(cur); val ni = order.indexOf(name)
        val mark = when {
            st.failed && name == cur -> "✗"
            ci > ni -> "✓"
            ci == ni -> if (name == "READY" || name == "SWITCHED") "✓" else "▶"
            else -> "○"
        }
        return "$mark $label"
    }

    /**
     * v0.14：狀態改變時記進日誌，報告才看得出前後順序與 AGNOS 失敗原因
     * （2026-12-15 03:41 的報告是拔線後存的，讀不到 C4 上的 agnos.log，看不出第 1 次刷寫為什麼失敗）。
     */
    private fun logTransitions(old: JobStatus?, st: JobStatus) {
        if (old == null || old.stage != st.stage || old.message != st.message) {
            if (st.stage.isNotEmpty()) log(L.t("-- 狀態：${st.stage} ${st.stagePct} ${st.message}", "-- Status: ${st.stage} ${st.stagePct} ${st.message}"))
        }
        if (old == null || old.agnosState != st.agnosState) {
            if (st.agnosState.isNotEmpty()) log(L.t("-- AGNOS 狀態：${st.agnosState}${if (st.agnosUnitActive) "" else "（服務沒在跑）"}", "-- AGNOS status: ${st.agnosState}${if (st.agnosUnitActive) "" else "(service not running)"}"))
            if (old != null && old.agnosState.isNotEmpty() && st.agnosLogTail.isNotBlank()) log(L.t("-- agnos.log 最後幾行：\n", "-- Last lines of agnos.log:\n") + st.agnosLogTail)
        }
        if (old != null && !old.agnosInterrupted && st.agnosInterrupted) log(L.t("!! AGNOS 刷寫被中斷（${st.agnosState}，服務已不在跑）", "!! AGNOS flash was interrupted (${st.agnosState}, service no longer running)"))
    }

    private fun renderStatus(st: JobStatus) {
        val v = progressViews ?: return
        if (screen != "progress") return
        v.stages.text = listOf(
            "PREPARE" to L.t("準備", "Prepare"), "FETCH" to L.t("下載", "Download"), "CHECKOUT" to L.t("切到指定版本", "Checkout"), "SUBMODULE" to L.t("子模組", "Submodules"),
            "LFS" to L.t("大型檔案（LFS）", "Large files (LFS)"), "VERIFY" to L.t("驗證", "Verify"), "READY" to L.t("下載完成", "Download complete"), "SWITCH" to L.t("切換", "Switch"), "SWITCHED" to L.t("已切換", "Switched"),
        ).joinToString("\n") { stageLine(it.first, it.second, st) }
        v.bar.progress = st.overallPct
        v.detail.text = buildString {
            append(when (st.stage) {
                "" -> L.t("${Dev.n} 上沒有安裝工作", "No install job on ${Dev.n}")
                "FAILED" -> L.t("失敗：${st.message}", "Failed: ${st.message}")
                "CANCELLED" -> L.t("已取消", "Cancelled")
                else -> "${st.overallPct}%　${st.message}"
            })
            if (st.detail.isNotEmpty()) append("\n").append(st.detail)
            if (st.stalled) append(L.t("\n（${Dev.n} 上的工作已經停止，可能是 ${Dev.n} 重開機了。可以重試。）", "\n(The job on ${Dev.n} has stopped, maybe ${Dev.n} rebooted. You can retry.)"))
            if (waitingForUser(st)) append(L.t("\n▲ 下一步：按上方按鈕", "\n▲ Next: tap the button above"))
        }
        v.detail.setTextColor(if (st.failed) Ui.RED else Ui.TEXT)
        v.agnos.text = if (st.agnosState.isEmpty()) "" else L.t("AGNOS（備用槽）：${agnosText(st)}", "AGNOS (spare slot): ${agnosText(st)}") + (if (st.agnosLogTail.isNotBlank()) "\n" + st.agnosLogTail else "")
        v.proxy.text = proxy?.summary() ?: ""
        v.log.text = st.logTail
        renderActions(st, v.actions)
    }

    private fun agnosText(st: JobStatus): String = if (st.agnosInterrupted) L.t("✗ 刷寫被中斷（重開機或斷電），備用槽是半成品、不能開機；目前的槽沒動", "✗ Flash was interrupted (reboot or power loss); the spare slot is half-done and won't boot; the current slot is untouched") else when (st.agnosStage) {
        "AGNOS_PREPARE" -> L.t("準備", "Prepare")
        "AGNOS_FLASH" -> L.t("刷寫中（${st.agnosState.substringAfter(' ')}）", "Flashing (${st.agnosState.substringAfter(' ')})")
        "AGNOS_VERIFY" -> L.t("驗證中", "Verifying")
        "AGNOS_READY" -> L.t("✓ 已刷好並驗證（${st.agnosState.substringAfter(' ')}）", "✓ Flashed and verified (${st.agnosState.substringAfter(' ')})")
        "AGNOS_SKIP" -> L.t("版本相同，不需要刷", "Version matches; no flash needed")
        "AGNOS_SWAP" -> L.t("驗證並切槽中", "Verifying and switching slot")
        "AGNOS_SWAPPED" -> L.t("✓ 已切到新槽，下次開機生效", "✓ Switched to the new slot; takes effect next boot")
        "FAILED" -> L.t("✗ ${st.agnosState.substringAfter(' ')}（目前使用的系統槽沒動）", "✗ ${st.agnosState.substringAfter(' ')} (the slot in use is untouched)")
        else -> st.agnosState
    }

    private var renderedActionsKey = ""

    /** v0.19：C4 上沒有工作在跑、正在等使用者按按鈕（切換/降版、重開、重試）。 */
    private fun waitingForUser(st: JobStatus): Boolean =
        !st.unitActive && !st.agnosUnitActive && !st.devcheckUnitActive && !switchStarting() &&
            (st.stage == "READY" || st.failed || (st.stage == "SWITCHED" && !st.rebootedSinceState) || st.stage == "RESTORED")
    private var devcheckAutoKey = ""

    private fun renderActions(st: JobStatus, box: LinearLayout) {
        val agnosOk = consent == null || st.agnosStage == "AGNOS_READY" || st.agnosStage == "AGNOS_SKIP"
        val sw = if (st.stage in setOf("READY", "SWITCH", "SWITCHED")) "${st.stagePct}|${st.message}|${st.isOnroad}|${st.isOffroad}|${switchStarting()}" else ""
        val key = "${st.stage}|${st.unitActive}|${st.agnosStage}|${st.agnosUnitActive}|${st.agnosInterrupted}|${consent != null}|$agnosOk|${st.devcheckState}|${st.devcheckUnitActive}|${st.rebootedSinceState}|$sw"
        if (key == renderedActionsKey && box.childCount > 0) return
        renderedActionsKey = key
        box.removeAllViews()
        // v0.19：輪到使用者動作時，把畫面捲到動作區；沒有內容時整張卡片藏起來
        if (waitingForUser(st)) box.post { rootScroll?.smoothScrollTo(0, maxOf(0, box.top - 24)) }
        val sub = Ui(this, box)
        when {
            st.stage in setOf("PREPARE", "FETCH", "CHECKOUT", "SUBMODULE", "LFS", "VERIFY") && st.unitActive -> {
                sub.p(L.t("請保持 App 在前景，不要拔 USB 線", "Keep the app in the foreground; don't unplug the USB cable"), Ui.ORANGE).apply { gravity = android.view.Gravity.CENTER_HORIZONTAL }   // v0.11：Merlin 要求；v0.26：置中
                sub.danger(L.t("取消安裝", "Cancel install")) {
                    sub.confirm(L.t("取消安裝", "Cancel install"), L.t("停止下載並刪除暫存。目前的 openpilot 沒有被動過。", "Stops the download and deletes the staging area. Your current openpilot is untouched."), L.t("停止", "Stop")) {
                        bg(L.t("取消", "Cancel")) { job!!.cancelInstall() }
                    }
                }
            }
            st.stage == "FAILED" || st.stalled || st.stage == "CANCELLED" -> {
                val p = plan
                if (p != null && st.failedStage != "SWITCH") sub.danger(L.t("重試（重新下載）", "Retry (download again)")) { renderedActionsKey = ""; beginInstall(p) }
                else if (p == null) sub.small(L.t("App 沒有這次的安裝設定，請回「選擇要安裝的軟體」重選。", "The app doesn't have the settings for this install; go back to \"Choose what to install\" and pick again."))
                if (st.failedStage == "CLOCK") sub.p(L.t("${Dev.n} 時間不對，HTTPS 連不上。按重試會先自動校正時間。", "${Dev.n}'s clock is wrong, so HTTPS won't connect. Retry corrects the clock first."), Ui.ORANGE)
                if (st.failedStage == "SWITCH") sub.p(L.t("切換失敗會自動搬回舊版。請看日誌或「備份與還原」。", "A failed switch rolls back to the old version automatically. See the log or \"Backup & restore\"."), Ui.ORANGE)
                if (st.failedStage == "SWITCHCHECK") sub.p(L.t("切換前檢查沒過，什麼都沒改：${st.message.substringAfter(' ')}", "The pre-switch check didn't pass; nothing was changed: ${st.message.substringAfter(' ')}"), Ui.ORANGE)
            }
            st.stage == "READY" -> renderReady(st, sub, agnosOk)
            st.stage == "SWITCH" -> {
                switchWarn(sub, st)
                sub.p(L.t("切換中：", "Switching:"), Ui.ORANGE)
                sub.p(switchChecklist(st))
            }
            st.stage == "SWITCHED" && st.rebootedSinceState -> {
                sub.p(L.t("✓ 已切換，${Dev.n} 已重開機。", "✓ Switched; ${Dev.n} has rebooted."), Ui.GREEN)
                sub.p(switchChecklist(st))
                if (needsBuild(st)) sub.p(L.t("可能還在編譯，請勿重開機或拔電。按「重開機後驗證」看進度。", "It may still be compiling; don't reboot or cut power. Tap \"Verify after reboot\" to see progress."), Ui.ORANGE)
                sub.button(L.t("重開機後驗證", "Verify after reboot")) { showVerify() }
            }
            st.stage == "SWITCHED" -> renderSwitched(st, sub)
            st.stage == "RESTORED" && st.rebootedSinceState -> {
                sub.p(L.t("✓ 已還原，${Dev.n} 已重開機。", "✓ Restored; ${Dev.n} has rebooted."), Ui.GREEN)
                sub.button(L.t("重開機後驗證", "Verify after reboot")) { showVerify() }
            }
            st.stage == "RESTORE" -> sub.small(L.t("還原中，請稍候…", "Restoring, please wait..."))
            st.stage == "RESTORED" -> {
                sub.p(L.t("✓ 已還原。重開機後生效，開好再按「接上 ${Dev.n}」。", "✓ Restored. It takes effect after reboot; once up, tap \"Connect ${Dev.n}\"."), Ui.GREEN)
                // v0.14：AGNOS 還在刷寫時不給重開（2026-12-15 03:36 實測：還原後重開機把刷寫中斷）
                if (st.agnosUnitActive) sub.p(L.t("✗ AGNOS 還在刷寫備用槽，刷完才能重開機。", "✗ AGNOS is still flashing the spare slot; it can reboot once flashing finishes."), Ui.RED)
                sub.danger(L.t("重開 ${Dev.n}", "Reboot ${Dev.n}"), enabled = !st.agnosUnitActive) { rebootNow() }
            }
        }
    }

    // ------------------------------------------------------------------ v0.12 切換過程

    /** 和 switch.sh 寫的 SWITCH 百分比一一對應。 */
    private val switchSteps = listOf(
        10 to L.t("停止 openpilot", "Stop openpilot"), 35 to L.t("備份目前版本", "Back up the current version"), 60 to L.t("換上新版", "Switch to the new version"),
        80 to L.t("寫入開機腳本（continue.sh）", "Write the boot script (continue.sh)"), 95 to L.t("寫入磁碟", "Write to disk"),
    )

    private fun switchChecklist(st: JobStatus): String {
        val lines = switchSteps.map { (pct, label) ->
            val mark = when (st.stage) {
                "SWITCHED" -> "✓"
                "SWITCH" -> when { st.stagePct > pct -> "✓"; st.stagePct == pct -> "▶"; else -> "○" }
                else -> "○"
            }
            "$mark $label"
        }
        val c = consent
        val agnosNote = if (c != null && !c.force) L.t("（開機時切到 AGNOS ${c.targetVersion}，會多重開一次）", "(switches to AGNOS ${c.targetVersion} at boot, with one extra reboot)") else ""
        val reboot = (if (st.stage == "SWITCHED" && st.rebootedSinceState) "✓" else "○") + L.t(" 重開機$agnosNote", " reboot$agnosNote")
        // v0.19：沒有 prebuilt 的分支，重開機後第一次開機要編譯
        val build = if (needsBuild(st)) listOf(L.t("○ 開機後編譯（可能需要較長時間，到「重開機後驗證」看進度）", "○ Compile after boot (can take a while; see progress in \"Verify after reboot\")")) else emptyList()
        return (lines + reboot + build).joinToString("\n")
    }

    /** Merlin 要求的固定警告：等待切換、切換中都顯示。v0.19：要編譯的分支多一行。 */
    private fun switchWarn(sub: Ui, st: JobStatus? = null) {
        sub.p(L.t("請不要拔除電源，車輛熄火並且處於 Offroad", "Don't cut power; the car is off and in Offroad"), Ui.RED).setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
        if (st != null && needsBuild(st)) buildNote(sub)
    }

    /** v0.19：這個分支沒有 prebuilt → 第一次開機要在裝置上編譯。stage.info 沒寫時看手機查到的結果。 */
    private fun needsBuild(st: JobStatus): Boolean =
        st.stageInfo["PREBUILT"]?.let { it.trim() == "0" } ?: (resolved?.prebuilt == false)

    private fun buildNote(sub: Ui) {
        sub.p(L.t("重開機後第一次開機要編譯，可能需要較長時間，畫面會停在開機或編譯中。編譯完成前請勿重開機或拔電。", "After reboot the first boot has to compile, which can take a while; the screen stays on boot or \"compiling\". Don't reboot or cut power before compiling finishes."), Ui.ORANGE)
            .setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
    }

    /**
     * v0.12：按下「切換」後 15 秒內按鈕變灰、不能再按（v0.11 以前可以連按兩次）。
     * 啟動指令沒收到回應（例如裝置切換後馬上重開機、USB 斷線）不跳「切換失敗」，改成記一行，以 C4 上的狀態為準。
     */
    @Volatile private var switchRequestedAt = 0L
    private fun switchStarting() = System.currentTimeMillis() - switchRequestedAt < SWITCH_GUARD_MS

    private fun beginSwitch() {
        if (switchStarting()) return
        val p = plan ?: run { ui.info(L.t("切換", "Switch"), L.t("App 沒有這次的安裝設定，請回「選擇要安裝的軟體」重選。", "The app doesn't have the settings for this install; go back to \"Choose what to install\" and pick again.")); return }
        switchRequestedAt = System.currentTimeMillis()
        renderedActionsKey = ""
        progressViews?.let { renderActions(lastStatus ?: return@let, it.actions) }
        worker.execute {
            try {
                proxy?.stop(); proxy = null
                if (job!!.startSwitch(p)) log(L.t("-- 已啟動切換", "-- Switch started"))
                else log(L.t("-- 切換已經開始或已經完成，不重複啟動", "-- Switch already started or finished; not starting again"))
            } catch (e: Exception) {
                log(L.t("-- 切換指令沒有收到回應（${e.javaClass.simpleName}: ${e.message}），以 ${Dev.n} 上的狀態為準", "-- No response to the switch command (${e.javaClass.simpleName}: ${e.message}); going by the state on ${Dev.n}"))
                if (adb?.connected != true) ui { onDisconnected(L.t("連線中斷（${Dev.n} 可能已經重開機），重新接上後再看狀態", "Connection lost (${Dev.n} may have rebooted); reconnect to see status")) }
                else ui { ui.info(L.t("切換", "Switch"), L.t("啟動切換時出錯：${e.message ?: e.javaClass.simpleName}\n請看下方狀態，${Dev.n} 上的狀態為準。", "Error starting switch: ${e.message ?: e.javaClass.simpleName}\nSee the status below; the state on ${Dev.n} is authoritative.")) }
            }
        }
    }

    private fun renderReady(st: JobStatus, sub: Ui, agnosOk: Boolean) {
        val p = pre
        val stageAgnos = st.stageInfo["AGNOS_TARGET"] ?: ""
        val cur = p?.agnos ?: ""
        // v0.2：fork 要的 AGNOS 比 C4 舊 → 預設不刷、也不給切換（切換後 fork 的開機腳本會自己去裝舊版）
        // v0.3：有開「進階降版」時，改走 renderDowngrade（裝置檢查 → 按鈕確認 → 刷備用槽）
        if (consent == null && stageAgnos.isNotEmpty() && AgnosPolicy.isDowngrade(cur, stageAgnos)) {
            if (plan?.allowDowngrade == true) { renderDowngrade(st, sub, cur, stageAgnos); return }
            sub.p(L.t("✗ 不能切換到這個版本", "✗ Can't switch to this version"), Ui.RED)
            sub.p(AgnosPolicy.downgradeText(cur, stageAgnos), Ui.RED)
            sub.small(L.t("openpilot 和 AGNOS 都沒動。要降版請刪除暫存，在確認頁打開進階降版再下載。", "Neither openpilot nor AGNOS was changed. To downgrade, delete the staging area, enable advanced downgrade on the confirm page, then download."))
            sub.danger(L.t("取消（刪除暫存）", "Cancel (delete staging)")) {
                sub.confirm(L.t("取消", "Cancel"), L.t("刪除已下載的暫存。目前的 openpilot 不受影響。", "Deletes the downloaded staging area. Your current openpilot is unaffected."), L.t("刪除暫存", "Delete staging")) { bg(L.t("取消", "Cancel")) { job!!.cancelInstall() } }
            }
            return
        }
        // §9.1：下載完一定再用 stage 目錄的 launch_env.sh 比一次（以 C4 上的檔案為準）
        if (consent == null && stageAgnos.isNotEmpty() && stageAgnos != cur) {
            sub.p(L.t("這版需要 AGNOS $stageAgnos（目前 $cur），要先刷才能切換。", "This version needs AGNOS $stageAgnos (currently $cur); it must be flashed before switching."), Ui.ORANGE)
            pauseNote(sub)
            sub.small(L.t("刷到備用槽，目前的槽不動。請保持供電、不要拔線。", "Flashes to the spare slot; the current slot is untouched. Keep power on and don't unplug."))
            sub.danger(L.t("刷 AGNOS $stageAgnos 到備用系統槽", "Flash AGNOS $stageAgnos to the spare system slot")) {
                consent = AgnosConsent(stageAgnos, cur, false, -1)
                renderedActionsKey = ""
                bg(L.t("刷 AGNOS", "Flash AGNOS")) { plan?.let { startAgnos(consent!!, it) } }
            }
            return
        }
        if (consent != null && (st.agnosStage == "FAILED" || st.agnosInterrupted) && !st.agnosUnitActive) {
            sub.p(if (st.agnosInterrupted) L.t("AGNOS 刷寫被中斷（重開機或斷電）。目前的槽沒動，照常能開機。", "AGNOS flash was interrupted (reboot or power loss). The current slot is untouched and boots normally.") else L.t("AGNOS 刷寫失敗。目前的槽沒動，照常能開機。", "AGNOS flash failed. The current slot is untouched and boots normally."), Ui.RED)
            if (st.slotsSummary.isNotEmpty()) sub.small(L.t("槽狀態：${st.slotsSummary}", "Slot status: ${st.slotsSummary}"))
            pauseNote(sub)
            sub.danger(L.t("重試刷 AGNOS（已刷好的分割區會跳過）", "Retry AGNOS flash (partitions already flashed are skipped)")) {
                renderedActionsKey = ""
                bg(L.t("重試 AGNOS", "Retry AGNOS")) { plan?.let { startAgnos(consent!!, it) } }
            }
            return
        }
        if (!agnosOk) { sub.small(L.t("等 AGNOS 刷好再切換…", "Waiting for AGNOS to finish flashing before switching...")); return }
        sub.p(L.t("✓ 下載完成，等待切換", "✓ Download complete, waiting to switch"), Ui.GREEN)
        switchWarn(sub, st)
        sub.p(L.t("切換步驟：\n", "Switch steps:\n") + switchChecklist(st))
        if (st.message.startsWith("未切換")) sub.p("✗ ${st.message}", Ui.RED)
        val block = st.switchBlock
        when {
            block != null -> sub.p("✗ $block", Ui.RED)
            st.isOffroad.isEmpty() -> sub.small(L.t("讀不到 offroad 狀態（openpilot 可能沒在跑），請自己確認已熄火。", "Can't read offroad state (openpilot may not be running); please confirm the car is off yourself."))
            else -> sub.p(L.t("✓ 目前是 offroad", "✓ Currently offroad"), Ui.GREEN)
        }
        val starting = switchStarting()
        sub.danger(if (starting) L.t("切換啟動中…", "Starting switch...") else L.t("切換", "Switch"), enabled = block == null && !starting) {
            beginSwitch()
        }
        sub.danger(L.t("取消（刪除暫存）", "Cancel (delete staging)")) {
            sub.confirm(L.t("取消", "Cancel"), L.t("刪除已下載的暫存。目前的 openpilot 不受影響。", "Deletes the downloaded staging area. Your current openpilot is unaffected."), L.t("刪除暫存", "Delete staging")) { bg(L.t("取消", "Cancel")) { job!!.cancelInstall() } }
        }
    }

    /** v0.3 進階降版：唯讀裝置檢查 → 完整警告 → 確認 → 刷到備用槽。刷寫絕不自動開始。
     *  v0.6（Merlin 要求）：不用再打字；按鈕上就寫「降版 <版本>」。
     *  v0.7（Merlin：流程簡化）：裝置檢查（唯讀）下載完自動跑；警告就在按鈕上方，按「降版 <版本>」直接開始，不再跳第二次對話框。 */
    private fun renderDowngrade(st: JobStatus, sub: Ui, cur: String, tgt: String) {
        sub.p(L.t("降版 AGNOS $cur → $tgt", "Downgrade AGNOS $cur -> $tgt"), Ui.ORANGE)
        val dc = st.devcheck
        val running = st.devcheckUnitActive || dc.kind == DevcheckResult.Kind.RUNNING
        sub.p(L.t("裝置檢查：", "Device check:") + (if (running) DevcheckResult(DevcheckResult.Kind.RUNNING).zh() else dc.zh()),
            when (dc.kind) {
                DevcheckResult.Kind.SUPPORTED -> Ui.GREEN
                DevcheckResult.Kind.NONE, DevcheckResult.Kind.RUNNING -> null
                else -> Ui.RED
            })
        val cancel = {
            sub.danger(L.t("取消（刪除暫存）", "Cancel (delete staging)")) {
                sub.confirm(L.t("取消", "Cancel"), L.t("刪除已下載的暫存。目前的 openpilot 不受影響。", "Deletes the downloaded staging area. Your current openpilot is unaffected."), L.t("刪除暫存", "Delete staging")) { bg(L.t("取消", "Cancel")) { job!!.cancelInstall() } }
            }
        }
        if (running) { cancel(); return }
        // v0.7：裝置檢查是唯讀的，下載完自動開始，不用再按一次（同一份暫存只自動跑一次；失敗或結果不對時才顯示「重新檢查」）
        val dcKey = "${st.stageInfo["HEAD"]}|$tgt"
        if (dc.kind == DevcheckResult.Kind.NONE && devcheckAutoKey != dcKey) {
            devcheckAutoKey = dcKey
            renderedActionsKey = ""
            sub.small(L.t("正在啟動裝置檢查（唯讀）…", "Starting device check (read-only)..."))
            bg(L.t("裝置檢查", "Device check")) { plan?.let { if (it.useProxy) ensureProxy(); if (!job!!.startDevcheck(it)) log(L.t("-- 裝置檢查已經在進行中，不重複啟動", "-- Device check already in progress; not starting again")) } }
            cancel(); return
        }
        val supported = dc.kind == DevcheckResult.Kind.SUPPORTED && dc.version == tgt
        if (!supported) {
            if (dc.kind == DevcheckResult.Kind.SUPPORTED) sub.p(L.t("檢查結果是別的版本（${dc.version}），請重新檢查。", "The check result is for a different version (${dc.version}); please re-check."), Ui.ORANGE)
            sub.button(if (dc.kind == DevcheckResult.Kind.NONE) L.t("檢查目標 AGNOS 是否支援這台 ${Dev.n}（唯讀）", "Check whether the target AGNOS supports this ${Dev.n} (read-only)") else L.t("重新檢查（唯讀）", "Re-check (read-only)")) {
                renderedActionsKey = ""
                bg(L.t("裝置檢查", "Device check")) { plan?.let { if (it.useProxy) ensureProxy(); if (!job!!.startDevcheck(it)) log(L.t("-- 裝置檢查已經在進行中，不重複啟動", "-- Device check already in progress; not starting again")) } }
            }
            cancel(); return
        }
        sub.p(AgnosPolicy.downgradeWarning(cur, tgt), Ui.RED)
        val phrase = AgnosPolicy.phrase(tgt)
        sub.danger(phrase) {
            // v0.7：上面的紅字警告就是確認畫面；按鈕上的字就是確認文字，C4 端腳本一樣會檢查 CONFIRM_TEXT 等於「降版 <版本>」
            val ack = try { DowngradeAck(tgt, phrase, dc) } catch (e: IllegalArgumentException) { sub.info(L.t("不能開始", "Can't start"), e.message ?: ""); return@danger }
            consent = AgnosConsent(tgt, cur, false, -1, ack)
            renderedActionsKey = ""
            bg(L.t("刷 AGNOS（降版）", "Flash AGNOS (downgrade)")) { plan?.let { startAgnos(consent!!, it) } }
        }
        cancel()
    }

    /** v0.14：C4 上 AGNOS 刷寫、切換、還原、清槽還在跑時 reboot() 會拒絕（顯示原因，連線不斷）；送出成功才當作斷線。 */
    private fun rebootNow() {
        // v0.19：切換後重開、分支沒有 prebuilt → 斷線畫面提醒第一次開機要編譯
        val build = lastStatus?.let { it.stage == "SWITCHED" && needsBuild(it) } ?: false
        bg(L.t("重開機", "Reboot")) {
            job!!.reboot()
            log(L.t("-- 已送出重開機", "-- Reboot command sent"))
            // 輪詢或 USB 拔除可能先觸發斷線畫面，所以用旗標，誰先到都顯示編譯提醒
            ui { buildNoticePending = build; onDisconnected(L.t("${Dev.n} 正在重開機", "${Dev.n} is rebooting")) }
        }
    }

    private fun renderSwitched(st: JobStatus, sub: Ui) {
        sub.p(L.t("✓ 已切換。重開機後新版才會啟動。", "✓ Switched. The new version starts after reboot."), Ui.GREEN)
        sub.p(switchChecklist(st))
        if (needsBuild(st)) buildNote(sub)
        val c = consent
        if (c != null && c.force && st.agnosStage == "AGNOS_READY") {
            sub.p(L.t("強制重刷：版本相同，要另外確認才切到新槽。", "Force reflash: the version matches, so switching to the new slot needs an extra confirm."), Ui.ORANGE)
            sub.danger(L.t("切到剛刷好的 AGNOS 槽（第二次確認）", "Switch to the freshly flashed AGNOS slot (second confirm)")) {
                sub.confirm(L.t("切換系統槽", "Switch system slot"), L.t("用 agnos.py --verify 檢查備用槽，通過才設成下次開機的槽；不通過什麼都不改。", "Checks the spare slot with agnos.py --verify; only sets it as the next boot slot if it passes, otherwise nothing is changed."), L.t("切換系統槽", "Switch system slot")) {
                    renderedActionsKey = ""
                    bg(L.t("切換系統槽", "Switch system slot")) { if (!job!!.startAgnosSwap(AgnosSwapConsent(secondConfirm = true))) log(L.t("-- 切槽驗證已經在進行中，不重複啟動", "-- Slot-switch verify already in progress; not starting again")) }
                }
            }
        }
        if (st.agnosStage == "AGNOS_SWAP" || st.agnosUnitActive) { sub.small(L.t("驗證並切槽中…", "Verifying and switching slot...")); return }
        sub.small((if (consent != null && !(consent!!.force)) L.t("開機時會驗證並切到新 AGNOS 槽，會多重開一次。", "At boot it verifies and switches to the new AGNOS slot, with one extra reboot.") else "") +
            (if (consent?.downgradeAck != null) L.t("降版：開不了機會自動退回舊槽；開得了機但硬體異常不會自動退回。", "Downgrade: if it won't boot it rolls back to the old slot automatically; if it boots but the hardware misbehaves it won't roll back automatically.") else "") +
            L.t("重開好再按「接上 ${Dev.n}」驗證。", "After reboot, tap \"Connect ${Dev.n}\" to verify."))
        sub.danger(L.t("重開 ${Dev.n}", "Reboot ${Dev.n}")) { rebootNow() }
    }

    // ------------------------------------------------------------------ 重開機後驗證（§9.4）

    /** v0.19：編譯中自動重新驗證（每 10 秒），離開這頁就停。 */
    private var verifyToken = 0
    private var buildSeenAt = 0L

    private fun showVerify() {
        screen = "verify"; polling = false
        val token = ++verifyToken
        ui.clear(); ui.header(L.t("重開機後驗證", "Verify after reboot"), L.t("返回", "Back")) { showInfoRefresh() }
        val t = ui.card().p(L.t("讀取中…", "Reading..."))
        bg(L.t("驗證", "Verify")) {
            val kv = job!!.verifyAfterReboot()
            log(L.t("-- 驗證：$kv", "-- Verify: $kv"))
            val p = plan
            val managerUp = kv["manager"].orEmpty().isNotBlank()
            // v0.19：manager 還沒起來、build.py 或 scons 在跑 → 第一次開機編譯中（分支名稱等 manager 起來才會更新，不算不符）
            val building = !managerUp && (kv["build"].orEmpty().isNotBlank() || kv["sc_pid"].orEmpty().isNotBlank())
            if (building && buildSeenAt == 0L) buildSeenAt = System.currentTimeMillis()
            if (!building) buildSeenAt = 0L
            val lines = ArrayList<String>()
            fun ok(b: Boolean) = if (b) "✓" else "✗"
            if (building) {
                val min = (System.currentTimeMillis() - buildSeenAt) / 60000
                lines += L.t("⏳ 編譯中，請稍候（已等 ${min} 分鐘，可能需要較長時間）", "⏳ Compiling, please wait (${min} min so far; this can take a while)")
            } else lines += L.t("${ok(managerUp)} manager ${if (managerUp) "在跑" else "沒在跑"}", "${ok(managerUp)} manager ${if (managerUp) "running" else "not running"}")
            if (p != null) {
                lines += L.t("${ok(kv["head"] == p.expectSha)} 版本：${kv["head"].orEmpty().take(12)}（目標 ${p.expectSha.take(12)}）", "${ok(kv["head"] == p.expectSha)} Version: ${kv["head"].orEmpty().take(12)} (target ${p.expectSha.take(12)})")
                lines += L.t("${ok(kv["branch"] == p.branch)} 分支：${kv["branch"]}", "${ok(kv["branch"] == p.branch)} Branch: ${kv["branch"]}")
                lines += if (managerUp) L.t("${ok(kv["p_branch"] == p.branch)} openpilot 記錄的分支（GitBranch）：${kv["p_branch"]}", "${ok(kv["p_branch"] == p.branch)} Branch openpilot recorded (GitBranch): ${kv["p_branch"]}")
                    else L.t("• openpilot 記錄的分支：manager 起來後才更新（目前 ${kv["p_branch"].orEmpty().ifBlank { "空" }}）", "• Branch openpilot recorded: updates only after manager is up (currently ${kv["p_branch"].orEmpty().ifBlank { "empty" }})")
            }
            lines += L.t("• AGNOS：${kv["agnos"]}，目前槽：${kv["slot"]}", "• AGNOS: ${kv["agnos"]}, current slot: ${kv["slot"]}")
            if (kv["prebuilt"] == "0") lines += L.t("• 這個版本沒有 prebuilt（第一次開機要編譯）", "• This version has no prebuilt (first boot must compile)")
            lines += L.t("${ok((kv["tb"]?.toIntOrNull() ?: 0) == 0)} 啟動畫面 ${if ((kv["tb"]?.toIntOrNull() ?: 0) == 0) "沒有 Python 錯誤" else "有 Python 錯誤（Traceback）"}", "${ok((kv["tb"]?.toIntOrNull() ?: 0) == 0)} Boot screen ${if ((kv["tb"]?.toIntOrNull() ?: 0) == 0) "no Python errors" else "has a Python error (Traceback)"}")
            ui {
                if (token != verifyToken || screen != "verify") return@ui
                t.text = lines.joinToString("\n")
                if (building) {
                    ui.p(L.t("編譯完成前請勿重開機或拔電。每 10 秒自動更新，不會逾時。", "Don't reboot or cut power before compiling finishes. Auto-refreshes every 10 s, no timeout."), Ui.RED).setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                    main.postDelayed({ if (token == verifyToken && screen == "verify") showVerify() }, 10000)
                } else if (!managerUp) ui.small(L.t("manager 還沒起來可以等一兩分鐘再驗證。", "If manager isn't up yet, wait a minute or two and verify again."))
                ui.button(L.t("再驗證一次", "Verify again")) { showVerify() }
                ui.button(L.t("儲存報告", "Save report")) { saveReport() }
                ui.button(L.t("回 ${Dev.n} 資訊", "Back to ${Dev.n} info")) { showInfoRefresh() }
            }
        }
    }

    // ------------------------------------------------------------------ S8 備份與還原

    private fun showBackups() {
        screen = "backups"; polling = false
        val p = pre ?: return
        ui.clear(); ui.header(L.t("備份與還原", "Backup & restore"), L.t("返回", "Back")) { showInfo() }
        ui.small(L.t("備份在 /data/c4i/backup/。還原時目前版本也會留成備份。新的在上面。", "Backups are in /data/c4i/backup/. Restoring also keeps the current version as a backup. Newest on top."))
        // v0.14：AGNOS 刷寫、切換、下載還在跑時不能還原（2026-12-15 03:36 實測：刷寫途中還原＋重開機把刷寫中斷）
        val busy = when { p.agnosActive -> L.t("AGNOS 正在刷寫備用槽", "AGNOS is flashing the spare slot"); p.switchActive -> L.t("正在切換", "Switching"); p.installActive -> L.t("正在下載安裝", "Downloading and installing"); else -> null }
        if (busy != null) ui.p(L.t("✗ $busy，完成前不能還原。", "✗ $busy; can't restore until it finishes."), Ui.RED)
        if (p.backups.isEmpty()) ui.p(L.t("沒有備份。", "No backups."))
        else ui.danger(L.t("清除全部備份（${p.backups.size} 份）", "Clear all backups (${p.backups.size})")) { clearAllBackups(p.backups) }
        val infos = p.backupInfo
        for (b in p.backups.sortedByDescending { BackupInfo(it).ts }) {
            val c = ui.card()   // v0.19：每份備份一張卡片
            // v0.15（Merlin：只有日期編號看不出是哪個版本）：顯示 fork · 分支，下面是 commit、日期、AGNOS、備份時間
            val bi = infos[b] ?: BackupInfo(b)
            c.text(bi.title, 16f, bold = true)
            bi.detail().takeIf { it.isNotEmpty() }?.let { c.small(it) }
            c.small(b)
            c.button(L.t("看大小", "Show size")) { bg(L.t("讀取大小", "Reading size")) { val sz = job!!.backupSize(b); ui { ui.info(b, L.t("大小：${sz.ifBlank { "讀不到" }}", "Size: ${sz.ifBlank { "unknown" }}")) } } }
            c.danger(L.t("還原這份", "Restore this one"), enabled = busy == null) {
                ui.confirm(L.t("還原 ${bi.title}", "Restore ${bi.title}"), L.t("換回 ${bi.oneLine()}。\n目前版本會留成備份，完成後要重開機。", "Switch back to ${bi.oneLine()}.\nThe current version is kept as a backup; reboot when done."), L.t("還原", "Restore")) {
                    bg(L.t("還原", "Restore")) {
                        session!!.deployScripts(assetSrc)
                        if (!job!!.startRestore(b)) log(L.t("-- 還原已經在進行中，不重複啟動", "-- Restore already in progress; not starting again"))
                        ui { showProgress() }
                    }
                }
            }
            c.danger(L.t("刪除這份", "Delete this one")) {
                ui.confirm(L.t("刪除 ${bi.title}", "Delete ${bi.title}"), L.t("永久刪除 ${bi.oneLine()}，刪了就不能還原。", "Permanently delete ${bi.oneLine()}; once deleted it can't be restored."), L.t("刪除", "Delete")) {
                    bg(L.t("刪除備份", "Delete backup")) {
                        val r = job!!.deleteBackup(b)
                        log(L.t("-- 刪除 $b：rc=${r.rc} ${r.out.trim()}", "-- Delete $b: rc=${r.rc} ${r.out.trim()}"))
                        pre = Preflight.run(session!!, assetSrc); ui { showBackups() }
                    }
                }
            }
        }
        ui.button(L.t("回 ${Dev.n} 資訊", "Back to ${Dev.n} info")) { showInfo() }
    }

    /** v0.6：清除全部備份。先在 C4 讀每份大小（唯讀），列出來再確認；只刪 /data/c4i/backup/ 底下的備份。 */
    private fun clearAllBackups(names: List<String>) {
        bg(L.t("讀取備份大小", "Reading backup sizes")) {
            val sizes = job!!.backupSizesKb(names)
            val total = sizes.values.filter { it > 0 }.sum()
            val infos = pre?.backupInfo ?: emptyMap()
            val list = sizes.entries.joinToString("\n") { (n, kb) -> L.t("• ${(infos[n] ?: BackupInfo(n)).oneLine()}，${if (kb >= 0) kbText(kb) else "大小讀不到"}", "• ${(infos[n] ?: BackupInfo(n)).oneLine()}, ${if (kb >= 0) kbText(kb) else "size unknown"}") }
            ui {
                ui.confirm(L.t("清除全部備份（${sizes.size} 份）", "Clear all backups (${sizes.size})"),
                    L.t("會永久刪除下面這些備份，刪了就不能還原：\n\n$list\n\n大約可以空出 ${kbText(total)}。\n\n", "This permanently deletes the backups below; once deleted they can't be restored:\n\n$list\n\nFrees about ${kbText(total)}.\n\n") +
                        L.t("目前正在用的 /data/openpilot 不會被動到。", "The /data/openpilot in use now is not touched."), L.t("全部刪除", "Delete all")) {
                    bg(L.t("清除全部備份", "Clear all backups")) {
                        val r = job!!.deleteBackups(sizes.keys.toList())
                        log(L.t("-- 清除全部備份：rc=${r.rc}\n${r.out.trim()}", "-- Clear all backups: rc=${r.rc}\n${r.out.trim()}"))
                        pre = Preflight.run(session!!, assetSrc)
                        ui {
                            showBackups()
                            ui.info(if (r.ok) L.t("已清除備份", "Backups cleared") else L.t("清除備份沒有完成", "Clearing backups didn't finish"), r.out.trim().lines().filter { !it.startsWith("/dev") && !it.startsWith("Filesystem") }
                                .joinToString("\n").ifBlank { "rc=${r.rc}" } + L.t("\n\n剩下 ${pre?.backups?.size ?: 0} 份備份。", "\n\n${pre?.backups?.size ?: 0} backups left."))
                        }
                    }
                }
            }
        }
    }

    private fun kbText(kb: Long): String = when {
        kb >= 1024L * 1024 -> String.format(Locale.US, "%.1f GB", kb / 1048576.0)
        kb >= 1024 -> String.format(Locale.US, "%.0f MB", kb / 1024.0)
        else -> "$kb KB"
    }

    // ------------------------------------------------------------------ v0.6 清除舊 AGNOS 槽

    private var slotWipeBoot = false

    private fun showSlotClear() {
        screen = "slotclear"; polling = false; slotWipeBoot = false
        ui.clear(); ui.header(L.t("清除舊系統槽", "Clear old system slot"), L.t("返回", "Back")) { showInfoRefresh() }
        ui.card().apply { tagRow(L.t("槽狀態", "Slot status"), L.t("讀取中", "Reading")); small(L.t("讀取 ${Dev.n} 的槽狀態（唯讀）…", "Reading ${Dev.n}'s slot status (read-only)...")) }
        bg(L.t("讀取槽狀態", "Reading slot status")) {
            session!!.deployScripts(assetSrc)
            val info = job!!.spareInfo()
            log(L.t("-- 舊槽檢查：\n", "-- Old slot check:\n") + info.raw.trim())
            ui { if (screen == "slotclear") renderSlotClear(info) }
        }
    }

    private fun renderSlotClear(info: SpareInfo) {
        ui.clear(); ui.header(L.t("清除舊系統槽", "Clear old system slot"), L.t("返回", "Back")) { showInfoRefresh() }
        val sc = ui.card()
        sc.tagRow(L.t("槽狀態", "Slot status"), if (!info.ok) L.t("不能清除", "Can't clear") else if (info.alreadyUnbootable) L.t("已清除", "Cleared") else L.t("可清除", "Can clear"),
            if (!info.ok) Ui.RED else if (info.alreadyUnbootable) Ui.GREEN else Ui.ORANGE)
        if (info.current.isNotBlank()) sc.p(L.t("目前開機：${info.current}（AGNOS ${info.currentVersion.ifBlank { "?" }}）", "Current boot: ${info.current} (AGNOS ${info.currentVersion.ifBlank { "?" }})"))
        if (info.spare.isNotBlank()) sc.p(L.t("舊槽：${info.spare}（AGNOS ${info.spareVersion.ifBlank { "讀不到" }}）", "Old slot: ${info.spare} (AGNOS ${info.spareVersion.ifBlank { "unknown" }})"))
        if (info.summary.isNotBlank()) sc.small("GPT：${info.summary}")
        if (!info.ok) {
            sc.p(L.t("不能清除：${info.reason}", "Can't clear: ${info.reason}"), Ui.RED)
            ui.button(L.t("重新讀取", "Re-read")) { showSlotClear() }
            ui.button(L.t("回 ${Dev.n} 資訊", "Back to ${Dev.n} info")) { showInfoRefresh() }
            return
        }
        val sp = info.spare
        // v0.19（Merlin：清過 _a 之後就不用再出現清除選項）：備用槽已不可開機 → 只顯示狀態，不給按鈕。
        // 之後這個槽刷進新 AGNOS 並切過去開機成功，GPT 會變回可開機，按鈕自然再出現。
        if (info.alreadyUnbootable) {
            sc.p(L.t("✓ $sp 已清除（不可開機），不用再清。", "✓ $sp is already cleared (won't boot); no need to clear again."), Ui.GREEN)
            sc.small(L.t("${info.current} 開不了機時沒有退路，只能用 flash.comma.ai 重刷。", "If ${info.current} won't boot there's no fallback; you can only reflash via flash.comma.ai."))
            ui.button(L.t("回 ${Dev.n} 資訊", "Back to ${Dev.n} info")) { showInfoRefresh() }
            return
        }
        // v0.19：警告＋勾選＋按鈕放上面，詳細說明放按鈕下面
        val ac = ui.card()
        ac.p(L.t("清除後沒有退路：${info.current} 開不了機只能用 flash.comma.ai 重刷。", "No fallback after clearing: if ${info.current} won't boot you can only reflash via flash.comma.ai."), Ui.RED)
        ac.check(L.t("同時把 boot$sp 寫 0（不能復原，只能重刷 AGNOS）", "Also zero boot$sp (not recoverable; only reflashing AGNOS fixes it)"), false) { slotWipeBoot = it }
        // v0.7（Merlin：不要打字、流程簡化）：上面的警告就是確認畫面，按「清除 _x」直接開始；C4 腳本會再全部檢查一次
        val phrase = SpareInfo.phrase(sp)
        ac.danger(phrase) {
            val consent = try { SlotClearConsent(info, phrase, slotWipeBoot) } catch (e: IllegalArgumentException) { ui.info(L.t("不能開始", "Can't start"), e.message ?: ""); return@danger }
            bg(L.t("清除舊系統槽", "Clear old system slot")) {
                if (job!!.startSlotClear(consent)) log(L.t("-- 已啟動清除舊系統槽：$sp wipeBoot=${consent.wipeBoot}", "-- Clearing old system slot started: $sp wipeBoot=${consent.wipeBoot}"))
                else log(L.t("-- 清除舊系統槽已經在進行中，不重複啟動", "-- Clearing old system slot already in progress; not starting again"))
                ui { showSlotClearRun() }
            }
        }
        val dc = ui.card()
        dc.tagRow(L.t("會做什麼", "What it does"), L.t("說明", "Help"))
        dc.small(L.t("1. 用 abctl 把 $sp 標成不可開機（資料不動）。\n", "1. Mark $sp unbootable with abctl (data untouched).\n") +
            L.t("2.（有勾才做）把 boot$sp 寫 0（${if (info.bootBytes > 0) kbText(info.bootBytes / 1024) else "大小讀不到"}）。\n", "2. (only if ticked) Zero boot$sp (${if (info.bootBytes > 0) kbText(info.bootBytes / 1024) else "size unknown"}).\n") +
            L.t("不會動：${info.current}、system、開機韌體、/data。不會多出空間。", "Untouched: ${info.current}, system, boot firmware, /data. Does not free up space.") +
            (if (info.spareVersion.isNotBlank()) L.t("\n舊槽版本來源：${info.spareVersionSource}", "\nOld slot version source: ${info.spareVersionSource}") else ""))
    }

    private fun showSlotClearRun() {
        screen = "slotclear-run"
        ui.clear(); ui.header(L.t("清除舊系統槽", "Clear old system slot"))
        val rc = ui.card()
        val line = rc.p(L.t("讀取狀態…", "Reading status..."))
        val slots = rc.small("")
        ui.button(L.t("儲存報告", "Save report")) { saveReport() }
        ui.button(L.t("回 ${Dev.n} 資訊", "Back to ${Dev.n} info")) { showInfoRefresh() }
        fun poll() {
            if (screen != "slotclear-run") return
            worker.execute {
                val st = try { job?.slotClearStatus() } catch (e: Exception) { null }
                ui {
                    if (screen != "slotclear-run") return@ui
                    if (st == null) { line.text = L.t("讀不到狀態（連線可能中斷）", "Can't read status (connection may be lost)"); return@ui }
                    val (state, active, summary) = st
                    val kind = state.substringBefore(' ')
                    val msg = state.substringAfter(' ', "")
                    line.text = when (kind) {
                        "DONE" -> L.t("完成：$msg", "Done: $msg")
                        "FAILED" -> L.t("停止：$msg", "Stopped: $msg")
                        "MARK" -> L.t("正在把 $msg 標成不可開機…", "Marking $msg unbootable...")
                        "WIPE" -> L.t("正在把 $msg 寫 0…", "Zeroing $msg...")
                        "CHECK" -> L.t("${Dev.n} 正在重新檢查槽狀態…", "${Dev.n} is re-checking slot status...")
                        else -> if (active) L.t("執行中…", "Running...") else L.t("還沒有狀態", "No status yet")
                    }
                    line.setTextColor(when (kind) { "DONE" -> Ui.GREEN; "FAILED" -> Ui.RED; else -> Ui.TEXT })
                    if (summary.isNotBlank()) slots.text = L.t("GPT 槽狀態：$summary", "GPT slot status: $summary")
                    slotClearActive = active || kind !in setOf("DONE", "FAILED", "")
                    if (active || kind !in setOf("DONE", "FAILED")) main.postDelayed({ poll() }, 2000)
                }
            }
        }
        poll()
    }

    // ------------------------------------------------------------------ 日誌、報告

    private fun showLog() {
        screen = "log"
        ui.clear(); ui.header(L.t("日誌", "Log"), L.t("返回", "Back")) { if (adb != null) showInfo() else showHome() }
        ui.button(L.t("儲存報告", "Save report")) { saveReport() }
        ui.card().mono(logText().takeLast(60_000))
        scrollToBottom()   // v0.11：直接看最新的
    }

    private fun reportText(c4extra: String = ""): String = buildString {
        append(L.t("DP安裝器報告 v$APP_VERSION（裝置：${Dev.model?.label ?: "OP（未連線）"}）\n", "DP Installer report v$APP_VERSION (device: ${Dev.model?.label ?: "OP (not connected)"})\n"))
        append(L.t("時間：", "Time: ")).append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date())).append('\n')
        append(L.t("手機：${Build.MANUFACTURER} ${Build.MODEL}（Android ${Build.VERSION.RELEASE} / API ${Build.VERSION.SDK_INT}）\n", "Phone: ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE} / API ${Build.VERSION.SDK_INT})\n"))
        append("USB_STATE：${UsbLink.phoneRole(this@MainActivity).raw}\n")
        plan?.let { append(L.t("安裝設定：${it.url} 分支 ${it.branch} commit ${it.expectSha} 經手機上網=${it.useProxy} adbwatch開機=${it.adbwatchAtBoot} 進階降版=${it.allowDowngrade}\n", "Install settings: ${it.url} branch ${it.branch} commit ${it.expectSha} via-phone-net=${it.useProxy} adbwatch-at-boot=${it.adbwatchAtBoot} advanced-downgrade=${it.allowDowngrade}\n")) }
        consent?.let { append(L.t("AGNOS 同意：${it.currentVersion} → ${it.targetVersion} force=${it.force} 降版確認=${it.downgradeAck != null} 暫停openpilot=一律\n", "AGNOS consent: ${it.currentVersion} -> ${it.targetVersion} force=${it.force} downgrade-ack=${it.downgradeAck != null} pause-openpilot=always\n")) }
        resolved?.let { append(L.t("查詢結果：AGNOS=${it.agnosVersion} prebuilt=${it.prebuilt} manifest=${it.agnos?.manifestPath} 分割區=${it.agnos?.partitions} 下載=${it.agnos?.downloadBytes}\n", "Lookup result: AGNOS=${it.agnosVersion} prebuilt=${it.prebuilt} manifest=${it.agnos?.manifestPath} partitions=${it.agnos?.partitions} download=${it.agnos?.downloadBytes}\n")) }
        pre?.let { p ->
            append(L.t("\n== 安裝前檢查 ==\n", "\n== Pre-install check ==\n"))
            for (i in p.items()) append("[${i.level}] ${i.title}：${i.detail}\n")
            append(L.t("\n== 原始值 ==\n", "\n== Raw values ==\n"))
            for ((k, v) in p.kv) if (!k.endsWith("_b64")) append("$k=$v\n")
            append("continue.sh:\n").append(p.continueSh).append('\n')
        }
        lastStatus?.let {
            val rb = if (it.rebootedSinceState && it.stage in setOf("SWITCHED", "RESTORED")) L.t("（之後已重開機）", "(rebooted since)") else ""
            append(L.t("\n== 最後狀態 ==\n${it.stage} ${it.stagePct} ${it.message}$rb\nAGNOS：${it.agnosState}${if (it.agnosInterrupted) "（被中斷）" else ""}\n裝置檢查：${it.devcheckState}\n${it.logTail}\n", "\n== Last state ==\n${it.stage} ${it.stagePct} ${it.message}$rb\nAGNOS: ${it.agnosState}${if (it.agnosInterrupted) " (interrupted)" else ""}\nDevice check: ${it.devcheckState}\n${it.logTail}\n"))
            // v0.14：一律附上最後一次讀到的 agnos.log 結尾（拔線後存報告也有）
            if (it.agnosLogTail.isNotBlank()) append(L.t("\n== agnos.log 最後幾行（最後一次輪詢）==\n${it.agnosLogTail}\n", "\n== Last lines of agnos.log (last poll) ==\n${it.agnosLogTail}\n"))
        }
        if (c4extra.isNotBlank()) append(c4extra)
        else append(L.t("\n（存報告時沒有連著 ${Dev.n}，槽狀態和完整 agnos.log 讀不到）\n", "\n(Not connected to ${Dev.n} when saving; slot status and the full agnos.log couldn't be read)\n"))
        proxy?.let { append("\n").append(it.summary()).append('\n') }
        append(L.t("\n== 日誌 ==\n", "\n== Log ==\n")).append(logText()).append('\n')
    }

    /** v0.4：報告額外從 C4 讀（唯讀）：現在的 GPT 槽狀態、agnos.log 最後一段。沒連線時略過。 */
    private fun c4ReportExtra(): String {
        val j = job ?: return ""
        return buildString {
            try { append(L.t("\n== 槽狀態（現在讀 GPT，唯讀）==\n", "\n== Slot status (reading GPT now, read-only) ==\n")).append(j.readSlotsNow().trim().ifEmpty { L.t("（讀不到）", "(couldn't read)") }).append('\n') }
            catch (e: Exception) { append(L.t("（讀不到：${e.message}）\n", "(couldn't read: ${e.message})\n")) }
            try {
                val (st, active, _) = j.slotClearStatus()
                if (st.isNotBlank() || active) {
                    append(L.t("\n== 清除舊 AGNOS 槽（slotclear.state）==\n", "\n== Clear old AGNOS slot (slotclear.state) ==\n")).append(st.ifBlank { L.t("（還沒有狀態）", "(no status yet)") }).append(if (active) L.t("（執行中）", "(running)") else "").append('\n')
                    // v0.16（09:13 報告）：清槽紀錄是舊的，之後又刷過 AGNOS 時註明，避免誤會現在的槽被清掉
                    val ft = try { j.fileTimes("slotclear.state", "agnos.state") } catch (e: Exception) { emptyMap() }
                    val sc = ft["slotclear.state"]; val ag = ft["agnos.state"]
                    val fmt = SimpleDateFormat("MM/dd HH:mm", Locale.US)
                    if (sc != null) append(L.t("（這是 ${fmt.format(Date(sc * 1000))} 的紀錄", "(this is the record from ${fmt.format(Date(sc * 1000))}"))
                        .append(if (!active && ag != null && ag > sc) L.t("；之後 ${fmt.format(Date(ag * 1000))} 又刷過 AGNOS，現在的槽以上面「槽狀態」為準）\n", "; AGNOS was flashed again at ${fmt.format(Date(ag * 1000))}, so the current slot follows \"Slot status\" above)\n") else "）\n")
                }
            } catch (e: Exception) { append(L.t("（清除舊系統槽狀態讀不到：${e.message}）\n", "(couldn't read clear-old-slot status: ${e.message})\n")) }
            try {
                val t = j.agnosLogTail()
                if (t.isNotBlank()) append(L.t("\n== agnos.log（最後 12000 位元組）==\n", "\n== agnos.log (last 12000 bytes) ==\n")).append(t.trimEnd()).append('\n')
            } catch (e: Exception) { append(L.t("\n（agnos.log 讀不到：${e.message}）\n", "\n(couldn't read agnos.log: ${e.message})\n")) }
        }
    }

    private fun saveReport() {
        // v0.4：先在背景從 C4 讀槽狀態與 agnos.log，回到畫面執行緒組報告（報告用到的欄位都在畫面執行緒更新），再存檔
        worker.execute {
            val extra = try { c4ReportExtra() } catch (e: Exception) { "" }
            ui {
                val text = reportText(extra)
                worker.execute {
                    try {
                        val name = "c4installer-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".txt"
                        val saved = ReportSaver.save(this, name, "text/plain", text)
                        ui {
                            ui.confirm(L.t("報告已儲存", "Report saved"), L.t("存在 ${saved.location}", "Saved to ${saved.location}"), L.t("分享", "Share")) { startActivity(ReportSaver.shareIntent(listOf(saved), text)) }
                        }
                    } catch (e: Exception) { ui { ui.info(L.t("儲存失敗", "Save failed"), e.message ?: "") } }
                }
            }
        }
    }

    // ------------------------------------------------------------------ USB 權限與拔線

    private fun withPermission(dev: UsbDevice, cb: (Boolean) -> Unit) {
        if (usb.hasPermission(dev)) return cb(true)
        permissionCallback = cb
        val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        val pi = PendingIntent.getBroadcast(this, 0, Intent(ACTION_USB_PERMISSION).setPackage(packageName), flags)
        usb.requestPermission(dev, pi)
    }

    private val permissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != ACTION_USB_PERMISSION) return
            val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
            val cb = permissionCallback; permissionCallback = null
            cb?.invoke(granted)
        }
    }

    private val detachReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != UsbManager.ACTION_USB_DEVICE_DETACHED) return
            @Suppress("DEPRECATION")
            val d = intent.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE)
            val cur = adbDevice
            if (cur != null && d != null && d.deviceName == cur.deviceName) {
                log(L.t("-- ${Dev.n} 已拔除（E-DETACH）", "-- ${Dev.n} unplugged (E-DETACH)"))
                onDisconnected(L.t("${Dev.n} 的 USB 已拔除", "${Dev.n}'s USB was unplugged"))
            }
        }
    }

    private fun registerReceivers() {
        val permFilter = IntentFilter(ACTION_USB_PERMISSION)
        val detachFilter = IntentFilter(UsbManager.ACTION_USB_DEVICE_DETACHED)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(permissionReceiver, permFilter, Context.RECEIVER_NOT_EXPORTED)
            registerReceiver(detachReceiver, detachFilter, Context.RECEIVER_EXPORTED)
        } else {
            registerReceiver(permissionReceiver, permFilter)
            registerReceiver(detachReceiver, detachFilter)
        }
    }

    // ------------------------------------------------------------------ 設定

    private fun getPrefs() = getSharedPreferences("c4installer", Context.MODE_PRIVATE)

    private fun presets(): List<String> =
        getPrefs().getString("presets", null)?.split('\n')?.filter { it.isNotBlank() } ?: PRESETS_DEFAULT

    private fun addPreset(s: String) {
        val t = s.trim(); if (t.isEmpty()) return
        val l = presets().toMutableList(); if (t !in l) l += t
        getPrefs().edit().putString("presets", l.joinToString("\n")).apply()
    }

    private fun savePlan(p: InstallPlan) {
        getPrefs().edit().putString("plan.url", p.url).putString("plan.branch", p.branch).putString("plan.sha", p.expectSha)
            .putBoolean("plan.proxy", p.useProxy).putBoolean("plan.atBoot", p.adbwatchAtBoot).apply()
    }

    private fun loadPlan() {
        val sp = getPrefs()
        val url = sp.getString("plan.url", null) ?: return
        plan = InstallPlan(url, sp.getString("plan.branch", "") ?: "", sp.getString("plan.sha", "") ?: "",
            sp.getBoolean("plan.proxy", false), PROXY_PORT, sp.getBoolean("plan.atBoot", false))
    }
}
