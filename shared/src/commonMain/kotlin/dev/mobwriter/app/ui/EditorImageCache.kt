package dev.mobwriter.app.ui

import dev.mobwriter.app.core.IoDispatcher
import dev.mobwriter.app.core.blog.BlogService
import dev.mobwriter.app.core.blog.HexoPaths
import dev.mobwriter.app.core.model.Block
import dev.mobwriter.app.core.newId
import dev.mobwriter.app.platform.AppPlatform
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class EditorImageSource(val path: String, val local: Boolean)

internal data class ViewerDetail(val original: ByteArray, val decoded: DecodedEditorImage)

private val imageWorker = IoDispatcher.limitedParallelism(2)

/** 缓存表会被解码线程和界面线程同时碰到。公共 Kotlin 没有 `synchronized`，各端自己给。 */
internal interface CacheGuard {
    fun <T> run(block: () -> T): T
}

internal expect fun newCacheGuard(): CacheGuard

/** 按字节数算容量的最近最少使用表。不带锁，调用方自己守着。 */
internal class SizedLru<K, V>(
    private val budget: Int,
    private val sizeOf: (V) -> Int,
    private val removed: (V) -> Unit = {},
) {
    private val entries = LinkedHashMap<K, V>()
    private var total = 0L

    fun get(key: K): V? {
        val value = entries.remove(key) ?: return null
        entries[key] = value
        return value
    }

    fun put(key: K, value: V) {
        remove(key)
        entries[key] = value
        total += sizeOf(value)
        while (total > budget && entries.isNotEmpty()) remove(entries.keys.first())
    }

    fun remove(key: K) {
        val old = entries.remove(key) ?: return
        total -= sizeOf(old)
        removed(old)
    }

    fun evictAll() {
        while (entries.isNotEmpty()) remove(entries.keys.first())
    }
}

/** One article session. Keep decoded previews hot and retain original downloads on disk for revisits. */
internal class EditorImageCache(
    private val platform: AppPlatform,
    private val blog: BlogService,
    previewBudget: Int = 32 * 1024 * 1024,
    private val diskBudget: Int = 96 * 1024 * 1024,
) {
    private data class Download(val path: String, val bytes: Int)

    private val locks = Array(32) { Mutex() }
    private val guard = newCacheGuard()
    private val previews = SizedLru<EditorImageSource, DecodedEditorImage>(
        previewBudget,
        sizeOf = { it.bitmap.width * it.bitmap.height * 4 },
    )
    private val downloads = SizedLru<EditorImageSource, Download>(
        diskBudget,
        sizeOf = { it.bytes },
        removed = { platform.cache.delete(it.path) },
    )
    private var closed = false

    fun source(image: Block.Image, postPath: String?): EditorImageSource? {
        val pending = image.pendingFile?.takeIf { it.isNotBlank() }
        if (pending != null) return EditorImageSource(pending, local = true)
        if (image.src.startsWith("https://") || image.src.startsWith("http://")) return EditorImageSource(image.src, local = false)
        return postPath?.let { HexoPaths.repoPathForImage(blog.settings.postsPath, it, image.src) }
            ?.let { EditorImageSource(it, local = false) }
    }

    fun preview(source: EditorImageSource?): DecodedEditorImage? = source?.let { guard.run { previews.get(it) } }

    suspend fun loadPreview(source: EditorImageSource): DecodedEditorImage? = load(source) {
        preview(source) ?: loadDecoded(source, 1600)?.decoded?.also { decoded ->
            guard.run { if (!closed) previews.put(source, decoded) }
        }
    }

    suspend fun loadViewer(source: EditorImageSource): ViewerDetail? = load(source) {
        loadDecoded(source, 4096)
    }

    fun close() = guard.run {
        closed = true
        previews.evictAll()
        downloads.evictAll()
    }

    private suspend fun <T> load(source: EditorImageSource, action: suspend () -> T): T = withContext(imageWorker) {
        // A second card or the viewer for the same image reuses an in-flight download.
        locks[(source.hashCode() and Int.MAX_VALUE) % locks.size].withLock { action() }
    }

    private suspend fun loadDecoded(source: EditorImageSource, maxSide: Int): ViewerDetail? {
        if (source.local) {
            val bytes = runCatching { platform.files.read(source.path) }.getOrNull() ?: return null
            return detail(bytes, maxSide)
        }

        val cached = guard.run {
            if (closed) return@run null
            downloads.get(source)?.let { download ->
                platform.cache.read(download.path) ?: run {
                    downloads.remove(source)
                    null
                }
            }
        }
        if (cached != null) return detail(cached, maxSide)
        if (guard.run { closed }) return null

        val bytes = runCatching { blog.loadImage(source.path) }.getOrNull() ?: return null
        val detail = detail(bytes, maxSide) ?: return null
        if (bytes.size <= diskBudget) storeDownload(source, bytes)
        return detail
    }

    private fun detail(bytes: ByteArray, maxSide: Int): ViewerDetail? =
        decodeImage(platform.images, bytes, maxSide)?.let { ViewerDetail(bytes, it) }

    private fun storeDownload(source: EditorImageSource, bytes: ByteArray) {
        val path = "editor-image-${newId()}.cache"
        val written = runCatching { platform.cache.write(path, bytes) }.isSuccess
        guard.run {
            if (written && !closed) downloads.put(source, Download(path, bytes.size))
            else platform.cache.delete(path)
        }
    }
}
