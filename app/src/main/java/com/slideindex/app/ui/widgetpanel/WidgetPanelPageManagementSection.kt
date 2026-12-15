package com.slideindex.app.ui.widgetpanel

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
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
    // 每个页签按名称自适应宽度（全名显示、不省略号），整行可横向滑动查看全部页签。
    // 拖动重排按实际测量出的「页签宽度 + 间距」判断落点，不再假设等宽。
    val tabChipWidthsPx = remember { mutableStateMapOf<Long, Float>() }
    val density = LocalDensity.current
    val tabSpacingPx = with(density) { 4.dp.toPx() }
    val tabScrollState = rememberScrollState()
    // pointerInput 的 block 只在 key 变化时重启，捕获的是旧值，所以这些都走最新值。
    val latestTabChipWidthsPx by rememberUpdatedState(tabChipWidthsPx.toMap())
    val latestTabSpacingPx by rememberUpdatedState(tabSpacingPx)
    val latestOnPagesChange by rememberUpdatedState(onPagesChange)
    val latestOnSelectedIndexChange by rememberUpdatedState(onSelectedIndexChange)

    // 按当前页签顺序计算「去掉被拖页签后，其余页签紧凑排列」时每个插入槽位的中心点，
    // 取离被拖页签中心最近的槽位作为落点索引。宽度不一时也不会错位。
    fun projectedIndexFor(
        draggedStartPx: Float,
        widths: Map<Long, Float>,
        spacing: Float,
        ids: List<Long>,
        fromIndex: Int,
        draggedWidth: Float,
    ): Int {
        if (ids.isEmpty() || fromIndex !in ids.indices) return -1
        // 还没量到所有页签宽度时无法可靠计算槽位中心，先不更新落点（保持原位置）。
        if (ids.any { (widths[it] ?: 0f) <= 0f }) return fromIndex
        val draggedCenter = draggedStartPx + draggedWidth / 2f
        val others = ids.filterIndexed { i, _ -> i != fromIndex }
        var acc = 0f
        var bestIndex = fromIndex
        var bestDist = Float.MAX_VALUE
        // k 表示被拖页签落到最终列表的第 k 位：其余页签保持原顺序，被拖页签插在它们第 k 个之前。
        for (k in 0..others.size) {
            val slotCenter = acc + draggedWidth / 2f
            val dist = kotlin.math.abs(draggedCenter - slotCenter)
            if (dist < bestDist) {
                bestDist = dist
                bestIndex = k
            }
            if (k < others.size) {
                acc += (widths[others[k]] ?: 0f) + spacing
            }
        }
        return bestIndex.coerceIn(0, ids.lastIndex)
    }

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
                // 页签按名称自适应宽度（全名显示、不省略），整行可左右滑动查看全部页签。
                val draggedIndex = draggingIndex
                val draggedWidth = draggedIndex.takeIf { it in localPages.indices }
                    ?.let { tabChipWidthsPx[localPages[it].id] } ?: 0f
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(tabScrollState, enabled = draggingIndex < 0),
                ) {
                    Row(
                        modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        localPages.forEachIndexed { index, page ->
                            key(page.id) {
                            val isDragging = draggingIndex == index
                            val label = page.name.ifBlank {
                                stringResource(
                                    R.string.quick_launcher_panel_default_name,
                                    index + 1,
                                )
                            }
                            // 其它页签按「预计落点」平移让位：让出被拖页签实际宽度 + 间距。
                            val slotShift = when {
                                isDragging -> 0f
                                draggingIndex < 0 || projectedIndex < 0 -> 0f
                                index > draggingIndex && index <= projectedIndex ->
                                    -(draggedWidth + tabSpacingPx)
                                index >= projectedIndex && index < draggingIndex ->
                                    draggedWidth + tabSpacingPx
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
                                    .onSizeChanged {
                                        val w = it.width.toFloat()
                                        if (w > 0f) tabChipWidthsPx[page.id] = w
                                    }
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
                                                if (from >= 0 && from in localPages.indices) {
                                                    dragOffsetPx += amount.x
                                                    val widths = latestTabChipWidthsPx
                                                    val w = widths[localPages[from].id] ?: 0f
                                                    if (w > 0f) {
                                                        var baseStart = 0f
                                                        for (i in 0 until from) {
                                                            baseStart += (widths[localPages[i].id] ?: 0f) +
                                                                latestTabSpacingPx
                                                        }
                                                        projectedIndex = projectedIndexFor(
                                                            draggedStartPx = baseStart + dragOffsetPx,
                                                            widths = widths,
                                                            spacing = latestTabSpacingPx,
                                                            ids = localPages.map { it.id },
                                                            fromIndex = from,
                                                            draggedWidth = w,
                                                        )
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
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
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
                                    softWrap = false,
                                )
                            }
                            }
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
