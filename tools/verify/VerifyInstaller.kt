// 安裝器 v0.1 的電腦端驗證：用 TCP 模擬 USB，連到 fake_c4.py（假的 C4 adbd），跑真正的 App 程式碼
// （AdbConnection / AdbChannel / C4Session / Preflight / InstallJob / ReverseProxy / ForkResolver）。
// 不是 C4、不是 Android：USB、畫面、真的 systemd、真的 AGNOS 分割區都沒有測到。
import tw.c4tools.installer.adb.*
import tw.c4tools.installer.c4.*
import tw.c4tools.installer.net.*
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import kotlin.system.exitProcess

class TcpTransport(host: String, port: Int) : AdbTransport {
    private val s = Socket(host, port).apply { tcpNoDelay = true }
    override val maxPacketSize = 512
    override fun write(data: ByteArray, len: Int, timeoutMs: Int): Int {
        if (len == 0) return 0
        return try { s.getOutputStream().write(data, 0, len); s.getOutputStream().flush(); len } catch (e: Exception) { -1 }
    }
    override fun read(buf: ByteArray, len: Int, timeoutMs: Int): Int = try {
        s.soTimeout = timeoutMs
        val n = s.getInputStream().read(buf, 0, len)
        if (n < 0) { Thread.sleep(50); -1 } else n
    } catch (e: java.net.SocketTimeoutException) { -1 } catch (e: java.net.SocketException) { Thread.sleep(50); -1 }
    override fun close() { s.close() }
}

var passed = 0
fun check(cond: Boolean, msg: String) {
    if (!cond) { println("FAIL: $msg"); exitProcess(1) }
    passed++; println("PASS: $msg")
}

fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

