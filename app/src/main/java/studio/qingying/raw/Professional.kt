package studio.qingying.raw

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

internal enum class Control(val title: String, val min: Float = -1f, val max: Float = 1f, val neutral: Float = 0f) {
    Whites("白色色阶"), Blacks("黑色色阶"), Compression("动态范围压缩"),
    ToneShadows("参数曲线 · 阴影"), ToneDarks("参数曲线 · 暗调"), ToneLights("参数曲线 · 亮调"), ToneHighlights("参数曲线 · 高光"),
    Saturation("饱和度"), Vibrance("自然饱和度"), Mono("黑白", 0f, 1f),
    GradeBlend("色轮混合", 0f, 1f, .5f), GradeBalance("色轮平衡"),
    SkinProtection("肤色保护", 0f, 1f, .35f), HighlightProtection("高光保护", 0f, 1f, .4f),
    Texture("纹理"), Clarity("清晰度"), Dehaze("去朦胧"),
    Vignette("暗角"), Midpoint("暗角中点", 0f, 1f, .45f), Roundness("暗角圆度"),
    Feather("暗角羽化", .05f, 1f, .6f), VignetteProtect("暗角高光保护", 0f, 1f, .25f),
    Grain("颗粒数量", 0f), GrainSize("颗粒大小", 0f, 1f, .25f), Roughness("颗粒粗糙度", 0f, 1f, .5f),
    GrainColor("颗粒色彩", 0f), GrainShadow("暗部颗粒", 0f, 1f, .8f), GrainMid("中间调颗粒", 0f, 1f, .8f),
    GrainLight("高光颗粒", 0f, 1f, .35f), GrainSeed("颗粒种子", 0f, 9999f, 173f),
    SoftLight("柔光", 0f), Bloom("Bloom", 0f), Halation("胶片光晕", 0f), Fade("褪色", 0f), SoftFocus("柔焦", 0f),
    Sharpen("锐化数量", 0f), Radius("锐化半径", .1f, 1f, .33f), Detail("锐化细节", 0f, 1f, .5f),
    SharpenMask("锐化蒙版", 0f, 1f, .3f), EdgeProtection("锐化边缘保护", 0f, 1f, .5f),
    Denoise("亮度降噪", 0f), NoiseDetail("亮度细节", 0f, 1f, .5f), NoiseContrast("亮度对比度", 0f, 1f, .5f),
    ChromaNoise("色彩降噪", 0f), ChromaDetail("色彩细节", 0f, 1f, .5f), ChromaSmooth("色彩平滑度", 0f, 1f, .5f),
    PointHue("点颜色 · 色相", 0f, 359f), PointWidth("点颜色 · 范围", .05f, 1f, .25f),
    PointSoft("点颜色 · 柔和度", .02f, 1f, .5f), PointSat("点颜色 · 色度"),
    PointShift("点颜色 · 色相偏移"), PointLight("点颜色 · 明度"),
    PointChroma("点颜色 · 目标色度", 0f, 1f, .35f), PointLuma("点颜色 · 目标明度", 0f, 1f, .5f),
    PointExclude("点颜色 · 反选", 0f, 1f)
}

data class CurvePoint(val x: Float, val y: Float)

