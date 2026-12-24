@file:OptIn(ExperimentalForeignApi::class)

package dev.mobwriter.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import dev.mobwriter.app.platform.IosPlatform
import dev.mobwriter.app.platform.LocalPlatform
import kotlin.coroutines.resume
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okio.Buffer
import okio.Source
import okio.buffer
import okio.gzip
import platform.CoreGraphics.CGRectMake
import platform.UIKit.UIView
import platform.WebKit.WKUserScript
import platform.WebKit.WKUserScriptInjectionTime
import platform.WebKit.WKWebView
import platform.WebKit.WKWebViewConfiguration

@Composable
internal actual fun createMermaidRenderer(): MermaidRenderer {
    val platform = LocalPlatform.current
    return remember(platform) {
        BitmapMermaidRenderer(WebKitMermaidEngine { (platform as? IosPlatform)?.host?.view }, platform.images)
    }
}

private fun gunzip(bytes: ByteArray): ByteArray {
    val source: Source = Buffer().write(bytes)
    return source.gzip().buffer().readByteArray()
}

/**
 * 一个离屏 WKWebView。脚本作为应用注入的用户脚本执行，页面自己用 CSP 禁掉一切网络请求。
 * 挂在界面最底下的一个像素上，免得系统把不在窗口里的网页挂起。
 */
private class WebKitMermaidEngine(private val host: () -> UIView?) : MermaidEngine {
    private var browser: WKWebView? = null
    private var scripts: Pair<String, List<String>>? = null

    override suspend fun render(source: String, dark: Boolean, width: Int, density: Float): String {
        val loaded = scripts ?: load().also { scripts = it }
        val view = browser ?: createBrowser(loaded.first, loaded.second).also { browser = it }
        while (view.evaluate("String(typeof window.mobwriterRender === 'function')") != "true") delay(60)
        view.evaluate("window.mobwriterRender(${jsStringLiteral(source)}, $dark, $width, $density); 'ok'")
        var json = view.evaluate("JSON.stringify(window.mobwriterResult)")
        while (json == null || json == "null") {
            delay(60)
            json = view.evaluate("JSON.stringify(window.mobwriterResult)")
        }
        return json
    }

    override fun reset() {
        browser?.removeFromSuperview()
        browser = null
    }

    private suspend fun load(): Pair<String, List<String>> {
        val assets = loadMermaidAssets()
        val library = withContext(Dispatchers.Default) {
            val bytes = if (isGzip(assets.library)) gunzip(assets.library) else assets.library
            bytes.decodeToString()
        }
        // 页面里的 <script src> 去掉，换成注入的脚本。
        val page = assets.html.replace(Regex("<script[^>]*></script>"), "")
        return page to listOf(library, assets.preview)
    }

    private fun createBrowser(page: String, sources: List<String>): WKWebView {
        val configuration = WKWebViewConfiguration()
        sources.forEach { script ->
            configuration.userContentController.addUserScript(
                WKUserScript(
                    source = script,
                    injectionTime = WKUserScriptInjectionTime.WKUserScriptInjectionTimeAtDocumentEnd,
                    forMainFrameOnly = true,
                ),
            )
        }
        val view = WKWebView(frame = CGRectMake(0.0, 0.0, 1.0, 1.0), configuration = configuration)
        view.userInteractionEnabled = false
        host()?.insertSubview(view, atIndex = 0)
        view.loadHTMLString(page, baseURL = null)
        return view
    }

    private suspend fun WKWebView.evaluate(script: String): String? {
        if (browser !== this) return null
        return suspendCancellableCoroutine { continuation ->
            evaluateJavaScript(script) { value, _ -> if (continuation.isActive) continuation.resume(value as? String) }
        }
    }
}
