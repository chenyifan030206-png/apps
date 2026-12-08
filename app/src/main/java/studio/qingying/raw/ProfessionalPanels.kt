package studio.qingying.raw

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext

@Composable
internal fun Options(labels: List<String>, selected: Int, select: (Int) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        labels.forEachIndexed { i, label ->
            FilterChip(selected == i, { select(i) }, { Text(label) })
        }
    }
}

@Composable
internal fun ControlList(model: EditorModel, controls: List<Control>) {
    for (c in controls) {
        EditSlider(c.title, model.edits.pro[c], c.min..c.max, !model.busy, "", {
            model.update(model.edits.copy(pro = model.edits.pro.set(c,it)))
        }, model::finishEdit, c.neutral)
    }
}

@Composable
internal fun rememberStats(frame: Proxy?, edits: Edits): PhotoStats? {
    val latest = rememberUpdatedState(edits)
    return produceState<PhotoStats?>(null, frame) {
        if (frame == null) {
            value = null
        } else {
            snapshotFlow { latest.value }.conflate().collect { current ->
                value = withContext(Dispatchers.Default) { editorTrace("qy.histogram_update") { SmartAdjustEngine.analyze(frame, current) } }
                delay(125)
            }
        }
    }.value
}

@Composable
internal fun Histogram(stats: PhotoStats?, modifier: Modifier = Modifier.fillMaxWidth().height(58.dp)) {
    Canvas(modifier.semantics { contentDescription = "实时 RGB 和亮度直方图" }) {
        if (stats == null) return@Canvas
        val series = stats.rgb.toList() + listOf(stats.luma)
        val inks = listOf(Color(0xffff6868),Color(0xff76ce8d),Color(0xff69a5ff),Color.White)
        val max = series.maxOf { it.maxOrNull() ?: 1 }.coerceAtLeast(1)
        for ((index,bins) in series.withIndex()) {
            val path = Path().apply {
                moveTo(0f, size.height)
                for (i in bins.indices) lineTo(i*size.width/(bins.size-1),size.height*(1f-bins[i].toFloat()/max))
                lineTo(size.width,size.height); close()
            }
            drawPath(path,inks[index].copy(alpha=.27f))
        }
    }
}

@Composable
internal fun CurvesPanel(model: EditorModel) {
    var channel by remember { mutableIntStateOf(0) }
    var selected by remember(channel) { mutableIntStateOf(0) }
    var numeric by remember(channel) { mutableStateOf(false) }
    val knots = model.edits.pro.curves[channel] ?: Pros.identity
    val current by rememberUpdatedState(knots)
    val statistics = rememberStats(model.proxy,model.edits)
    fun write(list: List<CurvePoint>, commit: Boolean) {
        val edits = model.edits
        val curves = if (list == Pros.identity) edits.pro.curves - channel else edits.pro.curves + (channel to list)
        model.update(edits.copy(pro=edits.pro.copy(curves=curves)))
        if(commit) model.finishEdit()
    }
    fun move(i: Int, x: Float, y: Float, commit:Boolean = false) {
        val list=current.toMutableList()
        if(i !in list.indices) return
        val vx=when(i) { 0->0f; list.lastIndex->1f; else->x.coerceIn(list[i-1].x+.005f,list[i+1].x-.005f) }
        list[i]=CurvePoint(vx,y.coerceIn(0f,1f))
        write(list,commit)
    }
    Options(listOf("总曲线","红","绿","蓝","亮度"),channel) { channel=it }
    Box(Modifier.fillMaxWidth().height(160.dp)) {
        Histogram(statistics,Modifier.matchParentSize().padding(8.dp))
        val ink=MaterialTheme.colorScheme.primary
        Canvas(Modifier.matchParentSize().padding(8.dp).semantics { contentDescription="曲线编辑区" }
            .pointerInput(channel) {
                detectTapGestures { pos ->
                    val x=(pos.x/size.width).coerceIn(0f,1f)
                    val y=(1f-pos.y/size.height).coerceIn(0f,1f)
                    val nearest=current.indices.minBy { hypot(current[it].x-x,current[it].y-y) }
                    if(hypot(current[nearest].x-x,current[nearest].y-y)<.09f || current.size>=16 ||
                        current.any { kotlin.math.abs(it.x-x)<.007f }) selected=nearest
                    else {
                        val cp=CurvePoint(x,y)
                        val next=(current+cp).sortedBy { it.x }
                        selected=next.indexOf(cp)
                        write(next,true)
                    }
                }
            }.pointerInput(channel) {
                var active=0
                detectDragGestures(onDragStart = { pos ->
                    active=current.indices.minBy { hypot(current[it].x-pos.x/size.width,current[it].y-(1f-pos.y/size.height)) }
                    selected=active
                    move(active,pos.x/size.width,1f-pos.y/size.height)
                },onDragEnd=model::finishEdit,onDragCancel=model::finishEdit) { change,_ ->
                    change.consume()
                    move(active,change.position.x/size.width,1f-change.position.y/size.height)
                }
            }) {
            for(i in 0..4) {
                val f=i/4f
                drawLine(Color.White.copy(alpha=.16f),Offset(size.width*f,0f),Offset(size.width*f,size.height))
                drawLine(Color.White.copy(alpha=.16f),Offset(0f,size.height*f),Offset(size.width,size.height*f))
            }
            fun at(p:CurvePoint)=Offset(p.x*size.width,(1f-p.y)*size.height)
            knots.zipWithNext().forEach { (a,b) -> drawLine(ink,at(a),at(b),3.dp.toPx()) }
            knots.forEachIndexed { i,p -> drawCircle(if(i==selected) Color.White else ink,5.dp.toPx(),at(p)) }
        }
    }
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        TextButton(onClick={ numeric=true }) { Text("节点数值") }
        TextButton(enabled=selected in 1 until knots.lastIndex,onClick={
            write(knots.filterIndexed { index,_ -> index!=selected },true);selected=0
        }) { Text("删除节点") }
        TextButton(onClick={ write(Pros.identity,true); selected=0 }) { Text("重置通道") }
        TextButton(onClick={
            model.update(model.edits.copy(pro=model.edits.pro.copy(curves=emptyMap())))
            model.finishEdit(); selected=0
        }) { Text("重置全部") }
    }
    if(numeric) {
        val p=knots[selected.coerceIn(knots.indices)]
        var x by remember { mutableStateOf(p.x.decimals(3)) }
        var y by remember { mutableStateOf(p.y.decimals(3)) }
        val nx=x.toFloatOrNull()?.takeIf { it in 0f..1f }
        val ny=y.toFloatOrNull()?.takeIf { it in 0f..1f }
        AlertDialog(onDismissRequest={numeric=false},title={Text("曲线坐标 0–1")},text={
            Column {
                OutlinedTextField(x,{x=it},label={Text("输入")},singleLine=true)
                OutlinedTextField(y,{y=it},label={Text("输出")},singleLine=true)
            }
        },confirmButton={TextButton(enabled=nx!=null&&ny!=null,onClick={
            if(nx!=null&&ny!=null) move(selected,nx,ny,true)
            numeric=false
        }){Text("应用")}})
    }
}

