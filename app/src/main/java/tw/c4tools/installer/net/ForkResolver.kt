package tw.c4tools.installer.net
import tw.c4tools.installer.L

import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONArray

/**
 * 在手機上直接查 GitHub（不經 C4），讓使用者在動 C4 之前就知道（設計文件 §6、§8、§15.2、§15.5）：
 * - 分支存不存在、目標 commit（`info/refs?service=git-upload-pack`，不吃 GitHub API 的次數限制）
 * - fork 需要的 AGNOS 版本（`launch_env.sh`）、manifest、要下載多少（HEAD 每個映像）
 * - 有沒有 `prebuilt`（沒有的話第一次開機要編譯）
 */
class ForkResolver(private val http: Http = Http()) {

    data class Target(
        val url: String,          // git clone 用的網址
        val owner: String,        // GitHub 才有
        val repo: String,
        val branch: String?,      // 使用者輸入裡有分支才有
        val notes: List<String>,  // 解析時的說明（v0.9：分支轉換改在選好分支、知道機型後做，見 c4/DeviceModel.kt BranchPolicy）
    ) {
        val isGithub get() = owner.isNotEmpty()
    }

    data class Ref(val name: String, val sha: String)

    data class AgnosInfo(
        val version: String,
        val manifestPath: String,
        val partitions: List<String>,
        val downloadBytes: Long,      // 壓縮後下載量（HEAD 加總）；-1 = 查不到
        val uncompressedBytes: Long,
        val problems: List<String>,   // 違反 §15.5 安全規則的項目
    )

    data class Resolved(
        val target: Target,
        val branch: String,
        val sha: String,
        val agnosVersion: String,     // 空字串 = 讀不到
        val prebuilt: Boolean?,       // null = 查不到
        val agnos: AgnosInfo?,
        val warnings: List<String>,
    )

    // ------------------------------------------------------------------ 輸入解析

    fun parseInput(input: String): Target {
        var t = input.trim().removeSuffix("/")
        val notes = ArrayList<String>()
        t = t.removePrefix("https://").removePrefix("http://")
        if (t.startsWith("installer.comma.ai/")) {
            t = t.removePrefix("installer.comma.ai/")
            notes += L.t("installer.comma.ai 網址：依官方慣例對應到 GitHub 的 <使用者>/openpilot", "installer.comma.ai URL: maps to GitHub <user>/openpilot by official convention")
            return userBranch(t, notes)
        }
        if (t.startsWith("github.com/")) {
            val segs = t.removePrefix("github.com/").split('/')
            if (segs.size < 2) throw IllegalArgumentException(L.t("GitHub 網址要有「使用者/repo」", "A GitHub URL needs \"user/repo\""))
            val owner = segs[0]
            val repo = segs[1].removeSuffix(".git")
            var branch: String? = null
            if (segs.size >= 4 && segs[2] == "tree") branch = segs.drop(3).joinToString("/")
            return Target("https://github.com/$owner/$repo.git", owner, repo, branch, notes)
        }
        if (t.contains("://") || t.endsWith(".git")) {
            return Target(input.trim(), "", "", null, listOf(L.t("不是 GitHub 網址：無法事先查 AGNOS 版本", "Not a GitHub URL: can't look up the AGNOS version in advance")))
        }
        return userBranch(t, notes)
    }

    private fun userBranch(t: String, notes: MutableList<String>): Target {
        val segs = t.split('/')
        if (segs.isEmpty() || segs[0].isBlank()) throw IllegalArgumentException(L.t("請輸入「使用者/分支」，例如 commaai/release3", "Enter \"user/branch\", e.g. commaai/release3"))
        if (!OWNER_RE.matches(segs[0])) throw IllegalArgumentException(L.t("使用者名稱不正確：${segs[0]}", "Invalid username: ${segs[0]}"))
        val owner = segs[0]
        val branch = if (segs.size >= 2) segs.drop(1).joinToString("/") else null
        notes += L.t("對應到 https://github.com/$owner/openpilot.git", "Maps to https://github.com/$owner/openpilot.git")
        return Target("https://github.com/$owner/openpilot.git", owner, "openpilot", branch, notes)
    }

    // ------------------------------------------------------------------ 查 GitHub

