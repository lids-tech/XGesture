package com.slideindex.app.widget

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.NestedScrollView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.PagerSnapHelper
import androidx.recyclerview.widget.RecyclerView
import com.slideindex.app.R
import com.slideindex.app.di.OverlayDependencies
import com.slideindex.app.service.WidgetConfigureTrampolineActivity
import com.slideindex.app.service.WidgetPickerTrampoline
import com.slideindex.app.settings.AppSettings
import com.slideindex.app.overlay.OverlayGlassForegroundDrawable
import com.slideindex.app.overlay.OverlayMaterialSpec
import com.slideindex.app.overlay.OverlayPanelTheme
import com.slideindex.app.overlay.isBackgroundBlurDrawable
import com.slideindex.app.overlay.setupBackgroundBlur
import kotlin.math.roundToInt

@SuppressLint("ViewConstructor")
class WidgetPopupRootLayout(
    context: Context,
    private val onDismissOutside: () -> Unit,
) : FrameLayout(context) {

    private val density = resources.displayMetrics.density

    internal var cardView: WidgetPopupCardLayout? = null
    internal val guideView = WidgetLayoutGuideView(context)
    internal val topCapsuleView = WidgetEditTopCapsuleView(context)
    internal val rowStepperView = WidgetAdjustRowStepperView(context)

    private val floatingFabBar: LinearLayout
    private val tidyFab: ImageView
    private val addFab: ImageView
    private val undoBar: TextView
    private val statusToastView: TextView
    private val hideToastRunnable = Runnable { statusToastView.visibility = View.GONE }
    private var stackManageSheet: WidgetStackManageSheet? = null
    private var stackRemoveSheet: WidgetStackRemoveSheet? = null

    private val adjustController = WidgetLayoutAdjustController(this)
    private var topInsetPx = (32f * density).roundToInt()
    private var bottomInsetPx = (24f * density).roundToInt()
    private var touchDelegatedToChrome = false
    private val hitRect = Rect()

    val isAdjustLayoutMode: Boolean
        get() = cardView?.isAdjustLayoutMode == true

    val isEditMode: Boolean
        get() = cardView?.isEditMode == true

    init {
        setBackgroundColor(Color.TRANSPARENT)

        val fabSize = (50f * density).roundToInt()
        val tidySize = (44f * density).roundToInt()
        val fabSpacing = (12f * density).roundToInt()

        floatingFabBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
        }
        tidyFab = createFloatingFab(
            iconRes = R.drawable.ic_widget_tidy,
            bgColor = 0xFF10B981.toInt(),
            cornerRadiusDp = 22f,
            contentDescription = context.getString(R.string.widget_panel_tidy),
        ) { cardView?.tidyCurrentPage() }
        floatingFabBar.addView(
            tidyFab,
            LinearLayout.LayoutParams(tidySize, tidySize).apply { marginEnd = fabSpacing },
        )

        addFab = createFloatingFab(
            iconRes = R.drawable.ic_widget_add,
            bgColor = 0xFF3B82F6.toInt(),
            cornerRadiusDp = 16f,
            contentDescription = context.getString(R.string.widget_panel_add_widget),
        ) { cardView?.launchAddWidgetForCurrentPage() }
        floatingFabBar.addView(addFab, LinearLayout.LayoutParams(fabSize, fabSize))

        undoBar = TextView(context).apply {
            text = context.getString(R.string.widget_panel_tidy_undo)
            textSize = 12f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            val hPad = (12f * density).roundToInt()
            val vPad = (7f * density).roundToInt()
            setPadding(hPad, vPad, hPad, vPad)
            background = GradientDrawable().apply {
                cornerRadius = 16f * density
                setColor(0xD9111827.toInt())
            }
            elevation = 6f * density
            visibility = View.GONE
            isClickable = true
            setOnClickListener { cardView?.undoLastTidy() }
        }

        statusToastView = TextView(context).apply {
            textSize = 12f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            val hPad = (14f * density).roundToInt()
            val vPad = (7f * density).roundToInt()
            setPadding(hPad, vPad, hPad, vPad)
            background = GradientDrawable().apply {
                cornerRadius = 16f * density
                setColor(0xD9111827.toInt())
            }
            elevation = 10f * density
            visibility = View.GONE
        }

        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            topInsetPx = bars.top.coerceAtLeast((24f * density).roundToInt())
            bottomInsetPx = bars.bottom.coerceAtLeast((16f * density).roundToInt())
            applyChromeInsets()
            insets
        }
    }

    private fun createFloatingFab(
        iconRes: Int,
        bgColor: Int,
        cornerRadiusDp: Float,
        contentDescription: CharSequence?,
        onClick: () -> Unit,
    ): ImageView = ImageView(context).apply {
        setImageResource(iconRes)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        val pad = (11f * density).roundToInt()
        setPadding(pad, pad, pad, pad)
        background = GradientDrawable().apply {
            cornerRadius = cornerRadiusDp * density
            setColor(bgColor)
        }
        elevation = 8f * density
        this.contentDescription = contentDescription
        setOnClickListener { onClick() }
    }

    /** 统一装配三层视图：guide（底）→ card（中）→ 顶栏胶囊 / 步进器 / 全局 FAB / Toast（顶）。 */
    fun attachCard(card: WidgetPopupCardLayout, cardLp: LayoutParams) {
        removeAllViews()
        cardView = card

        addView(guideView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(card, cardLp)

        val capsuleLp = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            topMargin = topInsetPx + (10f * density).roundToInt()
            marginStart = (16f * density).roundToInt()
            marginEnd = (16f * density).roundToInt()
        }
        addView(topCapsuleView, capsuleLp)

        addView(
            rowStepperView,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.TOP or Gravity.START
            },
        )

        addView(
            floatingFabBar,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.BOTTOM or Gravity.END
                marginEnd = (20f * density).roundToInt()
                bottomMargin = bottomInsetPx + (24f * density).roundToInt()
            },
        )

        addView(
            undoBar,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.BOTTOM or Gravity.START
                marginStart = (20f * density).roundToInt()
                bottomMargin = bottomInsetPx + (28f * density).roundToInt()
            },
        )

        addView(
            statusToastView,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                topMargin = topInsetPx + (64f * density).roundToInt()
            },
        )

        wireCallbacks(card)
    }

    private fun applyChromeInsets() {
        (topCapsuleView.layoutParams as? LayoutParams)?.let { lp ->
            lp.topMargin = topInsetPx + (10f * density).roundToInt()
            topCapsuleView.layoutParams = lp
        }
        (floatingFabBar.layoutParams as? LayoutParams)?.let { lp ->
            lp.bottomMargin = bottomInsetPx + (24f * density).roundToInt()
            floatingFabBar.layoutParams = lp
        }
        (undoBar.layoutParams as? LayoutParams)?.let { lp ->
            lp.bottomMargin = bottomInsetPx + (28f * density).roundToInt()
            undoBar.layoutParams = lp
        }
        (statusToastView.layoutParams as? LayoutParams)?.let { lp ->
            lp.topMargin = topInsetPx + (64f * density).roundToInt()
            statusToastView.layoutParams = lp
        }
        stackManageSheet?.applyBottomInset(bottomInsetPx)
        stackRemoveSheet?.applyBottomInset(bottomInsetPx)
        repositionRowStepper()
    }

    private fun wireCallbacks(card: WidgetPopupCardLayout) {
        topCapsuleView.onEnterAdjustLayout = { card.enterAdjustLayoutMode() }
        topCapsuleView.onResetLayout = {
            adjustController.triggerHeavyClick()
            card.resetAdjustDraft()
        }
        topCapsuleView.onDone = {
            if (card.isAdjustLayoutMode) {
                card.commitAdjustLayoutMode(exitEdit = true)
            } else {
                card.setEditMode(false)
            }
        }
        topCapsuleView.onOpenSettings = {
            card.openCurrentPageSettings()
        }
        topCapsuleView.onApplySync = { selection ->
            card.applySyncSelection(selection)
        }

        rowStepperView.onRowCountStep = { delta ->
            adjustController.triggerHeavyClick()
            card.stepAdjustRowCount(delta)
        }
        rowStepperView.onScrubStateChanged = { active ->
            topCapsuleView.setGestureActive(active)
            guideView.updateInteractionState(
                if (active) LayoutAdjustMode.SCRUB_ROWS else LayoutAdjustMode.NONE,
                null,
                null,
            )
        }
        rowStepperView.onScrubRowCount = { newRows ->
            adjustController.triggerHeavyClick()
            card.setAdjustRowCount(newRows)
        }

        card.onUndoBarVisibilityChanged = { visible ->
            undoBar.visibility = if (visible) View.VISIBLE else View.GONE
        }
        card.onShowStatusMessage = { msg ->
            showStatusToast(msg)
        }
        card.onStackManageRequested = { canvas, stackId, pageIndex ->
            showStackManageSheet(card, canvas, stackId, pageIndex)
        }
        card.onStackRemoveRequested = { canvas, stackId, item, count ->
            showStackRemoveSheet(canvas, stackId, item, count)
        }
        card.onEditStateChanged = { edit, adjust, allPages, currentPageId ->
            topCapsuleView.updateMode(edit, adjust, allPages, currentPageId)
            floatingFabBar.visibility = if (edit && !adjust) View.VISIBLE else View.GONE
            guideView.visibility = if (adjust) View.VISIBLE else View.GONE
            rowStepperView.visibility = if (adjust) View.VISIBLE else View.GONE
            if (!adjust) {
                adjustController.reset()
                guideView.updateInteractionState(LayoutAdjustMode.NONE, null, null)
                topCapsuleView.setGestureActive(false)
            } else {
                syncGuideAndStepperFromCard(null)
            }
        }
        card.onAdjustGeometryUpdated = { hudMessage ->
            syncGuideAndStepperFromCard(hudMessage)
        }

        adjustController.callback = object : WidgetLayoutAdjustController.Callback {
            override fun currentDraft(): WidgetPanelLayoutDraft = card.requireCurrentAdjustDraft()

            override fun currentPanelRectPx(): FloatArray = floatArrayOf(
                card.left.toFloat(),
                card.top.toFloat(),
                card.right.toFloat(),
                card.bottom.toFloat(),
            )

            override fun currentCellWidthDp(): Float = card.currentResolvedCellWidthDp()

            override fun topInsetDp(): Float = (topInsetPx / density) + 8f

            override fun bottomInsetDp(): Float = (bottomInsetPx / density) + 8f

            override fun currentHiddenCount(cols: Int, rows: Int): Int =
                card.currentPageHiddenCount(cols, rows)

            override fun onDraftPreview(
                draft: WidgetPanelLayoutDraft,
                mode: LayoutAdjustMode,
                snapXRatio: Float?,
                snapYRatio: Float?,
                hudMessage: String?,
                smoothCellWidthDp: Float?,
                smoothLeftDp: Float?,
                smoothTopDp: Float?,
            ) {
                card.previewAdjustDraft(
                    draft = draft,
                    hudMessage = hudMessage,
                    smoothCellWidthDp = smoothCellWidthDp,
                    smoothLeftDp = smoothLeftDp,
                    smoothTopDp = smoothTopDp,
                )
                guideView.updateInteractionState(mode, snapXRatio, snapYRatio)
            }

            override fun onGestureActiveChanged(active: Boolean) {
                topCapsuleView.setGestureActive(active)
            }
        }
    }

    fun showStatusToast(message: String) {
        statusToastView.text = message
        statusToastView.visibility = View.VISIBLE
        statusToastView.removeCallbacks(hideToastRunnable)
        statusToastView.postDelayed(hideToastRunnable, STATUS_TOAST_MS)
    }

    private fun showStackManageSheet(
        card: WidgetPopupCardLayout,
        canvas: WidgetCanvasLayout,
        stackId: String,
        pageIndex: Int,
    ) {
        dismissStackManageSheetImmediate()
        val sheet = WidgetStackManageSheet(
            context = context,
            hostContext = card.sheetHostContext(),
            stackId = stackId,
            itemsProvider = {
                val page = canvas.canvasPage
                page?.let { WidgetPanelStackLogic.stackItems(it, stackId) }.orEmpty()
            },
            activeIndexProvider = { canvas.activeStackIndex(stackId) },
            onSelectIndex = { index -> canvas.setActiveStackIndex(stackId, index) },
            onReorder = { orderedIds -> canvas.reorderStackAndCommit(stackId, orderedIds) },
            onAddItem = { card.launchAddWidgetForPage(pageIndex, stackId) },
            onEditItem = { editedItem ->
                if (editedItem.itemType == ITEM_TYPE_WIDGET) {
                    card.openWidgetConfigure(editedItem.appWidgetId)
                } else {
                    card.openItemEditor(pageIndex, editedItem)
                }
            },
            onEjectItem = { widgetId -> canvas.ejectStackItemAndCommit(stackId, widgetId) },
            onDeleteItem = { widgetId -> canvas.removeStackSingleItemAndCommit(stackId, widgetId) },
            onToggleLoop = { canvas.toggleStackLoopAndCommit(stackId) },
            onDissolve = { canvas.dissolveStackAndCommit(stackId) },
            onDismiss = { dismissStackManageSheetImmediate() },
        )
        sheet.applyBottomInset(bottomInsetPx)
        stackManageSheet = sheet
        addView(sheet, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        sheet.playEnterAnimation()
    }

    private fun showStackRemoveSheet(
        canvas: WidgetCanvasLayout,
        stackId: String,
        item: WidgetPanelItem,
        count: Int,
    ) {
        dismissStackManageSheetImmediate()
        dismissStackRemoveSheetImmediate()
        val title = item.label.ifBlank {
            when (item.itemType) {
                ITEM_TYPE_COMPONENT -> context.getString(R.string.widget_type_builtin_component)
                ITEM_TYPE_WIDGET -> context.getString(R.string.widget_type_system_widget)
                ITEM_TYPE_ACTION -> context.getString(R.string.widget_type_action)
                ITEM_TYPE_SHORTCUT -> context.getString(R.string.widget_type_shortcut)
                else -> item.packageName.ifBlank { context.getString(R.string.widget_type_component) }
            }
        }
        val sheet = WidgetStackRemoveSheet(
            context = context,
            itemTitle = title,
            stackCount = count,
            onRemoveCurrent = { canvas.removeStackSingleItemAndCommit(stackId, item.appWidgetId) },
            onDissolveStack = { canvas.dissolveStackAndCommit(stackId) },
            onDeleteAll = { canvas.deleteStackAndCommit(stackId) },
            onDismiss = { dismissStackRemoveSheetImmediate() },
        )
        sheet.applyBottomInset(bottomInsetPx)
        stackRemoveSheet = sheet
        addView(sheet, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        sheet.playEnterAnimation()
    }

    private fun dismissStackRemoveSheetImmediate() {
        val sheet = stackRemoveSheet ?: return
        stackRemoveSheet = null
        removeView(sheet)
    }

    private fun dismissStackManageSheetImmediate() {
        val sheet = stackManageSheet ?: return
        stackManageSheet = null
        removeView(sheet)
    }

    internal fun syncGuideAndStepperFromCard(hudMessage: String?) {
        val card = cardView ?: return
        if (!card.isAdjustLayoutMode) return
        val draft = card.requireCurrentAdjustDraft()
        val hidden = card.currentPageHiddenCount(draft.columnCount, draft.rowCount)
        val effectiveHud = hudMessage ?: if (hidden > 0) {
            context.getString(R.string.widget_popup_adjust_hud, hidden)
        } else {
            null
        }
        rowStepperView.updateState(draft.rowCount, effectiveHud)
        post {
            if (!isAttachedToWindow || !card.isAdjustLayoutMode) return@post
            syncGuideGeometry(card)
            repositionRowStepper()
        }
    }

    private fun syncGuideGeometry(card: WidgetPopupCardLayout) {
        val (originX, originY, stepPx) = card.resolveGridGuideMetrics(guideView)
        guideView.updateGeometry(
            left = card.left.toFloat(),
            top = card.top.toFloat(),
            right = card.right.toFloat(),
            bottom = card.bottom.toFloat(),
            cellStepPx = stepPx,
            cornerRadiusPx = card.cardCornerRadiusPx,
            gridOriginX = originX,
            gridOriginY = originY,
        )
    }

    private fun repositionRowStepper() {
        val card = cardView ?: return
        if (rowStepperView.visibility != View.VISIBLE || width <= 0 || height <= 0) return
        rowStepperView.measure(
            MeasureSpec.makeMeasureSpec(width, MeasureSpec.AT_MOST),
            MeasureSpec.makeMeasureSpec(height, MeasureSpec.AT_MOST),
        )
        val sw = rowStepperView.measuredWidth
        val sh = rowStepperView.measuredHeight
        val centerX = (card.left + card.right) / 2f
        val centerY = (card.top + card.bottom) / 2f
        val marginH = (12f * density).roundToInt()
        val minTop = topInsetPx + (64f * density).roundToInt()
        val maxTop = (height - bottomInsetPx - sh - marginH).coerceAtLeast(minTop)
        val targetLeft = (centerX - sw / 2f).roundToInt().coerceIn(marginH, (width - sw - marginH).coerceAtLeast(marginH))
        val targetTop = (centerY - sh / 2f).roundToInt().coerceIn(minTop, maxTop)

        val lp = rowStepperView.layoutParams as? LayoutParams ?: return
        if (lp.marginStart != targetLeft || lp.topMargin != targetTop) {
            lp.marginStart = targetLeft
            lp.topMargin = targetTop
            rowStepperView.layoutParams = lp
        }
    }

    private fun isPointInVisibleView(view: View, x: Float, y: Float): Boolean {
        if (view.visibility != View.VISIBLE) return false
        view.getHitRect(hitRect)
        return hitRect.contains(x.roundToInt(), y.roundToInt())
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (stackManageSheet != null || stackRemoveSheet != null) {
            return false
        }
        if (isAdjustLayoutMode) {
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                touchDelegatedToChrome = isPointInVisibleView(topCapsuleView, ev.x, ev.y) ||
                    isPointInVisibleView(rowStepperView, ev.x, ev.y)
            }
            if (touchDelegatedToChrome) {
                if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
                    touchDelegatedToChrome = false
                }
                return false
            }
            return true
        }
        return super.onInterceptTouchEvent(ev)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (stackManageSheet != null || stackRemoveSheet != null) {
            return super.onTouchEvent(event)
        }
        if (isAdjustLayoutMode) {
            return adjustController.onTouchEvent(event)
        }
        val card = cardView ?: return super.onTouchEvent(event)
        val x = event.x
        val y = event.y
        if (isPointInVisibleView(topCapsuleView, x, y) ||
            isPointInVisibleView(floatingFabBar, x, y) ||
            isPointInVisibleView(undoBar, x, y)
        ) {
            return super.onTouchEvent(event)
        }
        if (x < card.left || x > card.right || y < card.top || y > card.bottom) {
            if (event.action == MotionEvent.ACTION_UP) {
                if (!isEditMode) {
                    onDismissOutside()
                }
                performClick()
            }
            return true
        }
        return super.onTouchEvent(event)
    }
    // ── 操作提示条（HUD）绘制 ──────────────────────────────────────
    // 纯 Canvas 绘制：面板是 View 体系，塞 ComposeView 会因为没有
    // ViewTreeLifecycleOwner 直接崩（历史踩坑）。
    private val hudBackgroundPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        .apply { color = 0xE6202020.toInt() }
    private val hudTitlePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.WHITE
        textSize = 14f * resources.displayMetrics.scaledDensity
    }
    private val hudSubtitlePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xB3FFFFFF.toInt()
        textSize = 11f * resources.displayMetrics.scaledDensity
    }
    private val hudRingTrackPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.STROKE
        color = 0x33FFFFFF.toInt()
        strokeWidth = 3f * resources.displayMetrics.density
    }
    private val hudRingFillPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.STROKE
        color = 0xFF64B5F6.toInt()
        strokeWidth = 3f * resources.displayMetrics.density
        strokeCap = android.graphics.Paint.Cap.ROUND
    }
    private val hudRect = android.graphics.RectF()
    private val hudRingRect = android.graphics.RectF()

    init {
        WidgetPanelHud.onChanged = { postInvalidateOnAnimation() }
    }

    override fun dispatchDraw(canvas: android.graphics.Canvas) {
        super.dispatchDraw(canvas)
        val state = WidgetPanelHud.state ?: return
        drawHud(canvas, state)
        // 进度环需要逐帧推进：只在还有进度可走时自我调度。
        if (state.showProgress && WidgetPanelHud.progress() < 1f) {
            postInvalidateOnAnimation()
        }
    }

    private fun drawHud(canvas: android.graphics.Canvas, state: WidgetPanelHudState) {
        val dm = resources.displayMetrics
        val density = dm.density
        val paddingH = 14f * density
        val paddingV = 10f * density
        val iconSize = 34f * density
        val gap = 10f * density
        val maxTextWidth = 220f * density
        val titleWidth = minOf(hudTitlePaint.measureText(state.title), maxTextWidth)
        val subtitleWidth = state.subtitle?.let { minOf(hudSubtitlePaint.measureText(it), maxTextWidth) } ?: 0f
        val textWidth = maxOf(titleWidth, subtitleWidth)
        // 用真实 fontMetrics 算行高（textSize 不等于实际行高，直接拿 textSize 会让文字偏下）。
        val titleHeight = hudTitlePaint.descent() - hudTitlePaint.ascent()
        val subtitleHeight = hudSubtitlePaint.descent() - hudSubtitlePaint.ascent()
        val lineGap = 2f * density
        val hasSubtitle = !state.subtitle.isNullOrBlank()
        val textBlockHeight = if (hasSubtitle) titleHeight + lineGap + subtitleHeight else titleHeight
        val contentHeight = maxOf(iconSize, textBlockHeight)
        val pillWidth = paddingH * 2 + iconSize + gap + textWidth
        val pillHeight = contentHeight + paddingV * 2

        // 顶部固定：避开状态栏（44dp 基线，与轮盘 HUD 一致）。
        val top = 44f * density
        val left = (width - pillWidth) / 2f
        hudRect.set(left, top, left + pillWidth, top + pillHeight)
        val radius = 16f * density
        canvas.drawRoundRect(hudRect, radius, radius, hudBackgroundPaint)

        // 图标 + 进度环
        val iconCx = left + paddingH + iconSize / 2f
        val iconCy = top + pillHeight / 2f
        state.icon?.let { bitmap ->
            val side = iconSize * 0.72f
            val dst = android.graphics.RectF(
                iconCx - side / 2f, iconCy - side / 2f,
                iconCx + side / 2f, iconCy + side / 2f,
            )
            canvas.drawBitmap(bitmap, null, dst, null)
        }
        if (state.showProgress) {
            hudRingRect.set(
                iconCx - iconSize / 2f, iconCy - iconSize / 2f,
                iconCx + iconSize / 2f, iconCy + iconSize / 2f,
            )
            canvas.drawArc(hudRingRect, -90f, 360f, false, hudRingTrackPaint)
            canvas.drawArc(
                hudRingRect,
                -90f,
                360f * WidgetPanelHud.progress(),
                false,
                hudRingFillPaint,
            )
        }

        // 文字：整块（一行或两行）**垂直居中**于胶囊中线。
        val textLeft = iconCx + iconSize / 2f + gap
        val blockTop = iconCy - textBlockHeight / 2f
        val titleBaseline = blockTop - hudTitlePaint.ascent()
        canvas.drawText(state.title, textLeft, titleBaseline, hudTitlePaint)
        if (hasSubtitle) {
            val subtitleBaseline = blockTop + titleHeight + lineGap - hudSubtitlePaint.ascent()
            canvas.drawText(state.subtitle.orEmpty(), textLeft, subtitleBaseline, hudSubtitlePaint)
        }
    }
    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        val card = cardView ?: return
        if (card.isAdjustLayoutMode) {
            syncGuideGeometry(card)
            repositionRowStepper()
        }
    }

    override fun onDetachedFromWindow() {
        statusToastView.removeCallbacks(hideToastRunnable)
        super.onDetachedFromWindow()
    }

    companion object {
        private const val STATUS_TOAST_MS = 2200L
    }
}

