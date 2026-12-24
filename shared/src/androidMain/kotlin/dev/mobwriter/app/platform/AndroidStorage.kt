package dev.mobwriter.app.platform

import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import dev.mobwriter.app.core.sync.Manuscript
import java.io.File

/** SharedPreferences 上的一层薄壳，文件名和键名与原来一致。 */
class AndroidPreferences(private val prefs: SharedPreferences) : Preferences {
    override val keys: Set<String> get() = prefs.all.keys.toSet()
    override fun string(key: String): String? = prefs.getString(key, null)
    override fun long(key: String, default: Long): Long = prefs.getLong(key, default)
    override fun boolean(key: String, default: Boolean): Boolean = prefs.getBoolean(key, default)

    override fun edit(block: Preferences.Editor.() -> Unit) {
        val editor = prefs.edit()
        object : Preferences.Editor {
            override fun put(key: String, value: String) { editor.putString(key, value) }
            override fun put(key: String, value: Long) { editor.putLong(key, value) }
            override fun put(key: String, value: Boolean) { editor.putBoolean(key, value) }
            override fun remove(key: String) { editor.remove(key) }
        }.block()
        check(editor.commit()) { "无法保存设置，请检查可用空间后重试。" }
    }
}

/** [root] 是 filesDir 或 cacheDir。[locate] 返回绝对路径，和旧版草稿里存的一致。 */
internal class AndroidFileArea(private val root: File) : FileArea {
    /** 相对路径接在根目录下；绝对路径必须本来就在根目录里面。 */
    private fun target(path: String): File? {
        if (path.replace('\\', '/').split('/').any { it == ".." }) return null
        val given = File(path)
        if (!given.isAbsolute) return File(root, path)
        val base = runCatching { root.canonicalPath }.getOrDefault(root.absolutePath)
        val full = runCatching { given.canonicalPath }.getOrDefault(given.absolutePath)
        return given.takeIf { full == base || full.startsWith(base + File.separator) }
    }

    private fun required(path: String): File = target(path) ?: throw IllegalStateException("路径超出应用目录")

    override fun read(path: String): ByteArray? =
        target(path)?.takeIf { it.isFile }?.let { runCatching { it.readBytes() }.getOrNull() }

    override fun write(path: String, bytes: ByteArray) {
        val file = required(path)
        runCatching {
            file.parentFile?.mkdirs()
            file.writeBytes(bytes)
        }.getOrElse { throw IllegalStateException("文件无法写入", it) }
    }

    override fun exists(path: String): Boolean = target(path)?.exists() == true

    override fun delete(path: String) {
        target(path)?.takeIf { it.isFile }?.delete()
    }

    override fun list(directory: String): List<String> =
        target(directory)?.listFiles()?.filter { it.isFile }?.map { it.name }.orEmpty()

    override fun deleteTree(directory: String) {
        val folder = target(directory) ?: return
        if (folder != root) folder.deleteRecursively()
    }

    override fun locate(path: String): String = required(path).absolutePath
}

/** 原来的 `private-library.db`：库名、版本和建表语句都不变。 */
internal class SqliteManuscripts private constructor(private val owner: Context) :
    SQLiteOpenHelper(owner, "private-library.db", null, 1), ManuscriptTable {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE docs(scope TEXT NOT NULL,id TEXT NOT NULL,revision INTEGER NOT NULL,
            kind TEXT NOT NULL,title TEXT NOT NULL,markdown TEXT NOT NULL,dirty INTEGER NOT NULL,
            generation INTEGER NOT NULL,PRIMARY KEY(scope,id))""")
        db.execSQL("CREATE TABLE positions(scope TEXT PRIMARY KEY,cursor INTEGER NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    private fun row(c: Cursor) = ManuscriptRow(
        Manuscript(c.getString(0), c.getLong(1), c.getString(2), c.getString(3), c.getString(4)),
        c.getInt(5) != 0,
        c.getLong(6),
    )

    override fun get(scope: String, id: String): ManuscriptRow? = readableDatabase.rawQuery(
        "SELECT id,revision,kind,title,markdown,dirty,generation FROM docs WHERE scope=? AND id=?", arrayOf(scope, id),
    ).use { if (it.moveToFirst()) row(it) else null }

    override fun list(scope: String): List<ManuscriptHead> = readableDatabase.rawQuery(
        "SELECT id,title,kind,dirty FROM docs WHERE scope=? ORDER BY title COLLATE NOCASE,id", arrayOf(scope),
    ).use { c ->
        buildList {
            while (c.moveToNext()) add(ManuscriptHead(c.getString(0), c.getString(1), c.getString(2), c.getInt(3) != 0))
        }
    }

    override fun put(scope: String, row: ManuscriptRow) {
        val doc = row.doc
        val inserted = writableDatabase.insertWithOnConflict(
            "docs", null,
            ContentValues().apply {
                put("scope", scope); put("id", doc.id); put("revision", doc.revision); put("kind", doc.kind)
                put("title", doc.title); put("markdown", doc.markdown); put("dirty", if (row.dirty) 1 else 0)
                put("generation", row.generation)
            },
            SQLiteDatabase.CONFLICT_REPLACE,
        )
        check(inserted != -1L)
    }

    override fun remove(scope: String, id: String) {
        writableDatabase.delete("docs", "scope=? AND id=?", arrayOf(scope, id))
    }

    override fun cursor(scope: String): Long =
        readableDatabase.rawQuery("SELECT cursor FROM positions WHERE scope=?", arrayOf(scope))
            .use { if (it.moveToFirst()) it.getLong(0) else 0L }

    override fun setCursor(scope: String, value: Long) {
        writableDatabase.execSQL("INSERT OR REPLACE INTO positions VALUES(?,?)", arrayOf<Any>(scope, value))
    }

    @Synchronized
    override fun <T> transaction(block: () -> T): T {
        val db = writableDatabase
        db.beginTransaction()
        try {
            return block().also { db.setTransactionSuccessful() }
        } finally {
            db.endTransaction()
        }
    }

    companion object {
        @Volatile private var instance: SqliteManuscripts? = null

        /** 一个进程只开一次数据库；换了应用上下文（单元测试）才重开。 */
        fun of(context: Context): SqliteManuscripts = synchronized(this) {
            instance?.takeIf { it.owner === context }
                ?: SqliteManuscripts(context).also { instance = it }
        }
    }
}
