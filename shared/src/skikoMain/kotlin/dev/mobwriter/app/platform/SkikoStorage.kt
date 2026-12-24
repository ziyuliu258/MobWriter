package dev.mobwriter.app.platform

import dev.mobwriter.app.core.sync.Manuscript
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull

/** 整份读写的一块数据。[save] 写不进去时抛异常；[load] 读得到却打不开时也抛。 */
internal interface BlobStore {
    fun load(): ByteArray?
    fun save(bytes: ByteArray)
}

/** 可重入锁。Web 只有一个线程，不做任何事。 */
internal interface Lock {
    fun <T> withLock(block: () -> T): T
}

internal expect fun newLock(): Lock

/** 偏好存成一个 JSON 对象。读进内存后以内存为准，每次提交整份写回。 */
internal class JsonPreferences(private val store: BlobStore) : Preferences {
    private val lock = newLock()
    private var loaded: Map<String, JsonPrimitive>? = null

    private fun values(): Map<String, JsonPrimitive> = lock.withLock {
        loaded ?: decode(store.load()).also { loaded = it }
    }

    /** 现在就读一次，打不开立即抛错。 */
    fun open(): JsonPreferences {
        values()
        return this
    }

    private fun decode(bytes: ByteArray?): Map<String, JsonPrimitive> {
        if (bytes == null) return emptyMap()
        val parsed = runCatching { Json.parseToJsonElement(bytes.decodeToString()) as? JsonObject }.getOrNull()
        return parsed?.mapNotNull { (key, value) -> (value as? JsonPrimitive)?.let { key to it } }?.toMap().orEmpty()
    }

    override val keys: Set<String> get() = values().keys.toSet()
    override fun string(key: String): String? = values()[key]?.takeIf { it.isString }?.content
    override fun long(key: String, default: Long): Long =
        values()[key]?.takeIf { !it.isString }?.longOrNull ?: default

    override fun boolean(key: String, default: Boolean): Boolean =
        values()[key]?.takeIf { !it.isString }?.booleanOrNull ?: default

    override fun edit(block: Preferences.Editor.() -> Unit) {
        lock.withLock {
            val next = LinkedHashMap(values())
            object : Preferences.Editor {
                override fun put(key: String, value: String) { next[key] = JsonPrimitive(value) }
                override fun put(key: String, value: Long) { next[key] = JsonPrimitive(value) }
                override fun put(key: String, value: Boolean) { next[key] = JsonPrimitive(value) }
                override fun remove(key: String) { next.remove(key) }
            }.block()
            try {
                store.save(JsonObject(next).toString().encodeToByteArray())
            } catch (error: Exception) {
                throw IllegalStateException("无法保存设置，请检查可用空间后重试。", error)
            }
            loaded = next
        }
    }
}

@Serializable
private data class StoredRow(
    val scope: String,
    val id: String,
    val revision: Long,
    val kind: String,
    val title: String,
    val markdown: String,
    val dirty: Boolean,
    val generation: Long,
)

@Serializable
private data class StoredTable(val rows: List<StoredRow> = emptyList(), val cursors: Map<String, Long> = emptyMap())

/** 私密文稿表：整张放在内存里，每次事务结束整份写回。 */
internal class FileManuscripts(private val store: BlobStore) : ManuscriptTable {
    private val lock = newLock()
    private val json = Json { ignoreUnknownKeys = true }
    private var rows = LinkedHashMap<Pair<String, String>, ManuscriptRow>()
    private var cursors = LinkedHashMap<String, Long>()
    private var loaded = false
    private var depth = 0

    private fun ensureLoaded() {
        if (loaded) return
        val bytes = store.load()
        if (bytes != null) {
            val table = try {
                json.decodeFromString<StoredTable>(bytes.decodeToString())
            } catch (error: Exception) {
                // 读坏了不能当成空表，否则下一次写入会把原文件盖掉。
                throw IllegalStateException("私密文稿文件无法读取。", error)
            }
            table.rows.forEach {
                rows[it.scope to it.id] = ManuscriptRow(
                    Manuscript(it.id, it.revision, it.kind, it.title, it.markdown), it.dirty, it.generation,
                )
            }
            cursors.putAll(table.cursors)
        }
        loaded = true
    }

    private fun persist() {
        val table = StoredTable(
            rows.map { (key, row) ->
                StoredRow(
                    key.first, row.doc.id, row.doc.revision, row.doc.kind, row.doc.title, row.doc.markdown,
                    row.dirty, row.generation,
                )
            },
            cursors,
        )
        store.save(json.encodeToString(table).encodeToByteArray())
    }

    private fun <T> read(block: () -> T): T = lock.withLock {
        ensureLoaded()
        block()
    }

    override fun get(scope: String, id: String): ManuscriptRow? = read { rows[scope to id] }

    override fun list(scope: String): List<ManuscriptHead> = read {
        rows.entries.filter { it.key.first == scope }
            .map { ManuscriptHead(it.value.doc.id, it.value.doc.title, it.value.doc.kind, it.value.dirty) }
            .sortedWith(compareBy<ManuscriptHead> { it.title.lowercase() }.thenBy { it.id })
    }

    override fun put(scope: String, row: ManuscriptRow) {
        transaction { rows[scope to row.doc.id] = row }
    }

    override fun remove(scope: String, id: String) {
        transaction { rows.remove(scope to id) }
    }

    override fun cursor(scope: String): Long = read { cursors[scope] ?: 0L }

    override fun setCursor(scope: String, value: Long) {
        transaction { cursors[scope] = value }
    }

    override fun <T> transaction(block: () -> T): T = lock.withLock {
        ensureLoaded()
        if (depth > 0) return@withLock block()
        val rowsBefore = LinkedHashMap(rows)
        val cursorsBefore = LinkedHashMap(cursors)
        depth++
        try {
            val result = block()
            persist()
            result
        } catch (error: Throwable) {
            rows = rowsBefore
            cursors = cursorsBefore
            throw error
        } finally {
            depth--
        }
    }
}

/** 文件区里的相对路径：统一成 `/`，拒绝 `..`、绝对路径和盘符。 */
internal fun safeRelativePath(path: String): String? {
    val normalized = path.replace('\\', '/')
    if (normalized.startsWith("/") || (normalized.length > 1 && normalized[1] == ':')) return null
    val parts = normalized.split('/').filter { it.isNotEmpty() && it != "." }
    if (parts.any { it == ".." }) return null
    return parts.joinToString("/")
}
