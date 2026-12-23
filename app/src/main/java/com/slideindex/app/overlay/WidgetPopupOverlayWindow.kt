package com.slideindex.app.overlay

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import com.slideindex.app.di.OverlayDependencies
import com.slideindex.app.di.OverlayDependencyAccess
import com.slideindex.app.monitoring.OverlayPerformanceMonitorBinding
import com.slideindex.app.overlay.compositor.OverlaySceneController
import com.slideindex.app.service.SlideIndexAccessibilityService
import com.slideindex.app.service.WidgetBindTrampolineActivity
import com.slideindex.app.settings.AppSettings
import com.slideindex.app.util.PermissionHelper
import com.slideindex.app.widget.WidgetPanelDefaults
import com.slideindex.app.widget.WidgetPanelGridLogic
import com.slideindex.app.widget.WidgetPanelLayoutMetrics
import com.slideindex.app.widget.WidgetPanelPage
import com.slideindex.app.widget.WidgetPanelPageSwitcher
import com.slideindex.app.widget.WidgetClickClosePolicy
import com.slideindex.app.widget.WidgetPopupCardLayout
import com.slideindex.app.widget.WidgetPopupHost
import com.slideindex.app.widget.WidgetPopupRootLayout
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Samsung OHO+ style full-screen transparent overlay window hosting pure native widget popup card.
 */
@SuppressLint("StaticFieldLeak") // Overlay singleton; views/handlers cleared in cleanup()
object WidgetPopupOverlayWindow {
  private val mainHandler = Handler(Looper.getMainLooper())
  private val overlayScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  /** 延后执行的销毁任务；单独持有引用，便于同一帧内再次 [show] 时撤销。 */
  private val cleanupRunnable = Runnable { cleanup() }

  /**
   * [detachWindowForDismiss] 已经把窗口藏起来了。
   *
   * 收起链路会两次走到 [cleanup]（dismiss 排的延后任务 + 其它兜底路径），
   * 摘窗口里的 releaseAllPageViews / clearCachedHostViews 很贵，不能重复做。
   */
  @Volatile
  private var windowDetachedForDismiss = false

  private var windowManager: WindowManager? = null
  private val attachment = com.slideindex.app.overlay.WindowAttachment("widget-popup")
  private var rootLayout: WidgetPopupRootLayout? = null
  /** 面板原生视图树里 ComposeView（内置组件卡片）用的 ViewTree 生命周期宿主。 */
  private var rootComposeOwner: com.slideindex.app.overlay.OverlayComposeOwner? = null
  private var cardLayout: WidgetPopupCardLayout? = null
  private var layoutParams: WindowManager.LayoutParams? = null

  private var isVisible = false
  private var blockingTouches = true
  /**
   * [dismiss] 已经把「拆视图 / 销毁 Composition」挪到主线程下一拍。
   *
   * 防重入：同一帧里可能连续 dismiss()（卡片点击 + 外部返回 + 屏幕熄灭），
   * 只排一次销毁，避免对同一份 owner 重复 destroy。
   */
  @Volatile
  private var dismissScheduled = false
  private var currentSettings: AppSettings? = null
  private var currentSide: PanelSide? = null
  private var currentAnchorRawY: Float? = null
  private var isWidgetAddFlowActive = false

  @Volatile
  private var pendingPagesToSave: List<WidgetPanelPage>? = null
  private val screenOffDismissReceiver = ScreenOffDismissReceiver { dismiss() }
  private var chromeRaiseRunnable: Runnable? = null
  private var appContext: Context? = null
  private var overlayDeps: OverlayDependencies? = null
  private var settingsCollectJob: Job? = null
  private var suspendedForPicker = false
  private var savedFlagsBeforePickerSuspend: Int? = null
  private var backHandler: OverlayViewBackHandler? = null
  private var chromeRaiseToken = 0

  /**
   * 真的在屏幕上，而不是"自认为在显示"。
   *
   * 只看 isVisible 不够：窗口可能已被系统摘掉（root 不再附着），或被
   * hideForWidgetAddFlow / hideForExternalDrag 置成 GONE / alpha=0 而 isVisible 没跟着改。
   * 出现这种僵死态时，show() 会在开头静默 return true，面板从此再也呼不出来
   * （现场：呼出无反应、日志里连一条失败记录都没有，重启 app 才恢复）。
   */
  val isShowing: Boolean
    get() {
      val root = rootLayout ?: return false
      return isVisible && !suspendedForPicker &&
        root.isAttachedToWindow && root.visibility == View.VISIBLE
    }

  val isAddFlowActive: Boolean
    get() = isWidgetAddFlowActive

