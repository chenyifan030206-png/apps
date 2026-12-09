package studio.qingying.raw

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import androidx.exifinterface.media.ExifInterface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import org.json.JSONObject
import java.io.File
import java.util.Locale
import kotlin.math.*

internal enum class WatermarkTemplate(val title: String, val background: Int, val ink: Int,
                                      val framed: Boolean, val overlay: Boolean) {
    SonyWhite("Sony 极简白", Color.WHITE, 0xff282828.toInt(), false, false),
    SonyDark("Sony 深色", 0xff222222.toInt(), 0xfff6f6f6.toInt(), false, false),
    SonySignature("Sony 拍摄签名", Color.TRANSPARENT, Color.WHITE, false, true),
    LeicaWhite("徕卡风格白框", Color.WHITE, 0xff222222.toInt(), true, false),
    LeicaBlack("徕卡风格黑框", 0xff191919.toInt(), 0xfff0e8d8.toInt(), true, false),
    Gallery("清影 Gallery", 0xfffbf9f4.toInt(), 0xff262421.toInt(), true, false)
}

internal data class ShotMetadata(
    val make: String = "", val model: String = "", val lens: String = "",
    val focal: String = "", val aperture: String = "", val shutter: String = "",
    val iso: String = "", val date: String = ""
) {
    val camera: String get() = when {
        model.uppercase(Locale.ROOT).removePrefix("SONY ").trim() == "ILCE-7CM2" -> "Sony α7C II"
        model.isBlank() -> make
        make.isBlank() || model.startsWith(make, ignoreCase = true) -> model
        else -> "$make $model"
    }
    val settings: String get() = listOf(focal, aperture, shutter, iso).filter(String::isNotBlank).joinToString("  ·  ")

    companion object {
        fun read(file: File): ShotMetadata = runCatching {
            val exif = ExifInterface(file.absolutePath)
            fun attr(key: String) = exif.getAttribute(key)?.trim().orEmpty()
            fun number(key: String): Double? {
                val text = attr(key)
                val parts = text.split('/')
                val value = if (parts.size == 2) {
                    val a = parts[0].toDoubleOrNull()
                    val b = parts[1].toDoubleOrNull()
                    if (a != null && b != null && b != 0.0) a / b else null
                } else text.toDoubleOrNull()
                return value?.takeIf { it.isFinite() && it > 0 }
            }
            fun display(value: Double) = String.format(Locale.ROOT, "%.2f", value).trimEnd('0').trimEnd('.')
            val iso = number(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY)
            val shutter = number(ExifInterface.TAG_EXPOSURE_TIME)?.let {
                if (it >= 1.0) "${display(it)} s" else {
                    val denominator = (1.0 / it).roundToInt().coerceAtLeast(1)
                    if (abs(it * denominator - 1.0) < .03) "1/$denominator s" else "${display(it)} s"
                }
            }.orEmpty()
            ShotMetadata(attr(ExifInterface.TAG_MAKE), attr(ExifInterface.TAG_MODEL), attr(ExifInterface.TAG_LENS_MODEL),
                number(ExifInterface.TAG_FOCAL_LENGTH)?.let { "${display(it)} mm" }.orEmpty(),
                number(ExifInterface.TAG_F_NUMBER)?.let { "f/${display(it)}" }.orEmpty(), shutter,
                iso?.let { "ISO ${it.roundToInt()}" }.orEmpty(), attr(ExifInterface.TAG_DATETIME_ORIGINAL))
        }.getOrDefault(ShotMetadata())
    }
}

