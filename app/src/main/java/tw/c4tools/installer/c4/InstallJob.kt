package tw.c4tools.installer.c4
import tw.c4tools.installer.L

import tw.c4tools.installer.adb.AdbException

/** 這次要安裝的東西（S3/S4 決定）。 */
data class InstallPlan(
    val url: String,
    val branch: String,
    val expectSha: String,
    val useProxy: Boolean,
    val proxyPort: Int = 18080,
    /** 開機自動啟動 adbwatch（§7.4 等級 2，會改寫 continue.sh 的內容） */
    val adbwatchAtBoot: Boolean = false,
    /** v0.3 進階降版開關（預設關、不存檔）。開著時，fork 要較舊的 AGNOS 也能下載，之後還要通過裝置檢查和按「降版 <版本>」確認才能刷。 */
    val allowDowngrade: Boolean = false,
)

/** C4 上 /data/c4i/state 加上 install.log 尾端解析出來的進度。 */
data class JobStatus(
    val stage: String,          // PREPARE FETCH CHECKOUT SUBMODULE LFS VERIFY READY SWITCH SWITCHED RESTORE RESTORED FAILED CANCELLED 或空字串
    val stagePct: Int,
    val message: String,
    val unitActive: Boolean,
    val overallPct: Int,
    val detail: String,         // 例如「Receiving objects 45%，3.2 MiB/s」
    val logTail: String,
    val agnosState: String,
    val agnosUnitActive: Boolean,
    val agnosLogTail: String,
    /** install.sh 在 READY 時寫的 stage.info（HEAD、AGNOS_TARGET、PREBUILT）。 */
    val stageInfo: Map<String, String> = emptyMap(),
    /** v0.3：/data/c4i/devcheck.state（SUPPORTED/UNSUPPORTED <版本> <manifest sha256> [OVERRIDE]、UNKNOWN/ERROR/BLOCKED <原因>、RUNNING）。 */
    val devcheckState: String = "",
    val devcheckUnitActive: Boolean = false,
    /** v0.4：/data/c4i/slots.txt（刷寫腳本唯讀讀 GPT 的槽狀態後寫的；SLOT/SUMMARY 行）。 */
    val slots: String = "",
    /** v0.6：切換/還原完成後 C4 已經重開機過（state.bootid 和這次開機的 boot_id 不同）。 */
    val rebootedSinceState: Boolean = false,
    /** v0.12：每次輪詢讀的 IsOnroad / IsOffroad（"1"、"0" 或空字串＝沒有這個值）。 */
    val isOnroad: String = "",
    val isOffroad: String = "",
    /** v0.14：agnos.state 多久沒更新（秒）；-1＝沒有這個檔。 */
    val agnosStateAge: Int = -1,
) {
    /** v0.12：現在可以切換嗎？null＝可以；否則是原因。IsOffroad 沒有值（openpilot 沒在跑）時不擋，畫面另外提醒。 */
    val switchBlock: String? get() = when {
        isOnroad == "1" -> L.t("裝置在 onroad（行駛中），請熄火後再切換", "The device is onroad (driving); turn the car off before switching")
        isOffroad.isNotEmpty() && isOffroad != "1" -> L.t("裝置不是 offroad（IsOffroad=$isOffroad），請熄火後再切換", "The device is not offroad (IsOffroad=$isOffroad); turn the car off before switching")
        else -> null
    }
    /** v0.4：slots.txt 的中文摘要（例如「_a：不可開機；_b：預設開這個槽，已確認正常（目前使用中）」）。 */
    val slotsSummary get() = slots.lines().firstOrNull { it.startsWith("SUMMARY ") }?.removePrefix("SUMMARY ")?.trim() ?: ""
    val devcheck get() = DevcheckResult.parse(devcheckState)
    val failed get() = stage == "FAILED"
    val failedStage get() = if (failed) message.substringBefore(' ') else ""
    /** 腳本已經不在跑，但狀態還停在中途（例如 C4 重開機、被 kill）。 */
    val stalled get() = !unitActive && stage in RUNNING_STAGES
    val agnosStage get() = agnosState.substringBefore(' ')
    /**
     * v0.14：AGNOS 刷寫被中斷（狀態停在刷寫中途，但 c4i-agnos 已經不在跑，例如刷到一半被重開機）。
     * 2026-12-15 03:36 實測：刷 19.8.1 時按了還原＋重開機，重開後一直顯示「刷寫中 try=2」。
     * 剛啟動的前幾秒 agnos.state 已寫好、服務還沒起來，所以要超過 15 秒沒更新才算。
     */
    val agnosInterrupted get() = !agnosUnitActive && agnosStage in AGNOS_RUNNING && agnosStateAge > 15

    companion object {
        val AGNOS_RUNNING = setOf("AGNOS_PREPARE", "AGNOS_FLASH", "AGNOS_VERIFY")
        val RUNNING_STAGES = setOf("PREPARE", "FETCH", "CHECKOUT", "SUBMODULE", "LFS", "VERIFY", "SWITCH", "RESTORE")
    }
}

/**
 * 在 C4 上啟動與追蹤安裝工作（設計文件 §9.2–§9.5、§15.7）。
 * 每個步驟都用 systemd-run 開獨立的暫時服務：adbd 重啟、USB 拔線都不會中斷它。
 * 這個類別只「組指令」和「解析狀態」；要不要執行由畫面上的確認決定。
 */
class InstallJob(private val s: C4Session) {
    private val c = C4Session.C4I

