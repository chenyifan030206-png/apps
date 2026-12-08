package studio.qingying.raw

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

internal enum class OverlayPolicy(val title: String) {
    Auto("自动覆盖"), Always("始终覆盖"), Off("关闭覆盖")
}

internal enum class MaskInteraction { Selecting, EditingShape, Adjusting, Inspecting }

internal enum class PhotoTool(val label: String) {
    MaskBrush("在照片上绘制一笔"), MaskPolygon("按轮廓拖动，抬手闭合"),
    RepairClone("先点目标，再点取样位置"), RepairHeal("先点目标，再点取样位置"),
    WhiteBalance("点选中性灰或白色区域"), PointColor("点选照片上的颜色"),
    MaskColor("点选蒙版颜色"), AutoHeal("点选需要修复的污点")
}

@Composable
internal fun LocalPanel(model: EditorModel, repairs: Boolean) {
    val masks = model.edits.masks
    val visible = masks.filter { layer -> layer.shapes.any { it.type.repair == repairs } }
    val selected = visible.find { it.id == model.selectedMask } ?: visible.lastOrNull()
    val types = if (repairs) listOf(ShapeType.Clone, ShapeType.Heal) else ShapeType.entries.take(6)
    var rename by remember(selected?.id) { mutableStateOf<String?>(null) }
    var shapeIndex by remember(selected?.id) { mutableIntStateOf(0) }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (type in types) AssistChip(onClick = {
            model.addMask(type)
            shapeIndex = 0
        }, label = { Text("+ ${type.title}") }, enabled = masks.size < 24)
    }
    if (!repairs) {
        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            for(label in PersonRegion.entries) AssistChip(onClick={model.segmentPerson(label)},enabled=!model.busy&&masks.size<24,
                label={Text(label.title)})
        }
    }
    if (repairs) TextButton(enabled=masks.size<24,onClick={model.addMask(ShapeType.Heal,true)}) { Text("点选污点 · 自动取样") }
    if (visible.isEmpty()) return
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (layer in visible) FilterChip(layer.id == selected?.id, {
            model.photoTool = null
            if (repairs) model.selectedMask = layer.id else model.inspectMask(layer.id)
        }, label = { Text(layer.name) })
    }
    selected ?: return
    fun edit(f: (MaskLayer) -> MaskLayer) = model.changeMask(selected.id, f)
    fun done() = model.finishEdit()
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        TextButton(onClick = { edit { it.copy(visible = !it.visible) }; done() }) { Text(if (selected.visible) "隐藏" else "显示") }
        if (!repairs) {
            var policyMenu by remember { mutableStateOf(false) }
            val overlayVisible = model.effectiveOverlayMask() == selected.id
            TextButton(onClick = {
                if (overlayVisible) model.overlayMask = null
                else if (model.overlayPolicy == OverlayPolicy.Off) model.setMaskOverlayPolicy(OverlayPolicy.Auto)
                else model.inspectMask(selected.id, MaskInteraction.Inspecting)
            }) { Text(if (overlayVisible) "隐藏覆盖" else "显示覆盖") }
            Box {
                TextButton(onClick = { policyMenu = true }) { Text(model.overlayPolicy.title) }
                DropdownMenu(policyMenu, { policyMenu = false }) {
                    for (policy in OverlayPolicy.entries) DropdownMenuItem(text = { Text(policy.title) }, onClick = {
                        policyMenu = false
                        model.setMaskOverlayPolicy(policy)
                    })
                }
            }
            TextButton(onClick = { model.inspectMask(selected.id, MaskInteraction.EditingShape); edit { it.copy(inverted = !it.inverted) }; done() }) { Text(if (selected.inverted) "取消反相" else "反相") }
        }
        TextButton(onClick = { rename = selected.name }) { Text("重命名") }
        TextButton(enabled = masks.size < 24, onClick = { model.duplicateMask(selected.id) }) { Text("复制") }
        TextButton(onClick = { model.deleteMask(selected.id) }) { Text("删除") }
    }
    rename?.let { input ->
        AlertDialog(onDismissRequest = { rename = null }, title = { Text("重命名") },
            text = { OutlinedTextField(input, { rename = it }, singleLine = true) },
            confirmButton = { TextButton(enabled = input.isNotBlank(), onClick = {
                edit { it.copy(name = input.trim().take(60)) }; done(); rename = null
            }) { Text("保存") } },
            dismissButton = { TextButton(onClick = { rename = null }) { Text("取消") } })
    }
    EditSlider("不透明度", selected.opacity, 0f..1f, true, "", { value -> model.adjustMaskEffect(selected.id) { it.copy(opacity = value) } }, ::done, 1f)
    if (!repairs) {
        TextButton(enabled=selected.controls.isNotEmpty(),onClick={model.adjustMaskEffect(selected.id) { it.copy(controls=emptyMap()) };done()}) {Text("重置局部调整")}
        EditSlider("扩张/收缩", selected.expansion, -.2f.. .2f, true, "", { value -> model.inspectMask(selected.id, MaskInteraction.EditingShape); edit { it.copy(expansion = value) } }, ::done)
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            TextButton(enabled=selected.shapes.size<24,onClick={
                shapeIndex=selected.shapes.size
                model.addShape(selected.id,ShapeType.Brush,ShapeOp.Subtract)
            }) {Text("橡皮擦")}
            for (type in types) TextButton(enabled = selected.shapes.size < 24, onClick = {
                shapeIndex = selected.shapes.size
                model.addShape(selected.id, type)
            }) { Text("添加${type.title}") }
        }
    }
    val index = shapeIndex.coerceAtMost(selected.shapes.lastIndex)
    val shape = selected.shapes.getOrNull(index)
    if (shape != null) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for ((i, s) in selected.shapes.withIndex()) FilterChip(i == index, { shapeIndex = i; model.photoTool = null; if (!repairs) model.inspectMask(selected.id) }, label = { Text("${i+1} ${s.type.title}") })
        }
        fun editShape(f: (MaskShape) -> MaskShape) = model.changeShape(selected.id,index,f)
        if (!repairs && index > 0) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (op in ShapeOp.entries) FilterChip(shape.op == op, { editShape { it.copy(op = op) }; done() }, label = { Text(op.title) })
                TextButton(onClick = { edit { it.copy(shapes = it.shapes.filterIndexed { i, _ -> i != index }) }; done() }) { Text("移除") }
            }
        }
        EditSlider("羽化", shape.feather, 0f..1f, true, "", { value -> editShape { it.copy(feather = value) } }, ::done, .35f)
        val tool = toolFor(shape.type)
        if (tool != null) TextButton(onClick = { model.selectPhotoTool(tool, selected.id, index) }) { Text(tool.label) }
        val captions = when (shape.type) {
            ShapeType.Radial -> listOf("中心 X", "中心 Y", "横向半径", "纵向半径")
            ShapeType.Linear -> listOf("起点 X", "起点 Y", "终点 X", "终点 Y")
            ShapeType.Luminance -> listOf("最低亮度", "最高亮度")
            ShapeType.Color -> listOf("中心色相", "色相范围")
            ShapeType.Brush -> listOf("画笔半径")
            ShapeType.Polygon,ShapeType.AiPerson -> emptyList()
            else -> listOf("目标 X", "目标 Y", "取样 X", "取样 Y")
        }
        for ((i, label) in captions.withIndex()) {
            val range = if (shape.type == ShapeType.Brush) .004f.. .2f else 0f..1f
            EditSlider(label, listOf(shape.a,shape.b,shape.c,shape.d)[i], range, true, "",
                { v -> editShape { s -> when (i) { 0 -> s.copy(a=v); 1 -> s.copy(b=v); 2 -> s.copy(c=v); else -> s.copy(d=v) } } },
                ::done, if (shape.type == ShapeType.Brush) .05f else .5f)
        }
        if (repairs) EditSlider("半径", shape.points.firstOrNull()?.x ?: .04f, .004f.. .2f, true, "",
            { value -> editShape { it.copy(points = listOf(CurvePoint(value,0f))) } }, ::done, .04f)
    }
    if (!repairs) for (control in LocalControl.entries) {
        val range = if (control == LocalControl.Exposure) -2f..2f else -1f..1f
        EditSlider(control.title, selected[control], range, true, "", { value -> model.adjustMaskEffect(selected.id) { it.set(control, value) } }, ::done)
    }
}