internal data class WatermarkSpec(
    val enabled: Boolean = false,
    val template: WatermarkTemplate = WatermarkTemplate.SonyWhite,
    val signature: String = "",
    val cameraOverride: String = "",
    val settingsOverride: String = "",
    val fields: Int = 7,
    val anchor: Int = 8,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
    val opacity: Float = 1f,
    val size: Float = 1f,
    val border: Float = 1f,
    val rotation: Float = 0f,
    val logo: String = "",
    val logoScale: Float = 1f,
    val accent: Boolean = true,
    val keepExif: Boolean = false
) {
    fun encode(): String = JSONObject().put("version",2).put("template",template.name).put("signature",signature)
        .put("enabled",enabled).put("cameraOverride",cameraOverride).put("settingsOverride",settingsOverride)
        .put("fields",fields).put("anchor",anchor).put("offsetX",offsetX.toDouble()).put("offsetY",offsetY.toDouble())
        .put("opacity",opacity.toDouble()).put("size",size.toDouble()).put("border",border.toDouble())
        .put("rotation",rotation.toDouble()).put("logo",logo).put("logoScale",logoScale.toDouble())
        .put("accent",accent).put("keepExif",keepExif).toString()

    companion object {
        fun read(value: String?): WatermarkSpec = runCatching {
            val o = JSONObject(value ?: "{}")
            fun num(key: String, fallback: Float, limits: ClosedFloatingPointRange<Float>): Float {
                val n = o.optDouble(key, fallback.toDouble()).toFloat()
                return if (n.isFinite()) n.coerceIn(limits) else fallback
            }
            WatermarkSpec(enabled = o.optBoolean("enabled", false),
                cameraOverride = o.optString("cameraOverride").take(120),
                settingsOverride = o.optString("settingsOverride").take(160),
                template = WatermarkTemplate.valueOf(o.optString("template", WatermarkTemplate.SonyWhite.name)),
                signature = o.optString("signature").take(240), fields = o.optInt("fields",7) and 15,
                anchor = o.optInt("anchor",8).coerceIn(0,8), offsetX = num("offsetX",0f,-1f..1f),
                offsetY = num("offsetY",0f,-1f..1f), opacity = num("opacity",1f,0f..1f),
                size = num("size",1f,.6f..1.8f), border = num("border",1f,0f..2f),
                rotation = num("rotation",0f,-45f..45f), logo = o.optString("logo"),
                logoScale = num("logoScale",1f,.5f..2f), accent = o.optBoolean("accent",true),
                keepExif = o.optBoolean("keepExif",false))
        }.getOrDefault(WatermarkSpec())
    }
}

internal class WatermarkLayer(val stamp: Bitmap, val border: Float, val footer: Float, val background: Int,
                              val left: Float, val top: Float, val width: Float, val height: Float) {
    fun packet() = floatArrayOf(border,footer,Color.red(background)/255f,Color.green(background)/255f,
        Color.blue(background)/255f,left,top,width,height)

    fun composite(source: Bitmap): Bitmap {
        val short = min(source.width, source.height)
        val borderPx = (border * short).roundToInt()
        val footerPx = (footer * short).roundToInt()
        val out = Bitmap.createBitmap(source.width + 2*borderPx, source.height + 2*borderPx + footerPx, Bitmap.Config.ARGB_8888)
        val stampBounds = RectF(left * out.width, top * out.height,
            (left + width) * out.width, (top + height) * out.height)
        Canvas(out).apply {
            if (borderPx > 0 || footerPx > 0) drawColor(background)
            val brush = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            drawBitmap(source, borderPx.toFloat(), borderPx.toFloat(), brush)
            drawBitmap(stamp, null, stampBounds, brush)
        }
        return out
    }
}

/** Coordinates are solved at the same canonical short edge for both preview and export. */
internal object WatermarkLayout {
    private const val edge = 1000f