    /**
     * v0.4：重工作一律經過 c4i_launch.sh 啟動：放到 c4i.slice，並只對這個服務解除 AGNOS 給每個背景服務的 128M 上限
     * （v0.3 實測 agnos.py 刷 system 時在 128M 被砍）。不改 system.slice、不改 AGNOS 的設定檔；
     * 解除用的檔案在 /run（記憶體裡），重開機就消失。
     */
    private fun launch(unit: String, mem: String, props: List<String>, script: String, vararg args: String): String =
        "/bin/bash $c/c4i_launch.sh $unit $mem " + props.joinToString("") { "-p $it " } +
            "-- /bin/bash $c/$script " + args.joinToString(" ")

    /**
     * v0.11：剛啟動、腳本還沒寫第一行狀態前，先放一行起始狀態，畫面才不會閃成「沒有安裝工作」。
     * 用 mv -n：腳本已經自己寫了就不蓋掉。
     */
    private fun initState(name: String, line: String) =
        "{ printf '%s\\n' ${C4Session.q(line)} > $c/$name.init && mv -n $c/$name.init $c/$name; rm -f $c/$name.init; true; }"

    /** §9.2：寫 job.env、啟動 install.sh。 */
    fun startInstall(p: InstallPlan) {
        val env = buildString {
            append("URL=").append(C4Session.q(p.url)).append('\n')
            append("BRANCH=").append(C4Session.q(p.branch)).append('\n')
            append("EXPECT_SHA=").append(C4Session.q(p.expectSha)).append('\n')
            append("USE_PROXY=").append(if (p.useProxy) 1 else 0).append('\n')
            append("PROXY_PORT=").append(p.proxyPort).append('\n')
        }
        s.push("$c/job.env", env.toByteArray())
        val busy = s.text("systemctl is-active c4i-install c4i-switch c4i-agnos c4i-restore c4i-devcheck 2>/dev/null").lines()
            .any { it.trim() == "active" || it.trim() == "activating" }
        if (busy) throw AdbException(L.t("${Dev.n} 上已經有安裝工作在跑", "${Dev.n} already has an install job running"))
        val r = s.sh(
            "rm -f $c/state $c/stage.info $c/agnos.state $c/devcheck.state $c/agnos.effective.json; : > $c/install.log; " +
                launch("c4i-install", MEM_INSTALL, listOf("Nice=10", "IOSchedulingClass=idle"), "install.sh", "$c/job.env") +
                " && " + initState("state", "PREPARE 0 啟動中")
        )
        if (!r.ok) throw AdbException(L.t("無法啟動安裝：${r.out.trim()}", "Couldn't start install: ${r.out.trim()}"))
    }

    /**
     * v0.18（09:52 實測：C4 重開機後時鐘落後，curl (60) 憑證「還沒生效」）：
     * 裝置時間和手機差超過 maxSkew 秒，且不在 onroad 時，改成手機時間。回傳校正前的差（秒，裝置 − 手機）；沒改回傳 0。
     */
    fun fixClockIfOff(phoneEpoch: Long, maxSkew: Long = 600): Long {
        val o = s.text("date +%s; cat /data/params/d/IsOnroad 2>/dev/null; echo").lines()
        val c4 = o.getOrNull(0)?.trim()?.toLongOrNull() ?: return 0
        val diff = c4 - phoneEpoch
        if (kotlin.math.abs(diff) <= maxSkew) return 0
        if (o.getOrNull(1)?.trim() == "1") return 0          // 行駛中不改時間
        val r = s.sh("date -u -s @$phoneEpoch >/dev/null")
        if (!r.ok) throw AdbException(L.t("無法校正 ${Dev.n} 時間：${r.out.trim()}", "Couldn't correct ${Dev.n}'s time: ${r.out.trim()}"))
        return diff
    }

    /** 取消下載（只在切換前有效；舊版完全沒動）。 */
    fun cancelInstall() {
        val r = s.sh("if systemctl is-active -q c4i-switch || systemctl is-active -q c4i-restore; then echo 切換或還原進行中; exit 9; fi; " +
            "systemctl stop c4i-install c4i-agnos c4i-devcheck 2>/dev/null; rm -rf $c/stage $c/stage.info $c/agnos.state $c/devcheck.state $c/agnos.effective.json; " +
            "printf 'CANCELLED 0 已取消，暫存已刪除\\n' > $c/state")
        if (r.rc == 9) throw AdbException(L.t("切換或還原正在進行，不能取消", "A switch or restore is in progress and can't be cancelled"))
    }

    /** v0.10：c4i-agnos 是否正在跑（active / activating）。 */
    fun agnosRunning(): Boolean =
        s.text("systemctl is-active c4i-agnos 2>/dev/null").lines().any { it.trim() == "active" || it.trim() == "activating" }

