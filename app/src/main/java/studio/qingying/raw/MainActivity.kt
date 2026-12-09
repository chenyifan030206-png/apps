package studio.qingying.raw

import android.graphics.Color as AndroidColor
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel

private val amber = Color(0xFFE6AE65)
internal val editorPanelColor = Color(0xFF1B1B1D)
private val colors = darkColorScheme(primary = amber, onPrimary = Color(0xFF211707),
    background = Color(0xFF141415), surface = editorPanelColor, onSurface = Color(0xFFEDE9E3),
    secondaryContainer = Color(0xFF463626), onSecondaryContainer = Color(0xFFFFD9A4),
    onSurfaceVariant = Color(0xFFBFBDB9), outline = Color(0xFF666361))

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (BuildConfig.DEBUG || BuildConfig.BUILD_TYPE == "benchmark" || BuildConfig.PROFILEABLE_BUILD)
            intent.getStringExtra("qingyingPreviewRoute")?.let { name ->
                PreviewRoute.entries.find { it.name == name }?.let { PreviewRouteSelection.selected = it }
            }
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
    var cropEntry by remember { mutableStateOf<Pair<Proxy, Edits>?>(null) }
    var showRenderLab by remember { mutableStateOf(false) }
    var showBuildInfo by rememberSaveable { mutableStateOf(false) }
    var showExport by rememberSaveable { mutableStateOf(false) }
    var showWatermark by rememberSaveable { mutableStateOf(false) }
    var watermarkFromExport by rememberSaveable { mutableStateOf(false) }
    var rating by rememberSaveable { mutableStateOf(false) }
    var albums by rememberSaveable { mutableStateOf(false) }
    var editing by rememberSaveable { mutableStateOf(false) }
    var focused by rememberSaveable { mutableStateOf<String?>(null) }
    var history by remember { mutableStateOf(false) }
    var more by remember { mutableStateOf(false) }
    val frame = model.proxy
    var original by remember(frame) { mutableStateOf(false) }
    val inEditor = frame != null && !model.inLibrary
    val photo = model.currentPhoto
    val context = LocalContext.current
    fun openCropWorkspace() {
        if (frame == null || !inEditor || model.busy) return
        model.finishEdit()
        cropEntry = frame to model.edits
    }
    fun select(page: Int) {
        if (page == CROP_WORKSPACE_TOOL) {
            openCropWorkspace()
            return
        }
        focused = null
        editing = true
        model.selectTool(page)
    }
    BackHandler(inEditor && cropEntry == null) {
        when {
            focused != null -> focused = null
            editing -> { editing = false; model.finishEdit(); model.photoTool = null; model.preview(null); model.clearMaskInteraction() }
            else -> model.showLibrary()
        }
    }
    LaunchedEffect(model.status, inEditor) {
        if (inEditor && model.status.isNotBlank() && !model.busy && !model.autoAnalyzing)
            Toast.makeText(context, model.status, Toast.LENGTH_SHORT).show()
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, model) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                model.finishEdit()
                model.clearMaskInteraction()
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().then(
            if (cropEntry != null) Modifier.clearAndSetSemantics {} else Modifier
        )) {
            if (!inEditor) {
                PhotoLibrary(model, Modifier.weight(1f))
            } else {
                Row(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = model::showLibrary, contentPadding = PaddingValues(horizontal = 6.dp)) { Text("‹ 图库") }
                    Spacer(Modifier.weight(1f))
                    Box {
                        DropdownMenu(history, { history = false }) {
                            DropdownMenuItem(text = { Text("撤销") }, enabled = model.canUndo, onClick = { history = false; model.undo() })
                            DropdownMenuItem(text = { Text("重做") }, enabled = model.canRedo, onClick = { history = false; model.redo() })
                            DropdownMenuItem(text = { Text("版本") }, onClick = { history = false; select(7) })
                            DropdownMenuItem(text = { Text("重置编辑") }, onClick = {
                                history = false; model.update(Edits()); model.finishEdit()
                            })
                        }
                    }
                    TextButton(onClick = { original = !original }, contentPadding = PaddingValues(horizontal = 5.dp)) {
                        Text(if (original) "已编辑" else "原图")
                    }
                    IconButton(onClick = ::openCropWorkspace, enabled = !model.busy, modifier = Modifier.size(48.dp)
                        .semantics { contentDescription = "裁剪与旋转" }) {
                        val tint = LocalContentColor.current
                        Canvas(Modifier.size(22.dp)) {
                            val stroke = 2.dp.toPx()
                            drawLine(tint, Offset(size.width * .25f, 0f), Offset(size.width * .25f, size.height * .75f), stroke)
                            drawLine(tint, Offset(size.width * .25f, size.height * .75f), Offset(size.width, size.height * .75f), stroke)
                            drawLine(tint, Offset(0f, size.height * .25f), Offset(size.width * .75f, size.height * .25f), stroke)
                            drawLine(tint, Offset(size.width * .75f, size.height * .25f), Offset(size.width * .75f, size.height), stroke)
                        }
                    }
                    Button(onClick = { showExport = true }, enabled = !model.busy && !model.exporting,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp)) { Text("导出") }
                    Box {
                        TextButton(onClick = { more = true }, contentPadding = PaddingValues(horizontal = 6.dp)) { Text("⋯") }
                        DropdownMenu(more, { more = false }) {
                            DropdownMenuItem(text = { Text("裁剪与旋转") }, enabled = !model.busy, onClick = {
                                more = false; openCropWorkspace()
                            })
                            DropdownMenuItem(text = { Text("历史") }, onClick = { more = false; history = true })
                            if (photo != null) DropdownMenuItem(text = { Text("照片信息与评分") }, onClick = {
                                more = false; rating = true
                            })
                            DropdownMenuItem(text = { Text("水印预览") }, onClick = {
                                more = false
                                watermarkFromExport = false
                                showWatermark = true
                            })
                            if (renderLabEnabled) DropdownMenuItem(text = { Text("RenderLab") }, onClick = {
                                more = false
                                showRenderLab = true
                            })
                            DropdownMenuItem(text = { Text("构建信息") }, onClick = { more = false; showBuildInfo = true })
                            DropdownMenuItem(text = { Text("自动选项") }, onClick = { more = false; select(0) })
                            DropdownMenuItem(text = { Text("修复") }, onClick = { more = false; select(9) })
                            DropdownMenuItem(text = { Text("风格") }, onClick = { more = false; select(10) })
                        }
                    }
                }
                HorizontalDivider(color = colors.outline.copy(alpha = .35f))
                EditorWorkspace(frame, model, original, editing, focused, ::select, { focused = it }, {
                    if (focused != null) focused = null
                    else {
                        editing = false
                        model.finishEdit()
                        model.photoTool = null
                        model.preview(null)
                        model.clearMaskInteraction()
                    }
                }, { watermarkFromExport = false; showWatermark = true }, Modifier.weight(1f).fillMaxWidth(),
                    covered = cropEntry != null)
            }
            if (!inEditor && model.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (!inEditor && model.status.isNotEmpty()) Text(model.status, Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 3.dp),
                maxLines = 2, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
        if (model.exporting && cropEntry == null) {
            ExportProgress(model, Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 58.dp))
        }
        cropEntry?.takeIf { inEditor && it.first === frame }?.let { (source, committed) ->
            Box(Modifier.fillMaxSize().background(colors.background).pointerInput(Unit) {
                awaitPointerEventScope { while (true) awaitPointerEvent() }
            }) {
                CropWorkspace(source, committed, close = { cropEntry = null }) { next ->
                    if (next != committed) {
                        model.update(next)
                        model.finishEdit()
                        model.navigation.fit()
                    }
                    cropEntry = null
                }
            }
        }
    }
    if (showRenderLab && frame != null) RenderLab(frame, model.edits) { showRenderLab = false }
    if (showBuildInfo) AlertDialog(
        onDismissRequest = { showBuildInfo = false },
        title = { Text("构建信息") },
        text = {
            Text("${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})\n" +
                "${BuildConfig.BUILD_TYPE} · ${android.os.Build.SUPPORTED_ABIS.first()}\n${BuildConfig.SOURCE_SHA}")
        },
        confirmButton = { TextButton(onClick = { showBuildInfo = false }) { Text("关闭") } }
    )
    if (inEditor && rating && photo != null) RatingDialog(photo, { model.rate(photo.uri, it) }, { rating = false }, {
        rating = false; albums = true
    })
    if (inEditor && albums && photo != null) AlbumMembershipDialog(model, setOf(photo.uri)) { albums = false }

    if (inEditor && showWatermark) WatermarkWorkspace(model, frame, watermarkFromExport) {
        showWatermark = false
        if (watermarkFromExport && !model.busy) showExport = true
    }

    if (showExport) AlertDialog(
        onDismissRequest = { showExport = false },
        title = { Text("导出照片") },
        text = {
            Column {
                Text(when {
                    model.watermark.enabled && !model.watermark.template.overlay -> "输出尺寸包含水印边框与信息栏"
                    model.edits.crop != 0 || model.edits.geometry != Geometry() -> "按当前裁剪导出"
                    else -> "原始像素尺寸"
                })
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
                TextButton(onClick = {
                    showExport = false
                    watermarkFromExport = true
                    showWatermark = true
                }) { Text(if (model.watermark.enabled) model.watermark.template.title else "添加水印") }
                if (model.watermark.enabled) TextButton(onClick = {
                    model.applyWatermark(model.watermark.copy(enabled = false))
                }) { Text("关闭水印") }
                if (model.exportFormat == ExportFormat.JPEG) {
                    Text("质量 ${model.quality}%")
                    Slider(model.quality.toFloat(), { model.quality = it.toInt() }, valueRange = 60f..100f)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                showExport = false
                model.export(null, model.exportFormat)
            }) { Text("保存到相册") }
        },
        dismissButton = {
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
        }
    )
}

@Composable
private fun ExportProgress(model: EditorModel, modifier: Modifier) {
    Surface(modifier, shape = MaterialTheme.shapes.small, tonalElevation = 6.dp) {
        Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.widthIn(min = 140.dp, max = 245.dp)) {
                Text(model.exportMessage, style = MaterialTheme.typography.bodySmall)
                val percent = model.exportPercent
                if (percent < 0) LinearProgressIndicator(Modifier.fillMaxWidth())
                else LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.fillMaxWidth())
            }
            TextButton(onClick = model::cancelExport, enabled = model.exportCanCancel) { Text("取消导出") }
        }
    }
}
