package tw.c4tools.installer.c4
import tw.c4tools.installer.L

import java.util.Base64

/**
 * 安裝前檢查（設計文件 §9.1，P1–P12）。C4 端只跑唯讀指令（assets/c4i/preflight.sh），
 * 這裡把 key=value 解析成畫面上的檢查項目。
 */
class Preflight(val kv: Map<String, String>, val phoneEpochSec: Long) {

    enum class Level { OK, INFO, WARN, BLOCK }
    data class Item(val id: String, val title: String, val level: Level, val detail: String)

    operator fun get(k: String): String = kv[k] ?: ""
    private fun b64(k: String): String = try {
        String(Base64.getDecoder().decode(this[k]), Charsets.UTF_8)
    } catch (_: Exception) { "" }

    val model get() = this["model"]
    val uidRoot get() = this["uid"].trim() == "0"
    val agnos get() = this["agnos"]
    val isMici get() = device == DeviceModel.MICI
    /** v0.9：tici（comma 3）、tizi（comma 3X）、mici（comma 4）；其他 = null → 停止 */
    val device: DeviceModel? get() = DeviceModel.fromDt(model)
    val dataAvailKb get() = this["data_avail_kb"].toLongOrNull() ?: -1L
    val onroad get() = this["is_onroad"].trim() == "1"
    val opRemote get() = this["op_remote"]
    val opBranch get() = this["op_branch"]
    val opSha get() = this["op_sha"]
    val opAgnos get() = this["op_agnos"]
    val continueSh get() = b64("continue_b64")
    val c4Epoch get() = this["c4_epoch"].toLongOrNull() ?: 0L
    val timeDiffSec get() = if (c4Epoch == 0L) 0L else c4Epoch - phoneEpochSec
    val c4HasNet get() = this["net"].trim().let { it.length == 3 && it[0] in '1'..'5' }
    fun tool(t: String) = this["tool_$t"]
    val state get() = this["state"].trim()
    val stateStage get() = state.substringBefore(' ')
    /** v0.6：狀態檔停在 SWITCHED/RESTORED，但 C4 之後已經重開機過（比 boot_id，不看時鐘）。 */
    val rebootedSinceState get() = rebootedSince(stateStage, this["state_bootid"], this["boot_id"])
    val agnosState get() = this["agnos_state"].trim()
    val stageInfo: Map<String, String> get() = parseKv(b64("stage_info_b64"))
    val installActive get() = this["unit_install"].trim() == "active" || this["unit_install"].trim() == "activating"
    val agnosActive get() = this["unit_agnos"].trim().let { it == "active" || it == "activating" }
    val switchActive get() = this["unit_switch"].trim().let { it == "active" || it == "activating" }
    val adbwatchActive get() = this["unit_adbwatch"].trim() == "active"
    val adbwatchAtBoot get() = (this["adbwatch_boot"].trim().toIntOrNull() ?: 0) > 0
    val backups: List<String> get() = b64("backups_b64").lines().map { it.trim() }.filter { it.startsWith("openpilot-") }
    /** v0.15：每份備份的 fork / 分支 / commit（preflight 直接讀備份目錄的 git；舊版 App 做的備份也讀得到）。 */
    val backupInfo: Map<String, BackupInfo> get() = BackupInfo.parseAll(b64("backup_info_b64"))
    val bootSlot get() = this["boot_slot"].trim()
    val isOfficialContinue get() = continueSh.lines().map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") } == listOf("cd /data/openpilot", "exec ./launch_openpilot.sh")

    /** 有沒有「進行中或做到一半」的工作要接回進度畫面（§9.1 P10、E-BUSY）。 */
    /** v0.14：上次 AGNOS 刷寫被中斷（狀態停在中途、c4i-agnos 已不在跑）。 */
    val agnosInterrupted get() = !agnosActive && agnosState.substringBefore(' ') in JobStatus.AGNOS_RUNNING
    /** v0.14：另一個槽（_a ↔ _b）。 */
    val spareSlot get() = when (bootSlot) { "_a" -> "_b"; "_b" -> "_a"; else -> L.t("備用槽", "Spare slot") }

    val hasJob get() = installActive || agnosActive || switchActive ||
        stateStage in setOf("PREPARE", "FETCH", "CHECKOUT", "SUBMODULE", "LFS", "VERIFY", "READY", "SWITCH")

