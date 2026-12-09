package studio.qingying.raw

import android.graphics.Bitmap
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.os.CancellationSignal
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import kotlin.math.abs

class NativeTileAcceptanceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun jpegRegionMatchesFullSizeDevelopedRoi() {
        val args = InstrumentationRegistry.getArguments()
        val name = args.getString("qingyingRoiJpeg") ?: "photo.jpg"
        val jpeg = File(context.filesDir, name)
        compare(jpeg, Edits(ev = .4f, highlights = -.1f),
            if (args.getString("qingyingRoiJpeg") != null) 7008 to 4672 else null)
    }

    @Test fun rawL0MatchesFullSizeDevelopedRoi() {
        val raw = File(context.filesDir, "6865.ARW")
        compare(raw, Edits(ev = .3f, geometry = Geometry(turns = 1)), 4672 to 7008)
    }

    private fun compare(file: File, edits: Edits, expectedOutput: Pair<Int, Int>?) {
        assertTrue("Missing fixture ${file.name}", file.isFile)
        val photo = PhotoFile.identify(file, file.name)
        val signal = CancellationSignal()
        val session = SourceSession.open(photo, context.cacheDir, signal)
        assertEquals(file.extension.equals("jpg", ignoreCase = true), session.provider.usesRegionDecoder)
        val temporary = File.createTempFile("roi-", ".png", context.cacheDir)
        try {
            val size = photo.export(temporary, edits, ExportFormat.PNG, 100)
            if (expectedOutput != null) {
                assertEquals(expectedOutput, size[0] to size[1])
                assertEquals(7008, session.originalWidth)
                assertEquals(4672, session.originalHeight)
            }
            val x = size[0] / 4
            val y = size[1] / 4
            val range = TileArea(x, y, minOf(512, size[0] - x), minOf(512, size[1] - y))
            val tile = session.provider.render(range, edits, signal)
            val reader = checkNotNull(BitmapRegionDecoder.newInstance(temporary.absolutePath, false))
            try {
                val reference = checkNotNull(reader.decodeRegion(Rect(x, y, x + range.width, y + range.height), null))
                try {
                    if (InstrumentationRegistry.getArguments().getString("qingyingRoiEvidence") == "true") {
                        val evidence = File(context.filesDir, "v22-roi").apply { mkdirs() }
                        for ((kind, bitmap) in listOf("tile" to tile, "full-export-crop" to reference))
                            File(evidence, "${file.name}-$kind.png").outputStream().use {
                                bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
                            }
                    }
                    val actual = channels(tile)
                    val original = channels(reference)
                    val differences = IntArray(actual.size) { abs(actual[it] - original[it]) }.apply { sort() }
                    val p99 = differences[(differences.size * .99).toInt().coerceAtMost(differences.lastIndex)]
                    assertTrue("${file.name} L0 p99=${p99} at ${range}", p99 <= 2)
                    android.util.Log.i("RawStudioTest", "${file.name} L0 ${session.originalWidth}x${session.originalHeight} p99=$p99")
                } finally { reference.recycle() }
            } finally {
                reader.recycle()
                tile.recycle()
            }
        } finally {
            session.close()
            temporary.delete()
        }
    }

    private fun channels(bitmap: Bitmap): IntArray {
        val values = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(values, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return IntArray(values.size * 3) { index -> (values[index / 3] shr (16 - (index % 3) * 8)) and 255 }
    }
}
