package dev.mobwriter.app.platform

import kotlin.io.encoding.Base64

internal actual fun newLock(): Lock = object : Lock {
    override fun <T> withLock(block: () -> T): T = block()
}

/** 整个库在内存里的那一份。改动立刻生效，落盘在后台排队。 */
internal class WebStore(private val failed: () -> Unit) {
    private val entries = HashMap<String, ByteArray>()
    val broken = HashSet<String>()

    /** IndexedDB 打开了才往里写。 */
    var persistent = false

    fun loaded(name: String, data: String) {
        val bytes = runCatching { Base64.decode(data) }.getOrNull()
        if (bytes != null) entries[name] = bytes else broken.add(name)
    }

    fun get(name: String): ByteArray? = entries[name]

    fun names(prefix: String): List<String> = entries.keys.filter { it.startsWith(prefix) }

    fun put(name: String, bytes: ByteArray, secret: Boolean = false) {
        entries[name] = bytes
        if (persistent) jsPut(name, Base64.encode(bytes), secret) { failed() }
    }

    fun remove(name: String) {
        if (entries.remove(name) != null && persistent) jsRemove(name) { failed() }
    }
}

internal class WebBlobStore(
    private val store: WebStore,
    private val name: String,
    private val secret: Boolean = false,
) : BlobStore {
    override fun load(): ByteArray? {
        check(name !in store.broken) { "无法打开加密的账号存储，请重试。" }
        return store.get(name)
    }

    override fun save(bytes: ByteArray) = store.put(name, bytes, secret)
}

/** 文件就是一张「路径 → 内容」的表。[persisted] 为 false 时只放内存（缓存区）。 */
internal class WebFileArea(private val store: WebStore, private val persisted: Boolean) : FileArea {
    private val memory = HashMap<String, ByteArray>()

    private fun key(path: String): String? = safeRelativePath(path)

    private fun paths(): List<String> =
        if (persisted) store.names("f:").map { it.removePrefix("f:") } else memory.keys.toList()

    override fun read(path: String): ByteArray? {
        val key = key(path) ?: return null
        return if (persisted) store.get("f:$key") else memory[key]
    }

    override fun write(path: String, bytes: ByteArray) {
        val key = key(path)
        check(!key.isNullOrEmpty()) { "路径超出应用目录" }
        if (persisted) store.put("f:$key", bytes.copyOf()) else memory[key] = bytes.copyOf()
    }

    override fun exists(path: String): Boolean {
        val key = key(path) ?: return false
        return paths().any { it == key || it.startsWith("$key/") }
    }

    override fun delete(path: String) {
        val key = key(path) ?: return
        if (persisted) store.remove("f:$key") else memory.remove(key)
    }

    override fun list(directory: String): List<String> {
        val key = key(directory) ?: return emptyList()
        val prefix = if (key.isEmpty()) "" else "$key/"
        return paths().filter { it.startsWith(prefix) }
            .map { it.removePrefix(prefix) }
            .filter { it.isNotEmpty() && '/' !in it }
    }

    override fun deleteTree(directory: String) {
        val key = key(directory) ?: return
        if (key.isEmpty()) return
        paths().filter { it == key || it.startsWith("$key/") }.forEach(::delete)
    }

    override fun locate(path: String): String = key(path) ?: throw IllegalStateException("路径超出应用目录")
}
