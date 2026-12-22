package com.slideindex.app.widget

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.slideindex.app.R
import com.slideindex.app.overlay.OverlayPanelTheme
import kotlin.math.roundToInt

/** 底部入口和卡片内覆盖层分开挂载，让列表不受页脚裁切，也不抢横向切页手势。 */
internal class WidgetPanelPageSwitcher(
    private val context: Context,
    private val onSelectPage: (String) -> Unit,
) {
    private val density = context.resources.displayMetrics.density
    val footer = FrameLayout(context)
    val overlay = FrameLayout(context)
    private val capsule = LinearLayout(context)
    private val title = TextView(context)
    private val arrow = TextView(context)
    private val menu = ScrollView(context)
    private val rows = LinearLayout(context)
    private data class Entry(val id: Long, val name: String)
    private var entries = emptyList<Entry>()
    private var currentId: Long? = null
    /** 上游的「调整布局」模式会临时点阵化网格；期间页切换不可用，避免草稿跨页提交。 */
    private var hiddenByAdjustMode = false

    init {
        title.apply {
            textSize = 12.5f
            gravity = Gravity.CENTER
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }
        arrow.apply { text = "▾"; textSize = 12.5f }
        capsule.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(11f), 0, dp(11f), 0)
            minimumWidth = dp(64f)
            isFocusable = true
            addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(arrow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(5f)
            })
            setOnClickListener { showMenu() }
        }
        footer.visibility = View.GONE
        footer.addView(capsule, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(CAPSULE_HEIGHT_DP), Gravity.CENTER))
        overlay.apply {
            visibility = View.GONE
            // 高于编辑按钮；没展开时为 GONE，不参与触摸分发。
            translationZ = dp(8f).toFloat()
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setOnClickListener { dismissMenu() }
        }
        rows.orientation = LinearLayout.VERTICAL
        rows.setPadding(dp(6f), dp(6f), dp(6f), dp(6f))
        menu.apply {
            isClickable = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(rows, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            clipToOutline = true
        }
        overlay.addView(menu, FrameLayout.LayoutParams(dp(200f), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = dp(10f)
            bottomMargin = dp(CAPSULE_HEIGHT_DP + FOOTER_INSET_DP + 6f)
        })
    }

    fun update(pages: List<WidgetPanelPage>, index: Int) {
        val next = pages.mapIndexed { i, page ->
            Entry(page.id, page.name.ifBlank { context.getString(R.string.widget_panel_page_default_name, i + 1) })
        }
        val nextId = next.getOrNull(index)?.id
        if (next != entries || currentId != nextId) dismissMenu()
        entries = next
        currentId = nextId
        footer.visibility = if (entries.size > 1 && !hiddenByAdjustMode) View.VISIBLE else View.GONE
        val name = next.getOrNull(index)?.name.orEmpty()
        title.text = name
        title.maxWidth = dp(118f)
        capsule.contentDescription = "${context.getString(R.string.quick_launcher_panel_switch)}: $name"
        val dark = OverlayPanelTheme.isDarkTheme(context)
        val ink = if (dark) Color.WHITE else 0xE61C1C1E.toInt()
        title.setTextColor(ink)
        arrow.setTextColor(ink)
        capsule.background = ripple(
            if (dark) 0x28FFFFFF else 0x16000000,
            if (dark) 0x23FFFFFF else 0x10000000,
            14f,
            dark,
        )
    }

    fun setHiddenByAdjustMode(hidden: Boolean) {
        if (hiddenByAdjustMode == hidden) return
        hiddenByAdjustMode = hidden
        if (hidden) dismissMenu()
        footer.visibility = if (!hidden && entries.size > 1) View.VISIBLE else View.GONE
    }

    /** 返回、点外或选页时只关闭这一层。 */
    fun dismissMenu(): Boolean {
        if (overlay.visibility != View.VISIBLE) return false
        overlay.visibility = View.GONE
        rows.removeAllViews()
        return true
    }

    private fun showMenu() {
        if (entries.size <= 1) return
        val dark = OverlayPanelTheme.isDarkTheme(context)
        val accent = OverlayPanelTheme.colors(context).accent
        val ink = if (dark) Color.WHITE else 0xE61C1C1E.toInt()
        menu.background = shape(if (dark) 0xF2262628.toInt() else 0xF6FCFCFE.toInt(), if (dark) 0x2DFFFFFF else 0x16000000, 14f)
        // 同一个覆盖层内用标准 ScrollView，长列表可滚动且点击不会穿透到内容区。
        val params = menu.layoutParams as FrameLayout.LayoutParams
        params.width = minOf(dp(200f), (footer.width - dp(8f)).coerceAtLeast(1))
        menu.layoutParams = params
        rows.removeAllViews()
        entries.forEach { entry ->
            val active = entry.id == currentId
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10f), 0, dp(10f), 0)
                isFocusable = true
                isSelected = active
                contentDescription = entry.name
                background = ripple(if (active) (accent and 0x00FFFFFF) or 0x23000000 else Color.TRANSPARENT, 0, 8f, dark)
                addView(TextView(context).apply {
                    text = if (active) "✓" else ""
                    textSize = 13f
                    setTextColor(accent)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(dp(20f), ViewGroup.LayoutParams.WRAP_CONTENT))
                addView(TextView(context).apply {
                    text = entry.name
                    textSize = 13f
                    isSingleLine = true
                    ellipsize = TextUtils.TruncateAt.END
                    setTextColor(if (active) accent else ink)
                    if (active) typeface = Typeface.DEFAULT_BOLD
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                setOnClickListener {
                    performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                    dismissMenu()
                    if (!active) onSelectPage(entry.id.toString())
                }
            }
            rows.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(38f)))
        }
        menu.scrollTo(0, 0)
        overlay.visibility = View.VISIBLE
        capsule.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
    }

    private fun ripple(fill: Int, border: Int, radius: Float, dark: Boolean) = RippleDrawable(
        ColorStateList.valueOf(if (dark) 0x3CFFFFFF else 0x1E000000),
        shape(fill, border, radius),
        shape(Color.WHITE, 0, radius),
    )

    private fun shape(fill: Int, border: Int, radius: Float) = GradientDrawable().apply {
        cornerRadius = radius * density
        setColor(fill)
        if (border != 0) setStroke(dp(0.75f).coerceAtLeast(1), border)
    }

    private fun dp(value: Float) = (value * density).roundToInt()

    companion object {
        private const val CAPSULE_HEIGHT_DP = 24f
        private const val FOOTER_INSET_DP = 2f
        const val FOOTER_HEIGHT_DP = CAPSULE_HEIGHT_DP + 2 * FOOTER_INSET_DP
        // 窗口尺寸已经计入一次面板底部内边距，多页时把它并入页脚，不重复计入。
        const val EXTRA_PANEL_HEIGHT_DP = FOOTER_HEIGHT_DP - WidgetPanelLayoutMetrics.DEFAULT_PANEL_PADDING_DP
    }
}