    /**
     * §15.7：把 fork 需要的 AGNOS 刷到另一個槽（不切槽）。只能用 [AgnosConsent] 呼叫。
     * v0.10：已經有一個刷寫在跑就不再啟動、也不動它的 agnos.env / agnos.state，回傳 false（不是失敗）。
     * （v0.9 實測：按「降版」時，畫面按鈕和自動開始各送了一次，第二次被 systemd 拒絕，App 誤報「降版失敗」，但第一次其實在刷。）
     */
    fun startAgnosFlash(consent: AgnosConsent, p: InstallPlan): Boolean {
        if (agnosRunning()) return false
        val ack = consent.downgradeAck
        val env = "MODE=${if (consent.force) "force" else "auto"}\n" +
            "USE_PROXY=${if (p.useProxy) 1 else 0}\nPROXY_PORT=${p.proxyPort}\n" +
            "PAUSE_OPENPILOT=1\nNEED_MEM_MB=$NEED_MEM_MB\n" +
            (if (ack != null) "ALLOW_DOWNGRADE=1\nCONFIRM_TEXT=${C4Session.q("降版 ${ack.targetVersion}")}\n" else "")
        s.push("$c/agnos.env", env.toByteArray())
        val r = s.sh(
            "case \"$(systemctl is-active c4i-agnos 2>/dev/null)\" in active|activating) exit 9;; esac; " +
                "rm -f $c/agnos.state $c/slots.txt; " +
                launch("c4i-agnos", MEM_AGNOS, listOf("Nice=10"), "c4i_agnos_flash.sh", "$c/agnos.env") +
                " && " + initState("agnos.state", "AGNOS_PREPARE")
        )
        if (r.rc == 9) return false
        if (!r.ok) {
            // systemd 說服務已經存在 = 其實已經在跑（例如兩個啟動幾乎同時送出）：不算失敗
            if (r.out.contains("already loaded") || r.out.contains("already exists") || agnosRunning()) return false
            throw AdbException(L.t("無法啟動 AGNOS 刷寫：${r.out.trim()}", "Couldn't start the AGNOS flash: ${r.out.trim()}"))
        }
        return true
    }

    /**
     * v0.3 進階降版的唯讀檢查：目標 AGNOS 的 boot 映像裡有沒有這台 C4 的裝置樹型號（comma mici）。
     * 只讀 boot 分割區、只下載不存檔；不寫任何分割區。結果在 [JobStatus.devcheck]。
     */
    /** v0.12：已經在跑的同一個檢查 → 回傳 false（不是失敗，也不重送 env）。 */
    fun startDevcheck(p: InstallPlan): Boolean {
        val act = activeUnits("c4i-install", "c4i-switch", "c4i-agnos", "c4i-restore", "c4i-devcheck")
        if ("c4i-devcheck" in act) return false
        if (act.isNotEmpty()) throw AdbException(L.t("${Dev.n} 上還有工作在跑，等它結束再檢查", "${Dev.n} has a job running; wait for it to finish before checking"))
        s.push("$c/devcheck.env", "USE_PROXY=${if (p.useProxy) 1 else 0}\nPROXY_PORT=${p.proxyPort}\n".toByteArray())
        val r = s.sh(
            "rm -f $c/devcheck.state $c/agnos.effective.json; " +
                launch("c4i-devcheck", MEM_DEVCHECK, listOf("Nice=10"), "c4i_agnos_devcheck.sh", "$c/devcheck.env")
        )
        if (!r.ok) {
            if (r.out.contains("already loaded") || r.out.contains("already exists")) return false
            throw AdbException(L.t("無法啟動裝置檢查：${r.out.trim()}", "Couldn't start the device check: ${r.out.trim()}"))
        }
        return true
    }

    /** v0.12：列出正在跑（active / activating）的 c4i 工作。 */
    fun activeUnits(vararg units: String): Set<String> {
        val lines = s.text("systemctl is-active ${units.joinToString(" ")} 2>/dev/null").lines().map { it.trim() }.filter { it.isNotEmpty() }
        return units.filterIndexed { i, _ -> lines.getOrNull(i) in setOf("active", "activating") }.toSet()
    }

    /** §9.3：切換 /data/openpilot（會停掉 openpilot）。 */
    /**
     * v0.12：只會啟動一次。狀態不是 READY（已經切過）或 c4i-switch 正在跑 → 不推 switch.env、不啟動，回傳 false（不是失敗）。
     * v0.11 以前按鈕被按兩次時，第二次的 switch.sh 會把「已切換」改寫成「失敗」，其實切換已經成功。
     */
    fun startSwitch(p: InstallPlan): Boolean {
        val r = s.sh(
            "read -r cur _ < $c/state 2>/dev/null; [ \"\$cur\" = READY ] || exit 9; " +
                "case \"$(systemctl is-active c4i-switch 2>/dev/null)\" in active|activating) exit 9;; esac; " +
                "printf '%s\\n' ${C4Session.q("CONTINUE_MODE=" + (if (p.adbwatchAtBoot) "adbwatch" else "official"))} > $c/switch.env && " +
                "systemctl reset-failed c4i-switch 2>/dev/null; " +
                "systemd-run --unit=c4i-switch --collect /bin/bash $c/switch.sh $c/switch.env"
        )
        if (r.rc == 9) return false
        if (!r.ok) {
            if (r.out.contains("already loaded") || r.out.contains("already exists")) return false
            throw AdbException(L.t("無法啟動切換：${r.out.trim()}", "Couldn't start the switch: ${r.out.trim()}"))
        }
        return true
    }

    /** 強制模式的第二次確認之後：驗證另一個槽，通過才切槽（§15.4）。 */
    /** v0.12：c4i-agnos 已經在跑（例如按了兩次）→ 回傳 false，不再啟動。 */
    fun startAgnosSwap(consent: AgnosSwapConsent): Boolean {
        require(consent.secondConfirm)
        val r = s.sh(
            "case \"$(systemctl is-active c4i-agnos 2>/dev/null)\" in active|activating) exit 9;; esac; " +
                launch("c4i-agnos", MEM_AGNOS, emptyList(), "agnos_swap.sh")
        )
        if (r.rc == 9) return false
        if (!r.ok) {
            if (r.out.contains("already loaded") || r.out.contains("already exists")) return false
            throw AdbException(L.t("無法啟動切槽驗證：${r.out.trim()}", "Couldn't start slot-switch verify: ${r.out.trim()}"))
        }
        return true
    }

