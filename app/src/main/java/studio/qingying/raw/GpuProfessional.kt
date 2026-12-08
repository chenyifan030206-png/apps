package studio.qingying.raw

import android.opengl.GLES30 as GL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/** Pointwise stages mirror professional::Processor in professional.hpp. */
internal class GpuProfessional(private val program: Int) {
    private val toggles = location("professionalStages")
    private val curveSampler = location("curveTable")
    private val cubeSampler = location("cubeTable")
    private val hsl = location("hslBands[0]")
    private val wheels = location("gradeWheels[0]")
    private val mono = location("monoBands[0]")
    private val grade = location("gradeControls")
    private val point = location("pointColor")
    private val pointRange = location("pointRange")
    private val pointTarget = location("pointTarget")
    private val cubeMin = location("cubeMin")
    private val cubeMax = location("cubeMax")
    private val textures = IntArray(2).also { GL.glGenTextures(it.size, it, 0) }
    private val curveBuffer = ByteBuffer.allocateDirect(5 * 256 * Float.SIZE_BYTES)
        .order(ByteOrder.nativeOrder()).asFloatBuffer()
    private var lastCurves: Map<Int, List<CurvePoint>>? = null
    private var lastCube: CubeLut? = null
    private var curveMask = 0
    private val bands = FloatArray(24)
    private val grades = FloatArray(12)
    private val monoMix = FloatArray(8)

    init {
        GL.glActiveTexture(GL.GL_TEXTURE1)
        GL.glBindTexture(GL.GL_TEXTURE_2D, textures[0])
        configure(GL.GL_TEXTURE_2D)
        GL.glTexStorage2D(GL.GL_TEXTURE_2D, 1, GL.GL_R32F, 256, 5)
        GL.glActiveTexture(GL.GL_TEXTURE2)
        GL.glBindTexture(GL.GL_TEXTURE_3D, textures[1])
        configure(GL.GL_TEXTURE_3D)
        GL.glTexImage3D(GL.GL_TEXTURE_3D, 0, GL.GL_RGB32F, 1, 1, 1, 0, GL.GL_RGB, GL.GL_FLOAT, null)
        GL.glActiveTexture(GL.GL_TEXTURE0)
    }

    private fun location(name: String) = GL.glGetUniformLocation(program, name)

    private fun configure(target: Int) {
        GL.glTexParameteri(target, GL.GL_TEXTURE_MIN_FILTER, GL.GL_NEAREST)
        GL.glTexParameteri(target, GL.GL_TEXTURE_MAG_FILTER, GL.GL_NEAREST)
        GL.glTexParameteri(target, GL.GL_TEXTURE_WRAP_S, GL.GL_CLAMP_TO_EDGE)
        GL.glTexParameteri(target, GL.GL_TEXTURE_WRAP_T, GL.GL_CLAMP_TO_EDGE)
        if (target == GL.GL_TEXTURE_3D) GL.glTexParameteri(target, GL.GL_TEXTURE_WRAP_R, GL.GL_CLAMP_TO_EDGE)
    }

