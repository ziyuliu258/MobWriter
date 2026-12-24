package dev.mobwriter.app.platform

import dev.mobwriter.app.core.sync.Manuscript

/**
 * 一份键值偏好。Android 直接对应 SharedPreferences，文件名和键名不能改，否则老用户升级会丢设置。
 * 读写都是同步的；Web 端启动时先整份读进内存，写入再异步落盘。
 */
interface Preferences {
    val keys: Set<String>
    fun string(key: String): String?
    fun long(key: String, default: Long = 0): Long
    fun boolean(key: String, default: Boolean = false): Boolean

    /** [block] 里的改动一次提交。写不进去时抛 [IllegalStateException]。 */
    fun edit(block: Editor.() -> Unit)

    interface Editor {
        fun put(key: String, value: String)
        fun put(key: String, value: Long)
        fun put(key: String, value: Boolean)
        fun remove(key: String)
    }
}

/**
 * 应用自己的一块文件区。路径用 `/` 分隔，相对这块区域的根目录。
 * 实现要拒绝 `..` 和指到区域外的路径。
 */
interface FileArea {
    /** 读不到返回 null。除了相对路径，也认 [locate] 返回过的位置。 */
    fun read(path: String): ByteArray?

    /** 自动建好上级目录。写不进去时抛 [IllegalStateException]。 */
    fun write(path: String, bytes: ByteArray)

    fun exists(path: String): Boolean
    fun delete(path: String)

    /** [directory] 下一层的文件名，不含子目录。目录不存在时返回空列表。 */
    fun list(directory: String): List<String>

    fun deleteTree(directory: String)

    /**
     * 可以写进草稿、以后还能交给 [read] 的位置。
     * Android 返回绝对路径，和旧版草稿一致；其他端返回相对路径（iOS 升级后沙盒目录会变）。
     */
    fun locate(path: String): String
}

data class ManuscriptRow(val doc: Manuscript, val dirty: Boolean, val generation: Long)

data class ManuscriptHead(val id: String, val title: String, val kind: String, val dirty: Boolean)

/**
 * 私密文稿的本机表。Android 是原来的 `private-library.db`（表结构不变），其他端存成文件。
 * 合并、冲突和同步规则在公共层，这里只管读写。
 */
interface ManuscriptTable {
    fun get(scope: String, id: String): ManuscriptRow?

    /** 按标题（不分大小写）再按 id 排序。 */
    fun list(scope: String): List<ManuscriptHead>

    fun put(scope: String, row: ManuscriptRow)
    fun remove(scope: String, id: String)
    fun cursor(scope: String): Long
    fun setCursor(scope: String, value: Long)

    /** [block] 里的改动要么全部生效，要么全部不生效。同一时刻只跑一个。 */
    fun <T> transaction(block: () -> T): T
}
