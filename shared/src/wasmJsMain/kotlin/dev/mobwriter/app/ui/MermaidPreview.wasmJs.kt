@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.mobwriter.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import dev.mobwriter.app.platform.LocalPlatform
import kotlin.coroutines.resume
import kotlin.io.encoding.Base64
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlinx.coroutines.suspendCancellableCoroutine

@Composable
internal actual fun createMermaidRenderer(): MermaidRenderer {
    val images = LocalPlatform.current.images
    return remember(images) { BitmapMermaidRenderer(FrameMermaidEngine(), images) }
}

/**
 * 在页面里开一个看不见的 iframe 跑 mermaid.js。iframe 里的 CSP 禁掉一切网络请求，
 * 和 Android 上那个断网的 WebView 一样。
 */
private class FrameMermaidEngine : MermaidEngine {
    private var frame: JsAny? = null
    private var assets: MermaidAssets? = null

    override suspend fun render(source: String, dark: Boolean, width: Int, density: Float): String {
        val loaded = assets ?: loadMermaidAssets().also { assets = it }
        val target = frame ?: suspendCancellableCoroutine<JsAny?> { continuation ->
            var created: JsAny? = null
            created = jsMermaidFrame(
                Base64.encode(loaded.library),
                loaded.preview,
                ready = { if (continuation.isActive) continuation.resume(created) },
                failed = { if (continuation.isActive) continuation.resume(null) },
            )
            continuation.invokeOnCancellation { created?.let(::jsMermaidRemove) }
        }?.also { frame = it } ?: throw MermaidUnavailable("浏览器无法启动图表渲染")
        return suspendCancellableCoroutine { continuation ->
            jsMermaidRender(target, source, dark, width, density.toDouble()) {
                if (continuation.isActive) continuation.resume(it)
            }
        }
    }

    override fun reset() {
        frame?.let(::jsMermaidRemove)
        frame = null
    }
}

/** 建好 iframe 并装好脚本后调 [ready]。脚本用 textContent 写进去，不经过 HTML 解析。 */
private fun jsMermaidFrame(library: String, preview: String, ready: () -> Unit, failed: () -> Unit): JsAny = js(
    """{
    const frame = document.createElement('iframe');
    frame.setAttribute('aria-hidden', 'true');
    frame.style.cssText = 'position:fixed;left:-10000px;top:0;width:1600px;height:1200px;visibility:hidden;border:0';
    const policy = "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; img-src blob: data:; base-uri 'none'; form-action 'none'";
    frame.onload = () => {
        frame.onload = null;
        (async () => {
            const raw = atob(library);
            const bytes = new Uint8Array(raw.length);
            for (let i = 0; i < raw.length; i++) bytes[i] = raw.charCodeAt(i);
            const text = bytes[0] === 31 && bytes[1] === 139
                ? await new Response(new Blob([bytes]).stream().pipeThrough(new DecompressionStream('gzip'))).text()
                : new TextDecoder().decode(bytes);
            const page = frame.contentDocument;
            for (const source of [text, preview]) {
                const script = page.createElement('script');
                script.textContent = source;
                page.head.appendChild(script);
            }
            if (typeof frame.contentWindow.mobwriterRender !== 'function') throw new Error('renderer missing');
            ready();
        })().catch(() => failed());
    };
    frame.srcdoc = '<!doctype html><html><head><meta charset="utf-8"><meta http-equiv="Content-Security-Policy" content="' + policy + '"></head><body></body></html>';
    document.body.appendChild(frame);
    return frame;
}""",
)

private fun jsMermaidRender(frame: JsAny, source: String, dark: Boolean, width: Int, density: Double, done: (String) -> Unit): Unit = js(
    """{
    const view = frame.contentWindow;
    if (!view) return;
    view.mobwriterRender(source, dark, width, density);
    const poll = () => {
        if (!frame.isConnected) return;
        if (view.mobwriterResult) done(JSON.stringify(view.mobwriterResult));
        else setTimeout(poll, 60);
    };
    poll();
}""",
)

private fun jsMermaidRemove(frame: JsAny): Unit = js("{ frame.remove(); }")
