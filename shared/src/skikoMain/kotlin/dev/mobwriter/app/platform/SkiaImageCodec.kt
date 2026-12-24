package dev.mobwriter.app.platform

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import kotlin.math.sqrt
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Codec
import org.jetbrains.skia.Data
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.EncodedOrigin
import org.jetbrains.skia.Image
import org.jetbrains.skia.Matrix33
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Surface

/**
 * 桌面、iOS 和 Web 的图片编解码。方向按 [Codec.encodedOrigin] 自己摆正；
 * 重新编码是把像素画到新画布上，EXIF 和定位不会带过去。
 */
internal object SkiaImageCodec : ImageCodec {
    private class Source(val image: Image, val width: Int, val height: Int, val origin: EncodedOrigin, val mimeType: String)

    private val swapped = setOf(
        EncodedOrigin.LEFT_TOP,
        EncodedOrigin.RIGHT_TOP,
        EncodedOrigin.RIGHT_BOTTOM,
        EncodedOrigin.LEFT_BOTTOM,
    )

    private fun open(bytes: ByteArray): Source? = runCatching {
        val codec = Codec.makeFromData(Data.makeFromBytes(bytes))
        val pixels: Bitmap = codec.readPixels()
        val image = Image.makeFromBitmap(pixels)
        val origin = codec.encodedOrigin
        val turned = origin in swapped
        Source(
            image,
            if (turned) pixels.height else pixels.width,
            if (turned) pixels.width else pixels.height,
            origin,
            mimeTypeOf(codec.encodedImageFormat),
        )
    }.getOrNull()?.takeIf { it.width > 0 && it.height > 0 }

    private fun mimeTypeOf(format: EncodedImageFormat): String = when (format) {
        EncodedImageFormat.JPEG -> "image/jpeg"
        EncodedImageFormat.PNG -> "image/png"
        EncodedImageFormat.WEBP -> "image/webp"
        EncodedImageFormat.GIF -> "image/gif"
        EncodedImageFormat.BMP -> "image/bmp"
        EncodedImageFormat.ICO -> "image/x-icon"
        EncodedImageFormat.HEIF -> "image/heif"
        else -> "image/*"
    }

    /** 把未旋转的像素按 [source] 的方向画进 [width]×[height] 的新画布。[crop] 是摆正后要取的区域。 */
    private fun render(source: Source, width: Int, height: Int, crop: Rect = Rect.makeWH(source.width.toFloat(), source.height.toFloat())): Image {
        val surface = Surface.makeRasterN32Premul(width, height)
        val canvas = surface.canvas
        canvas.scale(width / crop.width, height / crop.height)
        canvas.translate(-crop.left, -crop.top)
        canvas.concat(orientation(source.origin, source.width.toFloat(), source.height.toFloat()))
        val raw = source.image
        canvas.drawImageRect(
            raw,
            Rect.makeWH(raw.width.toFloat(), raw.height.toFloat()),
            Rect.makeWH(raw.width.toFloat(), raw.height.toFloat()),
            SamplingMode.MITCHELL,
            null,
            true,
        )
        return surface.makeImageSnapshot()
    }

    /** 未旋转像素到摆正后坐标的变换。[width]、[height] 是摆正后的尺寸。 */
    private fun orientation(origin: EncodedOrigin, width: Float, height: Float): Matrix33 = when (origin) {
        EncodedOrigin.TOP_RIGHT -> Matrix33(-1f, 0f, width, 0f, 1f, 0f, 0f, 0f, 1f)
        EncodedOrigin.BOTTOM_RIGHT -> Matrix33(-1f, 0f, width, 0f, -1f, height, 0f, 0f, 1f)
        EncodedOrigin.BOTTOM_LEFT -> Matrix33(1f, 0f, 0f, 0f, -1f, height, 0f, 0f, 1f)
        EncodedOrigin.LEFT_TOP -> Matrix33(0f, 1f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)
        EncodedOrigin.RIGHT_TOP -> Matrix33(0f, -1f, width, 1f, 0f, 0f, 0f, 0f, 1f)
        EncodedOrigin.RIGHT_BOTTOM -> Matrix33(0f, -1f, width, -1f, 0f, height, 0f, 0f, 1f)
        EncodedOrigin.LEFT_BOTTOM -> Matrix33(0f, 1f, 0f, -1f, 0f, height, 0f, 0f, 1f)
        else -> Matrix33(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
    }

    private fun fitted(width: Int, height: Int, maxEdge: Int, maxPixels: Long): Pair<Int, Int> {
        var scale = minOf(1.0, maxEdge.toDouble() / maxOf(width, height))
        val pixels = width.toLong() * height
        if (pixels > maxPixels) scale = minOf(scale, sqrt(maxPixels.toDouble() / pixels))
        return (width * scale).toInt().coerceAtLeast(1) to (height * scale).toInt().coerceAtLeast(1)
    }

    override fun decode(bytes: ByteArray, maxEdge: Int, maxPixels: Long): DecodedImage? = runCatching {
        val source = open(bytes) ?: return@runCatching null
        val (width, height) = fitted(source.width, source.height, maxEdge, maxPixels)
        DecodedImage(render(source, width, height).toComposeImageBitmap(), source.width, source.height, source.mimeType)
    }.getOrNull()

    override fun compressWebp(bytes: ByteArray, maxEdge: Int, quality: Int): ByteArray? = runCatching {
        val source = open(bytes) ?: return@runCatching null
        val (width, height) = fitted(source.width, source.height, maxEdge, Long.MAX_VALUE)
        render(source, width, height).encodeToData(EncodedImageFormat.WEBP, quality)?.bytes
    }.getOrNull()

    override fun squareJpeg(bytes: ByteArray, side: Int, quality: Int): ByteArray? = runCatching {
        val source = open(bytes) ?: return@runCatching null
        val edge = minOf(source.width, source.height).toFloat()
        val crop = Rect.makeXYWH((source.width - edge) / 2f, (source.height - edge) / 2f, edge, edge)
        render(source, side, side, crop).encodeToData(EncodedImageFormat.JPEG, quality)?.bytes
    }.getOrNull()

    override fun encodePng(bitmap: ImageBitmap): ByteArray? = runCatching {
        Image.makeFromBitmap(bitmap.asSkiaBitmap()).encodeToData(EncodedImageFormat.PNG)?.bytes
    }.getOrNull()
}
