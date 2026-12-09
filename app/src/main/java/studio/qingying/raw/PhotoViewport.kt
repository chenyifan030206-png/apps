package studio.qingying.raw

import android.app.ActivityManager
import android.graphics.Bitmap
import android.os.CancellationSignal
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

internal val photoBackground = Color(0xFF101010)
private const val compatiblePreviewEdge = 1024

private data class PreviewRequest(val edits: Edits, val interactive: Boolean) {
    fun accepts(other: PreviewRequest): Boolean = this == other ||
        (interactive && other.interactive &&
            edits.crop == other.edits.crop && edits.geometry == other.edits.geometry)
}

@Composable
private fun rememberCpuPreview(frame: Proxy, request: PreviewRequest?): State<Bitmap?> {
    val latest = rememberUpdatedState(request)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    return produceState<Bitmap?>(null, frame, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val edge = minOf(compatiblePreviewEdge, maxOf(frame.width, frame.height))
            var active: Pair<PreviewRequest, CancellationSignal>? = null
            var source = 0L
            try {
                snapshotFlow { latest.value }.onEach { next ->
                    active?.let { (running, signal) ->
                        if (next == null || !next.accepts(running)) signal.cancel()
                    }
                }.conflate().collect { requested ->
                    if (requested == null) return@collect
                    val signal = CancellationSignal()
                    active = requested to signal
                    editorTrace("qy.render_enqueue") { editorCounter("qy.preview_interactive", if (requested.interactive) 1 else 0) }
                    val bitmap = try {
                        coroutineScope {
                            val job = async(Dispatchers.Default) {
                                editorCounter("qy.preview_source_width", frame.width.toLong())
                                editorCounter("qy.preview_source_height", frame.height.toLong())
                                if (source == 0L) source = editorTrace("qy.preview_source_copy") {
                                    NativeRaw.createPreviewSource(frame.rgb, frame.alpha, frame.width, frame.height, frame.sceneReferred)
                                }
                                editorTrace("qy.render_start") { requested.edits.renderPreview(frame, -1, signal, edge, source) }
                            }
                            try {
                                job.await()
                            } finally {
                                signal.cancel()
                            }
                        }
                    } finally {
                        active = null
                    } ?: return@collect
                    // Keep motion visible while dragging and discard results for an outdated view.
                    if (latest.value?.accepts(requested) == true) editorTrace("qy.preview_publish") { value = bitmap } else bitmap.recycle()
                }
            } finally {
                if (source != 0L) NativeRaw.closePreviewSource(source)
            }
        }
    }
}

internal class PhotoNavigation {
    var actualPixels by mutableStateOf(false)
    var zoom by mutableFloatStateOf(1f)
    var pan by mutableStateOf(Offset.Zero)

    fun fit() {
        actualPixels = false
        zoom = 1f
        pan = Offset.Zero
    }
}

