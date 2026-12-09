package studio.qingying.raw

import android.app.Application
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.provider.DocumentsContract
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.CancellationSignal
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.json.JSONArray
import java.util.UUID
import java.io.File
import java.io.IOException
import java.util.Locale
import java.security.MessageDigest
import kotlin.math.*

data class Proxy(val width: Int, val height: Int, val rgb: FloatArray, val camera: String, val iso: Float,
                 val alpha: FloatArray? = null, val sceneReferred: Boolean = true)

data class Edits(
    val ev: Float = 0f, val warmth: Float = 0f, val tint: Float = 0f,
    val contrast: Float = 0f, val shadows: Float = 0f, val highlights: Float = 0f,
    val crop: Int = 0,
    val pro: Pros = Pros(),
    val geometry: Geometry = Geometry(),
    val masks: List<MaskLayer> = emptyList()
) {
    fun json() = JSONObject().apply {
        put("version", 2)
        put("ev", ev.toDouble())
        put("warmth", warmth.toDouble())
        put("tint", tint.toDouble())
        put("contrast", contrast.toDouble())
        put("shadows", shadows.toDouble())
        put("highlights", highlights.toDouble())
        put("crop", crop)
        if (pro != Pros()) put("pro", pro.json())
        if (geometry != Geometry()) put("geometry", geometry.json())
        if (masks.isNotEmpty()) put("masks", JSONArray(masks.map { it.json() }))
    }

    companion object {
        fun read(encoded: String): Edits {
            val json = JSONObject(encoded)
            require(json.getInt("version") in 1..2)
            fun value(name: String, range: ClosedFloatingPointRange<Float>): Float {
                val value = json.getDouble(name).toFloat()
                require(value.isFinite() && value in range)
                return value
            }
            val layers = json.optJSONArray("masks") ?: JSONArray()
            return Edits(value("ev", -5f..5f), value("warmth", -1f..1f), value("tint", -1f..1f),
                value("contrast", -1f..1f), value("shadows", -1f..1f), value("highlights", -1f..1f),
                json.getInt("crop").also { require(it in 0..3) }, Pros.read(json.optJSONObject("pro")),
                Geometry.read(json.optJSONArray("geometry")),
                List(minOf(layers.length(), 24)) { MaskLayer.read(layers.getJSONObject(it)) })
        }
    }
}

internal object NativeRaw {
    init { System.loadLibrary("qingying") }
    external fun buildTileStore(source: String, bitmap: Bitmap?, kind: Int, destination: String,
                                cancellation: CancellationSignal)
    external fun nextLabFrame(display: Long, surface: Long): Long
    external fun labFrameTimes(display: Long, surface: Long, frame: Long): LongArray
    external fun openTileRaster(path: String): Long
    external fun closeTileRaster(source: Long)
    external fun renderTile(source: Long, bitmap: Bitmap?, output: Bitmap, left: Int, top: Int, width: Int, height: Int,
                            crop: Int, basic: FloatArray, pro: FloatArray?, cancellation: CancellationSignal): Boolean
    external fun decode(path: String, edge: Int = 1400): Proxy
    external fun isRaw(path: String): Boolean
    external fun rasterPreview(bitmap: Bitmap, edge: Int = 1400): Proxy
    external fun filePreview(path: String, kind: Int, edge: Int = 1400): Proxy
    external fun exportPhoto(path: String, bitmap: Bitmap?, kind: Int, output: String, codec: Int,
                             ev: Float, warmth: Float, tint: Float, contrast: Float, shadows: Float,
                             highlights: Float, crop: Int, quality: Int, pro: FloatArray?, destination: Int, watermark: ExportWatermark?,
                             workers: Int, task: Long, rasterFd: Int, outputFd: Int): IntArray
    external fun createExportTask(): Long
    external fun cancelExportTask(task: Long)
    external fun closeExportTask(task: Long)
    external fun exportProgress(task: Long): Int
    external fun createPreviewSource(rgb: FloatArray, alpha: FloatArray?, width: Int, height: Int, sceneReferred: Boolean): Long
    external fun closePreviewSource(source: Long)
    external fun renderProfessional(rgb: FloatArray, alpha: FloatArray?, width: Int, height: Int, sceneReferred: Boolean,
                                    ev: Float, warmth: Float, tint: Float, contrast: Float, shadows: Float,
                                    highlights: Float, crop: Int, pro: FloatArray?, signal: CancellationSignal?, edge: Int,
                                    overlayOnly: Boolean, source: Long = 0): IntArray?
    external fun matrix(ev: Float, warmth: Float, tint: Float): FloatArray
    external fun renderCpu(rgb: FloatArray, ev: Float, warmth: Float, tint: Float,
                           contrast: Float, shadows: Float, highlights: Float,
                           alpha: FloatArray? = null, sceneReferred: Boolean = true): IntArray
}

