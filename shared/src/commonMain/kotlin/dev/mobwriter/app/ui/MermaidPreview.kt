package dev.mobwriter.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.mobwriter.app.platform.ImageCodec
import dev.mobwriter.shared.resources.Res
import kotlin.io.encoding.Base64
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.jetbrains.compose.resources.ExperimentalResourceApi
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal const val MermaidDiagramLimit = 12_000
internal const val MermaidTimeoutMillis = 12_000L

internal data class MermaidRequest(val source: String, val dark: Boolean, val width: Int, val density: Float)

internal data class MermaidResult(val bitmap: ImageBitmap? = null, val error: String? = null)

/** 一篇文章一个渲染器。 */
internal interface MermaidRenderer {
    @Composable
    fun Diagram(source: String, dark: Boolean, maxWidth: Dp)

    fun close()
}

@Composable
internal expect fun createMermaidRenderer(): MermaidRenderer

@Composable
internal fun rememberMermaidRenderer(): MermaidRenderer {
    val renderer = createMermaidRenderer()
    DisposableEffect(renderer) { onDispose { renderer.close() } }
    return renderer
}

@Composable
internal fun MermaidPreview(source: String, renderer: MermaidRenderer, onEdit: (() -> Unit)? = null) {
    val shape = RoundedCornerShape(12.dp)
    val dark = LocalDarkMode.current
    BoxWithConstraints(
        modifier = Modifier.fillMaxWidth().clip(shape)
            .then(if (onEdit == null) Modifier else Modifier.clickable(onClickLabel = "编辑 Mermaid 代码", onClick = onEdit))
            .padding(vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        renderer.Diagram(source, dark, maxWidth)
    }
}

/** 还在画，或者画不出来时的灰底提示。 */
@Composable
internal fun MermaidPlaceholder(title: String, detail: String? = null) {
    val shape = RoundedCornerShape(12.dp)
    Box(Modifier.fillMaxWidth().background(MiuixTheme.colorScheme.secondaryContainer, shape).padding(12.dp)) {
        Column {
            Text(title, color = Muted)
            detail?.let {
                Text(it, color = Muted, style = MiuixTheme.textStyles.footnote1, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
}

/** 渲染页、调用脚本和 mermaid.js 本体。[library] 可能还是 gzip 压着的。 */
internal class MermaidAssets(val html: String, val preview: String, val library: ByteArray)

@OptIn(ExperimentalResourceApi::class)
internal suspend fun loadMermaidAssets(): MermaidAssets {
    val library = try {
        Res.readBytes("files/mermaid/mermaid.min.js.gz")
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        // Android 打包资产时可能已经把 .gz 解开并去掉了后缀。
        Res.readBytes("files/mermaid/mermaid.min.js")
    }
    return MermaidAssets(
        html = Res.readBytes("files/mermaid/index.html").decodeToString(),
        preview = Res.readBytes("files/mermaid/preview.js").decodeToString(),
        library = library,
    )
}

internal fun isGzip(bytes: ByteArray): Boolean =
    bytes.size > 2 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte()

/** 图表源码当作 JSON 字符串传进脚本，不拼进代码。 */
internal fun jsStringLiteral(value: String): String = JsonPrimitive(value).toString()

/** 环境建不起来时抛出，[message] 直接显示给用户。 */
internal class MermaidUnavailable(message: String) : Exception(message)

/** 用浏览器内核跑 mermaid.js、拿回一张 PNG 的端。 */
internal interface MermaidEngine {
    /** 返回 `{"png": "..."}` 或 `{"error": "..."}`。 */
    suspend fun render(source: String, dark: Boolean, width: Int, density: Float): String

    fun reset()
}

/** 按请求缓存结果，一次只画一张。 */
internal class BitmapMermaidRenderer(
    private val engine: MermaidEngine,
    private val images: ImageCodec,
) : MermaidRenderer {
    private val results = SizedLru<MermaidRequest, MermaidResult>(
        16 * 1024 * 1024,
        sizeOf = { (it.bitmap?.let { bitmap -> bitmap.width * bitmap.height * 4 } ?: 0) + 256 },
    )
    private val mutex = Mutex()

    private suspend fun render(request: MermaidRequest): MermaidResult = mutex.withLock {
        results.get(request)?.let { return@withLock it }
        if (request.source.isBlank()) return@withLock MermaidResult(error = "图表代码为空")
        if (request.source.length > MermaidDiagramLimit) return@withLock MermaidResult(error = "图表代码过长")

        val rendered = try {
            withTimeoutOrNull(MermaidTimeoutMillis) {
                decode(engine.render(request.source, request.dark, request.width, request.density))
            }
        } catch (unavailable: MermaidUnavailable) {
            return@withLock MermaidResult(error = unavailable.message)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            MermaidResult(error = "图表渲染失败")
        }
        if (rendered == null) {
            engine.reset()
            MermaidResult(error = "图表渲染超时")
        } else {
            results.put(request, rendered)
            rendered
        }
    }

    private suspend fun decode(json: String): MermaidResult = withContext(Dispatchers.Default) {
        runCatching {
            val result = Json.parseToJsonElement(json) as JsonObject
            (result["error"] as? JsonPrimitive)?.contentOrNull?.let { return@runCatching MermaidResult(error = it) }
            val png = (result.getValue("png") as JsonPrimitive).content
            val decoded = images.decode(Base64.Mime.decode(png), maxEdge = 4096) ?: error("PNG decode failed")
            MermaidResult(bitmap = decoded.bitmap)
        }.getOrElse { MermaidResult(error = "图表图像载入失败") }
    }

    @Composable
    override fun Diagram(source: String, dark: Boolean, maxWidth: Dp) {
        val density = LocalDensity.current
        val available = with(density) { maxWidth.toPx() }.let { if (it.isFinite()) it.roundToInt() else 1600 }
            .coerceIn(1, 1600)
        val request = remember(source, dark, available, density.density) {
            MermaidRequest(source, dark, available, density.density)
        }
        var result by remember(this, request) { mutableStateOf(results.get(request)) }
        LaunchedEffect(this, request) { if (result == null) result = render(request) }

        val rendered = result
        val bitmap = rendered?.bitmap
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = "Mermaid 图表",
                modifier = Modifier.width(with(density) { bitmap.width.toDp() }.coerceAtMost(maxWidth)),
            )
        } else {
            MermaidPlaceholder(
                if (rendered == null) "正在渲染 Mermaid…" else "Mermaid 图表无法渲染",
                rendered?.error,
            )
        }
    }

    override fun close() {
        results.evictAll()
        engine.reset()
    }
}
