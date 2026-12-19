package tw.c4tools.installer

/**
 * v0.28：跟隨系統語言的雙語字串。MainActivity.onCreate 依手機語言設定 en（非 zh = 英文）。
 * 測試 JVM 不會進 MainActivity，en 預設 false，所以所有 L.t() 在測試裡都回傳中文，265×2 不受影響。
 */
object L {
    @JvmField @Volatile var en = false
    fun t(zh: String, en: String): String = if (this.en) en else zh
}