    /** 列出所有分支與 commit（git smart-HTTP 的廣告，不吃 API 次數限制）。 */
    fun listBranches(cloneUrl: String): List<Ref> {
        val u = cloneUrl.removeSuffix("/").let { if (it.endsWith(".git")) it else "$it.git" } + "/info/refs?service=git-upload-pack"
        val (code, body) = http.get(u)
        if (code == 404 || code == 401) throw IllegalArgumentException(L.t("找不到這個 repo（HTTP $code）", "Repo not found (HTTP $code)"))
        if (code != 200) throw IllegalStateException(L.t("查詢分支失敗（HTTP $code）", "Branch lookup failed (HTTP $code)"))
        return parseAdvertisement(body).filter { it.name.startsWith("refs/heads/") }
            .map { Ref(it.name.removePrefix("refs/heads/"), it.sha) }
    }

    /**
     * v0.16（Merlin：分支查詢依更新日期排序、旁邊列日期）：一次查出每個分支最後一個 commit 的時間。
     * 用 git smart-HTTP v2 的 fetch，只要每個分支頂端那一個 commit（deepen 1、filter tree:0，不含檔案），
     * 一個請求、通常幾十 KB，也不吃 GitHub API 次數限制。回傳 sha → committer 時間（epoch 秒）。
     * 查不到（伺服器不支援、網路問題）就回傳空的，清單照舊顯示、只是沒有日期。
     */
    fun branchDates(cloneUrl: String, refs: List<Ref>, max: Int = 400): Map<String, Long> {
        val wants = refs.map { it.sha }.distinct().take(max)
        if (wants.isEmpty()) return emptyMap()
        val u = cloneUrl.removeSuffix("/").let { if (it.endsWith(".git")) it else "$it.git" } + "/git-upload-pack"
        val req = buildFetchRequest(wants)
        val (code, body) = http.post(u, "application/x-git-upload-pack-request", mapOf(
            "Git-Protocol" to "version=2", "Accept" to "application/x-git-upload-pack-result"), req)
        if (code != 200) throw IllegalStateException(L.t("查詢更新日期失敗（HTTP $code）", "Update-date lookup failed (HTTP $code)"))
        val pack = extractPack(body)
        return commitTimes(parsePack(pack))
    }

    fun resolve(target: Target, branch: String, refs: List<Ref>): Resolved {
        val warnings = ArrayList<String>()
        val ref = refs.firstOrNull { it.name == branch }
            ?: throw IllegalArgumentException(L.t("分支「$branch」不存在。", "Branch \"$branch\" doesn't exist.") + similar(branch, refs).let { if (it.isEmpty()) "" else L.t("相近的分支：${it.joinToString()}", "Similar branches: ${it.joinToString()}") })
        if (!target.isGithub) return Resolved(target, branch, ref.sha, "", null, null, listOf(L.t("不是 GitHub：無法事先確認 AGNOS 版本，下載完成後在裝置上檢查", "Not GitHub: can't confirm the AGNOS version in advance; it's checked on the device after downloading")))
        val launchEnv = raw(target, ref.sha, "launch_env.sh")
        val agnosVersion = launchEnv?.let { AGNOS_RE.find(it)?.groupValues?.get(1) } ?: ""
        if (agnosVersion.isEmpty()) warnings += L.t("讀不到 launch_env.sh 的 AGNOS_VERSION", "Couldn't read AGNOS_VERSION from launch_env.sh")
        val prebuilt = http.status("https://raw.githubusercontent.com/${target.owner}/${target.repo}/${ref.sha}/prebuilt").let {
            when (it) { 200 -> true; 404 -> false; else -> null }
        }
        val agnos = try { agnosInfo(target, ref.sha) } catch (e: Exception) {
            warnings += L.t("讀不到 AGNOS manifest：${e.message}", "Couldn't read the AGNOS manifest: ${e.message}"); null
        }
        return Resolved(target, branch, ref.sha, agnosVersion, prebuilt, agnos, warnings)
    }

