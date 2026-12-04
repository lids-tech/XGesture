package com.slideindex.app.ui.widgetpanel

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.slideindex.app.R
import com.slideindex.app.launcher.QuickLauncherPanelDefaults
import com.slideindex.app.ui.materialSymbol
import com.slideindex.app.ui.miuix.MiuixConfirmDialog
import com.slideindex.app.ui.miuix.MiuixFormDialog
import com.slideindex.app.ui.miuix.MiuixGlassIconDropdown
import com.slideindex.app.ui.miuix.MiuixLabeledTextField
import com.slideindex.app.ui.miuix.MiuixSymbolIcon
import com.slideindex.app.ui.miuix.MiuixTabSettingsCard
import com.slideindex.app.ui.miuix.at
import com.slideindex.app.widget.WidgetPanelDefaults
import com.slideindex.app.widget.WidgetPanelMutator
import com.slideindex.app.widget.WidgetPanelPage
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.basic.DropdownEntry
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Add
import top.yukonga.miuix.kmp.icon.symbol.More
import top.yukonga.miuix.kmp.theme.MiuixTheme

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WidgetPanelPageManagementSection(
    pages: List<WidgetPanelPage>,
    selectedIndex: Int,
    onPagesChange: (List<WidgetPanelPage>) -> Unit,
    onSelectedIndexChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val latestPages by rememberUpdatedState(pages)
    val safeIndex = selectedIndex.coerceIn(0, (pages.size - 1).coerceAtLeast(0))
    val context = androidx.compose.ui.platform.LocalContext.current
    val currentPage = pages.getOrElse(safeIndex) { WidgetPanelDefaults.defaultPage }
    var renameTarget by remember { mutableStateOf<WidgetPanelPage?>(null) }
    var renameText by remember { mutableStateOf("") }
    var deleteTarget by remember { mutableStateOf<WidgetPanelPage?>(null) }

    // ── 页签长按拖动排序 ──────────────────────────────────────────
    // Miuix 的 TabRowWithContour 不支持自定义手势，所以页签行自绘（同风格）。
    // 拖动过程中**不重排列表**：一旦在 onDrag 里改 localPages，重组会让每个页签
    // 承载的 page 变化，pointerInput(page.id) 因 key 变化重启，进行中的拖动手势
    // 被掐断，松手时 onDragEnd 不再触发，排序就永远提交不了（旧版 bug）。
    // 现在只记录拖动起落点与位移，其它页签用动画让位；松手才一次性提交新顺序。
    var localPages by remember(pages) { mutableStateOf(pages) }
    var draggingIndex by remember { mutableStateOf(-1) }
    var dragOffsetPx by remember { mutableStateOf(0f) }
    var projectedIndex by remember { mutableStateOf(-1) }
    var tabRowWidthPx by remember { mutableStateOf(1f) }
    val density = LocalDensity.current
    val tabSpacingPx = with(density) { 4.dp.toPx() }
    val tabChipWidthPx = if (localPages.isEmpty()) {
        1f
    } else {
        ((tabRowWidthPx - tabSpacingPx * (localPages.size - 1)) / localPages.size)
            .coerceAtLeast(1f)
    }
    val tabStepPx = tabChipWidthPx + tabSpacingPx
    // pointerInput 的 block 只在 key 变化时重启，捕获的是旧值，所以这些都走最新值。
    val latestTabStepPx by rememberUpdatedState(tabStepPx)
    val latestOnPagesChange by rememberUpdatedState(onPagesChange)
    val latestOnSelectedIndexChange by rememberUpdatedState(onSelectedIndexChange)

    fun commitDragReorder() {
        val from = draggingIndex
        val to = projectedIndex
        draggingIndex = -1
        dragOffsetPx = 0f
        projectedIndex = -1
        if (from < 0 || to < 0 || from == to) return
        // 用 latestPages（当前落盘的最新数据）按拖动过程中的相对顺序重排，而不是直接提交
        // localPages：localPages 可能还停留在重命名/开关写入回流之前，直接提交会把刚写进去
        // 的新名称/新状态覆盖回旧值（旧版"改名后拖动名称变回 面板 N"就是这个原因）。
        val latest = latestPages
        val order = localPages.map { it.id }
        val byId = latest.associateBy { it.id }
        val ordered = order.mapNotNull { byId[it] } + latest.filter { it.id !in order }
        if (from !in ordered.indices || to !in ordered.indices) return
        val reordered = ordered.toMutableList()
        reordered.add(to, reordered.removeAt(from))
        localPages = reordered
        latestOnPagesChange(reordered)
        // 选中面板跟随被拖的那个页签。
        latestOnSelectedIndexChange(to)
    }

    fun updatePage(index: Int, updated: WidgetPanelPage) {
        if (index !in latestPages.indices) return
        onPagesChange(WidgetPanelMutator.replacePage(latestPages, index, updated))
    }

    val renameLabel = stringResource(R.string.quick_launcher_panel_rename)
    LaunchedEffect(renameTarget?.id) {
        renameTarget?.let { renameText = it.name }
    }
    val deleteLabel = stringResource(R.string.quick_launcher_panel_delete)
    val duplicateLabel = stringResource(R.string.widget_panel_duplicate_page)
    val panelMenuEntry = DropdownEntry(
        items = listOf(
            DropdownItem(
                text = renameLabel,
                onClick = {
                    renameTarget = currentPage
                    renameText = currentPage.name
                },
                icon = { modifier ->
                    Icon(
                        Icons.Default.Edit,
                        contentDescription = null,
                        modifier = modifier.size(20.dp),
                    )
                },
            ),
            DropdownItem(
                text = duplicateLabel,
                enabled = pages.size < QuickLauncherPanelDefaults.MAX_PANELS,
                onClick = {
                    val duplicated = WidgetPanelMutator.duplicatePage(context, latestPages, safeIndex)
                    if (duplicated != null) {
                        onPagesChange(duplicated)
                        onSelectedIndexChange(duplicated.lastIndex)
                    }
                },
                icon = { modifier ->
                    Icon(
                        Icons.Default.Edit,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onBackground,
                        modifier = modifier.size(20.dp),
                    )
                },
            ),
            DropdownItem(
                text = deleteLabel,
                enabled = pages.size > 1,
                onClick = { deleteTarget = currentPage },
                icon = { modifier ->
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = modifier.size(20.dp),
                    )
                },
            ),
        ),
    )

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SmallTitle(stringResource(R.string.widget_panel_grid_section))

        val displayName = currentPage.name.ifBlank {
            stringResource(R.string.quick_launcher_panel_default_name, safeIndex + 1)
        }

        MiuixTabSettingsCard(
            tabs = null,
            selectedTabIndex = safeIndex,
            onTabSelected = onSelectedIndexChange,
        ) {
            if (localPages.size > 1) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .onSizeChanged { tabRowWidthPx = it.width.toFloat().coerceAtLeast(1f) }
                        .padding(top = 12.dp, bottom = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    localPages.forEachIndexed { index, page ->
                        val isDragging = draggingIndex == index
                        val label = page.name.ifBlank {
                            stringResource(
                                R.string.quick_launcher_panel_default_name,
                                index + 1,
                            )
                        }
                        // 其它页签按「预计落点」平移一格让位，拖动中的页签直接跟手。
                        val slotShift = when {
                            isDragging -> 0f
                            draggingIndex < 0 || projectedIndex < 0 -> 0f
                            index > draggingIndex && index <= projectedIndex -> -tabStepPx
                            index >= projectedIndex && index < draggingIndex -> tabStepPx
                            else -> 0f
                        }
                        val animatedShift by animateFloatAsState(
                            targetValue = slotShift,
                            animationSpec = tween(
                                durationMillis = 150,
                                easing = FastOutSlowInEasing,
                            ),
                        )
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .zIndex(if (isDragging) 1f else 0f)
                                .graphicsLayer {
                                    translationX = if (isDragging) dragOffsetPx else animatedShift
                                    scaleX = if (isDragging) 1.06f else 1f
                                    scaleY = if (isDragging) 1.06f else 1f
                                }
                                .pointerInput(page.id) {
                                    detectDragGesturesAfterLongPress(
                                        onDragStart = {
                                            val indexNow =
                                                localPages.indexOfFirst { it.id == page.id }
                                            if (indexNow >= 0) {
                                                draggingIndex = indexNow
                                                dragOffsetPx = 0f
                                                projectedIndex = indexNow
                                            }
                                        },
                                        onDrag = { change, amount ->
                                            change.consume()
                                            val from = draggingIndex
                                            if (from >= 0) {
                                                dragOffsetPx += amount.x
                                                val step = latestTabStepPx
                                                if (step > 0f) {
                                                    projectedIndex = (
                                                        from + (dragOffsetPx / step).roundToInt()
                                                    ).coerceIn(0, localPages.lastIndex)
                                                }
                                            }
                                        },
                                        onDragEnd = { commitDragReorder() },
                                        onDragCancel = {
                                            draggingIndex = -1
                                            dragOffsetPx = 0f
                                            projectedIndex = -1
                                        },
                                    )
                                }
                                .clip(RoundedCornerShape(50))
                                .background(
                                    if (index == safeIndex) {
                                        MiuixTheme.colorScheme.surfaceContainer
                                    } else {
                                        Color.Transparent
                                    },
                                )
                                .clickable { onSelectedIndexChange(index) }
                                .padding(horizontal = 8.dp, vertical = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = label,
                                style = MiuixTheme.textStyles.title4,
                                color = if (index == safeIndex) {
                                    MiuixTheme.colorScheme.primary
                                } else {
                                    MiuixTheme.colorScheme.onSurfaceVariantSummary
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            // 每个面板独立的「显示图标名称」开关在页面管理卡片外面：
            // 位于「小组件布局」参数（列数）上方，由 WidgetPanelSettingsScreen 渲染。
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = displayName,
                    modifier = Modifier
                        .weight(1f)
                        .clickable {
                            renameTarget = currentPage
                            renameText = currentPage.name
                        }
                        .padding(vertical = 8.dp),
                    style = MiuixTheme.textStyles.title4,
                    color = MiuixTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                IconButton(
                    enabled = pages.size < QuickLauncherPanelDefaults.MAX_PANELS,
                    onClick = {
                        val added = WidgetPanelMutator.addPage(latestPages)
                        onPagesChange(added)
                        onSelectedIndexChange(added.lastIndex)
                    },
                ) {
                    MiuixSymbolIcon(
                        MiuixIcons.Symbol.Add.at(430f),
                        contentDescription = stringResource(R.string.widget_panel_add_page),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                MiuixGlassIconDropdown(
                    entries = listOf(panelMenuEntry),
                    icon = materialSymbol("MoreVert"),
                    contentDescription = renameLabel,
                    capsule = false,
                )
            }
        }
    }

    MiuixFormDialog(
        show = renameTarget != null,
        onDismissRequest = { renameTarget = null },
        title = stringResource(R.string.quick_launcher_panel_rename),
        confirmText = stringResource(R.string.shell_panel_save),
        confirmEnabled = renameText.isNotBlank(),
        onConfirm = {
            val target = renameTarget ?: return@MiuixFormDialog
            val index = latestPages.indexOfFirst { it.id == target.id }
            if (index >= 0) {
                updatePage(index, target.copy(name = renameText.trim()))
            }
            renameTarget = null
        },
    ) {
        MiuixLabeledTextField(
            value = renameText,
            onValueChange = { renameText = it },
            label = stringResource(R.string.quick_launcher_panel_rename),
        )
    }

    MiuixConfirmDialog(
        show = deleteTarget != null,
        onDismissRequest = { deleteTarget = null },
        title = stringResource(R.string.widget_panel_remove_page),
        message = stringResource(
            R.string.widget_panel_remove_page_confirm,
            safeIndex + 1,
        ),
        confirmText = stringResource(R.string.shell_panel_delete),
        onConfirm = {
            val target = deleteTarget ?: return@MiuixConfirmDialog
            val index = latestPages.indexOfFirst { it.id == target.id }
            if (index >= 0) {
                WidgetPanelMutator.removePage(latestPages, index)?.let { removed ->
                    onPagesChange(removed)
                    onSelectedIndexChange(
                        safeIndex.coerceIn(0, (removed.size - 1).coerceAtLeast(0)),
                    )
                }
            }
            deleteTarget = null
        },
    )
}
