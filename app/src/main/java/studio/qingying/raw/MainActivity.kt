package studio.qingying.raw

import android.graphics.Color as AndroidColor
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel

private val amber = Color(0xFFE6AE65)
private val panel = Color(0xFF1B1B1D)
private val colors = darkColorScheme(primary = amber, onPrimary = Color(0xFF211707),
    background = Color(0xFF141415), surface = panel, onSurface = Color(0xFFEDE9E3),
    secondaryContainer = Color(0xFF463626), onSecondaryContainer = Color(0xFFFFD9A4),
    onSurfaceVariant = Color(0xFFBFBDB9), outline = Color(0xFF666361))

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT), navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT))
        setContent {
            MaterialTheme(colorScheme = colors) {
                Surface(Modifier.fillMaxSize(), color = colors.background) {
                    Studio(viewModel())
                }
            }
        }
    }
}

@Composable
private fun Studio(model: EditorModel) {
    val jpegExport = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/jpeg")) { uri ->
        if (uri != null) model.export(uri, ExportFormat.JPEG)
    }
    val pngExport = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { uri ->
        if (uri != null) model.export(uri, ExportFormat.PNG)
    }
    val tiffExport = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/tiff")) { uri ->
        if (uri != null) model.export(uri, ExportFormat.TIFF)
    }
    var showExport by rememberSaveable { mutableStateOf(false) }
    var rating by rememberSaveable { mutableStateOf(false) }
    var albums by rememberSaveable { mutableStateOf(false) }
    var page by rememberSaveable { mutableIntStateOf(1) }
    var collapsed by rememberSaveable { mutableStateOf(false) }
    var panelFraction by rememberSaveable { mutableFloatStateOf(.44f) }
    var sideFraction by rememberSaveable { mutableFloatStateOf(.39f) }
    val frame = model.proxy
    var original by remember(frame) { mutableStateOf(false) }
    val density = LocalDensity.current
    val inEditor = frame != null && !model.inLibrary
    val photo = model.currentPhoto
    BackHandler(inEditor) { model.showLibrary() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, model) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) model.finishEdit()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        if (!inEditor) {
            PhotoLibrary(model, Modifier.weight(1f))
        } else {
            Row(Modifier.fillMaxWidth().padding(horizontal = 7.dp),
                verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = model::showLibrary, contentPadding = PaddingValues(horizontal = 7.dp)) { Text("‹ 图库") }
                Column(Modifier.weight(1f).padding(horizontal = 3.dp)) {
                    Text(model.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                    if (model.inputFormat.isNotBlank()) Text(model.inputFormat, maxLines = 1,
                        style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                }
                if (photo != null) TextButton(onClick = { rating = true }, contentPadding = PaddingValues(horizontal = 8.dp),
                    modifier = Modifier.semantics { contentDescription = "评分" }) {
                    Text(if (photo.rating == 0) "☆" else "${photo.rating}★")
                }
                TextButton(onClick = { original = !original }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                    Text(if (original) "已编辑" else "原图")
                }
                Button(onClick = { showExport = true }, enabled = !model.busy,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) { Text("导出") }
            }
            HorizontalDivider(color = colors.outline.copy(alpha = .35f))
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val wide = maxWidth >= 440.dp && maxWidth > maxHeight
                val maxWidthPx = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
                val maxHeightPx = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)
                fun select(index: Int) {
                    model.finishEdit()
                    model.preview(null)
                    model.photoTool = null
                    if (index != 8) model.overlayMask = null
                    page = index
                }
                if (wide) {
                    val width = (maxWidth * sideFraction).coerceIn(210.dp, (maxWidth * .56f).coerceAtLeast(210.dp))
                    Row(Modifier.fillMaxSize()) {
                        key(frame) { PhotoViewport(frame, model, original, Modifier.weight(1f).fillMaxHeight()) }
                        PanelHandle(true, collapsed, onClick = { collapsed = !collapsed }, onDrag = {
                            collapsed = false
                            sideFraction = (sideFraction - it / maxWidthPx).coerceIn(.30f, .56f)
                        })
                        if (!collapsed) Tools(model, page, ::select, Modifier.width(width).fillMaxHeight())
                    }
                } else {
                    val height = (maxHeight * panelFraction)
                        .coerceIn(165.dp, (maxHeight - 115.dp).coerceAtLeast(165.dp))
                    Column(Modifier.fillMaxSize()) {
                        key(frame) { PhotoViewport(frame, model, original, Modifier.weight(1f).fillMaxWidth()) }
                        PanelHandle(false, collapsed, onClick = { collapsed = !collapsed }, onDrag = {
                            collapsed = false
                            panelFraction = (panelFraction - it / maxHeightPx).coerceIn(.23f, .70f)
                        })
                        if (!collapsed) Tools(model, page, ::select, Modifier.fillMaxWidth().height(height))
                    }
                }
            }
        }
        if (model.busy || model.autoAnalyzing) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (model.status.isNotEmpty()) Text(model.status, Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 3.dp),
            maxLines = 2, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
    }
    if (inEditor && rating && photo != null) RatingDialog(photo, { model.rate(photo.uri, it) }, { rating = false }, {
        rating = false; albums = true
    })
    if (inEditor && albums && photo != null) AlbumMembershipDialog(model, setOf(photo.uri)) { albums = false }

    if (showExport) AlertDialog(
        onDismissRequest = { showExport = false },
        title = { Text("导出照片") },
        text = {
            Column {
                Text(if (model.edits.crop == 0 && model.edits.geometry == Geometry()) "原始像素尺寸" else "按当前裁剪导出")
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (format in ExportFormat.entries) {
                        FilterChip(model.exportFormat == format, { model.exportFormat = format },
                            label = { Text(format.title) })
                    }
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (space in ExportSpace.entries) FilterChip(model.exportSpace == space,
                        { model.exportSpace = space }, label = { Text(space.title) })
                }
                if (model.exportFormat == ExportFormat.JPEG) {
                    Text("质量 ${model.quality}%")
                    Slider(model.quality.toFloat(), { model.quality = it.toInt() }, valueRange = 60f..100f)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                showExport = false
                val format = model.exportFormat
                val name = model.title.substringBeforeLast('.') + "-清影." + format.extension
                when (format) {
                    ExportFormat.JPEG -> jpegExport.launch(name)
                    ExportFormat.PNG -> pngExport.launch(name)
                    ExportFormat.TIFF -> tiffExport.launch(name)
                }
            }) { Text("选择保存位置") }
        },
        dismissButton = { TextButton(onClick = { showExport = false }) { Text("取消") } }
    )
}

