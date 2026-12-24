package dev.mobwriter.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.FitScreen
import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.material.icons.outlined.Screenshot
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.Canvas as BitmapCanvas
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.mobwriter.app.core.IoDispatcher
import dev.mobwriter.app.core.model.Block
import dev.mobwriter.app.core.net.PublicUrls
import dev.mobwriter.app.platform.ImageCodec
import dev.mobwriter.app.platform.LocalPlatform
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import kotlin.math.roundToInt
import kotlin.time.Clock

internal data class DecodedEditorImage(val bitmap: ImageBitmap, val aspectRatio: Float, val mimeType: String)

/** 查看器弹层铺满屏幕；Android 上还要让内容伸到系统栏下面。 */
internal expect fun viewerDialogProperties(): DialogProperties

/** 查看器顶上要让开的高度：桌面自绘标题栏那一条归系统处理点击，按钮不能压在上面。 */
internal expect val viewerTopInset: Dp

/** 保存成功的提示，各端存的位置不一样。 */
internal expect val savedImageMessage: String

internal data class EditorImageSelection(
    val source: EditorImageSource,
    val caption: String,
    val preview: DecodedEditorImage,
)

@Composable
internal fun EditorImageFigure(
    image: Block.Image,
    postPath: String?,
    cache: EditorImageCache,
    body: TextStyle,
    onOpen: (EditorImageSelection) -> Unit,
    onCaptionChange: ((String) -> Unit)? = null,
) {
    val blocked = PublicUrls.cleartextBlocked(image.src)
    val source = if (blocked) null else cache.source(image, postPath)
    var preview by remember(cache, source) { mutableStateOf(cache.preview(source)) }
    var loading by remember(cache, source) { mutableStateOf(source != null && preview == null) }
    LaunchedEffect(cache, source) {
        if (source != null && preview == null) preview = cache.loadPreview(source)
        loading = false
    }

    val captionStyle = body.copy(fontSize = body.fontSize * 0.82f, color = Muted, textAlign = TextAlign.Center)
    val focus = LocalFocusManager.current
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        val decoded = preview
        if (decoded == null) {
            Text(
                when {
                    blocked -> "图片需使用 HTTPS，明文 HTTP 无法加载"
                    loading -> "正在加载图片…"
                    else -> "图片加载失败"
                },
                style = captionStyle,
                modifier = Modifier.padding(vertical = 20.dp),
            )
        } else {
            Image(
                bitmap = decoded.bitmap,
                contentDescription = image.alt.ifBlank { "图片" },
                modifier = Modifier.widthIn(max = 440.dp * decoded.aspectRatio)
                    .aspectRatio(decoded.aspectRatio)
                    .clickable(onClickLabel = "打开图片预览") {
                        focus.clearFocus()
                        source?.let { onOpen(EditorImageSelection(it, image.alt, decoded)) }
                    },
            )
        }

        val captionModifier = Modifier.fillMaxWidth().padding(top = 8.dp)
        if (onCaptionChange != null) {
            BasicTextField(
                value = image.alt,
                onValueChange = { onCaptionChange(it.replace('\r', ' ').replace('\n', ' ')) },
                modifier = captionModifier.semantics { contentDescription = "图注" },
                textStyle = captionStyle,
                cursorBrush = SolidColor(Cinnabar),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                decorationBox = { inner ->
                    if (image.alt.isEmpty()) Text("添加图注", style = captionStyle, modifier = Modifier.fillMaxWidth())
                    inner()
                },
            )
        } else if (image.alt.isNotBlank()) {
            Text(image.alt, style = captionStyle, modifier = captionModifier)
        }
    }
}

private val ViewerBackground = Color(0xFF121212)
private const val ViewerMaxZoom = 8f