    /** 讀 fork 的 launch_chffrplus.sh 找 MANIFEST，讀 manifest，HEAD 每個映像取得下載量。 */
    fun agnosInfo(target: Target, sha: String, headSizes: Boolean = true): AgnosInfo {
        val lc = raw(target, sha, "launch_chffrplus.sh") ?: throw IllegalStateException(L.t("沒有 launch_chffrplus.sh", "No launch_chffrplus.sh"))
        var path = MANIFEST_RE.find(lc)?.groupValues?.get(1) ?: DEFAULT_MANIFEST
        var text = raw(target, sha, path) ?: throw IllegalStateException(L.t("找不到 $path", "$path not found"))
        // GitHub raw 對 symlink 回傳的是連結目標的路徑文字
        var hops = 0
        while (!text.trimStart().startsWith("[") && hops++ < 3) {
            val link = text.trim()
            if (link.contains('\n') || link.length > 200) throw IllegalStateException(L.t("$path 不是 JSON", "$path is not JSON"))
            path = normalize(path.substringBeforeLast('/', "") + "/" + link)
            text = raw(target, sha, path) ?: throw IllegalStateException(L.t("找不到 $path", "$path not found"))
        }
        val arr = JSONArray(text)
        val names = ArrayList<String>()
        val problems = ArrayList<String>()
        var total = 0L
        var dl = 0L
        for (i in 0 until arr.length()) {
            val p = arr.getJSONObject(i)
            val name = p.optString("name")
            names += name
            if (name !in ALLOWED) problems += L.t("$name 不在允許清單", "$name is not in the allow list")
            if (!p.optBoolean("has_ab", false)) problems += L.t("$name 沒有 A/B", "$name has no A/B")
            val url = p.optString("url")
            if (!url.startsWith("https://")) problems += L.t("$name 的網址不是 https", "$name's URL is not https")
            total += p.optLong("size", 0)
            if (headSizes && dl >= 0) {
                val len = try { http.contentLength(url) } catch (_: Exception) { -1L }
                dl = if (len < 0) -1 else dl + len
            }
        }
        return AgnosInfo("", path, names, if (headSizes) dl else -1, total, problems)
    }

    private fun raw(t: Target, ref: String, path: String): String? {
        val (code, body) = http.get("https://raw.githubusercontent.com/${t.owner}/${t.repo}/$ref/$path")
        return if (code == 200) String(body, Charsets.UTF_8) else null
    }