fun main(args: Array<String>) {
    val adbPort = args[0].toInt()
    val root = File(args[1])
    val assetsDir = File(args[2])
    val mode = args.getOrElse(3) { "all" }
    val assets = AssetSource { name -> File(assetsDir, name).readBytes() }
    val logger = AdbLogger { println("   log| $it") }
    val crypto = AdbCrypto.loadOrCreate(File(root, "hostkey").apply { mkdirs() }).first

    if (mode == "offline" || mode == "all") offline()

    val conn = AdbConnection(TcpTransport("127.0.0.1", adbPort), crypto, logger)
    conn.quietData = true
    val banner = conn.connect()
    check(banner.startsWith("device::"), "連線（只送一次 CNXN）：$banner")
    val s = C4Session(conn) { println("   log| $it") }

    // ---- C4Session：結尾標記取得 exit code
    check(s.sh("true").let { it.rc == 0 && it.out == "" }, "sh：true → rc 0、沒有輸出")
    check(s.sh("echo -n abc; exit 3").let { it.rc == 3 && it.out == "abc" }, "sh：沒有換行的輸出 + exit 3")
    check(s.sh("printf 'a\\nb\\n'").out == "a\nb\n", "sh：多行輸出保持原樣")
    check(s.sh("echo err 1>&2; false").let { it.rc == 1 && it.out.trim() == "err" }, "sh：stderr 也收到、rc 1")
    check(C4Session.q("it's") == "'it'\\''s'", "單引號跳脫")

    // ---- Preflight（唯讀）
    val before = File(root, "data").walkTopDown().map { it.path + ":" + it.lastModified() }.toSet()
    val pf = Preflight.run(s, assets)
    val after = File(root, "data").walkTopDown().map { it.path + ":" + it.lastModified() }.toSet()
    check(before == after, "安裝前檢查沒有改動 /data 任何檔案")
    check(pf.isMici && pf.agnos == "20.8-sunnypilot.1", "Preflight：型號 mici、AGNOS ${pf.agnos}")
    check(pf.uidRoot && !pf.onroad && pf.opBranch == "release-mici" && pf.opSha.length == 40, "Preflight：root、offroad、讀到目前分支與 commit（safe.directory）")
    check(pf.isOfficialContinue, "Preflight：認出官方兩行 continue.sh")
    check(!pf.blocked, "Preflight：沒有擋下的項目：" + pf.items().filter { it.level == Preflight.Level.BLOCK }.joinToString { it.detail })
    check(!pf.hasJob && pf.backups.isEmpty(), "Preflight：沒有進行中的工作、沒有備份")
    // ---- v0.9：依機型（tici / tizi / mici）；認不得的型號要停止
    for ((m, want) in listOf("comma tici" to DeviceModel.TICI, "comma tizi" to DeviceModel.TIZI, "comma mici" to DeviceModel.MICI)) {
        File(root, "model").writeBytes("$m\u0000".toByteArray())
        val pm = Preflight.run(s, assets)
        check(pm.device == want && !pm.blocked && pm.items().first { it.id == "P1" }.level == Preflight.Level.OK,
            "v0.9 Preflight：$m → ${want.label}，不擋（${pm.items().first { it.id == "P1" }.detail}）")
    }
    for (m in listOf("comma three", "qcom sdm845", "")) {
        File(root, "model").writeBytes("$m\u0000".toByteArray())
        val pm = Preflight.run(s, assets)
        check(pm.device == null && pm.blocked && pm.items().first { it.id == "P1" }.level == Preflight.Level.BLOCK,
            "v0.9 Preflight：認不得的型號「$m」→ 停止")
    }
    File(root, "model").writeBytes("comma mici\u0000".toByteArray())

    // ---- 部署腳本、adbwatch 等級 1（替身 systemd）
    s.deployScripts(assets)
    check(File(root, "data/c4i/install.sh").canExecute() && File(root, "data/c4i/helper/adbwatch.sh").canExecute(), "腳本推送到 /data/c4i 且可執行")
    check(sha(File(root, "data/c4i/c4i_agnos_check.py").readBytes()) == sha(File(assetsDir, "c4i/c4i_agnos_check.py").readBytes()), "推送內容 sha256 相同")
    val job = InstallJob(s)

    // ---- v0.18：連上時自動校正時間（假時鐘，不動測試機）
    run {
        val st = File(root, "shimstate"); val off = File(st, "date_offset"); val setLog = File(st, "date_set.log")
        off.writeText("-20000000"); setLog.delete()
        val pf = Preflight.run(s, assets)
        check(pf.timeDiffSec < -19_000_000 && pf.items().first { it.id == "P7" }.level == Preflight.Level.WARN, "v0.18：Preflight 讀到裝置時間落後 ${pf.timeDiffSec / 86400} 天")
        File(root, "data/params/d/IsOnroad").writeText("1")
        check(job.fixClockIfOff(System.currentTimeMillis() / 1000) == 0L && !setLog.exists(), "v0.18：行駛中不校正時間")
        File(root, "data/params/d/IsOnroad").writeText("0")
        val now = System.currentTimeMillis() / 1000
        val d = job.fixClockIfOff(now)
        check(d < -19_000_000 && setLog.readText().contains("-s @$now"), "v0.18：offroad 時自動校正（差 ${d / 86400} 天，用 date -u -s @手機時間）")
        check(kotlin.math.abs(Preflight.run(s, assets).timeDiffSec) < 30, "v0.18：校正後和手機差不到 30 秒")
        check(job.fixClockIfOff(System.currentTimeMillis() / 1000) == 0L, "v0.18：時間正確時不再改")
        off.writeText("0"); setLog.delete()
        // install.sh 的 CLOCK 判斷（curl 60 / git 憑證還沒生效 → CLOCK，不是網路問題）
        val sh = File(assetsDir, "c4i/install.sh").readText()
        val caseBlock = sh.substringAfter("  case \"\$code\" in").substringBefore("  esac")
        fun classify(code: String) = runCmd("bash", "-c", "fail(){ echo \$1; exit 0; }; code=\"\$1\"; case \"\$code\" in$caseBlock  esac; echo OK", "x", code).trim().lines().last()
        check(classify("200") == "OK" && classify("curl: (60) SSL certificate problem: certificate is not yet valid") == "CLOCK" && classify("錯誤：curl: (7) Failed to connect") == "PROXY",
            "v0.18：經手機上網檢查：200 → 通過、憑證還沒生效 → CLOCK、連不上 → PROXY")
    }

    // ---- 反向代理
    proxyTests(conn, s, root)

    // ---- 安裝 forka（AGNOS 版本相同）
    val forkaSha = File(root, "repos/forka.git").let { runCmd("git", "--git-dir", it.path, "rev-parse", "release-mici").trim() }
    val planA = InstallPlan("file://" + File(root, "repos/forka.git").path, "release-mici", forkaSha, useProxy = false)
    job.startInstall(planA)
    var st = waitFor(job, 60) { it.stage in setOf("READY", "FAILED") && !it.unitActive }
    check(st.stage == "READY", "安裝 forka：下載到 READY（${st.message}）\n${st.logTail}")
    check(st.stageInfo["HEAD"] == forkaSha && st.stageInfo["AGNOS_TARGET"] == "20.8-sunnypilot.1", "stage.info：HEAD 與 AGNOS_TARGET 正確")
    check(File(root, "data/openpilot/README.md").readText().contains("v2") && runCmd("git", "-c", "safe.directory=*", "-C", File(root, "data/openpilot").path, "config", "--get", "remote.origin.url").contains("old.git"), "下載期間舊版沒被動到")
    check(runCmd("stat", "-c", "%U", File(root, "data/c4i/stage/openpilot/README.md").path).trim() == "comma", "暫存檔案由 comma 擁有（runuser）")

    // switch.sh 只在 READY 時切換；先測 onroad 會擋下
    // v0.12：擋下時狀態維持 READY（附原因，之後還能再按切換），不再變成 FAILED
    File(root, "data/params/d/IsOnroad").writeText("1")
    check(job.status().switchBlock?.contains("onroad") == true, "v0.12：輪詢讀得到 onroad，App 先擋下切換按鈕")
    check(job.startSwitch(planA), "v0.12：READY 時 startSwitch 回傳 true")
    st = waitFor(job, 20) { !it.unitActive && it.message.startsWith("未切換") }
    check(st.stage == "READY" && st.message.contains("onroad"), "v0.12：onroad 時切換被擋下，狀態仍是 READY（${st.stage} ${st.message}）")
    check(File(root, "data/openpilot/README.md").exists() && File(root, "data/c4i/stage/openpilot").exists(), "擋下後舊版與暫存都還在")
    File(root, "data/params/d/IsOnroad").writeText("0")
    File(root, "data/params/d/IsOffroad").writeText("0")
    check(job.status().switchBlock?.contains("offroad") == true, "v0.12：IsOffroad=0 → App 擋下切換按鈕")
    check(job.startSwitch(planA), "v0.12：再按一次切換（仍是 READY）可以啟動")
    st = waitFor(job, 20) { !it.unitActive && it.message.contains("IsOffroad=0") }
    check(st.stage == "READY" && File(root, "data/c4i/stage/openpilot").exists(), "v0.12：IsOffroad=0 → C4 腳本也擋下，狀態仍是 READY、暫存還在")
    File(root, "data/params/d/IsOffroad").writeText("1")
    check(job.status().switchBlock == null, "v0.12：offroad → 可以切換")
    // v0.14：AGNOS 還在刷寫 → C4 的 switch.sh 也擋下，狀態仍是 READY
    run {
        val busy = ProcessBuilder("sleep", "30").start()
        File(root, "shimstate/c4i-agnos.pid").writeText(busy.pid().toString())
        File(root, "data/c4i/state").writeText("READY 100 下載完成，等待切換\n")
        check(job.startSwitch(planA), "v0.14：AGNOS 刷寫中按切換（App 送出）")
        val sb = waitFor(job, 20) { !it.unitActive && it.message.startsWith("未切換") }
        check(sb.stage == "READY" && sb.message.contains("AGNOS") && File(root, "data/c4i/stage/openpilot").exists(), "v0.14：AGNOS 刷寫中 → switch.sh 擋下，狀態仍是 READY、暫存還在（${sb.message}）")
        busy.destroy(); busy.waitFor(); File(root, "shimstate/c4i-agnos.pid").delete()
    }
    File(root, "data/c4i/state").writeText("READY 100 下載完成，等待切換\n")
    check(job.startSwitch(planA.copy(adbwatchAtBoot = true)), "切換啟動")
    st = waitFor(job, 20) { it.stage in setOf("SWITCHED", "FAILED") }
    check(st.stage == "SWITCHED", "切換完成（${st.message}）")
    val swLog = File(root, "data/c4i/install.log").readText()
    check(listOf("SWITCH 10 停止 openpilot", "SWITCH 35 備份目前版本", "SWITCH 60 換上新版", "SWITCH 80 寫入開機腳本", "SWITCH 95 寫入磁碟", "SWITCHED 100").all { swLog.contains("STATE $it") },
        "v0.12：切換逐步寫狀態（停止 → 備份 → 換上 → 開機腳本 → 寫入磁碟 → 完成）")
    // v0.12：v0.10 實測（2026-12-15 03:00）按鈕被按兩次，第二次被 systemd 擋下卻顯示「切換失敗」
    check(!job.startSwitch(planA), "v0.12：已經切換完再按一次 → startSwitch 回傳 false（不是失敗）")
    check(job.status().stage == "SWITCHED", "v0.12：第二次啟動不會把「已切換」改寫成失敗")
    val rDirect = s.sh("bash /data/c4i/switch.sh /data/c4i/switch.env")
    check(rDirect.rc == 3 && File(root, "data/c4i/state").readText().startsWith("SWITCHED"), "v0.12：switch.sh 在不是 READY 時直接結束、不改狀態檔（rc=${rDirect.rc}）")
    check(runCmd("git", "-c", "safe.directory=*", "-C", File(root, "data/openpilot").path, "rev-parse", "HEAD").trim() == forkaSha, "/data/openpilot 是新的 commit")
    val cont = File(root, "data/continue.sh").readText()
    check(cont.contains("c4i-adbwatch") && cont.trim().endsWith("exec ./launch_openpilot.sh"), "continue.sh：等級 2 版本（開機啟動 adbwatch）")
    val pf2 = Preflight.run(s, assets)
    check(pf2.backups.size == 1 && pf2.adbwatchAtBoot && pf2.stateStage == "SWITCHED", "備份 1 份、Preflight 認出等級 2、狀態 SWITCHED")
    // v0.15：備份區顯示 fork / 分支 / commit（直接讀備份目錄的 git）
    run {
        val bn = pf2.backups.first()
        val bi = pf2.backupInfo[bn]
        check(bi != null && bi.remote.contains("old.git") && bi.branch == "release-mici" && bi.sha.length >= 7 && bi.commitDate.length >= 10,
            "v0.15：備份 $bn 讀得到 remote/分支/commit：$bi")
        check(bi != null && bi.title.contains("release-mici") && bi.detail(java.util.TimeZone.getTimeZone("Asia/Taipei")).contains("@${bi.sha}"),
            "v0.15：備份標題含分支、細節含 commit：${bi?.title} / ${bi?.detail()}")
        val plain = File(root, "data/c4i/backup/openpilot-replaced-20261214T193636Z").apply { mkdirs() }
        val bi2 = Preflight.run(s, assets).backupInfo["openpilot-replaced-20261214T193636Z"]
        check(bi2 != null && bi2.title.contains("讀不到") && bi2.replaced && bi2.backupTimeLocal(java.util.TimeZone.getTimeZone("Asia/Taipei")) == "12/15 03:36",
            "v0.15：沒有 .git 的備份也列出、時間轉成台北時間：${bi2?.title} ${bi2?.detail(java.util.TimeZone.getTimeZone("Asia/Taipei"))}")
        plain.deleteRecursively()
    }
    run {
        val parsed = BackupInfo.parseAll("openpilot-20261214T180911Z\thttps://github.com/Candy0707/openpilot.git\tupdate\t7c54342\t2026-12-15T00:42:36+00:00\t20.8\n")
        val b = parsed["openpilot-20261214T180911Z"]
        check(b != null && b.fork == "Candy0707/openpilot" && b.title == "Candy0707/openpilot · update" && b.agnos == "20.8" &&
            b.detail(java.util.TimeZone.getTimeZone("Asia/Taipei")) == "@7c54342 · 2026-12-15 · AGNOS 20.8 · 備份於 12/15 02:09",
            "v0.15：解析備份資訊：${b?.title} / ${b?.detail(java.util.TimeZone.getTimeZone("Asia/Taipei"))}")
        check(BackupInfo(name = "x", remote = "git@github.com:a/b.git").fork == "a/b", "v0.15：ssh 網址也認得出 owner/repo")
    }
    // v0.6：切換完、還沒重開機 → 不算重開過；boot_id 變了（模擬重開機）→ Preflight 和進度都認得出來
    check(!pf2.rebootedSinceState && !job.status().rebootedSinceState, "v0.6：切換後還沒重開機 → 不顯示「已重開機」")
    val bootId = File(root, "boot_id").readText()
    File(root, "boot_id").writeText("99999999-8888-7777-6666-555555555555\n")
    check(Preflight.run(s, assets).rebootedSinceState && job.status().let { it.stage == "SWITCHED" && it.rebootedSinceState },
        "v0.6：重開機後（boot_id 不同）狀態檔雖然還是 SWITCHED，App 認得出已經重開過")
    File(root, "boot_id").writeText(bootId)
    val kv = job.verifyAfterReboot()
    check(kv["head"] == forkaSha && kv["branch"] == "release-mici", "重開機後驗證指令讀到新版本")
    // v0.19：編譯偵測；pgrep 不能比對到執行驗證指令的 sh 自己
    check(kv["manager"].isNullOrBlank() && kv["build"].isNullOrBlank() && kv["sc_pid"].isNullOrBlank(),
        "v0.19：沒有 manager/build/scons 在跑時三個都是空的（不會比對到自己）：$kv")
    check(kv["prebuilt"] == (if (File(root, "data/openpilot/prebuilt").exists()) "1" else "0"), "v0.19：驗證讀到有沒有 prebuilt：${kv["prebuilt"]}")
    run {
        val fakeBuild = ProcessBuilder("bash", "-c", "exec -a scons-fake-build sleep 30").start()
        try {
            Thread.sleep(300)
            val kb = job.verifyAfterReboot()
            check(!kb["sc_pid"].isNullOrBlank() && kb["manager"].isNullOrBlank(), "v0.19：scons 在跑、manager 沒起來 → 看得出編譯中：$kb")
        } finally { fakeBuild.destroy() }
    }

    // ---- v0.2：forkc 需要 AGNOS 18.4（降版）→ App 不給同意，C4 腳本也拒絕
    val forkcSha = runCmd("git", "--git-dir", File(root, "repos/forkc.git").path, "rev-parse", "release-mici").trim()
    val planC = InstallPlan("file://" + File(root, "repos/forkc.git").path, "release-mici", forkcSha, useProxy = false)
    job.startInstall(planC)
    st = waitFor(job, 60) { it.stage in setOf("READY", "FAILED") && !it.unitActive }
    check(st.stage == "READY" && st.stageInfo["AGNOS_TARGET"] == "18.4", "安裝 forkc：READY，stage.info 說需要 AGNOS 18.4")
    var refusedConsent = false
    try { AgnosConsent("18.4", "20.8-sunnypilot.1", false, -1) } catch (e: IllegalArgumentException) { refusedConsent = true }
    check(refusedConsent, "App：降版的 AgnosConsent 建立不起來")
    val devBefore = File(root, "dev").list()!!.sorted()
    // 繞過 App，直接叫 C4 端腳本刷 18.4：腳本自己也要拒絕
    s.push("/data/c4i/agnos.env", "MODE=auto\nUSE_PROXY=0\nPROXY_PORT=18080\n".toByteArray())
    s.sh("rm -f /data/c4i/agnos.state; systemd-run --unit=c4i-agnos --collect /bin/bash /data/c4i/c4i_agnos_flash.sh /data/c4i/agnos.env")
    st = waitFor(job, 30) { it.agnosStage in setOf("AGNOS_READY", "FAILED") && !it.agnosUnitActive }
    check(st.agnosStage == "FAILED" && st.agnosState.contains("拒絕降版"), "C4 腳本：拒絕降版（${st.agnosState}）")
    check(File(root, "dev").list()!!.sorted() == devBefore, "降版被拒時沒有寫任何分割區標記")

    // ---- v0.3 進階降版（forkc：目標 18.4 的 boot 映像有 comma mici）
    check(job.status().devcheck.kind == DevcheckResult.Kind.NONE, "v0.3：還沒做裝置檢查")
    var badAck = false
    try { DowngradeAck("18.4", "降版 18.4", job.status().devcheck) } catch (e: IllegalArgumentException) { badAck = true }
    check(badAck, "v0.3：沒有裝置檢查結果時，降版確認建立不起來")
    val planCdg = planC.copy(allowDowngrade = true)
    job.startDevcheck(planCdg)
    st = waitFor(job, 60) { !it.devcheckUnitActive && it.devcheck.kind !in setOf(DevcheckResult.Kind.NONE, DevcheckResult.Kind.RUNNING) }
    check(st.devcheck.kind == DevcheckResult.Kind.SUPPORTED && st.devcheck.version == "18.4", "v0.3：forkc 裝置檢查 SUPPORTED（${st.devcheckState}）")
    check(File(root, "dev").list()!!.sorted() == devBefore, "v0.3：裝置檢查沒有寫任何分割區標記")
    fun rawFlash(env: String): JobStatus {
        s.push("/data/c4i/agnos.env", env.toByteArray())
        s.sh("rm -f /data/c4i/agnos.state; systemd-run --unit=c4i-agnos --collect /bin/bash /data/c4i/c4i_agnos_flash.sh /data/c4i/agnos.env")
        return waitFor(job, 60) { it.agnosStage in setOf("AGNOS_READY", "FAILED") && !it.agnosUnitActive }
    }
    st = rawFlash("MODE=auto\nUSE_PROXY=0\nPROXY_PORT=18080\nCONFIRM_TEXT='降版 18.4'\n")
    check(st.agnosStage == "FAILED" && st.agnosState.contains("拒絕降版"), "v0.3 腳本：沒開 ALLOW_DOWNGRADE → 拒絕")
    st = rawFlash("MODE=auto\nUSE_PROXY=0\nPROXY_PORT=18080\nALLOW_DOWNGRADE=1\nCONFIRM_TEXT='降版 18.3'\n")
    check(st.agnosStage == "FAILED" && st.agnosState.contains("降版確認"), "v0.3 腳本：確認文字不對 → 拒絕（${st.agnosState}）")
    val dcFile = File(root, "data/c4i/devcheck.state")
    val dcGood = dcFile.readText()
    dcFile.writeText("SUPPORTED 18.4 " + "0".repeat(64) + "\n")
    st = rawFlash("MODE=auto\nUSE_PROXY=0\nPROXY_PORT=18080\nALLOW_DOWNGRADE=1\nCONFIRM_TEXT='降版 18.4'\n")
    check(st.agnosStage == "FAILED" && st.agnosState.contains("支援這台"), "v0.3 腳本：檢查結果和這份 manifest 對不上 → 拒絕")
    dcFile.writeText(dcGood)
    check(File(root, "dev").list()!!.sorted() == devBefore, "v0.3：三種拒絕都沒有寫任何分割區標記")
    val dc = job.status().devcheck
    var typo = false
    try { DowngradeAck("18.4", "降版 18.4 ", dc) } catch (e: IllegalArgumentException) { typo = true }
    check(typo, "v0.3 App：打字多一個空白也不接受")
    var noAck = false
    try { AgnosConsent("18.4", "20.8-sunnypilot.1", false, -1) } catch (e: IllegalArgumentException) { noAck = true }
    check(noAck, "v0.3 App：降版沒有確認就建不起 AgnosConsent")
    var extraAck = false
    try { AgnosConsent("21.0", "20.8-sunnypilot.1", false, -1, DowngradeAck("18.4", "降版 18.4", dc)) } catch (e: IllegalArgumentException) { extraAck = true }
    check(extraAck, "v0.3 App：版本不一致的確認被拒")
    // v0.10：已經有一個刷寫在跑（模擬 v0.9 按「降版」時送出兩次）→ 第二次不啟動、不動 agnos.env / agnos.state、不算失敗
    run {
        val busy = ProcessBuilder("sleep", "30").start()
        File(root, "shimstate/c4i-agnos.pid").writeText(busy.pid().toString())
        File(root, "data/c4i/agnos.state").writeText("AGNOS_FLASH try=1\n")
        File(root, "data/c4i/agnos.env").writeText("MARK=running\n")
        val again = job.startAgnosFlash(AgnosConsent("18.4", "20.8-sunnypilot.1", false, -1, DowngradeAck("18.4", "降版 18.4", dc)), planCdg)
        check(!again, "v0.10：刷寫已在跑 → startAgnosFlash 回傳 false（不丟例外、不顯示失敗）")
        check(File(root, "data/c4i/agnos.state").readText().startsWith("AGNOS_FLASH"), "v0.10：重複啟動不會刪掉正在跑的 agnos.state")
        check(File(root, "data/c4i/agnos.env").readText() == "MARK=running\n", "v0.10：重複啟動不會覆寫正在用的 agnos.env")
        busy.destroy(); busy.waitFor()
        File(root, "shimstate/c4i-agnos.pid").delete(); File(root, "data/c4i/agnos.state").delete()
    }
    // v0.12：其他動作也一樣，同一個工作已在跑 → 回傳 false、不覆寫它的檔案
    for (unit in listOf("c4i-devcheck", "c4i-restore", "c4i-agnos")) {
        val busy = ProcessBuilder("sleep", "30").start()
        File(root, "shimstate/$unit.pid").writeText(busy.pid().toString())
        File(root, "data/c4i/devcheck.env").writeText("MARK=running\n")
        val again = when (unit) {
            "c4i-devcheck" -> job.startDevcheck(planCdg)
            "c4i-restore" -> job.startRestore("openpilot-20990101T000000Z")
            else -> job.startAgnosSwap(AgnosSwapConsent(true))
        }
        check(!again, "v0.12：$unit 已在跑 → 再啟動回傳 false（不顯示失敗）")
        if (unit == "c4i-devcheck") check(File(root, "data/c4i/devcheck.env").readText() == "MARK=running\n", "v0.12：重複裝置檢查不覆寫正在用的 devcheck.env")
        busy.destroy(); busy.waitFor()
        File(root, "shimstate/$unit.pid").delete()
    }
    check(job.startAgnosFlash(AgnosConsent("18.4", "20.8-sunnypilot.1", false, -1, DowngradeAck("18.4", "降版 18.4", dc)), planCdg), "v0.10：沒有在跑時 startAgnosFlash 回傳 true")
    st = waitFor(job, 60) { it.agnosStage in setOf("AGNOS_READY", "FAILED") && !it.agnosUnitActive }
    check(st.agnosStage == "AGNOS_READY", "v0.3：裝置檢查通過＋按鈕確認 → 刷到備用槽（${st.agnosState}）")
    check(File(root, "dev/boot_b.ok").exists() && !File(root, "dev/boot_a.ok").exists() && !File(root, "dev/swapped").exists(), "v0.3：只寫了 _b，目前的槽和開機槽設定沒動")
    check(File(root, "data/c4i/agnos.log").readText().contains("進階降版"), "v0.3：agnos.log 記下進階降版")
    for (f in File(root, "dev").listFiles()!!) if (f.isFile) f.delete()
    // 對照組失敗（目前的槽也找不到型號）→ UNKNOWN
    File(root, "model").writeBytes("comma tizi\u0000".toByteArray())
    job.startDevcheck(planCdg)
    st = waitFor(job, 60) { !it.devcheckUnitActive && it.devcheck.kind !in setOf(DevcheckResult.Kind.NONE, DevcheckResult.Kind.RUNNING) }
    check(st.devcheck.kind == DevcheckResult.Kind.UNKNOWN, "v0.3：目前的槽找不到型號 → UNKNOWN（${st.devcheckState}）")
    File(root, "model").writeBytes("comma mici\u0000".toByteArray())
    job.cancelInstall()
    check(job.status().stage == "CANCELLED" && !File(root, "data/c4i/stage").exists() && !dcFile.exists(), "取消 forkc：暫存和裝置檢查結果都刪除")

    // ---- v0.3：forkd 的 18.4 boot 映像只有 comma tici → UNSUPPORTED，刷寫被拒
    val forkdSha = runCmd("git", "--git-dir", File(root, "repos/forkd.git").path, "rev-parse", "release-mici").trim()
    val planD = InstallPlan("file://" + File(root, "repos/forkd.git").path, "release-mici", forkdSha, useProxy = false, allowDowngrade = true)
    job.startInstall(planD)
    st = waitFor(job, 60) { it.stage in setOf("READY", "FAILED") && !it.unitActive }
    check(st.stage == "READY", "安裝 forkd：READY")
    job.startDevcheck(planD)
    st = waitFor(job, 60) { !it.devcheckUnitActive && it.devcheck.kind !in setOf(DevcheckResult.Kind.NONE, DevcheckResult.Kind.RUNNING) }
    check(st.devcheck.kind == DevcheckResult.Kind.UNSUPPORTED, "v0.3：forkd 裝置檢查 UNSUPPORTED（${st.devcheckState}）")
    var unsupAck = false
    try { DowngradeAck("18.4", "降版 18.4", st.devcheck) } catch (e: IllegalArgumentException) { unsupAck = true }
    check(unsupAck, "v0.3 App：UNSUPPORTED 時降版確認建不起來")
    st = rawFlash("MODE=auto\nUSE_PROXY=0\nPROXY_PORT=18080\nALLOW_DOWNGRADE=1\nCONFIRM_TEXT='降版 18.4'\n")
    check(st.agnosStage == "FAILED" && st.agnosState.contains("UNSUPPORTED"), "v0.3 腳本：UNSUPPORTED 時就算有確認也拒絕（${st.agnosState}）")
    check(File(root, "dev").listFiles()!!.none { it.isFile }, "v0.3：forkd 沒有寫任何分割區標記")
    // 下載錯誤（boot 映像被換掉、雜湊不符）→ ERROR
    File(root, "imgs/forkd/boot.img.xz").writeBytes(java.io.ByteArrayOutputStream().also { java.util.zip.GZIPOutputStream(it).use { g -> g.write(ByteArray(10)) } }.toByteArray())
    job.startDevcheck(planD)
    st = waitFor(job, 60) { !it.devcheckUnitActive && it.devcheck.kind !in setOf(DevcheckResult.Kind.NONE, DevcheckResult.Kind.RUNNING) }
    check(st.devcheck.kind == DevcheckResult.Kind.ERROR, "v0.3：boot 映像讀不了 → ERROR（${st.devcheckState}）")
    job.cancelInstall()
    check(job.status().stage == "CANCELLED", "取消 forkd")

    // ---- v0.4：forke 像 dplcc（agnos.py 刷寫時用 base64 藏路徑、換掉 manifest）→ 裝置檢查 BLOCKED，腳本也拒絕降版
    val forkeSha = runCmd("git", "--git-dir", File(root, "repos/forke.git").path, "rev-parse", "release-mici").trim()
    val planE = InstallPlan("file://" + File(root, "repos/forke.git").path, "release-mici", forkeSha, useProxy = false, allowDowngrade = true)
    job.startInstall(planE)
    st = waitFor(job, 60) { it.stage in setOf("READY", "FAILED") && !it.unitActive }
    check(st.stage == "READY" && st.stageInfo["AGNOS_TARGET"] == "18.4", "v0.4：安裝 forke（像 dplcc）：READY")
    check(File(root, "shimstate/c4i-install.args").readText().let { it.contains("--slice=c4i.slice") && it.contains("MemoryMax=1024M") }, "v0.4：下載工作也放在 c4i.slice、上限 1024M")
    job.startDevcheck(planE)
    st = waitFor(job, 60) { !it.devcheckUnitActive && it.devcheck.kind !in setOf(DevcheckResult.Kind.NONE, DevcheckResult.Kind.RUNNING) }
    check(st.devcheck.kind == DevcheckResult.Kind.BLOCKED && st.devcheck.reason.contains("base64"), "v0.4：forke 裝置檢查 BLOCKED（${st.devcheckState}）")
    var blockedAck = false
    try { DowngradeAck("18.4", "降版 18.4", st.devcheck) } catch (e: IllegalArgumentException) { blockedAck = true }
    check(blockedAck, "v0.4 App：BLOCKED 時降版確認建不起來")
    // 就算有人偽造 devcheck.state = SUPPORTED（manifest sha 也對），C4 腳本仍然拒絕
    val eManifest = File(root, "data/c4i/stage/openpilot/system/hardware/tici/agnos.json").canonicalFile
    File(root, "data/c4i/devcheck.state").writeText("SUPPORTED 18.4 ${sha(eManifest.readBytes())}\n")
    st = rawFlash("MODE=auto\nUSE_PROXY=0\nPROXY_PORT=18080\nALLOW_DOWNGRADE=1\nCONFIRM_TEXT='降版 18.4'\n")
    check(st.agnosStage == "FAILED" && st.agnosState.contains("改掉 manifest"), "v0.4 腳本：agnos.py 會改 manifest → 降版拒絕（${st.agnosState}）")
    check(File(root, "dev").listFiles()!!.none { it.isFile }, "v0.4：forke 沒有寫任何分割區標記")
    job.cancelInstall()
    check(job.status().stage == "CANCELLED", "取消 forke")

    // ---- v0.5：forkf 是 dplcc 的寫法（mici 會把 abl/boot 換成 agnos_tici.json 的版本）
    //      原本的 boot 只有 tici、換過的 boot 有 mici → 檢查要看「實際會刷」的那份才會 SUPPORTED
    val forkfSha = runCmd("git", "--git-dir", File(root, "repos/forkf.git").path, "rev-parse", "release-mici").trim()
    val planF = InstallPlan("file://" + File(root, "repos/forkf.git").path, "release-mici", forkfSha, useProxy = false, allowDowngrade = true)
    job.startInstall(planF)
    st = waitFor(job, 60) { it.stage in setOf("READY", "FAILED") && !it.unitActive }
    check(st.stage == "READY" && st.stageInfo["AGNOS_TARGET"] == "18.4", "v0.5：安裝 forkf（dplcc 寫法）：READY")
    job.startDevcheck(planF)
    st = waitFor(job, 60) { !it.devcheckUnitActive && it.devcheck.kind !in setOf(DevcheckResult.Kind.NONE, DevcheckResult.Kind.RUNNING) }
    check(st.devcheck.kind == DevcheckResult.Kind.SUPPORTED && st.devcheck.override && st.devcheck.version == "18.4",
        "v0.5：forkf 檢查實際會刷的 boot（agnos_tici.json 的）→ SUPPORTED OVERRIDE（${st.devcheckState}）")
    check(st.devcheck.zh().contains("abl") && st.devcheck.zh().contains("無法檢查"), "v0.5：畫面說明 abl 沒辦法檢查")
    val effF = File(root, "data/c4i/agnos.effective.json")
    val ticiF = File(root, "data/c4i/stage/openpilot/system/hardware/tici/agnos_tici.json").readText()
    val plainF = File(root, "data/c4i/stage/openpilot/system/hardware/tici/agnos.json").readText()
    fun hashOf(json: String, name: String) = Regex("\\{[^}]*\"name\":\\s*\"$name\"[^}]*\"hash_raw\":\\s*\"([0-9a-f]{64})\"").find(json)!!.groupValues[1]
    check(effF.exists() && hashOf(effF.readText(), "boot") == hashOf(ticiF, "boot") && hashOf(effF.readText(), "abl") == hashOf(ticiF, "abl") &&
        hashOf(effF.readText(), "system") == hashOf(plainF, "system"), "v0.5：實際 manifest = 原本的 + agnos_tici.json 的 abl/boot")
    check(st.devcheck.manifestSha == sha(effF.readBytes()), "v0.5：檢查結果綁的是實際 manifest 的 sha256")
    check(File(root, "data/c4i/agnos.log").readText().contains("EFFECTIVE boot"), "v0.5：agnos.log 記下哪些分割區被換掉")
    check(File(root, "dev").listFiles()!!.none { it.isFile }, "v0.5：forkf 檢查沒有寫任何分割區標記")
    val ackF = DowngradeAck("18.4", "降版 18.4", st.devcheck)
    // 目前的 /data/openpilot 裡有另一份 agnos_tici.json → fork 的 agnos.py 刷寫時會改用它 → 寫任何東西之前停下
    val liveTici = File(root, "data/openpilot/system/hardware/tici/agnos_tici.json")
    liveTici.writeText(ticiF.replace(hashOf(ticiF, "boot"), "e".repeat(64)))
    job.startAgnosFlash(AgnosConsent("18.4", "20.8-sunnypilot.1", false, -1, ackF), planF)
    st = waitFor(job, 60) { it.agnosStage in setOf("AGNOS_READY", "FAILED") && !it.agnosUnitActive }
    check(st.agnosStage == "FAILED" && st.agnosState.contains("另一份") && st.agnosState.contains("沒有寫任何分割區"),
        "v0.5：目前的 /data/openpilot 會改變刷寫內容 → 停下（${st.agnosState}）")
    check(File(root, "dev").listFiles()!!.none { it.isFile }, "v0.5：這種情況沒有寫任何分割區標記")
    // 和暫存裡一模一樣的檔案 → 不影響，可以刷
    liveTici.writeText(ticiF)
    job.startAgnosFlash(AgnosConsent("18.4", "20.8-sunnypilot.1", false, -1, ackF), planF)
    st = waitFor(job, 60) { it.agnosStage in setOf("AGNOS_READY", "FAILED") && !it.agnosUnitActive }
    check(st.agnosStage == "AGNOS_READY", "v0.5：forkf 刷實際 manifest 到備用槽（${st.agnosState}）")
    val flashed = File(root, "dev/flashed_manifest").readText()
    check(hashOf(flashed, "boot") == hashOf(ticiF, "boot") && hashOf(flashed, "abl") == hashOf(ticiF, "abl") && hashOf(flashed, "system") == hashOf(plainF, "system"),
        "v0.5：fork 的 agnos.py 拿到的是實際 manifest（abl/boot 是 agnos_tici.json 的）")
    check(File(root, "data/c4i/agnos.log").readText().contains("複查通過：目前的 /data/openpilot 有 agnos_tici.json"), "v0.5：agnos.log 記下已確認 /data/openpilot 不影響")
    liveTici.delete()
    for (f in File(root, "dev").listFiles()!!) if (f.isFile) f.delete()
    // 實際 manifest 被改過（和檢查結果的 sha256 不同）→ 腳本拒絕
    File(root, "data/c4i/devcheck.state").writeText("SUPPORTED 18.4 ${sha(File(root, "data/c4i/stage/openpilot/system/hardware/tici/agnos.json").canonicalFile.readBytes())}\n")
    st = rawFlash("MODE=auto\nUSE_PROXY=0\nPROXY_PORT=18080\nALLOW_DOWNGRADE=1\nCONFIRM_TEXT='降版 18.4'\n")
    check(st.agnosStage == "FAILED" && st.agnosState.contains("支援這台"), "v0.5 腳本：檢查結果綁的是原本的 manifest、不是實際的 → 拒絕（${st.agnosState}）")
    check(File(root, "dev").listFiles()!!.none { it.isFile }, "v0.5：沒有寫任何分割區標記")
    job.cancelInstall()
    check(job.status().stage == "CANCELLED" && !effF.exists(), "取消 forkf：實際 manifest 也刪除")

    // ---- v0.5：forkg 原本的 boot 有 mici，但 mici 實際會刷的（agnos_tici.json 的）沒有 → UNSUPPORTED
    val forkgSha = runCmd("git", "--git-dir", File(root, "repos/forkg.git").path, "rev-parse", "release-mici").trim()
    val planG = InstallPlan("file://" + File(root, "repos/forkg.git").path, "release-mici", forkgSha, useProxy = false, allowDowngrade = true)
    job.startInstall(planG)
    st = waitFor(job, 60) { it.stage in setOf("READY", "FAILED") && !it.unitActive }
    check(st.stage == "READY", "v0.5：安裝 forkg：READY")
    job.startDevcheck(planG)
    st = waitFor(job, 60) { !it.devcheckUnitActive && it.devcheck.kind !in setOf(DevcheckResult.Kind.NONE, DevcheckResult.Kind.RUNNING) }
    check(st.devcheck.kind == DevcheckResult.Kind.UNSUPPORTED && st.devcheck.override, "v0.5：forkg 實際會刷的 boot 沒有 mici → UNSUPPORTED（${st.devcheckState}）")
    // 換成 tizi：fork 不換 abl/boot → 檢查原本的 boot（有 mici）；對照組（目前槽只有 mici）會失敗 → UNKNOWN，但不是 OVERRIDE
    File(root, "model").writeBytes("comma tizi\u0000".toByteArray())
    job.startDevcheck(planG)
    st = waitFor(job, 60) { !it.devcheckUnitActive && it.devcheck.kind !in setOf(DevcheckResult.Kind.NONE, DevcheckResult.Kind.RUNNING) }
    check(st.devcheck.kind == DevcheckResult.Kind.UNKNOWN && File(root, "data/c4i/agnos.log").readText().contains("KIND PLAIN"),
        "v0.5：tizi 時 fork 不換 abl/boot（KIND PLAIN）（${st.devcheckState}）")
    File(root, "model").writeBytes("comma mici\u0000".toByteArray())
    job.cancelInstall()
    check(job.status().stage == "CANCELLED", "取消 forkg")

    // ---- 安裝 forkb（需要 AGNOS 21.0，經同意刷到備用槽）
    val forkbSha = runCmd("git", "--git-dir", File(root, "repos/forkb.git").path, "rev-parse", "release-mici").trim()
    val planB = InstallPlan("file://" + File(root, "repos/forkb.git").path, "release-mici", forkbSha, useProxy = false)
    // v0.11：上一次留下的狀態（例如 SWITCHED）在啟動後不能再被讀到，也不能讀到空狀態（安裝一開始跳畫面）
    File(root, "data/c4i/state").writeText("SWITCHED 100 上一次的切換\n")
    job.startInstall(planB)
    val st0 = job.status()
    check(st0.stage in setOf("PREPARE", "FETCH", "CHECKOUT", "SUBMODULE", "LFS", "VERIFY", "READY"), "v0.11：啟動安裝後立刻讀到的是這次的狀態（${st0.stage}），不是空的或上一次的 SWITCHED")
    st = waitFor(job, 60) { it.stage in setOf("READY", "FAILED") && !it.unitActive }
    check(st.stage == "READY" && st.stageInfo["AGNOS_TARGET"] == "21.0", "安裝 forkb：READY，stage.info 說需要 AGNOS 21.0")
    // v0.4：記憶體上限沒有被解除（模擬 /run 的 drop-in 沒生效）→ 開始刷之前就停下，不寫任何分割區
    File(root, "shimstate/ignore_mask").writeText("1")
    job.startAgnosFlash(AgnosConsent("21.0", "20.8-sunnypilot.1", false, -1), planB)
    check(job.status().agnosStage.isNotEmpty(), "v0.11：啟動 AGNOS 刷寫後立刻就有狀態（不會短暫顯示空白）")
    st = waitFor(job, 60) { it.agnosStage in setOf("AGNOS_READY", "FAILED") && !it.agnosUnitActive }
    check(st.agnosStage == "FAILED" && st.agnosState.contains("記憶體上限只有 128 MB"), "v0.4：上限還是 128M → 刷寫前停下（${st.agnosState}）")
    check(File(root, "dev").listFiles()!!.none { it.isFile }, "v0.4：記憶體不夠時沒有寫任何分割區標記")
    File(root, "shimstate/ignore_mask").delete()
    // 可用記憶體太少（openpilot 已經一律暫停了還是不夠）→ 停下；v0.10：失敗也一定把 openpilot 重新啟動
    val memGood = File(root, "meminfo").readText()
    File(root, "meminfo").writeText("MemTotal: 3702784 kB\nMemAvailable: 512000 kB\n")
    File(root, "shimstate/comma.log").delete()
    job.startAgnosFlash(AgnosConsent("21.0", "20.8-sunnypilot.1", false, -1), planB)
    st = waitFor(job, 60) { it.agnosStage in setOf("AGNOS_READY", "FAILED") && !it.agnosUnitActive }
    check(st.agnosStage == "FAILED" && st.agnosState.contains("已暫停 openpilot") && st.agnosState.contains("只有 500 MB"), "v0.10：暫停 openpilot 後可用記憶體還是太少 → 停下（${st.agnosState}）")
    check(File(root, "shimstate/comma.log").readText().lines().filter { it.isNotBlank() } == listOf("stop", "start"), "v0.10：沒有勾選也會暫停；失敗後一樣重新啟動 openpilot")
    check(File(root, "dev").listFiles()!!.none { it.isFile }, "v0.4：可用記憶體太少時沒有寫任何分割區標記")
    File(root, "meminfo").writeText(memGood)
    File(root, "dev/fail_flash").writeText("1")
    job.startAgnosFlash(AgnosConsent("21.0", "20.8-sunnypilot.1", false, -1), planB)
    st = waitFor(job, 120) { it.agnosStage in setOf("AGNOS_READY", "FAILED") && !it.agnosUnitActive }
    check(st.agnosStage == "FAILED", "AGNOS 刷寫失敗 3 次 → FAILED（${st.agnosState}）")
    check(st.agnosState.contains("目前的槽 _a 沒動") && st.agnosState.contains("槽狀態：_a：預設開這個槽，已確認正常（目前使用中）") &&
        !st.agnosState.contains("另一個槽保持不可開機"), "v0.4：失敗訊息是真的讀 GPT（${st.agnosState}）")
    check(st.slotsSummary.startsWith("_a："), "v0.4：狀態帶回 slots.txt 摘要（${st.slotsSummary}）")
    val args = File(root, "shimstate/c4i-agnos.args").readText()
    check(args.contains("--slice=c4i.slice") && args.contains("MemoryMax=1536M"), "v0.4：刷寫放在 c4i.slice、MemoryMax=1536M（$args）")
    check(File(root, "shimstate/set-property.log").readText().contains("c4i-agnos.service MemoryMax=1536M"), "v0.4：啟動後再對這個服務 set-property --runtime")
    check(!File(root, "run/systemd/system/c4i-agnos.service.d").exists(), "v0.4：結束時刪掉 /run 下的暫時 drop-in")
    File(root, "dev/fail_flash").delete()
    File(root, "shimstate/comma.log").delete()
    job.startAgnosFlash(AgnosConsent("21.0", "20.8-sunnypilot.1", false, -1), planB)
    st = waitFor(job, 60) { it.agnosStage in setOf("AGNOS_READY", "FAILED") && !it.agnosUnitActive }
    check(st.agnosStage == "AGNOS_READY", "重試後 AGNOS_READY（${st.agnosState}）")
    check(File(root, "shimstate/comma.log").readText().lines().filter { it.isNotBlank() } == listOf("stop", "start"), "v0.10：一律暫停 → 刷寫前停 openpilot、結束後重新啟動")
    check(File(root, "data/c4i/agnos.log").readText().contains("記憶體上限 1536 MB"), "v0.4：agnos.log 記下實際記憶體上限")
    check(st.slotsSummary.contains("_b：不可開機"), "v0.4：刷寫後讀到 _b 被 agnos.py 標成不可開機（${st.slotsSummary}）")
    val now = job.readSlotsNow()
    check(now.contains("SUMMARY _a：預設開這個槽") && now.contains("SLOT boot_b") && now.contains("unbootable=1"), "v0.4 報告：現在讀 GPT 槽狀態（唯讀）")
    check(job.agnosLogTail().contains("STATE AGNOS_READY"), "v0.4 報告：讀得到 agnos.log 結尾")
    check(File(root, "dev/system_b.ok").exists() && !File(root, "dev/swapped").exists(), "只刷了另一個槽，沒有切槽")
    // auto 模式、版本相同 → SKIP（用 forka 的暫存測）
    // 強制模式：刷完後第二次確認才 --verify 切槽
    job.startSwitch(planB)
    st = waitFor(job, 20) { it.stage in setOf("SWITCHED", "FAILED") }
    check(st.stage == "SWITCHED", "forkb 切換完成")
    check(job.startAgnosSwap(AgnosSwapConsent(true)), "v0.12：startAgnosSwap 回傳 true")
    st = waitFor(job, 20) { it.agnosStage in setOf("AGNOS_SWAPPED", "FAILED") && !it.agnosUnitActive }
    check(st.agnosStage == "AGNOS_SWAPPED" && File(root, "dev/swapped").exists(), "第二次確認後 agnos.py --verify 驗證通過才切槽")

    // ---- 還原第一份備份（原本的 old）
    val pf3 = Preflight.run(s, assets)
    check(pf3.backups.size == 2, "現在有 2 份備份：${pf3.backups}")
    val oldBk = pf3.backups.sorted().first()
    check(job.startRestore(oldBk), "v0.12：startRestore 回傳 true")
    st = waitFor(job, 20) { it.stage in setOf("RESTORED", "FAILED") && !it.unitActive }
    check(st.stage == "RESTORED", "還原完成（${st.message}）")
    // v0.12：同一份再送一次（按鈕送兩次、第一次已經做完）→ 不改「已還原」
    job.startRestore(oldBk)
    Thread.sleep(1500)
    check(job.status().stage == "RESTORED", "v0.12：重複還原同一份不會把「已還原」改成失敗（${job.status().stage} ${job.status().message}）")
    check(runCmd("git", "-c", "safe.directory=*", "-C", File(root, "data/openpilot").path, "config", "--get", "remote.origin.url").contains("old.git"), "/data/openpilot 換回原本的版本")
    check(File(root, "data/continue.sh").readText().lines().filter { it.isNotBlank() && !it.startsWith("#") } == listOf("cd /data/openpilot", "exec ./launch_openpilot.sh"), "continue.sh 也還原成備份時的內容")
    var bad = false
    try { job.startRestore("../../etc") } catch (e: IllegalArgumentException) { bad = true }
    check(bad, "還原拒絕不合法的備份名稱")

    // ---- v0.6
    v06Tests(conn, s, job, root, assets)

    // ---- 取消
    job.startInstall(planA)
    Thread.sleep(300)
    job.cancelInstall()
    st = job.status()
    check(st.stage == "CANCELLED" && !st.unitActive, "取消安裝")

    // ---- v0.14：AGNOS 刷寫中不能還原、不能重開機；重開後看得出刷寫被中斷
    run {
        val busy = ProcessBuilder("sleep", "30").start()
        File(root, "shimstate/c4i-agnos.pid").writeText(busy.pid().toString())
        File(root, "data/c4i/agnos.state").writeText("AGNOS_FLASH try=2\n")
        File(root, "shimstate/c4i-reboot.timer").delete()
        val before = File(root, "data/c4i/state").readText()
        var rbMsg = ""
        try { job.reboot() } catch (e: AdbException) { rbMsg = e.message ?: "" }
        check(rbMsg.contains("AGNOS") && rbMsg.contains("不能重開機") && !File(root, "shimstate/c4i-reboot.timer").exists(), "v0.14：AGNOS 刷寫中 → reboot() 拒絕、沒有送出重開機（$rbMsg）")
        val anyBk = Preflight.run(s, assets).backups.firstOrNull() ?: "openpilot-20990101T000000Z"
        var rsMsg = ""
        try { job.startRestore(anyBk) } catch (e: AdbException) { rsMsg = e.message ?: "" }
        check(rsMsg.contains("不能還原") && File(root, "data/c4i/state").readText() == before, "v0.14：AGNOS 刷寫中 → startRestore 拒絕、狀態不變（$rsMsg）")
        val rr = s.sh("bash /data/c4i/restore.sh $anyBk")
        check(rr.rc == 5 && File(root, "data/c4i/state").readText() == before, "v0.14：AGNOS 刷寫中直接跑 restore.sh → rc=5、狀態不變（rc=${rr.rc}）")
        val pf = Preflight.run(s, assets)
        check(pf.items().any { it.id == "P13" && it.detail.contains("正在刷寫") }, "v0.14：資訊頁顯示 AGNOS 正在刷寫")
        check(!job.status().agnosInterrupted, "v0.14：服務還在跑 → 不算中斷")
        busy.destroy(); busy.waitFor(); File(root, "shimstate/c4i-agnos.pid").delete()
        // 服務不在了、狀態停在 AGNOS_FLASH：剛寫的不算（可能正要啟動），超過 15 秒才算中斷
        check(!job.status().agnosInterrupted, "v0.14：agnos.state 剛更新 → 還不算中斷")
        File(root, "data/c4i/agnos.state").setLastModified(System.currentTimeMillis() - 120_000)
        val ist = job.status()
        check(ist.agnosInterrupted && ist.agnosStateAge >= 100, "v0.14：刷寫中途服務不見了 → 判定刷寫被中斷（age=${ist.agnosStateAge}）")
        val pf2 = Preflight.run(s, assets)
        check(pf2.agnosInterrupted && pf2.items().any { it.id == "P13" && it.detail.contains("沒有完成") }, "v0.14：資訊頁顯示上次刷寫被中斷")
        File(root, "data/c4i/agnos.state").writeText("AGNOS_READY 20.8-sunnypilot.1\n")
        File(root, "data/c4i/agnos.state").setLastModified(System.currentTimeMillis() - 120_000)
        check(!job.status().agnosInterrupted, "v0.14：AGNOS_READY 不算中斷")
        File(root, "data/c4i/agnos.state").delete()
        check(job.status().agnosStateAge == -1, "v0.14：沒有 agnos.state → age=-1")
    }

    // ---- reboot 指令（替身只記錄計時器）
    job.reboot()
    check(File(root, "shimstate/c4i-reboot.timer").exists(), "重開機用 systemd-run 計時器延後 2 秒")

    conn.close()
    println("\n全部通過：$passed 項")
}