  fun show(
    context: Context,
    settings: AppSettings,
    side: PanelSide? = null,
    anchorRawY: Float? = null,
    /**
     * 打开时停在哪一页（`WidgetPanelPage.id` 的十进制字符串；动作绑定里存的就是它）。
     * null / 空串 / 已删除的页 = 第一页，与旧版行为一致。
     */
    initialPageId: String? = null,
  ): Boolean {
    if (Looper.myLooper() != Looper.getMainLooper()) {
      var result = false
      val latch = java.util.concurrent.CountDownLatch(1)
      mainHandler.post {
        result = show(context, settings, side, anchorRawY, initialPageId)
        latch.countDown()
      }
      runCatching { latch.await(500, java.util.concurrent.TimeUnit.MILLISECONDS) }
      return result
    }
    // 性能打点：adb logcat -s WidgetPopup 可直接看到呼出/收起的各段耗时。
    val showStartNs = System.nanoTime()
    // isShowing 已包含 isVisible：命中就是"正在显示"，直接返回。
    // （隐藏中的窗口走下面的复用分支，不再 cleanup 销毁。）
    if (isShowing) return true
    // 上一次 dismiss() 的销毁可能还排在消息队列里；先同步收掉旧窗口，
    // 否则新面板建好后会被那次延后的 cleanup 拆掉。
    // 注意：这里的 cleanup 不会销毁复用窗口（只隐藏），所以复用分支仍然成立。
    flushScheduledCleanup()
    // 还留着 rootLayout 却不在 isShowing 状态：上一轮收尾没跑完，或窗口已被 picker /
    // 拖拽 / 系统摘掉。这里就地复位，否则僵死的标志会把这次呼出吞掉。
    if (rootLayout?.isAttachedToWindow == false) {
      Log.w(TAG, "show: 窗口已不在屏上（被系统摘掉），重建")
      destroyWindowCompletely()
    }
    val staleRoot = rootLayout
    if (staleRoot != null) {
      Log.w(
        TAG,
        "show: 恢复到可见（僵死态 self-heal）visibility=${staleRoot.visibility} " +
          "suspendedForPicker=$suspendedForPicker addFlow=$isWidgetAddFlowActive",
      )
      suspendedForPicker = false
      savedFlagsBeforePickerSuspend = null
      isWidgetAddFlowActive = false
    }
    // 走到这里说明要重新显示：上一次 dismiss 的"已摘窗口"标记作废。
    windowDetachedForDismiss = false
    if (!PermissionHelper.isAccessibilityServiceEnabledForOverlays(context)) {
      Log.w(TAG, "show: accessibility service not enabled")
      return false
    }

    // 宿主视图在 dismiss 时已按 OVERLAY_SCOPE 清理；这里保留 finalizeCleanup 预热的缓存，
    // 让下一次呼出直接命中，避免首帧空白。不要全局清空，否则会把预热一并丢掉。
    WidgetClickClosePolicy.mode = WidgetClickClosePolicy.modeFromSetting(
      settings.widgetPanelCloseOnClickMode,
    )

    val hostContext = overlayHostContext()
      ?: run {
        Log.w(TAG, "show: accessibility service not connected")
        return false
      }
    val deps = OverlayDependencyAccess.overlayDependencies(hostContext)
      ?: run {
        Log.w(TAG, "show: accessibility service deps unavailable")
        return false
      }

    val wm = hostContext.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
      ?: return false
    val density = hostContext.resources.displayMetrics.density
    val screenWidthPx = hostContext.resources.displayMetrics.widthPixels
    val screenHeightPx = hostContext.resources.displayMetrics.heightPixels
    val isPortrait = hostContext.resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE
    val effectivePages = WidgetPanelDefaults.effectivePages(settings.widgetPanelPages)
    // 动作可以指定「打开哪一页」；取不到（空串/页已删）就退回第一页。
    val initialPageIndex = effectivePages
      .indexOfFirst { it.id.toString() == initialPageId }
      .takeIf { it >= 0 } ?: 0
    val initialPage = effectivePages[initialPageIndex]
    val initialBox = WidgetPanelLayoutMetrics.computePanelBox(
      screenWidthPx = screenWidthPx,
      page = initialPage,
      density = density,
      pageCount = effectivePages.size,
      screenHeightPx = screenHeightPx,
      isPortrait = isPortrait,
      indicatorHeightDp = WidgetPanelPageSwitcher.FOOTER_HEIGHT_DP,
    )

    // 窗口复用：dismiss 时只隐藏、不销毁窗口。每次"新建→销毁"窗口，实测都会在
    // 进程里留下一个 ViewRootImpl + 整套 UI 骨架（10 次开关 Views 31→1099、
    // ViewRootImpl 8→18；hprof 里根布局被系统的 PhoneFallbackEventHandler /
    // RenderNodeStubImpl 等内部环攥住，GC 后也不释放）。窗口只建一次、之后复用，
    // 泄漏源头就不再增长。
    val retainedRoot = rootLayout?.takeIf { it.isAttachedToWindow }
    val retainedCard = cardLayout?.takeIf { it.parent === retainedRoot }
    val reused = retainedRoot != null && retainedCard != null
    val root: WidgetPopupRootLayout
    val card: WidgetPopupCardLayout
    if (reused && retainedRoot != null && retainedCard != null) {
      root = retainedRoot
      card = retainedCard
      // 复用窗口先保持隐藏：旧 surface buffer / 旧尺寸不能在本次重新绑定与布局更新前露出来。
      root.visibility = View.GONE
      // 复用分支：ViewTree owner（rootComposeOwner）跟着 root 一起留着，这里不重建；
      // 内置组件的 ComposeView 复用时要找得到 owner，否则下一次 attach 直接崩。
      // 重装设置与页数据（releaseAllPageViews 已把 adapter/页数据拆掉）。
      // 镜像跟着本次呼出侧重设：不变的话左边呼出会沿用上次右边的非镜像布局。
      card.rebindForReuse(settings, initialPageIndex, mirrored = side == PanelSide.LEFT)
    } else {
      root = WidgetPopupRootLayout(hostContext, onDismissOutside = { dismiss() })
      // 内置组件卡片是 ComposeView，挂在原生视图树里；Compose 的 recomposer 会从窗口根视图
      // 向上找 ViewTreeLifecycleOwner，所以必须把它挂在 root 上，否则 attach 时直接崩。
      // owner 与窗口同生命周期：cleanup() 只隐藏窗口（保留 owner），真正销毁走
      // destroyWindowCompletely()。
      val composeOwner = com.slideindex.app.overlay.OverlayComposeOwner()
      root.setViewTreeLifecycleOwner(composeOwner)
      root.setViewTreeViewModelStoreOwner(composeOwner)
      root.setViewTreeSavedStateRegistryOwner(composeOwner)
      rootComposeOwner = composeOwner
      card = WidgetPopupCardLayout(
        context = hostContext,
        hostContext = hostContext,
        deps = deps,
        settings = settings,
        initialPageIndex = initialPageIndex,
        onDismiss = { dismiss() },
        onSavePages = { pages -> savePages(pages) },
        // 从左边缘呼出时格子/二级菜单镜像（右边缘呼出是原样）。
        isMirrored = side == PanelSide.LEFT,
      )
      root.cardView = card
      // 各页的列数/单元宽度/可见行数/上边距可以不同，切页或改设置时按当前页重算整卡尺寸。
      card.onPageMetricsChanged = { page -> applyCardBoxForPage(page) }
    }
    // 复用与新建两条路径都要绑定当前的设置页回调（复用保留的卡片会捕获上一次的闭包）。
    card.onOpenPageSettings = { pageId -> openPageSettings(hostContext, pageId) }

    val cardLp = FrameLayout.LayoutParams(initialBox.widthPx, initialBox.heightPx).apply {
      gravity = if (initialBox.leftMarginPx > 0 || initialPage.hasLayoutPercentOverrides) {
        Gravity.TOP or Gravity.START
      } else {
        Gravity.TOP or Gravity.CENTER_HORIZONTAL
      }
      marginStart = initialBox.leftMarginPx
      topMargin = initialBox.topMarginPx
    }
    if (reused) {
      card.layoutParams = cardLp
    } else {
      root.attachCard(card, cardLp)
    }

    // 先设置首帧的 alpha/translation，再更新窗口参数/挂载，避免新内容先以不透明旧帧出现。
    val openAnimation = settings.widgetPanelOpenAnimation
    if (openAnimation) {
      root.alpha = 0f
      root.translationY = settings.widgetPanelOpenAnimationTranslateDp *
        root.resources.displayMetrics.density
    } else {
      root.alpha = 1f
      root.translationY = 0f
    }

    // HUD 由面板根布局（WidgetPopupRootLayout.dispatchDraw）直接绘制：
    // 不再放 ComposeView —— 浮层窗口没有 ViewTreeLifecycleOwner，塞 ComposeView 会闪退。

    val params = buildLayoutParams(hostContext)
    // 复用分支不走 WindowAttachment.attach：它把「窗口已在系统里」当重复挂载并拒绝，
    // 而这里正是要继续用同一个窗口（dismiss 只隐藏不销毁）。新窗口（首次创建 / 复用
    // 失败后重建）才走挂载器登记，享受它防重复挂载与诊断记账的能力。
    val added = if (reused) {
      runCatching { wm.updateViewLayout(root, params) }
        .onFailure { Log.e(TAG, "updateViewLayout failed", it) }
        .isSuccess
    } else {
      attachment.attach(
        com.slideindex.app.overlay.WindowAttachment.fromWindowManager(wm),
        root,
        params,
      )
    }
    if (!added) {
      if (reused) {
        // 复用的窗口已不可用（被系统移除等）：彻底清掉，下次走全新创建。
        destroyWindowCompletely()
      } else {
        Log.e(TAG, "attach failed")
        attachment.detach(immediate = true)
      }
      return false
    }
    if (reused) {
      // 新窗口默认可见；复用窗口到这里才放出来，且首帧 alpha 已在上面设好。
      root.visibility = View.VISIBLE
    }
    Log.d(
      TAG,
      "show: window added in ${(System.nanoTime() - showStartNs) / 1_000_000}ms items=${effectivePages.sumOf { it.items.size }}",
    )
    // 入场动画：只用 alpha + 轻微上移。不用 scale ——
    // 缩放期间卡片还在分帧逐个加进来，每加一张都会重排整层，再叠加缩放会把
    // 文字糊掉、观感"一顿一顿"；alpha/translation 走 RenderNode，最顺滑。
    // 参数与开关都来自设置（关掉 = 与上游一致：直接出现）。
    if (openAnimation) {
      // 等下一帧真正完成首帧绘制后再开始淡入，避免复用窗口先把旧画面亮一帧。
      root.postOnAnimation {
        if (rootLayout === root && isVisible) {
          root.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(settings.widgetPanelOpenAnimationMs.toLong())
            .setInterpolator(android.view.animation.DecelerateInterpolator())
            .start()
        }
      }
    }

    windowManager = wm
    rootLayout = root
    cardLayout = card
    layoutParams = params
    isVisible = true
    blockingTouches = true
    currentSettings = settings
    currentSide = side
    currentAnchorRawY = anchorRawY
    isWidgetAddFlowActive = false
    appContext = hostContext
    overlayDeps = deps

    OverlayPerformanceMonitorBinding.onOverlayShown(settings, hostContext)
    startSettingsSync(deps)
    screenOffDismissReceiver.register(hostContext)
    OverlayPanelSystemGestureExclusion.attach(root, excludeLeftBackEdge = false)
    if (FloatBallOverlay.isShowing) {
      FloatBallOverlay.notifyPanelAttachedAboveChrome()
    }
    OverlaySceneController.onContentPanelShown()

    WidgetPopupHost.startListening(hostContext)
    // 每次打开都让当前所有页的小组件重新拉一次数据，避免显示上一会话的旧内容
    // （步数 / 天气这类只在 provider 自己的周期里更新）。
    // ⚠️ 放到后台线程：每个小组件都要 getAppWidgetInfo + sendBroadcast（binder），
    // 在 show() 里同步做会让"有小组件时呼出变慢"。
    // 小组件刷新不要抢在呼出首帧：provider 重建 RemoteViews 时会让面板内容整体跳一下。
    // 等入场动画结束后再刷新（关闭动画时立即刷新），既保留数据更新，又避免首帧闪烁。
    val refreshDelayMs = if (openAnimation) settings.widgetPanelOpenAnimationMs.toLong() + 80L else 0L
    mainHandler.postDelayed({
      if (isVisible && rootLayout === root) {
        Thread {
          WidgetPopupHost.refreshWidgets(hostContext.applicationContext, effectivePages)
        }.apply { isDaemon = true }.start()
      }
    }, refreshDelayMs)
    SlideIndexAccessibilityService.refreshTriggerVisuals()

    // 首帧绘制后再挂毛玻璃（取 ViewRootImpl 里的 BackgroundBlurDrawable）。
    // 复用窗口时 card 与它的模糊 drawable 一直活着，不必重复挂。
    root.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
      override fun onPreDraw(): Boolean {
        root.viewTreeObserver.removeOnPreDrawListener(this)
        card.ensureBackgroundBlurAttached()
        return true
      }
    })

    root.post {
      activateBackHandling()
      scheduleBringChromeAbovePanels()
    }
    return true
  }

  /** Hides the popup while the full-screen widget picker overlay is on top. */
  fun suspendForPickerOverlay() {
    if (Looper.myLooper() != Looper.getMainLooper()) {
      mainHandler.post { suspendForPickerOverlay() }
      return
    }
    val root = rootLayout ?: return
    val wm = windowManager ?: return
    val params = layoutParams ?: return
    if (suspendedForPicker) return
    deactivateBackHandling()
    suspendedForPicker = true
    savedFlagsBeforePickerSuspend = params.flags
    params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
    root.visibility = View.GONE
    runCatching { wm.updateViewLayout(root, params) }
      .onFailure { Log.w(TAG, "suspendForPickerOverlay updateViewLayout failed", it) }
  }

  fun resumeAfterPickerOverlay() {
    if (Looper.myLooper() != Looper.getMainLooper()) {
      mainHandler.post { resumeAfterPickerOverlay() }
      return
    }
    if (!suspendedForPicker) return
    suspendedForPicker = false
    val root = rootLayout ?: return
    val wm = windowManager ?: return
    val params = layoutParams ?: return
    savedFlagsBeforePickerSuspend?.let { params.flags = it }
    savedFlagsBeforePickerSuspend = null
    if (!isWidgetAddFlowActive) {
      params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
      blockingTouches = true
    }
    if (isVisible && !isWidgetAddFlowActive) {
      root.visibility = View.VISIBLE
    }
    runCatching { wm.updateViewLayout(root, params) }
      .onFailure { Log.w(TAG, "resumeAfterPickerOverlay updateViewLayout failed", it) }
    if (isVisible && !isWidgetAddFlowActive) {
      activateBackHandling()
      scheduleBringChromeAbovePanels()
    }
  }

  /** Re-bind back handling after predictive-back setting changes while the popup is visible. */
  fun refreshBackHandlingIfVisible() {
    if (Looper.myLooper() != Looper.getMainLooper()) {
      mainHandler.post { refreshBackHandlingIfVisible() }
      return
    }
    if (!isVisible || suspendedForPicker || isWidgetAddFlowActive) return
    activateBackHandling()
  }

  /**
   * §0.16.25：**外部"返回"请求**（手势里的"返回"动作）的入口 —— 与
   * `FloatBallStashPanel.requestBackIfShowing()` 同语义。
   *
   * 为什么必须有它：本窗过去**没有接进手势返回链路**，全靠"系统注入 `KEYCODE_BACK`"来关
   * （见 [activateBackHandling] 的注释）。而在应用级预测性返回（`enableOnBackInvokedCallback=true`）
   * 的机器上，那次注入不再可靠，于是面板再也没有返回路径 —— 真机现象："小组件面板手势返回没反应"。
   *
   * ⚠️ **必须走本窗自己的返回漏斗** `OverlayViewBackHandler.dispatchBack()`（键盘优先在内），
   * 不要在调用侧直接 `dismiss()` —— 那就把 §0.16.7 的"键盘弹着先收键盘、面板留着"抄漏了。
   * handler 还没建起来才退回 [dismiss]（宁可关掉，也不要返回没反应）。
   *
   * @return true = 这次返回由本窗消费，调用方不要再落 `GLOBAL_ACTION_BACK`
   */
  fun requestBackIfVisible(): Boolean {
    if (!isVisible || suspendedForPicker || isWidgetAddFlowActive) return false
    val handler = backHandler
    if (handler != null) {
      handler.dispatchBack("widgetPopup")
      return true
    }
    dismiss()
    return true
  }

  /**
   * 面板内「打开小组件面板」动作：直接切到目标页，**不关窗口也不重开窗口**。
   *
   * 以前这条动作走「先 dismiss 再 show」：同一消息循环里新旧会话打架，
   * 旧会话推迟一帧的清理会砸在新窗口上（真机表现：面板显示异常、僵尸窗口关不掉）。
   * 这里只让面板内部翻页，窗口一个都不动，时序竞态从根上消失。
   *
   * @return false 表示面板当前不在（调用方退回正常「打开面板」逻辑）。
   */
  fun selectPage(pageId: String?): Boolean {
    val card = cardLayout ?: return false
    card.selectPageById(pageId)
    return true
  }

  fun dismiss() {
    if (Looper.myLooper() != Looper.getMainLooper()) {
      mainHandler.post { dismiss() }
      return
    }
    if (isVisible) {
      // 立即生效的部分：可见性、焦点、触摸全部当场关掉，外部行为与同步销毁时一致。
      deactivateBackHandling()
      isVisible = false
      ++chromeRaiseToken
      // 空窗期（到下一拍 cleanup 之前）不能再让面板响应手势，否则会在已关闭的面板上
      // 再分发一次事件 —— 那正是要避免的销毁时机。
      updateOverlayTouchable(false)
    }
    val dismissStartNs = System.nanoTime()
    // ⚠️ 收起卡顿的主因就是 cleanup() 里的重活（拆整棵卡片树 / 停监听 / 清宿主视图）
    // 全压在"用户松手的那一帧"。这里先**只摘窗口**（视觉上立刻消失），
    // 剩下的清理挪到下一帧，手感就不卡了。
    detachWindowForDismiss()
    // 收尾走上游的延后机制（dismissScheduled + cleanupRunnable）：
    // 卡片点击回调是在 pointer 事件分发栈里执行的，在这一层 removeView + destroy() 会把
    // 正在分发手势的 Composition 拆掉，Compose 对已 resume 的手势协程再 resume 一次，
    // 直接抛 IllegalStateException: Already resumed。所以必须跳出这层栈。
    scheduleCleanup()
    Log.d(
      TAG,
      "dismiss: window detached in ${detachCostMs}ms " +
        "(${(System.nanoTime() - dismissStartNs) / 1_000_000}ms), cleanup scheduled",
    )
  }

  /** 把清理排到主线程下一拍：同一帧里连续 dismiss（卡片点击 + 返回键 + 熄屏）只排一次。 */
  private fun scheduleCleanup() {
    if (dismissScheduled) return
    dismissScheduled = true
    mainHandler.post(cleanupRunnable)
  }

  /**
   * 同一帧里又 [show] 时，先把排队中的旧清理同步执行掉。
   * 否则新面板刚建好就会被那次 cleanup 拆掉（`rootLayout` 已被换成新的，但 cleanup 不认人）。
   */
  private fun flushScheduledCleanup() {
    if (!dismissScheduled) return
    mainHandler.removeCallbacks(cleanupRunnable)
    dismissScheduled = false
    if (rootLayout != null) cleanup()
  }

  @Volatile
  private var detachCostMs: Long = 0

  /** 收起第一步：把窗口摘掉（只做这一件事，保证当帧返回）。 */
  private fun detachWindowForDismiss() {
    val startNs = System.nanoTime()
    com.slideindex.app.widget.WidgetPanelHud.clear()
    cardLayout?.cancelAllPendingBinds()

    val root = rootLayout
    val wm = windowManager
    if (root != null && wm != null) {
      // 内容树照旧拆掉（几百次 removeView，很轻）：否则 RecyclerView/adapter/
      // ViewHolder 池会把整棵卡片树继续攥在进程里（实测 1500+ 张 WidgetCardContainer）。
      cardLayout?.releaseAllPageViews()
      com.slideindex.app.widget.WidgetPopupHost.clearCachedHostViews(WidgetPopupHost.OVERLAY_SCOPE)
      // 先取消 root 自己的入场动画（ViewPropertyAnimator 会强引用 root）。
      runCatching { root.animate().cancel() }
      // ⚠️ 窗口复用：不再 removeViewImmediate 销毁窗口（root 本身保留，card 留在 root 里，
      // 下次 show 用 updateViewLayout + rebindForReuse 直接复用）。只把窗口藏起来：
      // GONE + 不可触摸 + 不可聚焦，视觉上立刻消失，但 ViewRootImpl 不再新建/销毁。
      // 之前每次"新建→销毁"窗口都会在进程里留下一个 ViewRootImpl + 整套 UI 骨架，
      // 实测 10 次开关 Views 31→1099、ViewRootImpl 8→18，GC 后也不释放。
      //
      // ⚠️ 但隐藏的复用窗口如果还挂着毛玻璃，模糊注册会留在系统合成器里：多个隐藏面板
      // 累积会吃光系统模糊资源，真机表现为「用一阵后所有模糊消失 + 整体卡顿」，重启
      // app 才恢复。所以隐藏前先摘掉毛玻璃，并等一帧重绘让 SurfaceFlinger 收到
      // 「本窗口没有模糊区域」的事务，再真正 GONE。
      cardLayout?.releaseCardBlur()
      root.post {
        if (isVisible) {
          // 这一帧里窗口又被重新呼出（快速开关）：保持可见，不要隐藏。
          return@post
        }
        root.visibility = View.GONE
        val hideParams = layoutParams
        if (hideParams != null) {
          runCatching {
            hideParams.flags = hideParams.flags or
              WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
              WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            wm.updateViewLayout(root, hideParams)
          }.onFailure { Log.w(TAG, "dismiss: hide updateViewLayout failed", it) }
        }
        Log.i(
          "WidgetPopupView",
          "dismiss: 窗口保留隐藏（复用模式） attached=" + root.isAttachedToWindow +
            " visibility=" + root.visibility,
        )
      }
    }
    // ⚠️ 保留 rootLayout/cardLayout/layoutParams/windowManager：下次 show 复用。
    // （finalizeCleanup 也不再把这些字段置空。）
    detachCostMs = (System.nanoTime() - startNs) / 1_000_000
    windowDetachedForDismiss = true
  }

  /**
   * 彻底销毁复用的窗口（只在"复用不可用"或需要释放全部资源的场景调用）。
   *
   * 正常收起走 [detachWindowForDismiss] 的隐藏模式；这里才真正 removeView +
   * 拆树 + 清字段，后续 show 会重新创建窗口。
   */
  private fun destroyWindowCompletely() {
    val root = rootLayout
    val wm = windowManager
    if (root != null) {
      runCatching { root.animate().cancel() }
      runCatching { cardLayout?.releaseAllPageViews() }
      WidgetPopupHost.clearCachedHostViews(WidgetPopupHost.OVERLAY_SCOPE)
      runCatching { root.removeAllViews() }
      // 挂载器记账（若登记过）与窗口一起摘掉；没有登记（例如复用路径从未 attach）时
      // detach 返回 false，此时再按 WindowManager 直接摘一次。
      val detachedByAttachment = attachment.detach(immediate = true)
      if (!detachedByAttachment && wm != null) {
        runCatching { wm.removeViewImmediate(root) }
          .onFailure { Log.w(TAG, "destroyWindowCompletely: removeViewImmediate failed", it) }
      }
    }
    // 这里是唯一真正销毁窗口的路径：owner 跟着一起销毁，下次 show 会重建。
    rootComposeOwner?.destroy()
    rootComposeOwner = null
    rootLayout = null
    cardLayout = null
    layoutParams = null
    windowManager = null
    windowDetachedForDismiss = false
  }

  fun setWidgetAddFlowActive(active: Boolean) {    if (Looper.myLooper() != Looper.getMainLooper()) {
      mainHandler.post { setWidgetAddFlowActive(active) }
      return
    }
    isWidgetAddFlowActive = active
    if (active) {
      deactivateBackHandling()
      blockingTouches = false
      hideForWidgetAddFlow()
    } else {
      resumeAfterWidgetAddFlow()
    }
  }

  private fun hideForWidgetAddFlow() {
    val root = rootLayout ?: return
    val wm = windowManager ?: return
    val params = layoutParams ?: return
    updateOverlayTouchable(false)
    root.visibility = View.GONE
    runCatching { wm.updateViewLayout(root, params) }
      .onFailure { Log.w(TAG, "hideForWidgetAddFlow updateViewLayout failed", it) }
  }

  /**
   * 截屏前立刻把面板从屏幕上隐掉（不拆 Composition，避免在手势分发栈里同步 removeView 崩溃）；
   * 随后可再配合 [dismiss] 延迟销毁窗口。
   */
  fun hideImmediatelyForCapture() {
    if (Looper.myLooper() != Looper.getMainLooper()) {
      mainHandler.post { hideImmediatelyForCapture() }
      return
    }
    deactivateBackHandling()
    hideForWidgetAddFlow()
  }

  private fun resumeAfterWidgetAddFlow() {
    if (rootLayout == null || !isVisible || suspendedForPicker) return
    val root = rootLayout ?: return
    val wm = windowManager ?: return
    val params = layoutParams ?: return
    root.visibility = View.VISIBLE
    blockingTouches = true
    updateOverlayTouchable(true)
    runCatching { wm.updateViewLayout(root, params) }
      .onFailure { Log.w(TAG, "resumeAfterWidgetAddFlow updateViewLayout failed", it) }
    activateBackHandling()
    scheduleBringChromeAbovePanels()
  }

  private fun scheduleBringChromeAbovePanels() {
    if (!FloatBallOverlay.isShowing) return
    chromeRaiseRunnable?.let { mainHandler.removeCallbacks(it) }
    chromeRaiseRunnable = null
    var token = ++chromeRaiseToken
    fun attempt() {
      if (token != chromeRaiseToken) return
      FloatBallOverlay.scheduleChromeAbovePanels(delayMs = 0L)
    }
    attempt()
    rootLayout?.post {
      attempt()
      rootLayout?.postOnAnimation { attempt() }
    }
    mainHandler.postDelayed(Runnable { attempt() }.also { chromeRaiseRunnable = it }, CHROME_RAISE_RETRY_MS)
  }

  /** Clear NOT_FOCUSABLE + OverlayViewBackHandler so system back reaches us. */
  private fun activateBackHandling() {
    val root = rootLayout ?: return
    val wm = windowManager ?: return
    val params = layoutParams ?: return
    if (suspendedForPicker || root.parent == null) return
    params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
    runCatching { wm.updateViewLayout(root, params) }
    root.isFocusable = true
    root.isFocusableInTouchMode = true
    root.requestFocus()
    backHandler?.detach()
    backHandler = OverlayViewBackHandler(root) {
      // 页选择列表属于当前面板的一层 UI：返回先收它，不关闭整个面板。
      if (cardLayout?.handleBack() != true) handleBackPressed()
    }.also { it.attach() }
  }

  private fun handleBackPressed() {
    val card = cardLayout
    when {
      card?.isAdjustLayoutMode == true -> card.cancelAdjustLayoutMode(exitEdit = false)
      card?.isEditMode == true -> card.setEditMode(false)
      else -> dismiss()
    }
  }

  private fun openPageSettings(context: Context, pageId: Long) {
    val intent = Intent(context, com.slideindex.app.MainActivity::class.java).apply {
      addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
      putExtra(
        com.slideindex.app.MainActivity.EXTRA_NAV_ROUTE,
        "${com.slideindex.app.MainActivity.NAV_ROUTE_WIDGET_PANEL_EDIT_PREFIX}$pageId",
      )
    }
    runCatching { context.startActivity(intent) }
      .onFailure { Log.w(TAG, "openPageSettings failed", it) }
    dismiss()
  }

  private fun deactivateBackHandling() {
    backHandler?.detach()
    backHandler = null
    val root = rootLayout ?: return
    val wm = windowManager ?: return
    val params = layoutParams ?: return
    if (root.parent == null) return
    params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
    runCatching { wm.updateViewLayout(root, params) }
    root.clearFocus()
  }

  /**
   * 卡片内有原生文本输入框（如 AI 翻译微件）获得/失去焦点时调用：
   * 原地调整软键盘模式并拉起/收起系统输入法，不重建窗口。
   */
  fun setInlineInputActive(active: Boolean) {
    val root = rootLayout ?: return
    val wm = windowManager ?: return
    val params = layoutParams ?: return
    if (suspendedForPicker || root.parent == null) return
    if (active) {
      params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
      params.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
      runCatching { wm.updateViewLayout(root, params) }
      mainHandler.postDelayed(
        {
          if (isVisible && root.isAttachedToWindow) {
            val target = root.findFocus() ?: root
            target.requestFocus()
            runCatching {
              val imm = root.context.getSystemService(Context.INPUT_METHOD_SERVICE)
                as? android.view.inputmethod.InputMethodManager
              imm?.showSoftInput(target, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
            }
          }
        },
        120L,
      )
    } else {
      params.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_STATE_UNSPECIFIED
      runCatching { wm.updateViewLayout(root, params) }
      runCatching {
        val imm = root.context.getSystemService(Context.INPUT_METHOD_SERVICE)
          as? android.view.inputmethod.InputMethodManager
        imm?.hideSoftInputFromWindow(root.windowToken, 0)
      }
    }
  }

  private fun updateOverlayTouchable(touchable: Boolean) {
    val root = rootLayout ?: return
    val wm = windowManager ?: return
    val params = root.layoutParams as? WindowManager.LayoutParams ?: return
    if (touchable) {
      params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
    } else {
      params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
    }
    runCatching { wm.updateViewLayout(root, params) }
      .onFailure { Log.w(TAG, "updateOverlayTouchable failed", it) }
  }

  /**
   * 卡片内部发起跨应用 Drag & Drop 时调用：保持窗口存活以便系统持续追踪拖拽手势，
   * 仅将窗口隐身并透传触摸；拖放结束后再真正 [dismiss]。
   */
  fun hideForExternalDrag() {
    val root = rootLayout ?: return
    if (!isVisible) return
    deactivateBackHandling()
    updateOverlayTouchable(false)
    // 不能用 root.alpha = 0f：SurfaceFlinger 合成的 BackgroundBlurDrawable 不认父 View.alpha，会留一层雾。
    root.visibility = View.INVISIBLE
    root.setOnDragListener { _, event ->
      if (event.action == android.view.DragEvent.ACTION_DRAG_ENDED) {
        root.setOnDragListener(null)
        mainHandler.post { dismiss() }
      }
      true
    }
    mainHandler.postDelayed({
      if (rootLayout === root && root.visibility == View.INVISIBLE && isVisible) {
        root.setOnDragListener(null)
        dismiss()
      }
    }, 20_000L)
  }

  private fun buildLayoutParams(context: Context): WindowManager.LayoutParams {
    var flags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
      WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
      WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
      WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
    val spec = com.slideindex.app.overlay.OverlayMaterialSpec.fromContext(context)
    val backdropBlurActive = spec.isWidgetPanelBackdropBlurEnabled &&
      android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S
    if (backdropBlurActive) {
      flags = flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
    }
    return WindowManager.LayoutParams(
      WindowManager.LayoutParams.MATCH_PARENT,
      WindowManager.LayoutParams.MATCH_PARENT,
      OverlayWindowTypes.contentPanelWindowType(context),
      flags,
      PixelFormat.TRANSLUCENT
    ).apply {
      gravity = Gravity.TOP or Gravity.START
      windowAnimations = android.R.style.Animation_Dialog
      layoutInDisplayCutoutMode =
        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
      if (backdropBlurActive) {
        blurBehindRadius = spec.backdropBlurRadiusPx(context.resources.displayMetrics.density)
      }
      OverlayWindowTypes.ensureNoBrightnessOverride(this)
    }
  }

  private fun flushPendingPages() {
    val pending = pendingPagesToSave ?: return
    val deps = overlayDeps ?: return
    deps.widgetPanelPersistence.schedulePersist(pending)
    pendingPagesToSave = null
  }

  private fun savePages(pages: List<WidgetPanelPage>) {
    val deps = overlayDeps ?: return
    pendingPagesToSave = pages
    deps.widgetPanelPersistence.schedulePersist(pages)
  }

  /** 按 [page] 的几何重算卡片尺寸与上边距；数值没变则不动，避免多余布局。 */
  private fun applyCardBoxForPage(page: WidgetPanelPage) {
    val card = cardLayout ?: return
    val ctx = appContext ?: return
    val dm = ctx.resources.displayMetrics
    val density = dm.density
    val isPortrait = ctx.resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE
    val pageCount = WidgetPanelDefaults
      .effectivePages(currentSettings?.widgetPanelPages ?: emptyList())
      .size
    val smoothCellDp = card.smoothPinchCellWidthDp
    val smoothLeftDp = card.smoothPinchLeftDp
    val smoothTopDp = card.smoothPinchTopDp
    val box = if (smoothCellDp != null && smoothLeftDp != null && smoothTopDp != null) {
      val cellPx = (smoothCellDp * density).roundToInt()
      val panelPadPx = (WidgetPanelLayoutMetrics.DEFAULT_PANEL_PADDING_DP * density).roundToInt()
      val gridPadPx = (WidgetPanelLayoutMetrics.DEFAULT_PANEL_INNER_PADDING_DP * density).roundToInt()
      val indicatorPx = if (pageCount > 1) (WidgetPanelPageSwitcher.FOOTER_HEIGHT_DP * density).roundToInt() else 0
      val hintPx = if (page.items.isEmpty()) (WidgetPanelLayoutMetrics.DEFAULT_HINT_HEIGHT_DP * density).roundToInt() else 0
      WidgetPanelLayoutMetrics.PanelBox(
        widthPx = cellPx * page.columnCount.coerceAtLeast(1) + panelPadPx * 2 + gridPadPx * 2,
        heightPx = panelPadPx * 2 + page.visibleRowCount.coerceAtLeast(1) * cellPx + gridPadPx * 2 + indicatorPx + hintPx,
        topMarginPx = (smoothTopDp * density).roundToInt().coerceAtLeast(0),
        leftMarginPx = (smoothLeftDp * density).roundToInt().coerceAtLeast(0),
      )
    } else {
      WidgetPanelLayoutMetrics.computePanelBox(
        screenWidthPx = dm.widthPixels,
        page = page,
        density = density,
        pageCount = pageCount,
        screenHeightPx = dm.heightPixels,
        isPortrait = isPortrait,
        indicatorHeightDp = WidgetPanelPageSwitcher.FOOTER_HEIGHT_DP,
      )
    }
    val boxHeightPx = box.heightPx + card.editHeaderExtraHeightPx()
    val lp = card.layoutParams as? FrameLayout.LayoutParams ?: return
    val targetGravity = if (box.leftMarginPx > 0 || page.hasLayoutPercentOverrides) {
      Gravity.TOP or Gravity.START
    } else {
      Gravity.TOP or Gravity.CENTER_HORIZONTAL
    }
    if (lp.width == box.widthPx &&
      lp.height == boxHeightPx &&
      lp.topMargin == box.topMarginPx &&
      lp.marginStart == box.leftMarginPx &&
      lp.gravity == targetGravity
    ) {
      return
    }
    lp.width = box.widthPx
    lp.height = boxHeightPx
    lp.topMargin = box.topMarginPx
    lp.marginStart = box.leftMarginPx
    lp.gravity = targetGravity
    card.layoutParams = lp
  }

  /** 立即收尾（窗口还挂着时的兜底路径）：先摘窗口，再走收尾。 */
  private fun cleanup() {
    // dismiss 已经摘过窗口时不重复摘：releaseAllPageViews 不便宜。
    if (!windowDetachedForDismiss) detachWindowForDismiss()
    finalizeCleanup()
  }

  /** 窗口摘掉之后的清理：停监听 / 丢宿主视图 / 资源复位。可在下一帧执行。 */
  private fun finalizeCleanup() {
    dismissScheduled = false
    ++chromeRaiseToken
    chromeRaiseRunnable?.let { mainHandler.removeCallbacks(it) }
    chromeRaiseRunnable = null
    OverlayPerformanceMonitorBinding.onOverlayHidden(appContext)
    settingsCollectJob?.cancel()
    settingsCollectJob = null
    flushPendingPages()
    deactivateBackHandling()
    // 会话结束**不再**丢弃宿主视图：跨会话复用是"呼出不顿、也不空白"的关键。
    // （之前每次 clear 的代价是下次打开要同步重建 binder + AppWidgetHostView。）
    // 打开时本来就会发 ACTION_APPWIDGET_UPDATE，集合型小组件会随新 RemoteViews 重建适配器。
    // 窗口与挂载器登记也一并保留（dismiss 只隐藏不销毁）；真正销毁走 destroyWindowCompletely，
    // 那里才负责 attachment.detach。
    appContext?.let { ctx ->
      if (!WidgetPickerOverlayWindow.isShowing &&
        !WidgetBindTrampolineActivity.isActive()
      ) {
        WidgetPopupHost.stopListening(ctx)
      }
    }
    screenOffDismissReceiver.unregister()
    // ⚠️ 窗口复用模式：rootComposeOwner / rootLayout / cardLayout / layoutParams /
    // windowManager 全部保留，下次 show 直接复用同一个窗口（rootComposeOwner 也因此不能
    // 在这里 destroy —— 内置组件的 ComposeView 复用时还要找它）。
    // 真正销毁走 destroyWindowCompletely()，那里才拆窗口 + destroy Compose owner。
    // 注意 isShowing 需要 isVisible，隐藏中的窗口不会误判为"显示中"。
    suspendedForPicker = false
    savedFlagsBeforePickerSuspend = null
    OverlaySceneController.onContentPanelHidden()
    // 触钮视觉重排（四条边的浮窗）不该挡在收起路径上：挪到下一帧再刷。
    val ctxForVisuals = appContext
    mainHandler.post {
      if (!isVisible) {
        SlideIndexAccessibilityService.refreshTriggerVisuals()
      }
    }
    // 空格期预热：面板已关、主线程空闲，提前把宿主视图建好（下次呼出即命中缓存）。
    val prewarmCtx = appContext
    val prewarmPages = currentSettings?.widgetPanelPages
    if (prewarmCtx != null && !prewarmPages.isNullOrEmpty()) {
      mainHandler.postDelayed(
        {
          if (!isVisible && !WidgetPopupOverlayWindow.isShowing) {
            WidgetPopupHost.prewarmHostViews(
              prewarmCtx,
              com.slideindex.app.widget.WidgetPanelDefaults.effectivePages(prewarmPages),
              WidgetPopupHost.OVERLAY_SCOPE,
            )
          }
        },
        300L,
      )
    }
    isVisible = false
    blockingTouches = false
    currentSettings = null
    currentSide = null
    currentAnchorRawY = null
    isWidgetAddFlowActive = false
    pendingPagesToSave = null
    appContext = null
    overlayDeps = null
  }


  private fun startSettingsSync(deps: OverlayDependencies) {
    settingsCollectJob?.cancel()
    settingsCollectJob = overlayScope.launch {
      deps.settingsRepository.settings.collectLatest { latest ->
        currentSettings = latest
        WidgetClickClosePolicy.mode = WidgetClickClosePolicy.modeFromSetting(
          latest.widgetPanelCloseOnClickMode,
        )
        cardLayout?.let { card ->
          val pages = WidgetPanelDefaults.effectivePages(latest.widgetPanelPages)
          card.updatePages(pages)
          card.updateSettings(latest)
        }
        OverlayPerformanceMonitorBinding.syncUserPreference(latest, appContext)
      }
    }
  }

  private const val CHROME_RAISE_RETRY_MS = 200L
  private const val TAG = "WidgetPopupOverlay"
}
