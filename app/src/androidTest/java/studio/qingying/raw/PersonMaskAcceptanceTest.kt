package studio.qingying.raw

import android.util.Base64
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class PersonMaskAcceptanceTest {
    private val context=InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun offlineMasksProvideDistinctEditableCoverage() {
        val fixture=File(context.filesDir,"pro-portrait.jpg")
        assertTrue("Portrait fixture absent",fixture.isFile)
        val frame=PhotoFile.identify(fixture,fixture.name).preview().reduced(380)
        val person=PersonMasks.segment(context,frame,PersonRegion.Person)
        val hair=PersonMasks.segment(context,frame,PersonRegion.Hair)
        val skin=PersonMasks.segment(context,frame,PersonRegion.FaceSkin)
        assertNotEquals(person,hair)
        assertNotEquals(hair,skin)
        for (region in listOf(person,hair,skin)) {
            val data=Base64.decode(region,Base64.NO_WRAP)
            assertEquals(MaskShape.AI_EDGE*MaskShape.AI_EDGE,data.size)
            assertTrue(data.any { (it.toInt() and 255)>170 })
            assertTrue(data.any { (it.toInt() and 255)<20 })
        }
        val layer=MaskLayer(shapes=listOf(MaskShape(ShapeType.AiPerson,coverage=skin)))
            .set(LocalControl.Exposure,.65f)
        val e=Edits(masks=listOf(layer))
        val base=Edits().professionalPreview(frame)
        val modified=e.professionalPreview(frame)
        assertFalse(base.sameAs(modified))
        assertEquals(e,Edits.read(e.json().toString()))
        val reloaded=Edits.read(e.json().toString()).professionalPreview(frame)
        assertTrue(modified.sameAs(reloaded))
        listOf(base,modified,reloaded).forEach {it.recycle()}
    }
}