fun proxyTests(conn: AdbConnection, s: C4Session, root: File) {
    // 本機 echo 伺服器，當作「網站」
    val echo = ServerSocket(0)
    val echoPort = echo.localPort
    Thread {
        while (true) {
            val c = try { echo.accept() } catch (_: Exception) { break }
            Thread {
                try { c.getInputStream().copyTo(c.getOutputStream()) } catch (_: Exception) {}
                try { c.close() } catch (_: Exception) {}
            }.apply { isDaemon = true }.start()
        }
    }.apply { isDaemon = true }.start()
    val connects = AtomicInteger()
    val proxy = ReverseProxy(conn, { println("   log| $it") }, 18080, setOf(443)) { host, port ->
        connects.incrementAndGet()
        if (host == "nowhere.test") throw java.net.UnknownHostException(host)
        check(host == "echo.test" && port == 443, "代理只連到要求的主機與埠")
        Socket("127.0.0.1", echoPort)
    }
    var failed = false
    try { ReverseProxy(conn, {}, 80).start() } catch (e: AdbException) { failed = e.message!!.contains("Permission denied") }
    check(failed, "reverse:forward 被拒時讀到 FAIL 訊息（E-PROXY）")
    proxy.start()

    fun connectThrough(target: String): Pair<Socket, String> {
        val c = Socket("127.0.0.1", 18080)
        c.soTimeout = 20000
        c.getOutputStream().write("CONNECT $target HTTP/1.1\r\nHost: $target\r\n\r\n".toByteArray())
        val sb = StringBuilder()
        val inp = c.getInputStream()
        while (!sb.endsWith("\r\n\r\n")) { val b = inp.read(); if (b < 0) break; sb.append(b.toChar()) }
        return c to sb.toString()
    }

    // 單一連線：5 MB 往返
    run {
        val (c, hdr) = connectThrough("echo.test:443")
        check(hdr.startsWith("HTTP/1.1 200"), "CONNECT echo.test:443 → 200")
        val data = ByteArray(5 * 1024 * 1024).also { java.util.Random(7).nextBytes(it) }
        val reader = Thread { }
        var back = ByteArray(0)
        val t = Thread {
            val bo = java.io.ByteArrayOutputStream(); val buf = ByteArray(65536)
            while (bo.size() < data.size) { val n = c.getInputStream().read(buf); if (n < 0) break; bo.write(buf, 0, n) }
            back = bo.toByteArray()
        }
        t.start()
        val t0 = System.nanoTime()
        c.getOutputStream().write(data); c.getOutputStream().flush()
        t.join(60000)
        val ms = (System.nanoTime() - t0) / 1_000_000
        check(back.contentEquals(data), "經代理往返 5 MB，內容完全相同（$ms ms）")
        c.close()
    }
    // 同時 4 條連線，再加上同時跑 shell（確認多工）
    run {
        val ok = AtomicInteger()
        val threads = (1..4).map { i ->
            Thread {
                val (c, hdr) = connectThrough("echo.test:443")
                if (!hdr.startsWith("HTTP/1.1 200")) return@Thread
                val data = ByteArray(1024 * 1024 + i * 777).also { java.util.Random(i.toLong()).nextBytes(it) }
                var back = ByteArray(0)
                val t = Thread {
                    val bo = java.io.ByteArrayOutputStream(); val buf = ByteArray(65536)
                    while (bo.size() < data.size) { val n = c.getInputStream().read(buf); if (n < 0) break; bo.write(buf, 0, n) }
                    back = bo.toByteArray()
                }; t.start()
                c.getOutputStream().write(data); t.join(60000)
                if (back.contentEquals(data)) ok.incrementAndGet()
                c.close()
            }.apply { start() }
        }
        var shells = 0
        repeat(10) { if (s.sh("echo x$it").out.trim() == "x$it") shells++ }
        threads.forEach { it.join(90000) }
        check(ok.get() == 4 && shells == 10, "同時 4 條代理連線（共約 4 MB）＋ 10 次 shell，全部正確")
    }
    run {
        val (c, hdr) = connectThrough("echo.test:22"); c.close()
        check(hdr.startsWith("HTTP/1.1 403"), "CONNECT 到 22 埠 → 403（只允許 443）")
        val c2 = Socket("127.0.0.1", 18080); c2.soTimeout = 10000
        c2.getOutputStream().write("GET http://example.com/ HTTP/1.1\r\nHost: example.com\r\n\r\n".toByteArray())
        val r = String(c2.getInputStream().readNBytes(12)); c2.close()
        check(r.startsWith("HTTP/1.1 405"), "一般 GET（非 CONNECT）→ 405")
        val (c3, hdr3) = connectThrough("nowhere.test:443"); c3.close()
        check(hdr3.startsWith("HTTP/1.1 502"), "手機連不到目的地 → 502")
    }
    Thread.sleep(500)
    check(proxy.active.get() == 0 && conn.openChannelCount() == 0, "所有代理通道都關閉、沒有殘留")
    println("   " + proxy.summary().replace("\n", "\n   "))
    proxy.stop()
    var refused = false
    try { Socket("127.0.0.1", 18080).close() } catch (_: Exception) { refused = true }
    check(refused, "reverse:killforward-all 後 C4 端不再監聽")
    check(s.sh("echo still").out.trim() == "still", "關閉代理後 ADB 連線照常可用")
}

