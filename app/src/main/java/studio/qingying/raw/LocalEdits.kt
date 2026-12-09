package studio.qingying.raw

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlin.math.*

enum class ShapeType(val title:String) {
    Radial("径向"), Linear("线性"), Luminance("亮度范围"), Color("颜色范围"), Brush("画笔"), Polygon("多边形"), Clone("仿制"), Heal("修复"), AiPerson("AI 人像");

    val repair: Boolean get() = this == Clone || this == Heal
}
enum class ShapeOp(val title:String) { Add("添加"), Subtract("减去"), Intersect("交集") }

data class MaskShape(
    val type:ShapeType,
    val op:ShapeOp = ShapeOp.Add,
    val a:Float=.5f,val b:Float=.5f,val c:Float=.3f,val d:Float=.22f,
    val feather:Float=.35f, val points:List<CurvePoint> = emptyList(),
    val coverage: String? = null
) {
    internal fun json()=JSONObject().put("type",type.name).put("op",op.name)
        .put("v",JSONArray(listOf(a,b,c,d,feather))).put("points",JSONArray(points.map { listOf(it.x,it.y) })).put("coverage",coverage)
    companion object {
        internal const val AI_EDGE=96
        internal fun read(o:JSONObject):MaskShape {
            val ar=o.getJSONArray("v")
            fun number(i:Int)=ar.getDouble(i).toFloat().also {require(it.isFinite())}
            val p=o.optJSONArray("points")?:JSONArray()
            return MaskShape(ShapeType.valueOf(o.getString("type")),ShapeOp.valueOf(o.getString("op")),
                number(0),number(1),number(2),number(3),number(4),
                List(min(p.length(),160)){i->
                    val q=p.getJSONArray(i)
                    CurvePoint(q.getDouble(0).toFloat().coerceIn(0f,1f),q.getDouble(1).toFloat().coerceIn(0f,1f))
                }, o.optString("coverage").takeIf {it.length==AI_EDGE*AI_EDGE*4/3})
        }
    }
}
internal enum class LocalControl(val title:String) {
    Exposure("局部曝光"), Contrast("局部对比"), Highlight("局部高光"), Shadow("局部阴影"),
    Warmth("局部色温"), Tint("局部色调"), Saturation("局部饱和度"), Texture("局部纹理"),
    Clarity("局部清晰度"), Dehaze("局部去朦胧"), Sharpen("局部锐化"), Denoise("局部降噪"),
    Softness("肤质柔化"), ColorMix("局部色彩混合")
}
data class MaskLayer(
    val id:String=UUID.randomUUID().toString(),val name:String="蒙版",val shapes:List<MaskShape>,
    val controls:Map<String,Float> = emptyMap(),val opacity:Float=1f,val visible:Boolean=true,
    val inverted:Boolean=false,val expansion:Float=0f
) {
    internal operator fun get(c:LocalControl)=controls[c.name]?:0f
    internal fun set(c:LocalControl,v:Float)=copy(controls=if(v==0f) controls-c.name else controls+(c.name to v))
    internal fun json()=JSONObject().put("id",id).put("name",name).put("opacity",opacity.toDouble()).put("visible",visible)
        .put("inverted",inverted).put("expansion",expansion.toDouble()).put("controls",JSONObject(controls))
        .put("shapes",JSONArray(shapes.map {it.json()}))
    companion object {
        internal fun read(o:JSONObject):MaskLayer{
            val a=o.getJSONArray("shapes")
            val values=o.optJSONObject("controls")
            return MaskLayer(o.getString("id"),o.getString("name").take(60),
                List(min(a.length(),24)){MaskShape.read(a.getJSONObject(it))},
                LocalControl.entries.mapNotNull { c->
                    val v=values?.optDouble(c.name)?.toFloat()
                    if(v!=null&&v.isFinite()&&v in -2f..2f&&v!=0f)c.name to v else null
                }.toMap(),o.optDouble("opacity",1.0).toFloat().coerceIn(0f,1f),
                o.optBoolean("visible",true),o.optBoolean("inverted",false),
                o.optDouble("expansion",0.0).toFloat().coerceIn(-.3f,.3f))
        }
    }
}

/** Normalized rectangle in the full oriented, transformed output plane (version 2). */
data class CropSpec(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    init {
        require(left in 0f..1f && top in 0f..1f && right in 0f..1f && bottom in 0f..1f)
        require(left < right && top < bottom)
    }
    internal fun packet() = listOf(left, top, right, bottom)
    internal fun pixels(width: Int, height: Int): IntArray {
        val x = (left * width).roundToInt().coerceIn(0, width - 1)
        val y = (top * height).roundToInt().coerceIn(0, height - 1)
        val r = (right * width).roundToInt().coerceIn(x + 1, width)
        val b = (bottom * height).roundToInt().coerceIn(y + 1, height)
        return intArrayOf(x, y, r - x, b - y)
    }
    companion object { val Full = CropSpec(0f, 0f, 1f, 1f) }
}