@SuppressLint("ViewConstructor")
class WidgetPopupCardLayout(
    context: Context,
    private val hostContext: Context,
    private val deps: OverlayDependencies,
    private var settings: AppSettings,
    /** 打开时停在哪一页（动作里指定的页 index）；越界按第 0 页处理。 */
    initialPageIndex: Int = 0,
    private val onDismiss: () -> Unit,
    /** 从左边缘呼出 → 主格子 / 二级菜单镜像布局。复用窗口时按本次呼出侧更新。 */
    private var isMirrored: Boolean = false,
    private val onSavePages: (List<WidgetPanelPage>) -> Unit,
) : FrameLayout(context) {

    private var pages: MutableList<WidgetPanelPage> =
        WidgetPanelDefaults.effectivePages(settings.widgetPanelPages).toMutableList()

    private var editMode = false
    private var adjustLayoutMode = false
    private var adjustInitialDraft: WidgetPanelLayoutDraft? = null
    private var adjustCurrentDraft: WidgetPanelLayoutDraft? = null
    private var adjustSnapshotPage: WidgetPanelPage? = null

    /** 双指缩放过程中的无级预览几何（dp）；仅在 active pinch 时非空。 */
    var smoothPinchCellWidthDp: Float? = null
        private set
    var smoothPinchLeftDp: Float? = null
        private set
    var smoothPinchTopDp: Float? = null
        private set

    val isEditMode: Boolean get() = editMode
    val isAdjustLayoutMode: Boolean get() = adjustLayoutMode
    val cardCornerRadiusPx: Float get() = cornerRadiusPx

    private var currentPageIndex = initialPageIndex.coerceIn(0, (pages.size - 1).coerceAtLeast(0))
    /**
     * 当前页 id：设置回流（[updatePages]）时按 id 重新定位。
     * 只按 index 的话，前面删掉一页就会把用户正在看的页顶到别的页上。
     */
    private var currentPageId: String? = pages.getOrNull(currentPageIndex)?.id?.toString()

  /**
   * 下一次 bind 时**不做分帧建卡**的页 id（切页场景）。
   *
   * 呼出面板用分帧 + 淡入，观感是"弹出来"；但点格子切页时如果还分帧，
   * 目标页会先整页空白、再一张张淡入 —— 真机反馈就是"切到第二页是空白的"。
   * [selectPageById] 设置；[WidgetPageAdapter.onBindViewHolder] 消费一次后清空。
   */
  private var suppressChunkedBindPageId: String? = null

    private val headerTextView: TextView
    /**
   * 取消所有页面画布中尚未执行的分帧建卡。
   *
   * 收起面板时调用：不然递归的 `post` 会在窗口已经摘掉之后继续建卡，
   * 白白占用主线程（表现为"收起后还有一下顿"）。
   */
  fun cancelAllPendingBinds() {
    // 全局代际自增：所有页画布里挂着的递归 post 会自行停下，
    // 不用去遍历 RecyclerView 里当前还挂了哪些页。
    WidgetCanvasLayout.cancelAllPendingBinds()
  }

  /**
   * 收起面板时**主动拆掉整个页面 View 树**。
   *
   * 只摘窗口不够：ViewRootImpl / RecyclerView 的适配器与 ViewHolder 池会把
   * 整个卡片树（每页几十到上百张 WidgetCardContainer，每张又含 AppWidgetHostView
   * 与图标/占位/缩放把手的子 View）继续攥在进程里。实测开一次面板关掉后
   * 进程内会残留 1500+ 张卡片（hprof 计数），累积到几千个 View 后整机掉帧。
   * 这里在 removeView 之前把 adapter / ViewHolder 池 / 页面数据全部断开。
   */

  /**
   * 取消整棵子树上的所有动画。
   *
   * 面板关闭时如果有卡片动画（card.animate() 的淡入/缩放）正在播，它的
   * ViewPropertyAnimator 会挂在系统的全局 AnimationHandler 里，回调里强引用着卡片；
   * 动画帧调度一旦停摆（窗口已摘），这个 animator 就一直挂着不结束，
   * 卡片随之永不释放（实测每次开关泄漏 ~7 张卡 + 7 个 ValueAnimator）。
   * animate().cancel() 会把它从 AnimationHandler 移除并清掉视图引用。
   */
  private fun cancelAnimationsDeep(view: android.view.View) {
    runCatching { view.animate().cancel() }
    if (view is android.view.ViewGroup) {
      for (i in 0 until view.childCount) cancelAnimationsDeep(view.getChildAt(i))
    }
  }

  fun releaseAllPageViews() {
    pageSwitcher.dismissMenu()
    // RecyclerView 除了 children 与 RecycledViewPool，还有内部 mCachedViews（detached ViewHolder）
    // 缓存：hideSurface 后它仍攥着 itemView → ScrollView → WidgetCanvasLayout → 全部卡片。
    // 顺序很关键：必须在 adapter 置空前把每个页 ScrollView 的内容树整棵摘掉，
    // 否则 setAdapter(null) 会把 child 收进池、页面 ViewHolder 又被 mCachedViews 卡住。
    android.util.Log.i("WidgetPopupView", "releaseAllPageViews: children=" + recyclerView.childCount + " recyclerContainer=" + recyclerContainer.childCount)
    runCatching {
      for (i in 0 until recyclerView.childCount) cancelAnimationsDeep(recyclerView.getChildAt(i))
    }
    runCatching { recyclerView.setItemViewCacheSize(0) }
    runCatching {
      for (i in 0 until recyclerView.childCount) {
        val page = recyclerView.getChildAt(i)
        val canvas = (page as? android.view.ViewGroup)?.getChildAt(0)
        android.util.Log.i("WidgetPopupView", "releaseAllPageViews: page[" + i + "]=" + page.javaClass.simpleName + " canvas=" + canvas?.javaClass?.simpleName + " canvasChildren=" + ((canvas as? android.view.ViewGroup)?.childCount ?: -1))
        // 先清 canvas 自己的子树（78 张卡全在这里），再摘 ScrollView 的子。
        // 只摘 ScrollView 的话，canvas 一旦被别处攥住（如某个 HashMap/回调），
        // 它 mChildren 里的整页卡片就全部跟着泄漏（实测 78 张/次）。
        //
        // 再把每张卡自己的子树也摘空：卡对象与它的子 View 会形成一个孤立的环
        // （卡 → mChildren/mAnimator/监听器 → 卡），GC 收不掉（实测每次开关残留
        // 约 7 张卡、~57 个 View）。把子 View 摘掉后，残留的只是"空壳卡"（每张
        // 仅 1 个 View），View 计数与内存都不再随开关次数线性增长。
        (canvas as? android.view.ViewGroup)?.let { cardsHost ->
          for (j in 0 until cardsHost.childCount) {
            (cardsHost.getChildAt(j) as? android.view.ViewGroup)?.removeAllViews()
          }
        }
        (canvas as? android.view.ViewGroup)?.removeAllViews()
        (page as? android.view.ViewGroup)?.removeAllViews()
      }
    }
    runCatching { recyclerView.adapter = null }
    runCatching { recyclerView.recycledViewPool.clear() }
    runCatching { recyclerView.removeAllViews() }
    runCatching { recyclerContainer.removeAllViews() }
    pages = mutableListOf()
    currentPageId = null
    suppressChunkedBindPageId = null
  }

  /**
   * 复用一个隐藏中的面板视图（dismiss 只隐藏不销毁时为下次 show 调用）。
   *
   * [releaseAllPageViews] 会把 adapter 置空、把 recyclerView 从容器里摘掉，
   * 这里按 init 的原样装回并重新绑定页数据 —— 等价于一次全新 bind，
   * 但复用同一个窗口/ViewRootImpl，避免"每次新建窗口泄漏一套 VRI + UI 骨架"。
   */
  fun rebindForReuse(newSettings: AppSettings, pageIndex: Int, mirrored: Boolean) {
    settings = newSettings
    // 复用同一个窗口时，呼出侧可能和上次不同（左↔右），镜像必须跟着本次呼出重设：
    // isMirrored 只在构造时传一次的话，左边呼出会沿用上次右边的非镜像布局。
    isMirrored = mirrored
    // 复用窗口不会重建卡片：系统在编辑 / 调整布局期间收起面板时，必须在这里清掉上次会话的编辑态。
    editMode = false
    adjustLayoutMode = false
    adjustInitialDraft = null
    adjustCurrentDraft = null
    adjustSnapshotPage = null
    clearSmoothPinchOverrides()
    hideUndoBar()
    pageSwitcher.dismissMenu()
    pages = WidgetPanelDefaults.effectivePages(newSettings.widgetPanelPages)
      .map { WidgetPanelGridLogic.fitPageToGrid(it) }
      .toMutableList()
    currentPageIndex = pageIndex.coerceIn(0, (pages.size - 1).coerceAtLeast(0))
    currentPageId = pages.getOrNull(currentPageIndex)?.id?.toString()
    suppressChunkedBindPageId = null
    if (recyclerView.parent == null) {
      recyclerContainer.addView(
        recyclerView,
        LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT),
      )
    }
    // ⚠️ 顺序不能反：adapter 为 null（releaseAllPageViews 里置空）时 itemCount = 0，
    // 此时 scrollToPosition 设的 pending position 会被 LinearLayoutManager 判为越界丢掉
    // （updateAnchorFromPendingData: position >= getItemCount() → NO_POSITION），
    // 紧接着 notifyDataSetChanged 从第 0 页开始布局 —— 真机表现：窗口尺寸/位置切到了目标页，
    // 内容还停在第 0 页。这里与 init 的顺序保持一致：先装 adapter，再定位。
    recyclerView.adapter = adapter
    adapter.notifyDataSetChanged()
    recyclerView.scrollToPosition(currentPageIndex)
    updateDots()
    updateHeader()
    applyCardBackground()
    applyPageMetrics(pages.getOrElse(currentPageIndex) { WidgetPanelPage() })
    notifyEditStateChanged()
  }

  /**
   * 面板**已经显示**时，动作还要求「打开第 X 页」：直接切过去。
   *
   * 以前 `WidgetPopupOverlayWindow.show()` 在这种场景下只 `return true` 什么都不做，
   * 用户在面板里点「打开小组件面板」格子会显得毫无反应。
   * 页已删除（找不到 id）就保持当前页。
   */
  fun selectPageById(pageId: String?) {
    if (pageId.isNullOrBlank() || pages.isEmpty()) return
    val index = pages.indexOfFirst { it.id.toString() == pageId }
    if (index < 0 || index == currentPageIndex) return
    currentPageIndex = index
    currentPageId = pages[index].id.toString()
    // 点击切页 = 手指滑动翻页，走同一条路径：滚过去，落位后由 onScrollStateChanged(IDLE)
    // 统一改 currentPageIndex 并按新页重算整窗尺寸。
    // 千万别在这里自己调 applyPageMetrics 改尺寸：尺寸一变就触发整窗重排，
    // 那次普通布局会把 RecyclerView 的定位打回第 0 页（真机表现：窗口尺寸是目标页、
    // 内容还是第 0 页；手指再滑一格才"变回来"）。
    //
    // 这次 bind 要**一帧建完**：呼出用的分帧建卡 + 淡入在切页时看起来像"先空白再一张张淡入"。
    suppressChunkedBindPageId = pages[index].id.toString()
    updateDots()
    updateHeader()
    recyclerView.smoothScrollToPosition(index)
  }

  private val recyclerContainer: FrameLayout
    private val recyclerView: RecyclerView
    private val adapter: WidgetPageAdapter
    private val pageSwitcher: WidgetPanelPageSwitcher
    private var tidyUndoPage: WidgetPanelPage? = null
    private val hideUndoRunnable = Runnable { hideUndoBar() }

    private val density = resources.displayMetrics.density
    private var cornerRadiusPx = OverlayMaterialSpec.DEFAULT.cornerRadiusPx(density)

    /** 返回优先收起页列表，其次才关闭整个小组件面板。 */
    fun handleBack(): Boolean = pageSwitcher.dismissMenu()

    /**
     * 当前页几何变化（切页、列数/单元宽度/可见行数改动）时回调，
     * 让浮窗按新页面重算整卡尺寸，避免内容宽于旧卡宽而被裁掉一列。
     */
    var onPageMetricsChanged: ((WidgetPanelPage) -> Unit)? = null
    var onEditStateChanged: ((editMode: Boolean, adjustMode: Boolean, pages: List<WidgetPanelPage>, currentPageId: Long) -> Unit)? = null
    var onAdjustGeometryUpdated: ((hudMessage: String?) -> Unit)? = null
    var onUndoBarVisibilityChanged: ((Boolean) -> Unit)? = null
    var onShowStatusMessage: ((String) -> Unit)? = null
    var onOpenPageSettings: ((pageId: Long) -> Unit)? = null
    var onStackManageRequested: ((canvas: WidgetCanvasLayout, stackId: String, pageIndex: Int) -> Unit)? = null
    var onStackRemoveRequested: ((canvas: WidgetCanvasLayout, stackId: String, item: WidgetPanelItem, count: Int) -> Unit)? = null

    internal fun sheetHostContext(): Context = hostContext

    internal fun launchAddWidgetForPage(pageIndex: Int, targetStackId: String? = null) {
        launchWidgetPicker(pageIndex, targetStackId)
    }

    internal fun openItemEditor(pageIndex: Int, editedItem: WidgetPanelItem) {
        val page = pages.getOrNull(pageIndex) ?: return
        val intent = android.content.Intent(
            hostContext,
            com.slideindex.app.MainActivity::class.java,
        ).apply {
            addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(
                com.slideindex.app.MainActivity.EXTRA_NAV_ROUTE,
                "${com.slideindex.app.MainActivity.NAV_ROUTE_WIDGET_PANEL_ITEM_EDIT_PREFIX}${page.id}:${editedItem.appWidgetId}",
            )
        }
        runCatching { hostContext.startActivity(intent) }
        onDismiss()
    }

    internal fun openWidgetConfigure(widgetId: Int) {
        val intent = WidgetConfigureTrampolineActivity.createIntent(hostContext, widgetId)
        runCatching { hostContext.startActivity(intent) }
        onDismiss()
    }

    init {
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, outline: Outline) {
                outline.setRoundRect(0, 0, v.width, v.height, cornerRadiusPx)
            }
        }
        clipToOutline = true

        applyCardBackground()

        val contentContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            val pad = (PANEL_PADDING_DP * density).roundToInt()
            setPadding(pad, pad, pad, pad)
        }
        addView(
            contentContainer,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT),
        )

        headerTextView = TextView(context).apply {
            textSize = 12f
            setTextColor(0x8CFFFFFF.toInt())
            gravity = Gravity.CENTER
            visibility = View.GONE
            val bottomPad = (4f * density).roundToInt()
            setPadding(0, 0, 0, bottomPad)
        }
        // 空页提示浮在卡片内居中显示，不撑高卡片高度，确保空页外框也严格贴合点阵线。
        addView(
            headerTextView,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER),
        )

        recyclerContainer = FrameLayout(context).apply {
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, outline: Outline) {
                    outline.setRoundRect(0, 0, v.width, v.height, 12f * density)
                }
            }
            clipToOutline = true
        }
        contentContainer.addView(
            recyclerContainer,
            // 0dp + weight=1：滚动区吃掉「标题 / 指示点」之外的全部剩余高度。
            // 卡片被屏幕夹矮时自动跟着缩、内容在内部滚动 —— 单向依赖，
            // 不会再出现「传视口高度 ↔ 重算卡片尺寸」的双向回调（上一版因此把面板搞成空白）。
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0).apply {
                weight = 1f
            },
        )

        val touchSlop = android.view.ViewConfiguration.get(context).scaledTouchSlop
        recyclerView = object : RecyclerView(context) {
            private var downX = 0f
            private var downY = 0f
            private var targetPage: WidgetPanelNestedScrollView? = null
            private var targetCard: WidgetCardContainer? = null
            private var yieldedToWidget = false

            override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = e.x
                        downY = e.y
                        yieldedToWidget = false
                        val pageView = findChildViewUnder(e.x, e.y) as? WidgetPanelNestedScrollView
                        targetPage = pageView
                        targetCard = if (scrollState == SCROLL_STATE_IDLE && pageView != null) {
                            pageView.findCardAtPoint(e.x - pageView.left, e.y - pageView.top)
                        } else {
                            null
                        }
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (yieldedToWidget) return false
                        val card = targetCard
                        val page = targetPage
                        if (card != null && page != null) {
                            val dx = e.x - downX
                            val dy = e.y - downY
                            if (kotlin.math.abs(dx) > touchSlop &&
                                kotlin.math.abs(dx) > kotlin.math.abs(dy)
                            ) {
                                val canvas = page.getChildAt(0)
                                val canvasX = (downX - page.left) + page.scrollX - (canvas?.left ?: 0)
                                val canvasY = (downY - page.top) + page.scrollY - (canvas?.top ?: 0)
                                val cardX = canvasX - card.left - card.translationX
                                val cardY = canvasY - card.top - card.translationY
                                if (card.canContentScrollAtPoint(cardX, cardY, 1, dx)) {
                                    yieldedToWidget = true
                                    return false
                                }
                            }
                        }
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        targetPage = null
                        targetCard = null
                        yieldedToWidget = false
                    }
                }
                return super.onInterceptTouchEvent(e)
            }
        }.apply {
            val circularLm = WidgetCircularPagerLayoutManager().apply {
                onPageSettled = { pos ->
                    if (pos in pages.indices) {
                        if (pos != currentPageIndex) {
                            // 撤销气泡只对「刚整理的那一页」有效：翻了页它指向的页就不是当前页了。
                            hideUndoBar()
                        }
                        currentPageIndex = pos
                        currentPageId = pages[pos].id.toString()
                        updateDots()
                        updateHeader()
                        applyPageMetrics(pages[pos])
                        notifyEditStateChanged()
                    }
                }
            }
            layoutManager = circularLm
            onFlingListener = object : RecyclerView.OnFlingListener() {
                override fun onFling(velocityX: Int, velocityY: Int): Boolean =
                    circularLm.handleFling(velocityX)
            }
            overScrollMode = OVER_SCROLL_NEVER
            setHasFixedSize(true)
        }
        recyclerContainer.addView(
            recyclerView,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT),
        )

        adapter = WidgetPageAdapter()
        recyclerView.adapter = adapter
        // 页从 RecyclerView 缓存里回来时不会重新 onBind：编辑态必须在这里补一次，
        // 否则「进编辑态 → 滑到别的页 → 再滑回来」那一页没有编辑 chrome，点空白还会把面板关掉。
        recyclerView.addOnChildAttachStateChangeListener(
            object : RecyclerView.OnChildAttachStateChangeListener {
                override fun onChildViewAttachedToWindow(view: View) {
                    val scroll = view as? WidgetPanelNestedScrollView ?: return
                    (scroll.getChildAt(0) as? WidgetCanvasLayout)?.let { canvas ->
                        canvas.suppressGridDots = adjustLayoutMode
                        canvas.editMode = editMode && !adjustLayoutMode
                    }
                }

                override fun onChildViewDetachedFromWindow(view: View) = Unit
            },
        )
        // 动作指定了「打开第 N 页」时，第一帧就定位过去（否则会先画第 0 页再跳）。
        if (currentPageIndex > 0) {
            recyclerView.scrollToPosition(currentPageIndex)
        }

        recyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                    val lm = recyclerView.layoutManager as? LinearLayoutManager ?: return
                    val pos = lm.findFirstCompletelyVisibleItemPosition()
                    if (pos >= 0 && pos < pages.size) {
                        if (pos != currentPageIndex) {
                            // 撤销气泡只对「刚整理的那一页」有效：翻了页它指向的页就不是当前页了。
                            hideUndoBar()
                        }
                        currentPageIndex = pos
                        currentPageId = pages[pos].id.toString()
                        updateDots()
                        updateHeader()
                        applyPageMetrics(pages[pos])
                        notifyEditStateChanged()
                    }
                }
            }
        })

        pageSwitcher = WidgetPanelPageSwitcher(context, ::selectPageById)
        contentContainer.addView(
            pageSwitcher.footer,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (WidgetPanelPageSwitcher.FOOTER_HEIGHT_DP * density).roundToInt(),
            ),
        )

        updateHeader()
        updateDots()
        addView(pageSwitcher.overlay, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        applyPageMetrics(pages.getOrElse(currentPageIndex) { WidgetPanelPage() })
    }

    private fun isPortraitOrientation(): Boolean =
        resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE

    /** 同步当前页的滚动区高度，并通知浮窗按该页重算整卡尺寸。 */
  fun applyPageMetrics(page: WidgetPanelPage) {
        // 高度由 weight=1 自动适配（init 里设置），这里不再往 recycler 容器写固定高度 ——
        // 固定高度 + 卡片夹屏 = 底部被裁；自适应 + 内部滚动 = 永远能滑到底。
        // metrics 仍要算：onPageMetricsChanged 要按页几何重算整卡尺寸。
        WidgetPanelLayoutMetrics.compute(
            screenWidthPx = resources.displayMetrics.widthPixels,
            page = page,
            density = density,
            screenHeightPx = resources.displayMetrics.heightPixels,
            isPortrait = isPortraitOrientation(),
        )
        onPageMetricsChanged?.invoke(page)
    }

    fun applyCardBackground() {
        val spec = OverlayMaterialSpec.fromContext(context)
        val isDark = OverlayPanelTheme.isDarkTheme(context)
        val followGlobal = settings.widgetPanelFollowGlobalMaterial
        // 关掉「跟随全局」后，模糊与半径只认面板自己的设置：全局材质那层不能漏进来。
        val cardBlurEnabled = if (followGlobal) {
            spec.isWidgetPanelCardBlurEnabled
        } else {
            settings.widgetPanelBlurEnabled
        }
        val blurRadiusPx = if (followGlobal) {
            spec.blurRadiusPx(density)
        } else {
            (settings.widgetPanelBlurRadiusDp * density).toInt().coerceAtLeast(1)
        }
        val blurActive = cardBlurEnabled && isHardwareAccelerated
        val finalCornerRadius = spec.cornerRadiusPx(density)
        cornerRadiusPx = finalCornerRadius
        invalidateOutline()

        val strokeColor = spec.innerBorderColor(isDark)
        val strokeWidth = spec.innerBorderWidthPx(density).roundToInt().coerceAtLeast(1)

        val surfaceColor = if (editMode) {
            Color.argb(
                (spec.opacityPercent.coerceIn(20, 100) * 255 / 100 * 0.9f).toInt(),
                if (isDark) 20 else 235,
                if (isDark) 20 else 235,
                if (isDark) 22 else 237
            )
        } else if (!followGlobal) {
            // 关掉「跟随全局」后，面板自己的暗色遮罩说了算：不再借 spec 的 tint。
            Color.argb(
                (255f * settings.widgetPanelDimPercent / 100f).toInt().coerceIn(0, 255),
                0, 0, 0,
            )
        } else {
            spec.tintColor(isDark)
        }

        if (blurActive) {
            setupBackgroundBlur(
                view = this,
                cornerRadiusPx = finalCornerRadius,
                blurRadiusPx = blurRadiusPx,
                tintColor = surfaceColor,
            )
            foreground = OverlayGlassForegroundDrawable(
                spec = spec,
                isDark = isDark,
                cornerRadiusPx = finalCornerRadius,
                density = density,
            )
            post {
                val bg = background
                if (!isBackgroundBlurDrawable(bg)) {
                    background = GradientDrawable().apply {
                        setColor(spec.solidFallbackColor(isDark))
                        cornerRadius = finalCornerRadius
                    }
                }
            }
        } else {
            val cardDrawable = GradientDrawable().apply {
                setColor(spec.solidFallbackColor(isDark))
                cornerRadius = finalCornerRadius
            }
            background = cardDrawable
            foreground = OverlayGlassForegroundDrawable(
                spec = spec,
                isDark = isDark,
                cornerRadiusPx = finalCornerRadius,
                density = density,
            )
        }
    }

    fun ensureBackgroundBlurAttached() {
        applyCardBackground()
    }

    /**
     * 释放卡片毛玻璃：窗口隐藏复用期间不再向系统登记模糊区域。
     *
     * 背景模糊是窗口级注册（BackgroundBlurDrawable → RenderThread → SurfaceFlinger）。
     * 窗口只 GONE 隐藏时，模糊注册可能仍挂在该窗口的 layer 上；多个隐藏面板累积会
     * 占满系统模糊资源，真机表现为「用一阵后所有模糊消失 + 整体卡顿」，重启 app 才恢复。
     * 隐藏前把背景换成透明纯色并强制重绘一帧，让 SF 清掉本窗口的模糊区域；
     * 下次 show 时 [applyCardBackground] 会重新挂上模糊（窗口没销毁，不用冷启动）。
     */
    fun releaseCardBlur() {
        val bg = background
        if (bg != null && bg.javaClass.name.contains("BackgroundBlurDrawable")) {
            background = GradientDrawable().apply {
                setColor(0x00000000)
                cornerRadius = cornerRadiusPx
            }
            invalidate()
        }
    }

    fun updateSettings(newSettings: AppSettings) {
        settings = newSettings
        pageSwitcher.update(pages, currentPageIndex)
        // 「显示图标名称」已改为每个面板独立控制（见 WidgetPanelPage.showLabels），
        // 不再有全局开关需要同步。
        applyCardBackground()
    }

    fun setEditMode(enabled: Boolean) {
        pageSwitcher.dismissMenu()
        if (!enabled && adjustLayoutMode) {
            cancelAdjustLayoutMode(exitEdit = true)
            return
        }
        if (editMode == enabled) return
        editMode = enabled
        if (enabled) {
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        } else {
            hideUndoBar()
        }
        updateHeader()
        // 就地切编辑 chrome，**不要**整页重绑：`notifyItemRangeChanged` 会让 RecyclerView 重建
        // 每一页的 ViewHolder（新的 NestedScrollView ⇒ scrollY 归零，表现为「长按后回到顶部」），
        // 还会把缓存里的 AppWidgetHostView 从旧容器摘下来重挂（集合型小组件的行点击会失效）。
        applyEditModeToCanvases()
        applyPageMetrics(pages.getOrElse(currentPageIndex) { WidgetPanelPage() })
        notifyEditStateChanged()
    }

    /** 进入「调整布局」模式：与组件编辑分离，切为整屏点阵 + 边框拖柄 + 草稿预览。 */
    fun enterAdjustLayoutMode() {
        if (adjustLayoutMode) return
        if (!editMode) {
            editMode = true
        }
        val page = pages.getOrNull(currentPageIndex) ?: return
        val dm = resources.displayMetrics
        val draft = WidgetPanelLayoutDraft.fromPage(
            page = page,
            screenWidthDp = dm.widthPixels / density,
            screenHeightDp = dm.heightPixels / density,
            isPortrait = isPortraitOrientation(),
        )
        adjustSnapshotPage = page
        adjustInitialDraft = draft
        adjustCurrentDraft = draft
        adjustLayoutMode = true
        pageSwitcher.setHiddenByAdjustMode(true)
        hideUndoBar()
        updateHeader()
        applyEditModeToCanvases()
        applyDraftToCardAndCanvas(draft, hudMessage = null)
        notifyEditStateChanged()
    }

    fun requireCurrentAdjustDraft(): WidgetPanelLayoutDraft {
        adjustCurrentDraft?.let { return it }
        val page = pages.getOrElse(currentPageIndex) { WidgetPanelPage() }
        val dm = resources.displayMetrics
        return WidgetPanelLayoutDraft.fromPage(
            page = page,
            screenWidthDp = dm.widthPixels / density,
            screenHeightDp = dm.heightPixels / density,
            isPortrait = isPortraitOrientation(),
        ).also { adjustCurrentDraft = it }
    }

    fun currentResolvedCellWidthDp(): Float {
        smoothPinchCellWidthDp?.let { return it }
        val page = previewPageForCurrentDraft() ?: pages.getOrElse(currentPageIndex) { WidgetPanelPage() }
        val dm = resources.displayMetrics
        return WidgetPanelLayoutMath.resolveMetrics(
            page = page,
            screenWidthDp = dm.widthPixels / density,
            screenHeightDp = dm.heightPixels / density,
            isPortrait = isPortraitOrientation(),
        ).cellWidthDp
    }

    fun currentPageHiddenCount(cols: Int, rows: Int): Int {
        val page = adjustSnapshotPage ?: pages.getOrNull(currentPageIndex) ?: return 0
        return WidgetPanelLayoutMath.countHiddenItems(page.items, cols, rows)
    }

    fun previewAdjustDraft(
        draft: WidgetPanelLayoutDraft,
        hudMessage: String?,
        smoothCellWidthDp: Float? = null,
        smoothLeftDp: Float? = null,
        smoothTopDp: Float? = null,
    ) {
        if (!adjustLayoutMode) return
        adjustCurrentDraft = draft
        smoothPinchCellWidthDp = smoothCellWidthDp
        smoothPinchLeftDp = smoothLeftDp
        smoothPinchTopDp = smoothTopDp
        applyDraftToCardAndCanvas(draft, hudMessage)
    }

    private fun clearSmoothPinchOverrides() {
        smoothPinchCellWidthDp = null
        smoothPinchLeftDp = null
        smoothPinchTopDp = null
        currentCanvas()?.previewCellWidthDpOverride = null
    }

    fun stepAdjustRowCount(delta: Int) {
        if (!adjustLayoutMode) return
        val current = requireCurrentAdjustDraft()
        val nextRows = (current.rowCount + delta).coerceIn(
            WidgetPanelLayoutMath.MIN_ROWS,
            WidgetPanelLayoutMath.MAX_ROWS,
        )
        if (nextRows == current.rowCount) return
        setAdjustRowCount(nextRows)
    }

    fun setAdjustRowCount(newRowCount: Int) {
        if (!adjustLayoutMode) return
        val current = requireCurrentAdjustDraft()
        val clamped = newRowCount.coerceIn(WidgetPanelLayoutMath.MIN_ROWS, WidgetPanelLayoutMath.MAX_ROWS)
        val nextDisplay = current.displayRowCount.coerceAtMost(clamped).coerceAtLeast(WidgetPanelLayoutMath.MIN_DISPLAY_ROWS)
        val nextDraft = current.copy(rowCount = clamped, displayRowCount = nextDisplay)
        val hidden = currentPageHiddenCount(nextDraft.columnCount, nextDraft.rowCount)
        val hud = if (hidden > 0) {
            context.getString(R.string.widget_popup_rows_hidden, clamped, hidden)
        } else {
            context.getString(R.string.widget_popup_rows, clamped)
        }
        previewAdjustDraft(nextDraft, hud)
    }

    /** 重置当前草稿到进入调整态时的初始快照，并留在调整态（对齐报告 6.2）。 */
    fun resetAdjustDraft() {
        if (!adjustLayoutMode) return
        clearSmoothPinchOverrides()
        val initial = adjustInitialDraft ?: return
        adjustCurrentDraft = initial
        applyDraftToCardAndCanvas(initial, hudMessage = null)
        onShowStatusMessage?.invoke(context.getString(R.string.widget_popup_reset_done))
    }

    /** 取消调整态并还原快照（用于系统返回键）。 */
    fun cancelAdjustLayoutMode(exitEdit: Boolean = false) {
        if (!adjustLayoutMode) return
        clearSmoothPinchOverrides()
        val snapshot = adjustSnapshotPage
        adjustLayoutMode = false
        adjustInitialDraft = null
        adjustCurrentDraft = null
        adjustSnapshotPage = null
        if (exitEdit) {
            editMode = false
        }
        if (snapshot != null && currentPageIndex in pages.indices) {
            pages[currentPageIndex] = snapshot
            currentCanvas()?.let { WidgetCanvasLayoutGeometry.applyPageGeometry(it, snapshot) }
            applyPageMetrics(snapshot)
        }
        applyEditModeToCanvases()
        updateHeader()
        updateDots()
        notifyEditStateChanged()
    }

    /** 提交调整态草稿（对齐报告 6.1）。 */
    fun commitAdjustLayoutMode(exitEdit: Boolean) {
        if (!adjustLayoutMode) {
            if (exitEdit) setEditMode(false)
            return
        }
        clearSmoothPinchOverrides()
        val original = adjustSnapshotPage ?: pages.getOrNull(currentPageIndex)
        val draft = adjustCurrentDraft
        adjustLayoutMode = false
        adjustInitialDraft = null
        adjustCurrentDraft = null
        adjustSnapshotPage = null

        if (original != null && draft != null && currentPageIndex in pages.indices) {
            val dm = resources.displayMetrics
            val isPortrait = isPortraitOrientation()
            val newPage = draft.applyTo(
                page = original,
                screenWidthDp = dm.widthPixels / density,
                screenHeightDp = dm.heightPixels / density,
                isPortrait = isPortrait,
            )
            val hiddenBefore = WidgetPanelLayoutMath.countHiddenItems(original.items, original.columnCount, original.rowCount)
            val hiddenAfter = WidgetPanelLayoutMath.countHiddenItems(newPage.items, newPage.columnCount, newPage.rowCount)

            if (newPage != original) {
                val updatedPages = pages.toMutableList().also { it[currentPageIndex] = newPage }
                persist(updatedPages)
                currentCanvas()?.let { WidgetCanvasLayoutGeometry.applyPageGeometry(it, newPage) }
            }
            val msg = when {
                hiddenAfter > 0 -> context.getString(R.string.widget_popup_saved_hidden, hiddenAfter)
                hiddenBefore > 0 && hiddenAfter == 0 ->
                    context.getString(R.string.widget_popup_saved_restored)
                else -> context.getString(R.string.widget_popup_saved)
            }
            onShowStatusMessage?.invoke(msg)
        }

        if (exitEdit) {
            editMode = false
        }
        applyEditModeToCanvases()
        updateHeader()
        applyPageMetrics(pages.getOrElse(currentPageIndex) { WidgetPanelPage() })
        updateDots()
        notifyEditStateChanged()
    }

    /** 同步当前布局草稿到选中的其他面板（对齐报告 6.3）。 */
    fun applySyncSelection(selection: WidgetEditTopCapsuleView.SyncSelection) {
        if (!adjustLayoutMode || selection.targetPageIds.isEmpty()) return
        if (!selection.syncPositionAndSize && !selection.syncRowsAndColumns) return
        val original = adjustSnapshotPage ?: pages.getOrNull(currentPageIndex) ?: return
        val draft = requireCurrentAdjustDraft()
        val dm = resources.displayMetrics
        val isPortrait = isPortraitOrientation()
        val savedSource = draft.applyTo(
            page = original,
            screenWidthDp = dm.widthPixels / density,
            screenHeightDp = dm.heightPixels / density,
            isPortrait = isPortrait,
        )

        var syncedCount = 0
        var totalHidden = 0
        val updatedPages = pages.mapIndexed { idx, page ->
            when {
                idx == currentPageIndex -> savedSource
                selection.targetPageIds.contains(page.id) -> {
                    val next = WidgetPanelLayoutMath.syncLayoutToTarget(
                        source = savedSource,
                        target = page,
                        syncPositionAndSize = selection.syncPositionAndSize,
                        syncRowsAndColumns = selection.syncRowsAndColumns,
                        isPortrait = isPortrait,
                    )
                    if (next != page) {
                        syncedCount++
                    }
                    totalHidden += WidgetPanelLayoutMath.countHiddenItems(next.items, next.columnCount, next.rowCount)
                    next
                }
                else -> page
            }
        }

        adjustSnapshotPage = savedSource
        adjustInitialDraft = draft
        persist(updatedPages)
        currentCanvas()?.let { WidgetCanvasLayoutGeometry.applyPageGeometry(it, savedSource) }

        val effectiveCount = syncedCount.coerceAtLeast(selection.targetPageIds.size)
        val msg = if (totalHidden > 0) {
            context.getString(R.string.widget_popup_synced_hidden, effectiveCount, totalHidden)
        } else {
            context.getString(R.string.widget_popup_synced, effectiveCount)
        }
        onShowStatusMessage?.invoke(msg)
    }

    /** 顶栏齿轮：若在调整态先保存并退出调整态，再打开当前面板设置页（对齐报告 4.1）。 */
    fun openCurrentPageSettings() {
        val pageId = pages.getOrNull(currentPageIndex)?.id ?: return
        if (adjustLayoutMode) {
            commitAdjustLayoutMode(exitEdit = false)
        }
        onOpenPageSettings?.invoke(pageId)
    }

    fun launchAddWidgetForCurrentPage() {
        launchWidgetPicker(currentPageIndex)
    }

    private fun previewPageForCurrentDraft(): WidgetPanelPage? {
        val base = adjustSnapshotPage ?: pages.getOrNull(currentPageIndex) ?: return null
        val draft = adjustCurrentDraft ?: return base
        val dm = resources.displayMetrics
        return draft.applyTo(
            page = base,
            screenWidthDp = dm.widthPixels / density,
            screenHeightDp = dm.heightPixels / density,
            isPortrait = isPortraitOrientation(),
        )
    }

    private fun applyDraftToCardAndCanvas(draft: WidgetPanelLayoutDraft, hudMessage: String?) {
        val base = adjustSnapshotPage ?: pages.getOrNull(currentPageIndex) ?: return
        val dm = resources.displayMetrics
        val previewPage = draft.applyTo(
            page = base,
            screenWidthDp = dm.widthPixels / density,
            screenHeightDp = dm.heightPixels / density,
            isPortrait = isPortraitOrientation(),
        )
        currentCanvas()?.let { canvas ->
            canvas.previewCellWidthDpOverride = smoothPinchCellWidthDp
            WidgetCanvasLayoutGeometry.applyPageGeometry(canvas, previewPage)
        }
        applyPageMetrics(previewPage)
        onAdjustGeometryUpdated?.invoke(hudMessage)
    }

    private fun notifyEditStateChanged() {
        val pageId = pages.getOrNull(currentPageIndex)?.id ?: 0L
        onEditStateChanged?.invoke(editMode, adjustLayoutMode, pages.toList(), pageId)
    }

    /** 把当前编辑态同步到 RecyclerView 里已经挂着的页。 */
    private fun applyEditModeToCanvases() {
        val canvasEdit = editMode && !adjustLayoutMode
        for (i in 0 until recyclerView.childCount) {
            val scroll = recyclerView.getChildAt(i) as? WidgetPanelNestedScrollView ?: continue
            (scroll.getChildAt(0) as? WidgetCanvasLayout)?.let { canvas ->
                canvas.suppressGridDots = adjustLayoutMode
                canvas.editMode = canvasEdit
            }
        }
    }

    /** 编辑态顶部 header 已移至全屏胶囊，空态提示也已改为居中浮层，不再撑高卡片。 */
    fun editHeaderExtraHeightPx(): Int = 0

    /**
     * 解析当前页内部图标网格相对于 [referenceView] 的真实原点 (originX, originY) 与实际步长 stepPx，
     * 供全屏参考点阵与图标格严格对齐（包含 12dp 面板内边距、4dp 画布内边距、标题高度及滚动偏移）。
     */
    internal fun resolveGridGuideMetrics(referenceView: View): Triple<Float, Float, Float> {
        val canvas = currentCanvas()
        if (canvas != null && canvas.isAttachedToWindow && canvas.width > 0 && canvas.gridStepPx > 0) {
            val canvasLoc = IntArray(2)
            val refLoc = IntArray(2)
            canvas.getLocationInWindow(canvasLoc)
            referenceView.getLocationInWindow(refLoc)
            val originX = (canvasLoc[0] - refLoc[0] + canvas.paddingLeft).toFloat()
            val originY = (canvasLoc[1] - refLoc[1] + canvas.paddingTop).toFloat()
            return Triple(originX, originY, canvas.gridStepPx.toFloat())
        }
        val insetPx = (PANEL_PADDING_DP + PANEL_INNER_PADDING_DP) * density
        val fallbackStepPx = currentResolvedCellWidthDp() * density
        return Triple(
            left + insetPx,
            top + insetPx + editHeaderExtraHeightPx(),
            fallbackStepPx,
        )
    }

    /** 当前页已布局的画布；没有则返回 null（切页动画中/尚未布局）。 */
    private fun currentCanvas(): WidgetCanvasLayout? {
        val itemView = recyclerView.findViewHolderForLayoutPosition(currentPageIndex)?.itemView
            ?: return null
        val scroll = itemView as? WidgetPanelNestedScrollView ?: return null
        return scroll.getChildAt(0) as? WidgetCanvasLayout
    }

    /**
     * 「整理」：把当前页按阅读顺序往上聚拢，消掉删删拖拖留下的空洞。
     */
    internal fun tidyCurrentPage() {
        val canvas = currentCanvas() ?: return
        if (canvas.draggingChild != null ||
            canvas.canvasInteractionActive ||
            canvas.anyChildPreviewingResize()
        ) {
            return
        }
        val page = canvas.canvasPage ?: pages.getOrNull(currentPageIndex) ?: return
        val compacted = WidgetPanelGridLogic.compactPage(page)
        if (compacted === page) {
            performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
            return
        }
        tidyUndoPage = page
        canvas.commitPageChange(compacted)
        (canvas.parent as? NestedScrollView)?.smoothScrollTo(0, 0)
        performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
        showUndoBar()
    }

    private fun showUndoBar() {
        onUndoBarVisibilityChanged?.invoke(true)
        removeCallbacks(hideUndoRunnable)
        postDelayed(hideUndoRunnable, UNDO_TIMEOUT_MS)
    }

    private fun hideUndoBar() {
        removeCallbacks(hideUndoRunnable)
        onUndoBarVisibilityChanged?.invoke(false)
        tidyUndoPage = null
    }

    /** 撤销上一次「整理」：把整理前的页面原样提交回去（同样走 commit，不重绑）。 */
    internal fun undoLastTidy() {
        val page = tidyUndoPage ?: return
        val canvas = currentCanvas() ?: return
        if (page.id != canvas.canvasPage?.id) {
            hideUndoBar()
            return
        }
        hideUndoBar()
        canvas.commitPageChange(page)
        performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
    }

    private fun notifyAllPagesChanged() {
        if (pages.isEmpty()) return
        adapter.notifyItemRangeChanged(0, pages.size)
    }

    private fun notifyPageStructureChanged(previousSize: Int) {
        val newSize = pages.size
        when {
            previousSize == newSize -> notifyAllPagesChanged()
            newSize > previousSize -> {
                if (previousSize > 0) {
                    adapter.notifyItemRangeChanged(0, previousSize)
                }
                adapter.notifyItemRangeInserted(previousSize, newSize - previousSize)
            }
            else -> {
                adapter.notifyItemRangeRemoved(newSize, previousSize - newSize)
                if (newSize > 0) {
                    adapter.notifyItemRangeChanged(0, newSize)
                }
            }
        }
    }

    private fun updateHeader() {
        val page = pages.getOrElse(currentPageIndex) { WidgetPanelPage() }
        when {
            !editMode && !adjustLayoutMode && page.items.isEmpty() -> {
                headerTextView.text = context.getString(R.string.widget_panel_edit_hint)
                headerTextView.visibility = View.VISIBLE
            }
            else -> {
                headerTextView.visibility = View.GONE
            }
        }
    }

    private fun updateDots() {
        pageSwitcher.update(pages, currentPageIndex)
        pageSwitcher.setHiddenByAdjustMode(adjustLayoutMode)
        // 多页的页脚已包含胶囊下方的留白，单页仍保留面板原有内边距。
        val container = pageSwitcher.footer.parent as LinearLayout
        val bottomPadding = if (pages.size > 1) 0 else container.paddingTop
        if (container.paddingBottom != bottomPadding) {
            container.setPadding(container.paddingLeft, container.paddingTop, container.paddingRight, bottomPadding)
        }
    }

    fun updatePages(updated: List<WidgetPanelPage>) {
        if (adjustLayoutMode) return
        val next = WidgetPanelDefaults.effectivePages(updated)
        if (next == pages) {
            updateDots()
            updateHeader()
            applyCardBackground()
            return
        }
        val previousSize = pages.size
        val previousIndex = currentPageIndex
        hideUndoBar()
        pages = next.toMutableList()
        val relocated = currentPageId
            ?.let { id -> next.indexOfFirst { it.id.toString() == id } }
            ?: -1
        currentPageIndex = if (relocated >= 0) {
            relocated
        } else {
            previousIndex.coerceIn(0, (pages.size - 1).coerceAtLeast(0))
        }
        currentPageId = pages.getOrNull(currentPageIndex)?.id?.toString()
        notifyPageStructureChanged(previousSize)
        if (currentPageIndex != previousIndex) {
            recyclerView.scrollToPosition(currentPageIndex)
        }
        updateDots()
        updateHeader()
        applyCardBackground()
        applyPageMetrics(pages.getOrElse(currentPageIndex) { WidgetPanelPage() })
        notifyEditStateChanged()
    }

    private fun persist(updated: List<WidgetPanelPage>) {
        pages = WidgetPanelDefaults.effectivePages(updated).toMutableList()
        onSavePages(pages.toList())
        updateDots()
        updateHeader()
        applyPageMetrics(pages.getOrElse(currentPageIndex) { WidgetPanelPage() })
        notifyEditStateChanged()
    }

    private fun mergeNewItemIntoStackIfNeeded(
        beforePages: List<WidgetPanelPage>,
        afterPages: List<WidgetPanelPage>,
        pageIndex: Int,
        targetStackId: String?,
    ): List<WidgetPanelPage> {
        if (targetStackId.isNullOrBlank()) return afterPages
        val afterPage = afterPages.getOrNull(pageIndex) ?: return afterPages
        val beforeIds = beforePages.getOrNull(pageIndex)?.items?.mapTo(mutableSetOf()) { it.appWidgetId }.orEmpty()
        val newItem = afterPage.items.lastOrNull { it.appWidgetId !in beforeIds } ?: return afterPages
        val existingTarget = WidgetPanelStackLogic.stackItems(afterPage, targetStackId).firstOrNull()
            ?: return afterPages
        val mergedPage = WidgetPanelStackLogic.stackOnto(
            page = afterPage,
            sourceId = newItem.appWidgetId,
            targetId = existingTarget.appWidgetId,
        )
        return WidgetPanelMutator.replacePage(afterPages, pageIndex, mergedPage)
    }

    private fun syncPageInPlace(pageIndex: Int) {
        val page = pages.getOrNull(pageIndex) ?: return
        val itemView = recyclerView.findViewHolderForLayoutPosition(pageIndex)?.itemView
        val scroll = itemView as? WidgetPanelNestedScrollView
        val canvas = scroll?.getChildAt(0) as? WidgetCanvasLayout
        if (canvas != null) {
            canvas.canvasPage = page
            canvas.lastBindKey = WidgetCanvasLayoutGeometry.bindKeyFor(page)
            WidgetCanvasLayoutGeometry.syncItemsFromPage(canvas, page)
            canvas.syncDynamicRowCount()
            canvas.requestLayout()
            canvas.invalidate()
        } else {
            adapter.notifyItemChanged(pageIndex)
        }
    }

    private fun launchWidgetPicker(pageIndex: Int, targetStackId: String? = null) {
        WidgetPickerTrampoline.launch(
            context = hostContext,
            pageIndex = pageIndex,
            pagesProvider = { pages },
            onAdded = { appWidgetId ->
                val before = pages
                val updated = WidgetPanelMutator.addWidgetToPage(
                    hostContext,
                    before,
                    pageIndex,
                    appWidgetId,
                )?.let { mergeNewItemIntoStackIfNeeded(before, it, pageIndex, targetStackId) }
                if (updated != null) {
                    persist(updated)
                    syncPageInPlace(pageIndex)
                }
            },
            onAppAdded = { packageName, className, label, cloneUserId ->
                val before = pages
                val updated = WidgetPanelMutator.addAppToPage(
                    hostContext,
                    before,
                    pageIndex,
                    packageName,
                    className,
                    label,
                    cloneUserId,
                )?.let { mergeNewItemIntoStackIfNeeded(before, it, pageIndex, targetStackId) }
                if (updated != null) {
                    persist(updated)
                    syncPageInPlace(pageIndex)
                }
            },
            onShortcutAdded = { packageName, shortcutId, label, intentUri ->
                val before = pages
                val updated = WidgetPanelMutator.addShortcutToPage(
                    hostContext,
                    before,
                    pageIndex,
                    packageName,
                    shortcutId,
                    label,
                    intentUri,
                )?.let { mergeNewItemIntoStackIfNeeded(before, it, pageIndex, targetStackId) }
                if (updated != null) {
                    persist(updated)
                    syncPageInPlace(pageIndex)
                }
            },
            onActionAdded = { actionPayload, label ->
                val before = pages
                val updated = WidgetPanelMutator.addActionToPage(
                    hostContext,
                    before,
                    pageIndex,
                    actionPayload,
                    label,
                )?.let { mergeNewItemIntoStackIfNeeded(before, it, pageIndex, targetStackId) }
                if (updated != null) {
                    persist(updated)
                    syncPageInPlace(pageIndex)
                }
            },
            onPagesChanged = { updatedPages ->
                val previousSize = pages.size
                this.pages = updatedPages.toMutableList()
                persist(updatedPages)
                notifyPageStructureChanged(previousSize)
            },
        )
    }

    private inner class WidgetPageAdapter : RecyclerView.Adapter<WidgetPageViewHolder>() {

        override fun getItemCount(): Int = pages.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): WidgetPageViewHolder {
            val scrollView = WidgetPanelNestedScrollView(context).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                isFillViewport = true
                overScrollMode = View.OVER_SCROLL_NEVER
            }
            val canvasLayout = WidgetCanvasLayout(context).apply {
                val pad = (PANEL_INNER_PADDING_DP * density).roundToInt()
                setPadding(pad, pad, pad, pad)
            }
            scrollView.addView(
                canvasLayout,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
            return WidgetPageViewHolder(scrollView, canvasLayout)
        }

        override fun onBindViewHolder(holder: WidgetPageViewHolder, position: Int) {
            val page = pages[position]
            val canvas = holder.canvasLayout

            canvas.onLongPressBlank = { setEditMode(true) }
            canvas.onTapBlank = { if (!editMode) onDismiss() }
            canvas.onPageCommitted = { committedPage ->
                persist(WidgetPanelMutator.replacePage(pages, position, committedPage))
            }
            canvas.onItemRemoved = { widgetId ->
                // 画布自己已经把被删的那张卡摘掉了，这里只需要持久化；
                // 再 notifyItemChanged 会让整页重新 bind（removeAllViews + 重建所有卡），
                // 表现为"其他小组件先消失再浮现"。
                val updated = WidgetPanelMutator.removeWidgetFromPage(hostContext, pages, position, widgetId).let { list ->
                    val pageNow = list.getOrNull(position) ?: return@let list
                    WidgetPanelMutator.replacePage(
                        list,
                        position,
                        WidgetPanelStackLogic.normalizeSingleItemStacks(pageNow),
                    )
                }
                persist(updated)
            }
            canvas.onStackHintChanged = { hint ->
                if (hint != null) onShowStatusMessage?.invoke(hint)
            }
            canvas.onStackManageRequested = { stackId ->
                this@WidgetPopupCardLayout.onStackManageRequested?.invoke(canvas, stackId, position)
            }
            canvas.onStackRemoveRequested = { stackId, removedItem, count ->
                this@WidgetPopupCardLayout.onStackRemoveRequested?.invoke(canvas, stackId, removedItem, count)
            }
            canvas.onItemEditRequested = { editedItem ->
                openItemEditor(position, editedItem)
            }
            canvas.onConfigureWidget = { widgetId ->
                openWidgetConfigure(widgetId)
            }
            canvas.onAddWidgetRequested = { launchWidgetPicker(position) }
            // 编辑模式点按「应用 / 动作 / 快捷方式」格子 → 打开二级菜单编辑器。
            // 编辑器是普通应用窗口，会被 TYPE_APPLICATION_OVERLAY 的面板压住，
            // 所以先收面板再进（同 onConfigureWidget 的做法）。
            canvas.onEditSubActions = { tapped ->
                android.util.Log.i(
                    "WidgetPanelSubActions",
                    "tap item: type=${tapped.itemType} id=${tapped.appWidgetId} " +
                        "label=${tapped.label} page=${page.id}",
                )
                val intent = com.slideindex.app.ui.WidgetPanelSubActionsEditorActivity.createIntent(
                    hostContext,
                    pageId = page.id,
                    widgetId = tapped.appWidgetId,
                )
                val started = runCatching { hostContext.startActivity(intent) }
                    .onFailure {
                        android.util.Log.e("WidgetPanelSubActions", "startActivity failed", it)
                    }
                    .isSuccess
                if (!started) {
                    runCatching {
                        android.widget.Toast.makeText(
                            hostContext,
                            "无法打开二级菜单配置页",
                            android.widget.Toast.LENGTH_SHORT,
                        ).show()
                    }
                }
                onDismiss()
            }
            canvas.appLabelsVisible = page.showLabels
            canvas.appIconPaddingDp = page.iconPaddingDp
            canvas.hostViewScope = WidgetPopupHost.OVERLAY_SCOPE
            // 呼出入场动画开关：关掉时与上游一致（一帧建完，无分帧淡入）。
            // 切页（selectPageById）到这里来的 bind 不分帧，页面一次建完。
            val suppressChunk = suppressChunkedBindPageId == page.id.toString()
            if (suppressChunk) suppressChunkedBindPageId = null
            canvas.chunkedCardBinding = settings.widgetPanelOpenAnimation && !editMode && !suppressChunk
            // 二级菜单的全局布局（所有容器共用列数/行数/偏移）。
            canvas.globalSubMenuLayout = com.slideindex.app.widget.WidgetPanelSubMenuConfig(
              columns = settings.widgetSubmenuColumns,
              rows = settings.widgetSubmenuRows,
              offsetXDp = settings.widgetSubmenuOffsetXDp,
              offsetYDp = settings.widgetSubmenuOffsetYDp,
            )
            canvas.editMode = editMode
            // 从左边缘呼出时镜像：格子与二级菜单左右对称。
            canvas.isMirroredLayout = isMirrored
            canvas.suppressGridDots = adjustLayoutMode
            canvas.editMode = editMode && !adjustLayoutMode
            canvas.bind(page, hostContext)
        }
    }

    private class WidgetPageViewHolder(
        val scrollView: NestedScrollView,
        val canvasLayout: WidgetCanvasLayout,
    ) : RecyclerView.ViewHolder(scrollView)

    companion object {
        private const val PANEL_PADDING_DP = 0f
        private const val PANEL_INNER_PADDING_DP = 0f
        /** 「已整理 · 撤销」气泡停留时长。 */
        private const val UNDO_TIMEOUT_MS = 3000L
        private const val TAG = "WidgetPopupCard"
    }
}