    fun items(): List<Item> {
        val out = ArrayList<Item>()
        val d = device
        out += when {
            d == null -> Item("P1", L.t("型號", "Model"), Level.BLOCK, L.t("${model.trim('\u0000', ' ', '\n').ifBlank { "讀不到" }}：認不得這個型號。", "${model.trim('\u0000', ' ', '\n').ifBlank { "unknown" }}: unrecognized device model.") +
                L.t("這支 App 只支援 comma 3（tici）、comma 3X（tizi）、comma 4（mici），其他裝置不安裝", "This app supports only comma 3 (tici), comma 3X (tizi) and comma 4 (mici); it won't install on other devices"))
            d.tested -> Item("P1", L.t("型號", "Model"), Level.OK, d.label)
            else -> Item("P1", L.t("型號", "Model"), Level.OK, L.t("${d.label}。這支 App 還沒在 ${d.product} 上實測過，有問題請存報告給我", "${d.label}. This app hasn't been tested on ${d.product} yet; if there's a problem, save a report for me"))
        }
        out += Item("P2", L.t("AGNOS 版本", "AGNOS version"), if (agnos.isBlank()) Level.WARN else Level.OK, agnos.ifBlank { L.t("讀不到 /VERSION", "Couldn't read /VERSION") })
        val gb = dataAvailKb / 1024.0 / 1024.0
        out += when {
            dataAvailKb < 0 -> Item("P3", L.t("/data 剩餘空間", "/data free space"), Level.WARN, L.t("讀不到", "unknown"))
            dataAvailKb < MIN_FREE_KB -> Item("P3", L.t("/data 剩餘空間", "/data free space"), Level.BLOCK, L.t("只剩 %.1f GB，至少要 3 GB（可以到「備份與還原」刪掉舊備份）", "Only %.1f GB left; at least 3 GB is needed (go to \"Backup & restore\" to delete old backups)").format(gb))
            else -> Item("P3", L.t("/data 剩餘空間", "/data free space"), Level.OK, "%.1f GB".format(gb))
        }
        out += if (onroad) Item("P4", L.t("行駛狀態", "Driving state"), Level.BLOCK, L.t("${Dev.n} 在 onroad（行駛中）。請先停車熄火", "${Dev.n} is onroad (driving). Please park and turn the car off first"))
        else if (this["is_offroad"].trim() == "0")
            Item("P4", L.t("行駛狀態", "Driving state"), Level.WARN, L.t("IsOnroad 沒有值，但 IsOffroad=0，兩個狀態不一致。切換會停掉 openpilot，請確認車子已熄火", "IsOnroad has no value but IsOffroad=0; the two states disagree. Switching stops openpilot, so make sure the car is off"))
        else Item("P4", L.t("行駛狀態", "Driving state"), Level.OK, "offroad")
        out += when (this["op_git"]) {
            "1" -> Item("P5", L.t("目前安裝", "Current install"), Level.INFO,
                L.t("$opRemote\n分支 $opBranch，commit ${opSha.take(10)}", "$opRemote\nbranch $opBranch, commit ${opSha.take(10)}") +
                    (if (this["op_date"].isNotBlank()) "（${this["op_date"]}）" else "") +
                    (if ((this["op_dirty"].trim().toIntOrNull() ?: 0) > 0) L.t("\n有 ${this["op_dirty"].trim()} 個本機修改（會跟著舊版一起備份）", "\n${this["op_dirty"].trim()} local changes (backed up with the old version)") else ""))
            "0" -> Item("P5", L.t("目前安裝", "Current install"), Level.INFO, L.t("/data/openpilot 不是 git repo（仍可安裝，舊的會備份）", "/data/openpilot is not a git repo (can still install; the old one is backed up)"))
            else -> Item("P5", L.t("目前安裝", "Current install"), Level.INFO, L.t("沒有 /data/openpilot（全新 ${Dev.n} 或在設定畫面）", "No /data/openpilot (brand-new ${Dev.n} or on the setup screen)"))
        }
        out += if (continueSh.isBlank()) Item("P6", "continue.sh", Level.INFO, L.t("沒有", "None"))
        else if (isOfficialContinue || adbwatchAtBoot) Item("P6", "continue.sh", Level.OK, if (adbwatchAtBoot) L.t("官方內容＋開機自動啟動 adbwatch", "Official content + auto-start adbwatch at boot") else L.t("官方兩行版", "Official two-line version"))
        else Item("P6", "continue.sh", Level.WARN, L.t("內容不是官方版，安裝時會換成官方版（舊的放在備份裡）", "Content is not the official version; it'll be replaced with the official one on install (the old one goes to backup)"))
        val diff = timeDiffSec
        out += if (kotlin.math.abs(diff) > 600) Item("P7", L.t("${Dev.n} 時間", "${Dev.n} time"), Level.WARN, if (onroad) L.t("和手機差 ${diff / 60} 分鐘（行駛中不校正，停車後重新連線會自動校正）", "${diff / 60} min off from the phone (not corrected while driving; auto-corrects after parking and reconnecting)") else L.t("和手機差 ${diff / 60} 分鐘，校正失敗，請看日誌", "${diff / 60} min off from the phone; correction failed, see the log"))
        else Item("P7", L.t("${Dev.n} 時間", "${Dev.n} time"), Level.OK, L.t("和手機差 $diff 秒", "$diff s off from the phone"))
        out += if (c4HasNet) Item("P8", L.t("${Dev.n} 自己的網路", "${Dev.n}'s own network"), Level.INFO, L.t("可以連 GitHub（${this["net"]}）", "Can reach GitHub (${this["net"]})"))
        else Item("P8", L.t("${Dev.n} 自己的網路", "${Dev.n}'s own network"), Level.WARN, L.t("${Dev.n} 沒有連網。安裝前請先讓 ${Dev.n} 連上 Wi-Fi（可連手機熱點），下載走 ${Dev.n} 的 Wi-Fi", "${Dev.n} is offline. Before installing, connect ${Dev.n} to Wi-Fi (a phone hotspot works); the download goes over ${Dev.n}'s Wi-Fi"))
        val missing = listOf("git", "systemd-run", "runuser").filter { tool(it).isBlank() }
        out += if (missing.isNotEmpty()) Item("P9", L.t("${Dev.n} 上的工具", "Tools on ${Dev.n}"), Level.BLOCK, L.t("缺少：${missing.joinToString()}", "Missing: ${missing.joinToString()}"))
        else Item("P9", L.t("${Dev.n} 上的工具", "Tools on ${Dev.n}"), Level.OK, L.t("git、systemd-run、runuser 都有", "git, systemd-run and runuser are all present") +
            (if (tool("git-lfs").isBlank()) L.t("；沒有 git-lfs（需要 LFS 的 fork 會失敗）", "; no git-lfs (forks that need LFS will fail)") else ""))
        out += Item("P12", L.t("adbwatch（拔線自動重設 ADB）", "adbwatch (auto-reset ADB when unplugged)"), if (adbwatchActive) Level.OK else Level.INFO,
            (if (adbwatchActive) L.t("執行中", "Running") else L.t("沒在跑", "Not running")) + (if (adbwatchAtBoot) L.t("，開機自動啟動", ", auto-start at boot") else ""))
        // v0.14：AGNOS 刷寫中 / 上次被中斷（2026-12-15 實測：刷寫途中還原＋重開機，重開後看不出來）
        if (agnosActive) out += Item("P13", L.t("AGNOS 刷寫", "AGNOS flash"), Level.WARN, L.t("正在刷寫 $spareSlot，刷完前不要還原、重開機或拔電源", "Flashing $spareSlot; don't restore, reboot or cut power before it finishes"))
        else if (agnosInterrupted) out += Item("P13", L.t("AGNOS 刷寫", "AGNOS flash"), Level.WARN,
            L.t("上次刷 $spareSlot 沒有完成（被重開機或斷電中斷）。$spareSlot 是半成品、不能開機；目前的 $bootSlot 正常", "Last flash of $spareSlot didn't finish (interrupted by reboot or power loss). $spareSlot is half-done and won't boot; the current $bootSlot is fine"))
        if (hasJob) out += Item("P10", L.t("進行中的工作", "Job in progress"), Level.INFO, L.t("${Dev.n} 上有安裝工作：${state.ifBlank { "執行中" }}", "${Dev.n} has an install job: ${state.ifBlank { "running" }}"))
        if (this["safe_staging"] == "mounted") out += Item("P11", L.t("更新暫存", "Staging area"), Level.INFO, L.t("/data/safe_staging 掛載中（切換時會卸載）", "/data/safe_staging is mounted (unmounted on switch)"))
        if (this["uid"].trim() != "0") out += Item("P0", L.t("權限", "Permissions"), Level.BLOCK, L.t("ADB shell 不是 root（uid=${this["uid"]}），無法安裝", "The ADB shell is not root (uid=${this["uid"]}); can't install"))
        return out
    }