    /** §9.5：還原一份備份（只搬移，不重開機）。 */
    /** v0.12：c4i-restore 已經在跑（例如按了兩次）→ 回傳 false，不再啟動。 */
    fun startRestore(backupName: String): Boolean {
        require(BACKUP_RE.matches(backupName)) { L.t("備份名稱不正確", "Invalid backup name") }
        val r = s.sh(
            "case \"$(systemctl is-active c4i-restore 2>/dev/null)\" in active|activating) exit 9;; esac; " +
                guardShell(RESTORE_GUARD) +
                "systemctl reset-failed c4i-restore 2>/dev/null; " +
                "systemd-run --unit=c4i-restore --collect /bin/bash $c/restore.sh ${C4Session.q(backupName)}"
        )
        if (r.rc == 9) return false
        if (r.rc == 8) throw AdbException(L.t("${busyText(busyUnit(r.out))}，現在不能還原。等它完成再還原。", "${busyText(busyUnit(r.out))}; can't restore now. Wait for it to finish, then restore."))
        if (!r.ok) {
            if (r.out.contains("already loaded") || r.out.contains("already exists")) return false
            throw AdbException(L.t("無法啟動還原：${r.out.trim()}", "Couldn't start the restore: ${r.out.trim()}"))
        }
        return true
    }

    fun deleteBackup(backupName: String): C4Session.Result {
        require(BACKUP_RE.matches(backupName)) { L.t("備份名稱不正確", "Invalid backup name") }
        return s.sh("rm -rf -- $c/backup/${C4Session.q(backupName)} $c/backup/${C4Session.q("$backupName.continue.sh")}", 120000)
    }

    /**
     * v0.6：每份備份的大小（KB，du -sk，唯讀）。回傳 名稱 → KB（讀不到是 -1）。
     * 只看 /data/c4i/backup/ 底下名稱符合 [BACKUP_RE] 的目錄。
     */
    fun backupSizesKb(names: List<String>): Map<String, Long> {
        val ok = names.filter { BACKUP_RE.matches(it) }
        if (ok.isEmpty()) return emptyMap()
        val out = s.text("cd $c/backup 2>/dev/null && du -sk -- " + ok.joinToString(" ") { C4Session.q(it) } + " 2>/dev/null", 300000)
        val m = LinkedHashMap<String, Long>()
        for (n in ok) m[n] = -1
        for (line in out.lines()) {
            val parts = line.trim().split(Regex("\\s+"), limit = 2)
            if (parts.size == 2 && parts[1] in m) m[parts[1]] = parts[0].toLongOrNull() ?: -1
        }
        return m
    }

    /**
     * v0.6「清除全部備份」：一次刪掉 [names] 這些備份（和各自的 .continue.sh）。
     * 每個名稱都要符合 [BACKUP_RE]；只在 /data/c4i/backup/ 底下 rm，絕不碰 /data/openpilot。
     * 刪之前在 C4 這邊再確認一次：備份目錄的實際路徑必須在 /data/c4i/backup/ 裡、不是 /data/openpilot。
     */
    fun deleteBackups(names: List<String>): C4Session.Result {
        require(names.isNotEmpty() && names.all { BACKUP_RE.matches(it) }) { L.t("備份名稱不正確", "Invalid backup name") }
        val list = names.joinToString(" ") { C4Session.q(it) }
        return s.sh(
            "B=\$(readlink -f $c/backup) && OP=\$(readlink -f /data/openpilot 2>/dev/null); " +
                "case \"\$B\" in */c4i/backup) ;; *) echo \"備份資料夾路徑不對：\$B\"; exit 7;; esac; cd \"\$B\" || exit 7; " +
                "for n in $list; do r=\$(readlink -f -- \"\$n\"); " +
                "case \"\$r\" in \"\$B\"/*) ;; *) echo \"略過 \$n（不在備份資料夾裡）\"; continue;; esac; " +
                "[ -n \"\$OP\" ] && [ \"\$r\" = \"\$OP\" ] && { echo \"略過 \$n（是目前的 openpilot）\"; continue; }; " +
                "rm -rf -- \"\$n\" \"\$n.continue.sh\" && echo \"已刪除 \$n\"; done; df -k /data | tail -1",
            600000
        )
    }

    // ---------------------------------------------------------------- v0.6 清除舊 AGNOS 槽

    /** 唯讀：判斷另一個 AGNOS 槽能不能清除（c4i_agnos_check.py spareinfo）。腳本要先推送過。 */
    fun spareInfo(): SpareInfo = SpareInfo.parse(
        s.sh("python3 -I $c/c4i_agnos_check.py spareinfo \$(abctl --boot_slot 2>/dev/null | tr -d '[:space:]') 2>&1", 60000).out
    )

    /** 只能用 [SlotClearConsent] 呼叫（使用者在警告畫面按「清除 _x」之後）。 */
    fun startSlotClear(consent: SlotClearConsent): Boolean {
        val env = "SPARE=${consent.info.spare}\nCONFIRM_TEXT=${C4Session.q("清除 ${consent.info.spare}")}\n" +
            "SEEN_CUR_VER=${C4Session.q(consent.info.currentVersion)}\nWIPE_BOOT=${if (consent.wipeBoot) 1 else 0}\n"
        val act = activeUnits("c4i-install", "c4i-switch", "c4i-agnos", "c4i-restore", "c4i-devcheck", "c4i-slotclear")
        if ("c4i-slotclear" in act) return false   // v0.12：同一個清除已經在跑（按了兩次）
        if (act.isNotEmpty()) throw AdbException(L.t("${Dev.n} 上還有工作在跑，等它結束再清除", "${Dev.n} has a job running; wait for it to finish before clearing"))
        s.push("$c/slotclear.env", env.toByteArray())
        val r = s.sh("rm -f $c/slotclear.state; " + launch("c4i-slotclear", MEM_SLOTCLEAR, emptyList(), "c4i_slot_clear.sh", "$c/slotclear.env"))
        if (!r.ok) {
            if (r.out.contains("already loaded") || r.out.contains("already exists")) return false
            throw AdbException(L.t("無法啟動清除：${r.out.trim()}", "Couldn't start clearing: ${r.out.trim()}"))
        }
        return true
    }

