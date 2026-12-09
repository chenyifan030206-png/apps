package studio.qingying.raw

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import java.security.MessageDigest
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlin.math.roundToInt

internal enum class ExportFormat(val title: String, val mimeType: String, val extension: String, val codec: Int) {
    JPEG("JPEG", "image/jpeg", "jpg", 0),
    PNG("PNG", "image/png", "png", 1),
    TIFF("16-bit TIFF", "image/tiff", "tiff", 2)
}

internal enum class ExportSpace(val title:String) { SRGB("sRGB"), P3("Display P3"), Adobe("Adobe RGB") }

internal class PhotoFile private constructor(val file: File, private val kind: Int, val format: String) {
    fun preview(edge: Int = PROXY_EDGE): Proxy = when (kind) {
        RAW -> NativeRaw.decode(file.absolutePath, edge)
        ANDROID -> withBitmap(edge) { NativeRaw.rasterPreview(it, edge) }
        else -> NativeRaw.filePreview(file.absolutePath, kind, edge)
    }

    fun buildTileStore(output: File, signal: android.os.CancellationSignal) {
        fun write(bitmap: Bitmap?) = NativeRaw.buildTileStore(file.absolutePath, bitmap, kind, output.absolutePath, signal)
        if (kind == ANDROID) withBitmap(null, work = ::write) else write(null)
    }

    private var exportReaders = 0
    private var retired = false

    @Synchronized fun retainForExport(): AutoCloseable {
        check(!retired)
        exportReaders++
        return AutoCloseable {
            synchronized(this) {
                exportReaders--
                if (retired && exportReaders == 0) file.delete()
            }
        }
    }

    @Synchronized fun retireStagedFile() {
        retired = true
        if (exportReaders == 0) file.delete()
    }

