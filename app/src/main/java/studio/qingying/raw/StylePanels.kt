package studio.qingying.raw

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun StylePanel(model:EditorModel) {
    var page by remember { mutableIntStateOf(0) }
    val frame=model.proxy ?: return
    Options(listOf("参考图","摄影意图","组图匹配"),page) { model.preview(null);page=it }
    when(page) {
        0 -> ReferencePanel(model,frame)
        1 -> IntentPanel(model,frame)
        2 -> GroupMatchPanel(model)
    }
}

private data class StyleProtection(val amount:Float=.75f,val skin:Float=.65f,val structure:Float=.55f)

@Composable
private fun StyleControls(value:StyleProtection,change:(StyleProtection)->Unit) {
    EditSlider("匹配程度",value.amount,0f..1f,true,"",{change(value.copy(amount=it))},{},.75f)
    EditSlider("肤色保护",value.skin,0f..1f,true,"",{change(value.copy(skin=it))},{},.65f)
    EditSlider("明暗保护",value.structure,0f..1f,true,"",{change(value.copy(structure=it))},{},.55f)
}

@Composable
private fun ReferencePanel(model:EditorModel,frame:Proxy) {
    val load=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(model::loadReference) }
    val reference=model.reference
    var protection by remember { mutableStateOf(StyleProtection()) }
    Row {
        TextButton(onClick={load.launch(arrayOf("*/*"))},enabled=!model.busy) { Text("打开参考照片") }
        if(reference!=null) TextButton(onClick=model::clearReference) { Text("清除参考照片") }
    }
    if(reference==null) return
    val edits=model.edits
    val input by produceState<Pair<StyleStats,StyleStats>?>(null,frame,reference,edits) {
        value=withContext(Dispatchers.Default) {
            PhotoStyle.inspect(frame,edits) to PhotoStyle.inspect(reference.second,Edits())
        }
    }
    val output=input?.let { (source,target) -> PhotoStyle.match(edits,source,target,protection.amount,protection.skin,protection.structure) }
    val sample by produceState<Pair<Bitmap,Bitmap>?>(null,frame,reference,output) {
        val change=output
        if(change!=null) value=withContext(Dispatchers.Default) {
            change.professionalPreview(frame.reduced(256)) to Edits().professionalPreview(reference.second.reduced(256))
        }
    }
    sample?.let { (adjusted,target) ->
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            Column(Modifier.weight(1f)) {
                Image(adjusted.asImageBitmap(),"匹配后的当前照片",Modifier.fillMaxWidth().height(125.dp), contentScale=ContentScale.Fit)
                Text("预览")
            }
            Column(Modifier.weight(1f)) {
                Image(target.asImageBitmap(),"参考照片",Modifier.fillMaxWidth().height(125.dp),contentScale=ContentScale.Fit)
                Text(reference.first,maxLines=1)
            }
        }
    }
    StyleControls(protection) {protection=it}
    Button(enabled=output!=null&&output!=edits&&!model.busy,onClick={
        output?.let {model.update(it);model.finishEdit()}
    }) { Text("应用参考调色") }
}

@Composable
private fun IntentPanel(model:EditorModel,frame:Proxy) {
    val edits=model.edits
    var values by remember(edits){mutableStateOf<Map<IntentControl,Float>>(emptyMap())}
    val stats by produceState<StyleStats?>(null,frame,edits) {
        value=withContext(Dispatchers.Default){PhotoStyle.inspect(frame,edits)}
    }
    val result=stats?.let { PhotoStyle.intent(edits,it,values) }
    LaunchedEffect(result,edits) { model.preview(result?.takeIf {it!=edits}) }
    DisposableEffect(Unit) {onDispose {model.preview(null)}}
    for(control in IntentControl.entries) {
        val limits=if(control==IntentControl.Warm||control==IntentControl.Rich) -1f..1f else 0f..1f
        EditSlider(control.title,values[control]?:0f,limits,!model.busy,"",{values=values+(control to it)},{})
    }
    Row {
        Button(enabled=result!=null&&result!=edits&&!model.busy,onClick={
            result?.let {model.update(it);model.finishEdit()};values=emptyMap()
        }) { Text("应用调整") }
        TextButton(onClick={values=emptyMap()}) { Text("重置建议") }
    }
}

@Composable
private fun GroupMatchPanel(model:EditorModel) {
    var protection by remember { mutableStateOf(StyleProtection()) }
    var light by remember { mutableStateOf(true) }
    var color by remember { mutableStateOf(true) }
    val selection=rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        model.matchGroup(uris,protection.amount,protection.skin,protection.structure,light,color)
    }
    Text("基准照片 · ${model.title}",maxLines=1)
    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        FilterChip(light,{light=!light},label={Text("光线与影调")})
        FilterChip(color,{color=!color},label={Text("白平衡与颜色")})
    }
    StyleControls(protection) {protection=it}
    Button(enabled=!model.busy&&(light||color),onClick={selection.launch(arrayOf("*/*"))}) {
        Text("选择照片并匹配")
    }
}
