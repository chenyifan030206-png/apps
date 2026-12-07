package studio.qingying.raw

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
internal fun PresetPanel(model:EditorModel) {
    val all = model.savedPresets + Presets.builtIn
    val categories=listOf("全部","收藏")+all.map { it.category }.distinct()
    var category by remember { mutableStateOf("全部") }
    var id by remember { mutableStateOf<String?>(null) }
    var amount by remember { mutableFloatStateOf(1f) }
    var light by remember { mutableStateOf(true) }
    var color by remember { mutableStateOf(true) }
    var effects by remember { mutableStateOf(true) }
    var dialog by remember { mutableStateOf<String?>(null) }
    var sharing by remember { mutableStateOf<Preset?>(null) }
    val chosen=all.firstOrNull { it.id==id }
    val proposed=chosen?.let { Presets.apply(model.edits,it,amount,light,color,effects) }
    val source=model.proxy
    val visible=all.filter { category=="全部" || (category=="收藏" && it.id in model.favorites) || category==it.category }
    val importer=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(model::importPreset) }
    val exporter=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val preset=sharing
        if(uri!=null && preset!=null) model.exportPreset(uri,preset)
        sharing=null
    }
    LaunchedEffect(proposed) { delay(85); model.preview(proposed) }
    DisposableEffect(Unit) { onDispose { model.preview(null) } }
    Options(categories,categories.indexOf(category).coerceAtLeast(0)){category=categories[it]}
    LazyRow(horizontalArrangement=Arrangement.spacedBy(10.dp)) {
        items(visible,key={it.id}) { preset ->
            val bitmap by produceState<Bitmap?>(null,source,preset) {
                value=withContext(Dispatchers.Default){
                    source?.reduced(92)?.let { Presets.apply(Edits(),preset,1f,true,true,true).professionalPreview(it) }
                }
            }
            Column(Modifier.width(104.dp).clickable { id=preset.id }) {
                bitmap?.let {
                    Image(it.asImageBitmap(),preset.name,Modifier.fillMaxWidth().height(66.dp),contentScale=ContentScale.Crop)
                }
                Text((if(preset.id==id) "✓ " else "") + preset.name,maxLines=1)
            }
        }
    }
    EditSlider("预设强度",amount,0f..1.5f,true,"",{amount=it},{},1f)
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        FilterChip(light,{light=!light},{Text("光线与曲线")})
        FilterChip(color,{color=!color},{Text("色彩")})
        FilterChip(effects,{effects=!effects},{Text("效果与细节")})
    }
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        Button(enabled=proposed!=null && !model.busy,onClick={
            if(proposed!=null) { model.update(proposed); model.finishEdit(); id=null; model.preview(null) }
        }) { Text("应用") }
        TextButton(onClick={id=null;model.preview(null)}) { Text("取消预览") }
        TextButton(onClick={dialog="save"}) { Text("保存调整") }
        TextButton(onClick={importer.launch(arrayOf("*/*"))}) { Text("导入 LUT / XMP") }
    }
    if(chosen!=null) Row(Modifier.horizontalScroll(rememberScrollState())) {
        TextButton(onClick={model.favorite(chosen.id)}){Text(if(chosen.id in model.favorites)"取消收藏" else "收藏")}
        TextButton(onClick={dialog="copy"}){Text("复制预设")}
        if(model.savedPresets.any { it.id==chosen.id }) {
            TextButton(onClick={dialog="rename"}){Text("重命名")}
            TextButton(onClick={model.deletePreset(chosen.id);id=null}){Text("删除")}
        }
        TextButton(onClick={sharing=chosen; exporter.launch(chosen.name+".qingying.json")}){Text("导出预设")}
    }
    val action=dialog
    if(action!=null){
        var name by remember(action) {mutableStateOf(if(action=="save")"" else chosen?.name.orEmpty())}
        var group by remember(action) {mutableStateOf(chosen?.category ?: "我的预设")}
        AlertDialog(onDismissRequest={dialog=null},title={Text(when(action){"copy"->"复制预设";"rename"->"修改预设";else->"保存当前调整"})},
            text={Column{
                OutlinedTextField(name,{name=it},label={Text("名称")},singleLine=true)
                OutlinedTextField(group,{group=it},label={Text("分类")},singleLine=true)
            }},confirmButton={TextButton(enabled=name.isNotBlank()&&group.isNotBlank(),onClick={
                when(action){
                    "rename" -> if(chosen!=null)model.savePreset(name,group,chosen.edit,chosen.id)
                    "copy" -> if(chosen!=null)model.savePreset(name,group,chosen.edit)
                    else -> model.savePreset(name,group)
                }
                dialog=null
            }){Text("保存")}},dismissButton={TextButton(onClick={dialog=null}){Text("取消")}})
    }
}

@Composable
internal fun VersionPanel(model:EditorModel) {
    var showName by remember { mutableStateOf(false) }
    var showPaste by remember { mutableStateOf(false) }
    Row(Modifier.horizontalScroll(rememberScrollState())){
        TextButton(onClick={showName=true}){Text("保存版本")}
        TextButton(onClick=model::copySettings){Text("复制参数")}
        TextButton(enabled=model.copiedSettings!=null,onClick={showPaste=true}){Text("选择性粘贴")}
    }
    model.versions.forEachIndexed { i, (name,edit)->
        Row{
            TextButton(onClick={model.update(edit);model.finishEdit()}){Text(name)}
            TextButton(onClick={model.removeVersion(i)}){Text("删除")}
        }
    }
    if(showName){
        var name by remember { mutableStateOf("版本 ${model.versions.size+1}") }
        AlertDialog(onDismissRequest={showName=false},title={Text("保存版本")},text={
            OutlinedTextField(name,{name=it},label={Text("名称")},singleLine=true)
        },confirmButton={TextButton(enabled=name.isNotBlank(),onClick={model.captureVersion(name);showName=false}){Text("保存")}},
            dismissButton={TextButton(onClick={showName=false}){Text("取消")}})
    }
    if(showPaste){
        var light by remember {mutableStateOf(true)}
        var colors by remember {mutableStateOf(true)}
        var effects by remember {mutableStateOf(true)}
        AlertDialog(onDismissRequest={showPaste=false},title={Text("粘贴编辑参数")},text={
            Column{
                Row{Checkbox(light,{light=it});Text("光线和曲线",Modifier.padding(top=12.dp))}
                Row{Checkbox(colors,{colors=it});Text("颜色和色轮",Modifier.padding(top=12.dp))}
                Row{Checkbox(effects,{effects=it});Text("效果和细节",Modifier.padding(top=12.dp))}
            }
        },confirmButton={TextButton(onClick={model.pasteSettings(light,colors,effects); showPaste=false}){Text("粘贴")}},
            dismissButton={TextButton(onClick={showPaste=false}){Text("取消")}})
    }
}
