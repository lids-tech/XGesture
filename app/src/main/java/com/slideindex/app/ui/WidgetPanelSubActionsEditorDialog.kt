package com.slideindex.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.slideindex.app.gesture.ActionPickerCatalogPolicy
import com.slideindex.app.gesture.GestureAction
import com.slideindex.app.gesture.GestureTriggerType
import com.slideindex.app.gesture.SlotPickerKind
import com.slideindex.app.ui.picker.ActivityShortcutPickActivityScreen
import com.slideindex.app.ui.picker.ActivityShortcutPickAppScreen
import com.slideindex.app.ui.picker.MyShortcutsFolderScreen
import com.slideindex.app.ui.picker.PresetShortcutsFolderScreen
import com.slideindex.app.ui.viewmodel.ExtensionSettingsViewModel
import com.slideindex.app.widget.MAX_SUB_ACTIONS
import com.slideindex.app.widget.WidgetPanelItem
import com.slideindex.app.widget.WidgetPanelSubAction
import com.slideindex.app.widget.WidgetPanelSubActions
import com.slideindex.app.widget.WidgetPanelSubMenuConfig
import kotlin.math.roundToInt

/**
 * 格子配置页里的二级菜单草稿。
 *
 * 它跟上游“单击/长按动作”的草稿一起由 [WidgetPanelItemEditScreen] 持有，
 * 由页面底部统一的“保存”落盘，不再维护一套独立的“二级菜单保存”入口。
 */
class WidgetPanelSubMenuDraft(initialItem: WidgetPanelItem? = null) {
    var subActions by mutableStateOf(initialItem?.subActions.orEmpty())
    var subMenu by mutableStateOf(initialItem?.subMenu?.normalized() ?: WidgetPanelSubMenuConfig())
    var iconKey by mutableStateOf(initialItem?.iconKey.orEmpty())
    var containerColorArgb by mutableStateOf(initialItem?.containerColorArgb ?: 0L)
    var iconColorArgb by mutableStateOf(initialItem?.iconColorArgb ?: 0L)
    var labelColorArgb by mutableStateOf(initialItem?.labelColorArgb ?: 0L)

    fun isDirtyAgainst(item: WidgetPanelItem?): Boolean {
        if (item == null) return false
        return subActions != item.subActions ||
            subMenu != item.subMenu.normalized() ||
            iconKey != item.iconKey ||
            containerColorArgb != item.containerColorArgb ||
            iconColorArgb != item.iconColorArgb ||
            labelColorArgb != item.labelColorArgb
    }

    fun syncFrom(item: WidgetPanelItem) {
        subActions = item.subActions
        subMenu = item.subMenu.normalized()
        iconKey = item.iconKey
        containerColorArgb = item.containerColorArgb
        iconColorArgb = item.iconColorArgb
        labelColorArgb = item.labelColorArgb
    }

    fun applyTo(item: WidgetPanelItem): WidgetPanelItem = item.copy(
        subActions = subActions,
        subMenu = subMenu.normalized(),
        iconKey = iconKey,
        containerColorArgb = containerColorArgb,
        iconColorArgb = iconColorArgb,
        labelColorArgb = labelColorArgb,
    )

    companion object {
        val Saver: Saver<WidgetPanelSubMenuDraft, Any> = listSaver(
            save = { draft ->
                listOf(
                    ArrayList(draft.subActions),
                    draft.subMenu.encode(),
                    draft.iconKey,
                    draft.containerColorArgb,
                    draft.iconColorArgb,
                    draft.labelColorArgb,
                )
            },
            restore = { values ->
                WidgetPanelSubMenuDraft().apply {
                    subActions = (values.getOrNull(0) as? List<*>)?.filterIsInstance<String>().orEmpty()
                    subMenu = WidgetPanelSubMenuConfig.decode(values.getOrNull(1) as? String)
                    iconKey = values.getOrNull(2) as? String ?: ""
                    containerColorArgb = values.getOrNull(3) as? Long ?: 0L
                    iconColorArgb = values.getOrNull(4) as? Long ?: 0L
                    labelColorArgb = values.getOrNull(5) as? Long ?: 0L
                }
            },
        )
    }
}

