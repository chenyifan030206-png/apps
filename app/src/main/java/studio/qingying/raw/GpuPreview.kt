package studio.qingying.raw

import android.content.Context
import android.opengl.GLES30 as GL
import android.opengl.GLSurfaceView
import android.os.Trace
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.roundToInt

internal fun cropSize(w: Int, h: Int, mode: Int): Pair<Int, Int> {
    val ratio = when (mode) { 1 -> 1f; 2 -> 0.8f; 3 -> 16f / 9f; else -> return w to h }
    return min(w, (h * ratio).roundToInt().coerceAtLeast(1)) to
        min(h, (w / ratio).roundToInt().coerceAtLeast(1))
}

private val gpuControls = setOf(Control.Whites, Control.Blacks, Control.Compression,
    Control.ToneShadows, Control.ToneDarks, Control.ToneLights, Control.ToneHighlights,
    Control.Saturation, Control.Vibrance, Control.Mono, Control.GradeBlend, Control.GradeBalance,
    Control.SkinProtection, Control.HighlightProtection, Control.PointHue, Control.PointWidth, Control.PointSoft,
    Control.PointSat, Control.PointShift, Control.PointLight, Control.PointChroma, Control.PointLuma, Control.PointExclude,
    Control.Texture, Control.Clarity, Control.Dehaze, Control.Fade, Control.Vignette, Control.Midpoint,
    Control.Roundness, Control.Feather, Control.VignetteProtect).mapTo(HashSet()) { it.name }

internal fun Edits.hasGpuNeighborhood(): Boolean =
    pro[Control.Texture] != 0f || pro[Control.Clarity] != 0f || pro[Control.Dehaze] != 0f

internal fun Edits.canUseGpuPreview(neighborhoodSupported: Boolean = true): Boolean =
    masks.none { layer ->
        layer.visible && layer.opacity > 0f &&
            (layer.controls.values.any { it != 0f } || layer.shapes.any { it.type.repair && it.points.isNotEmpty() })
    } && pro.values.keys.all(gpuControls::contains) && (neighborhoodSupported || !hasGpuNeighborhood())

internal data class CanvasRegion(val left: Float, val top: Float, val width: Float, val height: Float) {
    val centerX get() = left + width * .5f
    val centerY get() = top + height * .5f
    companion object {
        fun full(width: Int, height: Int) = CanvasRegion(0f, 0f, width.toFloat(), height.toFloat())
    }
}

internal enum class PreviewRoute { DIRECT, BLIT, QUAD }
internal object PreviewRouteSelection {
    @Volatile var selected: PreviewRoute = PreviewRoute.BLIT
}

internal class GpuPreview(context: Context, detailCapability: (Boolean) -> Unit, failed: () -> Unit) : GLSurfaceView(context) {
    private val renderer = PreviewRenderer({ post { detailCapability(it) } }) { post { failed() } }

