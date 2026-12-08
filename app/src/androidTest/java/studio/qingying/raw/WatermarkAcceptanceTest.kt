package studio.qingying.raw

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.exifinterface.media.ExifInterface
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.security.MessageDigest
import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Test

class WatermarkAcceptanceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun digest(file: File): String {
        val hash = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { source ->
            val block = ByteArray(65536)
            while (true) {
                val size = source.read(block)
                if (size < 0) break
                hash.update(block, 0, size)
            }
        }
        return hash.digest().joinToString("") { "%02x".format(it) }
    }

    @Test fun sixTemplatesAreEncodedWithTheSameGeometryAsPreview() {
        val source = File(context.cacheDir, "watermark-rotated.jpg")
        Bitmap.createBitmap(360, 240, Bitmap.Config.ARGB_8888).apply {
            eraseColor(0xff527b8f.toInt())
            source.outputStream().use { compress(Bitmap.CompressFormat.JPEG, 92, it) }
            recycle()
        }
        ExifInterface(source.absolutePath).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
            setAttribute(ExifInterface.TAG_MAKE, "SONY")
            setAttribute(ExifInterface.TAG_MODEL, "ILCE-7CM2")
            setAttribute(ExifInterface.TAG_F_NUMBER, "28/10")
            setAttribute(ExifInterface.TAG_FOCAL_LENGTH, "35/1")
            setAttribute(ExifInterface.TAG_EXPOSURE_TIME, "0.004")
            saveAttributes()
        }
        val before = digest(source)
        val photo = PhotoFile.identify(source, source.name)
        val proxy = photo.preview()
        val base = Edits().professionalPreview(proxy)
        assertEquals(240, base.width)
        assertEquals(360, base.height)
        assertEquals("Sony α7C II", photo.metadata.camera)
        assertTrue(photo.metadata.settings, photo.metadata.settings.contains("1/250 s"))
        val exports = mutableSetOf<String>()
        val logo = Bitmap.createBitmap(100, 30, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.TRANSPARENT)
            setPixel(20, 20, Color.MAGENTA)
        }
        val samples = File(context.filesDir, "watermark-checks").apply { mkdirs() }
        try {
            for (template in WatermarkTemplate.entries) {
                val spec = WatermarkSpec(enabled = true, template = template, signature = "摄影者 · QingYing ".repeat(20),
                    offsetX = .12f, offsetY = -.10f, rotation = 25f, opacity = .75f)
                val out = File(samples, "${template.name}.png")
                val layout = WatermarkLayout.build(spec, photo.metadata, base.width, base.height, logo)
                val preview = layout.composite(base)
                try {
                    val dimensions = photo.export(out, Edits(), ExportFormat.PNG, 94, ExportSpace.SRGB, spec, logo, proxy)
                    assertArrayEquals(intArrayOf(preview.width, preview.height), dimensions)
                    val check = BitmapFactory.decodeFile(out.absolutePath)
                    try {
                        assertEquals(preview.width, check.width)
                        assertEquals(preview.height, check.height)
                        assertTrue(exports.add(digest(out)))
                        if (!template.overlay) {
                            assertEquals(template.background, check.getPixel(0, check.height - 1))
                            val labelStart = (layout.top * preview.height).roundToInt()
                            val previewInk = (labelStart until preview.height).count { y ->
                                (0 until preview.width).any { x -> preview.getPixel(x, y) != template.background }
                            }
                            assertTrue("Preview lost the stamp for $template", previewInk >= 4)
                        }
                    } finally { check.recycle() }
                } finally {
                    layout.stamp.recycle()
                    preview.recycle()
                }
            }
            val noMark = File(samples, "control.png")
            val disabled = File(samples, "disabled.png")
            photo.export(noMark, Edits(), ExportFormat.PNG, 94)
            photo.export(disabled, Edits(), ExportFormat.PNG, 94, watermark = WatermarkSpec(signature = "Ignored"))
            assertEquals(digest(noMark), digest(disabled))
            val kept = File(samples, "retained.jpg")
            val edits = Edits(crop = 1)
            val size = photo.export(kept, edits, ExportFormat.JPEG, 95,
                watermark = WatermarkSpec(true, WatermarkTemplate.Gallery, keepExif = true), editorProxy = proxy)
            ExifInterface(kept.absolutePath).apply {
                assertEquals("ILCE-7CM2", getAttribute(ExifInterface.TAG_MODEL))
                assertEquals(ExifInterface.ORIENTATION_NORMAL, getAttributeInt(ExifInterface.TAG_ORIENTATION, -1))
                assertEquals(size[0], getAttributeInt(ExifInterface.TAG_IMAGE_WIDTH, -1))
                assertEquals(size[1], getAttributeInt(ExifInterface.TAG_IMAGE_LENGTH, -1))
            }
            val pngExif = File(samples, "retained.png")
            val pngSize = photo.export(pngExif, edits, ExportFormat.PNG, 95,
                watermark = WatermarkSpec(true, WatermarkTemplate.Gallery, keepExif = true), editorProxy = proxy)
            ExifInterface(pngExif.absolutePath).apply {
                assertEquals("ILCE-7CM2", getAttribute(ExifInterface.TAG_MODEL))
                assertEquals(ExifInterface.ORIENTATION_NORMAL, getAttributeInt(ExifInterface.TAG_ORIENTATION, -1))
                assertEquals(pngSize[0], getAttributeInt(ExifInterface.TAG_IMAGE_WIDTH, -1))
            }
            assertEquals(before, digest(source))
        } finally {
            source.delete()
            base.recycle()
            logo.recycle()
        }
    }

    @Test fun sonyArwExportsFullResolutionWithFramedStamp() {
        val source = File(context.filesDir, "6865.ARW")
        assertTrue(source.isFile)
        val before = digest(source)
        val photo = PhotoFile.identify(source, source.name)
        assertEquals("Sony α7C II", photo.metadata.camera)
        assertTrue(photo.metadata.settings.isNotBlank())
        val edits = Edits(ev = .4f)
        val proxy = photo.preview()
        val output = File(context.cacheDir, "watermark-full-arw.jpg")
        val spec = WatermarkSpec(true, WatermarkTemplate.LeicaBlack, signature = "清影 · A7C II")
        val layer = WatermarkLayout.build(spec, photo.metadata, proxy.width, proxy.height, null)
        try {
            val size = photo.export(output, edits, ExportFormat.JPEG, 92, watermark = spec, editorProxy = proxy)
            val border = (4672 * layer.border).roundToInt()
            assertTrue("Expected 33 MP full resolution", size[0].toLong() * size[1] > 32_000_000)
            val dimensions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(output.absolutePath, dimensions)
            assertArrayEquals(intArrayOf(dimensions.outWidth, dimensions.outHeight), size)
            assertTrue(size.min() >= 4672 + 2 * border)
            assertEquals(before, digest(source))
        } finally {
            output.delete()
            layer.stamp.recycle()
        }
    }

    @Test fun fullSizeJpegExportsEveryWatermarkTemplate() {
        val fixture = InstrumentationRegistry.getArguments().getString("qingyingFullJpeg")
        org.junit.Assume.assumeTrue("A full-size JPEG fixture is required", fixture != null)
        val original = File(context.filesDir, checkNotNull(fixture))
        assertTrue(original.isFile)
        val before = MessageDigest.getInstance("SHA-256").digest(original.readBytes())
        val photo = PhotoFile.identify(original, original.name)
        val output = File.createTempFile("watermark-full", ".jpg", context.cacheDir)
        try {
            val base = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(original.absolutePath, base)
            assertTrue(base.outWidth >= 6000 && base.outHeight >= 4000)
            for (template in WatermarkTemplate.entries) {
                val size = photo.export(output, Edits(), ExportFormat.JPEG, 91, watermark =
                    WatermarkSpec(enabled = true, template = template, signature = "清影 V2.2"))
                val encoded = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(output.absolutePath, encoded)
                assertArrayEquals(size, intArrayOf(encoded.outWidth, encoded.outHeight))
                assertTrue(encoded.outWidth >= base.outWidth && encoded.outHeight >= base.outHeight)
                if (!template.overlay) assertTrue(encoded.outHeight > base.outHeight)
                android.util.Log.i("RawStudioTest", "full ${template.name}: ${size.contentToString()}")
            }
            assertArrayEquals(before, MessageDigest.getInstance("SHA-256").digest(original.readBytes()))
        } finally { output.delete() }
    }
}
