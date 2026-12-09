package studio.qingying.raw

import android.content.ContentResolver
import android.content.ContentValues
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.CancellationSignal
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.Process
import android.provider.MediaStore
import android.system.Os
import android.system.OsConstants
import kotlinx.coroutines.asCoroutineDispatcher
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors

internal data class ExportRequest(
    val photo: PhotoFile,
    val name: String,
    val edits: Edits,
    val format: ExportFormat,
    val quality: Int,
    val space: ExportSpace,
    val watermark: WatermarkSpec
)

internal class ExportTask : AutoCloseable {
    val signal = CancellationSignal()
    val handle = NativeRaw.createExportTask()
    @Volatile var saving = false
    @Volatile private var committing = false
    @Volatile var completedPhotos = 0

    @Synchronized fun cancel() {
        if (committing) return
        signal.cancel()
        NativeRaw.cancelExportTask(handle)
    }

    fun finishCopy(write: () -> Unit) {
        synchronized(this) {
            signal.throwIfCanceled()
            committing = true
        }
        try {
            write()
        } finally {
            synchronized(this) { committing = false }
        }
    }

    fun progress() = NativeRaw.exportProgress(handle)
    override fun close() = NativeRaw.closeExportTask(handle)
}

internal object ExportEngine {
    val dispatcher = Executors.newSingleThreadExecutor { task ->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            task.run()
        }, "qingying-export")
    }.asCoroutineDispatcher()

    fun save(request: ExportRequest, resolver: ContentResolver, cache: File, target: Uri?, task: ExportTask): IntArray {
        task.signal.throwIfCanceled()
        return editorTrace("qy.export.total") {
            if (target == null) saveToAlbum(request, resolver, cache, task)
            else saveToUri(request, resolver, cache, target, task)
        }
    }

    private fun saveToAlbum(request: ExportRequest, resolver: ContentResolver, cache: File, task: ExportTask): IntArray {
        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = resolver.insert(collection, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, request.name)
            put(MediaStore.MediaColumns.MIME_TYPE, request.format.mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/清影")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }) ?: throw IOException("无法在相册创建照片")
        var published = false
        try {
            val size = resolver.openFileDescriptor(uri, "rw")?.use { fd ->
                val direct = runCatching {
                    Os.lseek(fd.fileDescriptor, 0, OsConstants.SEEK_SET)
                    Os.fstat(fd.fileDescriptor).st_mode.let(OsConstants::S_ISREG)
                }.getOrDefault(false)
                if (direct) {
                    render(request, File(""), cache, task, fd).also {
                        task.saving = true
                        editorTrace("qy.export.write_sync") { Os.fsync(fd.fileDescriptor) }
                    }
                } else null
            } ?: saveToUri(request, resolver, cache, uri, task)
            task.signal.throwIfCanceled()
            editorTrace("qy.export.verify_output") {
                val descriptor = resolver.openFileDescriptor(uri, "r") ?: throw IOException("无法校验输出文件")
                descriptor.use {
                    if (it.statSize <= 0) throw IOException("输出文件为空")
                    if (request.format != ExportFormat.TIFF) {
                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeFileDescriptor(it.fileDescriptor, null, bounds)
                        if (bounds.outWidth != size[0] || bounds.outHeight != size[1]) throw IOException("输出尺寸校验失败")
                    }
                }
            }
            task.signal.throwIfCanceled()
            if (resolver.update(uri, ContentValues().apply {
                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                }, null, null) != 1) throw IOException("无法发布到相册")
            published = true
            return size
        } finally {
            if (!published) editorTrace("qy.export.cleanup") { runCatching { resolver.delete(uri, null, null) } }
        }
    }

    private fun saveToUri(request: ExportRequest, resolver: ContentResolver, cache: File, uri: Uri, task: ExportTask): IntArray {
        val temp = File.createTempFile("rawstudio-export-", ".${request.format.extension}", cache)
        try {
            val result = render(request, temp, cache, task)
            task.signal.throwIfCanceled()
            task.saving = true
            task.finishCopy {
                editorTrace("qy.export.copy") {
                    val stream = resolver.openOutputStream(uri, "wt") ?: throw IOException("目标不可写")
                    stream.use { to -> temp.inputStream().use { it.copyTo(to, 128 * 1024) } }
                }
            }
            return result
        } finally {
            editorTrace("qy.export.cleanup") { temp.delete() }
        }
    }

    private fun render(request: ExportRequest, output: File, cache: File, task: ExportTask,
                       target: ParcelFileDescriptor? = null): IntArray {
        val logo = if (request.watermark.enabled) readLogo(request.watermark.logo) else null
        return try {
            request.photo.export(output, request.edits, request.format, request.quality, request.space, request.watermark,
                logo, task = task.handle, tileCache = cache, cancellation = task.signal, target = target)
        } finally {
            logo?.recycle()
        }
    }
}
