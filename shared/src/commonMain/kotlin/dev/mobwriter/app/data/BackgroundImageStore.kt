package dev.mobwriter.app.data

import dev.mobwriter.app.core.model.BackgroundChoice
import dev.mobwriter.app.platform.AppPlatform
import kotlin.time.Clock

/**
 * 自定义背景图存在应用自己的目录里，只记一个文件名，不进仓库，也不进账号。
 * 超大的图按比例缩小后重新编码，避免一张图撑爆内存。
 */
internal class BackgroundImageStore(private val platform: AppPlatform) {
    private val files = platform.files

    fun read(choice: BackgroundChoice): ByteArray? {
        val name = choice.imageName ?: return null
        return files.read("$DIRECTORY/$name")
    }

    /** 把选中的图存下来，返回新的背景；不是图片时返回 null，原来的背景不动。 */
    fun import(bytes: ByteArray): BackgroundChoice? {
        val encoded = platform.images.compressWebp(bytes, MAX_EDGE, QUALITY) ?: return null
        val name = "background-${Clock.System.now().toEpochMilliseconds()}.webp"
        files.write("$DIRECTORY/$name", encoded)
        files.list(DIRECTORY).filter { it != name }.forEach { files.delete("$DIRECTORY/$it") }
        return BackgroundChoice.image(name)
    }

    fun clear() {
        files.list(DIRECTORY).forEach { files.delete("$DIRECTORY/$it") }
    }

    companion object {
        const val DIRECTORY = "appearance"
        private const val MAX_EDGE = 2048
        private const val QUALITY = 80
    }
}
