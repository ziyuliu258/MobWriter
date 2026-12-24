package dev.mobwriter.app.platform

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.createBitmap
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayOutputStream

internal object AndroidImageCodec : ImageCodec {
    private class Bounds(val width: Int, val height: Int, val mimeType: String?)

    private fun bounds(bytes: ByteArray): Bounds? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        if (options.outWidth <= 0 || options.outHeight <= 0) return null
        return Bounds(options.outWidth, options.outHeight, options.outMimeType)
    }

    private fun sampled(bytes: ByteArray, sample: Int): Bitmap? =
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?.takeIf { it.width > 0 && it.height > 0 }

    override fun decode(bytes: ByteArray, maxEdge: Int, maxPixels: Long): DecodedImage? = runCatching {
        val bounds = bounds(bytes) ?: return@runCatching null
        val mimeType = bounds.mimeType ?: return@runCatching null
        var sample = 1
        while (maxOf(bounds.width, bounds.height) / sample > maxEdge ||
            (bounds.width / sample).toLong() * (bounds.height / sample) > maxPixels
        ) sample *= 2
        val bitmap = sampled(bytes, sample) ?: return@runCatching null
        DecodedImage(bitmap.asImageBitmap(), bounds.width, bounds.height, mimeType)
    }.getOrNull()

    override fun compressWebp(bytes: ByteArray, maxEdge: Int, quality: Int): ByteArray? = runCatching {
        val bounds = bounds(bytes) ?: return@runCatching null
        var sample = 1
        while (bounds.width / sample > maxEdge || bounds.height / sample > maxEdge) sample *= 2
        val decoded = sampled(bytes, sample) ?: return@runCatching null
        val rotated = rotate(decoded, bytes)
        val longest = maxOf(rotated.width, rotated.height)
        val scale = minOf(1f, maxEdge.toFloat() / longest.toFloat())
        val scaled = if (scale < 1f) {
            Bitmap.createScaledBitmap(
                rotated,
                (rotated.width * scale).toInt().coerceAtLeast(1),
                (rotated.height * scale).toInt().coerceAtLeast(1),
                true,
            )
        } else {
            rotated
        }
        val output = ByteArrayOutputStream()
        val encoded = scaled.compress(Bitmap.CompressFormat.WEBP_LOSSY, quality, output)
        if (scaled !== rotated) scaled.recycle()
        if (rotated !== decoded) rotated.recycle()
        decoded.recycle()
        output.toByteArray().takeIf { encoded && it.isNotEmpty() }
    }.getOrNull()

    private fun rotate(bitmap: Bitmap, bytes: ByteArray): Bitmap {
        val orientation = runCatching {
            ExifInterface(bytes.inputStream()).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val degrees = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> return bitmap
        }
        val matrix = Matrix().apply { postRotate(degrees) }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    override fun squareJpeg(bytes: ByteArray, side: Int, quality: Int): ByteArray? = runCatching {
        val bounds = bounds(bytes) ?: return@runCatching null
        val sample = maxOf(1, maxOf(bounds.width, bounds.height) / side)
        val decoded = sampled(bytes, sample) ?: return@runCatching null
        val edge = minOf(decoded.width, decoded.height)
        val cropped = if (edge == decoded.width && edge == decoded.height) decoded else
            Bitmap.createBitmap(decoded, (decoded.width - edge) / 2, (decoded.height - edge) / 2, edge, edge)
        val scaled = Bitmap.createScaledBitmap(cropped, side, side, true)
        if (cropped !== decoded && cropped !== scaled) cropped.recycle()
        if (scaled !== decoded) decoded.recycle()
        val output = ByteArrayOutputStream()
        val encoded = scaled.compress(Bitmap.CompressFormat.JPEG, quality, output)
        scaled.recycle()
        output.toByteArray().takeIf { encoded }
    }.getOrNull()

    override fun encodePng(bitmap: ImageBitmap): ByteArray? = runCatching {
        val output = ByteArrayOutputStream()
        val source = bitmap.asAndroidBitmap()
        // 硬件位图不能直接压缩，先拷到内存里。
        val readable = if (source.config == Bitmap.Config.HARDWARE) {
            source.copy(Bitmap.Config.ARGB_8888, false)
        } else {
            source
        }
        val encoded = readable.compress(Bitmap.CompressFormat.PNG, 100, output)
        if (readable !== source) readable.recycle()
        output.toByteArray().takeIf { encoded }
    }.getOrNull()
}

/** 存进相册的 Pictures/MobWriter。失败时抛异常，半成品会删掉。 */
internal fun saveToGallery(context: Context, fileName: String, mimeType: String, bytes: ByteArray) {
    val resolver = context.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
        put(MediaStore.Images.Media.MIME_TYPE, mimeType)
        put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/MobWriter")
        put(MediaStore.Images.Media.IS_PENDING, 1)
    }
    val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
    try {
        checkNotNull(resolver.openOutputStream(uri)).use { it.write(bytes) }
        values.clear()
        values.put(MediaStore.Images.Media.IS_PENDING, 0)
        check(resolver.update(uri, values, null, null) == 1)
    } catch (error: Exception) {
        runCatching { resolver.delete(uri, null, null) }
        throw error
    }
}