@Composable
internal fun EditorImageViewer(
    selection: EditorImageSelection,
    cache: EditorImageCache,
    onDismiss: () -> Unit,
) {
    var detail by remember(selection) { mutableStateOf<ViewerDetail?>(null) }
    LaunchedEffect(selection, cache) {
        detail = cache.loadViewer(selection.source)
    }

    val image = detail?.decoded ?: selection.preview
    val caption = selection.caption
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    val fitted = remember(viewport, image.aspectRatio) {
        val width = minOf(viewport.width.toFloat(), viewport.height * image.aspectRatio)
        Size(width, width / image.aspectRatio)
    }
    val viewportCenter = Offset(viewport.width / 2f, viewport.height / 2f)
    var transform by remember(fitted, viewport) { mutableStateOf(ImageTransform()) }
    val platform = LocalPlatform.current
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }

    fun save(fileName: String, mimeType: String, bytes: () -> ByteArray?) {
        saving = true
        scope.launch {
            val success = withContext(IoDispatcher) {
                runCatching { platform.saveImage(fileName, mimeType, checkNotNull(bytes())) }.isSuccess
            }
            saving = false
            platform.toast(if (success) savedImageMessage else "保存失败，请重试")
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = viewerDialogProperties(),
    ) {
        platform.SystemBars(lightBackground = false)
        Column(Modifier.fillMaxSize().background(ViewerBackground).windowInsetsPadding(WindowInsets.safeDrawing).padding(top = viewerTopInset)) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                ViewerButton("关闭图片预览", onDismiss) { Icon(Icons.Outlined.Close, "关闭图片预览") }
                Row {
                    ViewerButton("恢复适屏", { transform = ImageTransform() }, transform.scale > 1f) {
                        Icon(Icons.Outlined.FitScreen, "恢复适屏")
                    }
                    ViewerButton("保存当前画面", enabled = !saving && viewport != IntSize.Zero, onClick = {
                        val size = viewport
                        val visible = transform
                        save("MobWriter-view-${Clock.System.now().toEpochMilliseconds()}.png", "image/png") {
                            platform.images.encodePng(capture(image.bitmap, size, fitted, viewportCenter, visible))
                        }
                    }) { Icon(Icons.Outlined.Screenshot, "保存当前画面") }
                    val bytes = detail?.original
                    ViewerButton("保存原图", enabled = !saving && bytes != null, onClick = {
                        if (bytes != null) {
                            val extension = extensionFor(image.mimeType)
                            save("MobWriter-${Clock.System.now().toEpochMilliseconds()}.$extension", image.mimeType) { bytes }
                        }
                    }) { Icon(Icons.Outlined.SaveAlt, "保存原图") }
                }
            }
            Canvas(
                Modifier.fillMaxWidth().weight(1f).clipToBounds().onSizeChanged { viewport = it }
                    .semantics { contentDescription = caption.ifBlank { "图片预览" } }
                    .pointerInput(fitted, viewport) {
                        detectTransformGestures { centroid, pan, zoom, _ ->
                            transform = transform.zoomBy(zoom, centroid - viewportCenter, pan, fitted, viewportCenter)
                        }
                    }
                    .pointerInput(fitted, viewport) {
                        detectTapGestures(onDoubleTap = { position ->
                            transform = if (transform.scale > 1f) ImageTransform() else {
                                transform.zoomBy(2.5f, position - viewportCenter, Offset.Zero, fitted, viewportCenter)
                            }
                        })
                    },
            ) {
                val bounds = imageBounds(fitted, viewportCenter, transform)
                if (bounds.width > 0f && bounds.height > 0f) {
                    withTransform({
                        translate(bounds.left, bounds.top)
                        scale(bounds.width / image.bitmap.width, bounds.height / image.bitmap.height, pivot = Offset.Zero)
                    }) {
                        drawImage(image.bitmap)
                    }
                }
            }
        }
    }
}

@Composable
private fun ViewerButton(label: String, onClick: () -> Unit, enabled: Boolean = true, icon: @Composable () -> Unit) {
    AppIconButton(label, onClick, enabled = enabled, tint = Color.White, icon = icon)
}

private data class ImageTransform(val scale: Float = 1f, val offset: Offset = Offset.Zero) {
    fun zoomBy(zoom: Float, anchor: Offset, pan: Offset, fitted: Size, viewportCenter: Offset): ImageTransform {
        val next = (scale * zoom).coerceIn(1f, ViewerMaxZoom)
        val offset = anchor + (offset - anchor) * (next / scale) + pan
        val maxX = (fitted.width * next / 2f - viewportCenter.x).coerceAtLeast(0f)
        val maxY = (fitted.height * next / 2f - viewportCenter.y).coerceAtLeast(0f)
        return ImageTransform(next, Offset(offset.x.coerceIn(-maxX, maxX), offset.y.coerceIn(-maxY, maxY)))
    }
}

/** 缩放、拖动之后图片在查看区里占的矩形。 */
private fun imageBounds(fitted: Size, center: Offset, transform: ImageTransform): Rect {
    val position = center + transform.offset
    val halfWidth = fitted.width * transform.scale / 2f
    val halfHeight = fitted.height * transform.scale / 2f
    return Rect(position.x - halfWidth, position.y - halfHeight, position.x + halfWidth, position.y + halfHeight)
}

/** 把查看区现在的样子画进一张和它一样大的图。 */
private fun capture(image: ImageBitmap, size: IntSize, fitted: Size, center: Offset, transform: ImageTransform): ImageBitmap {
    val target = ImageBitmap(size.width, size.height)
    val canvas = BitmapCanvas(target)
    canvas.drawRect(Rect(0f, 0f, size.width.toFloat(), size.height.toFloat()), Paint().apply { color = ViewerBackground })
    val bounds = imageBounds(fitted, center, transform)
    canvas.drawImageRect(
        image = image,
        dstOffset = IntOffset(bounds.left.roundToInt(), bounds.top.roundToInt()),
        dstSize = IntSize(bounds.width.roundToInt(), bounds.height.roundToInt()),
        paint = Paint().apply { filterQuality = FilterQuality.Low },
    )
    return target
}

private fun extensionFor(mimeType: String): String = when (mimeType) {
    "image/jpeg" -> "jpg"
    "image/png" -> "png"
    "image/webp" -> "webp"
    "image/gif" -> "gif"
    "image/bmp", "image/x-ms-bmp" -> "bmp"
    "image/heic" -> "heic"
    "image/heif" -> "heif"
    "image/avif" -> "avif"
    "image/x-icon" -> "ico"
    else -> "img"
}

internal fun decodeImage(images: ImageCodec, bytes: ByteArray, maxSide: Int): DecodedEditorImage? {
    val decoded = images.decode(bytes, maxEdge = maxSide, maxPixels = 8_000_000L) ?: return null
    return DecodedEditorImage(decoded.bitmap, decoded.width.toFloat() / decoded.height, decoded.mimeType)
}