    companion object {
        val OWNER_RE = Regex("^[A-Za-z0-9](?:[A-Za-z0-9-]{0,38})$")
        val AGNOS_RE = Regex("AGNOS_VERSION=\"([^\"]+)\"")
        val MANIFEST_RE = Regex("MANIFEST=\"\\\$DIR/([^\"]+)\"")
        const val DEFAULT_MANIFEST = "system/hardware/tici/agnos.json"
        val ALLOWED = setOf("xbl", "xbl_config", "abl", "aop", "devcfg", "boot", "system")

        /** 解析 git smart-HTTP 的 ref 廣告（pkt-line）。 */
        fun parseAdvertisement(body: ByteArray): List<Ref> {
            val out = ArrayList<Ref>()
            var i = 0
            while (i + 4 <= body.size) {
                val len = String(body, i, 4, Charsets.US_ASCII).toIntOrNull(16) ?: break
                if (len == 0) { i += 4; continue }
                if (len < 4 || i + len > body.size) break
                var line = String(body, i + 4, len - 4, Charsets.UTF_8)
                i += len
                line = line.substringBefore('\u0000').trimEnd('\n')
                if (line.startsWith("#")) continue
                val sp = line.indexOf(' ')
                if (sp != 40) continue
                out += Ref(line.substring(41), line.substring(0, 40))
            }
            return out
        }

        // ------------------------------------------------------------ v0.16：分支更新日期

        private fun pktLine(s: String): ByteArray { val b = s.toByteArray(Charsets.UTF_8); return "%04x".format(b.size + 4).toByteArray() + b }

        /** protocol v2 的 fetch 請求：只要每個 want 本身（deepen 1），不要 tree / 檔案（filter tree:0）。 */
        fun buildFetchRequest(wants: List<String>): ByteArray {
            val o = ByteArrayOutputStream()
            o.write(pktLine("command=fetch\n")); o.write(pktLine("agent=c4installer/2\n")); o.write("0001".toByteArray())
            o.write(pktLine("no-progress\n")); o.write(pktLine("deepen 1\n")); o.write(pktLine("filter tree:0\n"))
            for (w in wants) o.write(pktLine("want $w\n"))
            o.write(pktLine("done\n")); o.write("0000".toByteArray())
            return o.toByteArray()
        }

        /** 從 v2 回應裡取出 packfile（side-band 1 的資料）。伺服器錯誤（ERR / band 3）丟例外。 */
        fun extractPack(body: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            var i = 0; var inPack = false
            while (i + 4 <= body.size) {
                val len = String(body, i, 4, Charsets.US_ASCII).toIntOrNull(16) ?: throw IllegalStateException(L.t("回應格式不對", "Bad response format"))
                if (len < 4) { i += 4; continue }            // flush / delim / response-end
                if (i + len > body.size) throw IllegalStateException(L.t("回應被截斷", "Response truncated"))
                if (!inPack) {
                    val line = String(body, i + 4, len - 4, Charsets.UTF_8).trimEnd('\n')
                    if (line.startsWith("ERR ")) throw IllegalStateException(L.t("伺服器：", "Server: ") + line.removePrefix("ERR "))
                    if (line == "packfile") inPack = true
                } else {
                    when (body[i + 4].toInt()) {
                        1 -> out.write(body, i + 5, len - 5)
                        3 -> throw IllegalStateException(L.t("伺服器：", "Server: ") + String(body, i + 5, len - 5, Charsets.UTF_8).trim())
                    }
                }
                i += len
            }
            if (out.size() == 0) throw IllegalStateException(L.t("回應裡沒有 packfile", "No packfile in the response"))
            return out.toByteArray()
        }

        /** 解開 packfile（含 ofs-delta / ref-delta），回傳 sha1 → (型別, 內容)。 */
        fun parsePack(p: ByteArray): Map<String, Pair<Int, ByteArray>> {
            if (p.size < 12 || String(p, 0, 4, Charsets.US_ASCII) != "PACK") throw IllegalStateException(L.t("不是 packfile", "Not a packfile"))
            val n = ((p[8].toInt() and 255) shl 24) or ((p[9].toInt() and 255) shl 16) or ((p[10].toInt() and 255) shl 8) or (p[11].toInt() and 255)
            val byOffset = HashMap<Int, Pair<Int, ByteArray>>()
            val bySha = HashMap<String, Pair<Int, ByteArray>>()
            val pendingRef = ArrayList<Triple<String, ByteArray, Int>>()   // base sha, delta, 自己的 offset
            var pos = 12
            fun put(off: Int, o: Pair<Int, ByteArray>) { byOffset[off] = o; bySha[sha1Of(o.first, o.second)] = o }
            repeat(n) {
                val start = pos
                var c = p[pos++].toInt() and 255
                val type = (c shr 4) and 7
                while (c and 0x80 != 0) c = p[pos++].toInt() and 255
                when (type) {
                    6 -> {
                        c = p[pos++].toInt() and 255
                        var off = (c and 0x7f).toLong()
                        while (c and 0x80 != 0) { c = p[pos++].toInt() and 255; off = ((off + 1) shl 7) or (c and 0x7f).toLong() }
                        val (data, used) = inflate(p, pos); pos += used
                        val base = byOffset[(start - off).toInt()] ?: throw IllegalStateException(L.t("delta 找不到基準物件", "delta base object not found"))
                        put(start, base.first to applyDelta(base.second, data))
                    }
                    7 -> {
                        val baseSha = p.copyOfRange(pos, pos + 20).joinToString("") { "%02x".format(it) }; pos += 20
                        val (data, used) = inflate(p, pos); pos += used
                        pendingRef += Triple(baseSha, data, start)
                    }
                    1, 2, 3, 4 -> { val (data, used) = inflate(p, pos); pos += used; put(start, type to data) }
                    else -> throw IllegalStateException(L.t("未知的物件型別 $type", "Unknown object type $type"))
                }
            }
            var progress = true
            while (pendingRef.isNotEmpty() && progress) {
                progress = false
                val it = pendingRef.iterator()
                while (it.hasNext()) {
                    val (bs, d, off) = it.next()
                    val base = bySha[bs] ?: continue
                    put(off, base.first to applyDelta(base.second, d)); it.remove(); progress = true
                }
            }
            return bySha
        }

        private fun inflate(p: ByteArray, pos: Int): Pair<ByteArray, Int> {
            val inf = java.util.zip.Inflater()
            try {
                inf.setInput(p, pos, p.size - pos)
                val o = ByteArrayOutputStream(); val buf = ByteArray(8192)
                while (!inf.finished()) {
                    val k = inf.inflate(buf)
                    if (k == 0 && (inf.needsInput() || inf.needsDictionary())) throw IllegalStateException(L.t("packfile 資料不完整", "Incomplete packfile data"))
                    o.write(buf, 0, k)
                }
                return o.toByteArray() to inf.bytesRead.toInt()
            } finally { inf.end() }
        }

        fun applyDelta(base: ByteArray, d: ByteArray): ByteArray {
            var i = 0
            fun varint(): Long { var r = 0L; var sh = 0; while (true) { val c = d[i++].toInt() and 255; r = r or ((c and 0x7f).toLong() shl sh); sh += 7; if (c and 0x80 == 0) return r } }
            varint()                                   // 基準大小
            val size = varint().toInt()
            val out = ByteArray(size); var o = 0
            while (i < d.size) {
                val op = d[i++].toInt() and 255
                if (op and 0x80 != 0) {
                    var off = 0L; var len = 0L
                    for (b in 0..3) if (op and (1 shl b) != 0) off = off or ((d[i++].toLong() and 255) shl (8 * b))
                    for (b in 0..2) if (op and (0x10 shl b) != 0) len = len or ((d[i++].toLong() and 255) shl (8 * b))
                    if (len == 0L) len = 0x10000
                    System.arraycopy(base, off.toInt(), out, o, len.toInt()); o += len.toInt()
                } else if (op != 0) {
                    System.arraycopy(d, i, out, o, op); i += op; o += op
                } else throw IllegalStateException(L.t("delta 格式不對", "Bad delta format"))
            }
            if (o != size) throw IllegalStateException(L.t("delta 大小不對", "Bad delta size"))
            return out
        }

        private fun sha1Of(type: Int, data: ByteArray): String {
            val name = when (type) { 1 -> "commit"; 2 -> "tree"; 3 -> "blob"; 4 -> "tag"; else -> "?" }
            val md = java.security.MessageDigest.getInstance("SHA-1")
            md.update("$name ${data.size}\u0000".toByteArray(Charsets.US_ASCII)); md.update(data)
            return md.digest().joinToString("") { "%02x".format(it) }
        }

        /** commit → committer 時間（epoch 秒）。 */
        fun commitTimes(objs: Map<String, Pair<Int, ByteArray>>): Map<String, Long> {
            val out = HashMap<String, Long>()
            for ((sha, o) in objs) {
                if (o.first != 1) continue
                val head = String(o.second, Charsets.UTF_8).substringBefore("\n\n")
                val line = head.lines().firstOrNull { it.startsWith("committer ") } ?: continue
                val t = line.substringAfterLast('>').trim().split(' ').firstOrNull()?.toLongOrNull() ?: continue
                out[sha] = t
            }
            return out
        }

        fun similar(b: String, refs: List<Ref>): List<String> {
            val key = b.lowercase().replace("release3", "release").replace("-", "")
            return refs.map { it.name }.filter { n ->
                val k = n.lowercase().replace("-", "")
                k.contains(key) || key.contains(k) || (key.length >= 4 && k.startsWith(key.take(4)))
            }.take(8)
        }

        fun normalize(p: String): String {
            val out = ArrayList<String>()
            for (s in p.split('/')) when (s) { "", "." -> {}; ".." -> if (out.isNotEmpty()) out.removeAt(out.size - 1); else -> out += s }
            return out.joinToString("/")
        }
    }
}

