package dev.mobwriter.app.data

import dev.mobwriter.app.platform.AppPlatform

/** 按账号缓存已经加载成功的头像，切换时不会拿另一个博客的图来顶上。 */
internal class AvatarCache(platform: AppPlatform) {
    private val files = platform.cache

    fun read(accountId: String): ByteArray? {
        val path = pathFor(accountId) ?: return null
        return runCatching { files.read(path) }.getOrNull()?.takeIf { it.isNotEmpty() }
    }

    fun write(accountId: String, bytes: ByteArray) {
        if (bytes.isEmpty()) return
        val path = pathFor(accountId) ?: return
        runCatching { files.write(path, bytes) }
    }

    fun delete(accountId: String) {
        val path = pathFor(accountId) ?: return
        runCatching { files.delete(path) }
    }

    private fun pathFor(accountId: String): String? {
        val cleaned = accountId.trim()
        if (cleaned.isEmpty() || cleaned.contains('/') || cleaned.contains('\\') || cleaned.contains("..")) return null
        return "avatars/$cleaned"
    }
}