internal class EditorModel(app: Application) : AndroidViewModel(app) {
    private val resolver = app.contentResolver
    private val store = app.getSharedPreferences("raw_projects", Context.MODE_PRIVATE)
    private val editSaver = ProjectEditSaver(store)
    private val cache = app.cacheDir
    var tileSource by mutableStateOf<PhotoFile?>(null)
        private set
    private var input: PhotoFile? = null
    private var source: Uri? = null
    private var editorSequence: List<String> = emptyList()
    private var pendingPhoto: Uri? = null
    private var openGeneration = 0L
    private var openJob: kotlinx.coroutines.Job? = null
    @OptIn(ExperimentalCoroutinesApi::class)
    private val thumbnailDispatcher = Dispatchers.IO.limitedParallelism(2)
    private val thumbnailRevisions = androidx.compose.runtime.mutableStateMapOf<String, Long>()
    fun thumbnailRevision(uri: String): Long = thumbnailRevisions[uri] ?: 0L
    private val thumbnailMemory = object : android.util.LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }
    private val thumbnailDir = File(cache, "photo_library").apply { mkdirs() }
    var watermark by mutableStateOf(WatermarkSpec.read(store.getString("watermark-preset", null)))
        private set

    fun applyWatermark(value: WatermarkSpec) {
        watermark = value
        val global = value.copy(enabled = false, cameraOverride = "", settingsOverride = "")
        val editor = store.edit().putString("watermark-preset", global.encode())
        source?.let { editor.putString("watermark-photo:$it", value.encode()) }
        editor.apply()
    }

    suspend fun watermarkMetadata(): ShotMetadata {
        val file = input
        return withContext(Dispatchers.IO) { file?.metadata ?: ShotMetadata() }
    }

    suspend fun importWatermarkLogo(uri: Uri): String = withContext(Dispatchers.IO) {
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
            require(info.mimeType == "image/png") { "请选择透明 PNG" }
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val scale = minOf(1f, 1024f / maxOf(info.size.width, info.size.height))
            if (scale < 1f) decoder.setTargetSize(
                (info.size.width * scale).toInt().coerceAtLeast(1),
                (info.size.height * scale).toInt().coerceAtLeast(1))
        }
        val target = File(getApplication<Application>().filesDir, "watermark-logo-${UUID.randomUUID()}.png")
        try {
            target.outputStream().use { if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) throw IOException("图形不可保存") }
            target.absolutePath
        } catch (error: Exception) {
            target.delete()
            throw error
        } finally {
            bitmap.recycle()
        }
    }

    var catalog by mutableStateOf(runCatching {
        PhotoCatalog.decode(store.getString("library-v1", "").orEmpty())
    }.getOrDefault(PhotoCatalog()))
        private set
    var inLibrary by mutableStateOf(true)
        private set
    var libraryAlbum by mutableStateOf<String?>(null)
    var libraryRating by mutableIntStateOf(-1)
    var libraryExact by mutableStateOf(false)
    var libraryQuery by mutableStateOf("")
    var librarySort by mutableStateOf(LibrarySort.Recent)
    val visiblePhotos: List<LibraryPhoto>
        get() = catalog.visible(libraryAlbum, libraryRating, libraryExact, librarySort, libraryQuery)
    val currentPhoto: LibraryPhoto?
        get() = catalog.photos.find { it.uri == source?.toString() }
    val recentPhoto: LibraryPhoto?
        get() {
            val recent = source?.toString() ?: store.getString("last", null)
            return catalog.photos.find { it.uri == recent }
        }

    var autoAnalyzing by mutableStateOf(false)
        private set
    private var autoFrame: Proxy? = null
    private var autoStats: PhotoStats? = null
    private var autoBaseline: Edits? = null
    private var autoResult: Edits? = null
    private val undoStack = ArrayDeque<Edits>()
    private val redoStack = ArrayDeque<Edits>()
    private var gestureStart: Edits? = null
    private var revision = 0L
    private var savedProject: Pair<String, Edits>? = null
    var dragPreview by mutableStateOf(false)
        private set
    val navigation = PhotoNavigation()
    var panelDragging by mutableStateOf(false)
    var recentTool by mutableIntStateOf(store.getInt("editor-tool", 1))
        private set

    fun selectTool(page: Int) {
        finishEdit()
        preview(null)
        photoTool = null
        if (page != 8) clearMaskInteraction()
        else {
            val eligible = edits.masks.filter { layer -> layer.shapes.none { it.type.repair } }
            val selected = eligible.find { it.id == selectedMask } ?: eligible.lastOrNull()
            selected?.let { inspectMask(it.id) }
        }
        if (recentTool != page) {
            recentTool = page
            store.edit().putInt("editor-tool", page).apply()
        }
    }

    var selectedMask by mutableStateOf<String?>(null)
    var overlayMask by mutableStateOf<String?>(null)
    var overlayPolicy by mutableStateOf(OverlayPolicy.Auto)
        private set
    var maskInteraction by mutableStateOf(MaskInteraction.Selecting)
        private set

    fun inspectMask(id: String, interaction: MaskInteraction = MaskInteraction.Selecting) {
        selectedMask = id
        overlayMask = id
        maskInteraction = interaction
    }

    fun adjustMaskEffect(id: String, transform: (MaskLayer) -> MaskLayer) {
        maskInteraction = MaskInteraction.Adjusting
        changeMask(id, transform)
    }

    fun setMaskOverlayPolicy(policy: OverlayPolicy) {
        overlayPolicy = policy
        selectedMask?.let { inspectMask(it, MaskInteraction.Inspecting) }
    }

    fun clearMaskInteraction() {
        overlayMask = null
        maskInteraction = MaskInteraction.Selecting
    }

    fun effectiveOverlayMask(): String? = when (overlayPolicy) {
        OverlayPolicy.Off -> null
        OverlayPolicy.Auto -> overlayMask.takeUnless { maskInteraction == MaskInteraction.Adjusting }
        OverlayPolicy.Always -> overlayMask
    }
    var photoTool by mutableStateOf<PhotoTool?>(null)
    private var shapeTarget = 0
    private var repairTarget by mutableStateOf<CurvePoint?>(null)
    val photoHint: String? get() = when {
        repairTarget != null -> "点选取样位置"
        else -> photoTool?.label
    }

    var proxy by mutableStateOf<Proxy?>(null)
        private set
    var edits by mutableStateOf(Edits())
        private set
    var title by mutableStateOf("")
        private set
    var status by mutableStateOf("")
        private set
    var busy by mutableStateOf(false)
        private set
    var previewOverride by mutableStateOf<Edits?>(null)
        private set
    var savedPresets by mutableStateOf(readPresets())
        private set
    var favorites by mutableStateOf(store.getStringSet("preset_favorites",emptySet()).orEmpty().toSet())
        private set
    var versions by mutableStateOf<List<Pair<String,Edits>>>(emptyList())
        private set
    var copiedSettings by mutableStateOf<Edits?>(null)
        private set
    var canUndo by mutableStateOf(false)
        private set
    var canRedo by mutableStateOf(false)
        private set
    var quality by mutableStateOf(95)
    var exportSpace by mutableStateOf(ExportSpace.SRGB)
    var exportFormat by mutableStateOf(ExportFormat.JPEG)
    var inputFormat by mutableStateOf("")
        private set

    init {
        // This folder contains only fully disposable source copies and staged JPEGs.
        cache.listFiles()?.filter { it.name.startsWith("rawstudio-") }?.forEach(File::delete)
        migrateCatalog()
    }

    private fun migrateCatalog() {
        if (store.getBoolean("library-migrated", false)) return
        val last = store.getString("last", null)
        val legacy = store.all.toList().mapNotNull { (uri, value) ->
            if (!uri.startsWith("content://") || value !is String || !value.contains("\"crop\"")) null else uri to value
        }
        viewModelScope.launch {
            val entries = withContext(Dispatchers.IO) {
                legacy.mapNotNull { (key, value) ->
                    val uri = Uri.parse(key)
                    val name = runCatching { displayName(uri) }.getOrNull() ?: return@mapNotNull null
                    val adjusted = runCatching { Edits.read(value) != Edits() }.getOrDefault(false)
                    LibraryPhoto(key, name, added = if (key == last) 1L else 0L, edited = adjusted)
                }
            }
            changeCatalog { current ->
                val known = current.photos.mapTo(HashSet(), LibraryPhoto::uri)
                entries.filterNot { it.uri in known }.fold(current, PhotoCatalog::register)
            }
            store.edit().putBoolean("library-migrated", true).apply()
        }
    }

    private fun changeCatalog(transform: (PhotoCatalog) -> PhotoCatalog) {
        val next = transform(catalog)
        if (next == catalog) return
        catalog = next
        store.edit().putString("library-v1", next.encode()).apply()
    }

    fun createAlbum(name: String): Boolean {
        val before = catalog
        changeCatalog { it.createAlbum(name) }
        if (before == catalog) return false
        libraryAlbum = catalog.albums.last().id
        return true
    }

    fun renameAlbum(id: String, name: String): Boolean {
        val trimmed = name.trim()
        if (trimmed.isBlank() || catalog.albums.any { it.id != id && it.name.equals(trimmed.take(60), true) }) return false
        changeCatalog { it.renameAlbum(id, trimmed) }
        return true
    }

    fun deleteAlbum(id: String) {
        changeCatalog { it.deleteAlbum(id) }
        if (libraryAlbum == id) libraryAlbum = null
    }

    fun setAlbumMembership(id: String, photos: Set<String>, included: Boolean) =
        changeCatalog { it.setMembership(id, photos, included) }

    fun rate(uri: String, stars: Int) = changeCatalog { it.rate(uri, stars) }

    fun showLibrary() {
        if (pendingPhoto != null) {
            openGeneration++
            openJob?.cancel()
            pendingPhoto = null
            busy = false
        }
        finishEdit()
        preview(null)
        photoTool = null
        clearMaskInteraction()
        if (!busy) status = ""
        inLibrary = true
    }

    val canNavigatePhotos: Boolean get() = !busy || pendingPhoto != null

    fun openNeighbor(step: Int) {
        val current = (pendingPhoto ?: source)?.toString() ?: return
        val index = editorSequence.indexOf(current)
        if (index >= 0) editorSequence.getOrNull(index + step)?.let { open(Uri.parse(it), restore = true) }
    }

    fun importPhotos(uris: List<Uri>, toAlbum: String?) {
        if (busy || uris.isEmpty()) return
        val files = uris.distinct()
        busy = true
        status = "正在导入照片…"
        viewModelScope.launch {
            try {
                val imported = withContext(Dispatchers.IO) {
                    files.mapNotNull { uri ->
                        runCatching {
                            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            val (name, file) = stagePhoto(uri)
                            try {
                                val photo = PhotoFile.identify(file, name)
                                val modified = (editSaver.get(uri.toString()) ?: Edits()) != Edits()
                                LibraryPhoto(uri.toString(), name, photo.format, edited = modified)
                            } finally {
                                file.delete()
                            }
                        }.getOrElse { error -> if (error is CancellationException) throw error else null }
                    }
                }
                changeCatalog { current ->
                    val updated = imported.fold(current, PhotoCatalog::register)
                    if (toAlbum == null) updated else updated.setMembership(toAlbum, imported.mapTo(HashSet(), LibraryPhoto::uri), true)
                }
                status = if (imported.size == files.size) "已导入 ${imported.size} 张照片"
                    else "已导入 ${imported.size} 张 · ${files.size - imported.size} 张无法读取"
            } finally {
                busy = false
            }
        }
    }

    suspend fun thumbnail(photo: LibraryPhoto): Bitmap? = withContext(thumbnailDispatcher) {
        val saved = editSaver.get(photo.uri)?.json()?.toString()
        val hash = MessageDigest.getInstance("SHA-256").digest(("v22-256\n" + photo.uri + "\n" + saved.orEmpty()).toByteArray())
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        val file = File(thumbnailDir, "$hash.png")
        try {
            thumbnailMemory.get(hash)?.let { return@withContext it }
            if (file.isFile) BitmapFactory.decodeFile(file.path)?.let {
                thumbnailMemory.put(hash, it)
                return@withContext it
            }
            val (name, original) = stagePhoto(Uri.parse(photo.uri))
            val frame = try { PhotoFile.identify(original, name).preview(256) } finally { original.delete() }
            val state = saved?.let { runCatching { Edits.read(it) }.getOrNull() } ?: Edits()
            val bitmap = state.professionalPreview(frame)
            thumbnailMemory.put(hash, bitmap)
            runCatching {
                val temp = File.createTempFile("preview-", ".part", thumbnailDir)
                try {
                    if (temp.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }) temp.renameTo(file)
                } finally {
                    temp.delete()
                }
            }
            bitmap
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
    }

    fun applyAuto(mode: SmartMode = SmartMode.Natural, strength: Float = 1f,
                  light: Boolean = true, color: Boolean = true, effects: Boolean = false,
                  reuseBaseline: Boolean = false) {
        val frame = proxy ?: return
        if (busy || autoAnalyzing || (!reuseBaseline && !light && !color && !effects)) return
        finishEdit()
        autoAnalyzing = true
        status = "正在分析照片…"
        viewModelScope.launch {
            try {
                val stats = autoStats.takeIf { autoFrame === frame }
                    ?: withContext(Dispatchers.Default) { SmartAdjustEngine.analyze(frame) }
                if (proxy !== frame || inLibrary || busy) return@launch
                val base = if (reuseBaseline && autoFrame === frame && autoResult == edits) autoBaseline ?: edits else edits
                val proposed = SmartAdjustEngine.propose(stats, mode)
                val result = SmartAdjustEngine.apply(base, proposed, strength, light, color, effects)
                val changed = result != edits
                update(result)
                finishEdit()
                autoFrame = frame
                autoStats = stats
                autoBaseline = base
                autoResult = result
                status = if (changed) "已应用 · ${mode.title}" else "已是当前建议值"
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                status = "自动调色失败 · ${error.localizedMessage}"
            } finally {
                autoAnalyzing = false
                if (status == "正在分析照片…") status = ""
            }
        }
    }

    fun open(uri: Uri, restore: Boolean = false) {
        if (busy && pendingPhoto == null) return
        val request = ++openGeneration
        openJob?.cancel()
        pendingPhoto = null
        val sequence = if (inLibrary) visiblePhotos.map(LibraryPhoto::uri) else editorSequence
        if (uri == source && proxy != null) {
            busy = false
            status = ""
            if (uri.toString() in sequence) editorSequence = sequence
            inLibrary = false
            return
        }
        finishEdit()
        busy = true
        status = "正在读取照片…"
        pendingPhoto = uri
        openJob = viewModelScope.launch {
            var staged: File? = null
            try {
                if (!restore) {
                    resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                val loaded = withContext(Dispatchers.IO) {
                    val (name,file)=stagePhoto(uri)
                    staged=file
                    val start = System.nanoTime()
                    val photo = PhotoFile.identify(file, name)
                    val app = getApplication<Application>()
                    val display = app.resources.displayMetrics
                    val memoryClass = app.getSystemService(ActivityManager::class.java).memoryClass
                    val edge = maxOf(display.widthPixels, display.heightPixels).coerceIn(480, if (memoryClass >= 192) 2048 else 1400)
                    val frame = editorTrace("qy.stage_decode") { photo.preview(edge) }
                    android.util.Log.i("RawStudio", "${photo.format} proxy ${frame.width}x${frame.height} in ${(System.nanoTime() - start) / 1_000_000} ms")
                    Triple(name, photo, frame)
                }
                if (openGeneration != request) return@launch
                input?.retireStagedFile()
                source = uri
                editorSequence = if (uri.toString() in sequence) sequence else listOf(uri.toString())
                input = loaded.second
                tileSource = loaded.second
                inputFormat = loaded.second.format
                staged = null
                title = loaded.first
                edits = editSaver.get(uri.toString()) ?: Edits()
                val savedWatermark = store.getString("watermark-photo:$uri", null)
                watermark = if (savedWatermark != null) WatermarkSpec.read(savedWatermark)
                    else WatermarkSpec.read(store.getString("watermark-preset", null)).copy(enabled = false)
                versions = readVersions(uri)
                selectedMask = null
                clearMaskInteraction()
                photoTool = null
                repairTarget = null
                previewOverride = null
                undoStack.clear()
                redoStack.clear()
                refreshHistory()
                navigation.fit()
                proxy = loaded.third
                autoFrame = null
                autoStats = null
                autoBaseline = null
                autoResult = null
                changeCatalog { it.register(LibraryPhoto(uri.toString(), title, inputFormat, edited = edits != Edits())) }
                saveEdits(edits)
                inLibrary = false
                status = ""
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (openGeneration == request) status = "无法打开照片 · ${error.localizedMessage ?: error.javaClass.simpleName}"
            } finally {
                staged?.delete()
                if (openGeneration == request) {
                    pendingPhoto = null
                    busy = false
                }
            }
        }
    }

    private fun displayName(uri: Uri): String? =
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }

    private fun stagePhoto(uri: Uri):Pair<String,File> {
        val name = displayName(uri) ?: "原始照片"
        val file=File.createTempFile("rawstudio-", ".image",cache)
        try {
            val stream=resolver.openInputStream(uri) ?: throw IOException("文件不可读取")
            stream.use { from ->
                file.outputStream().use { to ->
                    val buffer=ByteArray(128*1024)
                    var bytes=0L
                    while(true) {
                        val size=from.read(buffer)
                        if(size<0) break
                        bytes+=size
                        if(bytes>256L*1024*1024) throw IOException("照片文件超过 256 MB")
                        to.write(buffer,0,size)
                    }
                }
            }
            return name to file
        } catch(error:Exception) {
            file.delete()
            throw error
        }
    }

    private fun readTransient(uri:Uri):Pair<String,Proxy> {
        val (name,file)=stagePhoto(uri)
        try { return name to PhotoFile.identify(file,name).preview().reduced(420) }
        finally { file.delete() }
    }

    var reference by mutableStateOf<Pair<String,Proxy>?>(null)
        private set

    fun loadReference(uri:Uri) {
        if(busy) return
        busy=true
        status="正在读取参考照片…"
        viewModelScope.launch {
            try {
                reference=withContext(Dispatchers.IO) { readTransient(uri) }
                status=""
            } catch(e:CancellationException){throw e} catch(e:Exception){status="无法打开参考照片 · ${e.localizedMessage}"}
            finally {busy=false}
        }
    }

    fun clearReference() { reference=null; preview(null) }

    fun matchGroup(uris:List<Uri>,amount:Float,skin:Float,structure:Float,light:Boolean,color:Boolean) {
        val current=proxy ?: return
        val targets=uris.distinct().filter {it!=source}
        if(busy || targets.isEmpty() || (!light&&!color)) return
        val base=edits
        busy=true
        status="正在逐张匹配组图…"
        viewModelScope.launch {
            try {
                val results=withContext(Dispatchers.IO) {
                    val target=PhotoStyle.inspect(current,base)
                    targets.map { uri ->
                        val result=runCatching {
                            resolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            val (_,frame)=readTransient(uri)
                            val existing=editSaver.get(uri.toString()) ?: Edits()
                            val estimate=PhotoStyle.match(existing,PhotoStyle.inspect(frame,existing),target,amount,skin,structure,light,color)
                            uri to estimate
                        }
                        result.exceptionOrNull()?.let {if(it is CancellationException) throw it}
                        result
                    }
                }
                var matched=0
                for(result in results) result.getOrNull()?.let { (uri,edit) ->
                    editSaver.enqueue(uri.toString(), edit, markRecent = false)
                    matched++
                }
                status="匹配完成 · ${matched}/${targets.size}"
            } catch(e:CancellationException){throw e} catch(e:Exception){status="无法匹配组图 · ${e.localizedMessage}"}
            finally {busy=false}
        }
    }

    fun segmentPerson(region: PersonRegion) {
        val frame=proxy ?: return
        if(busy||edits.masks.size>=24) return
        val app=getApplication<Application>()
        finishEdit()
        busy=true
        status="正在本机识别 · "+region.title
        viewModelScope.launch {
            try {
                val coverage=withContext(Dispatchers.Default) { PersonMasks.segment(app,frame,region) }
                busy=false
                val layer=MaskLayer(name=region.title,shapes=listOf(MaskShape(ShapeType.AiPerson,coverage=coverage)))
                update(edits.copy(masks=edits.masks+layer))
                finishEdit()
                inspectMask(layer.id)
                photoTool=null
                status=""
            } catch(e:CancellationException) {throw e}
            catch(e:Exception) {status=e.localizedMessage ?: "无法生成人像蒙版"}
            finally {busy=false}
        }
    }

    fun changeMask(id: String, f: (MaskLayer) -> MaskLayer) {
        update(edits.copy(masks=edits.masks.map { if(it.id==id) f(it) else it }))
    }

    fun changeShape(id: String,index: Int,f: (MaskShape) -> MaskShape) {
        inspectMask(id, MaskInteraction.EditingShape)
        changeMask(id) { layer ->
            layer.copy(shapes=layer.shapes.mapIndexed { i,s -> if(i==index) f(s) else s })
        }
    }

    fun addMask(type: ShapeType, autoHeal: Boolean = false) {
        if(edits.masks.size>=24) return
        val layer=MaskLayer(name=type.title+" "+(edits.masks.size+1),shapes=listOf(defaultShape(type)))
        update(edits.copy(masks=edits.masks+layer))
        finishEdit()
        selectedMask=layer.id
        if(!type.repair) inspectMask(layer.id)
        (if(autoHeal) PhotoTool.AutoHeal else toolFor(type))?.let { selectPhotoTool(it,layer.id,0) }
    }

    fun addShape(id: String,type:ShapeType,op:ShapeOp=ShapeOp.Add) {
        val layer=edits.masks.find { it.id==id } ?: return
        if(layer.shapes.size>=24) return
        if (!type.repair) inspectMask(id, MaskInteraction.EditingShape)
        changeMask(id) { it.copy(shapes=it.shapes+defaultShape(type).copy(op=op)) }
        finishEdit()
        toolFor(type)?.let { selectPhotoTool(it,id,layer.shapes.size) }
    }

    private fun defaultShape(type:ShapeType)=when(type) {
        ShapeType.Brush -> MaskShape(type,a=.05f)
        ShapeType.Luminance -> MaskShape(type,a=.25f,b=.75f)
        ShapeType.Color -> MaskShape(type,a=.16f,b=.23f)
        else -> MaskShape(type)
    }

    fun duplicateMask(id:String) {
        val layer=edits.masks.find { it.id==id } ?: return
        if(edits.masks.size>=24) return
        val copy=layer.copy(id=UUID.randomUUID().toString(),name=(layer.name+" 副本").take(60))
        update(edits.copy(masks=edits.masks+copy))
        finishEdit()
        selectedMask=copy.id
    }

    fun deleteMask(id:String) {
        update(edits.copy(masks=edits.masks.filterNot { it.id==id }))
        finishEdit()
        if(overlayMask==id) overlayMask=null
        if(selectedMask==id) { selectedMask=null; photoTool=null; repairTarget=null }
    }

    fun selectPhotoTool(tool:PhotoTool,id:String?=null,shape:Int=0) {
        repairTarget=null
        if(id!=null) {
            if (tool == PhotoTool.MaskBrush || tool == PhotoTool.MaskPolygon || tool == PhotoTool.MaskColor)
                inspectMask(id, MaskInteraction.EditingShape)
            else selectedMask=id
        }
        shapeTarget=shape
        photoTool=tool
    }

    fun applyPhotoGesture(points: List<CurvePoint>) {
        val frame=proxy ?: return
        if(points.isEmpty()) return
        val mapped=points.map {
            edits.geometry.sourcePoint(it.x,it.y,frame.width,frame.height,edits.crop).let { p ->
                CurvePoint(p.x.coerceIn(0f,1f),p.y.coerceIn(0f,1f))
            }
        }
        val first=mapped.first()
        when(photoTool) {
            PhotoTool.MaskBrush,PhotoTool.MaskPolygon -> {
                val id=selectedMask ?: return
                val decimated=if(mapped.size<=160)mapped else List(160){mapped[it*mapped.lastIndex/159]}
                changeShape(id,shapeTarget) { it.copy(points=decimated) }
            }
            PhotoTool.RepairClone,PhotoTool.RepairHeal -> {
                val id=selectedMask ?: return
                val target=repairTarget
                if(target==null){repairTarget=first;return}
                changeShape(id,shapeTarget) { it.copy(a=target.x,b=target.y,c=first.x,d=first.y,
                    points=it.points.ifEmpty { listOf(CurvePoint(.04f,0f)) }) }
            }
            PhotoTool.AutoHeal -> {
                val id=selectedMask ?: return
                val radius=.032f
                val pick=chooseRepairSource(frame,first,radius)
                changeShape(id,shapeTarget) { it.copy(a=first.x,b=first.y,c=pick.x,d=pick.y,
                    points=listOf(CurvePoint(radius,0f))) }
            }
            PhotoTool.WhiteBalance,PhotoTool.PointColor,PhotoTool.MaskColor -> sampleColor(frame,first)
            null -> return
        }
        photoTool=null
        repairTarget=null
        finishEdit()
    }

    private fun chooseRepairSource(frame:Proxy, target:CurvePoint,radius:Float):CurvePoint {
        val offsets=listOf(CurvePoint(-1f,0f),CurvePoint(0f,1f),CurvePoint(1f,0f),CurvePoint(0f,-1f),
            CurvePoint(-.71f,-.71f),CurvePoint(.71f,-.71f),CurvePoint(.71f,.71f),CurvePoint(-.71f,.71f))
        fun shifted(p:CurvePoint,o:CurvePoint,m:Float)=CurvePoint(
            (p.x+o.x*radius*m).coerceIn(radius,1f-radius),(p.y+o.y*radius*m).coerceIn(radius,1f-radius))
        fun sample(p:CurvePoint):Int {
            val x=(p.x*frame.width).toInt().coerceIn(0,frame.width-1)
            val y=(p.y*frame.height).toInt().coerceIn(0,frame.height-1)
            return 3*(y*frame.width+x)
        }
        val around=offsets.map {sample(shifted(target,it,1.1f))}
        return offsets.map { shifted(target,it,2.75f) }.maxBy {candidate ->
            val distance=hypot(candidate.x-target.x,candidate.y-target.y)/radius
            if(distance<1.7f) Float.NEGATIVE_INFINITY else -offsets.indices.sumOf { j ->
                val a=around[j];val b=sample(shifted(candidate,offsets[j],1.1f))
                (0..2).sumOf { c -> abs(frame.rgb[a+c]-frame.rgb[b+c]).toDouble() }
            }.toFloat()
        }
    }

    private fun sampleColor(frame:Proxy,point:CurvePoint) {
        val x=(point.x*frame.width).toInt().coerceIn(0,frame.width-1)
        val y=(point.y*frame.height).toInt().coerceIn(0,frame.height-1)
        val samples=FloatArray(3)
        for(dy in -2..2) for(dx in -2..2) {
            val i=((y+dy).coerceIn(0,frame.height-1)*frame.width+(x+dx).coerceIn(0,frame.width-1))*3
            for(c in 0..2) samples[c]+=frame.rgb[i+c]/25f
        }
        val wb=photoTool==PhotoTool.WhiteBalance
        val value=NativeRaw.renderCpu(samples,if(wb)0f else edits.ev,if(wb)0f else edits.warmth,if(wb)0f else edits.tint,
            0f,0f,0f,null,frame.sceneReferred)[0]
        fun linear(shift:Int):Float {
            val s=((value shr shift) and 255)/255f
            return if(s<.04045f) s/12.92f else ((s+.055f)/1.055f).pow(2.4f)
        }
        val r=linear(16); val g=linear(8); val b=linear(0)
        if(wb) {
            if(maxOf(r,g,b)>.93f || minOf(r,g,b)<.008f) { status="请选择保留纹理的中性区域"; return }
            val warmth=(ln(b/r)*.55f).coerceIn(-1f,1f)
            val tint=(ln(g/sqrt(r*b))*.82f).coerceIn(-1f,1f)
            update(edits.copy(warmth=warmth,tint=tint))
            status=""
        } else {
            val l=cbrt(.41222147*r+.53633254*g+.05144599*b).toFloat()
            val m=cbrt(.21190350*r+.68069955*g+.10739696*b).toFloat()
            val s=cbrt(.08830246*r+.28171884*g+.62997870*b).toFloat()
            val a=1.9779985f*l-2.4285922f*m+.4505937f*s
            val q=.025904f*l+.78277177f*m-.80867577f*s
            val deg=((atan2(q,a)*180f/PI.toFloat()+360f)%360f)
            val L=.21045426f*l+.79361779f*m-.00407205f*s
            if(photoTool==PhotoTool.MaskColor) {
                val id=selectedMask ?: return
                changeShape(id,shapeTarget) {it.copy(a=deg/360f)}
            } else update(edits.copy(pro=edits.pro.set(Control.PointHue,deg).set(Control.PointChroma,hypot(a,q)*3f).set(Control.PointLuma,L)))
        }
    }

    fun update(value: Edits) {
        if (busy || proxy == null || value == edits) return
        previewOverride = null
        if (gestureStart == null) gestureStart = edits
        dragPreview=true
        edits = value
        editorTrace("qy.slider_update") { editorCounter("qy.state_revision", ++revision) }
    }

    fun cancelEdit() {
        gestureStart?.let { edits = it }
        gestureStart = null
        dragPreview = false
        editorCounter("qy.state_revision", ++revision)
    }

    fun finishEdit() {
        gestureStart?.let {
            editorTrace("qy.history_commit") { saveEdits(edits) }
            if (it != edits) {
                if (undoStack.size == 64) undoStack.removeFirst()
                undoStack.addLast(it)
                redoStack.clear()
                refreshCatalogEdited()
            }
        }
        gestureStart = null
        dragPreview = false
        refreshHistory()
    }

    fun undo() {
        finishEdit()
        if (busy) return
        val previous = undoStack.removeLastOrNull() ?: return
        redoStack.addLast(edits)
        edits = previous
        saveEdits(edits)
        refreshCatalogEdited()
        refreshHistory()
    }

    fun redo() {
        finishEdit()
        if (busy) return
        val next = redoStack.removeLastOrNull() ?: return
        undoStack.addLast(edits)
        edits = next
        saveEdits(edits)
        refreshCatalogEdited()
        refreshHistory()
    }

    private var exportTask by mutableStateOf<ExportTask?>(null)
    val exporting: Boolean get() = exportTask != null
    var exportMessage by mutableStateOf("")
        private set
    var exportPercent by mutableIntStateOf(-1)
        private set
    var exportCanCancel by mutableStateOf(true)
        private set

    fun cancelExport() {
        exportTask?.cancel()
    }

    private fun runExport(total: Int, work: (ExportTask) -> String) {
        val task = ExportTask()
        exportTask = task
        exportPercent = -1
        exportCanCancel = true
        exportMessage = "正在读取原图"
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            val updates = launch {
                while (true) {
                    val progress = task.progress()
                    exportCanCancel = !task.saving && !task.signal.isCanceled
                    exportPercent = when {
                        task.saving -> -1
                        progress < 0 -> -1
                        else -> (100 * task.completedPhotos + progress) / total
                    }
                    exportMessage = when {
                        task.signal.isCanceled -> "正在取消导出"
                        task.saving -> "正在保存"
                        progress < 0 -> "正在读取原图"
                        else -> "正在显影与编码 · $exportPercent%"
                    }
                    delay(200)
                }
            }
            try {
                status = withContext(ExportEngine.dispatcher + NonCancellable) { work(task) }
            } catch (cancelled: CancellationException) {
                task.cancel()
                throw cancelled
            } catch (error: Exception) {
                status = if (task.signal.isCanceled) "已取消导出"
                    else "导出失败 · ${error.localizedMessage ?: error.javaClass.simpleName}"
            } finally {
                updates.cancel()
                task.close()
                exportTask = null
                android.util.Log.i("QyExport", "task_released cancelled=${task.signal.isCanceled}")
            }
        }
    }

    fun export(uri: Uri?, format: ExportFormat) {
        val file = input ?: return
        if (busy || exporting || (uri != null && uri == source)) return
        finishEdit()
        val label = title.substringBeforeLast('.') + "-清影." + format.extension
        val request = ExportRequest(file, label, edits, format, quality, exportSpace, watermark)
        val lease = file.retainForExport()
        runExport(1) { task ->
            lease.use {
                val dimensions = ExportEngine.save(request, resolver, cache, uri, task)
                "${format.title} 已保存 · ${dimensions[0]} × ${dimensions[1]}"
            }
        }
    }

    fun exportWatermarkedBatch(selection: List<String>, directory: Uri, replaceExisting: Boolean) {
        if (busy || exporting || selection.isEmpty()) return
        finishEdit()
        val mark = watermark.copy(enabled = true)
        val perPhoto = selection.associateWith { id ->
            val prior = store.getString("watermark-photo:$id", null)?.let(WatermarkSpec::read)
            val defaults = if (id == source?.toString()) mark else mark.copy(cameraOverride = "", settingsOverride = "")
            if (replaceExisting || prior == null) defaults else prior.copy(enabled = true)
        }
        val snapshots = selection.associateWith { id -> editSaver.get(id) ?: Edits() }
        val edit = store.edit()
        perPhoto.forEach { (id, spec) -> edit.putString("watermark-photo:$id", spec.encode()) }
        edit.apply()
        val format = exportFormat
        val compression = quality
        val space = exportSpace
        runExport(selection.size) { task ->
            val parent = DocumentsContract.buildDocumentUriUsingTree(directory, DocumentsContract.getTreeDocumentId(directory))
            var saved = 0
            for (id in selection) {
                task.signal.throwIfCanceled()
                try {
                    val (name, original) = stagePhoto(Uri.parse(id))
                    try {
                        val file = PhotoFile.identify(original, name)
                        val label = name.substringBeforeLast('.') + "-清影." + format.extension
                        val request = ExportRequest(file, label, snapshots.getValue(id), format, compression, space, perPhoto.getValue(id))
                        val output = DocumentsContract.createDocument(resolver, parent, format.mimeType, label)
                            ?: throw IOException("无法创建目标照片")
                        try {
                            ExportEngine.save(request, resolver, cache, output, task)
                            saved++
                        } catch (error: Exception) {
                            runCatching { DocumentsContract.deleteDocument(resolver, output) }
                            throw error
                        }
                    } finally { original.delete() }
                } catch (error: Exception) {
                    if (task.signal.isCanceled) throw error
                    android.util.Log.w("RawStudio", "批量导出单张失败", error)
                }
                task.completedPhotos++
                task.saving = false
            }
            "批量导出完成 · 已保存 $saved/${selection.size}"
        }
    }

    fun preview(value:Edits?) { previewOverride=value }

    fun favorite(id:String) {
        favorites=if(id in favorites) favorites-id else favorites+id
        store.edit().putStringSet("preset_favorites",favorites).apply()
    }

    fun savePreset(name:String,category:String,edit:Edits=edits, id:String=UUID.randomUUID().toString()) {
        if(name.isBlank() || category.isBlank()) return
        val item=Preset(id,name.trim().take(70),category.trim().take(30),edit)
        savedPresets=(listOf(item)+savedPresets.filter { it.id!=id }).take(80)
        persistPresets()
    }

    fun deletePreset(id:String) {
        savedPresets=savedPresets.filter { it.id!=id }
        persistPresets()
    }

    private fun persistPresets() {
        store.edit().putString("user_presets", JSONArray(savedPresets.map { it.json() }).toString()).apply()
    }

    private fun readPresets():List<Preset> {
        val list=runCatching { JSONArray(store.getString("user_presets","[]")) }.getOrNull() ?: return emptyList()
        return (0 until list.length()).mapNotNull { runCatching { Preset.read(list.getJSONObject(it)) }.getOrNull() }
    }

    fun importPreset(uri:Uri) {
        viewModelScope.launch {
            try {
                val preset=withContext(Dispatchers.IO) {
                    val name=resolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)
                        ?.use { if(it.moveToFirst()) it.getString(0) else null } ?: "导入预设"
                    val text=(resolver.openInputStream(uri) ?: throw IOException("无法打开预设")).bufferedReader().use {
                        val buffer=CharArray(8192)
                        val result=StringBuilder()
                        while(true) {
                            val size=it.read(buffer)
                            if(size<0) break
                            if(result.length+size>2_000_000) throw IOException("预设文件过大")
                            result.append(buffer,0,size)
                        }
                        result.toString()
                    }
                    PresetImport.parse(name,text)
                }
                savePreset(preset.name,preset.category,preset.edit,preset.id)
                status="已导入 ${preset.name}"
            } catch(e:CancellationException){throw e} catch(e:Exception){status=e.message ?: "无法导入预设"}
        }
    }

    fun exportPreset(uri:Uri, preset:Preset) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val out=resolver.openOutputStream(uri,"w") ?: throw IOException("目标不可写")
                    out.writer().use { it.write(preset.json().toString()) }
                }
                status="已保存预设 ${preset.name}"
            } catch(e:CancellationException){throw e} catch(e:Exception){status=e.message ?: "无法保存预设"}
        }
    }

    fun captureVersion(name:String) {
        if(name.isBlank()) return
        versions=(listOf(name.trim().take(70) to edits)+versions).take(40)
        persistVersions()
    }

    fun removeVersion(index:Int) {
        versions=versions.filterIndexed { i,_->i!=index }
        persistVersions()
    }

    private fun persistVersions() {
        val uri=source ?: return
        store.edit().putString("versions:$uri",JSONArray(versions.map { (n,e) ->
            JSONObject().put("name",n).put("edit",e.json())
        }).toString()).apply()
    }

    private fun readVersions(uri:Uri):List<Pair<String,Edits>> {
        val array=runCatching {JSONArray(store.getString("versions:$uri","[]"))}.getOrNull() ?: return emptyList()
        return (0 until array.length()).mapNotNull { index -> runCatching {
            val row=array.getJSONObject(index)
            row.getString("name") to Edits.read(row.getJSONObject("edit").toString())
        }.getOrNull() }
    }

    fun copySettings() { copiedSettings=edits }

    fun pasteSettings(light:Boolean,color:Boolean,effects:Boolean) {
        val copied=copiedSettings ?: return
        val p=Preset("clipboard","复制调整","",copied)
        update(Presets.apply(edits,p,1f,light,color,effects))
        finishEdit()
    }

    private fun refreshCatalogEdited() {
        source?.toString()?.let { uri -> changeCatalog { it.markEdited(uri, edits != Edits()) } }
    }

    private fun saveEdits(value: Edits) {
        val uri = source?.toString() ?: return
        val project = uri to value
        if (savedProject == project) return
        editSaver.enqueue(uri, value, markRecent = true)
        thumbnailRevisions[uri] = thumbnailRevision(uri) + 1
        savedProject = project
    }

    override fun onCleared() {
        cancelExport()
        input?.retireStagedFile()
        editSaver.close()
        super.onCleared()
    }

    private fun refreshHistory() {
        canUndo = undoStack.isNotEmpty()
        canRedo = redoStack.isNotEmpty()
    }
}

