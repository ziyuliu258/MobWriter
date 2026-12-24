package dev.mobwriter.app.platform

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import dev.mobwriter.app.core.github.KtorTransport
import dev.mobwriter.app.core.update.ReleaseLookup
import dev.mobwriter.app.core.update.UpdateChoice
import dev.mobwriter.app.core.update.UpdateException
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 下载 APK 到 cacheDir/updates，经 FileProvider 交给系统安装器。 */
internal class AndroidInstaller(private val platform: AndroidPlatform) : AppInstaller {
    /** 这次运行里已经下好的那一份，再点「安装」不重新下载。 */
    private var downloaded: Pair<String, File>? = null

    override fun canInstallPackages(): Boolean = platform.app.packageManager.canRequestPackageInstalls()

    override fun openInstallPermissionSettings(): Boolean = platform.startActivity(
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${platform.app.packageName}")),
    )

    override suspend fun downloadAndInstall(choice: UpdateChoice.Install, onProgress: (Float) -> Unit): Boolean {
        val ready = downloaded?.takeIf { it.first == choice.downloadUrl && it.second.isFile }?.second
        val file = ready ?: download(choice, onProgress).also { downloaded = choice.downloadUrl to it }
        return install(file)
    }

    private suspend fun download(choice: UpdateChoice.Install, onProgress: (Float) -> Unit): File =
        withContext(Dispatchers.IO) {
            val directory = File(platform.app.cacheDir, "updates").apply { mkdirs() }
            val safe = choice.versionName.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "update" }
            val file = File(directory, "MobWriter-$safe.apk")
            val partial = File(directory, "${file.name}.part")
            partial.delete()
            try {
                partial.outputStream().use { output ->
                    ReleaseLookup(KtorTransport()).download(choice.downloadUrl, onProgress) { output.write(it) }
                }
                file.delete()
                if (!partial.renameTo(file)) throw UpdateException("无法保存安装包")
                file
            } catch (error: CancellationException) {
                partial.delete()
                throw error
            } catch (error: UpdateException) {
                partial.delete()
                throw error
            } catch (error: Exception) {
                partial.delete()
                throw UpdateException(error.message ?: "无法下载安装包")
            }
        }

    private fun install(file: File): Boolean {
        val app = platform.app
        val uri = FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            clipData = ClipData.newRawUri("MobWriter", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return platform.startActivity(intent)
    }
}
