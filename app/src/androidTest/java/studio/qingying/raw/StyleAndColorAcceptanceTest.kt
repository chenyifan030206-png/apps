package studio.qingying.raw

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class StyleAndColorAcceptanceTest {
    private val context=InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun matchingUsesEachSourceStatistics() {
        fun uniform(level:Float)=Proxy(25,25,FloatArray(25*25*3){level},"",0f,null,false)
        val target=PhotoStyle.inspect(uniform(.3f),Edits())
        val low=PhotoStyle.inspect(uniform(.10f),Edits())
        val high=PhotoStyle.inspect(uniform(.60f),Edits())
        val base=Edits()
        val first=PhotoStyle.match(base,low,target,1f,.6f,.4f)
        val other=PhotoStyle.match(base,high,target,1f,.6f,.4f)
        assertTrue(first.ev>0f)
        assertTrue(other.ev<0f)
        assertEquals(first,Edits.read(first.json().toString()))
        assertEquals(base,PhotoStyle.match(base,low,target,0f,.6f,.4f))
        assertEquals(base,PhotoStyle.match(base,target,target,1f,.6f,.4f))
        assertNotEquals(PhotoStyle.intent(base,low,mapOf(IntentControl.Film to .8f)),
            PhotoStyle.intent(base,high,mapOf(IntentControl.Film to .8f)))
    }

    @Test fun exportsEmbedDestinationProfileAndDecode() {
        val photo=PhotoFile.identify(File(context.filesDir,"photo.jpg"),"photo.jpg")
        for(space in listOf(ExportSpace.P3,ExportSpace.Adobe)) for(format in ExportFormat.entries) {
            val file=File(context.filesDir,"pro-icc-${space.name}.${format.extension}")
            val dimensions=photo.export(file,Edits(),format,94,space)
            val bytes=file.readBytes().toString(Charsets.ISO_8859_1)
            if(format==ExportFormat.PNG) assertTrue(bytes.contains("iCCP"))
            if(format==ExportFormat.JPEG) assertTrue(bytes.contains("ICC_PROFILE"))
            if(format==ExportFormat.TIFF) assertTrue(file.length()>1024)
            if(format==ExportFormat.TIFF) {
                val decoded=PhotoFile.identify(file,file.name).preview()
                assertEquals(dimensions[0]*decoded.height,dimensions[1]*decoded.width)
            } else {
                val decoded=BitmapFactory.decodeFile(file.path)
                assertEquals(dimensions[0],decoded.width);assertEquals(dimensions[1],decoded.height)
                assertNotNull(decoded.colorSpace);decoded.recycle()
            }
        }
    }

    @Test fun saveLicensedRawEvidence() {
        val photo=PhotoFile.identify(File(context.filesDir,"7317.DNG"),"7317.DNG")
        val frame=photo.preview()
        val edit=Edits(ev=.37f,contrast=.08f,pro=Pros().set(Control.Vibrance,.28f).set(Control.Clarity,.18f)
            .set(Control.Grain,.13f).copy(wheels=mapOf(0 to 215f,1 to .19f,6 to 48f,7 to .12f)),
            masks=listOf(MaskLayer(id="evidence-radial",name="局部曝光",shapes=listOf(MaskShape(ShapeType.Radial,
                a=.42f,b=.48f,c=.28f,d=.34f))).set(LocalControl.Exposure,.52f)))
        for((name,e) in listOf("before" to Edits(),"after" to edit)) {
            val bitmap=e.professionalPreview(frame)
            File(context.filesDir,"pro-${name}.png").outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it)) }
            bitmap.recycle()
        }
        File(context.filesDir,"pro-evidence.json").writeText(edit.json().toString(2))
        assertFalse(File(context.filesDir,"pro-before.png").readBytes().contentEquals(File(context.filesDir,"pro-after.png").readBytes()))
    }
}