    /** 清除工作的狀態：slotclear.state 的內容、是否還在跑、slots.txt 的摘要。 */
    fun slotClearStatus(): Triple<String, Boolean, String> {
        val sep = "@@C4I@@"
        val p = s.text("cat $c/slotclear.state 2>/dev/null; echo $sep; systemctl is-active c4i-slotclear 2>/dev/null; echo $sep; cat $c/slots.txt 2>/dev/null").split(sep)
        val active = p.getOrElse(1) { "" }.lines().any { it.trim() == "active" || it.trim() == "activating" }
        val summary = p.getOrElse(2) { "" }.lines().firstOrNull { it.startsWith("SUMMARY ") }?.removePrefix("SUMMARY ")?.trim() ?: ""
        return Triple(p.getOrElse(0) { "" }.trim(), active, summary)
    }

    /** v0.16：檔案修改時間（epoch 秒），讀不到的不列。檔名只接受 /data/c4i 底下的固定名稱。 */
    fun fileTimes(vararg names: String): Map<String, Long> {
        val ok = names.filter { Regex("[a-z.]+").matches(it) }
        if (ok.isEmpty()) return emptyMap()
        return s.text(ok.joinToString("; ") { "[ -f $c/$it ] && echo \"$it \$(stat -c %Y $c/$it)\"" } + "; true").lines()
            .mapNotNull { l -> l.trim().split(' ').takeIf { it.size == 2 }?.let { it[0] to (it[1].toLongOrNull() ?: return@mapNotNull null) } }.toMap()
    }

    fun backupSize(backupName: String): String {
        require(BACKUP_RE.matches(backupName))
        return s.text("du -sh -- $c/backup/${C4Session.q(backupName)} 2>/dev/null | cut -f1", 120000).trim()
    }

    /** 重開機（使用者確認後）。延遲 2 秒，讓這個 shell 先回覆。 */
    /**
     * v0.14：AGNOS 刷寫、切換、還原、清槽還在跑時不重開機（丟 AdbException，畫面顯示原因）。
     * 2026-12-15 03:36 實測：刷 AGNOS 19.8.1 途中按了還原、接著重開機，刷寫被中斷。
     */
    fun reboot() {
        val g = s.sh(guardShell(REBOOT_GUARD) + "echo OK")
        if (g.rc == 8) throw AdbException(L.t("${busyText(busyUnit(g.out))}，現在不能重開機。等它完成再重開。", "${busyText(busyUnit(g.out))}; can't reboot now. Wait for it to finish, then reboot."))
        s.sh("systemctl reset-failed c4i-reboot 2>/dev/null; systemd-run --unit=c4i-reboot --collect --on-active=2 /bin/systemctl reboot >/dev/null 2>&1 || { (sleep 2; reboot) >/dev/null 2>&1 & }")
    }

    /** §7.4 等級 1：這次開機期間啟動 adbwatch（沒在跑才啟動）。 */
    fun ensureAdbwatch(): C4Session.Result = s.sh(
        "systemctl is-active -q c4i-adbwatch && echo 已在執行 || " +
            "{ systemctl reset-failed c4i-adbwatch 2>/dev/null; systemd-run --unit=c4i-adbwatch --collect -p Nice=19 $c/helper/adbwatch.sh; }"
    )

    fun status(): JobStatus {
        val sep = "@@C4I@@"
        val out = s.text(
            "cat $c/state 2>/dev/null; echo $sep; systemctl is-active c4i-install c4i-switch c4i-restore 2>/dev/null; echo $sep; " +
                "tail -c 6000 $c/install.log 2>/dev/null; echo $sep; cat $c/agnos.state 2>/dev/null; echo $sep; " +
                "systemctl is-active c4i-agnos 2>/dev/null; echo $sep; tail -c 3000 $c/agnos.log 2>/dev/null; echo $sep; " +
                "cat $c/stage.info 2>/dev/null; echo $sep; cat $c/devcheck.state 2>/dev/null; echo $sep; " +
                "systemctl is-active c4i-devcheck 2>/dev/null; echo $sep; cat $c/slots.txt 2>/dev/null; echo $sep; " +
                "cat $c/state.bootid 2>/dev/null; echo $sep; cat \${C4I_BOOTID_FILE:-/proc/sys/kernel/random/boot_id} 2>/dev/null; echo $sep; " +
                "cat /data/params/d/IsOnroad 2>/dev/null; echo $sep; cat /data/params/d/IsOffroad 2>/dev/null; echo $sep; " +
                "[ -f $c/agnos.state ] && echo \$(( \$(date +%s) - \$(stat -c %Y $c/agnos.state) )) || echo -1"
        )
        val parts = out.split(sep).map { it.trim('\n', '\r') }
        fun part(i: Int) = parts.getOrElse(i) { "" }
        val stateLine = part(0).trim()
        val st = stateLine.split(' ', limit = 3)
        val stage = st.getOrElse(0) { "" }
        val pct = st.getOrElse(1) { "0" }.toIntOrNull() ?: 0
        val msg = st.getOrElse(2) { "" }
        val active = part(1).lines().any { it.trim() == "active" || it.trim() == "activating" }
        val log = part(2)
        val prog = ProgressParser.parse(stage, pct, log)
        return JobStatus(
            stage, pct, msg, active, prog.first, prog.second, ProgressParser.tail(log, 40),
            part(3).trim(), part(4).lines().any { it.trim() == "active" || it.trim() == "activating" },
            ProgressParser.tail(part(5), 15),
            Preflight.parseKv(part(6)),
            part(7).trim(), part(8).lines().any { it.trim() == "active" || it.trim() == "activating" },
            part(9).trim(),
            Preflight.rebootedSince(stage, part(10), part(11)),
            part(12).trim(), part(13).trim(),
            part(14).trim().toIntOrNull() ?: -1,
        )
    }

