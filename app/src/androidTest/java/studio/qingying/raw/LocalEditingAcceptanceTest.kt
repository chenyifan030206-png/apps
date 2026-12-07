package studio.qingying.raw

import android.graphics.BitmapFactory
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class LocalEditingAcceptanceTest {
    private val context=InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun radialLayerPreservesOutsideAndFollowsRotation() {
        for(name in listOf("photo.jpg","7317.DNG")) {
            val original=File(context.filesDir,name)
            val frame=PhotoFile.identify(original,name).preview().reduced(180)
            val base=Edits().professionalPreview(frame)
            val layer=MaskLayer(shapes=listOf(MaskShape(ShapeType.Radial,a=.32f,b=.58f,c=.19f,d=.19f)))
                .set(LocalControl.Exposure,.8f)
            val edited=Edits(masks=listOf(layer))
            val render=edited.professionalPreview(frame)
            assertFalse("$name inside",base.sameAs(render))
            val px=(base.width*.32f).toInt()
            val py=(base.height*.58f).toInt()
            assertNotEquals(base.getPixel(px,py),render.getPixel(px,py))
            for(x in 0 until base.width) assertEquals(base.getPixel(x,0),render.getPixel(x,0))
            val overlay=edited.professionalPreview(frame,0)
            assertFalse(render.sameAs(overlay))
            val invisible=Edits(masks=listOf(layer.copy(visible=false))).professionalPreview(frame)
            assertTrue(base.sameAs(invisible))
            val rotated=edited.copy(geometry=Geometry(turns=1)).professionalPreview(frame)
            assertEquals(base.width,rotated.height)
            assertEquals(base.height,rotated.width)
            assertEquals(render.getPixel(px,py),rotated.getPixel(base.height-1-py,px))
            assertEquals(edited,Edits.read(edited.json().toString()))
            listOf(base,render,overlay,invisible,rotated).forEach { it.recycle() }
        }
    }

    @Test fun freeCropAndRepairAffectExportWithoutChangingSource() {
        val name="photo.jpg"
        val original=File(context.filesDir,name)
        val before=original.readBytes()
        val photo=PhotoFile.identify(original,name)
        val shape=MaskShape(ShapeType.Clone,a=.76f,b=.58f,c=.27f,d=.35f,points=listOf(CurvePoint(.09f,0f)))
        val geometry=Geometry(left=.1f,right=.8f,top=.1f,bottom=.9f,flipY=true,turns=1)
        val edits=Edits(geometry=geometry,masks=listOf(MaskLayer(shapes=listOf(shape))))
        val preview=photo.preview().reduced(200)
        val base=Edits(geometry=geometry).professionalPreview(preview)
        val adjusted=edits.professionalPreview(preview)
        assertFalse(base.sameAs(adjusted))
        val plain=File.createTempFile("geometry",".png",context.cacheDir)
        val repaired=File.createTempFile("clone",".png",context.cacheDir)
        try {
            val bounds=photo.export(plain,Edits(geometry=geometry),ExportFormat.PNG,94)
            assertArrayEquals(bounds,photo.export(repaired,edits,ExportFormat.PNG,94))
            val photoBase=BitmapFactory.decodeFile(plain.absolutePath)
            val photoEdit=BitmapFactory.decodeFile(repaired.absolutePath)
            assertEquals(bounds[0],photoEdit.width)
            assertEquals(bounds[1],photoEdit.height)
            assertFalse(photoBase.sameAs(photoEdit))
            assertArrayEquals(before,original.readBytes())
            photoBase.recycle();photoEdit.recycle()
        } finally { plain.delete();repaired.delete();base.recycle();adjusted.recycle() }
    }
}