    fun build(spec: WatermarkSpec, metadata: ShotMetadata, width: Int, height: Int,
              logo: Bitmap?, export: Boolean = false): WatermarkLayer {
        val short = min(width, height).coerceAtLeast(1)
        val w = width * edge / short
        val h = height * edge / short
        val template = spec.template
        val border = if (template.framed) 35f * spec.border else 0f
        val camera = if (spec.fields and 1 != 0) spec.cameraOverride.ifBlank { metadata.camera } else ""
        val settings = if (spec.fields and 4 != 0) spec.settingsOverride.ifBlank { metadata.settings } else ""
        val lens = if (spec.fields and 2 != 0) metadata.lens else ""
        val date = if (spec.fields and 8 != 0) metadata.date else ""
        val brandStyle = template == WatermarkTemplate.SonyWhite || template == WatermarkTemplate.SonyDark
        val title = listOf(if (template.framed) spec.signature else "",camera).filter(String::isNotBlank).joinToString("  ·  ")
        val detail = listOf(settings, date).filter(String::isNotBlank).joinToString("  ·  ")
        val subheading = listOf(lens, if (template.framed) "" else spec.signature).filter(String::isNotBlank).joinToString("  ·  ")
        val fontSize = (if (brandStyle) 29f else 25f) * spec.size
        val padding = if (brandStyle || template.overlay) 35f else 25f
        val inkAlpha = spec.opacity
        fun paint(size: Float, bold: Boolean): TextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = template.ink
            alpha = (inkAlpha * 255).roundToInt()
            textSize = size
            typeface = Typeface.create("sans-serif", if (bold) Typeface.BOLD else Typeface.NORMAL)
            if (template.overlay) setShadowLayer(3.5f, 1f, 1f, Color.argb((173 * inkAlpha).roundToInt(), 0, 0, 0))
        }
        val headingPaint = paint(fontSize, true)
        val infoPaint = paint(fontSize * .74f, false)
        fun label(text: String, p: TextPaint, maxWidth: Float, align: Layout.Alignment, lines: Int = 1): StaticLayout? {
            if (text.isBlank()) return null
            val available = maxWidth.toInt().coerceAtLeast(1)
            return StaticLayout.Builder.obtain(text, 0, text.length, p, available)
                .setAlignment(align).setIncludePad(false).setMaxLines(lines)
                .setEllipsize(TextUtils.TruncateAt.END).build()
        }
        val outerW = w + 2 * border
        val logoW = if (logo != null) (fontSize * 1.35f * spec.logoScale * logo.width / logo.height).coerceAtMost(w * .19f) else 0f
        val logoH = if (logo != null) logoW * logo.height / logo.width else 0f
        val logoSpace = if (logoW > 0) logoW + padding / 2 else 0f
        val centered = template.framed && !brandStyle
        val align = if (centered) Layout.Alignment.ALIGN_CENTER else Layout.Alignment.ALIGN_NORMAL
        val maxOverlayW = (w - 2 * padding).coerceAtLeast(1f)
        val overlayWidth = maxOf(headingPaint.measureText(title), infoPaint.measureText(detail),
            infoPaint.measureText(subheading), 1f) + 2 * padding + logoSpace
        val widthFit = if (template.overlay) min(maxOverlayW, overlayWidth) else outerW
        val usable = (widthFit - 2 * padding - logoSpace).coerceAtLeast(1f)
        val titleWidth = if (brandStyle) usable * .50f else usable
        val titleLine = label(title, headingPaint, titleWidth, align, 2)
        val metaLine = label(detail, infoPaint, if (brandStyle) usable * .50f else usable,
            if (brandStyle) Layout.Alignment.ALIGN_OPPOSITE else align, 2)
        val subLine = label(subheading, infoPaint, titleWidth, align, 2)
        val first = (titleLine?.height ?: 0) + (subLine?.height ?: 0)
        val second = metaLine?.height ?: 0
        val block = if (brandStyle) maxOf(first, second) else first + second
        val contentH = maxOf(block.toFloat(), logoH)
        val footer = if (template.overlay) 0f else maxOf(if (template.framed) 105f else 95f, contentH + if (template.framed) 2 * border else 32f)
        val stampH = if (template.overlay) max(1f, contentH + 2 * padding) else footer
        val angle = if (template.overlay) spec.rotation else 0f
        val radians = angle * PI / 180
        val rotatedW = (abs(cos(radians))*widthFit + abs(sin(radians))*stampH).toFloat()
        val rotatedH = (abs(sin(radians))*widthFit + abs(cos(radians))*stampH).toFloat()
        val fit = if (template.overlay) minOf(1f, maxOverlayW/rotatedW,
            (h-2*padding).coerceAtLeast(1f)/rotatedH) else 1f
        val drawW = rotatedW * fit
        val drawH = rotatedH * fit
        val raster = if (export) min(3f, 6300f / max(drawW, drawH)) else min(1f, 1800f / max(drawW, drawH))
        val stamp = Bitmap.createBitmap(ceil(drawW*raster).toInt().coerceAtLeast(1),
            ceil(drawH*raster).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(stamp)
        canvas.scale(stamp.width / rotatedW, stamp.height / rotatedH)
        canvas.translate(rotatedW*.5f, rotatedH*.5f)
        canvas.rotate(angle)
        canvas.translate(-widthFit*.5f, -stampH*.5f)
        val brush = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val y = (stampH - contentH) * .5f
        if (logo != null && logoW > 0) {
            val visibleH = logoW * logo.height / logo.width
            brush.alpha = (inkAlpha * 255).roundToInt()
            canvas.drawBitmap(logo, Rect(0,0,logo.width,logo.height),
                RectF(padding, y, padding + logoW, y + visibleH), brush)
        }
        if (spec.accent && !template.overlay) {
            brush.color = if (brandStyle) 0xffd77538.toInt() else 0xffb92d2c.toInt()
            brush.alpha = (inkAlpha * 255).roundToInt()
            if (brandStyle) canvas.drawRect(padding, 8f, minOf(widthFit-padding,padding+65f), 10f, brush)
            else canvas.drawCircle(padding+2f, stampH*.5f, 4f, brush)
        }
        fun draw(text: StaticLayout?, x: Float, y0: Float) {
            if (text == null) return
            canvas.save(); canvas.translate(x,y0); text.draw(canvas); canvas.restore()
        }
        val textX = padding + logoSpace
        draw(titleLine,textX,y)
        draw(subLine,textX,y + (titleLine?.height ?: 0))
        draw(metaLine, if (brandStyle) textX + titleWidth else textX, if (brandStyle) y + (contentH-second)*.5f else y+first)

        val outerH = h + 2 * border + footer
        val posX: Float
        val posY: Float
        if (template.overlay) {
            val availableX = (w - drawW).coerceAtLeast(0f)
            val availableY = (h - drawH).coerceAtLeast(0f)
            val minX = min(padding, availableX * .5f)
            val minY = min(padding, availableY * .5f)
            posX = (minX + (availableX-2*minX)*(spec.anchor%3)*.5f + spec.offsetX*w).coerceIn(minX,availableX-minX)
            posY = (minY + (availableY-2*minY)*(spec.anchor/3)*.5f + spec.offsetY*h).coerceIn(minY,availableY-minY)
        } else {
            posX = 0f
            posY = h + 2 * border
        }
        return WatermarkLayer(stamp, border / edge, footer / edge, template.background,
            posX / outerW, posY / outerH, drawW / outerW, drawH / outerH)
    }
}


