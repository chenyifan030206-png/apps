package studio.qingying.raw

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.*

internal data class CropDraft(val window: CropSpec, val transform: Geometry) {
    companion object {
        fun from(edits: Edits, width: Int, height: Int): CropDraft {
            val g = edits.geometry
            val legacy = g.nativeCrop(width, height, edits.crop)
            val x = legacy[0].toFloat() / width
            val y = legacy[1].toFloat() / height
            val r = (legacy[0] + legacy[2]).toFloat() / width
            val b = (legacy[1] + legacy[3]).toFloat() / height
            val rect = CropSpec(x, y, r, b)
            return CropDraft(g.outputCrop ?: orient(rect, g.turns), g.copy(
                left = 0f, top = 0f, right = 1f, bottom = 1f, outputCrop = null))
        }
        fun orient(rect: CropSpec, turns: Int): CropSpec = when (turns and 3) {
            1 -> CropSpec(1-rect.bottom, rect.left, 1-rect.top, rect.right)
            2 -> CropSpec(1-rect.right, 1-rect.bottom, 1-rect.left, 1-rect.top)
            3 -> CropSpec(rect.top, 1-rect.right, rect.bottom, 1-rect.left)
            else -> rect
        }
    }

    fun apply(edits: Edits) = edits.copy(crop = 0, geometry = transform.copy(outputCrop = window))
}

internal fun moveCrop(rect: CropSpec, direction: Pair<Int, Int>, dx: Float, dy: Float,
                      ratio: Float?, minimumX: Float, minimumY: Float): CropSpec {
    val (horizontal, vertical) = direction
    if (horizontal == 0 && vertical == 0) {
        val x = dx.coerceIn(-rect.left, 1f - rect.right)
        val y = dy.coerceIn(-rect.top, 1f - rect.bottom)
        return CropSpec(rect.left+x, rect.top+y, rect.right+x, rect.bottom+y)
    }
    val ax = when(horizontal) { -1 -> rect.right; 1 -> rect.left; else -> (rect.left+rect.right)*.5f }
    val ay = when(vertical) { -1 -> rect.bottom; 1 -> rect.top; else -> (rect.top+rect.bottom)*.5f }
    val maxX = when(horizontal) { -1 -> ax; 1 -> 1f-ax; else -> 2f*min(ax,1f-ax) }
    val maxY = when(vertical) { -1 -> ay; 1 -> 1f-ay; else -> 2f*min(ay,1f-ay) }
    val oldWidth = rect.right-rect.left
    val oldHeight = rect.bottom-rect.top
    var width = (oldWidth+horizontal*dx).coerceIn(min(minimumX,maxX),maxX)
    var height = (oldHeight+vertical*dy).coerceIn(min(minimumY,maxY),maxY)
    if (ratio != null) {
        val limit = min(maxY,maxX/ratio)
        val minimum = min(limit,max(minimumY,minimumX/ratio))
        val target = when {
            horizontal == 0 -> oldHeight+vertical*dy
            vertical == 0 -> (oldWidth+horizontal*dx)/ratio
            else -> (ratio*(oldWidth+horizontal*dx)+(oldHeight+vertical*dy))/(ratio*ratio+1f)
        }
        height = target.coerceIn(minimum,limit)
        width = height*ratio
    }
    val left = when(horizontal) { -1 -> ax-width; 1 -> ax; else -> ax-width*.5f }
    val top = when(vertical) { -1 -> ay-height; 1 -> ay; else -> ay-height*.5f }
    return CropSpec(left.coerceIn(0f,1f),top.coerceIn(0f,1f),(left+width).coerceIn(0f,1f),(top+height).coerceIn(0f,1f))
}