@Composable
internal fun PhotoViewport(frame: Proxy, model: EditorModel, original: Boolean, modifier: Modifier,
                           displayRegion: (IntSize) -> CanvasRegion, covered: Boolean, onCanvasTap: () -> Unit) {
    val edits = model.previewOverride ?: model.edits
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val supportsGl = remember(context) {
        context.getSystemService(ActivityManager::class.java).deviceConfigurationInfo.reqGlEsVersion >= 0x30000
    }
    var fallback by remember { mutableStateOf(!supportsGl) }
    var holding by remember(frame) { mutableStateOf(false) }
    val navigation = model.navigation
    val currentRegion by rememberUpdatedState(displayRegion)
    val canvasTap by rememberUpdatedState(onCanvasTap)
    val gestures = rememberCoroutineScope()
    var surfaceSize by remember { mutableStateOf(IntSize(1, 1)) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_PAUSE) holding = false }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val before = original || holding
    val coverageLayer = edits.masks.find { it.id == model.overlayMask && it.shapes.none { shape -> shape.type.repair } }
        ?.copy(opacity = 1f, controls = emptyMap(), visible = true)
    val coverageEdits = coverageLayer?.let { layer ->
        val samplesColor = layer.shapes.any { it.type == ShapeType.Luminance || it.type == ShapeType.Color }
        if (samplesColor) edits.copy(pro = Pros(), masks = listOf(layer))
        else Edits(crop = edits.crop, geometry = edits.geometry, masks = listOf(layer))
    }
    val coverage by produceState<Bitmap?>(null, frame, coverageEdits) {
        value = null
        val snapshot = coverageEdits ?: return@produceState
        val small = frame.reduced(640)
        value = tileWork { snapshot.renderMaskOverlay(small, 0, it, 640) }
    }
    val showCoverage = !before && model.effectiveOverlayMask() == coverageLayer?.id && coverageLayer != null
    var detailOnGpu by remember { mutableStateOf(false) }
    val displayOnGpu = !fallback && edits.canUseGpuPreview(detailOnGpu)
    var lastGpuEdits by remember(frame) { mutableStateOf(Edits(crop = edits.crop)) }
    SideEffect { if (displayOnGpu) lastGpuEdits = edits }
    val bitmap by rememberCpuPreview(frame, if (displayOnGpu) null else PreviewRequest(edits, model.dragPreview))
    val neutral by produceState<Bitmap?>(null, frame, displayOnGpu, edits.crop, edits.geometry) {
        if (displayOnGpu) value = null
        else value = withContext(Dispatchers.Default) {
            Edits(crop = edits.crop, geometry = edits.geometry).renderPreview(frame, -1, null, compatiblePreviewEdge)
        }
    }
    val tool = model.photoTool.takeUnless { original || model.busy || model.panelDragging }
    val canNavigate by rememberUpdatedState(model.canNavigatePhotos && !original)
    val bounds = remember(frame, edits.geometry, edits.crop) {
        val crop = edits.geometry.nativeCrop(frame.width, frame.height, edits.crop)
        edits.geometry.outputBounds(crop).let { it[2] to it[3] }
    }
    Box(modifier.background(photoBackground).clipToBounds().onSizeChanged { surfaceSize = it }) {
        if (!fallback) {
            var surface by remember { mutableStateOf<GpuPreview?>(null) }
            AndroidView(factory = {
                GpuPreview(it, { detailOnGpu = it }) { fallback = true }.also { view -> surface = view }
            }, update = {
                val window = currentRegion(surfaceSize)
                if (!covered && (displayOnGpu || (if (before) neutral == null else bitmap == null))) editorTrace("qy.viewport_update") {
                    it.submit(frame, if (displayOnGpu && before) Edits(crop = edits.crop, geometry = edits.geometry)
                    else if (displayOnGpu) edits else lastGpuEdits, navigation.zoom, navigation.pan.x, navigation.pan.y, window)
                }
            }, modifier = Modifier.fillMaxSize())
            DisposableEffect(surface, lifecycle) {
                val view = surface
                val observer = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_RESUME) view?.onResume()
                    if (event == Lifecycle.Event.ON_PAUSE) view?.onPause()
                }
                lifecycle.addObserver(observer)
                onDispose { lifecycle.removeObserver(observer); view?.onPause() }
            }
        }
        if (!displayOnGpu) {
            val visible = if (before) neutral ?: bitmap else bitmap
            val image = remember(visible) { visible?.asImageBitmap() }
            if (image != null) Canvas(Modifier.fillMaxSize().semantics {
                contentDescription = if (before) "修改前的照片" else "照片预览"
            }) {
                // The retained SurfaceView can contain pixels outside the new crop.
                // Cover the entire surface before painting the compatible frame.
                drawRect(photoBackground)
                val region = currentRegion(IntSize(size.width.roundToInt(), size.height.roundToInt()))
                val fit = minOf(region.width / image.width, region.height / image.height) * navigation.zoom
                val width = (fit * image.width).roundToInt().coerceAtLeast(1)
                val height = (fit * image.height).roundToInt().coerceAtLeast(1)
                val x = region.centerX + navigation.pan.x * region.width - width * .5f
                val y = region.centerY + navigation.pan.y * region.height - height * .5f
                clipRect(region.left, region.top, region.left + region.width, region.top + region.height) {
                    drawImage(image, dstOffset = IntOffset(x.roundToInt(), y.roundToInt()),
                        dstSize = IntSize(width, height), filterQuality = FilterQuality.Medium)
                }
            }
        }

        Box(Modifier.fillMaxSize().pointerInput(frame, bounds, tool) {
            var lastTap = 0L
            var lastPosition = Offset.Zero
            var tap: Job? = null
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                if (model.panelDragging) return@awaitEachGesture
                val region = currentRegion(size)
                val center = Offset(region.centerX, region.centerY)
                val fit = minOf(region.width / bounds.first, region.height / bounds.second)
                fun pan() = Offset(navigation.pan.x * region.width, navigation.pan.y * region.height)
                val width = bounds.first * fit
                val height = bounds.second * fit
                fun untransform(p: Offset) = center + (p - center - pan()) / navigation.zoom
                fun inPhoto(p: Offset): Boolean {
                    val local = untransform(p) - center
                    return abs(local.x) <= width * .5f && abs(local.y) <= height * .5f
                }
                fun clampPan(value: Offset, factor: Float): Offset {
                    val x = ((width * factor - region.width) * .5f).coerceAtLeast(0f)
                    val y = ((height * factor - region.height) * .5f).coerceAtLeast(0f)
                    return Offset(value.x.coerceIn(-x, x) / region.width, value.y.coerceIn(-y, y) / region.height)
                }
                if (tool != null) {
                    if (!inPhoto(down.position)) return@awaitEachGesture
                    fun map(position: Offset): CurvePoint {
                        val delta = untransform(position) - center
                        return CurvePoint((delta.x / width + .5f).coerceIn(0f, 1f),
                            (delta.y / height + .5f).coerceIn(0f, 1f))
                    }
                    down.consume()
                    val points = mutableListOf(map(down.position))
                    if (tool == PhotoTool.MaskBrush || tool == PhotoTool.MaskPolygon) {
                        do {
                            val moved = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            if (points.size < 4096) points.add(map(moved.position))
                            moved.consume()
                        } while (moved.pressed)
                    }
                    model.applyPhotoGesture(points)
                    return@awaitEachGesture
                }

                var event = currentEvent
                var pointer = down
                val inImage = inPhoto(down.position)
                val completedBeforeHold = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                    do {
                        event = awaitPointerEvent()
                        pointer = event.changes.firstOrNull { it.id == down.id } ?: break
                    } while (pointer.pressed && !pointer.isConsumed &&
                        event.changes.count { it.pressed } == 1 &&
                        (pointer.position - down.position).getDistance() <= viewConfiguration.touchSlop)
                    true
                }
                if (completedBeforeHold == null) {
                    if (inImage) {
                        tap?.cancel()
                        holding = true
                        lastTap = 0L
                        try {
                            do { event = awaitPointerEvent(); event.changes.forEach { it.consume() } }
                            while (event.changes.any { it.pressed })
                        } finally { holding = false }
                    }
                    return@awaitEachGesture
                }
                if (pointer.isConsumed) return@awaitEachGesture
                if (!pointer.pressed && (pointer.position - down.position).getDistance() <= viewConfiguration.touchSlop) {
                    if (inImage && lastTap > 0L && pointer.uptimeMillis - lastTap <= viewConfiguration.doubleTapTimeoutMillis &&
                        (pointer.position - lastPosition).getDistance() < viewConfiguration.touchSlop * 3f) {
                        tap?.cancel()
                        navigation.fit()
                        lastTap = 0L
                    } else {
                        lastTap = if (inImage) pointer.uptimeMillis else 0L
                        lastPosition = pointer.position
                        if (inImage) {
                            tap?.cancel()
                            val timeout = viewConfiguration.doubleTapTimeoutMillis
                            tap = gestures.launch { delay(timeout); canvasTap() }
                        }
                    }
                    return@awaitEachGesture
                }
                lastTap = 0L
                tap?.cancel()
                var transformed = navigation.zoom > 1f
                var end = pointer.position
                while (event.changes.any { it.pressed }) {
                    if (event.changes.count { it.pressed } >= 2) {
                        transformed = true
                        val centroid = event.calculateCentroid(useCurrent = false)
                        if (centroid != Offset.Unspecified) {
                            navigation.actualPixels = false
                            val next = (navigation.zoom * event.calculateZoom()).coerceIn(1f, 24f)
                            val anchor = centroid - center
                            navigation.pan = clampPan(anchor + (pan() - anchor) * (next / navigation.zoom) + event.calculatePan(), next)
                            navigation.zoom = next
                        }
                    } else if (navigation.zoom > 1f) {
                        navigation.pan = clampPan(pan() + event.calculatePan(), navigation.zoom)
                    }
                    event.changes.forEach { it.consume() }
                    event = awaitPointerEvent()
                    event.changes.firstOrNull { it.id == down.id }?.let { end = it.position }
                }
                val swipe = end - down.position
                if (inImage && canNavigate && !transformed && abs(swipe.x) > maxOf(size.width * .13f, viewConfiguration.touchSlop * 4f)
                    && abs(swipe.x) > abs(swipe.y) * 1.4f) {
                    model.openNeighbor(if (swipe.x < 0f) 1 else -1)
                }
            }
        })
        if (!displayOnGpu && !before && tool == null) {
            Text("兼容预览", Modifier.align(Alignment.TopEnd).padding(7.dp),
                color = Color.White.copy(alpha = .75f), style = MaterialTheme.typography.labelSmall)
        }
        model.tileSource?.let { source ->
            val region = currentRegion(surfaceSize)
            if (region.width > 1 && region.height > 1) {
                val detailEdits = if (before) Edits(crop = edits.crop, geometry = edits.geometry) else edits
                DetailTiles(source, detailEdits, navigation, region, before, !before && tool == null, Modifier.fillMaxSize())
            }
        }
        if (showCoverage) coverage?.let { mask ->
            val image = remember(mask) { mask.asImageBitmap() }
            Canvas(Modifier.fillMaxSize().semantics { contentDescription = "蒙版红色覆盖" }) {
                val region = currentRegion(IntSize(size.width.roundToInt(), size.height.roundToInt()))
                val scale = minOf(region.width / mask.width, region.height / mask.height) * navigation.zoom
                val w = (mask.width * scale).roundToInt().coerceAtLeast(1)
                val h = (mask.height * scale).roundToInt().coerceAtLeast(1)
                val x = (region.centerX + navigation.pan.x * region.width - w * .5f).roundToInt()
                val y = (region.centerY + navigation.pan.y * region.height - h * .5f).roundToInt()
                clipRect(region.left, region.top, region.left + region.width, region.top + region.height) {
                    drawImage(image, dstOffset = IntOffset(x, y), dstSize = IntSize(w, h))
                }
            }
        }
        if (before) {
            Surface(Modifier.align(Alignment.TopCenter).padding(8.dp), shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.surface.copy(alpha = .94f)) {
                Text("修改前", Modifier.padding(horizontal = 12.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium)
            }
        } else if (tool != null) {
            model.photoHint?.let {
                Surface(Modifier.align(Alignment.BottomCenter).padding(8.dp), shape = MaterialTheme.shapes.small) {
                    Text(it, Modifier.padding(horizontal = 12.dp, vertical = 6.dp), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}