    /** 9.4 重開機後驗證。 */
    fun verifyAfterReboot(): Map<String, String> {
        val kv = Preflight.parseKv(s.text(
            // v0.19：pattern 用 [m]anager.py 這種寫法，不然 pgrep 會比對到執行這行指令的 sh 自己（舊版 manager 永遠顯示在跑）
            "echo manager=\$(pgrep -f '[m]anager.py' | head -1); echo build=\$(pgrep -f '[b]uild.py' | head -1); " +
                // v0.19：編譯偵測（scons 在跑）、有沒有 prebuilt
                "echo sc_pid=\$(pgrep -f '[s]cons' | head -1); echo prebuilt=\$([ -f /data/openpilot/prebuilt ] && echo 1 || echo 0); " +
                "echo head=\$(git -c safe.directory=* -C /data/openpilot rev-parse HEAD 2>/dev/null); " +
                "echo branch=\$(git -c safe.directory=* -C /data/openpilot rev-parse --abbrev-ref HEAD 2>/dev/null); " +
                "echo remote=\$(git -c safe.directory=* -C /data/openpilot config --get remote.origin.url 2>/dev/null); " +
                "echo p_remote=\$(cat /data/params/d/GitRemote 2>/dev/null); echo p_branch=\$(cat /data/params/d/GitBranch 2>/dev/null); " +
                "echo agnos=\$(cat /VERSION); echo slot=\$(abctl --boot_slot 2>/dev/null); " +
                "echo tb=\$(runuser -u comma -- tmux capture-pane -pt comma -S -80 2>/dev/null | grep -c Traceback)"
        ))
        return kv
    }

    /** v0.4 報告用：agnos.log 的最後 [bytes] 位元組（狀態輪詢只拿 3000）。 */
    fun agnosLogTail(bytes: Int = 12000): String = s.text("tail -c $bytes $c/agnos.log 2>/dev/null")

    /** v0.4 報告用：現在唯讀讀一次 GPT 的槽狀態（不寫檔、不改任何東西）。腳本還沒推送過時回傳空字串。 */
    fun readSlotsNow(): String = s.text(
        "[ -f $c/c4i_agnos_check.py ] && python3 $c/c4i_agnos_check.py slots \$(abctl --boot_slot 2>/dev/null) 2>&1 | grep -E '^(SLOT|SUMMARY) '"
    )

    /** v0.14：列出的工作有任何一個在跑 → 印 BUSY:<unit> 並 exit 8。 */
    private fun guardShell(units: List<String>): String =
        "for __u in ${units.joinToString(" ")}; do case \"\$(systemctl is-active \$__u 2>/dev/null)\" in active|activating) echo \"BUSY:\$__u\"; exit 8;; esac; done; "

    private fun busyUnit(out: String): String = Regex("BUSY:(c4i-[a-z-]+)").find(out)?.groupValues?.get(1) ?: ""

    companion object {
        /** v0.14：還原前、重開機前要等這些工作做完。 */
        val RESTORE_GUARD = listOf("c4i-agnos", "c4i-switch", "c4i-slotclear", "c4i-install")
        val REBOOT_GUARD = listOf("c4i-agnos", "c4i-switch", "c4i-restore", "c4i-slotclear")
        fun busyText(unit: String): String = when (unit) {
            "c4i-agnos" -> L.t("AGNOS 正在刷寫或切槽", "AGNOS is flashing or switching slots")
            "c4i-switch" -> L.t("正在切換", "Switching")
            "c4i-restore" -> L.t("正在還原", "Restoring")
            "c4i-slotclear" -> L.t("正在清除舊 AGNOS 槽", "Clearing the old AGNOS slot")
            "c4i-install" -> L.t("正在下載安裝", "Downloading and installing")
            "" -> L.t("${Dev.n} 上還有工作在跑", "${Dev.n} has a job running")
            else -> L.t("$unit 還在跑", "$unit is still running")
        }
        val BACKUP_RE = Regex("^openpilot-[A-Za-z0-9._-]+$")
        /** v0.4：各工作的記憶體上限（AGNOS 預設每個背景服務只有 128M）。 */
        const val MEM_AGNOS = "1536M"
        const val MEM_INSTALL = "1024M"
        const val MEM_DEVCHECK = "512M"
        const val MEM_SLOTCLEAR = "256M"
        /** 刷寫腳本開始前要確認的最低實際上限（MB）。 */
        const val NEED_MEM_MB = 1024
    }
}

/**
 * v0.3 進階降版的確認：只有在裝置檢查是 SUPPORTED（同一個目標版本），
 * 而且確認文字等於 [AgnosPolicy.phrase] 時才建得起來（v0.6 起是按鈕上的字，不用打字）。
 */
class DowngradeAck(val targetVersion: String, val typed: String, val devcheck: DevcheckResult) {
    init {
        require(devcheck.kind == DevcheckResult.Kind.SUPPORTED && devcheck.version == targetVersion) { L.t("裝置檢查沒有通過，不能降版", "The device check didn't pass; can't downgrade") }
        require(typed == AgnosPolicy.phrase(targetVersion)) { L.t("確認文字不正確", "Confirmation text is incorrect") }
    }
}

