package studio.qingying.raw

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.ColorSpace
import android.graphics.Rect
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.util.LruCache
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

internal const val TILE_EDGE = 512
private const val DiskBudget = 1024L * 1024 * 1024
private val rasterGenerationLock = Any()

internal fun openExistingFullSource(photo: PhotoFile, cacheDirectory: File, signal: CancellationSignal): ParcelFileDescriptor? {
    val directory = File(cacheDirectory, "native-tiles")
    if (directory.listFiles().orEmpty().none { it.name.startsWith("fp32-v1-") && it.extension == "bin" }) return null
    val file = File(directory, "fp32-v1-${photo.fingerprint(signal)}.bin")
    // The open descriptor pins the raster even if a background job evicts its directory entry.
    val descriptor = try {
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    } catch (_: java.io.FileNotFoundException) {
        return null
    }
    file.setLastModified(System.currentTimeMillis())
    return descriptor
}
private val tileWorkers = Executors.newFixedThreadPool(2) { task ->
    Thread({
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
        task.run()
    }, "qingying-detail")
}

internal fun closeTileSession(session: SourceSession) {
    tileWorkers.execute(session::close)
}

internal suspend fun <Result> tileWork(action: (CancellationSignal) -> Result): Result =
    suspendCancellableCoroutine { continuation ->
        val signal = CancellationSignal()
        continuation.invokeOnCancellation { signal.cancel() }
        tileWorkers.execute {
            if (continuation.isActive) continuation.resumeWith(runCatching { action(signal) })
        }
    }

