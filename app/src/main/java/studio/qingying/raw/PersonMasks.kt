package studio.qingying.raw

import android.content.Context
import android.util.Base64
import android.util.Log
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.ByteBufferExtractor
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.imagesegmenter.ImageSegmenter
import java.nio.ByteOrder
import kotlin.math.roundToInt

internal enum class PersonRegion(val title:String,val channels:List<Int>) {
    Person("AI 人物",listOf(1,2,3,4,5)),
    Background("AI 人像背景",listOf(0)),
    Hair("AI 头发",listOf(1)),
    BodySkin("AI 身体皮肤",listOf(2)),
    FaceSkin("AI 面部皮肤",listOf(3)),
    Clothes("AI 衣物",listOf(4))
}

internal object PersonMasks {
    fun segment(context:Context,frame:Proxy,region:PersonRegion):String {
        val started=System.nanoTime()
        val bitmap=Edits().cpuPreview(frame.reduced(420))
        try {
            val base=BaseOptions.builder().setModelAssetPath("selfie_multiclass_256x256.tflite").build()
            val options=ImageSegmenter.ImageSegmenterOptions.builder().setBaseOptions(base)
                .setOutputConfidenceMasks(true).setOutputCategoryMask(false).build()
            val segmenter=ImageSegmenter.createFromOptions(context,options)
            val image=BitmapImageBuilder(bitmap).build()
            try {
                val result=segmenter.segment(image).confidenceMasks().orElseThrow()
                try {
                    require(result.size==6) {"人像分割模型输出无效"}
                    val edge=MaskShape.AI_EDGE
                    val grid=ByteArray(edge*edge)
                    val planes=result.map { ByteBufferExtractor.extract(it).order(ByteOrder.nativeOrder()).asFloatBuffer() }
                    val w=result.first().width
                    val h=result.first().height
                    var found=0
                    for(y in 0 until edge) for(x in 0 until edge) {
                        val sx=((x+.5f)*w/edge).toInt().coerceAtMost(w-1)
                        val sy=((y+.5f)*h/edge).toInt().coerceAtMost(h-1)
                        val offset=sy*w+sx
                        if(planes[0][offset]<.46f) found++
                        val value=region.channels.fold(0f) { sum,i->sum+planes[i][offset] }
                        grid[y*edge+x]=(value.coerceIn(0f,1f)*255f).roundToInt().toByte()
                    }
                    if(found<edge*edge/150 || grid.count { (it.toInt() and 255)>132 }<6)
                        error("这张照片中未识别到足够的${region.title.removePrefix("AI ")}区域")
                    Log.i("PersonMasks","${region.name} ${w}x${h} in ${(System.nanoTime()-started)/1_000_000} ms")
                    return Base64.encodeToString(grid,Base64.NO_WRAP)
                } finally {result.forEach { it.close() }}
            } finally {image.close();segmenter.close()}
        } finally {bitmap.recycle()}
    }
}