internal fun copyOutputExif(input: File, output: File, dimensions: IntArray) =
    copyOutputExif(input, ExifInterface(output.absolutePath), dimensions)

internal fun copyOutputExif(input: File, output: ExifInterface, dimensions: IntArray) {
    val source = runCatching { ExifInterface(input.absolutePath) }.getOrNull() ?: return
    val tags = listOf(ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL, ExifInterface.TAG_LENS_MODEL,
        ExifInterface.TAG_FOCAL_LENGTH, ExifInterface.TAG_F_NUMBER, ExifInterface.TAG_EXPOSURE_TIME,
        ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_DATETIME_DIGITIZED,
        "ExposureBiasValue", "ExposureProgram", "MeteringMode", "Flash", "WhiteBalance", "Artist", "Copyright")
    output.apply {
        for (tag in tags) source.getAttribute(tag)?.let { setAttribute(tag, it) }
        setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
        setAttribute(ExifInterface.TAG_IMAGE_WIDTH, dimensions[0].toString())
        setAttribute(ExifInterface.TAG_IMAGE_LENGTH, dimensions[1].toString())
        setAttribute("PixelXDimension", dimensions[0].toString())
        setAttribute("PixelYDimension", dimensions[1].toString())
        saveAttributes()
    }
}

internal fun readLogo(path: String): Bitmap? =
    path.takeIf(String::isNotBlank)?.let { android.graphics.BitmapFactory.decodeFile(it) }


/** Called by the encoder after it knows the cropped full-resolution dimensions. */
internal class ExportWatermark(
    private val spec: WatermarkSpec,
    private val metadata: ShotMetadata,
    private val logo: Bitmap?
) : AutoCloseable {
    private var layout: WatermarkLayer? = null

    fun build(width: Int, height: Int): Bitmap {
        val result = WatermarkLayout.build(spec, metadata, width, height, logo, export = true)
        layout = result
        return result.stamp
    }

    fun packet(): FloatArray = checkNotNull(layout).packet()

    override fun close() {
        layout?.stamp?.recycle()
        layout = null
    }
}