@Composable
private fun PanelHandle(wide: Boolean, collapsed: Boolean, onClick: () -> Unit, onDrag: (Float) -> Unit) {
    val size = if (wide) Modifier.width(25.dp).fillMaxHeight() else Modifier.height(27.dp).fillMaxWidth()
    val mark = if (wide) Modifier.width(4.dp).height(30.dp) else Modifier.width(36.dp).height(4.dp)
    Box(size.background(panel).semantics { contentDescription = if (collapsed) "展开工具" else "收起或拖动工具" }
        .draggable(rememberDraggableState { delta -> editorTrace("qy.panel_drag") { onDrag(delta) } }, if (wide) Orientation.Horizontal else Orientation.Vertical)
        .clickable(role = Role.Button, onClick = onClick), contentAlignment = Alignment.Center) {
        Box(mark.background(colors.outline, MaterialTheme.shapes.small))
    }
}

private val editorTools = listOf(1 to "光线", 2 to "颜色", 6 to "预设", 0 to "自动选项", 5 to "几何",
    8 to "蒙版", 9 to "修复", 3 to "效果", 4 to "细节", 10 to "风格", 7 to "版本")

@Composable
private fun EditorToolbar(model: EditorModel, page: Int, select: (Int) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilledTonalButton(enabled = !model.busy && !model.autoAnalyzing, onClick = { model.applyAuto() },
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)) { Text("自动") }
            val shortcuts = editorTools.take(3)
            val visible = if (shortcuts.any { it.first == page }) shortcuts else
                shortcuts.take(2) + editorTools.first { it.first == page }
            for ((index, label) in visible) FilterChip(page == index, { select(index) }, label = { Text(label) })
        }
        Box {
            TextButton(onClick = { menu = true }, contentPadding = PaddingValues(horizontal = 6.dp)) { Text("工具 ▾") }
            DropdownMenu(menu, { menu = false }, Modifier.heightIn(max = 350.dp)) {
                for ((index, label) in editorTools) DropdownMenuItem(text = { Text(label) },
                    onClick = { menu = false; select(index) },
                    trailingIcon = if (index == page) ({ Text("✓") }) else null)
            }
        }
    }
}

