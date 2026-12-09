package studio.qingying.raw

import android.app.ActivityManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

internal data class ViewportTransform(
    val region: CanvasRegion, val width: Int, val height: Int,
    val zoom: Float, val panX: Float, val panY: Float
) {
    val fit = minOf(region.width / width, region.height / height)
    val scale = fit * zoom
    val left = region.centerX + panX * region.width - width * scale * .5f
    val top = region.centerY + panY * region.height - height * scale * .5f

    fun visibleTiles(): List<TileArea> {
        if (scale <= 0f) return emptyList()
        val startX = floor((region.left - left) / scale / TILE_EDGE).toInt().coerceAtLeast(0)
        val startY = floor((region.top - top) / scale / TILE_EDGE).toInt().coerceAtLeast(0)
        val endX = ceil((region.left + region.width - left) / scale / TILE_EDGE).toInt()
            .coerceAtMost((width + TILE_EDGE - 1) / TILE_EDGE)
        val endY = ceil((region.top + region.height - top) / scale / TILE_EDGE).toInt()
            .coerceAtMost((height + TILE_EDGE - 1) / TILE_EDGE)
        val centerX = (region.centerX - left) / scale
        val centerY = (region.centerY - top) / scale
        return buildList {
            for (row in startY until endY) for (column in startX until endX) {
                val x = column * TILE_EDGE
                val y = row * TILE_EDGE
                add(TileArea(x, y, minOf(TILE_EDGE, width - x), minOf(TILE_EDGE, height - y)))
            }
        }.sortedBy {
            val dx = it.x + it.width * .5f - centerX
            val dy = it.y + it.height * .5f - centerY
            dx * dx + dy * dy
        }
    }
}

/** Tiles become the image owner only after the current request covers the complete view. */
internal data class DetailFrameKey(
    val sourceId: Long, val edits: Edits, val region: CanvasRegion, val width: Int, val height: Int,
    val zoom: Float, val panX: Float, val panY: Float, val level: Int = 0
)

@Composable
internal fun DetailTiles(
    photo: PhotoFile, edits: Edits, navigation: PhotoNavigation, region: CanvasRegion,
    comparingOriginal: Boolean, allowInteraction: Boolean, modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var retry by remember(photo) { mutableIntStateOf(0) }
    val mayPrepare = navigation.actualPixels || navigation.zoom >= 2.25f
    var requestedSource by remember(photo) { mutableStateOf(false) }
    LaunchedEffect(mayPrepare) { if (mayPrepare) requestedSource = true }
    val session by key(photo, requestedSource, retry) { produceState<Result<SourceSession>?>(null) {
        value = null
        if (requestedSource) {
            try {
                value = Result.success(tileWork { SourceSession.open(photo, context.cacheDir, it) })
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                value = Result.failure(error)
            }
        }
    }
    }
    val source = session?.getOrNull()
    DisposableEffect(source) {
        onDispose { if (source != null) closeTileSession(source) }
    }
    val sourceArea = source?.let {
        val crop = edits.geometry.nativeCrop(it.originalWidth, it.originalHeight, edits.crop)
        edits.geometry.outputBounds(crop).let { bounds -> bounds[2] to bounds[3] }
    }
    val transform = sourceArea?.let { (width, height) ->
        ViewportTransform(region, width, height, navigation.zoom, navigation.pan.x, navigation.pan.y)
    }
    val fit = transform?.fit
    LaunchedEffect(navigation.actualPixels, fit) {
        if (navigation.actualPixels && fit != null && fit > 0f) {
            navigation.zoom = 1f / fit
        }
    }
    val store = remember(source) {
        source?.let {
            val memory = context.getSystemService(ActivityManager::class.java).memoryClass
            TileScheduler(it, (memory / 4).coerceIn(48, 96) * 1024 * 1024)
        }
    }
    val visible = if (transform != null && transform.scale >= .55f && navigation.zoom > 1.01f) {
        transform.visibleTiles()
    } else emptyList()
    val areas = visible.toSet()
    val request = if (source != null && transform != null) DetailFrameKey(source.sessionId, edits,
        region, transform.width, transform.height, transform.zoom, transform.panX, transform.panY) else null
    val loaded = remember(store, edits, retry) { mutableStateMapOf<TileArea, DetailTile>() }
    var renderError by remember(store, edits, retry) { mutableStateOf<Exception?>(null) }
    LaunchedEffect(store, edits, areas, retry) {
        loaded.keys.retainAll(areas)
        if (store == null || areas.isEmpty()) return@LaunchedEffect
        try {
            store.render(edits, visible.filter { it !in loaded }) { loaded[it.area] = it }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            renderError = error
        }
    }
    val ready = request != null && areas.isNotEmpty() && areas.all(loaded::containsKey)
    // Retain only a complete view with the same source, geometry, comparison mode and placement.
    val previous = remember(photo, request?.sourceId, transform, edits.crop, edits.geometry, comparingOriginal) {
        mutableStateOf<List<DetailTile>>(emptyList())
    }
    val current = if (ready) visible.mapNotNull(loaded::get) else emptyList()
    if (current.isNotEmpty()) SideEffect { previous.value = current }
    val displayed = if (ready) current else previous.value
    Box(modifier) {
        if (displayed.isNotEmpty() && areas.isNotEmpty() && transform != null) Canvas(Modifier.fillMaxSize()) {
            val placement = transform
            drawRect(photoBackground)
            clipRect(region.left, region.top, region.left + region.width, region.top + region.height) {
                for (tile in displayed) {
                    val area = tile.area
                    val x = (placement.left + area.x * placement.scale).roundToInt()
                    val y = (placement.top + area.y * placement.scale).roundToInt()
                    val right = (placement.left + (area.x + area.width) * placement.scale).roundToInt()
                    val bottom = (placement.top + (area.y + area.height) * placement.scale).roundToInt()
                    if (right > x && bottom > y)
                        drawImage(tile.bitmap.asImageBitmap(), dstOffset = IntOffset(x, y),
                            dstSize = IntSize(right - x, bottom - y), filterQuality = FilterQuality.Low)
                }
            }
        }
        if (allowInteraction) Row(
            Modifier.align(androidx.compose.ui.Alignment.TopStart).padding(8.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Surface(shape = MaterialTheme.shapes.small) {
                TextButton(onClick = {
                    if (navigation.actualPixels) navigation.fit() else {
                        navigation.pan = androidx.compose.ui.geometry.Offset.Zero
                        navigation.actualPixels = true
                    }
                }) { Text(if (navigation.actualPixels) "适合屏幕" else "100%") }
            }
            if (mayPrepare) Surface(shape = MaterialTheme.shapes.small) {
                when {
                    session?.isFailure == true || renderError != null -> TextButton(onClick = { retry++ }) {
                        Text("细节加载失败 · 重试")
                    }
                    transform == null || (areas.isNotEmpty() && loaded.size < areas.size) ->
                        Text("正在加载原图细节", Modifier.padding(12.dp))
                    areas.isNotEmpty() -> Text("${(transform.scale * 100).roundToInt()}% · 原图",
                        Modifier.padding(12.dp))
                    else -> Text("代理预览", Modifier.padding(12.dp))
                }
            }
        }
    }
}
