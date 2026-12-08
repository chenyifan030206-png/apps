package studio.qingying.raw

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun ToolContent(model: EditorModel, page: Int) {
    val e = model.edits
    fun commit(edits: Edits) {
        model.update(edits)
        model.finishEdit()
    }
    when (page) {
        0 -> SmartPanel(model)
        6 -> PresetPanel(model)
        7 -> VersionPanel(model)
        8 -> LocalPanel(model,false)
        9 -> LocalPanel(model,true)
        10 -> StylePanel(model)
        1 -> {
            EditSlider("曝光", e.ev, -5f..5f, !model.busy, " EV", { model.update(model.edits.copy(ev = it)) }, model::finishEdit)
            EditSlider("对比度", e.contrast, -1f..1f, !model.busy, "", { model.update(model.edits.copy(contrast = it)) }, model::finishEdit)
            EditSlider("高光", e.highlights, -1f..1f, !model.busy, "", { model.update(model.edits.copy(highlights = it)) }, model::finishEdit)
            EditSlider("阴影", e.shadows, -1f..1f, !model.busy, "", { model.update(model.edits.copy(shadows = it)) }, model::finishEdit)
            ControlList(model,listOf(Control.Whites,Control.Blacks))
        }
        11 -> CurvesPanel(model)
        12 -> ControlList(model,listOf(Control.Compression,Control.ToneShadows,Control.ToneDarks,Control.ToneLights,Control.ToneHighlights))
        2 -> {
            var sub by rememberSaveable { mutableIntStateOf(0) }
            Options(listOf("基础颜色","色彩混合","点颜色","色彩分级","黑白混合器"),sub){sub=it}
            when(sub) {
                0 -> {
                    EditSlider("色温", e.warmth, -1f..1f, !model.busy, "", { model.update(model.edits.copy(warmth = it)) }, model::finishEdit)
                    EditSlider("色调", e.tint, -1f..1f, !model.busy, "", { model.update(model.edits.copy(tint = it)) }, model::finishEdit)
                    val stats=rememberStats(model.proxy,Edits())
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        TextButton(enabled=stats!=null,onClick={ if(stats!=null) {
                            val auto=SmartAdjustEngine.propose(stats,SmartMode.Natural)
                            commit(model.edits.copy(warmth=auto.warmth,tint=auto.tint))
                        } }) { Text("自动白平衡") }
                        TextButton(onClick={commit(model.edits.copy(warmth=0f,tint=0f))}) { Text("拍摄时白平衡") }
                        TextButton(onClick={model.selectPhotoTool(PhotoTool.WhiteBalance)}) { Text("白平衡取样") }
                    }
                    ControlList(model,listOf(Control.Vibrance,Control.Saturation))
                    model.proxy?.let { Text(if (it.camera.isBlank()) model.inputFormat else "${it.camera} · ISO ${it.iso.toInt()}",
                        Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall) }
                }
                1 -> MixerPanel(model,false)
                2 -> {
                    TextButton(onClick={model.selectPhotoTool(PhotoTool.PointColor)}) { Text("从照片取色") }
                    ControlList(model,listOf(Control.PointHue,Control.PointChroma,Control.PointLuma,Control.PointWidth,Control.PointSoft,Control.PointShift,Control.PointSat,Control.PointLight,Control.PointExclude))
                }
                3 -> GradePanel(model)
                4 -> MixerPanel(model,true)
            }
        }
        3 -> ControlList(model,listOf(Control.Texture,Control.Clarity,Control.Dehaze,Control.Vignette,Control.Midpoint,
            Control.Roundness,Control.Feather,Control.VignetteProtect,Control.Grain,Control.GrainSize,Control.Roughness,Control.GrainColor,
            Control.GrainShadow,Control.GrainMid,Control.GrainLight,Control.GrainSeed,Control.SoftLight,Control.Bloom,Control.Halation,Control.Fade,Control.SoftFocus))
        4 -> ControlList(model,listOf(Control.Sharpen,Control.Radius,Control.Detail,Control.SharpenMask,Control.EdgeProtection,
            Control.Denoise,Control.NoiseDetail,Control.NoiseContrast,Control.ChromaNoise,Control.ChromaDetail,Control.ChromaSmooth))
        5 -> GeometryPanel(model)
    }
}
