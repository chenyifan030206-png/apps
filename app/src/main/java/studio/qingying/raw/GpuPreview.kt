package studio.qingying.raw

import android.content.Context
import android.opengl.GLES30 as GL
import android.opengl.GLSurfaceView
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.min
import kotlin.math.roundToInt

internal fun cropSize(w: Int, h: Int, mode: Int): Pair<Int, Int> {
    val ratio = when (mode) { 1 -> 1f; 2 -> 0.8f; 3 -> 16f / 9f; else -> return w to h }
    return min(w, (h * ratio).roundToInt().coerceAtLeast(1)) to
        min(h, (w / ratio).roundToInt().coerceAtLeast(1))
}

internal class GpuPreview(context: Context, failed: () -> Unit) : GLSurfaceView(context) {
    private val renderer = PreviewRenderer { post { failed() } }

    init {
        setEGLContextClientVersion(3)
        setEGLConfigChooser(8, 8, 8, 0, 0, 0)
        setPreserveEGLContextOnPause(true)
        setRenderer(renderer)
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    fun submit(frame: Proxy, edits: Edits, zoom: Float, panX: Float, panY: Float) {
        val next = PreviewState(frame, edits, zoom, panX, panY)
        if (renderer.state == next) return
        renderer.state = next
        requestRender()
    }
}

private data class PreviewState(val frame: Proxy, val edits: Edits, val zoom: Float, val panX: Float, val panY: Float)

private class PreviewRenderer(private val failed: () -> Unit) : GLSurfaceView.Renderer {
    @Volatile var state: PreviewState? = null
    private var uploaded: Proxy? = null
    private var program = 0
    private var texture = 0
    private var width = 0
    private var height = 0
    private var locations = IntArray(8)

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        guarded {
            uploaded = null
            program = GL.glCreateProgram()
            val vertex = shader(GL.GL_VERTEX_SHADER, vertexSource)
            val fragment = shader(GL.GL_FRAGMENT_SHADER, fragmentSource)
            GL.glAttachShader(program, vertex)
            GL.glAttachShader(program, fragment)
            GL.glLinkProgram(program)
            GL.glDeleteShader(vertex)
            GL.glDeleteShader(fragment)
            val status = IntArray(1)
            GL.glGetProgramiv(program, GL.GL_LINK_STATUS, status, 0)
            check(status[0] == GL.GL_TRUE) { GL.glGetProgramInfoLog(program) }
            locations = arrayOf("row0", "row1", "row2", "tone", "crop", "image", "sceneReferred", "placement").map {
                GL.glGetUniformLocation(program, it)
            }.toIntArray()
            GL.glGenTextures(1, status, 0)
            texture = status[0]
            GL.glBindTexture(GL.GL_TEXTURE_2D, texture)
            GL.glTexParameteri(GL.GL_TEXTURE_2D, GL.GL_TEXTURE_MIN_FILTER, GL.GL_NEAREST)
            GL.glTexParameteri(GL.GL_TEXTURE_2D, GL.GL_TEXTURE_MAG_FILTER, GL.GL_NEAREST)
            GL.glTexParameteri(GL.GL_TEXTURE_2D, GL.GL_TEXTURE_WRAP_S, GL.GL_CLAMP_TO_EDGE)
            GL.glTexParameteri(GL.GL_TEXTURE_2D, GL.GL_TEXTURE_WRAP_T, GL.GL_CLAMP_TO_EDGE)
        }
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        editorTrace("qy.surface_configure") {
            this.width = width
            this.height = height
        }
    }

