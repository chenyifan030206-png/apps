package studio.qingying.raw

import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

class ExportPerformanceTest {
    @Test fun fullSizeExportBenchmark() {
        val args = InstrumentationRegistry.getArguments()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repetitions = args.getString("exportRepeats")?.toIntOrNull() ?: 1
        val fixtures = (args.getString("exportFixtures") ?: "photo.jpg").split(',')
        val formats = (args.getString("exportFormats") ?: "JPEG").split(',').map(ExportFormat::valueOf)
        val professional = args.getString("exportProfessional") == "true"
        val edits = if (professional) Edits(ev = .27f, geometry = Geometry(angle = 3.48f),
            pro = Pros().set(Control.Texture, .45f).set(Control.Dehaze, .38f).set(Control.Clarity, .2f)) else Edits(ev = .27f)
        for (fixture in fixtures) {
            val input = File(context.filesDir, fixture)
            assertTrue("Missing export fixture $fixture", input.isFile)
            val source = PhotoFile.identify(input, fixture)
            for (format in formats) repeat(repetitions) { trial ->
                val output = File.createTempFile("qy-export-bench", ".${format.extension}", context.cacheDir)
                try {
                    val start = SystemClock.elapsedRealtimeNanos()
                    val size = source.export(output, edits, format, 95, ExportSpace.P3)
                    assertTrue(output.length() > 0)
                    if (format != ExportFormat.TIFF) {
                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeFile(output.path, bounds)
                        assertEquals(size[0], bounds.outWidth)
                        assertEquals(size[1], bounds.outHeight)
                    }
                    val elapsed = (SystemClock.elapsedRealtimeNanos() - start) / 1000000.0
                    val digest = MessageDigest.getInstance("SHA-256")
                    output.inputStream().use { stream ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val count = stream.read(buffer)
                            if (count < 0) break
                            digest.update(buffer, 0, count)
                        }
                    }
                    val hash = digest.digest().joinToString("") { "%02x".format(it) }
                    Log.i("QyExportTest", "${BuildConfig.SOURCE_SHA},$fixture,$format,$professional,${trial + 1}," +
                        "${size[0]},${size[1]},${output.length()},$elapsed,$hash")
                } finally {
                    output.delete()
                }
            }
        }
    }
}
