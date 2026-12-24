@file:OptIn(ExperimentalForeignApi::class)

package dev.mobwriter.app.platform

import dev.mobwriter.app.core.newId
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import okio.SYSTEM
import platform.Foundation.NSData
import platform.Foundation.NSRecursiveLock
import platform.Foundation.dataWithBytes
import platform.posix.memcpy

internal actual fun newLock(): Lock = object : Lock {
    private val lock = NSRecursiveLock()
    override fun <T> withLock(block: () -> T): T {
        lock.lock()
        try {
            return block()
        } finally {
            lock.unlock()
        }
    }
}

internal fun ByteArray.toNSData(): NSData =
    if (isEmpty()) NSData() else usePinned { NSData.dataWithBytes(it.addressOf(0), size.toULong()) }

internal fun NSData.toByteArray(): ByteArray {
    val size = length.toInt()
    val out = ByteArray(size)
    if (size > 0) out.usePinned { memcpy(it.addressOf(0), bytes, length) }
    return out
}

private fun FileSystem.isFile(path: Path): Boolean = metadataOrNull(path)?.isRegularFile == true

/** 先写临时文件再改名替换。 */
internal fun writeAtomically(path: Path, bytes: ByteArray) {
    val parent = path.parent ?: throw IllegalStateException("路径无效")
    FileSystem.SYSTEM.createDirectories(parent)
    val temporary = parent / "write-${newId()}.tmp"
    try {
        FileSystem.SYSTEM.write(temporary) { write(bytes) }
        FileSystem.SYSTEM.atomicMove(temporary, path)
    } finally {
        FileSystem.SYSTEM.delete(temporary, mustExist = false)
    }
}

internal class FileBlobStore(private val path: Path) : BlobStore {
    override fun load(): ByteArray? =
        if (FileSystem.SYSTEM.isFile(path)) FileSystem.SYSTEM.read(path) { readByteArray() } else null

    override fun save(bytes: ByteArray) = writeAtomically(path, bytes)
}

/** [locate] 返回相对路径：应用升级后沙盒目录会变，绝对路径存下来就失效了。 */
internal class IosFileArea(private val root: String) : FileArea {
    private fun target(path: String): Path? {
        if (path.startsWith("$root/")) {
            val relative = safeRelativePath(path.removePrefix("$root/")) ?: return null
            return "$root/$relative".toPath()
        }
        val relative = safeRelativePath(path) ?: return null
        return if (relative.isEmpty()) root.toPath() else "$root/$relative".toPath()
    }

    private fun required(path: String): Path = target(path) ?: throw IllegalStateException("路径超出应用目录")

    override fun read(path: String): ByteArray? {
        val file = target(path) ?: return null
        if (!FileSystem.SYSTEM.isFile(file)) return null
        return runCatching { FileSystem.SYSTEM.read(file) { readByteArray() } }.getOrNull()
    }

    override fun write(path: String, bytes: ByteArray) {
        val file = required(path)
        runCatching { writeAtomically(file, bytes) }.getOrElse { throw IllegalStateException("文件无法写入", it) }
    }

    override fun exists(path: String): Boolean = target(path)?.let { FileSystem.SYSTEM.exists(it) } == true

    override fun delete(path: String) {
        val file = target(path) ?: return
        if (FileSystem.SYSTEM.isFile(file)) FileSystem.SYSTEM.delete(file, mustExist = false)
    }

    override fun list(directory: String): List<String> {
        val folder = target(directory) ?: return emptyList()
        return FileSystem.SYSTEM.listOrNull(folder).orEmpty()
            .filter { FileSystem.SYSTEM.isFile(it) && !(it.name.startsWith("write-") && it.name.endsWith(".tmp")) }
            .map { it.name }
    }

    override fun deleteTree(directory: String) {
        val folder = target(directory) ?: return
        if (folder != root.toPath()) FileSystem.SYSTEM.deleteRecursively(folder, mustExist = false)
    }

    override fun locate(path: String): String =
        safeRelativePath(path) ?: throw IllegalStateException("路径超出应用目录")
}