    init {
        setEGLContextClientVersion(3)
        setEGLConfigChooser(8, 8, 8, 0, 0, 0)
        setPreserveEGLContextOnPause(true)
        setRenderer(renderer)
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    fun submit(frame: Proxy, edits: Edits, zoom: Float, panX: Float, panY: Float, region: CanvasRegion) {
        val next = PreviewState(frame, edits, zoom, panX, panY, region)
        if (renderer.state == next) return
        renderer.state = next
        requestRender()
    }
}

internal data class PreviewState(val frame: Proxy, val edits: Edits, val zoom: Float, val panX: Float, val panY: Float, val region: CanvasRegion)

internal class PreviewRenderer(private val detailCapability: (Boolean) -> Unit = {},
                               private val trackLegacyFence: Boolean = true,
                               private val failed: () -> Unit) : GLSurfaceView.Renderer {
    @Volatile var state: PreviewState? = null
    private var uploaded: Proxy? = null
    private data class ColorPipeline(val program: Int, val locations: IntArray, val professional: GpuProfessional)
    private lateinit var normalPipeline: ColorPipeline
    private var detailPipeline: ColorPipeline? = null
    private var program = 0
    private var quadProgram = 0
    private var submittedEdits: Edits? = null
    private lateinit var professional: GpuProfessional
    private var texture = 0
    private var width = 0
    private var height = 0
    private var locations = IntArray(18)
    private var baseProgram = 0
    private lateinit var baseLocations: IntArray
    private var base = DevelopedLayer()
    private var developed = DevelopedLayer()
    private var original = DevelopedLayer()
    private val neutralEdits = Array(4) { Edits(crop = it) }
    private var completionFence = 0L
    private var completionStart = 0L
    private var submittedRevision = 0L
    private var outstandingRevision = 0L

    private class DevelopedLayer {
        var texture = 0
        var framebuffer = 0
        var width = 0
        var height = 0
        var frame: Proxy? = null
        var edits: Edits? = null
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        guarded {
            uploaded = null
            submittedEdits = null
            completionFence = 0L
            normalPipeline = createColorPipeline(false)
            detailPipeline = null
            activate(normalPipeline)
            val driver = GL.glGetString(GL.GL_RENDERER).orEmpty()
            val supported = !driver.contains("SwiftShader",ignoreCase=true) && !driver.contains("llvmpipe",ignoreCase=true) &&
                GL.glGetString(GL.GL_EXTENSIONS).orEmpty().split(' ').contains("GL_EXT_color_buffer_float")
            detailCapability(supported)
            quadProgram = 0
            baseProgram = 0
            base = DevelopedLayer()
            val baseName = IntArray(1)
            GL.glGenTextures(1,baseName,0)
            base.texture = baseName[0]
            GL.glActiveTexture(GL.GL_TEXTURE3)
            GL.glBindTexture(GL.GL_TEXTURE_2D,base.texture)
            GL.glTexParameteri(GL.GL_TEXTURE_2D,GL.GL_TEXTURE_MIN_FILTER,GL.GL_NEAREST)
            GL.glTexParameteri(GL.GL_TEXTURE_2D,GL.GL_TEXTURE_MAG_FILTER,GL.GL_NEAREST)
            GL.glTexImage2D(GL.GL_TEXTURE_2D,0,GL.GL_RGBA8,1,1,0,GL.GL_RGBA,GL.GL_UNSIGNED_BYTE,null)
            GL.glActiveTexture(GL.GL_TEXTURE0)
            val status = IntArray(1)
            val layers = IntArray(2)
            val framebuffers = IntArray(2)
            GL.glGenTextures(2, layers, 0)
            GL.glGenFramebuffers(2, framebuffers, 0)
            developed = DevelopedLayer().apply {
                texture = layers[0]
                framebuffer = framebuffers[0]
            }
            original = DevelopedLayer().apply {
                texture = layers[1]
                framebuffer = framebuffers[1]
            }
            GL.glGenTextures(1, status, 0)
            texture = status[0]
            GL.glBindTexture(GL.GL_TEXTURE_2D, texture)
            val linear = GL.glGetString(GL.GL_EXTENSIONS).orEmpty().split(' ').contains("GL_OES_texture_float_linear")
            val filtering = if (linear) GL.GL_LINEAR else GL.GL_NEAREST
            GL.glTexParameteri(GL.GL_TEXTURE_2D, GL.GL_TEXTURE_MIN_FILTER, filtering)
            GL.glTexParameteri(GL.GL_TEXTURE_2D, GL.GL_TEXTURE_MAG_FILTER, filtering)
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
            if (completionFence != 0L) {
                val result = GL.glClientWaitSync(completionFence, 0, 0L)
                if (result != GL.GL_TIMEOUT_EXPIRED) {
                    if (result == GL.GL_ALREADY_SIGNALED || result == GL.GL_CONDITION_SATISFIED) {
                        editorCounter("qy.gpu_complete_revision", outstandingRevision)
                        editorCounter("qy.gpu_complete_observed_ns", System.nanoTime() - completionStart)
                    }
                    GL.glDeleteSync(completionFence)
                    completionFence = 0L
                }
            }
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
                editorCounter("qy.source_texture_width", current.frame.width.toLong())
                editorCounter("qy.source_texture_height", current.frame.height.toLong())
            }
            val p = current.edits
            if (p.hasGpuNeighborhood()) {
                val pipeline = detailPipeline ?: createColorPipeline(true).also { detailPipeline = it }
                activate(pipeline)
                prepareNeighborhood(current.frame,p)
            } else activate(normalPipeline)
            val bounds = p.geometry.nativeCrop(current.frame.width, current.frame.height, p.crop)
            val output = p.geometry.outputBounds(bounds)
            val cw = output[2]
            val ch = output[3]
            // Budget for the full surface, independently of panel and pan.
            val screenFit = min(width.toFloat() / cw, height.toFloat() / ch)
            val capacity = min(1f, screenFit)
            val targetWidth = ceil(cw * capacity).toInt().coerceIn(1, cw)
            val targetHeight = ceil(ch * capacity).toInt().coerceIn(1, ch)
            val neutral = neutralEdits[p.crop.coerceIn(0, neutralEdits.lastIndex)]
            val layer = if (p == neutral || (p.geometry != Geometry() && p == neutral.copy(geometry = p.geometry)))
                original else developed
            val route = PreviewRouteSelection.selected
            if (route != PreviewRoute.DIRECT) prepare(layer, current.frame, p, bounds, targetWidth, targetHeight)

            GL.glBindFramebuffer(GL.GL_FRAMEBUFFER, 0)
            GL.glClearColor(0.063f, 0.063f, 0.063f, 1f)
            GL.glClear(GL.GL_COLOR_BUFFER_BIT)
            val region = current.region
            val fit = min(region.width / cw, region.height / ch) * current.zoom
            val displayWidth = cw * fit
            val displayHeight = ch * fit
            val centerX = region.centerX + current.panX * region.width
            val centerY = height - region.centerY - current.panY * region.height
            GL.glEnable(GL.GL_SCISSOR_TEST)
            GL.glScissor(region.left.roundToInt(), (height - region.top - region.height).roundToInt(),
                region.width.roundToInt().coerceAtLeast(1), region.height.roundToInt().coerceAtLeast(1))
            editorTrace("qy.gpu_submit") {
                editorCounter("qy.preview_route", route.ordinal.toLong())
                when (route) {
                    PreviewRoute.BLIT -> {
                        GL.glBindFramebuffer(GL.GL_READ_FRAMEBUFFER, layer.framebuffer)
                        GL.glBlitFramebuffer(0, 0, layer.width, layer.height,
                            (centerX - displayWidth * .5f).roundToInt(), (centerY - displayHeight * .5f).roundToInt(),
                            (centerX + displayWidth * .5f).roundToInt(), (centerY + displayHeight * .5f).roundToInt(),
                            GL.GL_COLOR_BUFFER_BIT, GL.GL_LINEAR)
                        GL.glBindFramebuffer(GL.GL_READ_FRAMEBUFFER, 0)
                    }
                    PreviewRoute.DIRECT, PreviewRoute.QUAD -> {
                        val placement = if (route == PreviewRoute.DIRECT) {
                            inputs(current.frame, p, bounds)
                            locations[7]
                        } else {
                            if (quadProgram == 0) quadProgram = link(vertexSource, quadSource)
                            GL.glUseProgram(quadProgram)
                            GL.glBindTexture(GL.GL_TEXTURE_2D, layer.texture)
                            GL.glGetUniformLocation(quadProgram,"placement")
                        }
                        GL.glViewport(0, 0, width, height)
                        GL.glUniform4f(placement,displayWidth/width,displayHeight/height,
                            2f*centerX/width-1f,2f*centerY/height-1f)
                        GL.glDrawArrays(GL.GL_TRIANGLE_STRIP,0,4)
                    }
                }
            }
            GL.glDisable(GL.GL_SCISSOR_TEST)
            if (trackLegacyFence && Trace.isEnabled()) {
                val revision = ++submittedRevision
                editorCounter("qy.gpu_submit_revision", revision)
                if (completionFence == 0L) {
                    completionStart = System.nanoTime()
                    outstandingRevision = revision
                    completionFence = GL.glFenceSync(GL.GL_SYNC_GPU_COMMANDS_COMPLETE, 0)
                }
            }
            check(GL.glGetError() == GL.GL_NO_ERROR) { "OpenGL ES preview failed" }
            if (upload) android.util.Log.i("RawStudio", "GPU preview: ${GL.glGetString(GL.GL_RENDERER)}")
        }
    }

