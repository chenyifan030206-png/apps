package studio.qingying.raw

import android.util.Xml
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader
import java.util.UUID

data class CubeLut(val size:Int, val samples:List<Float>, val domainMin:List<Float>, val domainMax:List<Float>) {
    internal fun json() = JSONObject().put("size",size).put("samples",org.json.JSONArray(samples))
        .put("min",org.json.JSONArray(domainMin)).put("max",org.json.JSONArray(domainMax))
    companion object {
        internal fun read(src:JSONObject?):CubeLut? {
            if(src==null) return null
            fun floats(key:String,max:Int):List<Float> {
                val a=src.getJSONArray(key)
                require(a.length()<=max)
                return List(a.length()){a.getDouble(it).toFloat()}
            }
            return runCatching { validated(src.getInt("size"),floats("samples",33*33*33*3),
                floats("min",3),floats("max",3)) }.getOrNull()
        }
        internal fun validated(size:Int,samples:List<Float>,low:List<Float>,high:List<Float>):CubeLut {
            require(size in 2..33){"LUT 仅接受 2–33 节点的立方体"}
            require(samples.size==size*size*size*3 && low.size==3 && high.size==3)
            require(samples.all { it.isFinite() && it in -4f..4f } &&
                low.zip(high).all { (a,b)-> a.isFinite() && b.isFinite() && b-a>=.0001f })
            return CubeLut(size,samples,low,high)
        }
    }
}

internal object PresetImport {
    fun parse(name:String,text:String):Preset {
        val s=text.trim().removePrefix("\uFEFF").trim()
        return when {
            s.startsWith("{") -> Preset.read(JSONObject(s)).copy(id=UUID.randomUUID().toString())
            s.startsWith("<") -> xmp(name,s)
            else -> Preset(UUID.randomUUID().toString(),name.substringBeforeLast('.').take(70),"LUT",
                Edits(pro=Pros(lut=parseCube(s))))
        }
    }

    fun parseCube(text:String):CubeLut {
        var size=0
        val samples=ArrayList<Float>()
        var low=listOf(0f,0f,0f)
        var high=listOf(1f,1f,1f)
        for(line in text.lineSequence()) {
            val row=line.substringBefore('#').trim().split(Regex("\\s+"))
            when(row.firstOrNull()){
                null,"","TITLE" -> Unit
                "LUT_3D_SIZE" -> { size=row[1].toInt();require(size in 2..33) }
                "DOMAIN_MIN" -> low=row.drop(1).map(String::toFloat)
                "DOMAIN_MAX" -> high=row.drop(1).map(String::toFloat)
                else -> {
                    require(size>0 && samples.size<size*size*size*3 && row.size==3){"LUT 行数或格式错误"}
                    samples.addAll(row.map(String::toFloat))
                }
            }
        }
        return CubeLut.validated(size,samples,low,high)
    }

    private fun xmp(name:String,text:String):Preset {
        val p=Xml.newPullParser()
        p.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL,false)
        p.setInput(StringReader(text))
        val namespace="http://ns.adobe.com/camera-raw-settings/1.0/"
        val values=mutableMapOf<String,String>()
        while(p.eventType!=XmlPullParser.END_DOCUMENT) {
            if(p.eventType==XmlPullParser.START_TAG) {
                for(i in 0 until p.attributeCount) if(p.getAttributeNamespace(i)==namespace)
                    values[p.getAttributeName(i)]=p.getAttributeValue(i)
                if(p.namespace==namespace && p.name in supportedKeys) values[p.name]=p.nextText()
            }
            p.next()
        }
        require(values.keys.any { it in supportedKeys }){"XMP 没有可识别的参数"}
        fun value(key:String)=values[key]?.toFloatOrNull()?.takeIf { it.isFinite() } ?: 0f
        fun norm(key:String)=(value(key)/100f).coerceIn(-1f,1f)
        var pro=Pros()
        for((key,control) in scalar) if(key in values) pro=pro.set(control,norm(key))
        val colors=listOf("Red","Orange","Yellow","Green","Aqua","Blue","Purple","Magenta")
        val mix=buildMap {
            for((i,color) in colors.withIndex()) {
                for((j,field) in listOf("Hue","Saturation","Luminance").withIndex()) {
                    val v=norm(field+"Adjustment"+color)
                    if(v!=0f) put(i*3+j,v)
                }
            }
        }
        pro=pro.copy(hsl=mix)
        val e=Edits(ev=value("Exposure2012").coerceIn(-5f,5f),contrast=norm("Contrast2012"),highlights=norm("Highlights2012"),
            shadows=norm("Shadows2012"),pro=pro)
        return Preset(UUID.randomUUID().toString(),name.substringBeforeLast('.').take(70),"XMP",e)
    }

    private val scalar=mapOf("Whites2012" to Control.Whites, "Blacks2012" to Control.Blacks,
        "Saturation" to Control.Saturation,"Vibrance" to Control.Vibrance,"Clarity2012" to Control.Clarity,
        "Texture" to Control.Texture,"Dehaze" to Control.Dehaze,"GrainAmount" to Control.Grain)
    private val supportedKeys=scalar.keys + setOf("Exposure2012","Contrast2012","Highlights2012","Shadows2012") +
        listOf("Red","Orange","Yellow","Green","Aqua","Blue","Purple","Magenta").flatMap { c ->
            listOf("Hue","Saturation","Luminance").map { it+"Adjustment"+c }
        }
}
