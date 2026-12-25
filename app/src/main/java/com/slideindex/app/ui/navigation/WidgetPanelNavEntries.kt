package com.slideindex.app.ui.navigation

import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import top.yukonga.miuix.kmp.nav.core.NavEntryBuilder
import com.slideindex.app.gesture.ActionPickerCatalogPolicy
import com.slideindex.app.gesture.GestureAction
import com.slideindex.app.gesture.GestureTriggerType
import com.slideindex.app.gesture.SlotPickerKind
import com.slideindex.app.launcher.QuickLauncherItemCodec
import com.slideindex.app.ui.GestureActionPickerScreen
import com.slideindex.app.ui.WidgetPanelSettingsScreen
import com.slideindex.app.ui.viewmodel.WidgetPanelEditorViewModel
import com.slideindex.app.ui.widgetpanel.WidgetPanelItemEditScreen
import com.slideindex.app.ui.widgetpanel.WidgetPanelListScreen
import com.slideindex.app.widget.WidgetPanelMutator

fun NavEntryBuilder.widgetPanelNavEntries(ctx: MainNavContext) {
    hiltEntry<AppNavKey.WidgetPanel> {
        val viewModel: WidgetPanelEditorViewModel = hiltViewModel()
        val uiState by viewModel.uiState.collectAsStateWithLifecycle()
        val context = LocalContext.current
        WidgetPanelListScreen(
            pages = uiState.pages,
            onBack = { ctx.navigateBack() },
            onCreate = {
                val added = WidgetPanelMutator.addPage(uiState.pages)
                viewModel.setPages(added)
                added.lastOrNull()?.let { page ->
                    ctx.navigate(AppNavKey.WidgetPanelEdit(page.id))
                }
            },
            onOpen = { pageId -> ctx.navigate(AppNavKey.WidgetPanelEdit(pageId)) },
            onReorder = { pages -> viewModel.setPages(pages) },
            onDuplicate = { pageId ->
                val index = uiState.pages.indexOfFirst { it.id == pageId }
                if (index >= 0) {
                    WidgetPanelMutator.duplicatePage(context, uiState.pages, index)
                        ?.let { viewModel.setPages(it) }
                }
            },
            onRename = { pageId, newName ->
                val index = uiState.pages.indexOfFirst { it.id == pageId }
                if (index >= 0) {
                    viewModel.setPages(
                        uiState.pages.map { page ->
                            if (page.id == pageId) page.copy(name = newName) else page
                        },
                    )
                }
            },
            onDelete = { pageId ->
                val index = uiState.pages.indexOfFirst { it.id == pageId }
                if (index >= 0) {
                    WidgetPanelMutator.removePage(uiState.pages, index)?.let { viewModel.setPages(it) }
                }
            },
        )
    }

    hiltEntry<AppNavKey.WidgetPanelEdit> { key ->
        val viewModel: WidgetPanelEditorViewModel = hiltViewModel()
        WidgetPanelSettingsScreen(
            viewModel = viewModel,
            onBack = { ctx.navigateBackTo(AppNavKey.WidgetPanel) },
            onPreviewWidget = { pageId ->
                ctx.showWidgetPanelPreview(pageId.takeIf { it != 0L }?.toString())
            },
            initialPageId = key.pageId,
            onEditItem = { item ->
                ctx.navigate(AppNavKey.WidgetPanelItemEdit(key.pageId, item.appWidgetId))
            },
        )
    }

    hiltEntry<AppNavKey.WidgetPanelItemEdit> { key ->
        val viewModel: WidgetPanelEditorViewModel = hiltViewModel()
        WidgetPanelItemEditScreen(
            viewModel = viewModel,
            pageId = key.pageId,
            appWidgetId = key.appWidgetId,
            onPickAction = { isLongPress ->
                ctx.navigate(AppNavKey.WidgetPanelItemActionPicker(key.pageId, key.appWidgetId, isLongPress))
            },
            onBack = { ctx.navigateBack() },
        )
    }

    hiltEntry<AppNavKey.WidgetPanelItemActionPicker> { key ->
        val viewModel: WidgetPanelEditorViewModel = hiltViewModel()
        val uiState by viewModel.uiState.collectAsStateWithLifecycle()
        val returnKey = AppNavKey.WidgetPanelItemEdit(key.pageId, key.appWidgetId)
        val pageIdx = uiState.pages.indexOfFirst { it.id == key.pageId }
        val page = uiState.pages.getOrNull(pageIdx)
        val item = page?.items?.firstOrNull { it.appWidgetId == key.appWidgetId }
        val rawPayload = if (key.isLongPress) item?.longPressActionPayload.orEmpty() else item?.clickActionPayload.orEmpty()
        val currentAction = if (rawPayload.isNotBlank()) {
            QuickLauncherItemCodec.parseActionPayload(rawPayload) ?: GestureAction.None
        } else {
            GestureAction.None
        }
        GestureActionPickerScreen(
            trigger = GestureTriggerType.SHORT_SINGLE_TAP,
            current = currentAction,
            catalogPolicy = ActionPickerCatalogPolicy.Slot(SlotPickerKind.OverlayTap),
            onDismiss = { ctx.navigateBackTo(returnKey) },
            onSelect = { action ->
                if (page != null && item != null) {
                    val encoded = if (action == GestureAction.None) {
                        ""
                    } else {
                        QuickLauncherItemCodec.encodeActionPayload(action)
                    }
                    val updatedItem = if (key.isLongPress) {
                        item.copy(longPressActionPayload = encoded)
                    } else {
                        item.copy(clickActionPayload = encoded)
                    }
                    val updatedPage = page.copy(
                        items = page.items.map { if (it.appWidgetId == key.appWidgetId) updatedItem else it },
                    )
                    viewModel.setPages(WidgetPanelMutator.replacePage(uiState.pages, pageIdx, updatedPage))
                }
                ctx.navigateBackTo(returnKey)
            },
            onOpenMyShortcuts = {},
            onOpenPresetShortcuts = {},
            onOpenPickApp = {},
            onOpenExecuteShellCommand = {},
        )
    }
}
