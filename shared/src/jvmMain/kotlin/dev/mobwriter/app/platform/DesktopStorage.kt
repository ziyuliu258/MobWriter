package dev.mobwriter.app.platform

import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal enum class DesktopOs { Windows, Mac, Linux }

internal val desktopOs: DesktopOs = System.getProperty("os.name").orEmpty().let {
    when {
        it.startsWith("Windows") -> DesktopOs.Windows
        it.startsWith("Mac") -> DesktopOs.Mac
        else -> DesktopOs.Linux
    }
}

private val home: File get() = File(System.getProperty("user.home"))

private fun env(name: String): File? = System.getenv(name)?.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.isAbsolute }

/** 应用数据目录：偏好、草稿和文稿。 */
internal fun desktopDataDirectory(): File = when (desktopOs) {
    DesktopOs.Windows -> File(env("APPDATA") ?: File(home, "AppData/Roaming"), "MobWriter")
    DesktopOs.Mac -> File(home, "Library/Application Support/MobWriter")
    DesktopOs.Linux -> File(env("XDG_DATA_HOME") ?: File(home, ".local/share"), "MobWriter")
}

internal fun desktopCacheDirectory(): File = when (desktopOs) {
    DesktopOs.Windows -> File(env("LOCALAPPDATA") ?: File(home, "AppData/Local"), "MobWriter/cache")
    DesktopOs.Mac -> File(home, "Library/Caches/MobWriter")
    DesktopOs.Linux -> File(env("XDG_CACHE_HOME") ?: File(home, ".cache"), "MobWriter")
}

/** 下载目录。Linux 上认 user-dirs.dirs 里改过的名字。 */
internal fun desktopDownloadsDirectory(): File {
    if (desktopOs == DesktopOs.Linux) {
        val config = File(env("XDG_CONFIG_HOME") ?: File(home, ".config"), "user-dirs.dirs")
        val configured = runCatching {
            config.readLines().firstOrNull { it.startsWith("XDG_DOWNLOAD_DIR=") }
                ?.substringAfter('=')?.trim()?.removeSurrounding("\"")
                ?.replace("\$HOME", home.path)
        }.getOrNull()
        if (!configured.isNullOrBlank() && File(configured).isAbsolute && File(configured) != home) return File(configured)
    }
    return File(home, "Downloads")
}

/** 先写临时文件再替换，写到一半断电也不会留下半个文件。 */
internal fun writeAtomically(file: File, bytes: ByteArray) {
    val parent = file.absoluteFile.parentFile
    parent.mkdirs()
    val temporary = File.createTempFile("write-", ".tmp", parent)
    try {
        temporary.writeBytes(bytes)
        try {
            Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    } finally {
        temporary.delete()
    }
}

internal class FileBlobStore(private val file: File) : BlobStore {
    override fun load(): ByteArray? = if (file.isFile) file.readBytes() else null
    override fun save(bytes: ByteArray) = writeAtomically(file, bytes)
}

/** [locate] 返回相对路径。 */
internal class DesktopFileArea(private val root: File) : FileArea {
    private fun target(path: String): File? {
        val given = File(path)
        if (given.isAbsolute) {
            val base = runCatching { root.canonicalPath }.getOrDefault(root.absolutePath)
            val full = runCatching { given.canonicalPath }.getOrDefault(given.absolutePath)
            return given.takeIf { full.startsWith(base + File.separator) }
        }
        val relative = safeRelativePath(path) ?: return null
        return if (relative.isEmpty()) root else File(root, relative)
    }

    private fun required(path: String): File = target(path) ?: throw IllegalStateException("路径超出应用目录")

    override fun read(path: String): ByteArray? =
        target(path)?.takeIf { it.isFile }?.let { runCatching { it.readBytes() }.getOrNull() }

    override fun write(path: String, bytes: ByteArray) {
        val file = required(path)
        runCatching { writeAtomically(file, bytes) }.getOrElse { throw IllegalStateException("文件无法写入", it) }
    }

    override fun exists(path: String): Boolean = target(path)?.exists() == true

    override fun delete(path: String) {
        target(path)?.takeIf { it.isFile }?.delete()
    }

    override fun list(directory: String): List<String> =
        target(directory)?.listFiles()?.filter { it.isFile && !(it.name.startsWith("write-") && it.name.endsWith(".tmp")) }
            ?.map { it.name }.orEmpty()

    override fun deleteTree(directory: String) {
        val folder = target(directory) ?: return
        if (folder != root) folder.deleteRecursively()
    }

    override fun locate(path: String): String =
        safeRelativePath(path) ?: throw IllegalStateException("路径超出应用目录")
}
