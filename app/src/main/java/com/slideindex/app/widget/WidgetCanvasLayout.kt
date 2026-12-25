package com.slideindex.app.widget

import android.annotation.SuppressLint
import android.appwidget.AppWidgetHostView
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.core.view.NestedScrollingChildHelper
import androidx.core.view.ViewCompat
import com.slideindex.app.R
import com.slideindex.app.gesture.GestureAction
import com.slideindex.app.gesture.GestureActionType
import com.slideindex.app.gesture.LaunchWindowMode
import com.slideindex.app.launcher.QuickLauncherItemCodec
import com.slideindex.app.settings.AppSettings
import com.slideindex.app.settings.shouldLaunchFullscreen
import com.slideindex.app.ui.gesturepicker.gestureActionLabelText
import kotlin.math.min
import kotlin.math.roundToInt

class WidgetCanvasLayout(context: Context) : ViewGroup(context) {

  var editMode: Boolean = false
    set(value) {
      if (field == value) return
      field = value
      touchHandler.cancelPendingLongPress()
      touchHandler.cancelPendingDrag()
      touchHandler.cancelBrowseLongPress()
      if (!value) {
        touchHandler.resetTouchInteractionState()
      }
      setWillNotDraw(!value || suppressGridDots)
      refreshEditChrome()
      syncDynamicRowCount()
      invalidate()
    }

  /** 调整布局态下由全屏 [WidgetLayoutGuideView] 负责整屏挖空点阵，画布自身停画旧点阵。 */
  var suppressGridDots: Boolean = false
    set(value) {
      if (field == value) return
      field = value
      setWillNotDraw(!editMode || value)
      invalidate()
    }

  /** 双指缩放过程中的无级预览单元宽度（dp）；null 表示使用页面持久化的几何。 */
  var previewCellWidthDpOverride: Float? = null
    set(value) {
      if (field == value) return
      field = value
      requestLayout()
      invalidate()
    }

  var onLongPressBlank: (() -> Unit)? = null
  var onTapBlank: (() -> Unit)? = null
  var onItemChanged: ((WidgetPanelItem) -> Unit)? = null
  var onPageCommitted: ((WidgetPanelPage) -> Unit)? = null
  var onItemRemoved: ((Int) -> Unit)? = null
  var onConfigureWidget: ((Int) -> Unit)? = null
  var onItemEditRequested: ((WidgetPanelItem) -> Unit)? = null
  var onStackManageRequested: ((stackId: String) -> Unit)? = null
  var onStackRemoveRequested: ((stackId: String, item: WidgetPanelItem, count: Int) -> Unit)? = null
  var onStackHintChanged: ((String?) -> Unit)? = null
  var onAddWidgetRequested: (() -> Unit)? = null
  var onInteractionActiveChange: ((Boolean) -> Unit)? = null
  /** 编辑模式点按「应用 / 动作 / 快捷方式」格子 → 打开该格子的二级菜单编辑器。 */
  private val activeStackIndexMap = mutableMapOf<String, Int>()
  private val animatingStackViews = mutableSetOf<Int>()
  private val lastLiveTargetTranslations = mutableMapOf<Int, Pair<Float, Float>>()
  internal var dragStackTargetId: Int? = null

  var pageColumnCount: Int = 4
  var pageRowCount: Int = 26
  var currentGridStepPx: Int = 0
    internal set
  val gridStepPx: Int get() = currentGridStepPx

  /**
   * 应用/快捷方式/动作格子是否显示名称。
   *
   * 卡片是正方形：44dp 图标 + 4dp 间距 + 一行 11sp 名称要 63~64dp，格子更小时名称会被
   * 下一行图标裁掉。关闭后只画图标（名称仍由 [WidgetCardContainer] 提供给无障碍朗读）。
   */
  /**
   * 是否启用「分帧建卡 + 淡入」。
   *
   * 关掉 = 一帧内建完（与上游一致）：上游没有入场动画，靠一次建完保证首帧完整。
   * 由面板按设置里的「呼出入场动画」开关注入。
   */
  var chunkedCardBinding: Boolean = true

  /**
   * 二级菜单的**全局布局**（列数/行数/偏移）。
   *
   * 需求：这些布局参数面向所有容器生效，不必每个格子各设一遍。
   * 单项的外观参数（尺寸/圆角/颜色/图标/文字）仍然逐项生效。
   */
  var globalSubMenuLayout: com.slideindex.app.widget.WidgetPanelSubMenuConfig? = null

  /**
   * 从左边缘呼出时镜像布局（主格子 / 二级菜单都与右边缘呼出时左右对称）。
   *
   * 实现：布局/命中都按「画布坐标」镜像 —— 触摸事件在入口处做一次 x 翻转，
   * 之后所有逻辑（拖动、命中、二级菜单坐标）都在镜像后的坐标系里，天然对称。
   */
  var isMirroredLayout: Boolean = false
    set(value) {
      if (field == value) return
      field = value
      requestLayout()
      invalidate()
    }

  var appLabelsVisible: Boolean = true
    set(value) {
      if (field == value) return
      field = value
      for (i in 0 until childCount) {
        (getChildAt(i) as? WidgetCardContainer)?.setAppLabelsVisible(value)
      }
    }

  /** 当前页 1×1 单格的图标内边距（dp），由 [WidgetPanelPage.iconPaddingDp] 下发。 */
  var appIconPaddingDp: Int = WidgetPanelPage.DEFAULT_ICON_PADDING_DP
    set(value) {
      val clamped = value.coerceIn(0, WidgetPanelPage.MAX_ICON_PADDING_DP)
      if (field == clamped) return
      field = clamped
      for (i in 0 until childCount) {
        (getChildAt(i) as? WidgetCardContainer)?.setIconPaddingDp(clamped)
      }
      requestLayout()
    }

  /** AppWidgetHostView 缓存作用域：悬浮面板与设置页预览必须隔离，避免争抢同一个宿主视图。 */
  var hostViewScope: String = WidgetPopupHost.OVERLAY_SCOPE

  internal var canvasPage: WidgetPanelPage? = null
  internal var dragStartPage: WidgetPanelPage? = null
  internal var canvasHostContext: Context? = null
  val currentPage: WidgetPanelPage? get() = canvasPage

