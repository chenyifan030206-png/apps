package studio.qingying.raw

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs

internal data class ParameterSelection(val current: String?, val open: (String) -> Unit, val cancel: () -> Unit)
internal val LocalParameterSelection = staticCompositionLocalOf<ParameterSelection?> { null }
private val categories = listOf(1 to "光线", 2 to "色彩", 3 to "效果", 4 to "细节", 5 to "光学")
private val additional = listOf(0 to "自动选项", 6 to "预设", 7 to "版本", 8 to "蒙版", 9 to "修复",
    10 to "风格", 11 to "曲线", 12 to "高级影调")
private val lightParameters = listOf("曝光", "对比度", "高光", "阴影", Control.Whites.title, Control.Blacks.title)

internal const val CROP_WORKSPACE_TOOL = -1

@Composable
internal fun EditorWorkspace(
    frame: Proxy, model: EditorModel, original: Boolean, editing: Boolean, focused: String?,
    select: (Int) -> Unit, focus: (String?) -> Unit, close: () -> Unit, watermark: () -> Unit, modifier: Modifier,
    covered: Boolean
) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var anchor by rememberSaveable { mutableIntStateOf(1) }
    var hidden by rememberSaveable { mutableStateOf(false) }
    var live by remember { mutableStateOf<Float?>(null) }
    var animation by remember { mutableStateOf<Job?>(null) }
    val hasLiveExtent by remember { derivedStateOf { live != null } }
    BoxWithConstraints(modifier.clipToBounds()) {
        val wide = maxWidth >= 440.dp && maxWidth > maxHeight
        val w = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val h = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        fun px(value: Int) = with(density) { value.dp.toPx() }
        val maxPortrait = (h - px(95)).coerceAtLeast(px(76))
        val maxSide = minOf(px(420), w * .57f).coerceAtLeast(px(56))
        val anchors = if (wide) listOf(px(56), minOf(px(320), maxSide), maxSide)
            else listOf(px(72).coerceAtMost(maxPortrait),
                maxOf(h * .42f, px(238)).coerceAtMost(maxPortrait),
                maxOf(h * .62f, minOf(px(314), maxPortrait)).coerceAtMost(maxPortrait))
        val settled = when {
            hidden -> 0f
            wide && !editing -> px(104).coerceAtMost(maxSide)
            !editing -> px(56).coerceAtMost(h)
            focused != null && !wide -> px(142).coerceAtMost(maxPortrait)
            else -> anchors[anchor]
        }
        val panelCap = if (wide) maxSide else maxPortrait
        fun extent() = if (editing && focused == null && !hidden) live ?: settled else settled

        DisposableEffect(wide) {
            onDispose {
                animation?.cancel()
                live = null
                model.panelDragging = false
            }
        }
        LaunchedEffect(editing, focused, hidden) {
            animation?.cancel()
            live = null
            model.panelDragging = false
        }

        key(frame) {
            PhotoViewport(frame, model, original, Modifier.fillMaxSize(), displayRegion = { size ->
                val taken = extent()
                CanvasRegion(0f, 0f,
                    (size.width - if (wide) taken else 0f).coerceAtLeast(1f),
                    (size.height - if (wide) 0f else taken).coerceAtLeast(1f))
            }, covered = covered, onCanvasTap = {
                if (!editing) hidden = !hidden
            })
        }

        if (!hidden) {
            val measured = if (editing && focused == null && (model.panelDragging || hasLiveExtent)) anchors.last() else settled
            val panelSize = with(density) { measured.toDp() }
            val panelLayout = if (wide) Modifier.align(Alignment.TopEnd).fillMaxHeight().width(panelSize)
                else Modifier.align(Alignment.BottomStart).fillMaxWidth().height(panelSize)
            Surface(panelLayout.graphicsLayer {
                if (wide) translationX = measured - extent() else translationY = measured - extent()
            }, color = editorPanelColor) {
                val handle: @Composable () -> Unit = {
                    if (editing && focused == null) {
                        val sizing = if (wide) Modifier.width(24.dp).fillMaxHeight() else Modifier.height(24.dp).fillMaxWidth()
                        Box(sizing.semantics { contentDescription = "拖动工具面板" }.draggable(
                            orientation = if (wide) Orientation.Horizontal else Orientation.Vertical,
                            state = rememberDraggableState { change ->
                                editorTrace("qy.panel_drag") {
                                    val minimum = anchors.first()
                                    live = ((live ?: settled) - change).coerceIn(minimum, panelCap)
                                }
                            },
                            onDragStarted = {
                                animation?.cancel()
                                live = live ?: settled
                                model.panelDragging = true
                            },
                            onDragStopped = { velocity ->
                                val start = live ?: settled
                                val target = (start - velocity * .10f).coerceIn(anchors.first(), anchors.last())
                                anchor = anchors.indices.minBy { abs(anchors[it] - target) }
                                model.panelDragging = false
                                val end = anchors[anchor]
                                val animate = android.provider.Settings.Global.getFloat(context.contentResolver,
                                    android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) != 0f
                                if (!animate) live = null
                                else animation = scope.launch {
                                    Animatable(start).animateTo(end, tween(205)) { live = value }
                                    live = null
                                }
                            }
                        ).clickable { anchor = if (anchor == 0) 1 else 0 },
                            contentAlignment = Alignment.Center) {
                            val mark = if (wide) Modifier.width(3.dp).height(30.dp) else Modifier.width(33.dp).height(3.dp)
                            Box(mark.background(MaterialTheme.colorScheme.outline, MaterialTheme.shapes.small))
                        }
                    }
                }
                if (wide) Row {
                    handle()
                    WorkspaceTools(model, editing, focused, select, focus, close, watermark, true, Modifier.weight(1f))
                } else Column {
                    handle()
                    WorkspaceTools(model, editing, focused, select, focus, close, watermark, false, Modifier.weight(1f))
                }
            }
        }
        if (hidden) TextButton(onClick = { hidden = false }, modifier = Modifier.align(Alignment.BottomCenter)) {
            Text("显示工具")
        }
        if (model.busy || model.autoAnalyzing) LinearProgressIndicator(Modifier.align(Alignment.TopCenter).fillMaxWidth())
    }
}

