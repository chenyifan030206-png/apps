package studio.qingying.raw

import android.graphics.Color
import kotlin.math.*

internal data class StyleStats(
    val low: Float, val mid: Float, val high: Float, val warm: Float, val tint: Float,
    val shadows: CurvePoint, val lights: CurvePoint, val chroma: List<Float>
)

internal enum class IntentControl(val title: String) {
    Cinema("电影感"), Clear("通透感"), Atmosphere("氛围感"), Warm("冷暖关系"),
    Film("胶片质感"), Soft("光线柔和度"), Skin("肤色自然度"), Rich("色彩浓郁度")
}

internal object PhotoStyle {
    private val centers=floatArrayOf(27f,54f,103f,145f,194f,259f,296f,332f)

    fun inspect(frame: Proxy, edits: Edits):StyleStats {
        val proxy=frame.reduced(148)
        val bitmap=edits.professionalPreview(proxy)
        val pixels=IntArray(bitmap.width*bitmap.height)
        bitmap.getPixels(pixels,0,bitmap.width,0,0,bitmap.width,bitmap.height)
        bitmap.recycle()
        val luma=FloatArray(pixels.size)
        val chroma=FloatArray(8)
        val weights=FloatArray(8)
        var sw=0f;var st=0f;var hw=0f;var ht=0f;var ns=0f;var nh=0f
        var castW=0f;var castT=0f;var castCount=0f
        for((i,p) in pixels.withIndex()) {
            val r=Color.red(p)/255f;val g=Color.green(p)/255f;val b=Color.blue(p)/255f
            val y=.2126f*r+.7152f*g+.0722f*b
            val s=maxOf(r,g,b)-minOf(r,g,b)
            val w=r-b;val t=(r+b)*.5f-g
            luma[i]=y
            if(y<.44f){ sw+=w;st+=t;ns++ }
            if(y>.65f){ hw+=w;ht+=t;nh++ }
            if(y in .17f.. .92f&&s<.25f) {
                val weight=1f-s*4f
                castW+=w*weight;castT+=t*weight;castCount+=weight
            }
            if(s>.03f) {
                val lab=oklab(r,g,b)
                val h=(atan2(lab[2],lab[1])*180f/PI.toFloat()+360f)%360f
                for(j in centers.indices) {
                    val distance=abs(h-centers[j]).let {min(it,360f-it)}
                    val weight=(1f-distance/62f).coerceAtLeast(0f)
                    chroma[j]+=hypot(lab[1],lab[2])*weight
                    weights[j]+=weight
                }
            }
        }
        luma.sort()
        fun linear(v:Float)=if(v<.04045f)v/12.92f else ((v+.055f)/1.055f).pow(2.4f)
        fun quantile(q:Float)=linear(luma[(luma.lastIndex*q).roundToInt()])
        return StyleStats(quantile(.1f),quantile(.5f),quantile(.9f),castW/max(1f,castCount),castT/max(1f,castCount),
            CurvePoint(sw/max(1f,ns),st/max(1f,ns)),CurvePoint(hw/max(1f,nh),ht/max(1f,nh)),
            List(8){chroma[it]/max(1f,weights[it])})
    }

