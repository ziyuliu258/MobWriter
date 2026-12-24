package dev.mobwriter.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import dev.mobwriter.app.platform.LocalPlatform
import java.io.ByteArrayInputStream
import java.util.zip.GZIPInputStream
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

private const val MermaidOrigin = "https://appassets.androidplatform.net"
private const val MermaidDocument = "$MermaidOrigin/mermaid/index.html"

@Composable
internal actual fun createMermaidRenderer(): MermaidRenderer {
    val context = LocalContext.current
    val images = LocalPlatform.current.images
    return remember(context, images) { BitmapMermaidRenderer(WebViewMermaidEngine(context), images) }
}

/** 一篇文章一个离屏 WebView，只能读打包进来的三个文件，不联网。 */
private class WebViewMermaidEngine(private val context: Context) : MermaidEngine {
    private var browser: WebView? = null
    private var files: Map<String, ByteArray>? = null

    override suspend fun render(source: String, dark: Boolean, width: Int, density: Float): String {
        val served = files ?: load().also { files = it }
        val view = browser ?: createBrowser(served)?.also { browser = it }
            ?: throw MermaidUnavailable("系统 WebView 不可用")
        while (view.evaluate("typeof window.mobwriterRender === 'function'") != "true") delay(60)
        view.evaluate("window.mobwriterRender(${jsStringLiteral(source)}, $dark, $width, $density)")
        var json = view.evaluate("window.mobwriterResult")
        while (json == null || json == "null") {
            delay(60)
            json = view.evaluate("window.mobwriterResult")
        }
        return json
    }

    override fun reset() {
        val view = browser
        browser = null
        view?.destroy()
    }

    private suspend fun load(): Map<String, ByteArray> {
        val assets = loadMermaidAssets()
        val library = withContext(Dispatchers.Default) {
            if (isGzip(assets.library)) {
                GZIPInputStream(ByteArrayInputStream(assets.library)).use { it.readBytes() }
            } else {
                assets.library
            }
        }
        return mapOf(
            "/mermaid/index.html" to assets.html.encodeToByteArray(),
            "/mermaid/preview.js" to assets.preview.encodeToByteArray(),
            "/mermaid/mermaid.min.js" to library,
        )
    }

    // Only the packaged renderer scripts run. Diagram source is passed as a JSON string.
    @SuppressLint("SetJavaScriptEnabled")
    private fun createBrowser(served: Map<String, ByteArray>): WebView? = runCatching {
        WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.allowContentAccess = false
            settings.allowFileAccess = false
            settings.blockNetworkLoads = true
            settings.cacheMode = WebSettings.LOAD_NO_CACHE
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse =
                    localResource(served, request)

                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = true

                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    if (browser === view) reset()
                    return true
                }
            }
            loadUrl(MermaidDocument)
        }
    }.getOrNull()

    private fun localResource(served: Map<String, ByteArray>, request: WebResourceRequest): WebResourceResponse {
        val uri = request.url
        if (request.method == "GET" && uri.toString() == "$MermaidOrigin${uri.path}") {
            val bytes = served[uri.path]
            if (bytes != null) {
                val type = if (uri.path?.endsWith(".html") == true) "text/html" else "text/javascript"
                return WebResourceResponse(type, "UTF-8", ByteArrayInputStream(bytes))
            }
        }
        return WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", emptyMap(), ByteArrayInputStream(byteArrayOf()))
    }

    private suspend fun WebView.evaluate(script: String): String? {
        if (browser !== this) return null
        return suspendCancellableCoroutine { continuation ->
            evaluateJavascript(script) { if (continuation.isActive) continuation.resume(it) }
        }
    }
}