    val blocked get() = items().any { it.level == Level.BLOCK }

    companion object {
        const val MIN_FREE_KB = 3L * 1024 * 1024

        /** 狀態是 SWITCHED/RESTORED、兩個 boot_id 都讀得到而且不同 → 寫狀態之後重開過機。舊版沒寫 state.bootid 的一律當「不確定」（false）。 */
        fun rebootedSince(stage: String, stateBootId: String, bootId: String): Boolean {
            val a = stateBootId.trim(); val b = bootId.trim()
            return stage in setOf("SWITCHED", "RESTORED") && a.length >= 8 && b.length >= 8 && a != b
        }

        fun parseKv(text: String): Map<String, String> {
            val m = LinkedHashMap<String, String>()
            for (line in text.lines()) {
                val eq = line.indexOf('=')
                if (eq <= 0) continue
                m[line.substring(0, eq).trim()] = line.substring(eq + 1).trimEnd('\r')
            }
            return m
        }

        fun run(session: C4Session, assets: AssetSource): Preflight {
            val script = String(assets.read("c4i/preflight.sh"), Charsets.UTF_8)
            val out = session.text(script, 45000)
            val kv = parseKv(out)
            if (kv["end"] != "1") throw tw.c4tools.installer.adb.AdbException(L.t("安裝前檢查沒有跑完：", "Pre-install check didn't finish: ") + out.takeLast(300))
            return Preflight(kv, System.currentTimeMillis() / 1000)
        }
    }
}