    private fun createColorPipeline(detail: Boolean): ColorPipeline {
        val shader = editorTrace("qy.pipeline_create") {
            link(vertexSource, fragmentSource.replace("#define QY_DETAIL 0","#define QY_DETAIL ${if (detail) 1 else 0}"))
        }
        val uniforms = arrayOf("row0", "row1", "row2", "tone", "crop", "image", "sceneReferred", "placement",
            "levels", "zones", "colorAmount", "geometry", "orientation", "outputWindow", "detail", "finishing", "vignette",
            "developedBase").map { GL.glGetUniformLocation(shader,it) }.toIntArray()
        return ColorPipeline(shader,uniforms,GpuProfessional(shader))
    }

    private fun activate(pipeline: ColorPipeline) {
        if (program == pipeline.program) return
        program = pipeline.program
        locations = pipeline.locations
        professional = pipeline.professional
        submittedEdits = null
    }

    private fun prepareNeighborhood(frame: Proxy, edits: Edits) {
        val key = Edits(edits.ev,edits.warmth,edits.tint,edits.contrast,edits.shadows,edits.highlights)
        if (base.frame === frame && base.edits == key) return
        if (baseProgram == 0) {
            check(GL.glGetString(GL.GL_EXTENSIONS).orEmpty().split(' ').contains("GL_EXT_color_buffer_float")) {
                "FP32 neighborhood framebuffer unsupported"
            }
            baseProgram = link(vertexSource, baseSource)
            baseLocations = arrayOf("row0", "row1", "row2", "tone", "sceneReferred", "placement").map {
                GL.glGetUniformLocation(baseProgram, it)
            }.toIntArray()
            val names = IntArray(1)
            GL.glGenFramebuffers(1,names,0)
            base.framebuffer = names[0]
        }
        GL.glBindFramebuffer(GL.GL_FRAMEBUFFER,base.framebuffer)
        if (base.width != frame.width || base.height != frame.height) {
            GL.glActiveTexture(GL.GL_TEXTURE3)
            GL.glBindTexture(GL.GL_TEXTURE_2D,base.texture)
            GL.glTexParameteri(GL.GL_TEXTURE_2D,GL.GL_TEXTURE_MIN_FILTER,GL.GL_NEAREST)
            GL.glTexParameteri(GL.GL_TEXTURE_2D,GL.GL_TEXTURE_MAG_FILTER,GL.GL_NEAREST)
            GL.glTexImage2D(GL.GL_TEXTURE_2D,0,GL.GL_RGBA32F,frame.width,frame.height,0,GL.GL_RGBA,GL.GL_FLOAT,null)
            GL.glFramebufferTexture2D(GL.GL_FRAMEBUFFER,GL.GL_COLOR_ATTACHMENT0,GL.GL_TEXTURE_2D,base.texture,0)
            check(GL.glCheckFramebufferStatus(GL.GL_FRAMEBUFFER) == GL.GL_FRAMEBUFFER_COMPLETE)
            base.width = frame.width
            base.height = frame.height
        }
        GL.glUseProgram(baseProgram)
        GL.glActiveTexture(GL.GL_TEXTURE0)
        GL.glBindTexture(GL.GL_TEXTURE_2D,texture)
        val matrix = NativeRaw.matrix(edits.ev,edits.warmth,edits.tint)
        for (row in 0..2) GL.glUniform3fv(baseLocations[row], 1, matrix, row * 3)
        GL.glUniform3f(baseLocations[3], edits.contrast, edits.shadows, edits.highlights)
        GL.glUniform1i(baseLocations[4], if (frame.sceneReferred) 1 else 0)
        GL.glUniform4f(baseLocations[5], 1f, 1f, 0f, 0f)
        GL.glViewport(0,0,frame.width,frame.height)
        editorTrace("qy.gpu_neighborhood_base") { GL.glDrawArrays(GL.GL_TRIANGLE_STRIP,0,4) }
        GL.glBindFramebuffer(GL.GL_FRAMEBUFFER,0)
        base.frame = frame
        base.edits = key
    }

