package studio.qingying.raw

import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.security.MessageDigest

class PhotoFormatAcceptanceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test fun ordinaryPhotosShareEditorAndExportAtSourceSize() {
        val formats = mapOf(
            "photo.jpg" to ("JPEG" to (1600 to 1000)), "alpha.png" to ("PNG" to (1600 to 1000)),
            "photo.webp" to ("WebP" to (1600 to 1000)), "photo.heic" to ("HEIF" to (1600 to 1000)),
            "photo.avif" to ("AVIF" to (1600 to 1000)), "photo.bmp" to ("BMP" to (1600 to 1000)),
            "photo.gif" to ("GIF" to (1600 to 1000)), "photo.tga" to ("TGA" to (1600 to 1000)),
            "photo.psd" to ("PSD" to (1600 to 1000)), "photo.ppm" to ("PPM" to (1600 to 1000)),
            "photo.pgm" to ("PGM" to (1600 to 1000)), "photo.hdr" to ("HDR" to (64 to 48)),
            "photo.jp2" to ("JPEG 2000" to (1600 to 1000)), "photo.j2k" to ("JPEG 2000" to (1600 to 1000)),
            "alpha.jxl" to ("JPEG XL" to (1600 to 1000)), "sprite.ico" to ("ICO" to (64 to 40)),
            "jpeg-compressed.tiff" to ("TIFF" to (1600 to 1000)), "gray16.tiff" to ("TIFF" to (160 to 512)),
            "orientation.jpg" to ("JPEG" to (1000 to 1600))
        )
        for ((name, expected) in formats) {
            val file = fixture(name)
            val before = hash(file)
            val source = PhotoFile.identify(file, name)
            assertEquals(name, expected.first, source.format)
            val preview = source.preview()
            assertEquals(name, name == "photo.hdr", preview.sceneReferred)
            val original = Edits().cpuPreview(preview)
            val edited = Edits(ev = 0.75f, warmth = .5f).cpuPreview(preview)
            assertFalse(name, original.sameAs(edited))
            if (name == "photo.jpg") {
                assertTrue("JPEG whites should stay white at reset", Color.red(original.getPixel(30, 30)) >= 253)
            }
            if (name == "photo.gif") {
                assertTrue("GIF should edit its first frame", Color.blue(original.getPixel(50, 120)) > 90)
            }
            original.recycle()
            edited.recycle()
            val out = File.createTempFile("raster-export-", ".png", context.cacheDir)
            try {
                val actual = source.export(out, Edits(ev = 0.5f), ExportFormat.PNG, 95)
                assertArrayEquals(name, intArrayOf(expected.second.first, expected.second.second), actual)
                val result = requireNotNull(BitmapFactory.decodeFile(out.absolutePath))
                assertEquals(actual[0], result.width)
                assertEquals(actual[1], result.height)
                if (name == "alpha.png" || name == "alpha.jxl") {
                    assertEquals(0, Color.alpha(result.getPixel(30, 30)))
                    assertEquals(128, Color.alpha(result.getPixel(120, 30)))
                }
                result.recycle()
                assertArrayEquals("Source changed: $name", before, hash(file))
                android.util.Log.i("PhotoFormatsTest", "$name → ${source.format} ${actual.joinToString("x")}")
            } finally {
                out.delete()
            }
        }
    }

    @Test fun signaturesAndOutputCodecs() {
        val jpeg = fixture("photo.jpg")
        assertEquals("JPEG", PhotoFile.identify(jpeg, "no-extension").format)
        assertEquals("JPEG", PhotoFile.identify(jpeg, "incorrect.arw").format)
        val invalid = fixture("invalid.raw")
        assertThrows(IOException::class.java) { PhotoFile.identify(invalid, invalid.name).preview() }
        val source = PhotoFile.identify(fixture("alpha.png"), "alpha.png")
        for (format in ExportFormat.entries) {
            val out = File.createTempFile("format-export-", ".${format.extension}", context.cacheDir)
            try {
                val size = source.export(out, Edits(crop = 1), format, 94)
                assertArrayEquals(intArrayOf(1000, 1000), size)
                val exported = PhotoFile.identify(out, out.name).preview()
                assertEquals(1000, exported.width)
                assertEquals(1000, exported.height)
                val pixel = Edits().cpuPreview(exported).let { bitmap ->
                    try { bitmap.getPixel(200, 500) } finally { bitmap.recycle() }
                }
                assertTrue("Export has visible content", Color.red(pixel) > 30)
                assertEquals(format != ExportFormat.JPEG, exported.alpha != null)
                if (format == ExportFormat.TIFF) {
                    val bitDepth = tiffBitDepth(out)
                    assertEquals("TIFF channel depth", 16, bitDepth)
                }
            } finally {
                out.delete()
            }
        }
    }

    @Test fun cameraRawFromMultipleVendors() {
        val names = requireNotNull(InstrumentationRegistry.getArguments().getString("moreRaw")).split(",")
        for (name in names) {
            val file = fixture(name)
            val source = PhotoFile.identify(file, "unlabeled-photo")
            assertEquals(name, "RAW", source.format)
            val preview = source.preview()
            assertTrue(name, preview.sceneReferred && preview.camera.isNotBlank())
            assertTrue(name, preview.rgb.any { it > 0.05f } && preview.rgb.all { it.isFinite() })
            val out = File.createTempFile("vendor-export-", ".jpg", context.cacheDir)
            try {
                val size = source.export(out, Edits(ev = .5f), ExportFormat.JPEG, 95)
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(out.absolutePath, bounds)
                assertEquals("image/jpeg", bounds.outMimeType)
                assertEquals(name, size[0], bounds.outWidth)
                assertEquals(name, size[1], bounds.outHeight)
                android.util.Log.i("PhotoFormatsTest", "$name ${preview.camera} ${size.joinToString("x")}")
            } finally {
                out.delete()
            }
        }
    }

    private fun fixture(name: String): File = File(context.filesDir, name).also {
        assertTrue("Missing fixture $name", it.isFile)
    }

    private fun hash(file: File): ByteArray = MessageDigest.getInstance("SHA-256").digest(file.readBytes())

    private fun tiffBitDepth(file: File): Int {
        val data = java.nio.ByteBuffer.wrap(file.readBytes())
        data.order(if (data.get(0).toInt() == 'I'.code)
            java.nio.ByteOrder.LITTLE_ENDIAN else java.nio.ByteOrder.BIG_ENDIAN)
        val ifd = data.getInt(4)
        val count = data.getShort(ifd).toInt()
        for (i in 0 until count) {
            val entry = ifd + 2 + 12 * i
            if (data.getShort(entry).toInt() == 258) {
                return data.getShort(if (data.getInt(entry + 4) > 2) data.getInt(entry + 8) else entry + 8).toInt()
            }
        }
        error("No BitsPerSample TIFF tag")
    }
}
