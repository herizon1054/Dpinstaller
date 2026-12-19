package tw.c4tools.installer.ui
import tw.c4tools.installer.L

import android.app.Activity
import android.app.AlertDialog
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.text.InputType
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView

/** 不用 XML 版面：用程式碼組畫面的小工具（沿用測試版的做法）。 */
class Ui(private val a: Activity, val root: LinearLayout) {
    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), a.resources.displayMetrics).toInt()

    fun clear() = root.removeAllViews()

    /** v0.24（Merlin：可按的按鈕要有按下回饋）：在圓角範圍內加 ripple 反白。 */
    private fun pressable(v: View, radiusDp: Int) {
        val mask = round(Color.WHITE, radiusDp)
        v.foreground = android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(0x30000000), null, mask)
    }

    /** v0.24：把後面的內容頂到底部（配合 ScrollView fillViewport）。 */
    fun spacerFill() { root.addView(View(a), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)) }

    fun title(t: String): TextView = text(t, 22f, bold = true).also { it.setPadding(dp(4), dp(6), 0, dp(6)) }
    fun h2(t: String): TextView = text(t, 16f, bold = true).also { it.setPadding(0, dp(8), 0, dp(3)) }
    fun p(t: String, color: Int? = null, size: Float = 14f): TextView = text(t, size).also { if (color != null) it.setTextColor(color) }
    fun small(t: String): TextView = text(t, 12f).also { it.setTextColor(MUTED) }

    // ---------------------------------------------------------------- v0.19 版面（Merlin 指定參考 opview 的版型；淡灰底、白卡片）

    private fun round(color: Int, radiusDp: Int, strokeColor: Int? = null) = android.graphics.drawable.GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radiusDp).toFloat()
        if (strokeColor != null) setStroke(dp(1), strokeColor)
    }

    /** 標題列：左邊大標題，右邊可放一顆膠囊按鈕。 */
    fun header(t: String, pill: String? = null, onPill: () -> Unit = {}): TextView {
        val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL }
        val tv = TextView(a).apply {
            text = t; setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f); setTypeface(typeface, Typeface.BOLD); setTextColor(TEXT)
            setPadding(dp(4), dp(6), dp(8), dp(6))
        }
        row.addView(tv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (pill != null) {
            val b = TextView(a).apply {
                text = pill; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); setTextColor(TEXT)
                background = round(CARD, 20, STROKE); setPadding(dp(12), dp(6), dp(12), dp(6))
                isClickable = true; setOnClickListener(guard { onPill() }); pressable(this, 20)
            }
            row.addView(b)
        }
        root.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return tv
    }

    /** 白色圓角卡片（淡灰頁面上）；回傳卡片裡面用的 Ui。 */
    fun card(): Ui {
        val c = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; background = round(CARD, 18)
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }
        root.addView(c, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4); bottomMargin = dp(4) })
        return Ui(a, c)
    }

    /** 小外框標籤（例如「讀取中」「已連線」）；放在一行文字後面。 */
    fun tagRow(t: String, tag: String, tagColor: Int = TEXT): TextView {
        val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL }
        val tv = TextView(a).apply { text = t; setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f); setTypeface(typeface, Typeface.BOLD); setTextColor(TEXT) }
        row.addView(tv)
        val tg = TextView(a).apply {
            text = tag; setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); setTextColor(tagColor)
            background = round(Color.TRANSPARENT, 12, tagColor); setPadding(dp(8), dp(2), dp(8), dp(2))
        }
        row.addView(tg, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(10) })
        root.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(6) })
        return tg
    }

    class Tile(val icon: String, val label: String, val sub: String? = null, val wide: Boolean = false,
               val iconColor: Int = TEXT, val enabled: Boolean = true, val onClick: () -> Unit)

    /** v0.20：圓形外框圖標。icon = DOC 時畫文件圖案（儲存報告），其他用符號。 */
    private fun iconCircle(icon: String, color: Int): View {
        val f = android.widget.FrameLayout(a)
        f.background = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(Color.TRANSPARENT); setStroke(dp(2), color)
        }
        f.setPadding(dp(4), dp(4), dp(4), dp(4))   // v0.24：圓圈放大、圖標不貼框
        val center = android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, android.view.Gravity.CENTER)
        if (icon == DOC) {
            val iv = android.widget.ImageView(a)
            iv.setImageDrawable(DocIcon(color, dp(2).toFloat()))
            f.addView(iv, android.widget.FrameLayout.LayoutParams(dp(22), dp(26), android.view.Gravity.CENTER))
        } else {
            f.addView(TextView(a).apply {
                text = icon; setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f); setTextColor(color); gravity = android.view.Gravity.CENTER
                includeFontPadding = false; setPadding(0, 0, 0, 0)
            }, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))   // v0.26：圖標填滿圓圈置中（離開程式的 X 置中）
        }
        return f
    }

    /** 文件圖案：折角的紙 + 三行字。 */
    private class DocIcon(private val color: Int, private val w: Float) : android.graphics.drawable.Drawable() {
        private val pen = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.STROKE; strokeWidth = w; this.color = color
            strokeJoin = android.graphics.Paint.Join.ROUND; strokeCap = android.graphics.Paint.Cap.ROUND
        }
        override fun draw(c: android.graphics.Canvas) {
            val b = bounds
            val l = b.left + w; val t = b.top + w; val r = b.right - w; val btm = b.bottom - w
            val fold = (r - l) * 0.35f
            val path = android.graphics.Path().apply {
                moveTo(l, t); lineTo(r - fold, t); lineTo(r, t + fold); lineTo(r, btm); lineTo(l, btm); close()
                moveTo(r - fold, t); lineTo(r - fold, t + fold); lineTo(r, t + fold)
            }
            c.drawPath(path, pen)
            val x0 = l + (r - l) * 0.22f; val x1 = r - (r - l) * 0.22f
            for (i in 0..2) { val y = t + (btm - t) * (0.48f + i * 0.17f); c.drawLine(x0, y, x1, y, pen) }
        }
        override fun setAlpha(alpha: Int) { pen.alpha = alpha }
        override fun setColorFilter(cf: android.graphics.ColorFilter?) { pen.colorFilter = cf }
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
    }

    /** 首頁風格的大方塊按鈕：wide 佔整行，其他兩個一排。 */
    /** perRow：一排幾個（首頁 v0.20 用 3 個、較矮，讓首頁一屏放完）。 */
    /** v0.25（Merlin：統一風格）：圖標固定在前（左），文字在剩餘空間置中；半寬卡文字換行也不會讓圖標位移。 */
    fun tiles(list: List<Tile>, perRow: Int = 2) {
        var row: LinearLayout? = null
        for (t in list) {
            val v = LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
                background = round(CARD, 16); setPadding(dp(12), dp(10), dp(12), dp(10))
                minimumHeight = dp(64)
                isClickable = t.enabled; alpha = if (t.enabled) 1f else 0.4f
                if (t.enabled) { setOnClickListener(guard { t.onClick() }); pressable(this, 16) }
            }
            v.addView(iconCircle(t.icon, t.iconColor), LinearLayout.LayoutParams(dp(36), dp(36)))   // 固定在前
            val txt = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; gravity = android.view.Gravity.CENTER }
            txt.addView(TextView(a).apply { text = t.label; setTextSize(TypedValue.COMPLEX_UNIT_SP, if (t.wide) 15f else 13f); setTypeface(typeface, Typeface.BOLD); setTextColor(TEXT); gravity = android.view.Gravity.CENTER; maxLines = if (t.wide) 2 else 1; if (!t.wide) ellipsize = android.text.TextUtils.TruncateAt.END })
            if (t.sub != null) txt.addView(TextView(a).apply { text = t.sub; setTextSize(TypedValue.COMPLEX_UNIT_SP, if (t.wide) 12f else 11f); setTextColor(MUTED); gravity = android.view.Gravity.CENTER; setPadding(0, dp(1), 0, 0) })
            v.addView(txt, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(8) })
            if (t.wide) {
                row = null
                root.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4); bottomMargin = dp(4) })
            } else {
                val r = row ?: LinearLayout(a).apply {
                    orientation = LinearLayout.HORIZONTAL; weightSum = perRow.toFloat()
                }.also {
                    root.addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4); bottomMargin = dp(4) })
                    row = it
                }
                r.addView(v, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { if (r.childCount > 0) leftMargin = dp(10) })
                if (r.childCount == perRow) row = null
            }
        }
    }

    /** v0.22（Merlin：離開程式改矮、寬、圖標與文字同一行）：整行按鈕，小圓框圖標＋文字並排。 */
    fun wideBar(icon: String, label: String, iconColor: Int = TEXT, onClick: () -> Unit) {
        val row = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
            background = round(CARD, 16); setPadding(dp(12), dp(6), dp(12), dp(6))
            minimumHeight = dp(52)
            isClickable = true; setOnClickListener(guard { onClick() }); pressable(this, 16)
        }
        row.addView(iconCircle(icon, iconColor), LinearLayout.LayoutParams(dp(32), dp(32)))   // 固定在前
        row.addView(TextView(a).apply {
            text = label; setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f); setTypeface(typeface, Typeface.BOLD)
            setTextColor(TEXT); gravity = android.view.Gravity.CENTER
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(8) })
        root.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
    }

    /** v0.12：1.5 秒內只算一次。 */
    private fun guard(f: () -> Unit): (View) -> Unit {
        var last = 0L
        return { _ ->
            val now = android.os.SystemClock.elapsedRealtime()
            if (now - last >= CLICK_GUARD_MS) { last = now; f() }
        }
    }
    fun mono(t: String): TextView = text(t, 10f).also { it.typeface = Typeface.MONOSPACE; it.setTextIsSelectable(true) }

    fun text(t: String, size: Float, bold: Boolean = false): TextView {
        val v = TextView(a)
        v.text = t
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        if (bold) v.setTypeface(v.typeface, Typeface.BOLD)
        v.setPadding(0, dp(3), 0, dp(3))
        v.setLineSpacing(dp(3).toFloat(), 1f)   // v0.25：多行說明行距統一
        v.setTextColor(TEXT)
        root.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return v
    }

    /**
     * v0.13：固定高度、自己可以上下滑動的框（放在整頁的捲動裡也能單獨滑）。
     * 內容變長時，如果原本就在最底下，會跟著捲到底；使用者往上捲在看舊內容時不會被拉回去。
     */
    class Panel(val scroll: android.widget.ScrollView, val body: LinearLayout) {
        var stick = true
            private set

        init {
            scroll.setOnScrollChangeListener { _, _, _, _, _ -> stick = !scroll.canScrollVertically(1) }
            body.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
                if (stick && (bottom - top) != (oldBottom - oldTop)) scroll.post { toBottom() }
            }
        }

        fun toBottom() {
            scroll.scrollTo(0, maxOf(0, body.height - scroll.height + scroll.paddingTop + scroll.paddingBottom))
            stick = true
        }

        fun text(size: Float, monospace: Boolean = false): TextView {
            val v = TextView(scroll.context)
            v.setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
            v.setTextColor(TEXT)
            if (monospace) v.typeface = Typeface.MONOSPACE
            v.setPadding(0, 2, 0, 2)
            body.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            return v
        }
    }

    fun panel(heightDp: Int): Panel {
        val sv = android.widget.ScrollView(a)
        sv.isNestedScrollingEnabled = true   // 讓外層整頁的捲動把滑動交給這個框
        sv.isVerticalScrollBarEnabled = true
        sv.isScrollbarFadingEnabled = false
        sv.background = round(CARD, 16, STROKE)
        sv.setPadding(dp(12), dp(8), dp(12), dp(8))
        val body = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        sv.addView(body, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(sv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(heightDp)).apply { topMargin = dp(4); bottomMargin = dp(4) })
        return Panel(sv, body)
    }

    fun button(t: String, enabled: Boolean = true, onClick: () -> Unit): Button {
        val b = Button(a)
        b.text = t
        b.isAllCaps = false
        b.isEnabled = enabled
        // v0.19：膠囊按鈕（淡灰底、深色字），沒有陰影
        b.stateListAnimator = null
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        b.minHeight = dp(44)
        b.background = round(BTN, 24)
        b.foreground = android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(0x30000000), null, round(Color.WHITE, 24))  // v0.24：按下反白
        b.backgroundTintList = ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()), intArrayOf(BTN_OFF, BTN))
        b.setTextColor(ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()), intArrayOf(DIM, TEXT)))
        // v0.12：同一顆按鈕 1.5 秒內只算一次（v0.10 實測切換按鈕被按兩次），按下後暫時變灰
        var last = 0L
        b.setOnClickListener {
            val now = android.os.SystemClock.elapsedRealtime()
            if (now - last < CLICK_GUARD_MS) return@setOnClickListener
            last = now
            b.isEnabled = false
            b.postDelayed({ b.isEnabled = enabled }, CLICK_GUARD_MS)
            onClick()
        }
        root.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(5); bottomMargin = dp(3) })
        return b
    }

    /**
     * v0.11（Merlin 要求）：會改動裝置、需要確認的動作（降版、切換、刷寫、清除、還原、重開機…）用紅底粗體。
     * v0.19：暗紅底（和圖示同色 #800E13）、白色粗體字（暗紅底上黑字看不清楚）。
     */
    fun danger(t: String, enabled: Boolean = true, onClick: () -> Unit): Button {
        val b = button(t, enabled, onClick)
        b.backgroundTintList = ColorStateList(
            arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(BTN_OFF, DANGER_BG),
        )
        b.setTextColor(ColorStateList(
            arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(DIM, Color.WHITE),
        ))
        b.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        return b
    }

    fun check(t: String, checked: Boolean = false, onChange: (Boolean) -> Unit = {}): CheckBox {
        val c = CheckBox(a)
        c.text = t
        c.isChecked = checked
        c.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)   // v0.25：和內文同級
        c.gravity = android.view.Gravity.TOP            // 換行時方塊對齊第一行
        c.setLineSpacing(dp(3).toFloat(), 1f)
        c.setPadding(dp(6), dp(4), 0, dp(4))
        c.setOnCheckedChangeListener { _, v -> onChange(v) }
        root.addView(c)
        return c
    }

    fun input(hint: String, value: String = ""): EditText {
        val e = EditText(a)
        e.hint = hint
        e.setText(value)
        e.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        e.isSingleLine = true
        root.addView(e, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return e
    }

    fun progress(): ProgressBar {
        val p = ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal)
        p.max = 100
        root.addView(p, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(20)))
        return p
    }

    fun sep() {
        val v = View(a)
        v.setBackgroundColor(STROKE)
        root.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply { topMargin = dp(6); bottomMargin = dp(6) })
    }

    /** 一般確認對話框。 */
    fun confirm(title: String, msg: String, ok: String, onOk: () -> Unit) {
        AlertDialog.Builder(a).setTitle(title).setMessage(msg)
            .setPositiveButton(ok) { _, _ -> onOk() }
            .setNegativeButton(L.t("取消", "Cancel"), null).show()
    }

    fun info(title: String, msg: String) {
        AlertDialog.Builder(a).setTitle(title).setMessage(msg).setPositiveButton(L.t("知道了", "OK"), null).show()
    }

    companion object {
        // v0.19 版面（Merlin：版型參考 opview，顏色以白底／淡灰底為主）
        val BG = Color.rgb(0xF1, 0xF3, 0xF4)
        val CARD = Color.WHITE
        val BTN = Color.rgb(0xE3, 0xE6, 0xEA)
        val BTN_OFF = Color.rgb(0xEE, 0xF0, 0xF2)
        val STROKE = Color.rgb(0xD5, 0xD9, 0xDE)
        val TEXT = Color.rgb(0x1F, 0x23, 0x28)
        val MUTED = Color.rgb(0x5F, 0x63, 0x68)
        val DIM = Color.rgb(0xA0, 0xA4, 0xA8)
        val GREEN = Color.rgb(0x1E, 0x8E, 0x3E)
        val RED = Color.rgb(0xC5, 0x22, 0x1F)
        val ORANGE = Color.rgb(0xB3, 0x5C, 0x00)
        /** v0.20：Tile 的 icon 用這個值時畫文件圖案。 */
        const val DOC = "@doc"
        /** 確認類按鈕的暗紅底（和 App 圖示同色） */
        val DANGER_BG = Color.rgb(0x80, 0x0E, 0x13)
        /** v0.12：同一顆按鈕連按的忽略時間。 */
        const val CLICK_GUARD_MS = 1500L
    }
}