@Composable
private fun Tools(model: EditorModel, page: Int, select: (Int) -> Unit, modifier: Modifier) {
    val e = model.edits
    fun commit(edits: Edits) {
        model.update(edits)
        model.finishEdit()
    }
    Column(modifier.background(panel).padding(horizontal = 14.dp, vertical = 4.dp)) {
        EditorToolbar(model, page, select)
        HorizontalDivider(color = colors.outline.copy(alpha = .35f))
        key(page) {
          Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            when (page) {
                0 -> SmartPanel(model)
                6 -> PresetPanel(model)
                7 -> VersionPanel(model)
                8 -> LocalPanel(model,false)
                9 -> LocalPanel(model,true)
                10 -> StylePanel(model)
                1 -> {
                    var sub by rememberSaveable { mutableIntStateOf(0) }
                    Options(listOf("基础光线","曲线","高级影调"),sub){sub=it}
                    when(sub) {
                        0 -> {
                            EditSlider("曝光", e.ev, -5f..5f, !model.busy, " EV", { model.update(model.edits.copy(ev = it)) }, model::finishEdit)
                            EditSlider("对比度", e.contrast, -1f..1f, !model.busy, "", { model.update(model.edits.copy(contrast = it)) }, model::finishEdit)
                            EditSlider("阴影", e.shadows, -1f..1f, !model.busy, "", { model.update(model.edits.copy(shadows = it)) }, model::finishEdit)
                            EditSlider("高光", e.highlights, -1f..1f, !model.busy, "", { model.update(model.edits.copy(highlights = it)) }, model::finishEdit)
                            ControlList(model,listOf(Control.Whites,Control.Blacks))
                        }
                        1 -> CurvesPanel(model)
                        2 -> ControlList(model,listOf(Control.Compression,Control.ToneShadows,Control.ToneDarks,Control.ToneLights,Control.ToneHighlights))
                    }
                }
                2 -> {
                    var sub by rememberSaveable { mutableIntStateOf(0) }
                    Options(listOf("基础颜色","色彩混合","点颜色","色彩分级","黑白混合器"),sub){sub=it}
                    when(sub) {
                        0 -> {
                            EditSlider("色温", e.warmth, -1f..1f, !model.busy, "", { model.update(model.edits.copy(warmth = it)) }, model::finishEdit)
                            EditSlider("色调", e.tint, -1f..1f, !model.busy, "", { model.update(model.edits.copy(tint = it)) }, model::finishEdit)
                            val stats=rememberStats(model.proxy,Edits())
                            Row(Modifier.horizontalScroll(rememberScrollState())) {
                                TextButton(enabled=stats!=null,onClick={ if(stats!=null) {
                                    val auto=SmartAdjustEngine.propose(stats,SmartMode.Natural)
                                    commit(model.edits.copy(warmth=auto.warmth,tint=auto.tint))
                                } }) { Text("自动白平衡") }
                                TextButton(onClick={commit(model.edits.copy(warmth=0f,tint=0f))}) { Text("拍摄时白平衡") }
                                TextButton(onClick={model.selectPhotoTool(PhotoTool.WhiteBalance)}) { Text("白平衡取样") }
                            }
                            ControlList(model,listOf(Control.Vibrance,Control.Saturation))
                            model.proxy?.let { Text(if (it.camera.isBlank()) model.inputFormat else "${it.camera} · ISO ${it.iso.toInt()}",
                                Modifier.padding(vertical = 8.dp), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall) }
                        }
                        1 -> MixerPanel(model,false)
                        2 -> {
                            TextButton(onClick={model.selectPhotoTool(PhotoTool.PointColor)}) { Text("从照片取色") }
                            ControlList(model,listOf(Control.PointHue,Control.PointChroma,Control.PointLuma,Control.PointWidth,Control.PointSoft,Control.PointShift,Control.PointSat,Control.PointLight,Control.PointExclude))
                        }
                        3 -> GradePanel(model)
                        4 -> MixerPanel(model,true)
                    }
                }
                3 -> ControlList(model,listOf(Control.Texture,Control.Clarity,Control.Dehaze,Control.Vignette,Control.Midpoint,
                    Control.Roundness,Control.Feather,Control.VignetteProtect,Control.Grain,Control.GrainSize,Control.Roughness,Control.GrainColor,
                    Control.GrainShadow,Control.GrainMid,Control.GrainLight,Control.GrainSeed,Control.SoftLight,Control.Bloom,Control.Halation,Control.Fade,Control.SoftFocus))
                4 -> ControlList(model,listOf(Control.Sharpen,Control.Radius,Control.Detail,Control.SharpenMask,Control.EdgeProtection,
                    Control.Denoise,Control.NoiseDetail,Control.NoiseContrast,Control.ChromaNoise,Control.ChromaDetail,Control.ChromaSmooth))
                5 -> GeometryPanel(model)
            }
          }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = model::undo, enabled = model.canUndo && !model.busy,
                modifier = Modifier.weight(1f), contentPadding = PaddingValues(0.dp)) { Text("撤销") }
            TextButton(onClick = model::redo, enabled = model.canRedo && !model.busy,
                modifier = Modifier.weight(1f), contentPadding = PaddingValues(0.dp)) { Text("重做") }
            TextButton(onClick = { commit(Edits()) }, enabled = !model.busy && e != Edits(),
                modifier = Modifier.weight(1f), contentPadding = PaddingValues(0.dp)) { Text("重置") }
        }
    }
}