/** 很小的 HTTP 包裝（HttpURLConnection），測試時可以換掉。 */
open class Http(private val timeoutMs: Int = 15000) {
    open fun get(url: String): Pair<Int, ByteArray> {
        val c = open(url, "GET")
        try {
            val code = c.responseCode
            val s = if (code in 200..299) c.inputStream else c.errorStream
            val bytes = s?.use { input ->
                val bo = ByteArrayOutputStream(); val buf = ByteArray(16384)
                while (true) { val n = input.read(buf); if (n < 0) break; bo.write(buf, 0, n); if (bo.size() > 8 * 1024 * 1024) break }
                bo.toByteArray()
            } ?: ByteArray(0)
            return code to bytes
        } finally { c.disconnect() }
    }

    /** v0.16：git smart-HTTP v2 的 POST（分支更新日期）。回應上限 16 MB。 */
    open fun post(url: String, contentType: String, headers: Map<String, String>, body: ByteArray): Pair<Int, ByteArray> {
        val c = open(url, "POST")
        try {
            c.doOutput = true
            c.setRequestProperty("Content-Type", contentType)
            for ((k, v) in headers) c.setRequestProperty(k, v)
            c.setFixedLengthStreamingMode(body.size)
            c.outputStream.use { it.write(body) }
            val code = c.responseCode
            val s = if (code in 200..299) c.inputStream else c.errorStream
            val bytes = s?.use { input ->
                val bo = ByteArrayOutputStream(); val buf = ByteArray(16384)
                while (true) { val n = input.read(buf); if (n < 0) break; bo.write(buf, 0, n); if (bo.size() > 16 * 1024 * 1024) throw IllegalStateException(L.t("回應太大", "Response too large")) }
                bo.toByteArray()
            } ?: ByteArray(0)
            return code to bytes
        } finally { c.disconnect() }
    }

    open fun status(url: String): Int {
        val c = open(url, "HEAD")
        try { return c.responseCode } finally { c.disconnect() }
    }

    open fun contentLength(url: String): Long {
        val c = open(url, "HEAD")
        try {
            if (c.responseCode !in 200..299) return -1
            return c.getHeaderField("Content-Length")?.toLongOrNull() ?: -1
        } finally { c.disconnect() }
    }

    private fun open(url: String, method: String): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = timeoutMs
        c.readTimeout = timeoutMs
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", "C4Installer/0.31 (git/2)")
        return c
    }
}