  private val gridDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = 0x55FFFFFF
    style = Paint.Style.FILL
  }
  private val gridDotEditPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = 0x99FFFFFF.toInt()
    style = Paint.Style.FILL
  }
  private val dragPreviewPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = 0x664CAF50
    style = Paint.Style.FILL
  }
  private val resizePreviewFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = 0x33FFFFFF
    style = Paint.Style.FILL
  }
  private val resizePreviewStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = 0xCCFFFFFF.toInt()
    style = Paint.Style.STROKE
    strokeWidth = 2f * resources.displayMetrics.density
    pathEffect = DashPathEffect(floatArrayOf(12f, 8f), 0f)
  }
  private val previewRect = RectF()
  private val dragPreviewRect = RectF()
  private val stackBoundsFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = 0x1AFFFFFF
    style = Paint.Style.FILL
  }
  private val stackBoundsStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = 0x66FFFFFF
    style = Paint.Style.STROKE
    strokeWidth = 1.2f * resources.displayMetrics.density
    pathEffect = DashPathEffect(floatArrayOf(10f, 6f), 0f)
  }
  private val stackBoundsRect = RectF()

  internal var draggingChild: WidgetCardContainer? = null
  internal var draggingItem: WidgetPanelItem? = null
  internal var dragTouchOffsetX = 0f
  internal var dragTouchOffsetY = 0f
  internal var hoverCellX = -1
  internal var hoverCellY = -1
  internal var canvasInteractionActive = false
  internal var chromeTouchTarget: WidgetCardContainer? = null

  // ── 长按「二级菜单」────────────────────────────────────────────
  // 规格：长按应用 / 动作 / 快捷方式格子 → 在该格子周围弹一圈动作；
  // 不移动直接松手 = 以**小窗**打开该格子；移到某一项松手 = 执行那一项的动作。

  /** 二级菜单状态；null = 未弹出。 */
  /**
   * 分帧建卡的参数。
   *
   * 用**时间预算**而不是固定张数：卡片成本差别很大（小组件要建宿主视图、
   * 应用格子只建视图），固定 6 张时遇到重卡会把一帧拖到 100ms+，
   * 动画放完了内容还没铺满（"空位补上"）。按 8ms/帧 的预算尽量多建，
   * 单张超过预算就下一帧再继续。
   */
  private val BIND_FRAME_BUDGET_MS = 8L
  private val CARD_FADE_IN_MS = 140L

  /** 分帧建卡的代际号：收起 / 重新 bind 时自增，让旧的递归立刻停下。 */
  private var bindChunkToken = 0



  internal var subMenu: SubMenuState? = null

  /** 二级菜单里一项的绘制 / 命中信息（图标提前解析好，绘制时不再查表）。 */
  internal class SubMenuState(
    val anchorX: Float,
    val anchorY: Float,
    val items: List<WidgetPanelSubAction>,
    val icons: List<android.graphics.Bitmap?>,
    val itemRadiusPx: Float,
    /** 横向步长（项直径 + 横向间距）。 */
    val stepXPx: Float,
    /** 纵向步长（项直径 + 纵向间距）。 */
    val stepYPx: Float,
    val columns: Int,
    val rows: Int,
    val offsetXPx: Float,
    val offsetYPx: Float,
    val showLabels: Boolean,
    /** 图标绘制半径（按 iconSizePercent 折算过）。 */
    val iconRadiusPx: Float,
    /** 名称文字大小（px，按 labelSizePercent 折算过）。 */
    val labelTextSizePx: Float,
    /** 容器背景 alpha（0..255，按 backgroundAlphaPercent 折算过）。 */
    val backgroundAlpha: Int,
    /** 容器圆角（px）。 */
    val cornerRadiusPx: Float,
    /** 菜单级默认容器色；每格还有自己的覆盖色。 */
    val defaultContainerColor: Int,
    /** 菜单级默认文字 / 图标色；每格还有自己的覆盖色。 */
    val defaultLabelColor: Int,
    /** 每格的容器色（0 = 跟随默认）。 */
    val containerColors: List<Int>,
    /** 每格的图标色（0 = 跟随默认）。 */
    val iconTints: List<Int>,
    /** 每格的名称色（0 = 跟随默认）。 */
    val labelColors: List<Int>,
  ) {
    var hovered: Int = -1
    /**
     * 长按结算标记：手指在某一项上停满长按时间后，该动作**已按小窗执行**，
     * 松手时不能再执行一次（否则小窗 + 普通启动双开）。
     */
    var longPressConsumed: Boolean = false

    /**
     * 菜单弹出后手指是否移动过（超过 touchSlop）。
     *
     * 用来区分两种「松手在空白处」：
     * - 没移动 → 视为"只是长按了这个格子"，按原方式打开（应用 = 小窗）；
     * - 移动过 → 用户是在找菜单项没找到，**只收菜单，什么都不执行**。
     */
    var moved: Boolean = false

    /** 实际占用的行数（项目可能少于配置行数）。 */
    val usedRows: Int get() = ((items.size + columns - 1) / columns).coerceAtLeast(1)
  }

  /** 「在某一项上长按」的计时器：停满长按时间 → 该项以小窗打开。 */
  internal var subMenuLongPressRunnable: Runnable? = null
  internal var subMenuLongPressIndex: Int = -1

  /** 本次手势里「长按某一项」已经结算过：松手时不要再执行一次。 */
  internal var subMenuLongPressFired: Boolean = false

  // ── 没配二级菜单的格子：长按 = 直接按"小窗"打开 ──────────────────
  // 需求：长按弹菜单是"配置过菜单"的格子才有的；没配过的格子长按照旧行为
  // 直接以小窗打开（应用）/ 按原方式执行（动作、快捷方式），不能什么都不发生。

  /** 已触发长按、等待松手结算的格子（null = 没有）。 */
  internal var noMenuArmedChild: WidgetCardContainer? = null
  internal var noMenuTouchDownX = 0f
  internal var noMenuTouchDownY = 0f
  internal var noMenuTracking = false
  internal var noMenuPendingRunnable: Runnable? = null

  /**
   * 第 [index] 项的中心（绘制与命中都用它，保证「画哪儿点哪儿」）。
   *
   * 布局 = **行列网格**（按配置的行列数、可整体偏移），不再是一圈环绕：
   * 项目按行优先排列，整块以格子中心为基准居中；配置行数大于实际行数时，
   * 按配置行数的高度居中，这样"少放几个也不会跳位置"。
   */
  /** 当前 Shell 命令表（面板里回查命令名称/图标用；取不到就空表，退回默认文案）。 */
  private fun currentShellCommands(): List<com.slideindex.app.shell.ShellCommand> =
    runCatching {
      com.slideindex.app.overlay.panels.PanelRuntimeHooks.settingsSnapshot
        ?.invoke(context)
        ?.shellCommands
    }.getOrNull().orEmpty()

  /** 当前「我的直达」目录（二级菜单里的 LaunchShortcut 按 payloadKey 回查真实快捷方式图标）。 */
  private fun currentActivityShortcuts(): List<com.slideindex.app.activity.ActivityShortcut> =
    runCatching {
      com.slideindex.app.overlay.panels.PanelRuntimeHooks.settingsSnapshot
        ?.invoke(context)
        ?.activityShortcuts
    }.getOrNull().orEmpty()
  internal fun subMenuItemCenter(state: SubMenuState, index: Int): Pair<Float, Float> {
    // 排列顺序：**从右往左、从下往上**（第一个动作在右下角，往左铺满一行后向上换行）。
    // 与快捷轮盘的阅读方向一致：手指从格子中心弹出后，最近的通常是第一项。
    val rowFromBottom = index / state.columns
    val columnFromRight = index % state.columns
    val column = if (isMirroredLayout) columnFromRight else state.columns - 1 - columnFromRight
    val layoutRows = state.rows.coerceAtLeast(state.usedRows)
    val row = layoutRows - 1 - rowFromBottom
    val gridWidth = state.columns * state.stepXPx
    val gridHeight = layoutRows * state.stepYPx
    val effectiveOffsetX = if (isMirroredLayout) -state.offsetXPx else state.offsetXPx
    val left = state.anchorX - gridWidth / 2f + effectiveOffsetX
    val top = state.anchorY - gridHeight / 2f + state.offsetYPx
    val cx = left + state.stepXPx / 2f + column * state.stepXPx
    val cy = top + state.stepYPx / 2f + row * state.stepYPx
    return cx to cy
  }

  /**
   * 把当前悬停的二级菜单项推给 HUD：名称 + 长按进度环。
   *
   * progressKey 里带上悬停代际（[hoverToken]）：移到另一项时它必然变化，
   * HUD 的进度环从零重新开始 —— 与轮盘"换项即重新长按"完全一致。
   */
  internal var hoverToken: Int = 0

  private fun currentSettings(): AppSettings =
    runCatching {
      com.slideindex.app.overlay.panels.PanelRuntimeHooks.settingsSnapshot?.invoke(context)
    }.getOrNull() ?: AppSettings()

  private fun parseHudAction(raw: String?): GestureAction? {
    if (raw.isNullOrBlank()) return null
    QuickLauncherItemCodec.parseActionPayload(raw)?.let { return it }
    return raw.toIntOrNull()?.let { id ->
      runCatching { GestureAction.from(GestureActionType.fromId(id), "") }.getOrNull()
    }
  }

  /** 当前格子的单击动作：显式配置优先，否则是格子自带的默认目标。 */
  private fun clickActionFor(item: WidgetPanelItem): GestureAction? {
    parseHudAction(item.clickActionPayload)?.let { return it }
    return when (item.itemType) {
      ITEM_TYPE_APP ->
        if (item.packageName.isNotBlank()) {
          GestureAction.LaunchApp(packageName = item.packageName, cloneUserId = item.cloneUserId)
        } else null
      ITEM_TYPE_ACTION -> parseHudAction(item.intentUri)
      ITEM_TYPE_SHORTCUT -> runCatching { WidgetPanelShortcutAction.fromItem(item) }.getOrNull()
      else -> null
    }
  }

  private fun longPressActionFor(item: WidgetPanelItem): GestureAction? =
    parseHudAction(item.longPressActionPayload)

  private fun hudCellLabel(child: WidgetCardContainer): String =
    child.item.label.ifBlank { child.item.packageName.substringAfterLast('.') }.ifBlank { "打开" }

  private fun hudActionLabel(action: GestureAction): String = runCatching {
    when (action) {
      is GestureAction.LaunchApp -> {
        if (action.packageName.isBlank()) {
          "打开应用"
        } else {
          val pm = context.packageManager
          runCatching {
            pm.getApplicationLabel(pm.getApplicationInfo(action.packageName, 0)).toString()
          }.getOrDefault(action.packageName)
        }
      }
      is GestureAction.LaunchShortcut ->
        (com.slideindex.app.overlay.panels.PanelRuntimeHooks.launchShortcutLabel
          ?.invoke(action).orEmpty())
          .ifBlank { action.label.ifBlank { gestureActionLabelText(context, action) } }
      is GestureAction.ExecuteShellCommand ->
        com.slideindex.app.shell.ShellCommandLabelResolver
          .customLabelFor(action.command, currentShellCommands())
          ?.takeIf { it.isNotBlank() }
          ?: gestureActionLabelText(context, action)
      else -> gestureActionLabelText(context, action)
    }
  }.getOrNull().orEmpty().trim()

  private fun hudIconFor(
    child: WidgetCardContainer,
    action: GestureAction?,
  ): android.graphics.Bitmap? {
    if (action != null) {
      runCatching {
        com.slideindex.app.overlay.quickwheel.QuickWheelIconResolver
          .actionBitmapFor(context, action, 132)
          ?.asAndroidBitmap()
      }.getOrNull()?.let { return it }
      // 动作类格子（返回/主页/开关等）没有应用图标，QuickWheel 的 actionBitmapFor
      // 可能返回 null（轮盘里这类图标是矢量/文字字形）；退回到面板格子同款的动作图标位图。
      runCatching {
        com.slideindex.app.util.GestureActionIconBitmap.get(
          action = action,
          sizePx = 132,
          tintArgb = android.graphics.Color.WHITE,
          outlined = true,
          withPlate = true,
        )
      }.getOrNull()?.let { return it }
    }
    return noMenuIconFor(child)
  }

  /**
   * 实际窗口模式（全屏 / 小窗），跟随设置时按当前策略解析；
   * 只有「启动应用」类动作有窗口形态，其它动作返回 null。
   */
  private fun hudLaunchModeLabel(
    action: GestureAction,
    panelLaunchMode: Int,
    isLongPress: Boolean,
  ): String? {
    val fullscreen = runCatching {
      val settings = currentSettings()
      when (action) {
        is GestureAction.LaunchApp -> {
          val windowMode = when (panelLaunchMode) {
            WidgetPanelItem.LAUNCH_MODE_FULLSCREEN -> LaunchWindowMode.ALWAYS_FULLSCREEN
            WidgetPanelItem.LAUNCH_MODE_FREEFORM -> LaunchWindowMode.ALWAYS_FREE_WINDOW
            else -> action.windowMode
          }
          settings.shouldLaunchFullscreen(windowMode, isLongPress)
        }
        // 快捷方式没有面板级的强制窗口形态；按实际执行器的「长按上膛」规则解析。
        is GestureAction.LaunchShortcut -> {
          val longPressTriggered = isLongPress &&
            panelLaunchMode != WidgetPanelItem.LAUNCH_MODE_FULLSCREEN
          settings.shouldLaunchFullscreen(longPressTriggered)
        }
        else -> return null
      }
    }.getOrDefault(true)
    return if (fullscreen) "全屏" else "小窗"
  }

  private fun clickPanelLaunchMode(item: WidgetPanelItem): Int =
    if (item.clickActionPayload.isNotBlank() || item.itemType == ITEM_TYPE_APP) {
      item.clickLaunchMode
    } else {
      WidgetPanelItem.LAUNCH_MODE_FOLLOW_GLOBAL
    }

  /** 按住未满长按：显示单击动作与窗口模式（松手就会执行它）。 */
  private fun hudHoldState(child: WidgetCardContainer): WidgetPanelHudState {
    val item = child.item
    val action = clickActionFor(item)
    val title = action?.let { hudActionLabel(it) }?.takeIf { it.isNotBlank() } ?: hudCellLabel(child)
    val mode = action?.let { hudLaunchModeLabel(it, clickPanelLaunchMode(item), false) }
    val subtitle = when {
      action == null -> "松手打开"
      mode != null -> "松手${mode}打开"
      else -> "松手执行"
    }
    return WidgetPanelHudState(
      title = title,
      subtitle = subtitle,
      icon = hudIconFor(child, action),
      progressKey = "hold:${item.appWidgetId}:${item.clickActionPayload.hashCode()}:" +
        "${item.longPressActionPayload.hashCode()}:${item.subActions.size}",
      longPressMs = longPressTimeout.toInt(),
      showProgress = true,
    )
  }

  /**
   * 长按已达阈值：有长按动作显示长按动作；没有则展示单击动作 + 小窗兜底。
   * 也用于二级菜单已弹出但没有悬停项的 fallback（此时不移动松手会走这套）。
   */
  private fun hudArmedState(child: WidgetCardContainer): WidgetPanelHudState {
    val item = child.item
    val action = longPressActionFor(item)
    if (action != null) {
      val title = action.let { hudActionLabel(it) }.takeIf { it.isNotBlank() } ?: hudCellLabel(child)
      val mode = hudLaunchModeLabel(action, item.longPressLaunchMode, true)
      return WidgetPanelHudState(
        title = title,
        subtitle = if (mode != null) "松手${mode}打开" else "松手执行",
        icon = hudIconFor(child, action),
        progressKey = "armed:${item.appWidgetId}:${item.longPressActionPayload.hashCode()}:" +
          "${item.longPressLaunchMode}",
        longPressMs = longPressTimeout.toInt(),
        showProgress = false,
      )
    }
    val click = clickActionFor(item)
    val title = click?.let { hudActionLabel(it) }?.takeIf { it.isNotBlank() } ?: hudCellLabel(child)
    return WidgetPanelHudState(
      title = title,
      subtitle = "松手小窗打开",
      icon = hudIconFor(child, click),
      progressKey = "armed-fallback:${item.appWidgetId}",
      longPressMs = longPressTimeout.toInt(),
      showProgress = false,
    )
  }

  private fun hudSubMenuCancelState(child: WidgetCardContainer): WidgetPanelHudState =
    WidgetPanelHudState(
      title = "松手取消",
      subtitle = null,
      icon = hudIconFor(child, clickActionFor(child.item)),
      progressKey = "sub-cancel:${child.item.appWidgetId}:$hoverToken",
      longPressMs = longPressTimeout.toInt(),
      showProgress = false,
    )

  internal fun pushArmedHud(child: WidgetCardContainer) {
    WidgetPanelHud.show(hudArmedState(child))
  }

  internal fun pushSubMenuHud() {
    val state = subMenu ?: return WidgetPanelHud.clear()
    val hovered = state.hovered
    if (hovered < 0) {
      // 没移动过：松手仍会执行长按动作 / 小窗兜底，HUD 要显示这个「此时的动作」；
      // 已经移动过但落在空白处：松手只会取消，明确提示。
      val child = subMenuTouchChild ?: return WidgetPanelHud.clear()
      WidgetPanelHud.show(
        if (state.moved) hudSubMenuCancelState(child) else hudArmedState(child),
      )
      return
    }
    val item = state.items.getOrNull(hovered) ?: return WidgetPanelHud.clear()
    val clickMode = hudLaunchModeLabel(item.action, WidgetPanelItem.LAUNCH_MODE_FOLLOW_GLOBAL, false)
    val base = if (clickMode != null) "松手${clickMode}打开" else "松手执行"
    WidgetPanelHud.show(
      WidgetPanelHudState(
        title = WidgetPanelSubActions.displayName(context, item, currentShellCommands()),
        subtitle = if (state.longPressConsumed) {
          "长按已就绪，松手以小窗打开"
        } else {
          "$base · 停住不放转小窗"
        },
        icon = state.icons.getOrNull(hovered),
        progressKey = "sub:$hoverToken:$hovered",
        longPressMs = longPressTimeout.toInt(),
        showProgress = !state.longPressConsumed,
      ),
    )
  }

  /** 未配二级菜单的格子：长按 HUD（按住显示单击动作；上膛后显示长按动作/小窗兜底）。 */
  internal fun pushNoMenuHud(child: WidgetCardContainer, tracking: Boolean = false) {
    val armed = !tracking && noMenuArmedChild === child
    WidgetPanelHud.show(if (armed) hudArmedState(child) else hudHoldState(child))
  }

  /** 有二级菜单的格子：长按前先显示单击动作与长按进度。 */
  internal fun pushCellLongPressHud(child: WidgetCardContainer) {
    WidgetPanelHud.show(hudHoldState(child))
  }

  /** 格子 HUD 图标：优先缓存里已解析好的（和应用/快捷方式格子同一份缓存）。 */
  private fun noMenuIconFor(child: WidgetCardContainer): android.graphics.Bitmap? {
    val item = child.item
    WidgetCellIconLoader.peek("app:${item.packageName}")?.let { return it }
    return if (item.iconKey.isNotBlank()) {
      WidgetCellIconLoader.peek(WidgetCellIconLoader.customKey(item.iconKey, 132))
    } else {
      null
    }
  }

  /** 命中测试：返回菜单项下标，-1 = 不在任何一项上（= 视为「没移动」）。 */
  internal fun subMenuHitAt(x: Float, y: Float): Int {
    val state = subMenu ?: return -1
    var best = -1
    var bestDistance = Float.MAX_VALUE
    for (index in state.items.indices) {
      val (cx, cy) = subMenuItemCenter(state, index)
      val dx = x - cx
      val dy = y - cy
      val distance = kotlin.math.hypot(dx, dy)
      // 命中半径略大于绘制半径：手指边缘压到也算选中，少一点"松开没反应"。
      if (distance <= state.itemRadiusPx * 1.4f && distance < bestDistance) {
        best = index
        bestDistance = distance
      }
    }
    return best
  }

  /** 弹出 / 收起二级菜单。 */
  internal fun showSubMenu(child: WidgetCardContainer) {
    val actions = WidgetPanelSubActions.parse(child.item.subActions)
    if (actions.isEmpty()) {
      subMenu = null
      invalidate()
      return
    }
    // 布局（列/行/偏移）优先用**全局设置**，外观（尺寸/圆角/颜色等）仍逐项生效。
    // 布局（列/行/偏移/间距）是**每格自己**的设置（编辑器里可改，含默认值一键恢复）。
    val config = child.item.subMenu.normalized()
    val dm = resources.displayMetrics
    // 容器尺寸 / 圆角 / 间距 / 图标占比 / 文字大小 / 背景不透明度全部来自配置，
    // 口径与快捷轮盘的容器外观参数一致。
    val itemDiameter = config.containerSizeDp * dm.density
    val itemRadius = itemDiameter / 2f
    val iconPx = (itemDiameter * config.iconSizePercent / 100f).toInt().coerceAtLeast(1)
    val anchorX = child.left + child.translationX + child.width / 2f
    val anchorY = child.top + child.translationY + child.height / 2f
    // 每格颜色：0 = 跟随菜单级设置。
    val containerColors = actions.map { it.containerColorArgb.takeIf { c -> c != 0L }?.toInt() ?: 0 }
    val iconTints = actions.map { it.iconTintArgb.takeIf { c -> c != 0L }?.toInt() ?: 0 }
    // **图标**颜色：容器是浅色就画深色图标、深色就画白色（自动反色）；
    // 用户显式设过「图标颜色」就按用户的。
    val autoIconTintFor: (Int) -> Int = { index ->
      val background = containerColors.getOrNull(index).takeIf { it != 0 }
        ?: config.containerColorArgb.toInt()
      if (androidx.core.graphics.ColorUtils.calculateLuminance(background) > 0.5) {
        0xFF333333.toInt()
      } else {
        0xFFFFFFFF.toInt()
      }
    }
      // ── 二级菜单不许越出屏幕：先按「网格尺寸 + 偏移」算出整块位置，
      //    再把偏移收敛到画布范围内（无论行列数/偏移怎么调都不会跑出屏幕）。
      //    这样锚点仍指向格子中心，只是把整块往里挪。
      val stepX = itemDiameter + config.itemGapXDp * dm.density
      val stepY = itemDiameter + config.itemGapYDp * dm.density
      val usedRowCount = ((actions.size + config.columns - 1) / config.columns).coerceAtLeast(1)
      val layoutRowCount = config.rows.coerceAtLeast(usedRowCount)
      val gridWidthPx = config.columns * stepX
      val gridHeightPx = layoutRowCount * stepY
      val edgeMarginPx = 4f * dm.density
      var resolvedOffsetX = config.offsetXDp * dm.density
      var resolvedOffsetY = config.offsetYDp * dm.density
      val rawLeft = anchorX - gridWidthPx / 2f + resolvedOffsetX
      if (rawLeft < edgeMarginPx) {
        resolvedOffsetX += edgeMarginPx - rawLeft
      } else if (rawLeft + gridWidthPx > width - edgeMarginPx) {
        resolvedOffsetX -= (rawLeft + gridWidthPx) - (width - edgeMarginPx)
      }
      val rawTop = anchorY - gridHeightPx / 2f + resolvedOffsetY
      if (rawTop < edgeMarginPx) {
        resolvedOffsetY += edgeMarginPx - rawTop
      } else if (rawTop + gridHeightPx > height - edgeMarginPx) {
        resolvedOffsetY -= (rawTop + gridHeightPx) - (height - edgeMarginPx)
      }
    subMenu = SubMenuState(
      anchorX = anchorX,
      anchorY = anchorY,
      items = actions,
      icons = actions.mapIndexed { index, item ->
        // 图标色优先级：本格覆盖 → 菜单级「图标颜色」→ 按容器背景自动反色。
        val tint = iconTints[index].takeIf { it != 0 }
          ?: config.iconColorArgb.toInt().takeIf { it != 0 }
          ?: autoIconTintFor(index)
        WidgetPanelSubActions.icon(
          context,
          item,
          iconPx,
          tint,
          currentShellCommands(),
          currentActivityShortcuts(),
        )
      },
      itemRadiusPx = itemRadius,
      stepXPx = stepX,
      stepYPx = stepY,
      columns = config.columns,
      rows = config.rows,
      offsetXPx = resolvedOffsetX,
      offsetYPx = resolvedOffsetY,
      showLabels = config.showLabels,
      iconRadiusPx = iconPx / 2f,
      labelTextSizePx = 11f * config.labelSizePercent / 100f * dm.density,
      backgroundAlpha = (255 * config.backgroundAlphaPercent / 100f).toInt().coerceIn(0, 255),
      cornerRadiusPx = config.containerCornerDp * dm.density,
      defaultContainerColor = config.containerColorArgb.toInt(),
      defaultLabelColor = config.labelColorArgb.toInt(),
      containerColors = containerColors,
      iconTints = iconTints,
      labelColors = actions.map { it.labelColorArgb.takeIf { c -> c != 0L }?.toInt() ?: 0 },
    )
    // 菜单开着时禁止**所有父容器**拦截手势：面板外侧是「左右滑动切页」的 ViewPager、
    // 内侧是竖向滚动的 RecyclerView，不禁止的话手指一划就被它们抢走
    // （真机反馈「左右滑切成切页、上下滑菜单消失」）。
    requestDisallowInterceptAllParents(true)
    invalidate()
  }

  internal fun dismissSubMenu() {
    if (subMenu == null) return
    cancelSubMenuLongPress()
    subMenu = null
    WidgetPanelHud.clear()
    // 菜单收起 → 把手势还给父容器（切页 / 滚动）。
    requestDisallowInterceptAllParents(false)
    invalidate()
  }

  /** 取消「指着某一项长按 = 小窗」的计时。 */
  internal fun cancelSubMenuLongPress() {
    subMenuLongPressRunnable?.let { removeCallbacks(it) }
    subMenuLongPressRunnable = null
    subMenuLongPressIndex = -1
  }

  private val subMenuScrimPaint = Paint().apply { color = 0x88000000.toInt() }
  private val subMenuItemPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = 0xF2FFFFFF.toInt()
    style = Paint.Style.FILL
  }
  private val subMenuItemHoverPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = 0xFF3478F6.toInt()
    style = Paint.Style.FILL
  }

  /** 长按"上膛"（松手即以小窗打开）时的底色：与普通选中区分开，用户能预期结果。 */
  private val subMenuItemArmedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = 0xFF2E9E5B.toInt()
    style = Paint.Style.FILL
  }
  private val subMenuLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = 0xFFFFFFFF.toInt()
    textAlign = Paint.Align.CENTER
  }
  /** 悬停 / 上膛时的蓝色描边（框选效果，轮盘同款）。 */
  private val subMenuItemBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    color = 0xFF3478F6.toInt()
  }

  private fun drawSubMenu(canvas: Canvas) {
    val state = subMenu ?: return
    canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), subMenuScrimPaint)
    val textSize = state.labelTextSizePx
    subMenuLabelPaint.textSize = textSize
    for (index in state.items.indices) {
      val (cx, cy) = subMenuItemCenter(state, index)
      val hovered = state.hovered == index
      val armed = hovered && state.longPressConsumed
      // 名称画在容器**外面**（菜单暗色遮罩上），不跟容器颜色反色：
      // 优先该格自己的名称色，否则用菜单级名称色（默认白）。
      val labelColor = state.labelColors.getOrNull(index).takeIf { it != null && it != 0 }
        ?: state.defaultLabelColor
      // 容器色：每格自己的 → 菜单级默认；选中 / 上膛时换成对应强调色但保留 alpha。
      val baseColor = state.containerColors.getOrNull(index).takeIf { it != null && it != 0 }
        ?: state.defaultContainerColor
      val r = state.itemRadiusPx
      val rect = android.graphics.RectF(cx - r, cy - r, cx + r, cy + r)
      // 底色保持用户配置不变；悬停 = 蓝色**描边框选**（轮盘同款），不再整格填蓝/填绿。
      subMenuItemPaint.color = baseColor
      subMenuItemPaint.alpha = state.backgroundAlpha
      canvas.drawRoundRect(rect, state.cornerRadiusPx, state.cornerRadiusPx, subMenuItemPaint)
      if (hovered) {
        subMenuItemBorderPaint.color = 0xFF3478F6.toInt()
        subMenuItemBorderPaint.strokeWidth =
          (if (armed) 3.5f else 2.5f) * resources.displayMetrics.density
        subMenuItemBorderPaint.alpha = 255
        canvas.drawRoundRect(
          rect,
          state.cornerRadiusPx,
          state.cornerRadiusPx,
          subMenuItemBorderPaint,
        )
      }
      state.icons[index]?.let { icon ->
        val half = state.iconRadiusPx
        val dst = android.graphics.RectF(cx - half, cy - half, cx + half, cy + half)
        canvas.drawBitmap(icon, null, dst, null)
      }
      // 名称：开了「显示名称」就每项都画（与轮盘一致）；否则只在指着的那项画，
      // 避免一排小圆点猜不出是什么。
      if (state.showLabels || hovered) {
        val label = WidgetPanelSubActions.displayName(context, state.items[index], currentShellCommands())
        if (label.isNotBlank()) {
          subMenuLabelPaint.color = labelColor
          canvas.drawText(label, cx, cy + state.itemRadiusPx + textSize * 1.15f, subMenuLabelPaint)
        }
      }
    }
  }


  internal val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
  internal val longPressTimeout = ViewConfiguration.getLongPressTimeout().toLong()
  internal var blankTouchTracking = false
  internal var blankTouchDownX = 0f
  internal var blankTouchDownY = 0f
  internal var pendingLongPress: Runnable? = null

  // 长按二级菜单的待触发状态（与「长按空白进编辑」那套互不干扰）。
  internal var pendingSubMenuLongPress: Runnable? = null
  internal var subMenuTouchChild: WidgetCardContainer? = null
  internal var subMenuTouchDownX = 0f
  internal var subMenuTouchDownY = 0f
  internal var subMenuTouchTracking = false

  internal var pendingDragChild: WidgetCardContainer? = null
  internal var pendingDragDownX = 0f
  internal var pendingDragDownY = 0f
  /** 排长按时那次按下的 `MotionEvent.downTime`；FIRE 时与当前手势比对，防止跨手势误触发。 */
  internal var pendingDragDownTime = 0L
  internal var pendingDragLongPress: Runnable? = null
  // 编辑模式「点按」判定：按下点与抬起点的距离 ≤ touchSlop 才算点按（不是拖拽/滚动）。
  internal var editTapDownX = 0f
  internal var editTapDownY = 0f
  internal var browseTouchChild: WidgetCardContainer? = null
  internal var browseTouchDownX = 0f
  internal var browseTouchDownY = 0f
  internal var browseTouchTracking = false
  internal var browseLongPressConsumed = false
  /**
   * 长按动作已上膛、等待松手执行（与“内容卡长按进编辑”的 [browseLongPressConsumed] 区分）。
   * null = 本次手势没有待执行的长按动作。
   */
  internal var browseLongPressArmedChild: WidgetCardContainer? = null
  internal var pendingBrowseLongPress: Runnable? = null

  internal val nestedScrollChildHelper = NestedScrollingChildHelper(this)
  internal var panelScrollLastY = 0f
  internal var panelScrollDownX = 0f
  internal var panelScrollDownY = 0f
  internal var panelScrollActive = false
  internal var panelScrollTouchTarget: WidgetCardContainer? = null

  internal var lastBindKey: BindKey? = null
  private var lastGridStepPx = 0

  private val touchHandler = WidgetCanvasTouchHandler(this)

  init {
    clipChildren = false
    clipToPadding = false
    setWillNotDraw(true)
    isNestedScrollingEnabled = true
    nestedScrollChildHelper.isNestedScrollingEnabled = true
  }

  internal fun superDispatchTouchEvent(event: MotionEvent): Boolean =
    super.dispatchTouchEvent(event)

  fun syncDynamicRowCount() {
    val page = canvasPage ?: return
    val targetRows = maxOf(page.rowCount, page.visibleRowCount).coerceAtLeast(1)
    if (pageRowCount != targetRows) {
      pageRowCount = targetRows
      requestLayout()
      invalidate()
    }
  }

  fun ensureBufferRowsBelow(requiredMaxY: Int) {
    if (!editMode) return
    val minNeededRows = requiredMaxY + EDIT_MODE_BUFFER_ROWS
    if (minNeededRows > pageRowCount) {
      pageRowCount = minNeededRows
      requestLayout()
      invalidate()
    }
  }

  fun bind(page: WidgetPanelPage, hostContext: Context) {
    WidgetPanelProbe.canvasRebind(page.id, page.items.size)
    canvasHostContext = hostContext
    canvasPage = page
    pageColumnCount = page.columnCount
    syncDynamicRowCount()
    lastBindKey = WidgetCanvasLayoutGeometry.bindKeyFor(page)

    // ⚠️ 卡片**分帧**建，不再一帧内全建完：
    // 呼出时要先让窗口 + 入场动画跑起来，把所有卡片一次性建完会把这一帧卡死
    // （小组件/图标越多越久），看起来就是"呼出顿一下"。
    // 现在每帧只建 CHUNK 张，卡片自己淡入，动画期间逐步铺满 —— 观感是"弹出来"。
    removeAllViews()
    val items = page.items
    if (items.isEmpty()) {
      postRefreshAllWidgetLayouts()
      requestLayout()
      invalidate()
      return
    }
    if (!chunkedCardBinding) {
      // 动画关掉时与上游一致：一帧建完，首帧就是完整面板。
      for (item in items) {
        addWidgetCard(hostContext, item)
      }
      postRefreshAllWidgetLayouts()
      requestLayout()
      invalidate()
      return
    }
    bindChunkToken = ++bindGeneration
    val token = bindChunkToken
    fun buildChunk(start: Int) {
      if (token != bindChunkToken || token != bindGeneration) return
      val frameStartNs = System.nanoTime()
      var index = start
      while (index < items.size) {
        val card = addWidgetCard(hostContext, items[index])
        // 逐个淡入并带一点「错峰」：看起来是依次铺开，而不是一坨同时闪出来。
        card.alpha = 0f
        card.translationY = 6f * resources.displayMetrics.density
        card.animate()
          .alpha(1f)
          .translationY(0f)
          .setStartDelay((index % 8) * 12L)
          .setDuration(CARD_FADE_IN_MS)
          .setInterpolator(android.view.animation.DecelerateInterpolator())
          .start()
        index++
        // 至少建一张；之后按 8ms 预算，超了就把剩下的丢给下一帧。
        val elapsedMs = (System.nanoTime() - frameStartNs) / 1_000_000
        if (elapsedMs >= BIND_FRAME_BUDGET_MS) break
      }
      if (index < items.size) {
        post { buildChunk(index) }
      } else {
        requestLayout()
        invalidate()
        // 小组件宿主视图的最终排版放在淡入动画之后再做：
        // 它要逐张测量/缩放宿主视图，压在最后一帧会和动画抢主线程（"最后卡一下"）。
        postDelayed({ postRefreshAllWidgetLayouts() }, CARD_FADE_IN_MS + 60L)
      }
    }
    requestLayout()
    invalidate()
    post { buildChunk(0) }
  }

  /** 取消尚未执行的分帧建卡（收起 / 重新 bind 时调用）。 */
  internal fun cancelPendingBind() {
    bindChunkToken++
  }

  fun bindIfNeeded(page: WidgetPanelPage, hostContext: Context) {
    WidgetCanvasLayoutGeometry.bindIfNeeded(this, page, hostContext)
  }

  fun removeWidgetCard(appWidgetId: Int) {
    val page = canvasPage ?: return
    if (page.items.none { it.appWidgetId == appWidgetId }) return
    canvasPage = WidgetPanelGridLogic.removeItem(page, appWidgetId)
    for (i in childCount - 1 downTo 0) {
      val child = getChildAt(i) as? WidgetCardContainer ?: continue
      if (child.item.appWidgetId == appWidgetId) {
        removeViewAt(i)
        break
      }
    }
    canvasPage?.let { lastBindKey = WidgetCanvasLayoutGeometry.bindKeyFor(it) }
    syncDynamicRowCount()
    requestLayout()
    invalidate()
  }

  fun activeStackIndex(stackId: String): Int {
    val page = canvasPage ?: return 0
    val group = WidgetPanelStackLogic.stackItems(page, stackId)
    if (group.size <= 1) return 0
    return (activeStackIndexMap[stackId] ?: 0).coerceIn(0, group.lastIndex)
  }

  fun setActiveStackIndex(stackId: String, targetIndex: Int): Boolean {
    val page = canvasPage ?: return false
    val group = WidgetPanelStackLogic.stackItems(page, stackId)
    if (group.size <= 1) return false
    val current = (activeStackIndexMap[stackId] ?: 0).coerceIn(0, group.lastIndex)
    val clamped = targetIndex.coerceIn(0, group.lastIndex)
    if (clamped == current) return false
    return switchStackWithAnimation(stackId, group, current, clamped, if (clamped > current) 1 else -1)
  }

  fun cycleStack(stackId: String, delta: Int): Boolean {
    val page = canvasPage ?: return false
    val group = WidgetPanelStackLogic.stackItems(page, stackId)
    if (group.size <= 1) return false
    val current = (activeStackIndexMap[stackId] ?: 0).coerceIn(0, group.lastIndex)
    val next = WidgetPanelStackLogic.nextIndex(
      currentIndex = current,
      delta = delta,
      count = group.size,
      loopDisabled = group.first().stackLoopDisabled,
    )
    if (next == current) return false
    return switchStackWithAnimation(stackId, group, current, next, if (delta >= 0) 1 else -1)
  }

  private fun switchStackWithAnimation(
    stackId: String,
    group: List<WidgetPanelItem>,
    currentIndex: Int,
    nextIndex: Int,
    direction: Int,
  ): Boolean {
    val outgoingView = findChildByWidgetId(group[currentIndex].appWidgetId)
    val incomingView = findChildByWidgetId(group[nextIndex].appWidgetId)
    activeStackIndexMap[stackId] = nextIndex

    if (outgoingView == null || incomingView == null || outgoingView == incomingView) {
      requestLayout()
      invalidate()
      return true
    }

    val slideDist = (outgoingView.width.takeIf { it > 0 } ?: currentGridStepPx.coerceAtLeast(100)) * 0.35f
    val interp = android.view.animation.DecelerateInterpolator()
    val durationMs = 200L

    animatingStackViews.add(outgoingView.item.appWidgetId)
    animatingStackViews.add(incomingView.item.appWidgetId)

    outgoingView.animate().cancel()
    incomingView.animate().cancel()

    incomingView.visibility = View.VISIBLE
    incomingView.setStackIndicator(nextIndex, group.size)
    if (currentGridStepPx > 0) {
      val incomingItem = incomingView.item
      val childW = incomingView.previewLayoutWidthPx(currentGridStepPx)
      val childH = incomingView.previewLayoutHeightPx(currentGridStepPx)
      incomingView.measure(
        MeasureSpec.makeMeasureSpec(childW, MeasureSpec.EXACTLY),
        MeasureSpec.makeMeasureSpec(childH, MeasureSpec.EXACTLY),
      )
      val left = paddingLeft + incomingItem.x * currentGridStepPx
      val top = paddingTop + incomingItem.y * currentGridStepPx
      incomingView.layout(left, top, left + childW, top + childH)
    }
    incomingView.translationX = direction * slideDist
    incomingView.alpha = 0f
    incomingView.bringToFront()
    incomingView.animate()
      .translationX(0f)
      .alpha(1f)
      .setDuration(durationMs)
      .setInterpolator(interp)
      .withEndAction {
        animatingStackViews.remove(incomingView.item.appWidgetId)
        incomingView.translationX = 0f
        incomingView.alpha = 1f
      }
      .start()

    outgoingView.animate()
      .translationX(-direction * slideDist)
      .alpha(0f)
      .setDuration(durationMs)
      .setInterpolator(interp)
      .withEndAction {
        animatingStackViews.remove(outgoingView.item.appWidgetId)
        outgoingView.translationX = 0f
        outgoingView.alpha = 1f
        val nowActive = activeStackIndexMap[stackId]
        if (nowActive != currentIndex) {
          outgoingView.visibility = View.GONE
          outgoingView.setStackIndicator(0, 1)
        }
      }
      .start()

    invalidate()
    return true
  }

  fun updateDragStackTargetHighlight(targetId: Int?) {
    if (dragStackTargetId == targetId) return
    dragStackTargetId = targetId
    for (i in 0 until childCount) {
      val child = getChildAt(i) as? WidgetCardContainer ?: continue
      child.setStackTargetHighlighted(targetId != null && child.item.appWidgetId == targetId)
    }
    val hint = if (targetId != null) {
      val page = canvasPage
      val target = page?.items?.firstOrNull { it.appWidgetId == targetId }
      if (target != null && page != null) {
        val existingCount = if (target.isStacked) WidgetPanelStackLogic.stackItems(page, target.stackId).size else 0
        if (existingCount > 1) {
          context.getString(R.string.widget_drag_stack_add, existingCount, existingCount + 1)
        } else {
          val targetName = target.label.ifBlank {
            target.componentType.ifBlank { context.getString(R.string.widget_type_component) }
          }
          context.getString(R.string.widget_drag_stack_into, targetName)
        }
      } else null
    } else null
    onStackHintChanged?.invoke(hint)
  }

  internal fun findBestStackTargetId(dragging: WidgetCardContainer): Int? {
    val moving = dragUnitRect(
      item = dragging.item,
      left = dragging.left + dragging.translationX,
      top = dragging.top + dragging.translationY,
    )
    var bestId: Int? = null
    var bestRatio = 0f
    for (i in 0 until childCount) {
      val candidate = getChildAt(i) as? WidgetCardContainer ?: continue
      if (candidate == dragging || candidate.visibility != View.VISIBLE) continue
      if (dragging.item.isStacked && candidate.item.stackId == dragging.item.stackId) continue
      val targetRect = dragUnitRect(
        item = candidate.item,
        left = candidate.left + candidate.translationX,
        top = candidate.top + candidate.translationY,
      )
      val ratio = WidgetPanelStackLogic.computeStackOverlapRatio(moving, targetRect) ?: continue
      if (ratio > bestRatio) {
        bestRatio = ratio
        bestId = candidate.item.appWidgetId
      }
    }
    return bestId
  }

  /**
   * 叠放命中判定用的矩形：堆叠按整组并集包围框，单卡就是自己的格子范围。
   * 不能只拿堆叠当前显示的那张小卡去判定，否则大堆叠很容易被判断成没有叠到。
   */
  private fun dragUnitRect(
    item: WidgetPanelItem,
    left: Float,
    top: Float,
  ): WidgetPanelStackLogic.RectF {
    val step = currentGridStepPx
    val bounds = if (item.isStacked) {
      canvasPage?.let { WidgetPanelStackLogic.stackBounds(it, item.stackId) }
    } else {
      null
    }
    if (bounds == null || step <= 0) {
      return WidgetPanelStackLogic.RectF(
        left = left,
        top = top,
        right = left + item.spanX * step,
        bottom = top + item.spanY * step,
      )
    }
    val unionLeft = left + (bounds.left - item.x) * step
    val unionTop = top + (bounds.top - item.y) * step
    return WidgetPanelStackLogic.RectF(
      left = unionLeft,
      top = unionTop,
      right = unionLeft + bounds.spanX * step,
      bottom = unionTop + bounds.spanY * step,
    )
  }

  fun dissolveStackAndCommit(stackId: String) {
    val page = canvasPage ?: return
    val updated = WidgetPanelStackLogic.dissolveStack(page, stackId)
    if (updated != page) {
      activeStackIndexMap.remove(stackId)
      commitPageChange(updated)
    }
  }

  fun deleteStackAndCommit(stackId: String) {
    val page = canvasPage ?: return
    val updated = WidgetPanelStackLogic.deleteStack(page, stackId)
    if (updated != page) {
      activeStackIndexMap.remove(stackId)
      commitPageChange(updated)
    }
  }

  fun toggleStackLoopAndCommit(stackId: String) {
    val page = canvasPage ?: return
    val group = WidgetPanelStackLogic.stackItems(page, stackId)
    if (group.isEmpty()) return
    val nextDisabled = !group.first().stackLoopDisabled
    val updated = WidgetPanelStackLogic.setStackLoopDisabled(page, stackId, nextDisabled)
    commitPageChange(updated)
  }

  fun ejectStackItemAndCommit(stackId: String, appWidgetId: Int) {
    val page = canvasPage ?: return
    val updated = WidgetPanelStackLogic.ejectFromStack(page, stackId, appWidgetId)
    if (updated != page) {
      val remaining = WidgetPanelStackLogic.stackItems(updated, stackId)
      if (remaining.size <= 1) activeStackIndexMap.remove(stackId)
      else activeStackIndexMap[stackId] = (activeStackIndexMap[stackId] ?: 0).coerceIn(0, remaining.lastIndex)
      commitPageChange(updated)
    }
  }

  fun reorderStackAndCommit(stackId: String, orderedIds: List<Int>) {
    val page = canvasPage ?: return
    val updated = WidgetPanelStackLogic.reorderStack(page, stackId, orderedIds)
    if (updated != page) {
      commitPageChange(updated)
    }
  }

  fun removeStackSingleItemAndCommit(stackId: String, appWidgetId: Int) {
    val page = canvasPage ?: return
    val removedPage = WidgetPanelStackLogic.normalizeSingleItemStacks(
      page.copy(items = page.items.filterNot { it.appWidgetId == appWidgetId }),
    )
    removeWidgetCard(appWidgetId)
    val remaining = WidgetPanelStackLogic.stackItems(removedPage, stackId)
    if (remaining.size <= 1) activeStackIndexMap.remove(stackId)
    else activeStackIndexMap[stackId] = (activeStackIndexMap[stackId] ?: 0).coerceIn(0, remaining.lastIndex)
    commitPageChange(removedPage)
  }

  /** 为 true 时每次创建独立的 AppWidgetHostView，避免画廊预览/编辑器/浮窗互相抢占同一缓存视图。 */
  var isolateHostViews: Boolean = false

  /** 为 true 时彻底跳过 View 树触摸分发（用于画廊/添加页缩略预览，避免阻断父列表上下/左右滚动）。 */
  var previewNoTouch: Boolean = false

  /** 为 true 时作为内嵌只读画布：只放行子图标/小组件点击，不接管滑动、不阻止外层面板滚动/切页。 */
  var embeddedInteractive: Boolean = false

  fun addWidgetCard(hostContext: Context, item: WidgetPanelItem): WidgetCardContainer {
    // 小组件宿主视图在**建卡时同步取**（与上游一致）：binder 量很小，
    // 同步做的好处是窗口首帧就是完整面板，不会出现"小组件位置先空白一下"。
    // 真正影响呼出速度的是图标解析，那部分已经全部挪到后台线程。
    val hostView = if (item.itemType == ITEM_TYPE_WIDGET) {
      WidgetPopupHost.obtainHostView(
        hostContext,
        item.appWidgetId,
        hostViewScope,
        useCache = !isolateHostViews,
      )
    } else null
    val container = WidgetCardContainer(context, item, hostView, hostViewScope).apply {
      onDelete = {
        val current = this.item
        val page = canvasPage
        val stackCount = if (current.isStacked && page != null) {
          WidgetPanelStackLogic.stackItems(page, current.stackId).size
        } else 0
        if (stackCount > 1 && onStackRemoveRequested != null) {
          onStackRemoveRequested?.invoke(current.stackId, current, stackCount)
        } else {
          val widgetId = current.appWidgetId
          removeWidgetCard(widgetId)
          onItemRemoved?.invoke(widgetId)
        }
      }
      onConfigure = { onConfigureWidget?.invoke(item.appWidgetId) }
      onEditItem = { onItemEditRequested?.invoke(this.item) }
      onStackManage = { stackId -> onStackManageRequested?.invoke(stackId) }
      onCycleStack = { if (this.item.isStacked) cycleStack(this.item.stackId, 1) }
      onResize = { spanX, spanY ->
        commitItemChange(this.item.copy(spanX = spanX, spanY = spanY))
      }
      onInteractionActiveChange = { active -> updateInteractionActive(active) }
      setEditMode(editMode)
      layoutParams = LayoutParams(0, 0)
    }
    container.setAppLabelsVisible(appLabelsVisible)
    container.setIconPaddingDp(appIconPaddingDp)
    addView(container)
    container.post { container.updateScalableTargetFromContainer() }
    return container
  }

  fun refreshAllWidgetLayouts() {
    for (i in 0 until childCount) {
      (getChildAt(i) as? WidgetCardContainer)?.refreshWidgetLayout(force = true)
    }
  }

  fun notifyResizePreviewChanged() {
    invalidate()
  }

  fun commitItemChange(item: WidgetPanelItem) {
    val page = canvasPage ?: return
    if (!WidgetPanelGridLogic.isAreaFree(
        page = page,
        x = item.x,
        y = item.y,
        spanX = item.spanX,
        spanY = item.spanY,
        ignoreWidgetId = item.appWidgetId,
        ignoreStackId = item.stackId.takeIf { it.isNotBlank() },
      )
    ) {
      requestLayout()
      return
    }
    val updatedPage = WidgetPanelGridLogic.upsertItem(page, item)
    canvasPage = updatedPage
    lastBindKey = WidgetCanvasLayoutGeometry.bindKeyFor(updatedPage)
    findChildByWidgetId(item.appWidgetId)?.let { child ->
      child.syncItem(item)
      child.refreshWidgetLayout(force = true)
    }
    syncDynamicRowCount()
    requestLayout()
    onPageCommitted?.invoke(updatedPage)
    onItemChanged?.invoke(item)
  }

  fun commitPageChange(updatedPage: WidgetPanelPage) {
    val neededRowCount = updatedPage.items.maxOfOrNull { it.y + it.spanY } ?: updatedPage.rowCount
    val normalizedPage = if (neededRowCount > updatedPage.rowCount) {
      updatedPage.copy(rowCount = neededRowCount)
    } else {
      updatedPage
    }
    canvasPage = normalizedPage
    lastBindKey = WidgetCanvasLayoutGeometry.bindKeyFor(normalizedPage)
    WidgetCanvasLayoutGeometry.syncItemsFromPage(this, normalizedPage)
    syncDynamicRowCount()
    requestLayout()
    invalidate()
    onPageCommitted?.invoke(normalizedPage)
  }

  fun applyDragLiveReorderPreview() {
    val initialPage = dragStartPage ?: return
    val dragging = draggingChild ?: return
    val item = draggingItem ?: return
    val hoverX = hoverCellX
    val hoverY = hoverCellY
    if (hoverX < 0 || hoverY < 0) return

    val previewPage = WidgetPanelGridLogic.moveItemInsert(initialPage, item, hoverX, hoverY)
    val step = currentGridStepPx
    if (step <= 0) return

    for (i in 0 until childCount) {
      val child = getChildAt(i) as? WidgetCardContainer ?: continue
      if (child == dragging) continue
      val targetItem = previewPage.items.find { it.appWidgetId == child.item.appWidgetId } ?: child.item
      val targetLeft = paddingLeft + visualColumnOf(targetItem.x, targetItem.spanX) * step
      val targetTop = paddingTop + targetItem.y * step
      val targetTransX = (targetLeft - child.left).toFloat()
      val targetTransY = (targetTop - child.top).toFloat()
      val prev = lastLiveTargetTranslations[child.item.appWidgetId]
      if (prev != null && kotlin.math.abs(prev.first - targetTransX) < 0.5f && kotlin.math.abs(prev.second - targetTransY) < 0.5f) {
        continue
      }
      lastLiveTargetTranslations[child.item.appWidgetId] = targetTransX to targetTransY

      val distPx = kotlin.math.hypot(
        (targetTransX - child.translationX).toDouble(),
        (targetTransY - child.translationY).toDouble(),
      )
      val adaptiveDuration = (distPx / 2.2).toLong().coerceIn(280L, 480L)
      child.animate().cancel()
      child.animate()
        .translationX(targetTransX)
        .translationY(targetTransY)
        .setDuration(adaptiveDuration)
        .setInterpolator(android.view.animation.PathInterpolator(0.35f, 0f, 0.25f, 1f))
        .start()
    }
  }

  /** 松手时把其余卡片平滑过渡到最终目标页的格位，避免先硬切归零再跳位。 */
  fun animateAllChildrenToPage(
    targetPage: WidgetPanelPage,
    excluded: WidgetCardContainer,
    durationMs: Long,
  ) {
    val step = currentGridStepPx
    if (step <= 0) return
    val interp = android.view.animation.PathInterpolator(0.35f, 0f, 0.25f, 1f)
    for (i in 0 until childCount) {
      val child = getChildAt(i) as? WidgetCardContainer ?: continue
      if (child == excluded) continue
      val targetItem = targetPage.items.find { it.appWidgetId == child.item.appWidgetId } ?: child.item
      val targetTransX = (paddingLeft + targetItem.x * step - child.left).toFloat()
      val targetTransY = (paddingTop + targetItem.y * step - child.top).toFloat()
      child.animate().cancel()
      child.animate()
        .translationX(targetTransX)
        .translationY(targetTransY)
        .setDuration(durationMs)
        .setInterpolator(interp)
        .start()
    }
  }

  fun resetAllChildrenLiveTranslations() {
    lastLiveTargetTranslations.clear()
    for (i in 0 until childCount) {
      val child = getChildAt(i) as? WidgetCardContainer ?: continue
      if (child != draggingChild) {
        child.animate().cancel()
        child.translationX = 0f
        child.translationY = 0f
      }
    }
  }

  internal fun findChildByWidgetId(appWidgetId: Int): WidgetCardContainer? {
    for (i in 0 until childCount) {
      val child = getChildAt(i) as? WidgetCardContainer ?: continue
      if (child.item.appWidgetId == appWidgetId) return child
    }
    return null
  }

  internal fun findTouchTarget(x: Float, y: Float): WidgetCardContainer? {
    for (i in childCount - 1 downTo 0) {
      val child = getChildAt(i) as? WidgetCardContainer ?: continue
      if (child.visibility != View.VISIBLE) continue
      val localX = x - child.left - child.translationX
      val localY = y - child.top - child.translationY
      if (child.isTouchOnChrome(localX, localY)) return child
      val left = child.left + child.translationX
      val top = child.top + child.translationY
      if (x >= left && x <= left + child.width && y >= top && y <= top + child.height) {
        return child
      }
    }
    return null
  }

  internal fun deliverTouchToChild(child: WidgetCardContainer, event: MotionEvent): Boolean {
    val transformed = MotionEvent.obtain(event)
    transformed.offsetLocation(
      -child.left - child.translationX,
      -child.top - child.translationY,
    )
    val handled = child.dispatchTouchEvent(transformed)
    transformed.recycle()
    return handled
  }

  internal fun updateInteractionActive(active: Boolean) {
    if (canvasInteractionActive == active) return
    canvasInteractionActive = active
    onInteractionActiveChange?.invoke(active)
    if (!active && !anyChildPreviewingResize()) {
      postRefreshAllWidgetLayouts()
    }
  }

  /**
   * 排队刷新所有卡片布局。
   *
   * 排出去的 runnable 可能在页面被 RecyclerView 回收/重绑之后才执行；那时卡片都已 detach，
   * 刷新会落到 detached 的宿主视图上（`View.getHandler()` 为 null → NPE）。
   * 真机现象：滑到第 2 页长按（进编辑态会重绑所有页）闪退。
   */
  private fun postRefreshAllWidgetLayouts() {
    post {
      if (!isAttachedToWindow) return@post
      refreshAllWidgetLayouts()
    }
  }

  internal fun anyChildPreviewingResize(): Boolean {
    for (i in 0 until childCount) {
      if ((getChildAt(i) as? WidgetCardContainer)?.isPreviewingResize() == true) return true
    }
    return false
  }

  internal fun requestDisallowInterceptAllParents(disallow: Boolean) {
    if (embeddedInteractive && disallow) return
    var current: android.view.ViewParent? = parent
    while (current != null) {
      current.requestDisallowInterceptTouchEvent(disallow)
      current = current.parent
    }
  }

  private fun refreshEditChrome() {
    for (i in 0 until childCount) {
      (getChildAt(i) as? WidgetCardContainer)?.setEditMode(editMode)
    }
  }

  override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
    val widthMode = MeasureSpec.getMode(widthMeasureSpec)
    val widthSize = MeasureSpec.getSize(widthMeasureSpec)
    val heightMode = MeasureSpec.getMode(heightMeasureSpec)
    val heightSize = MeasureSpec.getSize(heightMeasureSpec)

    val innerWidthAvailable = if (widthMode != MeasureSpec.UNSPECIFIED && widthSize > 0) {
      widthSize - paddingLeft - paddingRight
    } else {
      0
    }

    val desiredCellPx = if (embeddedInteractive) {
      // 内嵌到外层面板卡片时填满分配到的卡片宽度，避免旧 cellWidthDp 导致右侧留白/与外层点阵错位。
      0
    } else {
      previewCellWidthDpOverride?.let { smoothDp ->
        (smoothDp * resources.displayMetrics.density).roundToInt()
      } ?: canvasPage?.let { page ->
        val dm = resources.displayMetrics
        val isPortrait = resources.configuration.orientation != android.content.res.Configuration.ORIENTATION_LANDSCAPE
        if (page.hasLayoutPercentOverrides && dm.heightPixels > 0) {
          val resolved = WidgetPanelLayoutMath.resolveMetrics(
            page = page,
            screenWidthDp = dm.widthPixels / dm.density,
            screenHeightDp = dm.heightPixels / dm.density,
            isPortrait = isPortrait,
          )
          (resolved.cellWidthDp * dm.density).roundToInt()
        } else if (page.cellWidthDp > 0) {
          (page.cellWidthDp * dm.density).roundToInt()
        } else 0
      } ?: 0
    }

    // 固定单元宽度只在放不下时按可用宽度收缩，避免最右一列被容器裁掉。
    currentGridStepPx = WidgetGridMetrics.resolveGridStepPx(
      innerWidthPx = innerWidthAvailable,
      columnCount = pageColumnCount,
      desiredCellPx = desiredCellPx,
    )

    val contentW = pageColumnCount * currentGridStepPx
    val contentH = pageRowCount * currentGridStepPx
    val desiredW = paddingLeft + paddingRight + contentW
    val desiredH = paddingTop + paddingBottom + contentH

    val measuredW = when (widthMode) {
      MeasureSpec.EXACTLY -> widthSize
      MeasureSpec.AT_MOST -> min(widthSize, desiredW)
      else -> desiredW
    }
    val measuredH = when (heightMode) {
      MeasureSpec.EXACTLY -> heightSize
      MeasureSpec.AT_MOST -> min(heightSize, desiredH)
      else -> desiredH
    }
    setMeasuredDimension(measuredW, measuredH)

    val visibleRowLimit = maxOf(canvasPage?.rowCount ?: pageRowCount, canvasPage?.visibleRowCount ?: 1)
    val page = canvasPage
    // 对齐 12.7：同一 stackId 只渲染当前激活那一张并下发指示点计数，其余同槽项设为 GONE。
    val stackGroups = page?.items
      ?.filter { it.isStacked }
      ?.groupBy { it.stackId }
      ?.mapValues { (_, list) ->
        list.sortedWith(compareBy<WidgetPanelItem> { it.stackOrder }.thenBy { it.appWidgetId })
      }
      .orEmpty()
    for (i in 0 until childCount) {
      val child = getChildAt(i) as? WidgetCardContainer ?: continue
      val inGrid = WidgetPanelLayoutMath.isItemVisibleInGrid(
        item = child.item,
        columnCount = pageColumnCount,
        rowCount = visibleRowLimit,
      )
      val stackGroup = if (child.item.isStacked) stackGroups[child.item.stackId] else null
      val visible = if (!inGrid) {
        false
      } else if (stackGroup != null && stackGroup.size > 1) {
        val activeIdx = (activeStackIndexMap[child.item.stackId] ?: 0).coerceIn(0, stackGroup.lastIndex)
        activeStackIndexMap[child.item.stackId] = activeIdx
        val isActive = stackGroup[activeIdx].appWidgetId == child.item.appWidgetId
        if (isActive) {
          child.setStackIndicator(activeIdx, stackGroup.size)
        } else {
          child.setStackIndicator(0, 1)
        }
        isActive
      } else {
        child.setStackIndicator(0, 1)
        true
      }
      child.visibility = if (visible || child.item.appWidgetId in animatingStackViews) View.VISIBLE else View.GONE
      if (!visible && child.item.appWidgetId !in animatingStackViews) continue
      val childW = child.previewLayoutWidthPx(currentGridStepPx)
      val childH = child.previewLayoutHeightPx(currentGridStepPx)
      child.measure(
        MeasureSpec.makeMeasureSpec(childW, MeasureSpec.EXACTLY),
        MeasureSpec.makeMeasureSpec(childH, MeasureSpec.EXACTLY),
      )
    }
  }

  /** 网格逻辑列 → 视觉列（左边缘呼出的镜像面板从右往左排）。 */
  internal fun visualColumnOf(logicalColumn: Int, spanX: Int): Int =
    if (isMirroredLayout) (pageColumnCount - logicalColumn - spanX).coerceAtLeast(0) else logicalColumn

  /** 视觉列 → 网格逻辑列（[visualColumnOf] 的逆）。 */
  internal fun logicalColumnOf(visualColumn: Int, spanX: Int): Int =
    if (isMirroredLayout) (pageColumnCount - visualColumn - spanX).coerceAtLeast(0) else visualColumn

  override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
    for (i in 0 until childCount) {
      val child = getChildAt(i) as? WidgetCardContainer ?: continue
      if (child == draggingChild || child.visibility == View.GONE) continue
      val item = child.item
      val visualColumn = visualColumnOf(item.x, item.spanX)
      val left = paddingLeft + visualColumn * currentGridStepPx
      val top = paddingTop + item.y * currentGridStepPx
      child.layout(left, top, left + child.measuredWidth, top + child.measuredHeight)
    }
    if (currentGridStepPx != lastGridStepPx) {
      lastGridStepPx = currentGridStepPx
      if (!canvasInteractionActive && !browseTouchTracking) {
        postRefreshAllWidgetLayouts()
      }
    }
  }

  // 镜像面板只在「网格列 → 视觉列」这一层换算（[visualColumnOf]）：子 View 的 left 就是视觉位置，
  // 所以触摸坐标**不能再整体翻转**，否则 findTouchTarget / 子 View 命中会被镜像两次，点左却执行右。
  override fun dispatchTouchEvent(event: MotionEvent): Boolean = when {
    previewNoTouch -> false
    embeddedInteractive -> superDispatchTouchEvent(event)
    else -> touchHandler.dispatchTouchEvent(event)
  }
  override fun onDetachedFromWindow() {
    // 页被重建/摘除时，长按计时器还挂在主线程上：不撤销的话，它会把重建后的新画布直接带进编辑态。
    touchHandler.cancelPendingTimers()
    super.onDetachedFromWindow()
  }

  override fun onInterceptTouchEvent(event: MotionEvent): Boolean =
    if (embeddedInteractive) false else touchHandler.onInterceptTouchEvent(event)

  @SuppressLint("ClickableViewAccessibility") // Canvas drag/resize surface; not a clickable control
  override fun onTouchEvent(event: MotionEvent): Boolean =
    if (embeddedInteractive) false else touchHandler.onTouchEvent(event)

  override fun dispatchDraw(canvas: Canvas) {
    super.dispatchDraw(canvas)
    // 二级菜单画在所有格子**之上**（super.dispatchDraw 已经画完子视图）。
    drawSubMenu(canvas)
  }

  override fun onDraw(canvas: Canvas) {
    super.onDraw(canvas)
    if (suppressGridDots) return
    if (currentGridStepPx <= 0) return
    val step = currentGridStepPx.toFloat()
    val radiusPx = (if (editMode) 2.5f else 2f) * resources.displayMetrics.density
    val dotPaint = if (editMode) gridDotEditPaint else gridDotPaint
    val cornerRadius = 16f * resources.displayMetrics.density
    val cols = pageColumnCount
    val rows = pageRowCount

    for (y in 0..rows) {
      for (x in 0..cols) {
        val cx = paddingLeft + x * step
        val cy = paddingTop + y * step
        canvas.drawCircle(cx, cy, radiusPx, dotPaint)
      }
    }

    if (!editMode) return

    // 编辑态绘制多成员堆叠的并集包围框：当前显示的成员小于堆叠最大范围时，仍按最大占位显示外框。
    canvasPage?.let { page ->
      val stackedIds = page.items
        .asSequence()
        .filter { it.isStacked }
        .groupBy { it.stackId }
        .filterValues { it.size > 1 }
        .keys
      for (stackId in stackedIds) {
        val bounds = WidgetPanelStackLogic.stackBounds(page, stackId) ?: continue
        val group = WidgetPanelStackLogic.stackItems(page, stackId)
        val activeIdx = (activeStackIndexMap[stackId] ?: 0).coerceIn(0, group.lastIndex)
        val activeItem = group[activeIdx]
        val matchesActive =
          bounds.left == activeItem.x &&
            bounds.top == activeItem.y &&
            bounds.right == activeItem.x + activeItem.spanX &&
            bounds.bottom == activeItem.y + activeItem.spanY
        if (matchesActive) continue
        val activeChild = findChildByWidgetId(activeItem.appWidgetId)
        val offsetX = if (activeChild == draggingChild && activeChild != null) activeChild.translationX else 0f
        val offsetY = if (activeChild == draggingChild && activeChild != null) activeChild.translationY else 0f
        val left = paddingLeft + bounds.left * step + offsetX
        val top = paddingTop + bounds.top * step + offsetY
        val right = paddingLeft + bounds.right * step + offsetX
        val bottom = paddingTop + bounds.bottom * step + offsetY
        stackBoundsRect.set(left, top, right, bottom)
        canvas.drawRoundRect(stackBoundsRect, cornerRadius, cornerRadius, stackBoundsFillPaint)
        canvas.drawRoundRect(stackBoundsRect, cornerRadius, cornerRadius, stackBoundsStrokePaint)
      }
    }

    for (i in 0 until childCount) {
      val child = getChildAt(i) as? WidgetCardContainer ?: continue
      if (!child.isPreviewingResize()) continue
      val item = child.item
      val spanX = child.layoutSpanX()
      val spanY = child.layoutSpanY()
      val page = canvasPage
      val isFree = page == null ||
        WidgetPanelGridLogic.isAreaFree(
          page = page,
          x = item.x,
          y = item.y,
          spanX = spanX,
          spanY = spanY,
          ignoreWidgetId = item.appWidgetId,
          ignoreStackId = item.stackId.takeIf { it.isNotBlank() },
        )
      val left = paddingLeft + visualColumnOf(item.x, spanX) * step
      val top = paddingTop + item.y * step
      val right = left + spanX * step
      val bottom = top + spanY * step
      previewRect.set(left, top, right, bottom)
      resizePreviewFillPaint.color = if (isFree) 0x33FFFFFF else 0x33F44336
      resizePreviewStrokePaint.color = if (isFree) 0xCCFFFFFF.toInt() else 0xCCF44336.toInt()
      canvas.drawRoundRect(previewRect, cornerRadius, cornerRadius, resizePreviewFillPaint)
      canvas.drawRoundRect(previewRect, cornerRadius, cornerRadius, resizePreviewStrokePaint)
    }

    if (draggingChild != null && hoverCellX >= 0 && hoverCellY >= 0) {
      val item = draggingItem!!
      val page = canvasPage ?: return
      val unionBounds = if (item.isStacked) {
        WidgetPanelStackLogic.stackBounds(page, item.stackId)
      } else {
        null
      }
      val previewSpanX = unionBounds?.spanX ?: item.spanX
      val previewSpanY = unionBounds?.spanY ?: item.spanY
      val previewLeftCell = if (unionBounds != null) {
        (hoverCellX - (item.x - unionBounds.left)).coerceIn(0, (page.columnCount - previewSpanX).coerceAtLeast(0))
      } else {
        hoverCellX
      }
      val rowLimit = maxOf(page.rowCount, page.visibleRowCount).coerceAtLeast(1)
      val previewTopCell = if (unionBounds != null) {
        (hoverCellY - (item.y - unionBounds.top)).coerceIn(0, (rowLimit - previewSpanY).coerceAtLeast(0))
      } else {
        hoverCellY.coerceIn(0, (rowLimit - previewSpanY).coerceAtLeast(0))
      }
      val directlyFree = WidgetPanelGridLogic.isAreaFree(
        page = page,
        x = previewLeftCell,
        y = previewTopCell,
        spanX = previewSpanX,
        spanY = previewSpanY,
        ignoreWidgetId = item.appWidgetId,
        maxRowLimit = rowLimit,
        ignoreStackId = item.stackId.takeIf { it.isNotBlank() },
      )
      val samePlace = previewLeftCell == (unionBounds?.left ?: item.x) &&
        previewTopCell == (unionBounds?.top ?: item.y)
      val resolvedPage = if (directlyFree || samePlace) {
        null
      } else {
        // 本 fork 落位仍走「插入并顺延」，预览框必须按同一条规则计算最终落点。
        WidgetPanelGridLogic.moveItemInsert(page, item, hoverCellX, hoverCellY)
      }
      val canDrop = directlyFree || samePlace || resolvedPage != page
      var drawLeftCell = previewLeftCell
      var drawTopCell = previewTopCell
      var drawSpanX = previewSpanX
      var drawSpanY = previewSpanY
      if (resolvedPage != null && resolvedPage != page) {
        // 兜底重排时拖动项最终可能不在悬停那一格；预览框画在真正会落下的位置。
        val movedBounds = if (item.isStacked) {
          WidgetPanelStackLogic.stackBounds(resolvedPage, item.stackId)
        } else {
          resolvedPage.items.firstOrNull { it.appWidgetId == item.appWidgetId }?.let { moved ->
            WidgetPanelStackLogic.GridRect(moved.x, moved.y, moved.x + moved.spanX, moved.y + moved.spanY)
          }
        }
        if (movedBounds != null) {
          drawLeftCell = movedBounds.left
          drawTopCell = movedBounds.top
          drawSpanX = movedBounds.spanX
          drawSpanY = movedBounds.spanY
        }
      }
      dragPreviewPaint.color = if (canDrop) 0x664CAF50 else 0x66F44336
      // 镜像面板按视觉列绘制（与子 View 的 left 一致），非镜像 visualColumnOf 就是原列。
      val left = paddingLeft + visualColumnOf(drawLeftCell, drawSpanX) * step
      val top = paddingTop + drawTopCell * step
      val right = left + drawSpanX * step
      val bottom = top + drawSpanY * step
      dragPreviewRect.set(left, top, right, bottom)
      canvas.drawRoundRect(dragPreviewRect, cornerRadius, cornerRadius, dragPreviewPaint)
    }
  }

  internal data class BindKey(
    val pageId: Long,
    val itemsSignature: String,
    val columnCount: Int,
    val rowCount: Int,
  )

  companion object {
    const val CELL_GAP_DP = 0f
    const val EDIT_MODE_BUFFER_ROWS = 5

    /**
     * 全局「分帧建卡」代际号：一次自增即可让所有页面上挂着的递归 post 停下。
     *
     * 收起面板时调用 [cancelAllPendingBinds]，避免窗口已经摘掉之后
     * 还在继续建卡（那会在收起后继续占用主线程）。
     */
    @Volatile
    private var bindGeneration = 0

    fun cancelAllPendingBinds() {
      bindGeneration++
    }
  }
}
