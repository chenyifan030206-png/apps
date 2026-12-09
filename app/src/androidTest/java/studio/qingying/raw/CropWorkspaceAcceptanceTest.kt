package studio.qingying.raw

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.random.Random

class CropWorkspaceAcceptanceTest {
    @Test fun draggingKeepsOppositeHandleAndLockedRatio() {
        val r = Random(23)
        val box = CropSpec(.16f,.24f,.82f,.81f)
        val ratio = (box.right-box.left)/(box.bottom-box.top)
        repeat(1000) {
            val x = if (r.nextBoolean()) 1 else -1
            val y = if (r.nextBoolean()) 1 else -1
            val revised = moveCrop(box,x to y,r.nextFloat()*2-1,r.nextFloat()*2-1,ratio,.02f,.02f)
            assertEquals(if (x > 0) box.left else box.right, if (x > 0) revised.left else revised.right, 1e-5f)
            assertEquals(if (y > 0) box.top else box.bottom, if (y > 0) revised.top else revised.bottom, 1e-5f)
            assertTrue(abs((revised.right-revised.left)/(revised.bottom-revised.top)-ratio)<1e-4)
        }
    }

    @Test fun newCropExportsTheSamePixelsAsTheFullStraightenedPlane() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val input = File(context.filesDir, "photo.jpg")
        val original = input.readBytes()
        val source = PhotoFile.identify(input,input.name)
        val full = File.createTempFile("plane", ".png", context.cacheDir)
        val cropped = File.createTempFile("crop", ".png", context.cacheDir)
        val g = Geometry(angle=3.48f,turns=1,flipY=true)
        val common = Edits(ev=.27f,geometry=g,pro=Pros().set(Control.Texture,.45f).set(Control.Dehaze,.38f))
        val window = CropSpec(.16f,.12f,.70f,.94f)
        val finished = CropDraft(window,g).apply(common)
        try {
            assertEquals(finished,Edits.read(finished.json().toString()))
            val dimensions = source.export(full,common,ExportFormat.PNG,100)
            val bounds = window.pixels(dimensions[0],dimensions[1])
            source.export(cropped,finished,ExportFormat.PNG,100)
            val a = checkNotNull(BitmapFactory.decodeFile(full.path))
            val b = checkNotNull(BitmapFactory.decodeFile(cropped.path))
            try {
                assertEquals(bounds[2],b.width)
                assertEquals(bounds[3],b.height)
                for (y in 0 until b.height step 7) for (x in 0 until b.width step 7)
                    assertEquals("Source-aligned sample $x,$y", a.getPixel(x+bounds[0],y+bounds[1]),b.getPixel(x,y))
                if (InstrumentationRegistry.getArguments().getString("cropEvidence") == "true") {
                    val dir = File(context.filesDir, "crop-evidence").apply { mkdirs() }
                    cropped.copyTo(File(dir, "crop-export.png"), overwrite = true)
                    val roi = Bitmap.createBitmap(a,bounds[0],bounds[1],bounds[2],bounds[3])
                    try {
                        File(dir, "full-plane-reference.png").outputStream().use {
                            roi.compress(Bitmap.CompressFormat.PNG,100,it)
                        }
                    } finally { roi.recycle() }
                }
            } finally { a.recycle(); b.recycle() }
            assertArrayEquals(original,input.readBytes())
        } finally { full.delete(); cropped.delete() }
    }
}