    override fun onDrawFrame(gl: GL10?) {
        val current = state ?: return
        if (program == 0 || width == 0 || height == 0) return
        guarded {
            GL.glClearColor(0.063f, 0.063f, 0.063f, 1f)
            GL.glClear(GL.GL_COLOR_BUFFER_BIT)
            GL.glUseProgram(program)
            GL.glActiveTexture(GL.GL_TEXTURE0)
            GL.glBindTexture(GL.GL_TEXTURE_2D, texture)
            val upload = uploaded !== current.frame
            if (upload) {
                val rgb = current.frame.rgb
                val alpha = current.frame.alpha
                val pixels = ByteBuffer.allocateDirect((rgb.size + (alpha?.size ?: 0)) * Float.SIZE_BYTES)
                    .order(ByteOrder.nativeOrder()).asFloatBuffer()
                if (alpha == null) {
                    pixels.put(rgb)
                } else {
                    for (i in alpha.indices) {
                        pixels.put(rgb, i * 3, 3)
                        pixels.put(alpha[i])
                    }
                }
                pixels.position(0)
                editorTrace("qy.stage_upload") {
                    GL.glTexImage2D(GL.GL_TEXTURE_2D, 0, if (alpha == null) GL.GL_RGB32F else GL.GL_RGBA32F,
                        current.frame.width, current.frame.height, 0, if (alpha == null) GL.GL_RGB else GL.GL_RGBA,
                        GL.GL_FLOAT, pixels)
                }
                uploaded = current.frame
            }
            val p = current.edits
            val matrix = NativeRaw.matrix(p.ev, p.warmth, p.tint)
            for (row in 0..2) GL.glUniform3fv(locations[row], 1, matrix, row * 3)
            GL.glUniform3f(locations[3], p.contrast, p.shadows, p.highlights)
            val (cw, ch) = cropSize(current.frame.width, current.frame.height, p.crop)
            GL.glUniform4f(locations[4], ((current.frame.width - cw) / 2).toFloat() / current.frame.width,
                ((current.frame.height - ch) / 2).toFloat() / current.frame.height,
                cw.toFloat() / current.frame.width, ch.toFloat() / current.frame.height)
            GL.glUniform1i(locations[5], 0)
            GL.glUniform1i(locations[6], if (current.frame.sceneReferred) 1 else 0)
            val scale = min(width.toFloat() / cw, height.toFloat() / ch)
            val vw = (cw * scale).roundToInt()
            val vh = (ch * scale).roundToInt()
            val left = (width - vw) / 2
            val bottom = (height - vh) / 2
            GL.glViewport(0, 0, width, height)
            GL.glUniform4f(locations[7], vw * current.zoom / width, vh * current.zoom / height,
                (2f * (left + vw * .5f + current.panX) - width) / width,
                (2f * (bottom + vh * .5f - current.panY) - height) / height)
            editorTrace("qy.gpu_submit") { GL.glDrawArrays(GL.GL_TRIANGLE_STRIP, 0, 4) }
            check(GL.glGetError() == GL.GL_NO_ERROR) { "OpenGL ES preview failed" }
            if (upload) android.util.Log.i("RawStudio", "GPU preview: ${GL.glGetString(GL.GL_RENDERER)}")
        }
    }

    private inline fun guarded(action: () -> Unit) {
        try {
            action()
        } catch (error: Exception) {
            android.util.Log.w("RawStudio", "GPU preview failed", error)
            program = 0
            failed()
        }
    }

    private fun shader(type: Int, source: String): Int {
        val shader = GL.glCreateShader(type)
        GL.glShaderSource(shader, source)
        GL.glCompileShader(shader)
        val status = IntArray(1)
        GL.glGetShaderiv(shader, GL.GL_COMPILE_STATUS, status, 0)
        check(status[0] == GL.GL_TRUE) { GL.glGetShaderInfoLog(shader) }
        return shader
    }
}

private const val vertexSource = """#version 300 es
out vec2 uv;
uniform vec4 placement;
void main() {
    vec2 p = vec2((gl_VertexID & 1) == 1 ? 1.0 : -1.0, gl_VertexID >= 2 ? 1.0 : -1.0);
    gl_Position = vec4(p * placement.xy + placement.zw, 0.0, 1.0);
    uv = vec2((p.x + 1.0) * 0.5, (1.0 - p.y) * 0.5);
}
"""

// Mirrors color.hpp; the three color matrix rows are generated by the native engine.
private const val fragmentSource = """#version 300 es
precision highp float;
uniform highp sampler2D image;
uniform bool sceneReferred;
uniform vec3 row0, row1, row2, tone;
uniform vec4 crop;
in vec2 uv;
out vec4 color;
void main() {
    vec4 source = texture(image, crop.xy + uv * crop.zw);
    vec3 raw = source.rgb;
    vec3 rgb = vec3(dot(row0, raw), dot(row1, raw), dot(row2, raw));
    float y = dot(rgb, vec3(0.212639, 0.715169, 0.072192));
    if (y <= 1e-7) {
        float matte = 1.0 - source.a;
        float encoded = matte <= 0.0031308 ? 12.92 * matte : 1.055 * pow(matte, 1.0 / 2.4) - 0.055;
        color = vec4(vec3(encoded), 1.0);
        return;
    }
    float low = 1.0 / (1.0 + 8.0 * y);
    float high = y / (y + 0.45);
    float adjusted = y * exp2(tone.y * low + tone.z * high);
    float shaped = 0.18 * pow(adjusted / 0.18, exp2(0.55 * tone.x));
    float d = shaped - 0.65;
    float mapped = !sceneReferred ? min(shaped, 1.0)
        : d <= 0.0 ? shaped : 0.65 + 0.35 * d / (0.35 + d);
    rgb *= mapped / y;
    float minimum = min(rgb.r, min(rgb.g, rgb.b));
    float maximum = max(rgb.r, max(rgb.g, rgb.b));
    float chroma = 1.0;
    if (minimum < 0.0) chroma = min(chroma, mapped / (mapped - minimum));
    if (maximum > 1.0) chroma = min(chroma, (1.0 - mapped) / (maximum - mapped));
    vec3 linear = clamp(vec3(mapped) + (rgb - vec3(mapped)) * chroma, 0.0, 1.0);
    linear = mix(vec3(1.0), linear, source.a);
    vec3 encoded = mix(1.055 * pow(linear, vec3(1.0 / 2.4)) - 0.055, 12.92 * linear,
        lessThanEqual(linear, vec3(0.0031308)));
    color = vec4(encoded, 1.0);
}
"""