// ------------------------------------------------------------------ v0.6
fun v06Tests(conn: AdbConnection, s: C4Session, job: InstallJob, root: File, assets: AssetSource) {
    val tmp = File("/tmp")
    fun leftovers() = tmp.list()!!.filter { it.startsWith("c4i-cmd-") }
    // ---- 長指令：超過 adbd 一次能收的大小 → 先推成 /tmp 腳本再執行
    val big = "x='" + "a".repeat(conn.maxData + 200) + "'; echo len=\${#x}; cat /data/c4i/state >/dev/null && echo state-ok; echo \"it's\" 1>&2; exit 4"
    check(!conn.fitsOpen("shell:$big"), "v0.6：測試指令（${big.length} bytes）超過 maxdata ${conn.maxData}")
    var tooLong = false
    try { conn.shell(big) } catch (e: AdbPayloadTooLong) { tooLong = true }
    check(tooLong, "v0.6：直接用 shell: 送太長的指令 → 送出前就丟 AdbPayloadTooLong（不會被 adbd 斷線）")
    val r = s.sh(big)
    check(r.rc == 4 && r.out.contains("len=${conn.maxData + 200}") && r.out.contains("state-ok") && r.out.contains("it's"),
        "v0.6：長指令改用腳本檔執行，rc、stdout、stderr 都正確（rc=${r.rc}）")
    check(leftovers().isEmpty(), "v0.6：長指令的暫存腳本執行完就刪掉（${leftovers()}）")
    check(s.sh("echo short").out.trim() == "short", "v0.6：短指令照舊直接送")

    // ---- 清除全部備份
    var pf = Preflight.run(s, assets)
    val bks = pf.backups
    check(bks.isNotEmpty(), "v0.6：目前有 ${bks.size} 份備份可以測")
    val sizes = job.backupSizesKb(bks + listOf("../../etc"))
    check(sizes.keys == bks.toSet() && sizes.values.all { it > 0 }, "v0.6：每份備份都讀到大小、不合法的名稱被濾掉（$sizes）")
    val opBefore = File(root, "data/openpilot").walkTopDown().count()
    java.nio.file.Files.createSymbolicLink(File(root, "data/c4i/backup/openpilot-escape").toPath(), File(root, "data/openpilot").toPath())
    var rd = job.deleteBackups(listOf("openpilot-escape"))
    check(rd.out.contains("略過 openpilot-escape") && File(root, "data/openpilot").walkTopDown().count() == opBefore,
        "v0.6：指到 /data/openpilot 的捷徑不會被刪到裡面（${rd.out.lines().firstOrNull()}）")
    File(root, "data/c4i/backup/openpilot-escape").delete()
    var badName = false
    try { job.deleteBackups(listOf("openpilot-ok", "../openpilot")) } catch (e: IllegalArgumentException) { badName = true }
    check(badName, "v0.6：名稱裡有 ../ → 整批拒絕，什麼都不刪")
    rd = job.deleteBackups(bks)
    pf = Preflight.run(s, assets)
    check(rd.ok && bks.all { rd.out.contains("已刪除 $it") } && pf.backups.isEmpty(), "v0.6：清除全部備份（${bks.size} 份）")
    check(File(root, "data/openpilot").walkTopDown().count() == opBefore && File(root, "data/openpilot/.git").exists(), "v0.6：/data/openpilot 一個檔案都沒少")

    // ---- 清除舊 AGNOS 槽
    val gpt = File(root, "gpt/sde").path
    fun gptSet(n: String, vararg a: Int) = runCmd("python3", File(root, "gptset.py").path, gpt, n, *a.map { it.toString() }.toTypedArray())
    fun reset() {
        gptSet("boot_a", 3, 1, 6, 1, 0); gptSet("boot_b", 1, 0, 7, 0, 0)
        File(root, "shimstate/boot_slot").writeText("_a\n")
        File(root, "cmdline").writeText("console=ttyMSM0 androidboot.slot_suffix=_a androidboot.hardware=qcom\n")
        File(root, "shimstate/abctl_noop").delete(); File(root, "shimstate/debugfs_fail").delete()
        File(root, "data/params/d/IsOnroad").writeText("0")
    }
    fun gptBytes() = File(gpt).readBytes()
    fun slotLine(n: String) = s.sh("python3 -I /data/c4i/c4i_agnos_check.py slots _a").out
        .let { o -> o.lines().first { it.startsWith("SLOT $n ") }.substringAfter(" dev=").substringAfter(" ") }
    val bootA = File(root, "dev/by-partlabel/boot_a"); val bootB = File(root, "dev/by-partlabel/boot_b")
    val shaA = sha(bootA.readBytes()); val shaB = sha(bootB.readBytes())
    fun waitClear(): Triple<String, Boolean, String> {
        val end = System.currentTimeMillis() + 30000
        var t = job.slotClearStatus()
        while ((t.second || t.first.startsWith("CHECK") || t.first.startsWith("MARK") || t.first.startsWith("WIPE") || t.first.isEmpty()) && System.currentTimeMillis() < end) { Thread.sleep(300); t = job.slotClearStatus() }
        return t
    }
    // v0.16：報告用的檔案時間（清槽紀錄比 AGNOS 刷寫舊時要註明）
    run {
        val sc = File(root, "data/c4i/slotclear.state"); val ag = File(root, "data/c4i/agnos.state")
        val hadSc = sc.exists(); val hadAg = ag.exists()
        if (!hadSc) sc.writeText("DONE x\n"); if (!hadAg) ag.writeText("AGNOS_READY 1\n")
        sc.setLastModified(1797290000000L); ag.setLastModified(1797297000000L)
        val ft = job.fileTimes("slotclear.state", "agnos.state", "../etc/passwd", "nothere.state")
        check(ft["slotclear.state"] == 1797290000L && ft["agnos.state"] == 1797297000L && ft.size == 2, "v0.16：讀到清槽紀錄與 AGNOS 狀態檔的時間，不合法或不存在的檔名略過：$ft")
        if (!hadSc) sc.delete(); if (!hadAg) ag.delete()
    }
    reset()
    var info = job.spareInfo()
    check(info.ok && info.current == "_a" && info.spare == "_b" && info.currentVersion == "20.8-sunnypilot.1" && !info.alreadyUnbootable,
        "v0.6 清槽：目前 _a 正常 → 可以清除 _b（${info.reason}）")
    check(info.spareVersion == "18.4" && info.spareVersionSource.contains("debugfs") && info.bootBytes == 4L * 1024 * 1024 && info.bootDev.endsWith("/boot_b"),
        "v0.6 清槽：讀到 _b 是 AGNOS ${info.spareVersion}（${info.spareVersionSource}）、boot_b ${info.bootBytes} bytes")
    check(File(root, "shimstate/debugfs.log").readText().contains("-c -R cat /VERSION") && !File(root, "shimstate/abctl.log").readText().contains("set_"),
        "v0.6 清槽：讀版本只用 debugfs -c（唯讀），檢查時沒有呼叫任何會改 GPT 的 abctl")
    File(root, "shimstate/debugfs_fail").writeText("1")
    info = job.spareInfo()
    check(info.ok && info.spareVersion == "", "v0.6 清槽：讀不到備用槽版本時顯示「?」，不影響判斷")
    File(root, "shimstate/debugfs_fail").delete()
    // 拒絕的情況（都只讀，不改任何東西）
    val g0 = gptBytes()
    gptSet("boot_a", 3, 1, 5, 0, 0)
    info = job.spareInfo()
    check(!info.ok && info.reason.contains("success=0"), "v0.6 清槽：目前的槽還沒確認開機成功 → 拒絕（${info.reason}）")
    reset()
    // 開在備用槽：A/B 退回、或剛切過槽 → 目前開的 _b 不是預設槽 → 拒絕（不會去清 _a）
    File(root, "shimstate/boot_slot").writeText("_b\n"); File(root, "cmdline").writeText("androidboot.slot_suffix=_b\n")
    info = job.spareInfo()
    check(!info.ok && info.current == "_b" && info.reason.contains("不是預設槽"), "v0.6 清槽：開在不是預設的槽 → 拒絕（${info.reason}）")
    var refusedConsent = false
    try { SlotClearConsent(info, "清除 _a", false) } catch (e: IllegalArgumentException) { refusedConsent = true }
    check(refusedConsent, "v0.6 清槽：拒絕時 App 建不出確認")
    reset()
    File(root, "cmdline").writeText("androidboot.slot_suffix=_b\n")
    info = job.spareInfo()
    check(!info.ok && info.reason.contains("不一致"), "v0.6 清槽：/proc/cmdline 和 abctl 說的槽不同 → 拒絕（${info.reason}）")
    reset()
    gptSet("boot_b", 3, 1, 7, 0, 0)
    info = job.spareInfo()
    check(!info.ok && info.reason.contains("預設槽"), "v0.6 清槽：另一個槽被設成下次開機的槽 → 拒絕（${info.reason}）")
    reset()
    check(gptBytes().contentEquals(g0), "v0.6 清槽：上面的檢查都沒有改 GPT")

    info = job.spareInfo()
    var wrong = false
    try { SlotClearConsent(info, "清除 _a", false) } catch (e: IllegalArgumentException) { wrong = true }
    check(wrong, "v0.6 清槽：確認文字不對 → App 不放行")
    // 繞過 App 直接叫 C4 腳本：確認文字、版本不對都要擋
    fun direct(env: String): String {
        s.push("/data/c4i/slotclear.env", env.toByteArray())
        s.sh("rm -f /data/c4i/slotclear.state; /bin/bash /data/c4i/c4i_slot_clear.sh /data/c4i/slotclear.env", 60000)
        return job.slotClearStatus().first
    }
    var stt = direct("SPARE=_b\nCONFIRM_TEXT='清除 _a'\nSEEN_CUR_VER='20.8-sunnypilot.1'\nWIPE_BOOT=1\n")
    check(stt.startsWith("FAILED") && stt.contains("確認"), "v0.6 清槽腳本：確認文字不對 → 拒絕（$stt）")
    stt = direct("SPARE=_b\nCONFIRM_TEXT='清除 _b'\nSEEN_CUR_VER='20.7'\nWIPE_BOOT=1\n")
    check(stt.startsWith("FAILED") && stt.contains("版本"), "v0.6 清槽腳本：版本和確認畫面不同 → 拒絕（$stt）")
    stt = direct("SPARE=_a\nCONFIRM_TEXT='清除 _a'\nSEEN_CUR_VER='20.8-sunnypilot.1'\nWIPE_BOOT=1\n")
    check(stt.startsWith("FAILED") && stt.contains("_b"), "v0.6 清槽腳本：要清目前開機的 _a → 拒絕（$stt）")
    File(root, "shimstate/boot_slot").writeText("_b\n"); File(root, "cmdline").writeText("androidboot.slot_suffix=_b\n")
    stt = direct("SPARE=_a\nCONFIRM_TEXT='清除 _a'\nSEEN_CUR_VER='20.8-sunnypilot.1'\nWIPE_BOOT=1\n")
    check(stt.startsWith("FAILED") && stt.contains("拒絕"), "v0.6 清槽腳本：開在不是預設的 _b 時要清 _a → C4 自己也拒絕（$stt）")
    reset()
    File(root, "data/params/d/IsOnroad").writeText("1")
    stt = direct("SPARE=_b\nCONFIRM_TEXT='清除 _b'\nSEEN_CUR_VER='20.8-sunnypilot.1'\nWIPE_BOOT=1\n")
    check(stt.startsWith("FAILED") && stt.contains("onroad"), "v0.6 清槽腳本：onroad → 拒絕（$stt）")
    reset()
    check(gptBytes().contentEquals(g0) && sha(bootA.readBytes()) == shaA && sha(bootB.readBytes()) == shaB, "v0.6 清槽腳本：被拒絕時 GPT、boot_a、boot_b 都沒變")

    // abctl 不支援 --set_unbootable → 停下，boot_b 不寫 0
    File(root, "shimstate/abctl_noop").writeText("1")
    info = job.spareInfo()
    job.startSlotClear(SlotClearConsent(info, "清除 _b", true))
    var t = waitClear()
    check(t.first.startsWith("FAILED") && t.first.contains("不支援"), "v0.6 清槽：abctl 沒標成功 → 停下（${t.first}）")
    check(sha(bootB.readBytes()) == shaB && gptBytes().contentEquals(g0), "v0.6 清槽：abctl 沒標成功時 boot_b 沒被寫 0、GPT 沒變")
    reset()

    // 只標成不可開機（預設）
    val curLine = slotLine("boot_a")
    info = job.spareInfo()
    job.startSlotClear(SlotClearConsent(info, "清除 _b", false))
    t = waitClear()
    check(t.first.startsWith("DONE") && t.third.contains("_b：不可開機"), "v0.6 清槽：_b 標成不可開機（${t.first}；${t.third}）")
    check(slotLine("boot_a") == curLine && slotLine("boot_b").contains("priority=0 active=0 retries=0 success=0 unbootable=1"),
        "v0.6 清槽：目前的 _a 屬性一個位元都沒變，_b 是不可開機（${slotLine("boot_b")}）")
    check(sha(bootA.readBytes()) == shaA && sha(bootB.readBytes()) == shaB, "v0.6 清槽：沒勾寫 0 → boot_a、boot_b 內容都沒動")
    check(File(root, "shimstate/abctl.log").readText().contains("--set_unbootable 1") && !File(root, "shimstate/abctl.log").readText().contains("--set_unbootable 0"),
        "v0.6 清槽：只對 _b（索引 1）呼叫 abctl --set_unbootable")
    check(!File(root, "run/systemd/system/c4i-slotclear.service.d").exists(), "v0.6 清槽：結束時刪掉 /run 下的暫時 drop-in")
    info = job.spareInfo()
    check(info.ok && info.alreadyUnbootable, "v0.6 清槽：標完再讀 → 顯示「已經是不可開機」")
    run {
        val calls = File(root, "shimstate/abctl.log").readText().lines().count { it.contains("--set_unbootable") }
        job.startSlotClear(SlotClearConsent(info, "清除 _b", false))
        val t2 = waitClear()
        check(t2.first.startsWith("DONE") && t2.first.contains("沒有變更") &&
            File(root, "shimstate/abctl.log").readText().lines().count { it.contains("--set_unbootable") } == calls,
            "v0.19 清槽：已經不可開機又沒勾寫 0 → 不再呼叫 abctl，回報沒有變更（${t2.first}）")
        check(slotLine("boot_a") == curLine && sha(bootB.readBytes()) == shaB, "v0.19 清槽：重按時 _a、boot_b 都沒動")
    }

    // 加勾把 boot_b 寫 0
    job.startSlotClear(SlotClearConsent(info, "清除 _b", true))
    t = waitClear()
    val zb = bootB.readBytes()
    check(t.first.startsWith("DONE") && t.first.contains("已清空") && zb.size == 4 * 1024 * 1024 && zb.all { it == 0.toByte() },
        "v0.6 清槽：boot_b 全部寫 0，大小不變（${t.first}）")
    check(sha(bootA.readBytes()) == shaA && slotLine("boot_a") == curLine, "v0.6 清槽：寫 0 時目前的 boot_a 內容和屬性都沒動")
    check(File(root, "data/c4i/agnos.log").readText().contains("boot_b 已全部寫 0"), "v0.6 清槽：agnos.log 記下清除結果")
    // 收尾：恢復假 C4 的槽狀態給後面的測試
    bootB.writeBytes(java.util.Random(1).let { r -> ByteArray(4 * 1024 * 1024).also { r.nextBytes(it) } })
    reset()
}