data class Geometry(
    val angle:Float=0f,val turns:Int=0,val flipX:Boolean=false,val flipY:Boolean=false,
    val left:Float=0f,val top:Float=0f,val right:Float=1f,val bottom:Float=1f,
    val perspectiveX:Float=0f,val perspectiveY:Float=0f,val radial:Float=0f,
    val outputCrop: CropSpec? = null
) {
    internal fun packet()=listOf(angle,turns.toFloat(), if(flipX)1f else 0f,if(flipY)1f else 0f,
        left,top,right,bottom,perspectiveX,perspectiveY,radial)
    internal fun json()=JSONArray(packet() + (outputCrop?.let { listOf(2f) + it.packet() } ?: emptyList()))
    internal fun nativeCrop(width:Int,height:Int,ratio:Int):IntArray {
        val (w,h)=cropSize(width,height,ratio)
        val l=(left*w).roundToInt().coerceIn(0,w-1)
        val t=(top*h).roundToInt().coerceIn(0,h-1)
        val r=(right*w).roundToInt().coerceIn(l+1,w)
        val b=(bottom*h).roundToInt().coerceIn(t+1,h)
        return intArrayOf((width-w)/2+l,(height-h)/2+t,r-l,b-t)
    }

    internal fun outputBounds(source: IntArray): IntArray {
        val rotated = (turns and 1) == 1
        val width = source[if (rotated) 3 else 2]
        val height = source[if (rotated) 2 else 3]
        return outputCrop?.pixels(width, height) ?: intArrayOf(0, 0, width, height)
    }

    internal fun sourcePoint(u:Float,v:Float,w:Int,h:Int,ratio:Int):CurvePoint {
        val (left,top,cw,ch)=nativeCrop(w,h,ratio)
        val turn=turns and 3
        val ow=if(turn%2==1)ch else cw
        val oh=if(turn%2==1)cw else ch
        val crop = outputBounds(intArrayOf(left,top,cw,ch))
        val xx=(crop[0] + u * crop[2])/ow-.5f
        val yy=(crop[1] + v * crop[3])/oh-.5f
        val zoom=1f+abs(perspectiveX)*.38f+abs(perspectiveY)*.38f+max(0f,radial)*.45f
        val r=1f+radial*(xx*xx+yy*yy)*1.6f
        val denom=(1f+perspectiveX*xx*.6f+perspectiveY*yy*.6f).coerceAtLeast(.4f)
        val a=angle*PI.toFloat()/180f
        val z=max(abs(cos(a))+abs(sin(a))*oh/ow,abs(cos(a))+abs(sin(a))*ow/oh)*zoom*denom
        val x=(cos(a)*xx*ow+sin(a)*yy*oh)*r/z
        val y=(-sin(a)*xx*ow+cos(a)*yy*oh)*r/z
        val rx=when(turn){1->y;2->-x;3->-y;else->x}
        val ry=when(turn){1->-x;2->-y;3->x;else->y}
        return CurvePoint((left+cw*.5f+(if(flipX) -rx else rx))/w,(top+ch*.5f+(if(flipY) -ry else ry))/h)
    }
    companion object {
        internal fun read(a:JSONArray?):Geometry {
            if(a==null || a.length()!=11 && a.length()!=16) return Geometry()
            fun v(i:Int)=a.getDouble(i).toFloat().also{require(it.isFinite())}
            return runCatching { Geometry(v(0).coerceIn(-45f,45f),v(1).toInt() and 3,v(2)>0f,v(3)>0f,
                v(4).coerceIn(0f,.9f),v(5).coerceIn(0f,.9f),v(6).coerceIn(.1f,1f),v(7).coerceIn(.1f,1f),
                v(8).coerceIn(-1f,1f),v(9).coerceIn(-1f,1f),v(10).coerceIn(-1f,1f),
                if (a.length()==16 && v(11)==2f) CropSpec(v(12),v(13),v(14),v(15)) else null) }.getOrDefault(Geometry())
        }
    }
}

internal fun Edits.rendererPacket(maskOverlay:Int=-1):FloatArray? {
    val extra=geometry!=Geometry() || masks.isNotEmpty() || maskOverlay>=0
    val base=pro.renderPayload(extra) ?: return null
    if(!extra) return base
    val tail=ArrayList<Float>()
    tail.addAll(geometry.packet())
    tail.add(maskOverlay.toFloat())
    tail.add(masks.size.toFloat())
    for(layer in masks) {
        tail.add(if(layer.visible)1f else 0f)
        tail.add(if(layer.inverted)1f else 0f)
        tail.add(layer.opacity);tail.add(layer.expansion)
        for(c in LocalControl.entries) tail.add(layer[c])
        tail.add(layer.shapes.size.toFloat())
        for(s in layer.shapes) {
            tail.addAll(listOf(s.type.ordinal.toFloat(),s.op.ordinal.toFloat(),s.a,s.b,s.c,s.d,s.feather,s.points.size.toFloat()))
            for(p in s.points){tail.add(p.x);tail.add(p.y)}
            if(s.type==ShapeType.AiPerson) {
                val grid=s.coverage?.let {runCatching {Base64.decode(it,Base64.NO_WRAP)}.getOrNull()}
                for(i in 0 until MaskShape.AI_EDGE*MaskShape.AI_EDGE)
                    tail.add((grid?.getOrNull(i)?.toInt()?.and(255)?:0)/255f)
            }
        }
    }
    geometry.outputCrop?.let { tail.add(2f); tail.addAll(it.packet()) }
    return base + tail.toFloatArray()
}