    fun update(pro: Pros) {
        if (lastCurves != pro.curves) {
            val tables = pro.copy(lut = null).renderPayload(force = true)!!
            val start = Control.entries.size + 44
            curveMask = 0
            for (channel in 0..4) {
                if ((0..255).any { abs(tables[start + channel * 256 + it] - it / 255f) > 1e-6f })
                    curveMask = curveMask or (1 shl channel)
            }
            curveBuffer.clear()
            curveBuffer.put(tables, start, 5 * 256).flip()
            GL.glActiveTexture(GL.GL_TEXTURE1)
            GL.glBindTexture(GL.GL_TEXTURE_2D, textures[0])
            GL.glTexSubImage2D(GL.GL_TEXTURE_2D, 0, 0, 0, 256, 5, GL.GL_RED, GL.GL_FLOAT, curveBuffer)
            lastCurves = pro.curves
        }
        val lut = pro.lut
        if (lut != null && lut !== lastCube) {
            val buffer = ByteBuffer.allocateDirect(lut.samples.size * Float.SIZE_BYTES)
                .order(ByteOrder.nativeOrder()).asFloatBuffer()
            lut.samples.forEach(buffer::put)
            buffer.flip()
            GL.glActiveTexture(GL.GL_TEXTURE2)
            GL.glBindTexture(GL.GL_TEXTURE_3D, textures[1])
            GL.glTexImage3D(GL.GL_TEXTURE_3D, 0, GL.GL_RGB32F, lut.size, lut.size, lut.size,
                0, GL.GL_RGB, GL.GL_FLOAT, buffer)
            lastCube = lut
        }
        val colorActive = pro[Control.Saturation] != 0f || pro[Control.Vibrance] != 0f ||
            pro[Control.Mono] != 0f || pro.hsl.isNotEmpty() || pro.mono.isNotEmpty() ||
            pro.wheels.any { it.key % 3 != 0 && it.value != 0f } ||
            pro[Control.PointSat] != 0f || pro[Control.PointShift] != 0f || pro[Control.PointLight] != 0f
        GL.glUniform4i(toggles, curveMask, if (colorActive) 1 else 0, if (pro[Control.Mono] != 0f) 1 else 0,
            lut?.size ?: 0)
        GL.glUniform1i(curveSampler, 1)
        GL.glUniform1i(cubeSampler, 2)
        if (colorActive) {
            for (index in bands.indices) bands[index] = pro.hsl[index] ?: 0f
            for (index in grades.indices) grades[index] = pro.wheels[index] ?: 0f
            for (index in monoMix.indices) monoMix[index] = pro.mono[index] ?: 0f
            GL.glUniform3fv(hsl, 8, bands, 0)
            GL.glUniform3fv(wheels, 4, grades, 0)
            GL.glUniform1fv(mono, 8, monoMix, 0)
            GL.glUniform4f(grade, pro[Control.GradeBlend], pro[Control.GradeBalance],
                pro[Control.SkinProtection], pro[Control.HighlightProtection])
            GL.glUniform3f(point, pro[Control.PointShift], pro[Control.PointSat], pro[Control.PointLight])
            GL.glUniform3f(pointRange, pro[Control.PointHue], pro[Control.PointWidth], pro[Control.PointSoft])
            GL.glUniform3f(pointTarget, pro[Control.PointChroma], pro[Control.PointLuma], pro[Control.PointExclude])
        }
        if (lut != null) {
            GL.glUniform4f(cubeMin, lut.domainMin[0], lut.domainMin[1], lut.domainMin[2], pro.lutAmount)
            GL.glUniform3f(cubeMax, lut.domainMax[0], lut.domainMax[1], lut.domainMax[2])
        }
        GL.glActiveTexture(GL.GL_TEXTURE0)
    }
}

internal const val professionalUniforms = """
uniform highp sampler2D curveTable;
uniform highp sampler3D cubeTable;
uniform ivec4 professionalStages;
uniform vec3 hslBands[8], gradeWheels[4];
uniform float monoBands[8];
uniform vec4 gradeControls, cubeMin;
uniform vec3 pointColor, pointRange, pointTarget, cubeMax;

float curveLookup(int channel, float value) {
    if ((professionalStages.x & (1 << channel)) == 0) return value;
    float at = clamp(value, 0.0, 1.0) * 255.0;
    int i = min(254, int(at));
    return mix(texelFetch(curveTable, ivec2(i, channel), 0).r,
               texelFetch(curveTable, ivec2(i+1, channel), 0).r, at-float(i));
}
vec3 gammaEncode(vec3 linear) {
    return mix(1.055 * pow(linear, vec3(1.0/2.4)) - .055, 12.92 * linear,
        lessThanEqual(linear, vec3(.0031308)));
}
vec3 gradeCube(vec3 linear) {
    int n = professionalStages.w;
    vec3 span = cubeMax - cubeMin.xyz;
    if (n < 2 || cubeMin.w == 0.0 || any(lessThanEqual(span, vec3(0.0)))) return linear;
    vec3 p = clamp((gammaEncode(linear) - cubeMin.xyz) / span, 0.0, 1.0) * float(n-1);
    ivec3 i = min(ivec3(n-2), ivec3(p));
    vec3 f = p - vec3(i);
    vec3 result = vec3(0.0);
    for (int z=0; z<2; ++z) for (int y=0; y<2; ++y) for (int x=0; x<2; ++x) {
        float w = (x == 0 ? 1.0-f.x : f.x) * (y == 0 ? 1.0-f.y : f.y) * (z == 0 ? 1.0-f.z : f.z);
        result += texelFetch(cubeTable, i+ivec3(x,y,z), 0).rgb * w;
    }
    result = clamp(result, 0.0, 1.0);
    result = mix(pow((result + .055) / 1.055, vec3(2.4)), result / 12.92,
        lessThanEqual(result, vec3(.04045)));
    return mix(linear, result, cubeMin.w);
}
"""
