package studio.qingying.raw

import android.os.CancellationSignal
import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test

class PreviewPipelinePerformanceTest {
    @Test fun cancelledPreviewDoesNotAffectNextRender() {
        val frame = Proxy(20, 16, FloatArray(20 * 16 * 3) { (it % 31) / 30f }, "", 100f)
        val edit = Edits(ev = .1f, pro = Pros().set(Control.Texture, .25f))
        val cancelled = CancellationSignal().apply { cancel() }
        assertNull(edit.renderPreview(frame, -1, cancelled))
        val expected = edit.professionalPreview(frame)
        val actual = edit.renderPreview(frame, -1, CancellationSignal())
        try {
            assertTrue(expected.sameAs(actual))
        } finally {
            expected.recycle()
            actual?.recycle()
        }
    }

    @Test fun sonyA7ciiSpatialPreviewTiming() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = File(context.filesDir, "6865.ARW")
        assertTrue(source.isFile)
        val frame = PhotoFile.identify(source, source.name).preview()
        val edits = Edits(ev = .35f, contrast = .15f, shadows = .2f, pro = Pros()
            .set(Control.Texture, .52f).set(Control.Clarity, .30f).set(Control.Denoise, .14f)
            .set(Control.Sharpen, .36f).set(Control.Dehaze, .10f))
        for (edge in listOf(440, 1400)) {
            val proxy = frame.reduced(edge)
            repeat(3) { edits.professionalPreview(proxy).recycle() }
            val elapsed = List(12) { n ->
                val adjusted = edits.copy(ev = .35f + .04f * n)
                val start = SystemClock.elapsedRealtimeNanos()
                adjusted.professionalPreview(proxy).recycle()
                (SystemClock.elapsedRealtimeNanos() - start) / 1_000_000.0
            }.sorted()
            val bitmap = edits.professionalPreview(proxy)
            try {
                assertEquals(minOf(edge, 850), maxOf(bitmap.width, bitmap.height))
                val buffer = ByteBuffer.allocate(bitmap.byteCount)
                bitmap.copyPixelsToBuffer(buffer)
                val hash = MessageDigest.getInstance("SHA-256").digest(buffer.array())
                    .joinToString("") { "%02x".format(it.toInt() and 255) }
                Log.i("QingyingPreviewPerf", "input=$edge output=${bitmap.width}x${bitmap.height} " +
                    "medianMs=${(elapsed[5] + elapsed[6]) / 2} tailMs=${elapsed.last()} sha256=$hash")
            } finally {
                bitmap.recycle()
            }
        }
    }
}