/**
 * v0.15（Merlin：備份區只有日期編號看不出是哪個版本）：一份備份的來源資訊。
 * 名稱：openpilot-<UTC 時間>（切換前留的）或 openpilot-replaced-<UTC 時間>（還原時換下來的）。
 */
data class BackupInfo(
    val name: String,
    val remote: String = "",
    val branch: String = "",
    val sha: String = "",
    val commitDate: String = "",
    val agnos: String = "",
) {
    /** 例如「Candy0707/openpilot」；不是網址就原樣。 */
    val fork: String get() {
        val r = remote.trim().removeSuffix("/").removeSuffix(".git")
        if (r.isEmpty()) return ""
        val parts = r.substringAfter("://").replace(':', '/').split('/').filter { it.isNotEmpty() }
        return if (parts.size >= 3) parts.takeLast(2).joinToString("/") else parts.lastOrNull() ?: r
    }
    val replaced get() = name.startsWith("openpilot-replaced-")
    /** 名稱裡的 UTC 時間字串（排序用），例如 20261214T180911Z。 */
    val ts: String get() = TS_RE.find(name)?.value ?: ""
    /** 名稱裡的 UTC 時間轉成手機時區，例如「12/15 02:09」；讀不出來回傳空字串。 */
    fun backupTimeLocal(tz: java.util.TimeZone = java.util.TimeZone.getDefault()): String {
        val m = TS_RE.find(name) ?: return ""
        return try {
            val inF = java.text.SimpleDateFormat("yyyyMMdd'T'HHmmss'Z'", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
            val outF = java.text.SimpleDateFormat("MM/dd HH:mm", java.util.Locale.US).apply { timeZone = tz }
            outF.format(inF.parse(m.value)!!)
        } catch (e: Exception) { "" }
    }
    /** 第一行：fork · 分支；沒有 git 資訊時說明。 */
    val title: String get() = when {
        fork.isEmpty() && branch.isEmpty() -> L.t("（讀不到 git 資訊）", "(couldn't read git info)")
        else -> listOf(fork.ifEmpty { "?" }, branch.ifEmpty { "?" }).joinToString(" · ")
    }
    /** 第二行：commit、commit 日期、需要的 AGNOS、備份時間。 */
    fun detail(tz: java.util.TimeZone = java.util.TimeZone.getDefault()): String = listOfNotNull(
        sha.takeIf { it.isNotEmpty() }?.let { "@$it" },
        commitDate.takeIf { it.length >= 10 }?.take(10),
        agnos.takeIf { it.isNotEmpty() }?.let { "AGNOS $it" },
        backupTimeLocal(tz).takeIf { it.isNotEmpty() }?.let { (if (replaced) L.t("還原時換下 ", "swapped out on restore ") else L.t("備份於 ", "backed up ")) + it },
    ).joinToString(" · ")
    /** 一行摘要（對話框、清除清單用）。 */
    fun oneLine(tz: java.util.TimeZone = java.util.TimeZone.getDefault()): String =
        title + (if (sha.isNotEmpty()) " @$sha" else "") + backupTimeLocal(tz).let { if (it.isEmpty()) "" else "（$it）" }

    companion object {
        private val TS_RE = Regex("\\d{8}T\\d{6}Z")
        fun parseAll(text: String): Map<String, BackupInfo> {
            val out = LinkedHashMap<String, BackupInfo>()
            for (line in text.lines()) {
                if (line.isBlank()) continue
                val f = line.split('\t')
                val n = f[0].trim()
                if (!n.startsWith("openpilot-")) continue
                fun g(i: Int) = f.getOrElse(i) { "" }.trim()
                out[n] = BackupInfo(n, g(1), g(2), g(3), g(4), g(5))
            }
            return out
        }
    }
}
