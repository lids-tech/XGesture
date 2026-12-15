package com.slideindex.app.ui.navigation

import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import top.yukonga.miuix.kmp.nav.core.NavEntryBuilder
import com.slideindex.app.ui.WidgetPanelSettingsScreen
import com.slideindex.app.ui.viewmodel.WidgetPanelEditorViewModel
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
        )
    }
}