/**
 * 嵌在“格子配置”页长按动作下面的二级菜单配置区。
 *
 * 这里只负责配置内容，不再有独立的全屏标题栏/保存按钮；保存与离开确认由
 * [WidgetPanelItemEditScreen] 的底部统一保存栏负责。
 */
@Composable
fun WidgetPanelSubMenuInlineSection(
    item: WidgetPanelItem,
    draft: WidgetPanelSubMenuDraft,
    onAddAction: () -> Unit,
) {
    val context = LocalContext.current
    val viewModel: ExtensionSettingsViewModel = hiltViewModel()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val defaultConfig = WidgetPanelSubMenuConfig()

    fun replace(index: Int, entry: String) {
        draft.subActions = draft.subActions.toMutableList().also { it[index] = entry }
    }

    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("长按二级菜单", style = MaterialTheme.typography.titleMedium)
        Text(
            "长按格子会先弹出这里的二级菜单；松手时未移动到菜单项，则执行上面的长按动作；长按动作留空时沿用原来的长按小窗/默认行为。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "容器图标",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.weight(1f),
            )
            key(draft.iconKey) {
                ActionIconPickerHost(
                    action = item.toGestureAction(),
                    iconKey = draft.iconKey.takeIf { it.isNotBlank() },
                    sizeDp = 40,
                    storageKey = "widget-panel-cell:${item.appWidgetId}",
                    onIconChange = { key -> draft.iconKey = key.orEmpty() },
                    onReset = { draft.iconKey = "" },
                )
            }
        }
        QuickWheelSlotColorRow(
            title = "容器颜色",
            argb = draft.containerColorArgb,
        ) { draft.containerColorArgb = it }
        QuickWheelSlotColorRow(
            title = "图标颜色",
            argb = draft.iconColorArgb,
        ) { draft.iconColorArgb = it }
        QuickWheelSlotColorRow(
            title = "文字颜色",
            argb = draft.labelColorArgb,
        ) { draft.labelColorArgb = it }

        Text("布局", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
        val config = draft.subMenu
        Row(verticalAlignment = Alignment.CenterVertically) {
            QuickWheelIntRow(
                title = "列数",
                description = "网格每行放几个",
                value = config.columns,
                range = WidgetPanelSubMenuConfig.MIN_COLUMNS..WidgetPanelSubMenuConfig.MAX_COLUMNS,
                modifier = Modifier.weight(1f),
                onValueChange = { draft.subMenu = draft.subMenu.copy(columns = it) },
            )
            DefaultResetButton { draft.subMenu = draft.subMenu.copy(columns = defaultConfig.columns) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            QuickWheelIntRow(
                title = "行数",
                description = "网格放几行（不足时整块居中）",
                value = config.rows,
                range = WidgetPanelSubMenuConfig.MIN_ROWS..WidgetPanelSubMenuConfig.MAX_ROWS,
                modifier = Modifier.weight(1f),
                onValueChange = { draft.subMenu = draft.subMenu.copy(rows = it) },
            )
            DefaultResetButton { draft.subMenu = draft.subMenu.copy(rows = defaultConfig.rows) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            QuickWheelSliderRow(
                title = "左右偏移",
                description = "整块网格相对格子的水平位移",
                value = config.offsetXDp.toFloat(),
                range = WidgetPanelSubMenuConfig.MIN_OFFSET_DP.toFloat()..
                    WidgetPanelSubMenuConfig.MAX_OFFSET_DP.toFloat(),
                unit = "dp",
                modifier = Modifier.weight(1f),
            ) { draft.subMenu = draft.subMenu.copy(offsetXDp = it.roundToInt()) }
            DefaultResetButton { draft.subMenu = draft.subMenu.copy(offsetXDp = defaultConfig.offsetXDp) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            QuickWheelSliderRow(
                title = "上下偏移",
                description = "整块网格相对格子的垂直位移",
                value = config.offsetYDp.toFloat(),
                range = WidgetPanelSubMenuConfig.MIN_OFFSET_DP.toFloat()..
                    WidgetPanelSubMenuConfig.MAX_OFFSET_DP.toFloat(),
                unit = "dp",
                modifier = Modifier.weight(1f),
            ) { draft.subMenu = draft.subMenu.copy(offsetYDp = it.roundToInt()) }
            DefaultResetButton { draft.subMenu = draft.subMenu.copy(offsetYDp = defaultConfig.offsetYDp) }
        }

        Text("容器外观", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            QuickWheelSliderRow(
                title = "横向间距",
                description = "相邻容器之间的水平净间距",
                value = config.itemGapXDp.toFloat(),
                range = WidgetPanelSubMenuConfig.MIN_ITEM_GAP_DP.toFloat()..
                    WidgetPanelSubMenuConfig.MAX_ITEM_GAP_DP.toFloat(),
                unit = "dp",
                modifier = Modifier.weight(1f),
            ) { draft.subMenu = draft.subMenu.copy(itemGapXDp = it.roundToInt()) }
            DefaultResetButton { draft.subMenu = draft.subMenu.copy(itemGapXDp = defaultConfig.itemGapXDp) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            QuickWheelSliderRow(
                title = "纵向间距",
                description = "相邻容器之间的垂直净间距",
                value = config.itemGapYDp.toFloat(),
                range = WidgetPanelSubMenuConfig.MIN_ITEM_GAP_DP.toFloat()..
                    WidgetPanelSubMenuConfig.MAX_ITEM_GAP_DP.toFloat(),
                unit = "dp",
                modifier = Modifier.weight(1f),
            ) { draft.subMenu = draft.subMenu.copy(itemGapYDp = it.roundToInt()) }
            DefaultResetButton { draft.subMenu = draft.subMenu.copy(itemGapYDp = defaultConfig.itemGapYDp) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            QuickWheelSliderRow(
                title = "容器尺寸",
                description = "容器正方形边长",
                value = config.containerSizeDp.toFloat(),
                range = WidgetPanelSubMenuConfig.MIN_CONTAINER_SIZE_DP.toFloat()..
                    WidgetPanelSubMenuConfig.MAX_CONTAINER_SIZE_DP.toFloat(),
                unit = "dp",
                modifier = Modifier.weight(1f),
            ) {
                val size = it.roundToInt()
                draft.subMenu = draft.subMenu.copy(
                    containerSizeDp = size,
                    containerCornerDp = draft.subMenu.containerCornerDp.coerceAtMost(size / 2),
                )
            }
            DefaultResetButton { draft.subMenu = draft.subMenu.copy(containerSizeDp = defaultConfig.containerSizeDp) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            QuickWheelSliderRow(
                title = "容器圆角",
                description = "0 = 直角，等于半边长时是圆形",
                value = config.containerCornerDp.toFloat(),
                range = 0f..(config.containerSizeDp / 2).toFloat().coerceAtLeast(1f),
                unit = "dp",
                modifier = Modifier.weight(1f),
            ) { draft.subMenu = draft.subMenu.copy(containerCornerDp = it.roundToInt()) }
            DefaultResetButton { draft.subMenu = draft.subMenu.copy(containerCornerDp = defaultConfig.containerCornerDp) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            QuickWheelSliderRow(
                title = "图标大小",
                description = "图标占容器尺寸的百分比",
                value = config.iconSizePercent.toFloat(),
                range = WidgetPanelSubMenuConfig.MIN_ICON_PERCENT.toFloat()..
                    WidgetPanelSubMenuConfig.MAX_ICON_PERCENT.toFloat(),
                unit = "%",
                modifier = Modifier.weight(1f),
            ) { draft.subMenu = draft.subMenu.copy(iconSizePercent = it.roundToInt()) }
            DefaultResetButton { draft.subMenu = draft.subMenu.copy(iconSizePercent = defaultConfig.iconSizePercent) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            QuickWheelSliderRow(
                title = "文字大小",
                description = "名称文字大小；100% = 基准",
                value = config.labelSizePercent.toFloat(),
                range = WidgetPanelSubMenuConfig.MIN_LABEL_PERCENT.toFloat()..
                    WidgetPanelSubMenuConfig.MAX_LABEL_PERCENT.toFloat(),
                unit = "%",
                modifier = Modifier.weight(1f),
            ) { draft.subMenu = draft.subMenu.copy(labelSizePercent = it.roundToInt()) }
            DefaultResetButton { draft.subMenu = draft.subMenu.copy(labelSizePercent = defaultConfig.labelSizePercent) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            QuickWheelSliderRow(
                title = "背景不透明度",
                description = "0% = 容器完全透明，100% = 不透明",
                value = config.backgroundAlphaPercent.toFloat(),
                range = 0f..100f,
                unit = "%",
                modifier = Modifier.weight(1f),
            ) { draft.subMenu = draft.subMenu.copy(backgroundAlphaPercent = it.roundToInt()) }
            DefaultResetButton { draft.subMenu = draft.subMenu.copy(backgroundAlphaPercent = defaultConfig.backgroundAlphaPercent) }
        }
        QuickWheelColorRow(
            title = "容器颜色",
            description = "所有菜单项的默认底色",
            argb = config.containerColorArgb,
        ) { draft.subMenu = draft.subMenu.copy(containerColorArgb = it) }
        QuickWheelSlotColorRow(
            title = "图标颜色",
            argb = config.iconColorArgb,
        ) { draft.subMenu = draft.subMenu.copy(iconColorArgb = it) }
        QuickWheelSlotColorRow(
            title = "名称颜色",
            argb = config.labelColorArgb.takeIf { it != 0xFFFFFFFFL } ?: 0L,
        ) {
            draft.subMenu = draft.subMenu.copy(
                labelColorArgb = if (it == 0L) 0xFFFFFFFFL else it,
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("显示名称", modifier = Modifier.weight(1f))
            Switch(
                checked = config.showLabels,
                onCheckedChange = { draft.subMenu = draft.subMenu.copy(showLabels = it) },
            )
        }

        Text(
            if (draft.subActions.isEmpty()) "还没有动作：长按不弹菜单" else "菜单项",
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.padding(top = 8.dp),
        )
        draft.subActions.forEachIndexed { index, entry ->
            key(index, entry) {
                val parsed = WidgetPanelSubActions.parse(listOf(entry)).firstOrNull()
                if (parsed == null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("(无效动作)", modifier = Modifier.weight(1f))
                        IconButton(
                            onClick = {
                                draft.subActions = draft.subActions.filterIndexed { i, _ -> i != index }
                            },
                        ) {
                            Icon(Icons.Default.Delete, null)
                        }
                    }
                } else {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val shellCommandPreviewKey = remember(parsed.action, settings.shellCommands) {
                                val shellAction = parsed.action as? GestureAction.ExecuteShellCommand
                                val saved = shellAction?.let {
                                    com.slideindex.app.shell.ShellCommandDisplayResolver
                                        .resolve(it.command, settings.shellCommands)
                                }
                                when {
                                    saved == null -> null
                                    saved.iconType == com.slideindex.app.shell.ShellCommandIconType.TEXT ->
                                        saved.textIcon?.takeIf { it.isNotBlank() }?.let {
                                            ActionIconKeyCodec.text(it)
                                        }
                                    saved.iconType == com.slideindex.app.shell.ShellCommandIconType.URI ->
                                        saved.iconPath?.takeIf { it.isNotBlank() }?.let { path ->
                                            ActionIconKeyCodec.file(
                                                java.io.File(context.filesDir, path).absolutePath,
                                            )
                                        }
                                    else -> null
                                }
                            }
                            ActionIconPickerHost(
                                action = parsed.action,
                                iconKey = parsed.iconKey.takeIf { it.isNotBlank() } ?: shellCommandPreviewKey,
                                sizeDp = 40,
                                storageKey = "widget-panel-sub:${item.appWidgetId}:$index",
                                onIconChange = { key ->
                                    replace(index, parsed.copy(iconKey = key.orEmpty()).encode())
                                },
                                onReset = { replace(index, parsed.copy(iconKey = "").encode()) },
                            )
                            OutlinedTextField(
                                value = parsed.customName,
                                onValueChange = { name ->
                                    replace(index, parsed.copy(customName = name).encode())
                                },
                                placeholder = {
                                    Text(
                                        WidgetPanelSubActions.displayName(
                                            context,
                                            parsed.copy(customName = ""),
                                            settings.shellCommands,
                                        ),
                                    )
                                },
                                singleLine = true,
                                modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                            )
                            IconButton(
                                onClick = {
                                    moveItem(draft.subActions, index, -1)?.let { draft.subActions = it }
                                },
                                enabled = index > 0,
                            ) { Text("↑") }
                            IconButton(
                                onClick = {
                                    moveItem(draft.subActions, index, +1)?.let { draft.subActions = it }
                                },
                                enabled = index < draft.subActions.lastIndex,
                            ) { Text("↓") }
                            IconButton(
                                onClick = {
                                    draft.subActions = draft.subActions.filterIndexed { i, _ -> i != index }
                                },
                            ) { Icon(Icons.Default.Delete, null) }
                        }
                        QuickWheelSlotColorRow(
                            title = "容器颜色",
                            argb = parsed.containerColorArgb,
                        ) { replace(index, parsed.copy(containerColorArgb = it).encode()) }
                        QuickWheelSlotColorRow(
                            title = "图标颜色",
                            argb = parsed.iconTintArgb,
                        ) { replace(index, parsed.copy(iconTintArgb = it).encode()) }
                        QuickWheelSlotColorRow(
                            title = "名称颜色",
                            argb = parsed.labelColorArgb,
                        ) { replace(index, parsed.copy(labelColorArgb = it).encode()) }
                    }
                }
            }
        }

        Button(
            onClick = onAddAction,
            enabled = draft.subActions.size < MAX_SUB_ACTIONS,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(top = 8.dp),
        ) {
            Icon(Icons.Default.Add, null)
            Text("添加动作")
        }
    }
}

private sealed interface SubActionPage {
    data object ActionPick : SubActionPage
    data object MyShortcuts : SubActionPage
    data object PresetShortcuts : SubActionPage
    data object PickApp : SubActionPage
    data class PickActivity(val packageName: String) : SubActionPage
    data class ShellCommand(val initialCommand: String) : SubActionPage
    data class SimulateKeyEvent(val action: GestureAction.SimulateKeyEvent) : SubActionPage
}

/**
 * “添加动作”选择流程：只负责把用户选中的动作返回给内联配置区。
 * 列表/布局配置本身已经内联在格子配置页里，不再有第二套完整编辑器。
 */
@Composable
fun WidgetPanelSubActionPickerDialog(
    onDismiss: () -> Unit,
    onPicked: (GestureAction) -> Unit,
) {
    val viewModel: ExtensionSettingsViewModel = hiltViewModel()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    var page by remember { mutableStateOf<SubActionPage>(SubActionPage.ActionPick) }

    fun pick(action: GestureAction) {
        onPicked(action)
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            when (val current = page) {
                SubActionPage.ActionPick -> GestureActionPickerScreen(
                    trigger = GestureTriggerType.SHORT_SWIPE_IN,
                    current = GestureAction.None,
                    catalogPolicy = ActionPickerCatalogPolicy.Slot(SlotPickerKind.OverlayTap),
                    onDismiss = onDismiss,
                    onSelect = { action -> pick(action) },
                    onOpenMyShortcuts = { page = SubActionPage.MyShortcuts },
                    onOpenPresetShortcuts = { page = SubActionPage.PresetShortcuts },
                    onOpenPickApp = { page = SubActionPage.PickApp },
                    onOpenExecuteShellCommand = { command -> page = SubActionPage.ShellCommand(command) },
                    onOpenSimulateKeyEvent = { event -> page = SubActionPage.SimulateKeyEvent(event) },
                )

                SubActionPage.MyShortcuts -> MyShortcutsFolderScreen(
                    activityShortcuts = settings.activityShortcuts,
                    onBack = { page = SubActionPage.ActionPick },
                    onBrowseNewShortcut = { page = SubActionPage.PickApp },
                    onSelectRadio = { action -> pick(action) },
                )

                SubActionPage.PresetShortcuts -> PresetShortcutsFolderScreen(
                    onBack = { page = SubActionPage.ActionPick },
                    onSelectRadio = { action -> pick(action) },
                )

                SubActionPage.PickApp -> ActivityShortcutPickAppScreen(
                    onBack = { page = SubActionPage.ActionPick },
                    onSelectApp = { app -> page = SubActionPage.PickActivity(app.packageName) },
                )

                is SubActionPage.PickActivity -> ActivityShortcutPickActivityScreen(
                    packageName = current.packageName,
                    onBack = { page = SubActionPage.PickApp },
                    onSelectActivity = { activity ->
                        val component = "${activity.packageName}/${activity.className}"
                        pick(GestureAction.LaunchShortcut.component(component, activity.label))
                    },
                )

                is SubActionPage.ShellCommand -> GestureExecuteShellCommandScreen(
                    initialCommand = current.initialCommand,
                    shellCommands = settings.shellCommands,
                    overlayMode = true,
                    onBack = { page = SubActionPage.ActionPick },
                    onConfirm = { command -> pick(GestureAction.ExecuteShellCommand(command)) },
                )

                is SubActionPage.SimulateKeyEvent -> GestureSimulateKeyEventScreen(
                    initialAction = current.action,
                    onBack = { page = SubActionPage.ActionPick },
                    onConfirm = { action -> pick(action) },
                )
            }
        }
    }
}

/** 把面板格子还原成一个“代表动作”，只用于图标选择页展示与默认图标解析。 */
private fun WidgetPanelItem.toGestureAction(): GestureAction {
    return when (itemType) {
        com.slideindex.app.widget.ITEM_TYPE_ACTION ->
            com.slideindex.app.launcher.QuickLauncherItemCodec.parseActionPayload(intentUri)
                ?: GestureAction.None
        com.slideindex.app.widget.ITEM_TYPE_SHORTCUT -> shortcutRepresentativeAction()
        else -> GestureAction.LaunchApp(packageName = packageName, cloneUserId = cloneUserId)
    }
}

/** 面板格子里的「快捷方式」可能是动态 / 组件 / intent 形态，只取一个代表用于图标选择。 */
private fun WidgetPanelItem.shortcutRepresentativeAction(): GestureAction {
    val decoded = com.slideindex.app.gesture.GestureShortcutPayload.decode(intentUri)
        ?: return GestureAction.None
    return when (decoded) {
        is com.slideindex.app.gesture.GestureShortcutPayload.Decoded.Dynamic ->
            GestureAction.LaunchShortcut.dynamic(decoded.packageName, decoded.shortcutId, decoded.label)
        is com.slideindex.app.gesture.GestureShortcutPayload.Decoded.Component ->
            GestureAction.LaunchShortcut.component(decoded.componentFlat, decoded.label)
        is com.slideindex.app.gesture.GestureShortcutPayload.Decoded.IntentShortcut,
        is com.slideindex.app.gesture.GestureShortcutPayload.Decoded.IntentsShortcut,
        ->
            GestureAction.LaunchShortcut.component(
                com.slideindex.app.gesture.GestureShortcutPayload.encodeComponent(
                    "$packageName/$className",
                    label,
                ),
                label,
            )
    }
}

/** 列表内上移 / 下移；越界返回 null。 */
private fun moveItem(list: List<String>, index: Int, delta: Int): List<String>? {
    val target = index + delta
    if (target !in list.indices) return null
    val mutable = list.toMutableList()
    val moved = mutable.removeAt(index)
    mutable.add(target, moved)
    return mutable
}

/** 用当前字段重新编码这一项（改名称 / 改图标 / 改颜色都走它）。 */
private fun WidgetPanelSubAction.encode(): String =
    WidgetPanelSubActions.encode(
        action = action,
        customName = customName,
        iconKey = iconKey,
        containerColorArgb = containerColorArgb,
        iconTintArgb = iconTintArgb,
        labelColorArgb = labelColorArgb,
    )

/** 每项设置右侧的「默认」按钮：一键恢复该项默认值。 */
@Composable
private fun DefaultResetButton(onClick: () -> Unit) {
    TextButton(onClick = onClick) {
        Text(
            "默认",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
