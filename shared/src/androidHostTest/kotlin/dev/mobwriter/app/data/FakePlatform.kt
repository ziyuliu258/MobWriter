package dev.mobwriter.app.data

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.test.core.app.ApplicationProvider
import dev.mobwriter.app.platform.AndroidPlatform
import dev.mobwriter.app.platform.AppInstaller
import dev.mobwriter.app.platform.AppPlatform
import dev.mobwriter.app.platform.BuildInfo
import dev.mobwriter.app.platform.FileArea
import dev.mobwriter.app.platform.ImageCodec
import dev.mobwriter.app.platform.ManuscriptHead
import dev.mobwriter.app.platform.ManuscriptRow
import dev.mobwriter.app.platform.ManuscriptTable
import dev.mobwriter.app.platform.PickKind
import dev.mobwriter.app.platform.PickedFile
import dev.mobwriter.app.platform.Preferences
import dev.mobwriter.app.platform.WindowSnapshot
import java.io.File
import java.nio.file.Files

/**
 * 单元测试用的 [AppPlatform]：偏好和文稿表放在内存里，文件放在临时目录里。
 * 每个实例是一台独立的「手机」；要模拟重启，复用同一个实例即可。
 *
 * 图片编解码直接借用 Android 实现（需要 Robolectric 和 NATIVE 图形模式）。
 */
class FakePlatform(
    filesRoot: File = temporaryDirectory("files"),
    cacheRoot: File = temporaryDirectory("cache"),
    override val build: BuildInfo = BuildInfo(updateOwner = "", updateRepo = "", versionCode = 1, versionName = "1.0.0"),
    override val installer: AppInstaller? = null,
) : AppPlatform {
    override val name: String = "Android 测试"

    private val plain = HashMap<String, FakePreferences>()
    private val secure = HashMap<String, FakePreferences>()

    /** 让 [securePreferences] 像系统密钥库坏了那样抛异常。 */
    var secureBroken = false

    val openedUrls = mutableListOf<String>()
    val toasts = mutableListOf<String>()
    var privateSyncScheduled = 0
        private set
    val savedImages = mutableListOf<Triple<String, String, ByteArray>>()

    /** 最近一次注册的选择器回调，测试里直接调用它来模拟「选中了文件」。 */
    var pickedImage: ((PickedFile) -> Unit)? = null
        private set
    var pickedText: ((PickedFile) -> Unit)? = null
        private set

    override fun preferences(name: String): Preferences = plain.getOrPut(name) { FakePreferences() }

    override fun securePreferences(name: String): Preferences {
        check(!secureBroken) { "无法打开加密的账号存储，请重试。" }
        return secure.getOrPut(name) { FakePreferences() }
    }

    override val files: FileArea = FakeFileArea(filesRoot)
    override val cache: FileArea = FakeFileArea(cacheRoot)
    override val manuscripts: ManuscriptTable = FakeManuscriptTable()

    override val images: ImageCodec by lazy {
        AndroidPlatform(ApplicationProvider.getApplicationContext<Context>(), build).images
    }

    override fun openUrl(url: String): Boolean {
        openedUrls += url
        return true
    }

    override fun openAuthPage(url: String): Boolean = openUrl(url)

    override fun toast(message: String) {
        toasts += message
    }

    override fun schedulePrivateSync() {
        privateSyncScheduled++
    }

    override suspend fun saveImage(fileName: String, mimeType: String, bytes: ByteArray) {
        savedImages += Triple(fileName, mimeType, bytes)
    }

    @Composable
    override fun rememberFilePicker(kind: PickKind, onPicked: (PickedFile) -> Unit): () -> Unit {
        when (kind) {
            PickKind.Image -> pickedImage = onPicked
            PickKind.Text -> pickedText = onPicked
        }
        return {}
    }

    @Composable
    override fun BackHandler(enabled: Boolean, onBack: () -> Unit) {
        androidx.activity.compose.BackHandler(enabled = enabled, onBack = onBack)
    }

    @Composable
    override fun SystemBars(lightBackground: Boolean) = Unit

    @Composable
    override fun rememberWindowSnapshot(capture: Boolean): WindowSnapshot? = null

    private companion object {
        fun temporaryDirectory(tag: String): File =
            Files.createTempDirectory("mobwriter-$tag").toFile().apply { deleteOnExit() }
    }
}

