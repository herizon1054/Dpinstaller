package tw.c4tools.installer.c4
import tw.c4tools.installer.L

/**
 * v0.9：依機型處理。型號取自裝置樹 /sys/firmware/devicetree/base/model，
 * 和 openpilot 一樣取「comma 」後面的字（common/hardware/comma/hardware.py get_device_type）。
 *   tici = comma 3（C3）、tizi = comma 3X（C3X）、mici = comma 4（C4）
 * 認不得的型號一律停止，不猜。
 */
enum class DeviceModel(val code: String, val product: String, val short: String) {
    TICI("tici", "comma 3", "C3"),
    TIZI("tizi", "comma 3X", "C3X"),
    MICI("mici", "comma 4", "C4");

    /** 裝置樹裡的完整型號字串，例如「comma tizi」 */
    val dtModel get() = "comma $code"
    /** v0.11（Merlin 要求）：畫面上的名稱「C3 TICI」「C3X TIZI」「C4 MICI」 */
    val tag get() = "$short ${code.uppercase()}"
    /** 給畫面和報告用（v0.11 起和 [tag] 相同） */
    val label get() = tag
    /** 這支 App 實測過的機型 */
    val tested get() = this == MICI

    companion object {
        fun fromDt(model: String): DeviceModel? {
            val s = model.trim('\u0000', ' ', '\n', '\r', '\t')
            if (!s.startsWith("comma ")) return null
            val code = s.removePrefix("comma ").trim()
            return entries.firstOrNull { it.code == code }
        }

        /** openpilot 官方 installer 的 release 分支轉換（selfdrive/ui/installer/installer.cc branchMigration，2026-12 master）。 */
        private val TICI_PREBUILT = setOf("release3", "release-tici", "release3-staging", "nightly", "nightly-dev")

        fun officialMigration(branch: String, dev: DeviceModel): String = when (dev) {
            TICI -> when {
                branch in TICI_PREBUILT -> "release-tici"
                branch == "master" -> "master-tici"
                else -> branch
            }
            TIZI -> when (branch) { "release3" -> "release-tizi"; "release3-staging" -> "release-tizi-staging"; else -> branch }
            MICI -> when (branch) { "release3" -> "release-mici"; "release3-staging" -> "release-mici-staging"; else -> branch }
        }

        /** 分支名稱裡寫明的機型（例如 release-mici、master-tici、xxx-c3x）；沒寫就是 null。 */
        fun branchModel(branch: String): DeviceModel? {
            val b = branch.lowercase()
            val hits = entries.filter { Regex("(^|[^a-z])${it.code}([^a-z]|$)").containsMatchIn(b) }
            return hits.singleOrNull()
        }
    }
}

/** 目前接著的機型（連上並做完安裝前檢查後才有）。畫面和訊息用它的簡稱，例如「C3X」。 */
object Dev {
    @Volatile var model: DeviceModel? = null
    /** v0.11：C3 TICI / C3X TIZI / C4 MICI；還沒連上或型號都不相符時是「OP」 */
    val n: String get() = model?.tag ?: "OP"
    /** 裝置樹型號字串：comma tici / comma tizi / comma mici */
    val dt: String get() = model?.dtModel ?: L.t("這台的型號", "This unit's model")
    /** comma 3 / comma 3X / comma 4 */
    val product: String get() = model?.product ?: L.t("這台裝置", "This device")
}

/** 分支轉換的結果：用哪個分支，和要顯示的說明。 */
data class BranchChoice(val branch: String, val notes: List<String>, val warnings: List<String>)

object BranchPolicy {
    /**
     * 依機型決定實際要裝的分支：
     * - 照官方 installer 轉換（release3 → release-tizi 等）；轉換後的分支在 repo 裡存在才換，不存在就照原本的裝並提醒。
     * - 分支名稱寫明是別的機型（例如在 C3X 上選 release-mici）→ 提醒，不擋（fork 的分支名稱不一定照官方慣例）。
     */
    fun choose(branch: String, dev: DeviceModel?, exists: (String) -> Boolean): BranchChoice {
        if (dev == null) return BranchChoice(branch, emptyList(), listOf(L.t("還不知道這台的機型，分支照你選的裝，不做轉換", "Don't know this unit's model yet; installing the branch as chosen, with no conversion")))
        val notes = ArrayList<String>(); val warns = ArrayList<String>()
        var b = branch
        val m = DeviceModel.officialMigration(branch, dev)
        if (m != branch) {
            if (exists(m)) { b = m; notes += L.t("已依 ${dev.label} 轉換分支：$branch → $m（和官方安裝程式相同）", "Branch converted for ${dev.label}: $branch -> $m (same as the official installer)") }
            else warns += L.t("官方安裝程式在 ${dev.label} 會把 $branch 換成 $m，但這個 repo 沒有 $m，照 $branch 裝", "The official installer turns $branch into $m on ${dev.label}, but this repo has no $m, so installing $branch")
        }
        val bm = DeviceModel.branchModel(b)
        if (bm != null && bm != dev) warns += L.t("分支「$b」看名稱是給 ${bm.label} 的，這台是 ${dev.label}。請確認這個分支支援這台", "Branch \"$b\" looks like it's for ${bm.label} by its name, but this unit is ${dev.label}. Please confirm this branch supports this unit")
        return BranchChoice(b, notes, warns)
    }
}
