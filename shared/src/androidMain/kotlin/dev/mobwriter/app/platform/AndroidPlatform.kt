package dev.mobwriter.app.platform

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys
import dev.mobwriter.app.data.PrivateSyncWorker
import dev.mobwriter.shared.platformName
import java.lang.ref.WeakReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * [AppPlatform] 的 Android 实现。[context] 是 Activity 时，打开网页等动作留在它所在的任务栈里。
 *
 * 界面和后台任务要用同一份实例（私密文稿库按 platform 做单例），所以正式代码都走 [shared]。
 */
class AndroidPlatform(context: Context, build: BuildInfo) : AppPlatform {
    internal val app: Context = context.applicationContext ?: context

    private var host: WeakReference<Activity>? = context.findActivity()?.let { WeakReference(it) }

    override var build: BuildInfo = build
        private set

    override val name: String get() = platformName

    override fun preferences(name: String): Preferences =
        AndroidPreferences(app.getSharedPreferences(name, Context.MODE_PRIVATE))

    override fun securePreferences(name: String): Preferences =
        AndroidPreferences(openSecurePreferences(name))

    private fun openSecurePreferences(name: String): SharedPreferences = runCatching {
        val masterKey = MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC)
        EncryptedSharedPreferences.create(
            name,
            masterKey,
            app,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }.getOrElse { throw IllegalStateException("无法打开加密的账号存储，请重试。", it) }

    override val files: FileArea by lazy { AndroidFileArea(app.filesDir) }
    override val cache: FileArea by lazy { AndroidFileArea(app.cacheDir) }
    override val manuscripts: ManuscriptTable by lazy { SqliteManuscripts.of(app) }
    override val images: ImageCodec get() = AndroidImageCodec
    override val installer: AppInstaller by lazy { AndroidInstaller(this) }

    private fun activity(): Activity? = host?.get()?.takeUnless { it.isDestroyed }

    /** 有 Activity 就在它的任务栈里打开，没有就另开一个任务。 */
    internal fun startActivity(intent: Intent): Boolean {
        val activity = activity()
        if (activity == null) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            (activity ?: app).startActivity(intent)
            true
        }.getOrDefault(false)
    }

    override fun openUrl(url: String): Boolean = startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))

    override fun openAuthPage(url: String): Boolean {
        val tabs = CustomTabsIntent.Builder().setShowTitle(true).build()
        val activity = activity()
        if (activity == null) tabs.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            tabs.launchUrl(activity ?: app, Uri.parse(url))
            true
        }.getOrDefault(false)
    }

    override fun toast(message: String) {
        val show = { Toast.makeText(app, message, Toast.LENGTH_LONG).show() }
        if (Looper.myLooper() == Looper.getMainLooper()) show() else Handler(Looper.getMainLooper()).post { show() }
    }

    override fun schedulePrivateSync() {
        PrivateSyncWorker.schedule(app)
    }

    override suspend fun saveImage(fileName: String, mimeType: String, bytes: ByteArray) {
        withContext(Dispatchers.IO) { saveToGallery(app, fileName, mimeType, bytes) }
    }

    @Composable
    override fun rememberFilePicker(kind: PickKind, onPicked: (PickedFile) -> Unit): () -> Unit {
        val callback by rememberUpdatedState(onPicked)
        return when (kind) {
            PickKind.Image -> {
                val launcher = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
                    if (uri != null) callback(UriFile(app, uri, "image"))
                }
                remember(launcher) {
                    { launcher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                }
            }
            PickKind.Text -> {
                val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                    if (uri != null) callback(UriFile(app, uri, "未命名文章"))
                }
                remember(launcher) {
                    { launcher.launch(arrayOf("text/*", "application/octet-stream", "application/markdown")) }
                }
            }
        }
    }

    @Composable
    override fun BackHandler(enabled: Boolean, onBack: () -> Unit) {
        androidx.activity.compose.BackHandler(enabled = enabled, onBack = onBack)
    }

    @Composable
    override fun SystemBars(lightBackground: Boolean) {
        AndroidSystemBars(lightBackground)
    }

    @Composable
    override fun rememberWindowSnapshot(capture: Boolean): WindowSnapshot? = rememberPixelCopySnapshot(capture)

    companion object {
        @Volatile private var current: AndroidPlatform? = null

        /** 整个进程共用的实例。[build] 传了就以它为准；后台任务先建出来时用安装信息顶上。 */
        fun shared(context: Context, build: BuildInfo? = null): AndroidPlatform = synchronized(this) {
            val app = context.applicationContext ?: context
            val platform = current?.takeIf { it.app === app }
                ?: AndroidPlatform(context, build ?: installedBuild(app)).also { current = it }
            if (build != null) platform.build = build
            context.findActivity()?.let { platform.host = WeakReference(it) }
            platform
        }

        /** 从安装包读版本号，读不到时给默认值。更新源由入口 Activity 写进来。 */
        fun installedBuild(context: Context, updateOwner: String = "", updateRepo: String = ""): BuildInfo {
            val info = runCatching {
                context.packageManager.getPackageInfo(
                    context.packageName,
                    android.content.pm.PackageManager.PackageInfoFlags.of(0),
                )
            }.getOrNull()
            val code = info?.longVersionCode?.coerceIn(0L, Int.MAX_VALUE.toLong())?.toInt() ?: 1
            return BuildInfo(updateOwner, updateRepo, code, info?.versionName.orEmpty())
        }
    }
}

internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** 系统选择器选中的一项。 */
private class UriFile(
    private val context: Context,
    private val uri: Uri,
    private val fallbackName: String,
) : PickedFile {
    override val name: String by lazy {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }.getOrNull() ?: fallbackName
    }

    override suspend fun read(maxBytes: Int): PickedContent = withContext(Dispatchers.IO) {
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val chunks = ArrayList<ByteArray>()
                var total = 0
                val chunk = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(chunk)
                    if (read < 0) break
                    total += read
                    if (total > maxBytes) return@withContext PickedContent.TooLarge
                    chunks.add(chunk.copyOf(read))
                }
                val out = ByteArray(total)
                var offset = 0
                for (part in chunks) {
                    System.arraycopy(part, 0, out, offset, part.size)
                    offset += part.size
                }
                PickedContent.Ready(out)
            } ?: PickedContent.Unreadable
        } catch (_: Exception) {
            PickedContent.Unreadable
        }
    }
}