class FakePreferences : Preferences {
    private val values = LinkedHashMap<String, Any>()

    override val keys: Set<String> get() = values.keys.toSet()
    override fun string(key: String): String? = values[key] as? String
    override fun long(key: String, default: Long): Long = values[key] as? Long ?: default
    override fun boolean(key: String, default: Boolean): Boolean = values[key] as? Boolean ?: default

    override fun edit(block: Preferences.Editor.() -> Unit) {
        object : Preferences.Editor {
            override fun put(key: String, value: String) { values[key] = value }
            override fun put(key: String, value: Long) { values[key] = value }
            override fun put(key: String, value: Boolean) { values[key] = value }
            override fun remove(key: String) { values.remove(key) }
        }.block()
    }
}

/** [locate] 和 Android 一样返回绝对路径。 */
class FakeFileArea(val root: File) : FileArea {
    private fun target(path: String): File? {
        if (path.replace('\\', '/').split('/').any { it == ".." }) return null
        val given = File(path)
        if (!given.isAbsolute) return File(root, path)
        return given.takeIf { it.absolutePath.startsWith(root.absolutePath + File.separator) }
    }

    private fun required(path: String): File = target(path) ?: throw IllegalStateException("路径超出应用目录")

    override fun read(path: String): ByteArray? =
        target(path)?.takeIf { it.isFile }?.let { runCatching { it.readBytes() }.getOrNull() }

    override fun write(path: String, bytes: ByteArray) {
        val file = required(path)
        file.parentFile?.mkdirs()
        runCatching { file.writeBytes(bytes) }.getOrElse { throw IllegalStateException("写不进文件", it) }
    }

    override fun exists(path: String): Boolean = target(path)?.exists() == true

    override fun delete(path: String) {
        target(path)?.takeIf { it.isFile }?.delete()
    }

    override fun list(directory: String): List<String> =
        target(directory)?.listFiles()?.filter { it.isFile }?.map { it.name }.orEmpty()

    override fun deleteTree(directory: String) {
        target(directory)?.deleteRecursively()
    }

    override fun locate(path: String): String = required(path).absolutePath
}

class FakeManuscriptTable : ManuscriptTable {
    private var docs = LinkedHashMap<Pair<String, String>, ManuscriptRow>()
    private var cursors = HashMap<String, Long>()
    private val lock = Any()

    override fun get(scope: String, id: String): ManuscriptRow? = synchronized(lock) { docs[scope to id] }

    override fun list(scope: String): List<ManuscriptHead> = synchronized(lock) {
        docs.filterKeys { it.first == scope }.values
            .map { ManuscriptHead(it.doc.id, it.doc.title, it.doc.kind, it.dirty) }
            .sortedWith(compareBy<ManuscriptHead> { it.title.lowercase() }.thenBy { it.id })
    }

    override fun put(scope: String, row: ManuscriptRow) {
        synchronized(lock) { docs[scope to row.doc.id] = row }
    }

    override fun remove(scope: String, id: String) {
        synchronized(lock) { docs.remove(scope to id) }
    }

    override fun cursor(scope: String): Long = synchronized(lock) { cursors[scope] ?: 0L }

    override fun setCursor(scope: String, value: Long) {
        synchronized(lock) { cursors[scope] = value }
    }

    override fun <T> transaction(block: () -> T): T = synchronized(lock) {
        val docsBefore = LinkedHashMap(docs)
        val cursorsBefore = HashMap(cursors)
        try {
            block()
        } catch (error: Throwable) {
            docs = docsBefore
            cursors = cursorsBefore
            throw error
        }
    }
}