/** 使用者在 AGNOS 確認畫面明確同意後才會產生（§15.8）。 */
class AgnosConsent(
    val targetVersion: String,
    val currentVersion: String,
    val force: Boolean,
    val downloadBytes: Long,
    /** v0.3：降版時必須有；不是降版時不能有。 */
    val downgradeAck: DowngradeAck? = null,
) {
    init {
        // v0.2 起：降版預設不允許。v0.3：只有帶著 DowngradeAck 才放行；C4 端腳本也會再擋一次（同樣三個條件）。
        if (AgnosPolicy.isDowngrade(currentVersion, targetVersion)) {
            requireNotNull(downgradeAck) { L.t("AGNOS 降版（$currentVersion → $targetVersion）需要開啟進階降版、通過裝置檢查並按「降版 $targetVersion」確認", "AGNOS downgrade ($currentVersion -> $targetVersion) requires enabling advanced downgrade, passing the device check, and confirming with \"Downgrade $targetVersion\"") }
            require(downgradeAck.targetVersion == targetVersion) { L.t("確認的版本和要刷的版本不同", "The confirmed version differs from the one to flash") }
        } else {
            require(downgradeAck == null) { L.t("不是降版，不該帶降版確認", "Not a downgrade; shouldn't carry a downgrade confirmation") }
        }
    }
}

/** v0.3：c4i_agnos_devcheck.sh 的結果。 */
data class DevcheckResult(
    val kind: Kind, val version: String = "", val manifestSha: String = "", val reason: String = "",
    /** v0.5：fork（像 dplcc）在這台會把 abl/boot 換成它的 agnos_tici.json 版本；檢查的是換過的 boot，abl 沒辦法檢查。 */
    val override: Boolean = false,
) {
    enum class Kind { NONE, RUNNING, SUPPORTED, UNSUPPORTED, UNKNOWN, ERROR, BLOCKED }

    fun zh(): String = when (kind) {
        Kind.NONE -> L.t("還沒檢查", "Not checked yet")
        Kind.RUNNING -> L.t("檢查中（下載 boot 映像）…", "Checking (downloading the boot image)...")
        Kind.SUPPORTED -> L.t("✓ 通過：boot 認得這台（${Dev.dt}）", "✓ Pass: boot recognizes this unit (${Dev.dt})") + (if (override) L.t("；fork 改用 agnos_tici.json，abl 無法檢查", "; the fork uses agnos_tici.json, so abl can't be checked") else "")
        Kind.UNSUPPORTED -> L.t("✗ 不支援：boot 認不得這台，不能刷", "✗ Not supported: boot doesn't recognize this unit; can't flash")
        Kind.UNKNOWN -> L.t("無法判斷：$reason", "Can't tell: $reason")
        Kind.BLOCKED -> L.t("✗ 不能降版：$reason", "✗ Can't downgrade: $reason")
        Kind.ERROR -> L.t("檢查失敗：$reason", "Check failed: $reason")
    }

    companion object {
        fun parse(line: String): DevcheckResult {
            val t = line.trim()
            if (t.isEmpty()) return DevcheckResult(Kind.NONE)
            val head = t.substringBefore(' ')
            val rest = t.substringAfter(' ', "")
            return when (head) {
                "RUNNING" -> DevcheckResult(Kind.RUNNING)
                "SUPPORTED", "UNSUPPORTED" -> {
                    val p = rest.split(' ')
                    DevcheckResult(Kind.valueOf(head), p.getOrElse(0) { "" }, p.getOrElse(1) { "" }, override = p.getOrElse(2) { "" } == "OVERRIDE")
                }
                "UNKNOWN" -> DevcheckResult(Kind.UNKNOWN, reason = rest)
                "BLOCKED" -> DevcheckResult(Kind.BLOCKED, reason = rest)
                else -> DevcheckResult(Kind.ERROR, reason = if (head == "ERROR") rest else t)
            }
        }
    }
}

/** AGNOS 版本規則（v0.2，第一次實測後加上；v0.3 加進階降版）。 */
object AgnosPolicy {
    /** 降版的確認文字（v0.6 起就是確認按鈕上的字）。 */
    fun phrase(target: String) = L.t("降版 $target", "Downgrade $target")

    /** 進階降版的完整警告（開開關時、刷寫前都會顯示）。 */
    fun downgradeWarning(current: String, target: String) =
        L.t("• 只寫備用槽，目前的 $current 不動。\n", "• Writes only the spare slot; the current $current is untouched.\n") +
            L.t("• 開不了機會自動退回；開得了但硬體異常要自己切回。\n", "• If it won't boot it rolls back automatically; if it boots but the hardware misbehaves you switch back yourself.\n") +
            L.t("• 最壞：用 flash.comma.ai 重刷，資料清空。", "• Worst case: reflash via flash.comma.ai, data wiped.")

    /** 前兩段數字：20.8-sunnypilot.1 → 20*1000+8。讀不出來回傳 null。 */
    fun lead(v: String): Int? = Regex("^(\\d+)(?:\\.(\\d+))?").find(v.trim())?.let {
        (it.groupValues[1].toIntOrNull() ?: return null) * 1000 + (it.groupValues[2].toIntOrNull() ?: 0)
    }

    /** target 比 current 舊 → true（讀不出版本時當成不是降版，交給 C4 端腳本再判斷）。 */
    fun isDowngrade(current: String, target: String): Boolean {
        val c = lead(current) ?: return false
        val t = lead(target) ?: return false
        return t < c
    }

