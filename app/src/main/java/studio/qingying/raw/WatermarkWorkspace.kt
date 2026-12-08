package studio.qingying.raw

import android.graphics.Bitmap
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.platform.LocalView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
internal fun WatermarkWorkspace(model: EditorModel, frame: Proxy, fromExport: Boolean, close: () -> Unit) {
    var draft by remember(frame) { mutableStateOf(model.watermark.copy(enabled = true)) }
    val metadata by produceState(ShotMetadata(), frame) { value = model.watermarkMetadata() }
    val edits = model.edits
    val image by produceState<Bitmap?>(null, frame, edits) {
        value = withContext(Dispatchers.Default) { edits.professionalPreview(frame.reduced(760)) }
    }
    val logo by produceState<Bitmap?>(null, draft.logo) {
        value = withContext(Dispatchers.IO) { readLogo(draft.logo) }
    }
    var showComposition by remember(frame) { mutableStateOf(true) }
    val artwork by produceState<WatermarkLayer?>(null, image, draft, metadata, logo) {
        val source = image ?: return@produceState
        value = withContext(Dispatchers.Default) {
            WatermarkLayout.build(draft, metadata, source.width, source.height, logo)
        }
    }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val openLogo = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            try { draft = draft.copy(logo = model.importWatermarkLogo(uri)) }
            catch (error: CancellationException) { throw error }
            catch (error: Exception) { Toast.makeText(context, error.localizedMessage ?: "图形不可读取", Toast.LENGTH_SHORT).show() }
        }
    }
    var replaceExisting by remember { mutableStateOf(false) }
    var chooseBatch by remember { mutableStateOf(false) }
    var selection by remember { mutableStateOf(setOf<String>()) }
    val chooseFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { directory ->
        if (directory != null) {
            model.applyWatermark(draft)
            model.exportWatermarkedBatch(selection.toList(), directory, replaceExisting)
            close()
        }
    }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect {
            window?.setLayout(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT)
        }
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = close) { Text("关闭") }
                    Text("水印预览", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = { chooseBatch = true }) { Text("批量导出") }
                    Button(onClick = { model.applyWatermark(draft); close() }, modifier = Modifier.padding(end = 4.dp)) { Text("应用") }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    FilterChip(showComposition, { showComposition = !showComposition }, label = { Text("成品预览") })
                }
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val wide = maxWidth > maxHeight && maxWidth >= 600.dp
                    if (wide) {
                        Row(Modifier.fillMaxSize()) {
                            WatermarkPreview(image, artwork.takeIf { showComposition }, draft, { draft = it }, Modifier.weight(1f).fillMaxHeight())
                            WatermarkControls(draft, metadata, fromExport, model.exportFormat, { draft = it },
                                { openLogo.launch(arrayOf("image/png")) }, Modifier.width(342.dp).fillMaxHeight())
                        }
                    } else {
                        Column(Modifier.fillMaxSize()) {
                            WatermarkPreview(image, artwork.takeIf { showComposition }, draft, { draft = it }, Modifier.weight(1f).fillMaxWidth())
                            WatermarkControls(draft, metadata, fromExport, model.exportFormat, { draft = it },
                                { openLogo.launch(arrayOf("image/png")) }, Modifier.weight(1.15f).fillMaxWidth())
                        }
                    }
                }
            }
        }
    }
    if (chooseBatch) AlertDialog(
        onDismissRequest = { chooseBatch = false },
        title = { Text("选择批量导出的照片") },
        text = {
            Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState())) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(replaceExisting, { replaceExisting = it })
                    Text("覆盖照片已有水印配置")
                }
                val photos = model.catalog.photos
                if (photos.isEmpty()) Text("请先将照片加入图库")
                for (photo in photos) {
                    val picked = photo.uri in selection
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(picked, { selection = if (it) selection + photo.uri else selection - photo.uri })
                        Text(photo.name)
                    }
                }
                if (photos.isNotEmpty()) Text("以 ${model.exportFormat.title} 导出，每张读取自己的拍摄信息。",
                    style = MaterialTheme.typography.bodySmall)
            }
        },
        dismissButton = { TextButton(onClick = { chooseBatch = false }) { Text("取消") } },
        confirmButton = {
            TextButton(enabled = selection.isNotEmpty(), onClick = {
                chooseBatch = false
                chooseFolder.launch(null)
            }) { Text("选择目标文件夹") }
        }
    )
}