    private var sourceFingerprint: Triple<Long, Long, String>? = null
    fun fingerprint(signal: CancellationSignal): String {
        val length = file.length()
        val modified = file.lastModified()
        synchronized(this) {
            sourceFingerprint?.takeIf { it.first == length && it.second == modified }?.let { return it.third }
        }
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(128 * 1024)
            while (true) {
                signal.throwIfCanceled()
                val size = input.read(buffer)
                if (size < 0) break
                digest.update(buffer, 0, size)
            }
        }
        val hash = digest.digest().joinToString("") { "%02x".format(it) }
        if (length != file.length() || modified != file.lastModified()) throw IOException("原始照片在读取时变化")
        synchronized(this) { sourceFingerprint = Triple(length, modified, hash) }
        return hash
    }

    val metadata: ShotMetadata by lazy { ShotMetadata.read(file) }

    fun export(output: File, edits: Edits, format: ExportFormat, quality: Int,
               space: ExportSpace = ExportSpace.SRGB, watermark: WatermarkSpec? = null,
               logo: Bitmap? = null, workers: Int = 2, task: Long = 0, tileCache: File? = null,
               cancellation: CancellationSignal = CancellationSignal(), target: ParcelFileDescriptor? = null): IntArray {
        val builder = watermark?.takeIf { it.enabled }?.let { ExportWatermark(it, metadata, logo) }
        fun write(bitmap: Bitmap?, raster: Int = -1) = NativeRaw.exportPhoto(file.absolutePath, bitmap,
            kind, output.absolutePath, format.codec, edits.ev, edits.warmth, edits.tint,
            edits.contrast, edits.shadows, edits.highlights, edits.crop, quality, edits.rendererPacket(),
            space.ordinal, builder, workers, task, raster, target?.fd ?: -1)
        return editorTrace("qy.export.total_native_and_metadata") {
            try {
                cancellation.throwIfCanceled()
                val lease = tileCache?.let { editorTrace("qy.export.full_source_lookup") {
                    openExistingFullSource(this, it, cancellation)
                } }
                val size = lease.use { source ->
                    if (source != null) {
                        val cached = write(null, source.fd)
                        if (cached.isNotEmpty()) cached else exportOriginal(::write)
                    } else exportOriginal(::write)
                }
                cancellation.throwIfCanceled()
                if (watermark?.keepExif == true && format != ExportFormat.TIFF)
                    editorTrace("qy.export.metadata") {
                        if (target == null) copyOutputExif(file, output, size)
                        else {
                            android.system.Os.lseek(target.fileDescriptor, 0, android.system.OsConstants.SEEK_SET)
                            copyOutputExif(file, androidx.exifinterface.media.ExifInterface(target.fileDescriptor), size)
                        }
                    }
                size
            } finally {
                editorTrace("qy.export.cleanup") { builder?.close() }
            }
        }
    }

    private fun exportOriginal(write: (Bitmap?, Int) -> IntArray): IntArray =
        if (kind == ANDROID) withBitmap(null, exportDecode = true) { write(it, -1) } else write(null, -1)

    private inline fun <T> withBitmap(maxEdge: Int?, exportDecode: Boolean = false, work: (Bitmap) -> T): T {
        val extendedSrgb = ColorSpace.get(ColorSpace.Named.EXTENDED_SRGB)
        val srgb = ColorSpace.get(ColorSpace.Named.SRGB)
        val bitmap = editorTrace(if (exportDecode) "qy.export.decode_bitmap" else "qy.decode_bitmap") {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
            val mime = info.mimeType.lowercase(Locale.ROOT)
            if (mime !in rasterMimeTypes && format != "ICO")
                throw IOException("无法识别此照片格式")
            val width = info.size.width
            val height = info.size.height
            if (width <= 0 || height <= 0 || width.toLong() * height > MAX_PIXELS)
                throw IOException("照片超过 4500 万像素")
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetColorSpace(extendedSrgb)
            val largest = maxOf(width, height)
            if (maxEdge != null && largest > maxEdge) {
                val scale = maxEdge.toDouble() / largest
                decoder.setTargetSize((width * scale).roundToInt().coerceAtLeast(1),
                    (height * scale).roundToInt().coerceAtLeast(1))
            }
        } }
        try {
            if (bitmap.colorSpace != extendedSrgb && bitmap.colorSpace != srgb)
                throw IOException("无法转换照片色彩空间")
            return work(bitmap)
        } finally {
            bitmap.recycle()
        }
    }

    companion object {
        private const val RAW = 0
        private const val ANDROID = 1
        private const val TIFF = 2
        private const val RASTER_FALLBACK = 3
        private const val JP2 = 4
        private const val J2K = 5
        private const val JXL = 6
        private const val PROXY_EDGE = 1400
        private const val MAX_PIXELS = 45_000_000L
        private val rasterMimeTypes = setOf("image/jpeg", "image/png", "image/gif", "image/webp",
            "image/bmp", "image/x-ms-bmp", "image/vnd.microsoft.icon", "image/x-icon", "image/x-ico",
            "image/heif", "image/heic", "image/avif", "image/wbmp")
        private val rawExtensions = setOf("raw", "arw", "srf", "sr2", "dng", "crw", "cr2", "cr3",
            "nef", "nrw", "raf", "orf", "rw2", "rwl", "pef", "ptx", "srw", "erf", "x3f",
            "3fr", "fff", "iiq", "mef", "mos", "mrw", "mdc", "kdc", "dcr", "dcs", "cap",
            "bay", "cine", "cs1", "dc2", "drf", "eip", "gpr", "ia", "obm", "r3d", "rdc", "sti")
        private val fallbackExtensions = setOf("tga", "ppm", "pgm", "pnm", "psd", "hdr", "pic")

        fun identify(file: File, displayName: String): PhotoFile {
            val header = file.inputStream().buffered().use { stream ->
                val bytes = ByteArray(64)
                val count = stream.read(bytes)
                bytes.copyOf(count.coerceAtLeast(0))
            }
            fun at(offset: Int, vararg bytes: Int) = bytes.indices.all {
                offset + it < header.size && (header[offset + it].toInt() and 0xff) == bytes[it]
            }
            fun ascii(offset: Int, text: String) = at(offset, *text.map(Char::code).toIntArray())
            val extension = displayName.substringAfterLast('.', "").lowercase(Locale.ROOT)
            val platformFormat = when {
                at(0, 0xff, 0xd8, 0xff) -> "JPEG"
                at(0, 0x89) && ascii(1, "PNG\r\n\u001a\n") -> "PNG"
                ascii(0, "GIF87a") || ascii(0, "GIF89a") -> "GIF"
                ascii(0, "RIFF") && ascii(8, "WEBP") -> "WebP"
                ascii(0, "BM") -> "BMP"
                ascii(4, "ftyp") && (8..header.size - 4 step 4).filter { it != 12 }.any {
                    ascii(it, "avif") || ascii(it, "avis")
                } -> "AVIF"
                ascii(4, "ftyp") && (8..header.size - 4 step 4).filter { it != 12 }.any {
                    listOf("heic", "heix", "hevc", "hevx", "mif1", "msf1").any { brand -> ascii(it, brand) }
                } -> "HEIF"
                at(0, 0, 0, 1, 0) -> "ICO"
                else -> null
            }
            if (platformFormat != null) return PhotoFile(file, ANDROID, platformFormat)
            if (at(0, 0, 0, 0, 12) && ascii(4, "jP  ") && at(8, 13, 10, 135, 10))
                return PhotoFile(file, JP2, "JPEG 2000")
            if (at(0, 0xff, 0x4f, 0xff, 0x51)) return PhotoFile(file, J2K, "JPEG 2000")
            if (at(0, 0xff, 0x0a) ||
                (at(0, 0, 0, 0, 12) && ascii(4, "JXL ") && at(8, 13, 10, 135, 10)))
                return PhotoFile(file, JXL, "JPEG XL")
            val tiff = at(0, 0x49, 0x49, 42, 0) || at(0, 0x4d, 0x4d, 0, 42) ||
                at(0, 0x49, 0x49, 43, 0) || at(0, 0x4d, 0x4d, 0, 43)
            if (extension in rawExtensions || NativeRaw.isRaw(file.absolutePath))
                return PhotoFile(file, RAW, "RAW")
            if (tiff) return PhotoFile(file, TIFF, "TIFF")
            if (ascii(0, "8BPS") || ascii(0, "#?RADIANCE") || ascii(0, "#?RGBE") ||
                ascii(0, "P5") || ascii(0, "P6") || extension in fallbackExtensions)
                return PhotoFile(file, RASTER_FALLBACK, extension.uppercase(Locale.ROOT).ifEmpty { "图像" })
            return PhotoFile(file, ANDROID, "图像")
        }
    }
}
