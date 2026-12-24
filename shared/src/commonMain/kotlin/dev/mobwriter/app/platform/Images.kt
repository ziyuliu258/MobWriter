package dev.mobwriter.app.platform

import androidx.compose.ui.graphics.ImageBitmap

/** 解码后的图。[width]、[height] 是原图尺寸，不是缩小后 [bitmap] 的尺寸。 */
class DecodedImage(val bitmap: ImageBitmap, val width: Int, val height: Int, val mimeType: String)

/** 图片编解码。Android 用系统 Bitmap，其他端用 Skia。认不出的内容都返回 null，不抛异常。 */
interface ImageCodec {
    /** 按比例缩小到最长边不超过 [maxEdge]、像素不超过 [maxPixels]。 */
    fun decode(bytes: ByteArray, maxEdge: Int, maxPixels: Long = Long.MAX_VALUE): DecodedImage?

    /** 摆正方向、缩到 [maxEdge]，重新编码成有损 WebP。结果不带 EXIF 和定位。 */
    fun compressWebp(bytes: ByteArray, maxEdge: Int, quality: Int): ByteArray?

    /** 居中裁成正方形，缩到 [side]，编码成 JPEG。 */
    fun squareJpeg(bytes: ByteArray, side: Int, quality: Int): ByteArray?

    fun encodePng(bitmap: ImageBitmap): ByteArray?
}
