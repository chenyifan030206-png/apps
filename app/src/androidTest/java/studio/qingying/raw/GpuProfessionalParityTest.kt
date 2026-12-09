package studio.qingying.raw

import android.opengl.EGL14 as EGL
import android.opengl.EGLConfig
import android.opengl.GLES30 as GL
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import kotlin.math.abs

class GpuProfessionalParityTest {
    @Test fun professionalColorStagesMatchNativeCpu() {
        val n = 64
        val display = EGL.eglGetDisplay(EGL.EGL_DEFAULT_DISPLAY)
        assertTrue(EGL.eglInitialize(display, IntArray(1), 0, IntArray(1), 0))
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        assertTrue(EGL.eglChooseConfig(display, intArrayOf(EGL.EGL_RENDERABLE_TYPE, 0x40,
            EGL.EGL_SURFACE_TYPE, EGL.EGL_PBUFFER_BIT, EGL.EGL_RED_SIZE, 8, EGL.EGL_GREEN_SIZE, 8,
            EGL.EGL_BLUE_SIZE, 8, EGL.EGL_ALPHA_SIZE, 8, EGL.EGL_NONE), 0, configs, 0, 1, count, 0))
        assertTrue(count[0] > 0)
        val surface = EGL.eglCreatePbufferSurface(display, configs[0],
            intArrayOf(EGL.EGL_WIDTH, n, EGL.EGL_HEIGHT, n, EGL.EGL_NONE), 0)
        val context = EGL.eglCreateContext(display, configs[0], EGL.EGL_NO_CONTEXT,
            intArrayOf(EGL.EGL_CONTEXT_CLIENT_VERSION, 3, EGL.EGL_NONE), 0)
        try {
            assertTrue(EGL.eglMakeCurrent(display, surface, surface, context))
            val rgb = FloatArray(n*n*3) { i -> (((i / 3 * (i % 3 + 3)) % 251) + 4) / 255f }
            val frame = Proxy(n, n, rgb, "", 0f)
            val cube = CubeLut(2,
                List(24) { i -> if (((i / 3) and (1 shl (i % 3))) != 0) .83f else .04f },
                listOf(0f,0f,0f), listOf(1f,1f,1f))
            val pro = Pros(curves = mapOf(0 to listOf(CurvePoint(0f,0f), CurvePoint(.5f,.38f), CurvePoint(1f,1f))),
                hsl = mapOf(1 to .45f, 5 to -.2f, 21 to .3f),
                wheels = mapOf(0 to 32f, 1 to .35f, 4 to .12f), lut = cube, lutAmount = .6f)
            val renderer = PreviewRenderer { fail("GLES renderer failed") }
            renderer.onSurfaceCreated(null, null)
            renderer.onSurfaceChanged(null, n, n)
            for (edits in listOf(Edits(), Edits(ev = .2f, pro = pro), Edits(pro = pro.set(Control.Mono, 1f)),
                Edits(ev = .15f, pro = pro.set(Control.Fade,.18f).set(Control.Vignette,-.17f).let {
                    if (androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("qingyingGpuDetail") == "true")
                        it.set(Control.Texture,.45f).set(Control.Clarity,.22f).set(Control.Dehaze,.38f)
                    else it
                },
                    geometry = Geometry(turns = 1, flipY = true, angle = 3.48f, perspectiveX = .15f)))) {
                renderer.state = PreviewState(frame, edits, 1f, 0f, 0f, CanvasRegion.full(n,n))
                renderer.onDrawFrame(null)
                val raw = ByteBuffer.allocateDirect(n*n*4)
                GL.glReadPixels(0, 0, n, n, GL.GL_RGBA, GL.GL_UNSIGNED_BYTE, raw)
                assertEquals(GL.GL_NO_ERROR, GL.glGetError())
                val cpu = edits.professionalPreview(frame)
                try {
                    val diffs = ArrayList<Int>(n*n*3)
                    for (y in 0 until n) for (x in 0 until n) for (ch in 0 until 3) {
                        val fromGl = raw.get(((n-y-1)*n+x)*4+ch).toInt() and 255
                        val fromCpu = (cpu.getPixel(x,y) shr (16-ch*8)) and 255
                        diffs.add(abs(fromGl-fromCpu))
                    }
                    diffs.sort()
                    val p99 = diffs[(diffs.size*.99).toInt()]
                    android.util.Log.i("RawStudioTest", "GPU CPU color parity p99=$p99")
                    assertTrue("GLES vs native CPU channel P99=$p99",p99<=2)
                } finally { cpu.recycle() }
            }
        } finally {
            EGL.eglMakeCurrent(display, EGL.EGL_NO_SURFACE, EGL.EGL_NO_SURFACE, EGL.EGL_NO_CONTEXT)
            EGL.eglDestroyContext(display, context)
            EGL.eglDestroySurface(display, surface)
            EGL.eglTerminate(display)
        }
    }
}
