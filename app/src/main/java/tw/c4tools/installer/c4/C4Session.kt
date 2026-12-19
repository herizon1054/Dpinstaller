package tw.c4tools.installer.c4

import tw.c4tools.installer.adb.AdbConnection
import tw.c4tools.installer.adb.AdbException
import tw.c4tools.installer.adb.AdbSync

/** App 內附的檔案（assets/c4i/…）。抽成介面，電腦上測試時可以直接讀資料夾。 */
fun interface AssetSource {
    fun read(name: String): ByteArray
}

/**
 * 對 C4 下指令的薄包裝。不依賴 Android API（可以在電腦上對假的 adbd 測試）。
 * - comma 的 adbd 只回 banner「host::」，沒有 shell_v2，拿不到 exit code，
 *   所以在指令後面加結尾標記：`( 指令 ) 2>&1; echo; echo __C4RC=$?`。
 */
class C4Session(val conn: AdbConnection, private val log: (String) -> Unit = {}) {
    private val seq = java.util.concurrent.atomic.AtomicInteger()

    data class Result(val rc: Int, val out: String) {
        val ok get() = rc == 0
    }

    /** 執行一段 shell 指令，回傳 exit code 與輸出（stdout+stderr）。沒看到結尾標記時 rc = -1。 */
    fun sh(cmd: String, timeoutMs: Long = 30000): Result {
        val wrapped = "( $cmd\n) 2>&1; __r=\$?; echo; echo $MARK\$__r"
        if (conn.fitsOpen("shell:$wrapped")) return parse(conn.shell(wrapped, timeoutMs))
        // v0.6：指令比 adbd 的 maxdata 長（AGNOS 18.4 的舊 adbd 只收 4096 bytes）。
        // 改成先用 sync 把指令推成 /tmp 底下的暫存檔（sync 會切成小段），再用一行短指令在子 shell 裡 source 它，
        // 跑完就刪。放 /tmp（開機清空）不放 /data，唯讀檢查也不會在 /data 留下東西。
        val path = "/tmp/c4i-cmd-${System.currentTimeMillis()}-${seq.incrementAndGet()}.sh"
        push(path, cmd.toByteArray(Charsets.UTF_8), "600".toInt(8))
        log("-- 指令 ${cmd.toByteArray(Charsets.UTF_8).size} bytes 超過 adbd 上限 ${conn.maxData}，改用暫存檔 $path 執行")
        val short = "( . $path\n) 2>&1; __r=\$?; rm -f $path; echo; echo $MARK\$__r"
        return parse(conn.shell(short, timeoutMs))
    }

    /** 唯讀查詢用：執行後直接回傳輸出（不看 exit code）。 */
    fun text(cmd: String, timeoutMs: Long = 30000): String = sh(cmd, timeoutMs).out

    fun push(path: String, data: ByteArray, mode: Int = "644".toInt(8)) {
        AdbSync(conn).use { it.push(path, data, mode) }
        log("-- 已推送 $path（${data.size} bytes）")
    }

    fun pull(path: String): ByteArray = AdbSync(conn).use { it.pull(path) }

    /** 把 assets/c4i 底下的腳本推到 C4 的 /data/c4i/（可執行）。 */
    fun deployScripts(assets: AssetSource, root: String = C4I) {
        val r = sh("mkdir -p $root/helper $root/backup && chmod 755 $root $root/helper")
        if (!r.ok) throw AdbException("無法建立 $root：${r.out.trim()}")
        for (name in SCRIPTS) push("$root/$name", assets.read("c4i/$name"), "755".toInt(8))
    }

    companion object {
        const val C4I = "/data/c4i"
        const val MARK = "__C4RC="
        /** 推到 C4 的腳本（assets/c4i/ 底下的相對路徑）。preflight.sh 不推，直接當指令送。 */
        val SCRIPTS = listOf(
            "common.sh", "install.sh", "switch.sh", "restore.sh",
            "c4i_agnos_check.py", "c4i_agnos_flash.sh", "c4i_agnos_devcheck.sh", "agnos_swap.sh", "helper/adbwatch.sh",
            "c4i_launch.sh", "c4i_slot_clear.sh",
        )

        fun parse(raw: String): Result {
            val idx = raw.lastIndexOf(MARK)
            if (idx < 0) return Result(-1, raw)
            val rc = raw.substring(idx + MARK.length).trim().takeWhile { it.isDigit() || it == '-' }.toIntOrNull() ?: -1
            var out = raw.substring(0, idx)
            // 去掉我們自己加的那個空行
            out = out.removeSuffix("\n").removeSuffix("\r")
            return Result(rc, out)
        }

        /** 用單引號包起來給 shell（job.env 等用）。 */
        fun q(s: String): String = "'" + s.replace("'", "'\\''") + "'"
    }
}
