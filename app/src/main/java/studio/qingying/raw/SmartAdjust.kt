package studio.qingying.raw

import android.graphics.Color
import kotlin.math.abs
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min

internal enum class SmartMode(val title: String) {
    Natural("智能自然"), Professional("专业增强"), Portrait("人像优化"), Landscape("风光优化"),
    Night("夜景优化"), Cinema("电影调色")
}

internal data class PhotoStats(
    val rgb: Array<IntArray>, val luma: IntArray, val low: Float, val median: Float, val high: Float,
    val dark: Float, val clipped: Float, val saturation: Float, val castWarm: Float, val castTint: Float,
    val edges: Float, val noise: Float
)

internal fun Proxy.reduced(edge: Int): Proxy {
    if (max(width,height) <= edge) return this
    val step = max(width,height).toFloat()/edge
    val w = (width/step).toInt().coerceAtLeast(1)
    val h = (height/step).toInt().coerceAtLeast(1)
    val out = FloatArray(w*h*3)
    val opacity = alpha?.let { FloatArray(w*h) }
    for (y in 0 until h) for (x in 0 until w) {
        val sx = ((x+.5f)*width/w).toInt().coerceAtMost(width-1)
        val sy = ((y+.5f)*height/h).toInt().coerceAtMost(height-1)
        val i = y*w+x
        val j = sy*width+sx
        rgb.copyInto(out,i*3,j*3,j*3+3)
        if (opacity != null) opacity[i]=alpha[j]
    }
    return copy(width=w,height=h,rgb=out,alpha=opacity)
}

