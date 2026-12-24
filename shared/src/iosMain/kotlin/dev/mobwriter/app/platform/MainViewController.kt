package dev.mobwriter.app.platform

import androidx.compose.foundation.layout.Box
import androidx.compose.ui.window.ComposeUIViewController
import dev.mobwriter.app.ui.MobWriterApp
import dev.mobwriter.app.ui.finishAuthorization
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import platform.Foundation.NSBundle
import platform.UIKit.UIViewController

private var current: IosPlatform? = null
private var pendingUrl: String? = null
private val linkScope by lazy { MainScope() }

private fun bundleBuildInfo(): BuildInfo {
    val info = NSBundle.mainBundle.infoDictionary.orEmpty()
    fun text(key: String) = (info[key] as? String).orEmpty().trim()
    return BuildInfo(
        updateOwner = text("MobWriterUpdateOwner"),
        updateRepo = text("MobWriterUpdateRepo"),
        versionCode = text("CFBundleVersion").toIntOrNull() ?: 1,
        versionName = text("CFBundleShortVersionString"),
    )
}

/** iOS 壳的入口，Swift 侧以 `MainViewControllerKt.MainViewController()` 调用。 */
@Suppress("FunctionName", "unused")
fun MainViewController(): UIViewController {
    val platform = IosPlatform(bundleBuildInfo())
    val controller = ComposeUIViewController {
        Box {
            MobWriterApp(platform)
            ToastOverlay(platform.toasts)
        }
    }
    platform.host = controller
    current = platform
    pendingUrl?.let {
        pendingUrl = null
        handleOpenUrl(it)
    }
    return controller
}

/** 系统把 `mobwriter://` 链接交给应用时调用（授权完成后的回跳）。 */
@Suppress("unused")
fun handleOpenUrl(url: String) {
    val platform = current
    if (platform == null) {
        pendingUrl = url
        return
    }
    linkScope.launch { finishAuthorization(platform, url)?.let(platform::toast) }
}