    private fun prepare(layer: DevelopedLayer, frame: Proxy, edits: Edits, bounds: IntArray,
                        targetWidth: Int, targetHeight: Int) {
        if (layer.width != targetWidth || layer.height != targetHeight) {
            editorTrace("qy.developed_texture_allocate") {
                GL.glBindTexture(GL.GL_TEXTURE_2D, layer.texture)
                GL.glTexImage2D(GL.GL_TEXTURE_2D, 0, GL.GL_RGBA8, targetWidth, targetHeight,
                    0, GL.GL_RGBA, GL.GL_UNSIGNED_BYTE, null)
                GL.glTexParameteri(GL.GL_TEXTURE_2D, GL.GL_TEXTURE_MIN_FILTER, GL.GL_LINEAR)
                GL.glTexParameteri(GL.GL_TEXTURE_2D, GL.GL_TEXTURE_MAG_FILTER, GL.GL_LINEAR)
                GL.glTexParameteri(GL.GL_TEXTURE_2D, GL.GL_TEXTURE_WRAP_S, GL.GL_CLAMP_TO_EDGE)
                GL.glTexParameteri(GL.GL_TEXTURE_2D, GL.GL_TEXTURE_WRAP_T, GL.GL_CLAMP_TO_EDGE)
                GL.glBindFramebuffer(GL.GL_FRAMEBUFFER, layer.framebuffer)
                GL.glFramebufferTexture2D(GL.GL_FRAMEBUFFER, GL.GL_COLOR_ATTACHMENT0, GL.GL_TEXTURE_2D, layer.texture, 0)
                check(GL.glCheckFramebufferStatus(GL.GL_FRAMEBUFFER) == GL.GL_FRAMEBUFFER_COMPLETE)
            }
            layer.width = targetWidth
            layer.height = targetHeight
            layer.frame = null
        }
        if (layer.frame === frame && layer.edits == edits) return
        editorTrace("qy.gpu_develop") {
            GL.glBindFramebuffer(GL.GL_FRAMEBUFFER, layer.framebuffer)
            inputs(frame, edits, bounds)
            GL.glUniform4f(locations[7], 1f, 1f, 0f, 0f)
            GL.glViewport(0, 0, targetWidth, targetHeight)
            GL.glDrawArrays(GL.GL_TRIANGLE_STRIP, 0, 4)
            layer.frame = frame
            layer.edits = edits
        }
    }

