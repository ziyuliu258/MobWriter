package dev.mobwriter.app.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import java.awt.Desktop
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.net.URI
import javax.swing.SwingUtilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class DesktopPlatform(build: BuildInfo) : SkikoPlatform(build) {
    private val data = desktopDataDirectory().also { restrictToOwner(it) }
    private val masterKey = MasterKey(data)
    private val plain = HashMap<String, JsonPreferences>()
    private val secure = HashMap<String, JsonPreferences>()

    override val files: FileArea = DesktopFileArea(File(data, "files"))
    override val cache: FileArea = DesktopFileArea(desktopCacheDirectory())
    override val manuscripts: ManuscriptTable = FileManuscripts(FileBlobStore(File(data, "manuscripts.json")))

    @Synchronized
    override fun preferences(name: String): Preferences = plain.getOrPut(name) {
        JsonPreferences(FileBlobStore(File(data, "prefs/${safeName(name)}.json")))
    }

    @Synchronized
    override fun securePreferences(name: String): Preferences = secure[name] ?: try {
        JsonPreferences(EncryptedBlobStore(File(data, "secure/${safeName(name)}.bin"), masterKey))
            .open()
            .also { secure[name] = it }
    } catch (error: IllegalStateException) {
        throw error
    } catch (error: Exception) {
        throw IllegalStateException("无法打开加密的账号存储，请重试。", error)
    }

    private fun safeName(name: String): String = name.replace(Regex("[^A-Za-z0-9._-]"), "_")

    private fun restrictToOwner(directory: File) {
        directory.mkdirs()
        if (desktopOs == DesktopOs.Windows) return
        runCatching {
            directory.setReadable(false, false); directory.setWritable(false, false); directory.setExecutable(false, false)
            directory.setReadable(true, true); directory.setWritable(true, true); directory.setExecutable(true, true)
        }
    }

    /** 只交给系统打开网页和邮件链接，别的协议不碰。 */
    override fun openUrl(url: String): Boolean {
        val uri = runCatching { URI(url.trim().replace(" ", "%20")) }.getOrNull() ?: return false
        if (uri.scheme?.lowercase() !in setOf("http", "https", "mailto")) return false
        return runCatching {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(uri)
            } else {
                check(desktopOs == DesktopOs.Linux)
                ProcessBuilder("xdg-open", uri.toString()).start()
            }
        }.isSuccess
    }

    override suspend fun saveImage(fileName: String, mimeType: String, bytes: ByteArray) = withContext(Dispatchers.IO) {
        val folder = desktopDownloadsDirectory()
        check(folder.isDirectory || folder.mkdirs()) { "找不到下载目录" }
        val clean = fileName.replace(Regex("""[\\/:*?"<>|]"""), "_")
        val stem = clean.substringBeforeLast('.', clean)
        val extension = clean.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
        var target = File(folder, clean)
        var index = 1
        while (target.exists()) target = File(folder, "$stem (${index++})$extension")
        target.writeBytes(bytes)
    }

    @Composable
    override fun rememberFilePicker(kind: PickKind, onPicked: (PickedFile) -> Unit): () -> Unit {
        val callback by rememberUpdatedState(onPicked)
        return remember(kind) {
            { SwingUtilities.invokeLater { choose(kind)?.let { callback(DiskFile(it)) } } }
        }
    }

    private fun choose(kind: PickKind): File? {
        val extensions = when (kind) {
            PickKind.Image -> listOf("png", "jpg", "jpeg", "webp", "gif", "bmp")
            PickKind.Text -> listOf("md", "markdown", "mdx", "txt")
        }
        val title = if (kind == PickKind.Image) "选择图片" else "选择 Markdown 文件"
        val dialog = FileDialog(null as Frame?, title, FileDialog.LOAD)
        // Windows 只认文件名通配串，macOS 和 Linux 认过滤器。
        if (desktopOs == DesktopOs.Windows) dialog.file = extensions.joinToString(";") { "*.$it" }
        dialog.setFilenameFilter { _, name -> name.substringAfterLast('.', "").lowercase() in extensions }
        dialog.isVisible = true
        val directory = dialog.directory
        val name = dialog.file
        dialog.dispose()
        return if (directory == null || name == null) null else File(directory, name)
    }
}

private class DiskFile(private val file: File) : PickedFile {
    override val name: String get() = file.name

    override suspend fun read(maxBytes: Int): PickedContent = withContext(Dispatchers.IO) {
        try {
            if (file.length() > maxBytes) return@withContext PickedContent.TooLarge
            val bytes = file.readBytes()
            if (bytes.size > maxBytes) PickedContent.TooLarge else PickedContent.Ready(bytes)
        } catch (_: Exception) {
            PickedContent.Unreadable
        }
    }
}