    /** 給使用者看的說明：fork 要的 AGNOS 比 C4 舊時，為什麼不能刷、也不能切換。 */
    fun downgradeText(current: String, target: String) =
        L.t("這個 fork 要 AGNOS $target，比目前的 $current 舊，預設不降版，也不能只切換 openpilot（開機後 fork 會自己去裝 $target）。\n", "This fork needs AGNOS $target, older than the current $current; it isn't downgraded by default, and you can't just switch openpilot (after boot the fork will install $target itself).\n") +
            L.t("要降版請打開確認頁的「進階降版」。", "To downgrade, turn on \"advanced downgrade\" on the confirm page.")
}

/** 強制模式的「第二次確認」（切到剛刷好的槽）。 */
class AgnosSwapConsent(val secondConfirm: Boolean)

/** 解析 git --progress 的輸出，換算成整體百分比（權重沿用官方 installer：73/2/5）。 */
object ProgressParser {
    private val re = Regex("(Receiving objects|Resolving deltas|Updating files|Checking out files|Filtering content):\\s+(\\d+)%")
    private val speedRe = Regex("\\|\\s*([0-9.]+ [KMG]iB/s)")

    fun lastProgressLine(log: String): String? =
        log.split('\r', '\n').map { it.trim() }.lastOrNull { re.containsMatchIn(it) }

    /** 回傳 (整體 %, 說明文字)。 */
    fun parse(stage: String, stagePct: Int, log: String): Pair<Int, String> {
        val line = lastProgressLine(log)
        val m = line?.let { re.find(it) }
        val speed = line?.let { speedRe.find(it)?.groupValues?.get(1) }
        val what = m?.groupValues?.get(1)
        val p = m?.groupValues?.get(2)?.toIntOrNull() ?: 0
        val detail = if (m != null) "${zh(what!!)} $p%" + (speed?.let { "，$it" } ?: "") else ""
        val overall = when (stage) {
            "PREPARE" -> 0
            "FETCH" -> when (what) {
                "Receiving objects" -> p * 73 / 100
                "Resolving deltas" -> 73 + p * 2 / 100
                "Updating files", "Checking out files" -> 75 + p * 5 / 100
                else -> 0
            }
            "CHECKOUT" -> 80
            "SUBMODULE" -> 82
            "LFS" -> 85 + (if (what == "Filtering content") p / 10 else 0)
            "VERIFY" -> 95
            "READY", "SWITCHED", "RESTORED" -> 100
            "SWITCH", "RESTORE" -> stagePct
            else -> stagePct
        }
        return overall.coerceIn(0, 100) to detail
    }

    fun zh(what: String) = when (what) {
        "Receiving objects" -> L.t("下載物件", "Download objects")
        "Resolving deltas" -> L.t("解析差異", "Resolve deltas")
        "Updating files", "Checking out files" -> L.t("寫出檔案", "Write files")
        "Filtering content" -> L.t("LFS 檔案", "LFS files")
        else -> what
    }

    /** 最後 n 行（把 \r 進度行只留最後一段）。 */
    fun tail(log: String, n: Int): String =
        log.split('\n').map { it.substringAfterLast('\r').trimEnd() }.filter { it.isNotBlank() }.takeLast(n).joinToString("\n")
}

/** v0.6：c4i_agnos_check.py spareinfo 的結果（唯讀判斷另一個 AGNOS 槽能不能清除）。 */
data class SpareInfo(
    val ok: Boolean,
    val reason: String,
    val current: String,
    val spare: String,
    val currentVersion: String,
    val spareVersion: String,
    val spareVersionSource: String,
    val summary: String,
    val slotLines: List<String>,
    val bootDev: String,
    val bootBytes: Long,
    val alreadyUnbootable: Boolean,
    val raw: String,
) {
    companion object {
        fun parse(out: String): SpareInfo {
            val lines = out.lines().map { it.trimEnd() }
            fun v(k: String) = lines.firstOrNull { it.startsWith("$k ") }?.removePrefix("$k ")?.trim() ?: ""
            val res = v("RESULT")
            val boot = v("BOOTDEV").split(' ')
            return SpareInfo(
                ok = res == "OK",
                reason = if (res.startsWith("REFUSE ")) res.removePrefix("REFUSE ") else if (res == "OK") "" else L.t("讀不到檢查結果：", "Couldn't read the check result: ") + out.trim().takeLast(300),
                current = v("CUR"), spare = v("SPARE"), currentVersion = v("CURVER"),
                spareVersion = v("SPAREVER").let { if (it == "?") "" else it }, spareVersionSource = v("SPAREVERSRC"),
                summary = v("SUMMARY"), slotLines = lines.filter { it.startsWith("SLOT ") },
                bootDev = boot.getOrElse(0) { "" }, bootBytes = boot.getOrElse(1) { "-1" }.toLongOrNull() ?: -1,
                alreadyUnbootable = v("ALREADY") == "1", raw = out,
            )
        }

        fun phrase(spare: String) = L.t("清除 $spare", "Clear $spare")
    }
}

/** v0.6：只有在 [SpareInfo.ok]、而且使用者打的字完全等於「清除 _x」時才建得起來。 */
class SlotClearConsent(val info: SpareInfo, val typed: String, val wipeBoot: Boolean) {
    init {
        require(info.ok && info.spare in setOf("_a", "_b") && info.spare != info.current) { L.t("檢查沒有通過，不能清除", "The check didn't pass; can't clear") }
        require(info.currentVersion.isNotBlank()) { L.t("讀不到目前的 AGNOS 版本", "Couldn't read the current AGNOS version") }
        require(typed == SpareInfo.phrase(info.spare)) { L.t("確認文字不正確", "Confirmation text is incorrect") }
    }
}