internal fun toolFor(type: ShapeType) = when (type) {
    ShapeType.Color -> PhotoTool.MaskColor
    ShapeType.Brush -> PhotoTool.MaskBrush
    ShapeType.Polygon -> PhotoTool.MaskPolygon
    ShapeType.Clone -> PhotoTool.RepairClone
    ShapeType.Heal -> PhotoTool.RepairHeal
    else -> null
}

@Composable
internal fun GeometryPanel(model: EditorModel) {
    val e = model.edits
    val g = e.geometry
    fun update(f: (Geometry) -> Geometry) = model.update(model.edits.copy(geometry = f(model.edits.geometry)))
    fun commit(f: (Geometry) -> Geometry) { update(f); model.finishEdit() }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf("原始", "1:1", "4:5", "16:9").forEachIndexed { index, name ->
            FilterChip(e.crop == index, { model.update(e.copy(crop = index)); model.finishEdit() }, label = { Text(name) })
        }
    }
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        TextButton(onClick = { commit { it.copy(turns = (it.turns+3) and 3) } }) { Text("左转") }
        TextButton(onClick = { commit { it.copy(turns = (it.turns+1) and 3) } }) { Text("右转") }
        TextButton(onClick = { commit { it.copy(flipX = !it.flipX) } }) { Text("水平翻转") }
        TextButton(onClick = { commit { it.copy(flipY = !it.flipY) } }) { Text("垂直翻转") }
    }
    EditSlider("拉直", g.angle, -45f..45f, true, "°", { v -> update { it.copy(angle=v) } }, model::finishEdit)
    EditSlider("左边界", g.left, 0f..(g.right-.08f).coerceAtLeast(.01f), true, "", { v -> update { it.copy(left=v) } }, model::finishEdit)
    EditSlider("右边界", g.right, (g.left+.08f).coerceAtMost(.99f)..1f, true, "", { v -> update { it.copy(right=v) } }, model::finishEdit, 1f)
    EditSlider("上边界", g.top, 0f..(g.bottom-.08f).coerceAtLeast(.01f), true, "", { v -> update { it.copy(top=v) } }, model::finishEdit)
    EditSlider("下边界", g.bottom, (g.top+.08f).coerceAtMost(.99f)..1f, true, "", { v -> update { it.copy(bottom=v) } }, model::finishEdit, 1f)
    EditSlider("水平透视", g.perspectiveX, -1f..1f, true, "", { v -> update { it.copy(perspectiveX=v) } }, model::finishEdit)
    EditSlider("垂直透视", g.perspectiveY, -1f..1f, true, "", { v -> update { it.copy(perspectiveY=v) } }, model::finishEdit)
    EditSlider("径向畸变", g.radial, -1f..1f, true, "", { v -> update { it.copy(radial=v) } }, model::finishEdit)
    TextButton(onClick = { model.update(e.copy(crop=0,geometry=Geometry())); model.finishEdit() }) { Text("重置几何") }
}