@Composable
internal fun CropWorkspace(frame: Proxy, committed: Edits, close: () -> Unit, save: (Edits) -> Unit) {
    val initial = remember(frame, committed) { CropDraft.from(committed, frame.width, frame.height) }
    var draft by remember(initial) { mutableStateOf(initial) }
    var locked by remember { mutableStateOf(false) }
    var activeRatio by remember { mutableStateOf<Float?>(null) }
    var grid by remember { mutableStateOf(true) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    val rotated = draft.transform.turns and 1 == 1
    val width = if (rotated) frame.height else frame.width
    val height = if (rotated) frame.width else frame.height
    val base by produceState<Bitmap?>(null, frame, committed) {
        value = withContext(Dispatchers.Default) {
            committed.copy(crop = 0, geometry = Geometry(perspectiveX = committed.geometry.perspectiveX,
                perspectiveY = committed.geometry.perspectiveY, radial = committed.geometry.radial))
                .renderPreview(frame, -1, null, 2048)
        }
    }
    BackHandler(onBack = close)

    fun ratio(value: Float?) {
        activeRatio = value
        locked = value != null
        if (value == null) return
        val normalized = value*height/width
        val h = min(1f, 1f/normalized)
        val w = (h*normalized).coerceAtMost(1f)
        draft = draft.copy(window = CropSpec((1f-w)*.5f,(1f-h)*.5f,(1f+w)*.5f,(1f+h)*.5f))
    }
    fun turn(delta: Int) {
        draft = CropDraft(CropDraft.orient(draft.window,delta),draft.transform.copy(turns=(draft.transform.turns+delta) and 3))
        activeRatio = activeRatio?.let { 1f/it }
        zoom = 1f
        pan = Offset.Zero
    }
    @Composable fun tools(modifier: Modifier) {
        Column(modifier.padding(horizontal = 8.dp)) {
            val ratios = listOf("自由" to null, "原始" to width.toFloat()/height, "1:1" to 1f, "3:2" to 1.5f,
                "4:3" to 4f/3, "4:5" to .8f, "9:16" to 9f/16, "16:9" to 16f/9)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for ((name,value) in ratios) FilterChip(activeRatio == value,{ ratio(value) },label={ Text(name) })
            }
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                TextButton(onClick = {
                    if (locked) locked = false
                    else {
                        val rc = draft.window
                        activeRatio = (rc.right-rc.left)*width / ((rc.bottom-rc.top)*height)
                        locked = true
                    }
                }) { Text(if (locked) "解锁比例" else "锁定比例") }
                TextButton(onClick = { ratio(1f/(activeRatio ?: width.toFloat()/height)) }) { Text("横竖互换") }
                TextButton(onClick = { grid = !grid }) { Text(if (grid) "隐藏网格" else "显示网格") }
                TextButton(onClick = {
                    draft = CropDraft(CropSpec.Full,Geometry())
                    activeRatio = null; locked = false; zoom = 1f; pan = Offset.Zero
                }) { Text("重置") }
            }
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                TextButton(onClick = { turn(3) }) { Text("左转") }
                TextButton(onClick = { turn(1) }) { Text("右转") }
                TextButton(onClick = {
                    val rc=draft.window
                    val transform = if (rotated) draft.transform.copy(flipY=!draft.transform.flipY)
                        else draft.transform.copy(flipX=!draft.transform.flipX)
                    draft=CropDraft(CropSpec(1-rc.right,rc.top,1-rc.left,rc.bottom),transform)
                }) { Text("水平翻转") }
                TextButton(onClick = {
                    val rc=draft.window
                    val transform = if (rotated) draft.transform.copy(flipX=!draft.transform.flipX)
                        else draft.transform.copy(flipY=!draft.transform.flipY)
                    draft=CropDraft(CropSpec(rc.left,1-rc.bottom,rc.right,1-rc.top),transform)
                }) { Text("垂直翻转") }
            }
            EditSlider("拉直",draft.transform.angle,-45f..45f,true,"°",
                { draft = draft.copy(transform = draft.transform.copy(angle = it)) }, {})
        }
    }
    @Composable fun preview(modifier: Modifier) {
        fun placement(size: Size): Rect {
            val fit = min(size.width/width,size.height/height)*.9f*zoom
            val center = Offset(size.width*.5f,size.height*.5f)+pan
            return Rect(center-Offset(width*fit*.5f,height*fit*.5f),Size(width*fit,height*fit))
        }
        val ratio by rememberUpdatedState(if (locked) activeRatio?.times(height)?.div(width) else null)
        Canvas(modifier.semantics { contentDescription = "裁切选框" }.pointerInput(frame,width,height) {
            var tap = 0L
            awaitEachGesture {
                val down = awaitFirstDown()
                val plane = placement(Size(size.width.toFloat(),size.height.toFloat()))
                val origin = draft.window
                val box = Rect(plane.left+origin.left*plane.width,plane.top+origin.top*plane.height,
                    plane.left+origin.right*plane.width,plane.top+origin.bottom*plane.height)
                val hit = 24.dp.toPx()
                val p = down.position
                val horizontal = when {
                    abs(p.x-box.left)<hit -> -1
                    abs(p.x-box.right)<hit -> 1
                    else -> 0
                }
                val vertical = when {
                    abs(p.y-box.top)<hit -> -1
                    abs(p.y-box.bottom)<hit -> 1
                    else -> 0
                }
                val inside = p.x in (box.left-hit)..(box.right+hit) && p.y in (box.top-hit)..(box.bottom+hit)
                var multi = false
                var changed = false
                do {
                    val event = awaitPointerEvent()
                    val at = event.changes.firstOrNull { it.id == down.id }
                    if (event.changes.count { it.pressed } > 1) {
                        if (!multi) { draft=draft.copy(window=origin); multi=true }
                        val factor = (zoom*event.calculateZoom()).coerceIn(1f,5f)
                        val center = Offset(size.width*.5f,size.height*.5f)
                        val anchor = event.calculateCentroid(false)
                        if (anchor != Offset.Unspecified)
                            pan = anchor-center + (pan-(anchor-center))*(factor/zoom) + event.calculatePan()
                        zoom = factor
                        if (zoom == 1f) pan=Offset.Zero
                        event.changes.forEach { it.consume() }
                    } else if (!multi && inside && at != null) {
                        val delta = at.position-down.position
                        if (changed || delta.getDistance() > viewConfiguration.touchSlop) {
                            changed = true
                            draft = draft.copy(window = moveCrop(origin,horizontal to vertical,
                                delta.x/plane.width,delta.y/plane.height,ratio,
                                min(.2f,max(24.dp.toPx()/plane.width,32f/width)),
                                min(.2f,max(24.dp.toPx()/plane.height,32f/height))))
                            at.consume()
                        }
                    }
                } while (event.changes.any { it.pressed })
                if (!changed && !multi) {
                    val now = down.uptimeMillis
                    if (tap > 0 && now-tap < viewConfiguration.doubleTapTimeoutMillis) {
                        zoom=1f;pan=Offset.Zero;tap=0L
                    } else tap=now
                } else tap=0L
            }
        }) {
            drawRect(photoBackground)
            val plane = placement(size)
            val g = draft.transform
            val pivot = plane.center
            val image = base?.asImageBitmap()
            if (image != null) {
                val a = g.angle*PI.toFloat()/180
                val fill = abs(cos(a))+abs(sin(a))*max(plane.width/plane.height,plane.height/plane.width)
                val dw = (if (rotated) plane.height else plane.width)*fill
                val dh = (if (rotated) plane.width else plane.height)*fill
                clipRect(plane.left,plane.top,plane.right,plane.bottom) {
                    rotate(g.angle+90f*g.turns,pivot) {
                        scale(if(g.flipX) -1f else 1f,if(g.flipY) -1f else 1f,pivot) {
                            translate(pivot.x-dw*.5f,pivot.y-dh*.5f) {
                                drawImage(image,dstSize=IntSize(dw.roundToInt().coerceAtLeast(1),dh.roundToInt().coerceAtLeast(1)))
                            }
                        }
                    }
                }
            }
            val r=draft.window
            val box=Rect(plane.left+r.left*plane.width,plane.top+r.top*plane.height,
                plane.left+r.right*plane.width,plane.top+r.bottom*plane.height)
            val shade=Color.Black.copy(alpha=.43f)
            clipRect(plane.left,plane.top,plane.right,plane.bottom) {
                clipRect(box.left,box.top,box.right,box.bottom,clipOp=androidx.compose.ui.graphics.ClipOp.Difference) {
                    drawRect(shade)
                }
            }
            drawRect(Color.White,box.topLeft,box.size,style=Stroke(1.5.dp.toPx()))
            if (grid) for (i in 1..2) {
                val x=box.left+box.width*i/3f; val y=box.top+box.height*i/3f
                drawLine(Color.White.copy(alpha=.6f),Offset(x,box.top),Offset(x,box.bottom),1.dp.toPx())
                drawLine(Color.White.copy(alpha=.6f),Offset(box.left,y),Offset(box.right,y),1.dp.toPx())
            }
            val len=12.dp.toPx()
            val stroke=3.dp.toPx()
            for ((x,dx) in listOf(box.left to len,box.right to -len))
                for ((y,dy) in listOf(box.top to len,box.bottom to -len)) {
                    drawLine(Color.White,Offset(x,y),Offset(x+dx,y),stroke)
                    drawLine(Color.White,Offset(x,y),Offset(x,y+dy),stroke)
                }
            for (y in listOf(box.top,box.bottom))
                drawLine(Color.White,Offset(box.center.x-len*.5f,y),Offset(box.center.x+len*.5f,y),stroke)
            for (x in listOf(box.left,box.right))
                drawLine(Color.White,Offset(x,box.center.y-len*.5f),Offset(x,box.center.y+len*.5f),stroke)
        }
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            TextButton(onClick=close) { Text("取消") }
            Text("裁切",Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
            TextButton(onClick={ save(if (draft == initial) committed else draft.apply(committed)) }) { Text("完成") }
        }
        BoxWithConstraints(Modifier.weight(1f)) {
            if (maxWidth>maxHeight) Row(Modifier.fillMaxSize()) {
                preview(Modifier.weight(1f).fillMaxHeight())
                tools(Modifier.width(310.dp).fillMaxHeight().verticalScroll(rememberScrollState()))
            } else Column(Modifier.fillMaxSize()) {
                preview(Modifier.weight(1f).fillMaxWidth())
                tools(Modifier.fillMaxWidth())
            }
        }
    }
}
