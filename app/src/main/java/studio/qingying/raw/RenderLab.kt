package studio.qingying.raw

import android.content.Context
import android.os.PowerManager
import android.view.MotionEvent
import android.view.View
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlin.math.sin

internal val renderLabEnabled = BuildConfig.DEBUG || BuildConfig.PROFILEABLE_BUILD || BuildConfig.BUILD_TYPE == "benchmark"

internal enum class LabCase(val title: String, val available: Boolean = true) {
    A0("原编辑器基线"),
    A1("滑块更新，照片固定"),
    A2("参数直送，界面固定"),
    A3("已显影纹理平移"),
    A4("基础曝光，独立 EGL"),
    A5("完整 GLES 色彩"),
    A6("编译 LUT", false),
    A7("邻域缓存 / 精度对照", false),
    A8("100% / 活跃蒙版", false),
    A9("导出资源竞争", false)
}

internal class LabLog {
    private val rows = ArrayList<String>()
    private val origin = System.nanoTime()
    @Synchronized fun event(kind: String, trial: Int, mode: LabCase, revision: Long = 0, frame: Long = 0,
                            detail: Long = 0, stamp: Long = System.nanoTime()) {
        if (rows.size < 200_000) rows.add("${stamp - origin},$kind,$trial,${mode.name},$revision,$frame,$detail")
    }
    @Synchronized fun csv() = buildString {
        append("# source_sha=${BuildConfig.SOURCE_SHA}\n")
        append("# time_ns is relative to this lab session, detail is event-specific\n")
        append("time_ns,event,trial,experiment,revision,frame_id,detail\n")
        rows.forEach { appendLine(it) }
    }
}