internal object SmartAdjustEngine {
    fun analyze(frame: Proxy, edits: Edits = Edits()): PhotoStats {
        val small = frame.reduced(130)
        val bitmap = if (edits.pro == Pros() && edits.crop == 0 && edits.geometry == Geometry() && edits.masks.isEmpty()) edits.cpuPreview(small) else edits.professionalPreview(small)
        val width = bitmap.width
        val height = bitmap.height
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels,0,width,0,0,width,height)
        bitmap.recycle()
        val channels = Array(3) { IntArray(64) }
        val histogram = IntArray(64)
        val lumaPixels = FloatArray(pixels.size)
        var saturation = 0f
        var warm = 0f
        var tint = 0f
        var castWeight = 0f
        var dark = 0
        var clipped = 0
        for ((i,p) in pixels.withIndex()) {
            val r = Color.red(p)
            val g = Color.green(p)
            val b = Color.blue(p)
            channels[0][r/4]++; channels[1][g/4]++; channels[2][b/4]++
            val y = (.2126f*r+.7152f*g+.0722f*b)/255f
            lumaPixels[i] = y
            histogram[(y*64).toInt().coerceIn(0,63)]++
            val span = (maxOf(r,g,b)-minOf(r,g,b))/255f
            saturation += span
            if (y < .16f) dark++
            if (maxOf(r,g,b)>250) clipped++
            if (y in .2f.. .86f && span < .22f) {
                val weight = (1f-span*4f).coerceAtLeast(0f)
                warm += weight*(r-b)/255f
                tint += weight*(g-(r+b)*.5f)/255f
                castWeight += weight
            }
        }
        var gradient = 0f
        var noise = 0f
        var flat = 0
        for (y in 1 until height-1) for(x in 1 until width-1) {
            val i=y*width+x
            val cross = (lumaPixels[i-1]+lumaPixels[i+1]+lumaPixels[i-width]+lumaPixels[i+width])*.25f
            val edge = abs(lumaPixels[i-1]-lumaPixels[i+1])+abs(lumaPixels[i-width]-lumaPixels[i+width])
            gradient += edge
            if (edge < .06f) { noise += abs(lumaPixels[i]-cross); flat++ }
        }
        fun percentile(q:Float):Float {
            var n=0
            for(i in histogram.indices) {
                n += histogram[i]
                if(n>=pixels.size*q) return (i+.5f)/64f
            }
            return 1f
        }
        val count=pixels.size.coerceAtLeast(1)
        return PhotoStats(channels,histogram,percentile(.05f),percentile(.5f),percentile(.95f),
            dark.toFloat()/count,clipped.toFloat()/count,saturation/count,warm/max(castWeight,1f),
            tint/max(castWeight,1f),gradient/count,noise/max(flat,1))
    }

    fun propose(s: PhotoStats, mode: SmartMode): Edits {
        val target = when (mode) {
            SmartMode.Night -> .34f
            SmartMode.Cinema -> .44f
            SmartMode.Portrait -> .56f
            else -> .50f
        }
        val exposure = (2.05f*log2(target/max(s.median,.06f))).coerceIn(-1.8f,2f)
        val strength = when (mode) {
            SmartMode.Natural -> .66f
            SmartMode.Professional -> 1f
            SmartMode.Portrait -> .77f
            SmartMode.Landscape -> 1.2f
            SmartMode.Night -> .75f
            SmartMode.Cinema -> 1f
        }
        val range = s.high-s.low
        var pro = Pros().set(Control.Vibrance, ((.26f-s.saturation)*1.2f*strength).coerceIn(-.28f,.37f))
            .set(Control.Whites, ((.91f-s.high)*.52f-s.clipped*.6f).coerceIn(-.28f,.27f))
            .set(Control.Blacks, ((.13f-s.low)*.64f-s.dark*.12f).coerceIn(-.24f,.18f))
            .set(Control.Saturation, ((.30f-s.saturation)*.26f).coerceIn(-.12f,.11f))
            .set(Control.Compression, (s.clipped*2f + s.dark*.24f).coerceIn(0f,.55f))
            .set(Control.Denoise, (s.noise * (if(mode==SmartMode.Night) 16f else 8f)).coerceIn(0f,.42f))
        if (mode == SmartMode.Landscape || mode == SmartMode.Professional)
            pro = pro.set(Control.Clarity, ((.17f-s.edges)*strength).coerceIn(.025f,.22f))
                .set(Control.Dehaze, ((s.low-.13f)*strength).coerceIn(0f,.27f))
        if (mode == SmartMode.Portrait)
            pro = pro.set(Control.SkinProtection,.78f).set(Control.Texture,-min(.16f,s.edges*.9f))
        if (mode == SmartMode.Night)
            pro = pro.set(Control.ChromaNoise,(s.noise*18f).coerceIn(.04f,.42f))
        if (mode == SmartMode.Cinema)
            pro = pro.set(Control.Fade, (.08f+.19f*range).coerceIn(.08f,.23f)).copy(
                wheels=mapOf(0 to (203f+s.castWarm*55f),1 to (.08f+.1f*s.dark),6 to 48f,7 to (.06f+.08f*s.clipped)))
        return Edits(ev=exposure*strength,warmth=(-1.9f*s.castWarm).coerceIn(-.45f,.45f),
            tint=(2.1f*s.castTint).coerceIn(-.4f,.4f), shadows=(s.dark*.93f-.035f).coerceIn(0f,.45f),
            highlights=-(s.clipped*2.6f+max(0f,s.high-.84f)).coerceIn(0f,.65f),
            contrast=((.68f-range)*strength).coerceIn(-.27f,.32f),pro=pro)
    }

    fun apply(current: Edits, proposed: Edits, strength: Float, light:Boolean, color:Boolean, effects:Boolean): Edits {
        if (strength <= 0f) return current
        fun m(a:Float,b:Float) = if (strength >= 1f) b else a+(b-a)*strength
        var result=current
        if(light) result=result.copy(ev=m(current.ev,proposed.ev),contrast=m(current.contrast,proposed.contrast),
            highlights=m(current.highlights,proposed.highlights),shadows=m(current.shadows,proposed.shadows))
        if(color) result=result.copy(warmth=m(current.warmth,proposed.warmth),tint=m(current.tint,proposed.tint))
        var p=result.pro
        val lightControls = listOf(Control.Whites, Control.Blacks, Control.Compression)
        val colorControls = listOf(Control.Vibrance, Control.Saturation)
        val optionalColor = listOf(Control.SkinProtection)
        val optionalEffects = listOf(Control.Denoise, Control.Clarity, Control.Dehaze, Control.Texture,
            Control.ChromaNoise, Control.Fade)
        if(light) for(c in lightControls) p=p.set(c,m(current.pro[c],proposed.pro[c]))
        if(color) for(c in colorControls+optionalColor.filter { it.name in proposed.pro.values })
            p=p.set(c,m(current.pro[c],proposed.pro[c]))
        if(effects) for(c in optionalEffects.filter { it.name in proposed.pro.values })
            p=p.set(c,m(current.pro[c],proposed.pro[c]))
        if (color && proposed.pro.wheels.isNotEmpty()) {
            p=p.copy(wheels=p.wheels+proposed.pro.wheels.mapValues { (key,value) ->
                if(key%3==0) value else m(current.pro.wheels[key]?:0f,value)
            })
        }
        return result.copy(pro=p)
    }
}