fun waitFor(job: InstallJob, sec: Int, cond: (JobStatus) -> Boolean): JobStatus {
    val end = System.currentTimeMillis() + sec * 1000L
    var st = job.status()
    while (!cond(st) && System.currentTimeMillis() < end) { Thread.sleep(300); st = job.status() }
    return st
}

fun runCmd(vararg a: String): String {
    val p = ProcessBuilder(*a).redirectErrorStream(true).start()
    val out = p.inputStream.readBytes().toString(Charsets.UTF_8); p.waitFor(); return out
}

/** v0.16：分支更新日期。用本機 git upload-pack（stateless、protocol v2）當伺服器，並重新打包讓 commit 之間有 delta。 */
fun branchDatesTest() {
    val repo = java.nio.file.Files.createTempDirectory("c4bd").toFile()
    fun g(vararg a: String, env: Map<String, String> = emptyMap()): String {
        val pb = ProcessBuilder("git", "-C", repo.path, *a).redirectErrorStream(true); pb.environment().putAll(env)
        val pr = pb.start(); val o = pr.inputStream.readBytes().toString(Charsets.UTF_8); pr.waitFor(); return o
    }
    g("init", "-q", "-b", "main"); g("config", "user.email", "t@t"); g("config", "user.name", "t"); g("config", "uploadpack.allowFilter", "true")
    val long = (1..400).joinToString("\n") { "這是很長的 commit 說明，讓 git 把 commit 做成 delta 第 $it 行" }
    val want = LinkedHashMap<String, Long>()
    File(repo, "base.txt").writeText("base"); g("add", "-A")
    g("commit", "-q", "-m", "base", env = mapOf("GIT_COMMITTER_DATE" to "@1700000000 +0000", "GIT_AUTHOR_DATE" to "@1700000000 +0000"))
    want["main"] = 1700000000L
    for ((k, b) in listOf("old-a", "mid-b", "new-c", "feat/x", "release-mici").withIndex()) {
        g("checkout", "-q", "-B", b, "main")
        File(repo, "f$k.txt").writeText("x$k")
        g("add", "-A")
        val t = 1765000000L + listOf(100, 5000, 90000, 3000, 70000)[k]
        g("commit", "-q", "-m", "$b\n\n$long", env = mapOf("GIT_COMMITTER_DATE" to "@$t +0800", "GIT_AUTHOR_DATE" to "@1700000000 +0000"))
        want[b] = t
    }
    g("repack", "-adf", "--window=50", "--depth=50")
    val fake = object : Http() {
        override fun get(url: String): Pair<Int, ByteArray> {
            val pr = ProcessBuilder("git", "upload-pack", "--stateless-rpc", "--advertise-refs", repo.path).start()
            val b = pr.inputStream.readBytes(); pr.waitFor(); return 200 to b
        }
        override fun post(url: String, contentType: String, headers: Map<String, String>, body: ByteArray): Pair<Int, ByteArray> {
            check(headers["Git-Protocol"] == "version=2" && url.endsWith("/git-upload-pack"), "v0.16：POST 到 git-upload-pack、帶 Git-Protocol: version=2")
            val pb = ProcessBuilder("git", "upload-pack", "--stateless-rpc", repo.path); pb.environment()["GIT_PROTOCOL"] = "version=2"
            val pr = pb.start(); pr.outputStream.use { it.write(body) }
            val b = pr.inputStream.readBytes(); pr.waitFor(); return 200 to b
        }
    }
    val fr = ForkResolver(fake)
    val refs = fr.listBranches("https://example.invalid/me/op.git")
    val d = fr.branchDates("https://example.invalid/me/op.git", refs)
    val got = refs.associate { it.name to d[it.sha] }
    check(want.all { (b, t) -> got[b] == t }, "v0.16：每個分支讀到正確的最後 commit 時間：$got")
    check(refs.sortedByDescending { d[it.sha] ?: 0 }.map { it.name }.take(3) == listOf("new-c", "release-mici", "mid-b"), "v0.16：依更新日期排序（新→舊）")
    // delta 解碼本身：copy + insert
    val base = "hello world, openpilot".toByteArray()
    val delta = byteArrayOf(base.size.toByte(), 17, 0x91.toByte(), 6, 5, 3) + "C4 ".toByteArray() + byteArrayOf(0x91.toByte(), 13, 9)
    check(String(ForkResolver.applyDelta(base, delta)) == "worldC4 openpilot", "v0.16：delta 解碼（copy + insert）")
    var err = ""
    try { ForkResolver.extractPack(("%04x".format(4 + 13) + "ERR no thanks").toByteArray()) } catch (e: IllegalStateException) { err = e.message ?: "" }
    check(err.contains("no thanks"), "v0.16：伺服器回 ERR 時丟出錯誤（App 會改成沒有日期、依名稱排序）")
    repo.deleteRecursively()
}