@Composable
internal fun RenderLab(frame: Proxy, edits: Edits, onClose: () -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val log = remember { LabLog() }
    var run by remember { mutableStateOf<List<LabCase>>(emptyList()) }
    var trial by remember { mutableIntStateOf(0) }
    var active by remember { mutableStateOf<LabCase?>(null) }
    var manual by remember { mutableStateOf(false) }
    var level by remember { mutableFloatStateOf(0f) }
    var message by remember { mutableStateOf("打开一张照片后运行。轨迹使用固定时钟，导出的 CSV 不含照片、路径或 EXIF。") }
    var labView by remember { mutableStateOf<View?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) {
            message = runCatching {
                context.contentResolver.openOutputStream(uri)?.use { it.write(log.csv().toByteArray(Charsets.UTF_8)) }
                    ?: error("无法打开目标")
                "已保存匿名 CSV"
            }.getOrElse { "保存失败" }
        }
    }
    val base = remember(edits) { edits.takeIf { it.canUseGpuPreview(false) } ?: Edits() }
    DisposableEffect(lifecycle, labView) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                (labView as? GpuPreview)?.onPause()
                run = emptyList()
                active = null
                manual = false
            }
            if (event == Lifecycle.Event.ON_START) (labView as? GpuPreview)?.onResume()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(run) {
        for (mode in run) {
            trial++
            active = mode
            level = 0f
            val power = context.getSystemService(PowerManager::class.java)
            log.event("thermal_status", trial, mode, detail = power.currentThermalStatus.toLong())
            log.event("refresh_millihz", trial, mode, detail = ((context.display?.refreshRate ?: 0f) * 1000).toLong())
            val started = withFrameNanos { it }
            do {
                val now = withFrameNanos { it }
                val seconds = (now - started) / 1e9
                val step = sin(seconds * 4).toFloat()
                val view = labView
                if (view == null) continue
                if (view.width == 0 || view.height == 0) continue
                val rev = ((now - started) / 1_000).coerceAtLeast(1)
                log.event("preset_input", trial, mode, rev, stamp = now)
                if (mode == LabCase.A0 || mode == LabCase.A1) {
                    level = step
                    log.event("ui_value_state", trial, mode, rev, detail = (step * 1000).toLong())
                }
                val current = when (mode) {
                    LabCase.A1, LabCase.A3 -> base
                    LabCase.A4 -> Edits(ev = step)
                    else -> base.copy(ev = (base.ev + step).coerceIn(-5f, 5f))
                }
                val state = PreviewState(frame, current, if (mode == LabCase.A3) 1.15f else 1f,
                    if (mode == LabCase.A3) step * .07f else 0f, 0f, CanvasRegion.full(view.width, view.height))
                when (view) {
                    is GpuPreview -> {
                        view.submit(frame, current, state.zoom, state.panX, state.panY, state.region)
                        log.event("legacy_request", trial, mode, rev)
                    }
                    is RealtimeRenderEngine -> view.submit(state, now, trial, mode)
                }
            } while (now - started < 10_000_000_000L)
            log.event("trial_end", trial, mode)
        }
        if (run.isNotEmpty()) {
            message = "轨迹结束。呈现能力以 CSV 事件为准。"
            active = null
            run = emptyList()
        }
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().padding(12.dp)) {
                Text("RenderLab", style = MaterialTheme.typography.titleLarge)
                Text(message)
                if (edits != base) Text("当前编辑包含实验路径未支持的效果。实验使用中性光色，原项目保持原状态。")
                key(active) {
                    val mode = active
                    if (mode != null) AndroidView(
                        factory = { ctx ->
                            val view = if (mode in listOf(LabCase.A0, LabCase.A1, LabCase.A5))
                                GpuPreview(ctx, {}, { message = "原 GLSurfaceView 渲染失败" })
                            else RealtimeRenderEngine(ctx, log) { message = "实验 EGL 路径不可用" }
                            view.also {
                                labView = it
                                if (manual && it is RealtimeRenderEngine) {
                                    it.setOnTouchListener { target, event ->
                                        when (event.actionMasked) {
                                            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                                                val ev = 2f * (event.x / target.width.coerceAtLeast(1) - .5f)
                                                it.submit(PreviewState(frame, Edits(ev = ev), 1f, 0f, 0f,
                                                    CanvasRegion.full(target.width, target.height)),
                                                    event.eventTime * 1_000_000L, trial, LabCase.A4, fromTouch = true)
                                                true
                                            }
                                            MotionEvent.ACTION_CANCEL -> true
                                            else -> false
                                        }
                                    }
                                }
                            }
                        },
                        onRelease = { view ->
                            (view as? GpuPreview)?.onPause()
                            if (labView === view) labView = null
                        },
                        modifier = Modifier.weight(1f).fillMaxWidth()
                    ) else Spacer(Modifier.weight(1f))
                }
                if (active == LabCase.A0 || active == LabCase.A1) Slider(level, {}, valueRange = -1f..1f)
                LabCase.entries.chunked(5).forEach { group ->
                    Row {
                        group.forEach { mode ->
                            TextButton(onClick = { run = listOf(mode) }, enabled = mode.available && run.isEmpty() && !manual,
                                modifier = Modifier.weight(1f), contentPadding = PaddingValues(0.dp)) { Text(mode.name) }
                        }
                    }
                }
                Row {
                    TextButton(onClick = {
                        run = (1..5).flatMap { seed -> LabCase.entries.filter { it.available }.shuffled(kotlin.random.Random(seed)) }
                    }, enabled = run.isEmpty() && !manual) { Text("运行可用对照 ×5") }
                    TextButton(onClick = {
                        manual = !manual
                        if (manual) {
                            trial++
                            message = "在照片区域横向拖动，记录触点到显示。"
                            active = LabCase.A4
                        } else {
                            log.event("trial_end", trial, LabCase.A4)
                            active = null
                            message = "触控诊断结束。"
                        }
                    }, enabled = run.isEmpty()) { Text(if (manual) "结束触控" else "触控测试") }
                    TextButton(onClick = { save.launch("qingying-renderlab.csv") }, enabled = run.isEmpty() && !manual) { Text("导出 CSV") }
                    TextButton(onClick = onClose) { Text("关闭") }
                }
                active?.let { Text("第 $trial 轮 · ${it.name} ${it.title}") }
            }
        }
    }
}
