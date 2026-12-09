package studio.qingying.raw

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.exifinterface.media.ExifInterface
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

    @Test fun allExifOrientationsRetainOutputPlaneCoordinates() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val input = File.createTempFile("orientation",".jpg",context.cacheDir)
        val full = File.createTempFile("orientation-full",".png",context.cacheDir)
        val cropped = File.createTempFile("orientation-crop",".png",context.cacheDir)
        val sourceBitmap = Bitmap.createBitmap(IntArray(48*32) { index ->
            android.graphics.Color.rgb(index % 48 * 5,index / 48 * 8,index % 97 * 2)
        },48,32,Bitmap.Config.ARGB_8888)
        try {
            for (orientation in 1..8) {
                input.outputStream().use { sourceBitmap.compress(Bitmap.CompressFormat.JPEG,98,it) }
                ExifInterface(input).apply {
                    setAttribute(ExifInterface.TAG_ORIENTATION,orientation.toString())
                    saveAttributes()
                }
                val photo = PhotoFile.identify(input,input.name)
                val geometry = Geometry(angle=if(orientation%2 == 0) 45f else -45f,
                    turns=(orientation-1) and 3,flipX=orientation%2==0)
                val window = CropSpec(.16f,.11f,.72f,.92f)
                val size = photo.export(full,Edits(geometry=geometry),ExportFormat.PNG,100)
                val roi = window.pixels(size[0],size[1])
                photo.export(cropped,Edits(geometry=geometry.copy(outputCrop=window)),ExportFormat.PNG,100)
                val base = checkNotNull(BitmapFactory.decodeFile(full.path))
                val actual = checkNotNull(BitmapFactory.decodeFile(cropped.path))
                try {
                    assertEquals(roi[2],actual.width)
                    assertEquals(roi[3],actual.height)
                    for (y in 0 until actual.height) for (x in 0 until actual.width)
                        assertEquals("EXIF $orientation at $x,$y",base.getPixel(roi[0]+x,roi[1]+y),actual.getPixel(x,y))
                } finally { base.recycle(); actual.recycle() }
            }
        } finally { sourceBitmap.recycle(); input.delete(); full.delete(); cropped.delete() }
    }
}