fun offline() {
    check(DevcheckResult.parse("BLOCKED 這個 fork 會改 manifest").let { it.kind == DevcheckResult.Kind.BLOCKED && it.reason.contains("manifest") }, "v0.4：解析 BLOCKED")
    check(DevcheckResult.parse("SUPPORTED 18.4 ${"a".repeat(64)} OVERRIDE").let { it.kind == DevcheckResult.Kind.SUPPORTED && it.override && it.manifestSha.length == 64 }, "v0.5：解析 SUPPORTED … OVERRIDE")
    check(!DevcheckResult.parse("SUPPORTED 18.4 ${"a".repeat(64)}").override, "v0.5：沒有 OVERRIDE 標記時 override=false")
    check(Preflight.rebootedSince("SWITCHED", "aaaaaaaa-1", "bbbbbbbb-2") && !Preflight.rebootedSince("SWITCHED", "aaaaaaaa-1", "aaaaaaaa-1") &&
        !Preflight.rebootedSince("SWITCHED", "", "bbbbbbbb-2") && !Preflight.rebootedSince("READY", "aaaaaaaa-1", "bbbbbbbb-2") &&
        Preflight.rebootedSince("RESTORED", "aaaaaaaa-1", "bbbbbbbb-2"), "v0.6：重開機判斷只看 boot_id，舊版沒記錄時不亂判")
    check(JobStatus("", 0, "", false, 0, "", "", "", false, "", slots = "SLOT boot_a x\nSUMMARY _a：不可開機；_b：x\n{}").slotsSummary == "_a：不可開機；_b：x", "v0.4：解析 slots.txt 摘要")
    check(AgnosPolicy.isDowngrade("20.8-sunnypilot.1", "18.4") && AgnosPolicy.isDowngrade("20.8", "20.7") &&
        !AgnosPolicy.isDowngrade("20.8-sunnypilot.1", "20.8") && !AgnosPolicy.isDowngrade("19.9", "19.10") &&
        !AgnosPolicy.isDowngrade("20.8", "21.0") && !AgnosPolicy.isDowngrade("", "18.4"), "AGNOS 降版判斷（v0.2）")
    // ProgressParser
    val log = "Cloning into 'x'...\nremote: Enumerating objects: 10\rReceiving objects:  10% (1/10)\rReceiving objects:  45% (5/10), 3.20 MiB | 3.21 MiB/s\r"
    val (p, d) = ProgressParser.parse("FETCH", 0, log)
    check(p == 45 * 73 / 100 && d.contains("45%") && d.contains("3.21 MiB/s"), "進度解析：Receiving 45% → 整體 $p%，$d")
    check(ProgressParser.parse("FETCH", 0, "Resolving deltas: 100% (3/3), done.").first == 75, "進度解析：Resolving 100% → 75%")
    check(ProgressParser.parse("READY", 100, "").first == 100, "進度解析：READY → 100%")
    check(ProgressParser.tail("a\rb\nc\n\n", 5) == "b\nc", "日誌尾端：\\r 進度行只留最後一段")
    // C4Session.parse
    check(C4Session.parse("out\n\n__C4RC=0\n") == C4Session.Result(0, "out\n"), "結尾標記解析")
    check(C4Session.parse("no marker").rc == -1, "沒有結尾標記 → rc -1")
    // ForkResolver：輸入解析
    val fr = ForkResolver()
    fr.parseInput("commaai/release3").let { check(it.url == "https://github.com/commaai/openpilot.git" && it.branch == "release3", "user/release3 → commaai/openpilot，輸入時不轉分支（v0.9 改在知道機型後轉）") }
    // v0.9：機型與官方分支轉換（openpilot selfdrive/ui/installer/installer.cc branchMigration）
    check(DeviceModel.fromDt("comma tici\u0000") == DeviceModel.TICI && DeviceModel.fromDt("comma tizi") == DeviceModel.TIZI &&
        DeviceModel.fromDt("comma mici\n") == DeviceModel.MICI && DeviceModel.fromDt("comma three") == null && DeviceModel.fromDt("tizi") == null, "裝置樹型號解析")
    val mig = listOf(
        Triple("release3", DeviceModel.TICI, "release-tici"), Triple("release3-staging", DeviceModel.TICI, "release-tici"),
        Triple("nightly", DeviceModel.TICI, "release-tici"), Triple("nightly-dev", DeviceModel.TICI, "release-tici"),
        Triple("master", DeviceModel.TICI, "master-tici"), Triple("dplcc", DeviceModel.TICI, "dplcc"),
        Triple("release3", DeviceModel.TIZI, "release-tizi"), Triple("release3-staging", DeviceModel.TIZI, "release-tizi-staging"),
        Triple("nightly", DeviceModel.TIZI, "nightly"), Triple("master", DeviceModel.TIZI, "master"),
        Triple("release3", DeviceModel.MICI, "release-mici"), Triple("release3-staging", DeviceModel.MICI, "release-mici-staging"),
        Triple("nightly", DeviceModel.MICI, "nightly"),
    )
    for (t in mig) check(DeviceModel.officialMigration(t.first, t.second) == t.third, "官方分支轉換：${t.second.code} ${t.first} → ${t.third}")
    val have = setOf("release3", "release-tizi", "release-mici", "nightly", "release-mici-staging")
    BranchPolicy.choose("release3", DeviceModel.TIZI) { it in have }.let { check(it.branch == "release-tizi" && it.notes.size == 1 && it.warnings.isEmpty(), "C3X：release3 → release-tizi（分支存在）") }
    BranchPolicy.choose("release3", DeviceModel.TICI) { it in have }.let { check(it.branch == "release3" && it.warnings.any { w -> w.contains("release-tici") }, "C3：repo 沒有 release-tici → 照 release3 裝並提醒") }
    BranchPolicy.choose("release-mici", DeviceModel.TIZI) { it in have }.let { check(it.branch == "release-mici" && it.warnings.any { w -> w.contains("C4 MICI") && w.contains("C3X TIZI") }, "C3X 選 release-mici → 提醒是給 C4 MICI 的分支（不擋）") }
    BranchPolicy.choose("dplcc", DeviceModel.MICI) { it in have }.let { check(it.branch == "dplcc" && it.notes.isEmpty() && it.warnings.isEmpty(), "fork 自己的分支名稱不轉、不提醒") }
    check(DeviceModel.branchModel("master-tici") == DeviceModel.TICI && DeviceModel.branchModel("release-mici-staging") == DeviceModel.MICI &&
        DeviceModel.branchModel("dplcc") == null && DeviceModel.branchModel("multicity") == null, "分支名稱裡的機型")
    fr.parseInput("https://installer.comma.ai/sunnypilot/staging").let { check(it.owner == "sunnypilot" && it.branch == "staging", "installer.comma.ai 網址") }
    fr.parseInput("https://github.com/someone/myfork/tree/feat/x").let { check(it.repo == "myfork" && it.branch == "feat/x", "GitHub tree 網址含斜線分支") }
    fr.parseInput("github.com/someone/myfork.git").let { check(it.url == "https://github.com/someone/myfork.git" && it.branch == null, "GitHub repo 網址、沒有分支") }
    var bad = false; try { fr.parseInput("bad user/x") } catch (e: IllegalArgumentException) { bad = true }
    check(bad, "不合法的使用者名稱被拒絕")
    // pkt-line
    fun pkt(s: String) = "%04x".format(s.toByteArray().size + 4) + s
    val sha1 = "a".repeat(40); val sha2 = "b".repeat(40)
    val adv = (pkt("# service=git-upload-pack\n") + "0000" + pkt("$sha1 HEAD\u0000multi_ack symref=HEAD:refs/heads/master\n") +
        pkt("$sha1 refs/heads/master\n") + pkt("$sha2 refs/heads/release-mici\n") + pkt("$sha2 refs/tags/v1\n") + "0000").toByteArray()
    val refs = ForkResolver.parseAdvertisement(adv).filter { it.name.startsWith("refs/heads/") }
    check(refs.map { it.name } == listOf("refs/heads/master", "refs/heads/release-mici") && refs[1].sha == sha2, "pkt-line 分支廣告解析")
    check(ForkResolver.normalize("system/hardware/tici/../../../common/hardware/comma/agnos.json") == "common/hardware/comma/agnos.json", "symlink 路徑正規化")
    check(ReverseProxy.parseHostPort("[::1]:443") == ("::1" to 443) && ReverseProxy.parseHostPort("github.com:443") == ("github.com" to 443) && ReverseProxy.parseHostPort("github.com") == null, "CONNECT 主機:埠 解析")
    branchDatesTest()
}
