package com.slideindex.app.overlay

import com.slideindex.app.gesture.ActionExecutor
import com.slideindex.app.overlay.panels.GestureActionRunner

/**
 * `:app` 的 [ActionExecutor] → 面板模块的 [GestureActionRunner]。
 *
 * 面板（quickwheel / fingertip 等）只表达"执行哪个动作"，真正的执行仍在 `:app`。
 *
 * @param onBeginMoveScreenHold 「移动屏幕」的持续拖动入口。它必须由**手势会话**接管后续
 *   move/up 事件，所以只有能拿到会话的调用点（如 `GestureSession` 呼出轮盘）才传；不传时
 *   该能力返回 false，轮盘点选「移动屏幕」会打日志提示原因。
 */
internal fun ActionExecutor.asGestureActionRunner(
    onBeginMoveScreenHold: ((Float, Float) -> Boolean)? = null,
): GestureActionRunner = object : GestureActionRunner {
    override fun run(
        action: com.slideindex.app.gesture.GestureAction,
        settings: com.slideindex.app.settings.AppSettings,
        longPressArmed: Boolean,
        anchorRawX: Float?,
        anchorRawY: Float?,
        panelSide: PanelSide?,
    ) {
        execute(
            action = action,
            settings = settings,
            longPressArmed = longPressArmed,
            anchorRawX = anchorRawX,
            anchorRawY = anchorRawY,
            panelSide = panelSide,
        )
    }

    override fun beginMoveScreenHold(anchorRawX: Float, anchorRawY: Float): Boolean =
        onBeginMoveScreenHold?.invoke(anchorRawX, anchorRawY) ?: false
}
