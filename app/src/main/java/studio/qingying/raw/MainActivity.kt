package studio.qingying.raw

import android.app.ActivityManager
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val amber = Color(0xFFE6AE65)
private val canvas = Color(0xFF101010)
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
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) model.open(uri)
    }
    val jpegExport = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/jpeg")) { uri ->
        if (uri != null) model.export(uri, ExportFormat.JPEG)
    }
    val pngExport = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { uri ->
        if (uri != null) model.export(uri, ExportFormat.PNG)
    }
    val tiffExport = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/tiff")) { uri ->
        if (uri != null) model.export(uri, ExportFormat.TIFF)
    }
    var showExport by remember { mutableStateOf(false) }
    var original by remember(model.proxy) { mutableStateOf(false) }
    val frame = model.proxy
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("清影 Photo Studio", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                if (frame != null) Text(model.title, maxLines = 1, style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant)
            }
            TextButton(enabled = !model.busy, onClick = { open.launch(arrayOf("*/*")) }) { Text("打开") }
            if (frame != null) Button(enabled = !model.busy, onClick = { showExport = true }) { Text("导出") }
        }
        HorizontalDivider(color = colors.outline.copy(alpha = .35f))
        if (frame == null) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    if (model.busy) CircularProgressIndicator(Modifier.size(32.dp))
                    else {
                        Text("打开一张照片", style = MaterialTheme.typography.headlineSmall)
                        Spacer(Modifier.height(8.dp))
                        Text("支持常见照片与相机 RAW", color = colors.onSurfaceVariant)
                        Spacer(Modifier.height(24.dp))
                        Button(onClick = { open.launch(arrayOf("*/*")) }) { Text("选择照片") }
                    }
                }
            }
        } else {
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val wide = maxWidth > 650.dp && maxWidth > maxHeight
                val toolHeight = (maxHeight * .45f).coerceAtMost(310.dp)
                if (wide) Row(Modifier.fillMaxSize()) {
                    Photo(frame, if (original) Edits() else (model.previewOverride ?: model.edits), Modifier.weight(1f).fillMaxHeight())
                    Tools(model, original, { original = !original }, Modifier.width(345.dp).fillMaxHeight())
                } else Column(Modifier.fillMaxSize()) {
                    Photo(frame, if (original) Edits() else (model.previewOverride ?: model.edits), Modifier.weight(1f).fillMaxWidth())
                    Tools(model, original, { original = !original }, Modifier.fillMaxWidth().height(toolHeight))
                }
            }
        }
        if (model.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (model.status.isNotEmpty()) Text(model.status,
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
    }
    if (showExport) AlertDialog(
        onDismissRequest = { showExport = false },
        title = { Text("导出照片") },
        text = {
            Column {
                Text(if (model.edits.crop == 0) "原始像素尺寸 · sRGB" else "按当前裁剪导出 · sRGB")
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (format in ExportFormat.entries) {
                        FilterChip(model.exportFormat == format, { model.exportFormat = format },
                            label = { Text(format.title) })
                    }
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
private fun Photo(frame: Proxy, edits: Edits, modifier: Modifier) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val supportsGl = remember(context) {
        context.getSystemService(ActivityManager::class.java).deviceConfigurationInfo.reqGlEsVersion >= 0x30000
    }
    var fallback by remember { mutableStateOf(!supportsGl) }
    Box(modifier.background(canvas)) {
        if (!fallback && edits.pro == Pros()) {
            var surface by remember { mutableStateOf<GpuPreview?>(null) }
            AndroidView(factory = {
                GpuPreview(it) { fallback = true }.also { view ->
                    surface = view
                }
            }, update = { it.submit(frame, edits) }, modifier = Modifier.fillMaxSize())
            DisposableEffect(surface, lifecycle) {
                val view = surface
                val observer = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_RESUME) view?.onResume()
                    if (event == Lifecycle.Event.ON_PAUSE) view?.onPause()
                }
                lifecycle.addObserver(observer)
                onDispose { lifecycle.removeObserver(observer); view?.onPause() }
            }
        } else {
            val bitmap by produceState<Bitmap?>(null, frame, edits) {
                value = withContext(Dispatchers.Default) {
                    if (edits.pro != Pros()) edits.professionalPreview(frame) else {
                        val rendered = edits.cpuPreview(frame)
                        val (w,h) = cropSize(frame.width,frame.height,edits.crop)
                        Bitmap.createBitmap(rendered, (frame.width-w)/2,(frame.height-h)/2,w,h)
                    }
                }
            }
            bitmap?.let { Image(it.asImageBitmap(), "照片预览", Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Tools(model: EditorModel, original: Boolean, compare: () -> Unit, modifier: Modifier) {
    var page by remember { mutableIntStateOf(0) }
    val e = model.edits
    fun commit(edits: Edits) {
        model.update(edits)
        model.finishEdit()
    }
    Column(modifier.background(panel).padding(horizontal = 14.dp, vertical = 4.dp)) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
            listOf(0 to "自动",6 to "预设",1 to "光线",2 to "颜色",3 to "效果",4 to "细节",5 to "裁剪",7 to "版本").forEach { (index,label) ->
                FilterChip(page == index, { model.finishEdit(); model.preview(null); page = index }, label = { Text(label) })
                Spacer(Modifier.width(6.dp))
            }
            Spacer(Modifier.width(8.dp))
            TextButton(enabled = !model.busy, onClick = compare) { Text(if (original) "显示编辑" else "原图") }
        }
        HorizontalDivider(color = colors.outline.copy(alpha = .35f))
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            when (page) {
                0 -> SmartPanel(model)
                6 -> PresetPanel(model)
                7 -> VersionPanel(model)
                1 -> {
                    var sub by remember { mutableIntStateOf(0) }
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
                    var sub by remember { mutableIntStateOf(0) }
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
                            }
                            ControlList(model,listOf(Control.Vibrance,Control.Saturation))
                            model.proxy?.let { Text(if (it.camera.isBlank()) model.inputFormat else "${it.camera} · ISO ${it.iso.toInt()}",
                                Modifier.padding(vertical = 8.dp), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall) }
                        }
                        1 -> MixerPanel(model,false)
                        2 -> ControlList(model,listOf(Control.PointHue,Control.PointChroma,Control.PointLuma,Control.PointWidth,Control.PointSoft,Control.PointShift,Control.PointSat,Control.PointLight,Control.PointExclude))
                        3 -> GradePanel(model)
                        4 -> MixerPanel(model,true)
                    }
                }
                3 -> ControlList(model,listOf(Control.Texture,Control.Clarity,Control.Dehaze,Control.Vignette,Control.Midpoint,
                    Control.Roundness,Control.Feather,Control.VignetteProtect,Control.Grain,Control.GrainSize,Control.Roughness,Control.GrainColor,
                    Control.GrainShadow,Control.GrainMid,Control.GrainLight,Control.GrainSeed,Control.SoftLight,Control.Bloom,Control.Halation,Control.Fade,Control.SoftFocus))
                4 -> ControlList(model,listOf(Control.Sharpen,Control.Radius,Control.Detail,Control.SharpenMask,Control.EdgeProtection,
                    Control.Denoise,Control.NoiseDetail,Control.NoiseContrast,Control.ChromaNoise,Control.ChromaDetail,Control.ChromaSmooth))
                5 -> Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("原始", "1:1", "4:5", "16:9").forEachIndexed { index, name ->
                        FilterChip(e.crop == index, { commit(e.copy(crop = index)) },
                            label = { Text(name) }, enabled = !model.busy)
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = model::undo, enabled = model.canUndo && !model.busy) { Text("撤销") }
            TextButton(onClick = model::redo, enabled = model.canRedo && !model.busy) { Text("重做") }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { commit(Edits()) }, enabled = !model.busy && e != Edits()) { Text("重置") }
        }
    }
}

@Composable
internal fun EditSlider(label: String, current: Float, range: ClosedFloatingPointRange<Float>,
                       enabled: Boolean, unit: String, update: (Float) -> Unit, finish: () -> Unit, reset: Float = 0f) {
    var input by remember { mutableStateOf<String?>(null) }
    Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.width(87.dp), style = MaterialTheme.typography.bodyMedium)
        Slider(current, update, Modifier.weight(1f), enabled = enabled, valueRange = range, onValueChangeFinished = finish)
        TextButton(onClick = { input = current.decimals() }, enabled = enabled,
            modifier = Modifier.width(91.dp)) { Text(current.decimals() + unit, maxLines = 1) }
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