data class Pros(
    val values: Map<String, Float> = emptyMap(),
    val curves: Map<Int, List<CurvePoint>> = emptyMap(),
    val hsl: Map<Int, Float> = emptyMap(),
    val wheels: Map<Int, Float> = emptyMap(),
    val mono: Map<Int, Float> = emptyMap(),
    val lut: CubeLut? = null,
    val lutAmount: Float = 1f
) {
    internal operator fun get(control: Control) = values[control.name] ?: control.neutral
    internal fun set(control: Control, value: Float): Pros {
        val v = value.coerceIn(control.min, control.max)
        return copy(values = if (v == control.neutral) values - control.name else values + (control.name to v))
    }
    internal fun json(): JSONObject = JSONObject().apply {
        put("values", JSONObject(values))
        put("hsl", JSONObject(hsl.mapKeys { it.key.toString() }))
        put("wheels", JSONObject(wheels.mapKeys { it.key.toString() }))
        put("mono", JSONObject(mono.mapKeys { it.key.toString() }))
        lut?.let { put("lut",it.json());put("lutAmount",lutAmount.toDouble()) }
        put("curves", JSONObject().apply {
            for ((i, knots) in curves) put(i.toString(), JSONArray().apply {
                for (k in knots) put(JSONArray().put(k.x.toDouble()).put(k.y.toDouble()))
            })
        })
    }

    internal fun renderPayload(force: Boolean = false): FloatArray? {
        if (!force && this == Pros()) return null
        val n = Control.entries.size
        val start = n + 44 + 5 * 256
        return FloatArray(start + 8 + (lut?.samples?.size ?: 0)).also { packet ->
            lut?.let { cube ->
                packet[start] = cube.size.toFloat()
                packet[start+1] = lutAmount
                for(i in 0..2) { packet[start+2+i] = cube.domainMin[i]; packet[start+5+i] = cube.domainMax[i] }
                for(i in cube.samples.indices) packet[start+8+i] = cube.samples[i]
            }
            for (control in Control.entries) packet[control.ordinal] = this[control]
            hsl.forEach { (i,v) -> if (i in 0..23) packet[n + i] = v }
            wheels.forEach { (i,v) -> if (i in 0..11) packet[n + 24 + i] = v }
            mono.forEach { (i,v) -> if (i in 0..7) packet[n + 36 + i] = v }
            for (channel in 0..4) {
                val knots = curves[channel] ?: identity
                var i = 0
                for (j in 0..255) {
                    val x = j / 255f
                    while (i < knots.lastIndex - 1 && x > knots[i + 1].x) i++
                    val a = knots[i]
                    val b = knots[i + 1]
                    val t = ((x - a.x) / max(.00001f, b.x - a.x)).coerceIn(0f, 1f)
                    packet[n + 44 + channel * 256 + j] = a.y + (b.y - a.y) * t
                }
            }
        }
    }

    companion object {
        internal val identity = listOf(CurvePoint(0f, 0f), CurvePoint(1f, 1f))

        internal fun read(src: JSONObject?): Pros {
            if (src == null) return Pros()
            fun indexMap(key: String, count: Int, maxValue: (Int) -> Float = { 1f }): Map<Int, Float> {
                val data = src.optJSONObject(key) ?: return emptyMap()
                return (0 until count).mapNotNull { i ->
                    val v = data.optDouble(i.toString()).toFloat()
                    if (v.isFinite() && v in -1f..maxValue(i) && v != 0f) i to v else null
                }.toMap()
            }
            val raw = src.optJSONObject("values")
            val values = Control.entries.mapNotNull { c ->
                val v = raw?.optDouble(c.name)?.toFloat()
                if (v != null && v.isFinite() && v in c.min..c.max && v != c.neutral) c.name to v else null
            }.toMap()
            val curveMap = (0..4).mapNotNull { i ->
                val data = src.optJSONObject("curves")?.optJSONArray(i.toString()) ?: return@mapNotNull null
                if (data.length() !in 2..16) return@mapNotNull null
                val knots = (0 until data.length()).mapNotNull { j ->
                    val xy = data.optJSONArray(j) ?: return@mapNotNull null
                    val x = xy.optDouble(0).toFloat()
                    val y = xy.optDouble(1).toFloat()
                    if (x in 0f..1f && y in 0f..1f) CurvePoint(x,y) else null
                }
                if (knots.size == data.length() && knots.first().x == 0f && knots.last().x == 1f &&
                    knots.zipWithNext().all { (a,b) -> b.x - a.x >= .005f } && knots != identity) i to knots else null
            }.toMap()
            return Pros(values, curveMap, indexMap("hsl", 24),
                indexMap("wheels", 12) { if (it % 3 == 0) 359f else 1f }, indexMap("mono", 8),
                CubeLut.read(src.optJSONObject("lut")),src.optDouble("lutAmount",1.0).toFloat().coerceIn(0f,1f))
        }
    }
}
