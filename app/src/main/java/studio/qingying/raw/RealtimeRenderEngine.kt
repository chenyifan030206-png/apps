package studio.qingying.raw

import android.content.Context
import android.opengl.EGL14 as EGL
import android.opengl.GLES30 as GL
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.view.Choreographer
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import java.util.ArrayDeque
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** EGL and GL resources are owned exclusively by the render thread. */
internal class RealtimeRenderEngine(context: Context, private val log: LabLog, private val failed: () -> Unit) :
    SurfaceView(context), SurfaceHolder.Callback {
    private data class Snapshot(val revision: Long, val surface: Long, val input: Long,
                                val trial: Int, val mode: LabCase, val state: PreviewState)
    private data class PresentedFrame(val snapshot: Snapshot, val frameId: Long, val swapped: Long,
                                      var pending: Int = 7)

    private val thread = HandlerThread("qingying-realtime-egl").apply { start() }
    private val handler = Handler(thread.looper)
    private val latest = AtomicReference<Snapshot?>()
    private var sequence = 0L
    @Volatile private var generation = 0L
    @Volatile private var refreshPeriod = 16_666_667L
    private var configured = -1L
    private var eglDisplay = EGL.EGL_NO_DISPLAY
    private var eglContext = EGL.EGL_NO_CONTEXT
    private var eglSurface = EGL.EGL_NO_SURFACE
    private var renderer: PreviewRenderer? = null
    private var scheduled = false
    private var renderingFailed = false
    private var lastDrawn: Snapshot? = null
    private var fence = 0L
    private var fenceOwner: Snapshot? = null
    private var timestamps = false
    private var predicted = 0L
    private var deferred = false
    private val presentations = ArrayDeque<PresentedFrame>(12)
    private val wake = Runnable { schedule() }

    init { holder.addCallback(this) }

    fun submit(state: PreviewState, inputNs: Long, trial: Int, mode: LabCase, fromTouch: Boolean = false) {
        refreshPeriod = (1e9 / (display?.refreshRate ?: 60f).coerceAtLeast(1f)).toLong()
        if (latest.get()?.let { it.surface == generation && it.state == state && it.trial == trial && it.mode == mode } == true) return
        val snapshot = Snapshot(++sequence, generation, inputNs, trial, mode, state)
        latest.set(snapshot)
        emit(if (fromTouch) "touch_input" else "publish", snapshot, stamp = inputNs)
        if (!handler.hasCallbacks(wake)) handler.post(wake)
    }

    override fun surfaceCreated(holder: SurfaceHolder) = Unit

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        val version = ++generation
        val surface = holder.surface
        handler.post {
            if (version != generation) return@post
            try {
                if (eglSurface == EGL.EGL_NO_SURFACE) open(surface)
                renderer?.onSurfaceChanged(null, width, height)
                configured = version
                schedule()
            } catch (_: Exception) { failOnThread() }
        }
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        ++generation
        latest.set(null)
        val stopped = CountDownLatch(1)
        if (handler.post {
            try { closeEgl() } finally { stopped.countDown() }
        }) stopped.await(750, TimeUnit.MILLISECONDS)
    }

    override fun onDetachedFromWindow() {
        ++generation
        latest.set(null)
        holder.removeCallback(this)
        handler.post { closeEgl() }
        thread.quitSafely()
        super.onDetachedFromWindow()
    }

    private fun open(surface: Surface) {
        eglDisplay = EGL.eglGetDisplay(EGL.EGL_DEFAULT_DISPLAY)
        check(EGL.eglInitialize(eglDisplay, null, 0, null, 0))
        val options = intArrayOf(EGL.EGL_RED_SIZE, 8, EGL.EGL_GREEN_SIZE, 8, EGL.EGL_BLUE_SIZE, 8,
            EGL.EGL_SURFACE_TYPE, EGL.EGL_WINDOW_BIT, EGL.EGL_RENDERABLE_TYPE, 0x40, EGL.EGL_NONE)
        val configs = arrayOfNulls<android.opengl.EGLConfig>(1)
        val count = IntArray(1)
        check(EGL.eglChooseConfig(eglDisplay, options, 0, configs, 0, 1, count, 0) && count[0] == 1)
        val config = checkNotNull(configs[0])
        eglContext = EGL.eglCreateContext(eglDisplay, config, EGL.EGL_NO_CONTEXT,
            intArrayOf(EGL.EGL_CONTEXT_CLIENT_VERSION, 3, EGL.EGL_NONE), 0)
        eglSurface = EGL.eglCreateWindowSurface(eglDisplay, config, surface, intArrayOf(EGL.EGL_NONE), 0)
        check(EGL.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext))
        EGL.eglSwapInterval(eglDisplay, 1)
        timestamps = EGL.eglQueryString(eglDisplay, EGL.EGL_EXTENSIONS).orEmpty().split(' ')
            .contains("EGL_ANDROID_get_frame_timestamps") &&
            EGL.eglSurfaceAttrib(eglDisplay, eglSurface, 0x3430, EGL.EGL_TRUE)
        renderingFailed = false
        renderer = PreviewRenderer(trackLegacyFence = false, failed = { renderingFailed = true })
            .also { it.onSurfaceCreated(null, null) }
        check(!renderingFailed)
    }

    private fun closeEgl() {
        configured = -1
        if (eglDisplay == EGL.EGL_NO_DISPLAY) return
        if (fence != 0L) GL.glDeleteSync(fence)
        fence = 0
        fenceOwner = null
        presentations.forEach { emit("surface_lost", it.snapshot, it.frameId) }
        presentations.clear()
        EGL.eglMakeCurrent(eglDisplay, EGL.EGL_NO_SURFACE, EGL.EGL_NO_SURFACE, EGL.EGL_NO_CONTEXT)
        if (eglSurface != EGL.EGL_NO_SURFACE) EGL.eglDestroySurface(eglDisplay, eglSurface)
        if (eglContext != EGL.EGL_NO_CONTEXT) EGL.eglDestroyContext(eglDisplay, eglContext)
        // Another GLSurfaceView may still be sharing the process EGL display.
        EGL.eglReleaseThread()
        eglDisplay = EGL.EGL_NO_DISPLAY
        eglContext = EGL.EGL_NO_CONTEXT
        eglSurface = EGL.EGL_NO_SURFACE
        renderer = null
        lastDrawn = null
        predicted = 0
        deferred = false
    }

    private fun schedule() {
        if (scheduled || configured != generation || renderer == null) return
        scheduled = true
        val clock = Choreographer.getInstance()
        if (Build.VERSION.SDK_INT >= 33) clock.postVsyncCallback {
            tick(it.preferredFrameTimeline.deadlineNanos)
        } else clock.postFrameCallback { tick(it + refreshPeriod) }
    }

    private fun tick(deadline: Long) {
        scheduled = false
        if (configured != generation || renderer == null) return
        try {
            pollPresentation()
            if (fence != 0L) {
                when (GL.glClientWaitSync(fence, 0, 0L)) {
                    GL.GL_TIMEOUT_EXPIRED -> {
                        latest.get()?.let { emit("gpu_busy", it) }
                        schedule()
                        return
                    }
                    GL.GL_WAIT_FAILED -> error("GL fence")
                    else -> fenceOwner?.let { emit("fence_observed", it) }
                }
                GL.glDeleteSync(fence)
                fence = 0
                fenceOwner = null
            }
            val snapshot = latest.get()
            if (snapshot != null && snapshot.surface == configured && snapshot != lastDrawn) {
                if (!deferred && predicted > 0 && System.nanoTime() + predicted > deadline) {
                    deferred = true
                    emit("deadline_defer", snapshot, detail = deadline - System.nanoTime())
                } else {
                    deferred = false
                    draw(snapshot)
                }
            }
            if (fence != 0L || presentations.isNotEmpty() || latest.get() != lastDrawn) schedule()
        } catch (_: Exception) { failOnThread() }
    }

    private fun draw(snapshot: Snapshot) {
        val start = System.nanoTime()
        val engine = checkNotNull(renderer)
        engine.state = snapshot.state
        emit("dispatch", snapshot, detail = start - snapshot.input, stamp = start)
        editorTrace("qy.v3.draw_frame") { engine.onDrawFrame(null) }
        check(!renderingFailed)
        if (snapshot.surface != generation) return
        fence = GL.glFenceSync(GL.GL_SYNC_GPU_COMMANDS_COMPLETE, 0)
        check(fence != 0L)
        fenceOwner = snapshot
        GL.glFlush()
        val frameId = if (timestamps) NativeRaw.nextLabFrame(eglDisplay.nativeHandle, eglSurface.nativeHandle) else -1L
        val swapStart = System.nanoTime()
        check(EGL.eglSwapBuffers(eglDisplay, eglSurface))
        val swapped = System.nanoTime()
        val cost = swapStart - start
        predicted = if (predicted == 0L) cost else (predicted * 3 + cost) / 4
        emit("swap", snapshot, frameId, swapped - swapStart, swapped)
        if (frameId < 0) emit("present_unsupported", snapshot)
        else {
            if (presentations.size == 12) {
                val expired = presentations.removeFirst()
                emit("present_queue_expired", expired.snapshot, expired.frameId)
            }
            presentations.add(PresentedFrame(snapshot, frameId, swapped))
        }
        lastDrawn = snapshot
    }

    private fun pollPresentation() {
        val iterator = presentations.iterator()
        while (iterator.hasNext()) {
            val row = iterator.next()
            val values = NativeRaw.labFrameTimes(eglDisplay.nativeHandle, eglSurface.nativeHandle, row.frameId)
            for (i in values.indices) {
                val mask = 1 shl i
                if (row.pending and mask == 0 || values[i] == -2L) continue
                row.pending = row.pending and mask.inv()
                val kind = timestampEvents[i]
                if (values[i] <= 0) emit("${kind}_unavailable", row.snapshot, row.frameId, values[i])
                else emit(kind, row.snapshot, row.frameId, values[i] - row.snapshot.input, values[i])
            }
            if (row.pending == 0 || System.nanoTime() - row.swapped > 1_000_000_000L) {
                if (row.pending != 0) emit("timestamp_timeout", row.snapshot, row.frameId, row.pending.toLong())
                iterator.remove()
            }
        }
    }

    private fun failOnThread() {
        latest.get()?.let { emit("egl_failure", it) }
        closeEgl()
        post(failed)
    }

    private fun emit(kind: String, value: Snapshot, id: Long = 0, detail: Long = 0, stamp: Long = System.nanoTime()) =
        log.event(kind, value.trial, value.mode, value.revision, id, detail, stamp)

    private companion object {
        val timestampEvents = arrayOf("gpu_complete", "composition_latch", "display_present")
    }
}
