package studio.qingying.raw

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class SceneAcceptanceTest {
    private val context=InstrumentationRegistry.getInstrumentation().targetContext
    private val numbers=listOf(2,4,5,6,9,10,11,12,14,16,17,18,20,21,22,23,24,25,27,28,31,32,33)

    @Test fun realScenePhotosRenderAndExportIndividually() {
        val artifacts=File(context.filesDir,"pro-scene-results").apply {mkdirs()}
        for(number in numbers) {
            val title="pro-scene-"+number.toString().padStart(2,'0')
            val source=File(context.filesDir,"$title.jpg")
            assertTrue("Missing $source",source.isFile)
            val input=source.readBytes()
            val photo=PhotoFile.identify(source,source.name)
            val frame=photo.preview()
            val stats=SmartAdjustEngine.analyze(frame)
            val proposed=SmartAdjustEngine.propose(stats,SmartMode.Professional)
            val edit=SmartAdjustEngine.apply(Edits(),proposed,.8f,true,true,true)
            val before=Edits().professionalPreview(frame.reduced(350))
            val after=edit.professionalPreview(frame.reduced(350))
            assertFalse("No applied pixel change $title",before.sameAs(after))
            try {
                val output=File(artifacts,"$title-after.jpg")
                val dimensions=photo.export(output,edit,ExportFormat.JPEG,94)
                val original=BitmapFactory.Options().apply {inJustDecodeBounds=true}
                BitmapFactory.decodeFile(source.absolutePath,original)
                assertArrayEquals("$title resolution",intArrayOf(original.outWidth,original.outHeight),dimensions)
                val bounds=BitmapFactory.Options().apply {inJustDecodeBounds=true}
                BitmapFactory.decodeFile(output.absolutePath,bounds)
                assertArrayEquals(dimensions,intArrayOf(bounds.outWidth,bounds.outHeight))
                assertArrayEquals(input,source.readBytes())
                File(artifacts,"$title-before.png").outputStream().use { before.compress(Bitmap.CompressFormat.PNG,100,it) }
                File(artifacts,"$title.json").writeText(edit.json().toString(2))
            } finally {before.recycle();after.recycle()}
        }
    }
}