    private fun inputs(frame: Proxy, edits: Edits, bounds: IntArray) {
        GL.glUseProgram(program)
        GL.glBindTexture(GL.GL_TEXTURE_2D, texture)
        if (submittedEdits != edits) {
            val matrix = NativeRaw.matrix(edits.ev, edits.warmth, edits.tint)
            for (row in 0..2) GL.glUniform3fv(locations[row], 1, matrix, row * 3)
            GL.glUniform3f(locations[3], edits.contrast, edits.shadows, edits.highlights)
            val pro = edits.pro
            GL.glUniform3f(locations[8], pro[Control.Whites], pro[Control.Blacks], pro[Control.Compression])
            GL.glUniform4f(locations[9], pro[Control.ToneShadows], pro[Control.ToneDarks],
                pro[Control.ToneLights], pro[Control.ToneHighlights])
            GL.glUniform2f(locations[10], pro[Control.Saturation], pro[Control.Vibrance])
            GL.glUniform3f(locations[14], pro[Control.Texture], pro[Control.Clarity], pro[Control.Dehaze])
            GL.glUniform3f(locations[15], pro[Control.Fade], pro[Control.Vignette], pro[Control.VignetteProtect])
            GL.glUniform3f(locations[16], pro[Control.Midpoint], pro[Control.Roundness], pro[Control.Feather])
            professional.update(pro)
            submittedEdits = edits
        }
        GL.glUniform4f(locations[4], bounds[0].toFloat(), bounds[1].toFloat(), bounds[2].toFloat(), bounds[3].toFloat())
        val geometry = edits.geometry
        GL.glUniform4f(locations[11], geometry.angle, geometry.perspectiveX, geometry.perspectiveY, geometry.radial)
        GL.glUniform3i(locations[12], geometry.turns and 3, if (geometry.flipX) 1 else 0, if (geometry.flipY) 1 else 0)
        val output = geometry.outputBounds(bounds)
        val rotated = (geometry.turns and 1) != 0
        val pw = bounds[if (rotated) 3 else 2].toFloat()
        val ph = bounds[if (rotated) 2 else 3].toFloat()
        GL.glUniform4f(locations[13], output[0] / pw, output[1] / ph, output[2] / pw, output[3] / ph)
        GL.glUniform1i(locations[5], 0)
        GL.glUniform1i(locations[17], 3)
        GL.glUniform1i(locations[6], if (frame.sceneReferred) 1 else 0)
    }

