@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.mobwriter.app.platform

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import dev.mobwriter.app.ui.MobWriterApp
import kotlin.coroutines.resume
import kotlin.io.encoding.Base64
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlinx.coroutines.suspendCancellableCoroutine

private const val SecureUnavailable = "无法打开加密的账号存储，请重试。"

class WebPlatform internal constructor(build: BuildInfo) : SkikoPlatform(build) {
    private val store = WebStore { toast("浏览器没能保存改动，请检查存储空间。") }
    private var cryptoReady = false
    private val plain = HashMap<String, JsonPreferences>()
    private val secure = HashMap<String, JsonPreferences>()

    override val files: FileArea = WebFileArea(store, persisted = true)
    override val cache: FileArea = WebFileArea(store, persisted = false)
    override val manuscripts: ManuscriptTable = FileManuscripts(WebBlobStore(store, "m"))

    /** 把 IndexedDB 里的内容读进内存。打不开时只用内存，不存令牌。 */
    internal suspend fun load() {
        val ready = suspendCancellableCoroutine { continuation ->
            jsLoadStore(
                emit = { name, data -> store.loaded(name, data) },
                broken = { name -> store.broken.add(name) },
                done = { secureContext ->
                    cryptoReady = secureContext
                    continuation.resume(true)
                },
                fail = { _ -> continuation.resume(false) },
            )
        }
        store.persistent = ready
        if (!ready) toast("浏览器存储不可用，关掉页面后改动会丢失。")
    }

    override fun preferences(name: String): Preferences = plain.getOrPut(name) {
        JsonPreferences(WebBlobStore(store, "p:$name"))
    }

    override fun securePreferences(name: String): Preferences = secure[name] ?: run {
        check(store.persistent && cryptoReady) { SecureUnavailable }
        JsonPreferences(WebBlobStore(store, "s:$name", secret = true)).open().also { secure[name] = it }
    }

    override fun openUrl(url: String): Boolean {
        val scheme = url.substringBefore(':', "").lowercase()
        if (scheme !in setOf("http", "https", "mailto")) return false
        jsOpenWindow(url)
        return true
    }

    override suspend fun saveImage(fileName: String, mimeType: String, bytes: ByteArray) {
        jsDownload(fileName, mimeType, Base64.encode(bytes))
    }

    @Composable
    override fun rememberFilePicker(kind: PickKind, onPicked: (PickedFile) -> Unit): () -> Unit {
        val callback by rememberUpdatedState(onPicked)
        return remember(kind) {
            {
                val accept = if (kind == PickKind.Image) "image/*" else ".md,.markdown,.mdx,.txt,text/*"
                jsPickFile(accept) { file, name, size -> callback(BrowserFile(file, name, size)) }
            }
        }
    }
}

private class BrowserFile(private val file: JsAny, override val name: String, private val size: Double) : PickedFile {
    override suspend fun read(maxBytes: Int): PickedContent {
        if (size > maxBytes) return PickedContent.TooLarge
        val data = suspendCancellableCoroutine<String?> { continuation ->
            jsReadFile(file, done = { continuation.resume(it) }, failed = { continuation.resume(null) })
        } ?: return PickedContent.Unreadable
        val bytes = runCatching { Base64.decode(data) }.getOrNull() ?: return PickedContent.Unreadable
        return PickedContent.Ready(bytes)
    }
}

/** 先把偏好和文件读进内存，再交给界面。 */
suspend fun createWebPlatform(build: BuildInfo): AppPlatform = WebPlatform(build).also { it.load() }

/** 网页的根界面：应用加上短提示层。 */
@Composable
fun WebRoot(platform: AppPlatform) {
    Box {
        MobWriterApp(platform)
        (platform as? WebPlatform)?.let { ToastOverlay(it.toasts) }
    }
}