internal fun Edits.cpuPreview(proxy: Proxy): Bitmap {
    val pixels = NativeRaw.renderCpu(proxy.rgb, ev, warmth, tint, contrast, shadows, highlights, proxy.alpha, proxy.sceneReferred)
    return Bitmap.createBitmap(pixels, proxy.width, proxy.height, Bitmap.Config.ARGB_8888)
}

internal fun Edits.professionalPreview(proxy: Proxy, overlay: Int = -1): Bitmap =
    checkNotNull(renderPreview(proxy, overlay, null))

internal fun Edits.renderPreview(proxy: Proxy, overlay: Int, signal: CancellationSignal?, edge: Int = 850, source: Long = 0): Bitmap? {
    val packed = NativeRaw.renderProfessional(proxy.rgb, proxy.alpha, proxy.width, proxy.height, proxy.sceneReferred,
        ev, warmth, tint, contrast, shadows, highlights, crop, rendererPacket(), signal, edge, false, source) ?: return null
    val bitmap = Bitmap.createBitmap(packed, 2, packed[0], packed[0], packed[1], Bitmap.Config.ARGB_8888)
    if (overlay < 0) return bitmap
    val mask = renderMaskOverlay(proxy, overlay, signal, edge) ?: return bitmap
    val result = bitmap.copy(Bitmap.Config.ARGB_8888, true)
    android.graphics.Canvas(result).drawBitmap(mask, 0f, 0f, null)
    bitmap.recycle()
    mask.recycle()
    return result
}

internal fun Edits.renderMaskOverlay(proxy: Proxy, overlay: Int, signal: CancellationSignal?, edge: Int = 850): Bitmap? {
    val packed = NativeRaw.renderProfessional(proxy.rgb, proxy.alpha, proxy.width, proxy.height, proxy.sceneReferred,
        ev, warmth, tint, contrast, shadows, highlights, crop, rendererPacket(overlay), signal, edge, true) ?: return null
    return Bitmap.createBitmap(packed, 2, packed[0], packed[0], packed[1], Bitmap.Config.ARGB_8888)
}

internal fun Float.decimals(places: Int = 2) = String.format(Locale.ROOT, "%.${places}f", this)
