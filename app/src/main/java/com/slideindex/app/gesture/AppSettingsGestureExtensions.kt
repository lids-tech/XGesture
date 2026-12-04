package com.slideindex.app.gesture

import com.slideindex.app.util.AppShortcutLoader

fun launchShortcutFromCreated(created: AppShortcutLoader.CreatedShortcut): GestureAction.LaunchShortcut {
    // 优先完整 Intent 编码（pi:）：toUri 不携带 extras，MacroDroid / Tasker 的
    // 宏参数全在 extras 里，用 URI 执行只会打开主界面（真机反馈）。
    created.parcelPayload?.let { payload ->
        return GestureAction.LaunchShortcut.intent(payload, created.label)
    }
    created.intentUri?.let { uri ->
        return GestureAction.LaunchShortcut.intent(uri, created.label)
    }
    val component = created.componentFlat
        ?: error("CreatedShortcut missing component and intent")
    return GestureAction.LaunchShortcut.component(component, created.label)
}