private val hues=listOf("红","橙","黄","绿","青","蓝","紫","洋红")

@Composable
internal fun MixerPanel(model: EditorModel, monochrome: Boolean) {
    var band by remember { mutableIntStateOf(0) }
    Options(hues,band){band=it}
    if(monochrome) {
        val p=model.edits.pro
        Row {
            Switch(p[Control.Mono]>0f,{ value ->
                model.update(model.edits.copy(pro=model.edits.pro.set(Control.Mono,if(value) 1f else 0f)))
                model.finishEdit()
            })
            Text("黑白",Modifier.padding(10.dp))
        }
        EditSlider("灰度贡献",p.mono[band]?:0f,-1f..1f,!model.busy,"",{
            val v=model.edits
            model.update(v.copy(pro=v.pro.copy(mono=v.pro.mono.putValue(band,it))))
        },model::finishEdit)
    } else for ((index,label) in listOf("色相","饱和度","明度").withIndex()) {
        val key=band*3+index
        EditSlider(label,model.edits.pro.hsl[key]?:0f,-1f..1f,!model.busy,"",{
            val v=model.edits
            model.update(v.copy(pro=v.pro.copy(hsl=v.pro.hsl.putValue(key,it))))
        },model::finishEdit)
    }
}

private fun Map<Int,Float>.putValue(key:Int,value:Float) = if(value==0f) this-key else this+(key to value)

