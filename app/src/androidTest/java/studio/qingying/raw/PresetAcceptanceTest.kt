package studio.qingying.raw

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class PresetAcceptanceTest {
    private val context=InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun allOriginalPresetsChangeRealBitmapAndRawProxies() {
        assertEquals(60,Presets.builtIn.size)
        assertEquals(60,Presets.builtIn.map { it.id }.toSet().size)
        assertEquals(60,Presets.builtIn.map { it.edit }.toSet().size)
        for(name in listOf("photo.jpg","7317.DNG")){
            val file=File(context.filesDir,name)
            val source=PhotoFile.identify(file,name)
            val frame=source.preview().reduced(90)
            val original=Edits().professionalPreview(frame)
            val fingerprints=mutableSetOf<Int>()
            for(preset in Presets.builtIn){
                val edit=Presets.apply(Edits(),preset,1f,true,true,true)
                assertEquals(preset, Preset.read(preset.json()))
                val preview=edit.professionalPreview(frame)
                assertFalse(preset.name,original.sameAs(preview))
                val pixels=IntArray(preview.width*preview.height)
                preview.getPixels(pixels,0,preview.width,0,0,preview.width,preview.height)
                fingerprints.add(pixels.contentHashCode())
                preview.recycle()
            }
            assertEquals(name,60,fingerprints.size)
            original.recycle()
        }
    }

    @Test fun cubeAndXmpParametersImportAndCubeExport() {
        val cube="""
            LUT_3D_SIZE 2
            1 1 1
            0 1 1
            1 0 1
            0 0 1
            1 1 0
            0 1 0
            1 0 0
            0 0 0
        """.trimIndent()
        val preset=PresetImport.parse("反相.cube",cube)
        assertEquals(preset.edit, Edits.read(preset.edit.json().toString()))
        val photo=PhotoFile.identify(File(context.filesDir,"photo.jpg"),"photo.jpg")
        val source=photo.preview().reduced(68)
        val neutral=Edits().professionalPreview(source)
        val negative=preset.edit.professionalPreview(source)
        assertFalse(neutral.sameAs(negative))
        val out=File.createTempFile("cube-",".png",context.cacheDir)
        try {
            val dims=photo.export(out,preset.edit,ExportFormat.PNG,91)
            assertArrayEquals(intArrayOf(1600,1000),dims)
            assertTrue(out.length()>0)
        } finally {out.delete()}
        neutral.recycle();negative.recycle()
        val xmp=PresetImport.parse("示例.xmp","""<rdf:Description xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#" xmlns:crs="http://ns.adobe.com/camera-raw-settings/1.0/" crs:Exposure2012="1.25" crs:Shadows2012="30" crs:Saturation="-20"/>""")
        assertEquals(1.25f,xmp.edit.ev,0f)
        assertEquals(.3f,xmp.edit.shadows,1e-4f)
        assertEquals(-.2f,xmp.edit.pro[Control.Saturation],1e-4f)
    }
}
