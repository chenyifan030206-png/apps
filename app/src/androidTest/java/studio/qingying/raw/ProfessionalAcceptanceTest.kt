package studio.qingying.raw

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test

class ProfessionalAcceptanceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun professionalPipelineOnBitmapAndSensorRaw() {
        val professional = Pros().set(Control.Whites,.5f).set(Control.Blacks,-.25f)
            .set(Control.Vibrance,.32f).set(Control.Texture,.4f).set(Control.Clarity,.28f)
            .set(Control.Denoise,.22f).set(Control.Sharpen,.4f).set(Control.Dehaze,.21f)
            .set(Control.Grain,.3f).set(Control.Vignette,-.4f).copy(
                curves=mapOf(0 to listOf(CurvePoint(0f,0f),CurvePoint(.5f,.57f),CurvePoint(1f,1f))),
                hsl=mapOf(1 to -.35f,10 to .56f),wheels=mapOf(0 to 208f,1 to .26f,7 to .15f,6 to 48f))
        val edits=Edits(ev=.32f,pro=professional)
        assertEquals(edits,Edits.read(edits.json().toString()))
        for(name in listOf("photo.jpg","7317.DNG")){
            val original=File(context.filesDir,name)
            assertTrue("Missing fixture $name",original.isFile)
            val checksum=MessageDigest.getInstance("SHA-256").digest(original.readBytes())
            val photo=PhotoFile.identify(original,name)
            val frame=photo.preview().reduced(180)
            val base=Edits().professionalPreview(frame)
            val edited=edits.professionalPreview(frame)
            val editedAgain=edits.professionalPreview(frame)
            assertFalse(name,base.sameAs(edited))
            assertTrue("Seeded rendering should be deterministic",edited.sameAs(editedAgain))
            for (control in listOf(Control.Texture,Control.Clarity,Control.Dehaze,Control.Grain,
                    Control.Vignette,Control.Sharpen,Control.Denoise,Control.Whites,Control.Blacks)) {
                val value=if(control==Control.Vignette) -.8f else .8f
                val variant=Edits(pro=Pros().set(control,value)).professionalPreview(frame)
                assertFalse("$name ${control.title}",base.sameAs(variant))
                variant.recycle()
            }
            val first=File.createTempFile("pro-base",".png",context.cacheDir)
            val second=File.createTempFile("pro-edit",".png",context.cacheDir)
            try {
                val size=photo.export(first,Edits(),ExportFormat.PNG,95)
                assertArrayEquals(size,photo.export(second,edits,ExportFormat.PNG,95))
                val originalBitmap=BitmapFactory.decodeFile(first.absolutePath)
                val adjustedBitmap=BitmapFactory.decodeFile(second.absolutePath)
                assertEquals(size[0],adjustedBitmap.width)
                assertEquals(size[1],adjustedBitmap.height)
                assertFalse(name,originalBitmap.sameAs(adjustedBitmap))
                originalBitmap.recycle(); adjustedBitmap.recycle()
                assertArrayEquals(checksum,MessageDigest.getInstance("SHA-256").digest(original.readBytes()))
            } finally { first.delete();second.delete() }
            base.recycle();edited.recycle();editedAgain.recycle()
            android.util.Log.i("ProfessionalTest","$name exported both neutral and with professional control stack")
        }
    }

    @Test fun automationRespondsToImageStatistics() {
        fun proxy(level:Float) = Proxy(24,24,FloatArray(24*24*3){level},"",0f,null,false)
        val dark=SmartAdjustEngine.analyze(proxy(.025f))
        val bright=SmartAdjustEngine.analyze(proxy(.72f))
        for(mode in SmartMode.entries) {
            val lifted=SmartAdjustEngine.propose(dark,mode)
            val reduced=SmartAdjustEngine.propose(bright,mode)
            assertTrue(lifted.ev>reduced.ev)
        }
        val original=Edits(crop=2,ev=.4f)
        val estimate=SmartAdjustEngine.propose(dark,SmartMode.Landscape)
        assertEquals(original, SmartAdjustEngine.apply(original,estimate,0f,false,false,false))
        assertEquals(2,SmartAdjustEngine.apply(original,estimate,1f,true,true,true).crop)
    }
}
