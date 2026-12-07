package studio.qingying.raw

import android.graphics.BitmapFactory
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.security.MessageDigest

class RawAcceptanceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val arguments = InstrumentationRegistry.getArguments()

    @Test fun cameraFileAndFullResolutionExport() {
        val names = requireNotNull(arguments.getString("samples")).split(",")
        for (name in names) {
            val raw = File(context.filesDir, name)
            assertTrue("Missing test fixture ${raw.name}", raw.isFile)
            val before = hash(raw)
            val photo = PhotoFile.identify(raw, raw.name)
            val frame = photo.preview()
            assertTrue(frame.camera, frame.camera.contains("ILCE-7CM2"))
            assertTrue("Expected finite scene-linear RGB", frame.rgb.all(Float::isFinite))
            assertTrue("Expected real sensor content", frame.rgb.any { it > 0.1f })
            val originalProxy = Edits().cpuPreview(frame)
            val correctedProxy = Edits(ev = 1f, warmth = .6f, tint = -.3f).cpuPreview(frame)
            assertFalse("Proxy did not reflect edit parameters", originalProxy.sameAs(correctedProxy))
            originalProxy.recycle()
            correctedProxy.recycle()
            val jpeg = File.createTempFile("full-", ".jpg", context.cacheDir)
            try {
                val size = photo.export(jpeg, Edits(ev = 1f, warmth = .6f, tint = -.3f), ExportFormat.JPEG, 95)
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(jpeg.absolutePath, bounds)
                val expected = when (name) {
                    "6865.ARW", "6867.ARW", "6868.ARW" -> intArrayOf(7008, 4672)
                    "6866.ARW", "6869.ARW" -> intArrayOf(4608, 3072)
                    else -> null
                }
                if (expected != null) assertArrayEquals("Camera default crop for $name", expected, size)
                assertEquals("image/jpeg", bounds.outMimeType)
                assertEquals(size[0], bounds.outWidth)
                assertEquals(size[1], bounds.outHeight)
                assertTrue("Export must exceed the proxy dimensions", bounds.outWidth > frame.width && bounds.outHeight > frame.height)
                assertTrue(jpeg.length() > 10000)
                assertEquals("Source hash changed", before, hash(raw))
                android.util.Log.i("RawStudioTest", "${raw.name} proxy=${frame.width}x${frame.height} jpeg=${size.joinToString("x")} bytes=${jpeg.length()} sha256=$before")
                if (name == names.first()) {
                    val square = photo.export(jpeg, Edits(crop = 1), ExportFormat.JPEG, 90)
                    BitmapFactory.decodeFile(jpeg.absolutePath, bounds)
                    assertEquals(minOf(size[0], size[1]), square[0])
                    assertEquals(square[0], square[1])
                    assertEquals(square[0], bounds.outWidth)
                    assertEquals(square[1], bounds.outHeight)
                }
            } finally {
                jpeg.delete()
            }
        }
    }

    @Test fun invalidInputCleanlyFails() {
        val invalid = File.createTempFile("invalid-", ".arw", context.cacheDir)
        try {
            invalid.writeText("Invalid RAW")
            assertThrows(IOException::class.java) { NativeRaw.decode(invalid.absolutePath) }
        } finally {
            invalid.delete()
        }
    }

    @Test fun exposureStopsAndSidecarRoundTrip() {
        val identity = NativeRaw.matrix(0f, 0f, 0f)
        val plusOne = NativeRaw.matrix(1f, 0f, 0f)
        val minusTwo = NativeRaw.matrix(-2f, 0f, 0f)
        for (index in identity.indices) {
            assertEquals(identity[index] * 2f, plusOne[index], 1e-6f)
            assertEquals(identity[index] * .25f, minusTwo[index], 1e-6f)
        }
        assertFalse(identity.contentEquals(NativeRaw.matrix(0f, 0.5f, 0f)))
        assertFalse(identity.contentEquals(NativeRaw.matrix(0f, 0f, 0.5f)))
        val reference = floatArrayOf(
            -.01f, -.01f, -.01f,
            .18f, .18f, .18f,
            1f, 1f, 1f,
            2f, 2f, 2f
        )
        val neutral = NativeRaw.renderCpu(reference, 0f, 0f, 0f, 0f, 0f, 0f)
        assertEquals(0xff000000.toInt(), neutral[0])
        for (pixel in neutral) {
            assertEquals(pixel and 255, (pixel ushr 8) and 255)
            assertEquals(pixel and 255, (pixel ushr 16) and 255)
        }
        assertTrue("Values above 1 must remain distinguishable after the soft shoulder",
            (neutral[3] and 255) > (neutral[2] and 255))
        val sample = Edits(.75f, -.3f, .2f, -.7f, .15f, .5f, 3)
        assertEquals(sample, Edits.read(sample.json().toString()))
        assertEquals(5f, Edits.read(sample.json().put("ev", 5).toString()).ev)
        assertThrows(IllegalArgumentException::class.java) {
            Edits.read(sample.json().put("ev", 5.01).toString())
        }
    }

    private fun hash(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { stream ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = stream.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
