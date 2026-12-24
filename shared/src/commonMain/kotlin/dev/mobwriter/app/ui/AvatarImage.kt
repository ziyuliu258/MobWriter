package dev.mobwriter.app.ui

import androidx.compose.ui.graphics.ImageBitmap
import dev.mobwriter.app.platform.ImageCodec
import kotlin.io.encoding.Base64

/** 头像显示和上传时的边长。 */
private const val AvatarSide = 256

internal fun decodeAvatar(images: ImageCodec, bytes: ByteArray): ImageBitmap? {
    if (bytes.isEmpty()) return null
    // 最长边压到 512 以下就够清楚，不必整张解码。
    return images.decode(bytes, maxEdge = AvatarSide * 2 - 1)?.bitmap
}

/** 解析服务端存的 data URI（`data:image/...;base64,...`）头像；空串或损坏时返回 null。 */
internal fun decodeAvatarDataUri(images: ImageCodec, uri: String?): ImageBitmap? {
    if (uri.isNullOrBlank()) return null
    val comma = uri.indexOf(',')
    if (comma < 0 || !uri.startsWith("data:image/")) return null
    val bytes = runCatching {
        Base64.Mime.decode(uri.substring(comma + 1))
    }.getOrNull() ?: return null
    return decodeAvatar(images, bytes)
}

/**
 * 把选中的图片压成 256px 方形 JPEG 的 data URI，控制在服务端 256 KiB 限制内；
 * 解码失败返回 null。
 */
internal fun encodeAvatarDataUri(images: ImageCodec, bytes: ByteArray): String? {
    if (bytes.isEmpty()) return null
    val jpeg = images.squareJpeg(bytes, AvatarSide, quality = 82) ?: return null
    return "data:image/jpeg;base64,${Base64.encode(jpeg)}"
}