    fun match(current: Edits, source:StyleStats, target:StyleStats, amount:Float,
              skin:Float, structure:Float, light:Boolean=true, color:Boolean=true):Edits {
        if(amount<=0f || source==target) return current
        val strength=amount.coerceIn(0f,1f)
        var p=current.pro
        var e=current
        if(light) {
            val ev=(log2((target.mid+.035f)/(source.mid+.035f))*.58f*strength*(1f-.6f*structure)).coerceIn(-1.5f,1.5f)
            val gain=2f.pow(ev)
            val proposed=listOf(CurvePoint(0f,0f),CurvePoint(source.low*gain,target.low),
                CurvePoint(source.mid*gain,target.mid),CurvePoint(source.high*gain,target.high),CurvePoint(1f,1f))
                .filterIndexed { i,v -> i==0||i==4||(v.x in .015f.. .985f) }
            val currentCurve=p.curves[0]?:Pros.identity
            fun map(x:Float):Float {
                val j=proposed.indexOfFirst { it.x>=x }.coerceAtLeast(1)
                val a=proposed[j-1];val b=proposed[j]
                val f=((x-a.x)/max(.001f,b.x-a.x)).coerceIn(0f,1f)
                return a.y+(b.y-a.y)*f
            }
            fun base(x:Float):Float {
                val j=currentCurve.indexOfFirst { it.x>=x }.coerceAtLeast(1)
                val a=currentCurve[j-1];val b=currentCurve[j]
                return a.y+(b.y-a.y)*((x-a.x)/max(.001f,b.x-a.x)).coerceIn(0f,1f)
            }
            val points=(listOf(0f,.12f,.28f,.5f,.72f,.9f,1f)+currentCurve.map {it.x}).distinct().sorted().let {
                if(it.size<=16)it else List(16) { n -> n/15f }
            }.map { x->CurvePoint(x,(base(x)+(map(x)-x)*strength*(1f-.82f*structure)).coerceIn(0f,1f)) }
            p=p.copy(curves=p.curves+(0 to points))
            e=e.copy(ev=(e.ev+ev).coerceIn(-5f,5f))
        }
        if(color) {
            val protect=1f-.76f*skin
            val mix=p.hsl.toMutableMap()
            for(i in centers.indices) {
                val j=i*3+1
                val diff=(target.chroma[i]-source.chroma[i])*4f*strength*(if(i<2)protect else 1f)
                mix[j]=((mix[j]?:0f)+diff).coerceIn(-1f,1f)
            }
            val wheels=p.wheels.toMutableMap()
            fun wheel(index:Int,from:CurvePoint,to:CurvePoint) {
                val x=to.x-from.x;val y=to.y-from.y
                val angle=(atan2(y,x)*180f/PI.toFloat()+45f+360f)%360f
                val chroma=hypot(x,y)*strength*protect
                if(chroma>.01f){wheels[index]=angle;wheels[index+1]=chroma.coerceAtMost(.48f)}
            }
            wheel(0,source.shadows,target.shadows);wheel(6,source.lights,target.lights)
            p=p.copy(hsl=mix.filterValues { it!=0f },wheels=wheels).set(Control.SkinProtection,skin)
            e=e.copy(warmth=(e.warmth+(target.warm-source.warm)*1.7f*strength*protect).coerceIn(-1f,1f),
                tint=(e.tint-(target.tint-source.tint)*1.4f*strength*protect).coerceIn(-1f,1f))
        }
        return e.copy(pro=p)
    }

    fun intent(current:Edits, stats:StyleStats, values:Map<IntentControl,Float>):Edits {
        if(values.values.all {it==0f}) return current
        fun get(c:IntentControl)=values[c]?:0f
        val cinema=get(IntentControl.Cinema)
        val atmosphere=get(IntentControl.Atmosphere)
        val clear=get(IntentControl.Clear)
        val soft=get(IntentControl.Soft)
        val rich=get(IntentControl.Rich)
        val pro=current.pro
        var p=pro.set(Control.Clarity,pro[Control.Clarity]+clear*(.28f+.18f*(1f-stats.high))-soft*.26f)
            .set(Control.Dehaze,pro[Control.Dehaze]+clear*.28f-atmosphere*.13f)
            .set(Control.Fade,pro[Control.Fade]+cinema*.12f+atmosphere*.15f)
            .set(Control.Grain,pro[Control.Grain]+get(IntentControl.Film)*(.2f+.25f*stats.mid))
            .set(Control.Vignette,pro[Control.Vignette]-get(IntentControl.Film)*.21f)
            .set(Control.Compression,pro[Control.Compression]+soft*(.25f+.28f*stats.high))
            .set(Control.SkinProtection,pro[Control.SkinProtection]+get(IntentControl.Skin)*.6f)
            .set(Control.Vibrance,pro[Control.Vibrance]+rich*.72f)
        if(cinema>0f) p=p.copy(wheels=p.wheels+mapOf(0 to 214f,1 to cinema*.3f,6 to 50f,7 to cinema*.18f))
        return current.copy(warmth=(current.warmth+get(IntentControl.Warm)*(.68f-abs(stats.warm))).coerceIn(-1f,1f),
            contrast=(current.contrast+cinema*.18f-soft*.24f).coerceIn(-1f,1f),pro=p)
    }

    fun oklab(r:Float,g:Float,b:Float):FloatArray {
        fun linear(v:Float)=if(v<.04045f)v/12.92f else ((v+.055f)/1.055f).pow(2.4f)
        val R=linear(r);val G=linear(g);val B=linear(b)
        val l=cbrt(.41222147*R+.53633254*G+.05144599*B).toFloat()
        val m=cbrt(.21190350*R+.68069955*G+.10739696*B).toFloat()
        val s=cbrt(.08830246*R+.28171884*G+.62997870*B).toFloat()
        return floatArrayOf(.21045426f*l+.79361779f*m-.00407205f*s,
            1.9779985f*l-2.4285922f*m+.4505937f*s,.025904f*l+.78277177f*m-.80867577f*s)
    }
}