internal data class SourceSession(
    val sessionId: Long,
    val sourceFingerprint: String,
    val originalWidth: Int,
    val originalHeight: Int,
    val orientation: Int,
    val provider: NativeTileProvider
) : AutoCloseable {
    override fun close() = provider.close()
    val workingColorSpace: String get() = "Linear Rec.2020"

    companion object {
        private val sequence = AtomicLong()
        fun open(photo: PhotoFile, cacheDirectory: File, signal: CancellationSignal): SourceSession {
            val fingerprint = photo.fingerprint(signal)
            val orientation = runCatching {
                ExifInterface(photo.file).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
            val provider = NativeTileProvider.open(photo, cacheDirectory, fingerprint, orientation, signal)
            return SourceSession(sequence.incrementAndGet(), fingerprint, provider.width, provider.height, orientation, provider)
        }
    }
}

internal fun Edits.supportsJpegRegion(): Boolean =
    crop == 0 && geometry == Geometry() && canUseGpuPreview() &&
        listOf(Control.Texture, Control.Clarity, Control.Dehaze, Control.Vignette).none { pro[it] != 0f }

internal class NativeTileProvider private constructor(
    private val photo: PhotoFile,
    private val cacheFile: File?,
    private val loadFull: ((CancellationSignal) -> NativeTileProvider)?,
    val width: Int,
    val height: Int
) {
    val usesRegionDecoder: Boolean get() = cacheFile == null
    private val extendedSrgb = ColorSpace.get(ColorSpace.Named.EXTENDED_SRGB)

    private var fullProvider: NativeTileProvider? = null
    private var regionDecoder: BitmapRegionDecoder? = null
    private var rasterHandle = 0L
    private var readers = 0
    private var closed = false

    fun close() {
        synchronized(this) {
            closed = true
            if (readers == 0) release()
        }
    }

    private fun release() {
        fullProvider?.close()
        fullProvider = null
        regionDecoder?.recycle()
        regionDecoder = null
        if (rasterHandle != 0L) NativeRaw.closeTileRaster(rasterHandle)
        rasterHandle = 0
    }

    fun render(area: TileArea, edits: Edits, signal: CancellationSignal): Bitmap {
        synchronized(this) {
            signal.throwIfCanceled()
            check(!closed)
            readers++
        }
        try {
            return renderTile(area, edits, signal)
        } finally {
            synchronized(this) {
                if (--readers == 0 && closed) release()
            }
        }
    }

    private fun renderTile(area: TileArea, edits: Edits, signal: CancellationSignal): Bitmap {
        if (cacheFile == null && !edits.supportsJpegRegion()) {
            val full = synchronized(this) {
                fullProvider ?: checkNotNull(loadFull)(signal).also { fullProvider = it }
            }
            return full.render(area, edits, signal)
        }
        val basic = floatArrayOf(edits.ev, edits.warmth, edits.tint, edits.contrast, edits.shadows, edits.highlights)
        val packet = edits.rendererPacket()
        val target = Bitmap.createBitmap(area.width, area.height, Bitmap.Config.ARGB_8888).apply { setHasAlpha(false) }
        try {
            val rendered = if (cacheFile != null) {
                val raster = synchronized(this) {
                    if (rasterHandle == 0L) rasterHandle = NativeRaw.openTileRaster(cacheFile.absolutePath)
                    rasterHandle
                }
                NativeRaw.renderTile(raster, null, target, area.x, area.y, area.width, area.height,
                    edits.crop, basic, packet, signal)
            } else {
                val decoder = synchronized(this) {
                    regionDecoder ?: (BitmapRegionDecoder.newInstance(photo.file.absolutePath, false)
                        ?: throw IOException("无法打开 JPEG 区域解码器")).also { regionDecoder = it }
                }
                val bitmap = editorTrace("qy.tile.region_decode") {
                    synchronized(decoder) {
                        signal.throwIfCanceled()
                        decoder.decodeRegion(Rect(area.x, area.y, area.x + area.width, area.y + area.height),
                            BitmapFactory.Options().apply {
                                inPreferredConfig = Bitmap.Config.ARGB_8888
                                inPreferredColorSpace = extendedSrgb
                            }) ?: throw IOException("JPEG 区域解码失败")
                    }
                }
                try {
                    NativeRaw.renderTile(0, bitmap, target, 0, 0, area.width, area.height, 0, basic, packet, signal)
                } finally {
                    bitmap.recycle()
                }
            }
            signal.throwIfCanceled()
            if (!rendered) throw IOException("无法显影原图细节")
            return target
        } catch (error: Throwable) {
            target.recycle()
            throw error
        }
    }

    companion object {
        fun open(photo: PhotoFile, cacheDirectory: File, fingerprint: String, orientation: Int,
                 signal: CancellationSignal, allowRegion: Boolean = true): NativeTileProvider {
            if (allowRegion && photo.format == "JPEG" && orientation <= ExifInterface.ORIENTATION_NORMAL) {
                val meta = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(photo.file.absolutePath, meta)
                if (meta.outWidth > 0 && meta.outHeight > 0 && meta.outColorSpace?.isSrgb == true)
                    return NativeTileProvider(photo, null, { cancellation ->
                        open(photo,cacheDirectory,fingerprint,orientation,cancellation,allowRegion=false)
                    }, meta.outWidth, meta.outHeight)
            }
            // Full-size development is serial because LibRaw owns a full demosaiced frame during this call.
            return synchronized(rasterGenerationLock) {
                signal.throwIfCanceled()
                val directory = File(cacheDirectory, "native-tiles").apply { mkdirs() }
                val file = File(directory, "fp32-v1-$fingerprint.bin")
                if (!file.isFile) {
                    var retained = directory.listFiles().orEmpty().filter { it.extension == "bin" }.sumOf(File::length)
                    val reserve = 45_000_000L * 16 + 16
                    for (entry in directory.listFiles().orEmpty().sortedBy(File::lastModified)) {
                        if (retained + reserve <= DiskBudget) break
                        val length = entry.length()
                        if (entry.extension == "bin" && entry.delete()) retained -= length
                    }
                    val temporary = File.createTempFile("tiles-", ".part", directory)
                    try {
                        photo.buildTileStore(temporary, signal)
                        signal.throwIfCanceled()
                        if (!temporary.renameTo(file)) throw IOException("无法提交原图细节缓存")
                    } finally {
                        temporary.delete()
                    }
                }
                val header = ByteArray(16)
                file.inputStream().buffered().use { check(it.read(header) == header.size) }
                val fields = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
                val version = fields.int
                val width = fields.int
                val height = fields.int
                if (version != 1 || width <= 0 || height <= 0 || file.length() != 16 + width.toLong() * height * 16) {
                    file.delete()
                    throw IOException("原图细节缓存不完整")
                }
                file.setLastModified(System.currentTimeMillis())
                NativeTileProvider(photo, file, null, width, height)
            }
        }
    }
}

internal data class TileArea(val x: Int, val y: Int, val width: Int, val height: Int)
internal data class DetailTile(val area: TileArea, val bitmap: Bitmap)
internal class TileStore(budgetBytes: Int) {
    private data class Key(val edits: Edits, val area: TileArea)
    private val tiles = object : LruCache<Key, Bitmap>(budgetBytes) {
        override fun sizeOf(key: Key, value: Bitmap) = value.allocationByteCount
    }
    fun get(edits: Edits, area: TileArea): Bitmap? = tiles.get(Key(edits, area))
    fun put(edits: Edits, tile: DetailTile) { tiles.put(Key(edits, tile.area), tile.bitmap) }
}

internal class TileScheduler(private val source: SourceSession, budgetBytes: Int) {
    private val store = TileStore(budgetBytes)

    suspend fun render(edits: Edits, areas: List<TileArea>, publish: (DetailTile) -> Unit) {
        for (area in areas) {
            val bitmap = store.get(edits, area) ?: tileWork { source.provider.render(area, edits, it) }.also {
                store.put(edits, DetailTile(area, it))
            }
            publish(DetailTile(area, bitmap))
        }
    }
}