@Composable
internal fun EditSlider(label: String, current: Float, range: ClosedFloatingPointRange<Float>,
                       enabled: Boolean, unit: String, update: (Float) -> Unit, finish: () -> Unit, reset: Float = 0f) {
    var input by remember { mutableStateOf<String?>(null) }
    val formatted = remember(current) { current.decimals() }
    Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.width(87.dp), style = MaterialTheme.typography.bodyMedium)
        Slider(current, update, Modifier.weight(1f), enabled = enabled, valueRange = range, onValueChangeFinished = finish)
        TextButton(onClick = { input = formatted }, enabled = enabled,
            modifier = Modifier.width(91.dp)) { Text(formatted + unit, maxLines = 1) }
    }
    val text = input
    if (text != null) {
        val number = text.replace(',', '.').toFloatOrNull()?.takeIf { it.isFinite() && it in range }
        AlertDialog(onDismissRequest = { input = null }, title = { Text(label) },
            text = { OutlinedTextField(text, { input = it }, singleLine = true,
                supportingText = { Text("${range.start} ～ ${range.endInclusive}$unit") }) },
            confirmButton = {
                TextButton(enabled = number != null, onClick = {
                    if (number != null) { update(number); finish(); input = null }
                }) { Text("应用") }
            },
            dismissButton = {
                TextButton(onClick = { update(reset); finish(); input = null }) { Text("归位") }
                TextButton(onClick = { input = null }) { Text("取消") }
            })
    }
}