@Composable
internal fun GradePanel(model:EditorModel) {
    var index by remember { mutableIntStateOf(0) }
    var triple by remember { mutableStateOf(false) }
    var hueLocked by remember { mutableStateOf(false) }
    var saturationLocked by remember { mutableStateOf(false) }
    val names=listOf("阴影","中间调","高光","全局")
    fun change(i:Int,h:Float,s:Float) {
        val e=model.edits
        var m=e.pro.wheels
        if(!hueLocked) m=m.putValue(i*3,h)
        if(!saturationLocked) m=m.putValue(i*3+1,s)
        model.update(e.copy(pro=e.pro.copy(wheels=m)))
    }
    Options(names,index){index=it}
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        FilterChip(triple,{triple=!triple},{Text("三向")})
        FilterChip(hueLocked,{hueLocked=!hueLocked},{Text("锁定色相")})
        FilterChip(saturationLocked,{saturationLocked=!saturationLocked},{Text("锁定饱和度")})
    }
    if(triple) Row(Modifier.fillMaxWidth()) {
        for(i in 0..2) Column(Modifier.weight(1f)) {
            Text(names[i])
            Wheel(Modifier.fillMaxWidth().aspectRatio(1f),model.edits.pro.wheels[i*3]?:0f,
                model.edits.pro.wheels[i*3+1]?:0f,{ h,s -> index=i;change(i,h,s) },model::finishEdit)
        }
    } else Wheel(Modifier.size(146.dp),model.edits.pro.wheels[index*3]?:0f,model.edits.pro.wheels[index*3+1]?:0f,
        {h,s->change(index,h,s)},model::finishEdit)
    val key=index*3
    for ((j,label) in listOf("色相","饱和度","亮度").withIndex()) {
        val range=when(j){0->0f..359f;1->0f..1f;else->-1f..1f}
        EditSlider(label,model.edits.pro.wheels[key+j]?:0f,range,!model.busy,if(j==0)"°" else "",{
            val e=model.edits
            model.update(e.copy(pro=e.pro.copy(wheels=e.pro.wheels.putValue(key+j,it))))
        },model::finishEdit)
    }
    TextButton(onClick={
        val e=model.edits
        model.update(e.copy(pro=e.pro.copy(wheels=e.pro.wheels-(key..key+2).toSet())))
        model.finishEdit()
    }) { Text("重置当前色轮") }
    ControlList(model,listOf(Control.GradeBlend,Control.GradeBalance,Control.SkinProtection,Control.HighlightProtection))
}

@Composable
private fun Wheel(modifier:Modifier,hue:Float,saturation:Float,change:(Float,Float)->Unit,finish:()->Unit) {
    val onChange by rememberUpdatedState(change)
    val onFinish by rememberUpdatedState(finish)
    val colors=remember { (0..12).map { Color.hsv((it*30%360).toFloat(),1f,.82f) } }
    Canvas(modifier.padding(6.dp).semantics { contentDescription="可拖动摄影色轮" }
        .pointerInput(Unit) {
            fun set(p:Offset) {
                val x=p.x-size.width*.5f
                val y=p.y-size.height*.5f
                val degrees=((atan2(y,x)*180f/Math.PI.toFloat()+360f)%360f).coerceAtMost(359f)
                onChange(degrees,(hypot(x,y)/(minOf(size.width,size.height)*.5f)).coerceIn(0f,1f))
            }
            detectDragGestures(onDragStart={set(it)},onDragEnd={onFinish()},onDragCancel={onFinish()}){ change,_ ->
                change.consume();set(change.position)
            }
        }.pointerInput(Unit) {
            detectTapGestures { p->
                val x=p.x-size.width*.5f
                val y=p.y-size.height*.5f
                onChange(((atan2(y,x)*180f/Math.PI.toFloat()+360f)%360f).coerceAtMost(359f),
                    (hypot(x,y)/(minOf(size.width,size.height)*.5f)).coerceIn(0f,1f))
                onFinish()
            }
        }) {
        val angle=hue*Math.PI.toFloat()/180f
        val r=size.minDimension*.5f
        drawCircle(Brush.sweepGradient(colors,center),r)
        drawCircle(Brush.radialGradient(listOf(Color(0xffa3a3a3),Color.Transparent),center,r),r)
        val handle=center+Offset(cos(angle),sin(angle))*(saturation*r)
        drawCircle(Color.Black,8.dp.toPx(),handle)
        drawCircle(Color.White,5.dp.toPx(),handle)
    }
}

@Composable
internal fun SmartPanel(model: EditorModel) {
    var mode by remember { mutableIntStateOf(0) }
    var strength by remember { mutableFloatStateOf(1f) }
    var light by remember { mutableStateOf(true) }
    var color by remember { mutableStateOf(true) }
    var effects by remember { mutableStateOf(true) }
    val enabled = !model.autoAnalyzing && !model.busy
    fun apply() = model.applyAuto(SmartMode.entries[mode], strength, light, color, effects, reuseBaseline = true)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        SmartMode.entries.forEachIndexed { index, choice ->
            FilterChip(mode == index, { mode = index; apply() }, label = { Text(choice.title) }, enabled = enabled)
        }
    }
    EditSlider("强度", strength, 0f..1f, enabled, "", { strength = it }, ::apply, 1f)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(light, { light = !light; apply() }, { Text("光线") }, enabled = enabled)
        FilterChip(color, { color = !color; apply() }, { Text("白平衡与色彩") }, enabled = enabled)
        FilterChip(effects, { effects = !effects; apply() }, { Text("效果与细节") }, enabled = enabled)
    }
    Text("曝光 ${model.edits.ev.decimals()} EV · 色温 ${model.edits.warmth.decimals()} · 高光 ${model.edits.highlights.decimals()}",
        style = MaterialTheme.typography.bodySmall)
    val stats = rememberStats(model.proxy, model.edits)
    if (stats != null) Histogram(stats)
}
