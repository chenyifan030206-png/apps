package studio.qingying.raw

import android.content.ContentUris
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class ExportEngineAcceptanceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun cachedAndParallelOutputsMatchSerialsInAllFormats() {
        val photo = PhotoFile.identify(File(context.filesDir, "photo.jpg"), "photo.jpg")
        val cache = File(context.cacheDir, "qy24-test-${UUID.randomUUID()}").apply { mkdirs() }
        val rasters = File(cache, "native-tiles").apply { mkdirs() }
        val signal = CancellationSignal()
        val edits = Edits(ev = .27f, geometry = Geometry(angle = 3.48f, turns = 1),
            pro = Pros().set(Control.Texture, .45f).set(Control.Dehaze, .38f))
        try {
            photo.buildTileStore(File(rasters, "fp32-v1-${photo.fingerprint(signal)}.bin"), signal)
            for (format in ExportFormat.entries) {
                val serial = File(cache, "serial.${format.extension}")
                val parallel = File(cache, "parallel.${format.extension}")
                val expected = photo.export(serial, edits, format, 95, ExportSpace.Adobe, workers = 0)
                val actual = photo.export(parallel, edits, format, 95, ExportSpace.Adobe, tileCache = cache)
                assertArrayEquals(expected, actual)
                assertArrayEquals(serial.readBytes(), parallel.readBytes())
            }
        } finally {
            cache.deleteRecursively()
        }
    }

    @Test fun mediaStorePublishesFullSizedFilesWithMetadata() {
        val photo = PhotoFile.identify(File(context.filesDir,"photo.jpg"), "photo.jpg")
        val resolver = context.contentResolver
        val root = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        for (format in ExportFormat.entries) {
            val name = "qy24-export-${UUID.randomUUID()}.${format.extension}"
            val request = ExportRequest(photo, name, Edits(), format, 95, ExportSpace.P3,
                WatermarkSpec(keepExif = true))
            var output: android.net.Uri? = null
            try {
                val size = ExportTask().use { ExportEngine.save(request, resolver, context.cacheDir, null, it) }
                resolver.query(root, arrayOf("_id", "is_pending", "_size"), "_display_name=?", arrayOf(name), null)!!.use {
                    assertTrue("Missing published ${format.title}", it.moveToFirst())
                    output = ContentUris.withAppendedId(root, it.getLong(0))
                    assertEquals(0, it.getInt(1))
                    assertTrue(it.getLong(2) > 0L)
                }
                if (format != ExportFormat.TIFF) resolver.openFileDescriptor(checkNotNull(output), "r")!!.use {
                    val exif = ExifInterface(it.fileDescriptor)
                    assertEquals(size[0], exif.getAttributeInt("PixelXDimension", -1))
                    assertEquals(size[1], exif.getAttributeInt("PixelYDimension", -1))
                }
            } finally {
                output?.let { resolver.delete(it, null, null) }
            }
        }
    }

    @Test fun cancelAnActiveNativeExportAndRemovePendingMedia() {
        val photo = PhotoFile.identify(File(context.filesDir,"photo.jpg"), "photo.jpg")
        val name = "qy24-cancel-${UUID.randomUUID()}.png"
        val edits = Edits(geometry = Geometry(angle = 3.48f),
            pro = Pros().set(Control.Texture, .45f).set(Control.Dehaze, .38f))
        val request = ExportRequest(photo, name, edits, ExportFormat.PNG, 95, ExportSpace.P3, WatermarkSpec())
        val resolver = context.contentResolver
        val worker = Executors.newSingleThreadExecutor()
        try {
            ExportTask().use { task ->
                val result = worker.submit<IntArray> { ExportEngine.save(request, resolver, context.cacheDir, null, task) }
                try {
                    val timeout = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
                    while (task.progress() < 0 && !result.isDone && System.nanoTime() < timeout) Thread.sleep(5)
                    assertTrue("Native encoder did not start", task.progress() >= 0)
                    task.cancel()
                    try {
                        result.get(15, TimeUnit.SECONDS)
                        fail("Cancelled export unexpectedly finished")
                    } catch (error: ExecutionException) {
                        assertTrue(error.cause is java.io.IOException || error.cause is OperationCanceledException)
                    }
                } finally {
                    task.cancel()
                    worker.shutdown()
                    assertTrue("Export thread remained active", worker.awaitTermination(20, TimeUnit.SECONDS))
                }
            }
            resolver.query(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), arrayOf("_id"),
                "_display_name=?", arrayOf(name), null)!!.use { assertFalse(it.moveToFirst()) }
        } finally {
            worker.shutdownNow()
        }
    }
}