@Composable
private fun WatermarkPreview(bitmap: Bitmap?, layer: WatermarkLayer?, draft: WatermarkSpec, change: (WatermarkSpec) -> Unit, modifier: Modifier) {
    val current by rememberUpdatedState(draft)
    val apply by rememberUpdatedState(change)
    BoxWithConstraints(modifier.background(Color(0xff101011)), contentAlignment = Alignment.Center) {
        if (bitmap == null) {
            CircularProgressIndicator()
            return@BoxWithConstraints
        }
        val short = minOf(bitmap.width, bitmap.height)
        val border = ((layer?.border ?: 0f) * short).roundToInt()
        val footer = ((layer?.footer ?: 0f) * short).roundToInt()
        val widthPx = bitmap.width + 2 * border
        val heightPx = bitmap.height + 2 * border + footer
        val aspect = widthPx.toFloat() / heightPx
        val width = minOf(maxWidth, maxHeight * aspect)
        val height = width / aspect
        val canDrag = draft.template.overlay && layer != null
        Box(Modifier.size(width, height)
            .background(layer?.let { Color(it.background) } ?: Color.Transparent)
            .then(if (canDrag) Modifier.pointerInput(Unit) {
                var x = 0f
                var y = 0f
                detectDragGestures(
                    onDragStart = { x = current.offsetX; y = current.offsetY },
                    onDragEnd = {
                        fun snap(v: Float) = if (abs(v) < .025f) 0f else v
                        apply(current.copy(offsetX = snap(x), offsetY = snap(y)))
                    }
                ) { event, delta ->
                    event.consume()
                    x = (x + delta.x / size.width).coerceIn(-1f, 1f)
                    y = (y + delta.y / size.height).coerceIn(-1f, 1f)
                    apply(current.copy(offsetX = x, offsetY = y))
                }
            } else Modifier)) {
            Image(remember(bitmap) { bitmap.asImageBitmap() }, "水印照片预览",
                Modifier.offset(width * border / widthPx, height * border / heightPx)
                    .size(width * bitmap.width / widthPx, height * bitmap.height / heightPx),
                contentScale = ContentScale.FillBounds)
            if (layer != null) {
                Image(remember(layer) { layer.stamp.asImageBitmap() }, null,
                    Modifier.offset(width * layer.left, height * layer.top)
                        .size(width * layer.width, height * layer.height), contentScale = ContentScale.FillBounds)
            }
        }
    }
}

@Composable
private fun WatermarkControls(draft: WatermarkSpec, metadata: ShotMetadata, fromExport: Boolean, format: ExportFormat,
                              change: (WatermarkSpec) -> Unit, openLogo: () -> Unit, modifier: Modifier) {
    Column(modifier.verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (template in WatermarkTemplate.entries) {
                FilterChip(draft.template == template, {
                    if (draft.template != template)
                        change(draft.copy(template = template, opacity = if (template.overlay) .75f else 1f))
                }, label = { Text(template.title) })
            }
        }
        Text(if (draft.template.overlay) "拖动水印可调整位置" else "导出尺寸包含边框和信息栏",
            style = MaterialTheme.typography.bodySmall)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for ((index, label) in listOf("相机", "镜头", "拍摄参数", "日期").withIndex()) {
                val bit = 1 shl index
                FilterChip(draft.fields and bit != 0, { change(draft.copy(fields = draft.fields xor bit)) }, label = { Text(label) })
            }
        }
        OutlinedTextField(draft.signature, { change(draft.copy(signature = it.take(240))) }, Modifier.fillMaxWidth(),
            label = { Text("署名 / 自定义文字") }, maxLines = 2)
        OutlinedTextField(draft.cameraOverride, { change(draft.copy(cameraOverride = it.take(120))) }, Modifier.fillMaxWidth(),
            label = { Text("相机名称覆盖") }, placeholder = { Text(metadata.camera) }, singleLine = true)
        OutlinedTextField(draft.settingsOverride, { change(draft.copy(settingsOverride = it.take(160))) }, Modifier.fillMaxWidth(),
            label = { Text("拍摄参数覆盖") }, placeholder = { Text(metadata.settings) }, singleLine = true)
        if (draft.template.overlay) {
            val names = listOf("左上", "上中", "右上", "左中", "中心", "右中", "左下", "下中", "右下")
            for (row in 0..2) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (column in 0..2) {
                    val index = row * 3 + column
                    FilterChip(draft.anchor == index, { change(draft.copy(anchor = index, offsetX = 0f, offsetY = 0f)) },
                        modifier = Modifier.weight(1f), label = { Text(names[index]) })
                }
            }
            WatermarkSlider("旋转", draft.rotation, -45f..45f, "${draft.rotation.roundToInt()}°") { change(draft.copy(rotation = it)) }
        }
        if (draft.template.framed) WatermarkSlider("边框", draft.border, 0f..2f, "${(draft.border * 100).roundToInt()}%") { change(draft.copy(border = it)) }
        WatermarkSlider("文字大小", draft.size, .6f..1.8f, "${(draft.size * 100).roundToInt()}%") { change(draft.copy(size = it)) }
        WatermarkSlider("水印不透明度", draft.opacity, 0f..1f, "${(draft.opacity * 100).roundToInt()}%") { change(draft.copy(opacity = it)) }
        Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = openLogo) { Text("导入透明 PNG") }
            if (draft.logo.isNotBlank()) TextButton(onClick = { change(draft.copy(logo = "")) }) { Text("移除图形") }
            if (!draft.template.overlay) FilterChip(draft.accent, { change(draft.copy(accent = !draft.accent)) },
                label = { Text("装饰标记") })
        }
        if (draft.logo.isNotBlank()) WatermarkSlider("图形大小", draft.logoScale, .5f..2f,
            "${(draft.logoScale*100).roundToInt()}%") { change(draft.copy(logoScale = it)) }
        if (format != ExportFormat.TIFF) FilterChip(draft.keepExif, { change(draft.copy(keepExif = !draft.keepExif)) },
            label = { Text("保留拍摄信息") })
        if (fromExport) Text("以当前所选格式和色彩空间导出 SDR 图像。", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun WatermarkSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, display: String,
                            change: (Float) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodySmall)
        Text(display, style = MaterialTheme.typography.bodySmall)
    }
    Slider(value, change, valueRange = range, modifier = Modifier.semantics { contentDescription = label })
}