    private fun link(vertexCode: String, fragmentCode: String): Int {
        val shaderProgram = GL.glCreateProgram()
        val vertex = shader(GL.GL_VERTEX_SHADER, vertexCode)
        val fragment = shader(GL.GL_FRAGMENT_SHADER, fragmentCode)
        GL.glAttachShader(shaderProgram, vertex)
        GL.glAttachShader(shaderProgram, fragment)
        GL.glLinkProgram(shaderProgram)
        GL.glDeleteShader(vertex)
        GL.glDeleteShader(fragment)
        val status = IntArray(1)
        GL.glGetProgramiv(shaderProgram, GL.GL_LINK_STATUS, status, 0)
        check(status[0] == GL.GL_TRUE) { GL.glGetProgramInfoLog(shaderProgram) }
        return shaderProgram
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

private const val quadSource = """#version 300 es
precision highp float;
uniform sampler2D image;
in vec2 uv;
out vec4 color;
void main() { color = texture(image, vec2(uv.x,1.0-uv.y)); }
"""

private const val baseGamut = """
vec3 fixedGamut(vec3 rgb, float y) {
    float lo = min(rgb.r, min(rgb.g, rgb.b));
    float hi = max(rgb.r, max(rgb.g, rgb.b));
    float gain = 1.0;
    if (lo < 0.0) gain = min(gain, y / (y - lo));
    if (hi > 1.0) gain = min(gain, (1.0 - y) / (hi - y));
    return clamp(vec3(y) + (rgb - y) * gain, 0.0, 1.0);
}
"""

private const val baseDevelop = """
vec4 developBase(vec4 source) {
    vec3 raw = source.rgb;
    vec3 rgb = vec3(dot(row0, raw), dot(row1, raw), dot(row2, raw));
    float y = dot(rgb, LUMA);
    vec3 linear = vec3(0.0);
    if (y > 1e-7) {
        float low = 1.0 / (1.0 + 8.0 * y);
        float high = y / (y + 0.45);
        float adjusted = y * exp2(tone.y * low + tone.z * high);
        float shaped = 0.18 * pow(adjusted / 0.18, exp2(0.55 * tone.x));
        float d = shaped - 0.65;
        float mapped = !sceneReferred ? min(shaped, 1.0)
            : d <= 0.0 ? shaped : 0.65 + 0.35 * d / (0.35 + d);
        linear = fixedGamut(rgb * (mapped / y), mapped);
    }
    return vec4(linear, source.a);
}
"""

private val baseSource = """#version 300 es
precision highp float;
uniform highp sampler2D image;
uniform bool sceneReferred;
uniform vec3 row0,row1,row2,tone;
in vec2 uv;
out vec4 color;
const vec3 LUMA = vec3(.212639,.715169,.072192);
$baseGamut
$baseDevelop
void main() {
    ivec2 size=textureSize(image,0);
    ivec2 pixel=ivec2(gl_FragCoord.xy);
    color=developBase(texelFetch(image,ivec2(pixel.x,size.y-1-pixel.y),0));
}
"""

// Mirrors color.hpp; the three color matrix rows are generated by the native engine.
private val fragmentSource = """#version 300 es
#define QY_DETAIL 0
precision highp float;
uniform highp sampler2D image, developedBase;
uniform bool sceneReferred;
uniform vec3 row0, row1, row2, tone, levels, detail, finishing, vignette;
uniform vec4 crop, zones, geometry, outputWindow;
uniform ivec3 orientation;
uniform vec2 colorAmount;
in vec2 uv;
out vec4 color;
$professionalUniforms
const vec3 LUMA = vec3(.212639,.715169,.072192);

$baseGamut
vec3 gamut(vec3 rgb) { return fixedGamut(rgb, clamp(dot(rgb, LUMA), 0.0, 1.0)); }

vec3 gradeLevels(vec3 rgb) {
    float y = clamp(dot(rgb, LUMA), 0.0, 1.0);
    vec4 weights = vec4(1.0-smoothstep(.03,.29,y),
        smoothstep(.05,.2,y)*(1.0-smoothstep(.27,.53,y)),
        smoothstep(.28,.51,y)*(1.0-smoothstep(.63,.88,y)),
        smoothstep(.62,.96,y));
    float mapped = clamp(y + .24*levels.x*smoothstep(.55,.98,y)
        + .10*levels.y*(1.0-smoothstep(.015,.22,y))
        + .34*dot(zones,weights)*y*(1.0-y) + .58*levels.z*(.42-y)*y*(1.0-y), 0.0,1.0);
    mapped = curveLookup(4, mapped);
    vec3 outRgb = y > .000001 ? rgb * (mapped/y) : vec3(mapped);
    for (int i = 0; i < 3; ++i) outRgb[i] = curveLookup(i+1, curveLookup(0, outRgb[i]));
    return outRgb;
}

vec3 toLab(vec3 rgb) {
    vec3 lms = vec3(dot(rgb, vec3(.41222147,.53633254,.05144599)),
        dot(rgb, vec3(.21190350,.68069955,.10739696)),
        dot(rgb, vec3(.08830246,.28171884,.62997870)));
    lms = pow(max(vec3(0.0),lms),vec3(1.0/3.0));
    return vec3(dot(lms,vec3(.21045426,.79361779,-.00407205)),
        dot(lms,vec3(1.97799850,-2.42859221,.45059371)),
        dot(lms,vec3(.02590404,.78277177,-.80867577)));
}

vec3 fromLab(vec3 lab) {
    vec3 lms = vec3(dot(lab,vec3(1.0,.39633778,.21580376)),
        dot(lab,vec3(1.0,-.10556135,-.06385417)),
        dot(lab,vec3(1.0,-.08948418,-1.29148555)));
    lms = lms*lms*lms;
    return vec3(dot(lms, vec3(4.07674166,-3.30771159,.23096993)),
        dot(lms, vec3(-1.26843800,2.60975740,-.34131940)),
        dot(lms, vec3(-.00419609,-.70341861,1.70761470)));
}

vec3 gradeColor(vec3 rgb) {
    vec3 lab = toLab(gamut(rgb));
    float chroma = length(lab.yz);
    float angle = chroma > 0.0 ? atan(lab.z, lab.y) : 0.0;
    float deg = degrees(angle) + (angle < 0.0 ? 360.0 : 0.0);
    float skin = smoothstep(.018,.11,chroma)*(1.0-smoothstep(18.0,44.0,abs(deg-51.0)));
    const float centers[8] = float[8](27.0,54.0,103.0,145.0,194.0,259.0,296.0,332.0);
    vec3 bands = vec3(0.0);
    float gray = 0.0, total = 0.0;
    for (int i = 0; i < 8; ++i) {
        float d = abs(mod(deg-centers[i]+180.0,360.0)-180.0);
        float w = 1.0-smoothstep(0.0,61.0,d);
        bands += w*hslBands[i];
        gray += w*monoBands[i];
        total += w;
    }
    float weight = smoothstep(.003,.055,chroma)/max(1.0,total);
    float distance = abs(mod(deg-pointRange.x+180.0,360.0)-180.0)/180.0;
    float mask = (1.0-smoothstep(pointRange.y*.65,pointRange.y+pointRange.z*.35,distance)) *
        (1.0-smoothstep(.08,.42,abs(chroma*3.0-pointTarget.x))) *
        (1.0-smoothstep(.12,.68,abs(lab.x-pointTarget.y)));
    float selected = (pointTarget.z != 0.0 ? 1.0-mask : mask)*smoothstep(.006,.08,chroma);
    angle += .69*(bands.x*weight + pointColor.x*selected);
    float adjusted = max(0.0, chroma*(1.0 + colorAmount.x + bands.y*weight + pointColor.y*selected +
        colorAmount.y*(1.0-smoothstep(.035,.26,chroma))*(1.0-.65*skin)));
    lab.x += .19*(bands.z*weight + pointColor.z*selected);
    lab.yz = adjusted*vec2(cos(angle),sin(angle));
    float pos = clamp(lab.x-.28*gradeControls.y,0.0,1.0);
    float overlap = .12+.55*gradeControls.x;
    float dark = 1.0-smoothstep(.37-overlap*.5,.37+overlap*.5,pos);
    float bright = smoothstep(.68-overlap*.5,.68+overlap*.5,pos);
    vec4 weights = vec4(dark,1.0-dark-bright,bright,1.0);
    for (int i = 0; i < 4; ++i) {
        vec3 wheel = gradeWheels[i];
        if (wheel.y == 0.0 && wheel.z == 0.0) continue;
        float protection = (1.0-gradeControls.z*skin) *
            (1.0-gradeControls.w*smoothstep(.73,.98,lab.x));
        float hue = radians(wheel.x);
        lab.yz += vec2(cos(hue),sin(hue))*(weights[i]*protection*.19*wheel.y);
        lab.x += weights[i]*protection*.22*wheel.z;
    }
    if (professionalStages.z != 0) {
        lab.x += .28*gray*weight;
        lab.yz = vec2(0.0);
    }
    lab.x = clamp(lab.x,0.0,1.0);
    return gamut(fromLab(lab));
}

$baseDevelop
vec4 transformedBase(out ivec2 sourceIndex) {
    ivec2 dimensions = textureSize(image, 0);
    vec2 planeUv = outputWindow.xy + uv * outputWindow.zw;
    if (all(equal(geometry, vec4(0.0))) && all(equal(orientation, ivec3(0)))) {
        vec2 at = crop.xy + planeUv*crop.zw;
        sourceIndex = clamp(ivec2(at), ivec2(0), dimensions-1);
        return developBase(texture(image, at/vec2(dimensions)));
    }
    int turn = orientation.x;
    vec2 outputSize = (turn % 2) == 0 ? crop.zw : crop.wz;
    vec2 xy = planeUv - .5;
    float angle = radians(geometry.x), ca = cos(angle), sa = sin(angle);
    float scale = 1.0 + .38*(abs(geometry.y)+abs(geometry.z)) + .45*max(0.0,geometry.w);
    float radial = 1.0 + geometry.w*dot(xy,xy)*1.6;
    float plane = max(.4, 1.0 + dot(geometry.yz, xy)*.6);
    float z = max(abs(ca)+abs(sa)*outputSize.y/outputSize.x, abs(ca)+abs(sa)*outputSize.x/outputSize.y)*scale*plane;
    vec2 p = xy*outputSize;
    p = vec2(ca*p.x + sa*p.y, -sa*p.x+ca*p.y)*(radial/z);
    p = turn == 1 ? vec2(p.y,-p.x) : turn == 2 ? -p : turn == 3 ? vec2(-p.y,p.x) : p;
    if (orientation.y != 0) p.x = -p.x;
    if (orientation.z != 0) p.y = -p.y;
    vec2 at = clamp(crop.xy + crop.zw*.5 + p - .5, vec2(0.0), vec2(dimensions-1));
    ivec2 i = ivec2(at), j = min(i+1, dimensions-1);
    sourceIndex = i;
    vec2 w = fract(at);
    vec4 a = developBase(texelFetch(image, i, 0));
    vec4 b = developBase(texelFetch(image, ivec2(j.x,i.y), 0));
    vec4 c = developBase(texelFetch(image, ivec2(i.x,j.y), 0));
    vec4 d = developBase(texelFetch(image, j, 0));
    a.rgb *= a.a; b.rgb *= b.a; c.rgb *= c.a; d.rgb *= d.a;
    vec4 result = mix(mix(a,b,w.x),mix(c,d,w.x),w.y);
    result.rgb = result.a > 0.0 ? result.rgb/result.a : vec3(0.0);
    return result;
}
#if QY_DETAIL
vec3 edgeAverage(vec3 current, float originalLuma, ivec2 point, float radius, float edge) {
    ivec2 dimensions = textureSize(image,0);
    int r = max(1, int(floor(radius*float(max(dimensions.x,dimensions.y))/1400.0+.5)));
    const ivec2 directions[4] = ivec2[4](ivec2(-1,0),ivec2(1,0),ivec2(0,-1),ivec2(0,1));
    vec3 sum = current;
    float total = 1.0;
    for (int index=0;index<4;++index) {
        ivec2 at=clamp(point+r*directions[index],ivec2(0),dimensions-1);
        vec3 sampleColor=texelFetch(developedBase,ivec2(at.x,dimensions.y-1-at.y),0).rgb;
        float delta=dot(sampleColor,LUMA)-originalLuma;
        float weight=1.0/(1.0+edge*delta*delta);
        sum+=sampleColor*weight;
        total+=weight;
    }
    return sum/total;
}
vec3 changeLuma(vec3 value,float target) {
    float current=dot(value,LUMA);
    return current > .000001 ? value*(target/current) : vec3(target);
}
vec3 applyDetail(vec3 value, ivec2 point) {
    float originalLuma=dot(value,LUMA);
    if (detail.x != 0.0) {
        float small=dot(edgeAverage(value,originalLuma,point,1.1,230.0),LUMA);
        float medium=dot(edgeAverage(value,originalLuma,point,3.8,180.0),LUMA);
        float band=.55*(originalLuma-small)+.45*(small-medium);
        value=changeLuma(value,max(0.0,dot(value,LUMA)+detail.x*band*(1.0-smoothstep(.09,.34,abs(band)))));
    }
    if (detail.y != 0.0) {
        float band=originalLuma-dot(edgeAverage(value,originalLuma,point,10.0,70.0),LUMA);
        float mid=clamp(originalLuma,0.0,1.0);
        value=changeLuma(value,max(0.0,dot(value,LUMA)+detail.y*.85*4.0*mid*(1.0-mid)*band*
            (1.0-smoothstep(.12,.4,abs(band)))));
    }
    if (detail.z != 0.0) {
        vec3 neighborhood=edgeAverage(value,originalLuma,point,12.0,12.0);
        vec3 darkest=min(value,neighborhood);
        float dark=max(0.0,min(darkest.r,min(darkest.g,darkest.b)));
        float veil=detail.z*(.03+.42*dark)*(1.0-.6*smoothstep(.65,.98,originalLuma));
        value=max(vec3(0.0),(value-veil*.82)/(1.0-veil));
    }
    return value;
}
#endif
void main() {
    ivec2 point;
    vec4 source = transformedBase(point);
    #if QY_DETAIL
        bool hasDetail = any(notEqual(detail,vec3(0.0)));
        vec3 linear = hasDetail ? applyDetail(source.rgb,point) : source.rgb;
    #else
        bool hasDetail = false;
        vec3 linear = source.rgb;
    #endif
    bool adjustLevels = professionalStages.x != 0 || any(notEqual(levels, vec3(0.0))) || any(notEqual(zones, vec4(0.0)));
    bool adjustColor = professionalStages.y != 0;
    if (adjustLevels) linear = gradeLevels(linear);
    if (adjustColor) linear = gradeColor(linear);
    if (finishing.x != 0.0) linear=mix(linear,.09+.83*linear,finishing.x);
    if (finishing.y != 0.0) {
        vec2 distance=abs(2.0*(outputWindow.xy+uv*outputWindow.zw)-1.0);
        float shape=2.0+1.5*vignette.y;
        float d=pow(.5*(pow(distance.x,shape)+pow(distance.y,shape)),1.0/shape);
        float edge=smoothstep(vignette.x*.85,vignette.x*.85+vignette.z,d);
        float protect=1.0-finishing.z*smoothstep(.4,.95,dot(linear,LUMA));
        linear*=exp2(finishing.y*1.45*edge*protect);
    }
    if (hasDetail || adjustLevels || adjustColor || any(notEqual(finishing.xy,vec2(0.0)))) linear = gamut(linear);
    linear = gradeCube(linear);
    linear = mix(vec3(1.0), linear, source.a);
    vec3 encoded = mix(1.055 * pow(linear, vec3(1.0 / 2.4)) - 0.055, 12.92 * linear,
        lessThanEqual(linear, vec3(0.0031308)));
    color = vec4(encoded, 1.0);
}
"""
