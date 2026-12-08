package studio.qingying.raw

import android.app.ActivityManager
import android.graphics.Bitmap
import android.os.CancellationSignal
import androidx.compose.foundation.Image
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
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
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.withContext
import kotlin.math.abs

private val photoBackground = Color(0xFF101010)
private const val compatiblePreviewEdge = 1024

private data class PreviewRequest(val edits: Edits, val overlay: Int, val interactive: Boolean) {
    fun accepts(other: PreviewRequest): Boolean = this == other ||
        (interactive && other.interactive && overlay == other.overlay &&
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
                            editorTrace("qy.render_start") { requested.edits.renderPreview(frame, requested.overlay, signal, edge) }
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
        }
    }
}

@Composable
internal fun PhotoViewport(frame: Proxy, model: EditorModel, original: Boolean, modifier: Modifier) {
    val edits = model.previewOverride ?: model.edits
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val supportsGl = remember(context) {
        context.getSystemService(ActivityManager::class.java).deviceConfigurationInfo.reqGlEsVersion >= 0x30000
    }
    var fallback by remember { mutableStateOf(!supportsGl) }
    var holding by remember(frame) { mutableStateOf(false) }
    var zoom by remember(frame, edits.crop, edits.geometry) { mutableFloatStateOf(1f) }
    var pan by remember(frame, edits.crop, edits.geometry) { mutableStateOf(Offset.Zero) }
    val before = original || holding
    val overlay = edits.masks.indexOfFirst { it.id == model.overlayMask }
    val displayOnGpu = !fallback && edits.canUseGpuPreview()
    var lastGpuEdits by remember(frame) { mutableStateOf(Edits(crop = edits.crop)) }
    SideEffect { if (displayOnGpu) lastGpuEdits = edits }
    val bitmap by rememberCpuPreview(frame, if (displayOnGpu) null else PreviewRequest(edits, overlay, model.dragPreview))
    val neutral by produceState<Bitmap?>(null, frame, displayOnGpu, edits.crop, edits.geometry) {
        if (displayOnGpu) value = null
        else value = withContext(Dispatchers.Default) {
            Edits(crop = edits.crop, geometry = edits.geometry).renderPreview(frame, -1, null, compatiblePreviewEdge)
        }
    }
    val tool = model.photoTool.takeUnless { original || model.busy }
    val canNavigate by rememberUpdatedState(!model.busy && !original)
    val bounds = remember(frame, edits.geometry, edits.crop) {
        val crop = edits.geometry.nativeCrop(frame.width, frame.height, edits.crop)
        if (edits.geometry.turns % 2 == 1) crop[3] to crop[2] else crop[2] to crop[3]
    }
    Box(modifier.background(photoBackground).clipToBounds()) {
        if (!fallback) {
            var surface by remember { mutableStateOf<GpuPreview?>(null) }
            AndroidView(factory = {
                GpuPreview(it) { fallback = true }.also { view -> surface = view }
            }, update = { it.submit(frame, if (displayOnGpu && before) Edits(crop = edits.crop)
                else if (displayOnGpu) edits else lastGpuEdits, zoom, pan.x, pan.y) }, modifier = Modifier.fillMaxSize())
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
        if (!displayOnGpu) Box(Modifier.fillMaxSize().graphicsLayer {
            scaleX = zoom
            scaleY = zoom
            translationX = pan.x
            translationY = pan.y
        }) {
            bitmap?.let {
                Image(it.asImageBitmap(), "照片预览", Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            }
            if (before) neutral?.let {
                Image(it.asImageBitmap(), "修改前的照片", Modifier.fillMaxSize().background(photoBackground), contentScale = ContentScale.Fit)
            }
        }

        Box(Modifier.fillMaxSize().pointerInput(frame, bounds, tool) {
            var lastTap = 0L
            var lastPosition = Offset.Zero
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val center = Offset(size.width * .5f, size.height * .5f)
                val fit = minOf(size.width.toFloat() / bounds.first, size.height.toFloat() / bounds.second)
                val width = bounds.first * fit
                val height = bounds.second * fit
                fun untransform(p: Offset) = center + (p - center - pan) / zoom
                fun inPhoto(p: Offset): Boolean {
                    val local = untransform(p) - center
                    return abs(local.x) <= width * .5f && abs(local.y) <= height * .5f
                }
                fun clampPan(value: Offset, factor: Float): Offset {
                    val x = ((width * factor - size.width) * .5f).coerceAtLeast(0f)
                    val y = ((height * factor - size.height) * .5f).coerceAtLeast(0f)
                    return Offset(value.x.coerceIn(-x, x), value.y.coerceIn(-y, y))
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
                        val next = if (zoom > 1f) 1f else 2.5f
                        val anchor = pointer.position - center
                        pan = clampPan(anchor + (pan - anchor) * (next / zoom), next)
                        zoom = next
                        lastTap = 0L
                    } else {
                        lastTap = if (inImage) pointer.uptimeMillis else 0L
                        lastPosition = pointer.position
                    }
                    return@awaitEachGesture
                }
                lastTap = 0L
                var transformed = zoom > 1f
                var end = pointer.position
                while (event.changes.any { it.pressed }) {
                    if (event.changes.count { it.pressed } >= 2) {
                        transformed = true
                        val centroid = event.calculateCentroid(useCurrent = false)
                        if (centroid != Offset.Unspecified) {
                            val next = (zoom * event.calculateZoom()).coerceIn(1f, 5f)
                            val anchor = centroid - center
                            pan = clampPan(anchor + (pan - anchor) * (next / zoom) + event.calculatePan(), next)
                            zoom = next
                        }
                    } else if (zoom > 1f) {
                        pan = clampPan(pan + event.calculatePan(), zoom)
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
        if (zoom > 1f && !before && tool == null) {
            Surface(Modifier.align(Alignment.BottomEnd).padding(8.dp), shape = MaterialTheme.shapes.small) {
                TextButton(onClick = { zoom = 1f; pan = Offset.Zero }) { Text("适合屏幕") }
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