@Composable
private fun WorkspaceTools(model: EditorModel, editing: Boolean, focused: String?,
                           select: (Int) -> Unit, focus: (String?) -> Unit, close: () -> Unit,
                           watermark: () -> Unit, wide: Boolean, modifier: Modifier) {
    var more by remember { mutableStateOf(false) }
    val page = model.recentTool
    val scroll = key(page) { rememberScrollState() }

    @Composable fun extras() {
        Box {
            TextButton(onClick = { more = true }, contentPadding = PaddingValues(horizontal = 7.dp)) { Text("更多") }
            DropdownMenu(more, { more = false }) {
                for ((index, title) in additional) DropdownMenuItem(text = { Text(title) },
                    onClick = { more = false; select(index) })
            }
        }
    }

    if (!editing) {
        if (wide) Column(modifier.verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
            TextButton(enabled = !model.busy && !model.autoAnalyzing, onClick = { model.applyAuto() }) { Text("自动") }
            TextButton(onClick = { select(6) }) { Text("预设") }
            TextButton(onClick = { select(CROP_WORKSPACE_TOOL) }) { Text("裁剪") }
            TextButton(onClick = { select(page) }) { Text("编辑") }
            TextButton(onClick = { select(8) }) { Text("蒙版") }
            TextButton(onClick = watermark) { Text("水印") }
            extras()
        } else Row(modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(enabled = !model.busy && !model.autoAnalyzing, onClick = { model.applyAuto() },
                contentPadding = PaddingValues(horizontal = 8.dp)) { Text("自动") }
            TextButton(onClick = { select(6) }, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("预设") }
            TextButton(onClick = { select(CROP_WORKSPACE_TOOL) }, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("裁剪") }
            TextButton(onClick = { select(page) }, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("编辑") }
            TextButton(onClick = { select(8) }, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("蒙版") }
            TextButton(onClick = watermark, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("水印") }
            extras()
        }
        return
    }

    Column(modifier.fillMaxSize().padding(horizontal = 8.dp)) {
        Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = close, contentPadding = PaddingValues(horizontal = 6.dp)) {
                Text(if (focused == null) "返回" else "返回参数")
            }
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                if (focused == null) {
                    for ((index, title) in categories) FilterChip(page == index, { select(index) }, { Text(title) })
                    additional.find { it.first == page }?.let { (_, name) -> Text(name, Modifier.padding(horizontal = 5.dp)) }
                } else if (page == 1) {
                    for (label in lightParameters) FilterChip(focused == label, { focus(label) }, { Text(label) })
                } else Text(focused, Modifier.padding(horizontal = 6.dp))
            }
            if (focused == null) extras()
        }
        HorizontalDivider()
        val content = if (focused == null) Modifier.fillMaxWidth().weight(1f).verticalScroll(scroll)
            else Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())
        CompositionLocalProvider(LocalParameterSelection provides ParameterSelection(focused, { focus(it) }, model::cancelEdit)) {
            Column(content.padding(horizontal = 5.dp)) { ToolContent(model, page) }
        }
    }
}
