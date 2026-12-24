package dev.mobwriter.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.ClickableText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.hrm.latex.parser.LatexParser
import com.hrm.latex.parser.model.LatexNode
import com.hrm.latex.renderer.Latex
import com.hrm.latex.renderer.measure.LatexMeasurerState
import com.hrm.latex.renderer.measure.rememberLatexMeasurer
import com.hrm.latex.renderer.model.LatexConfig
import com.hrm.latex.renderer.model.LatexTheme
import dev.mobwriter.app.core.markdown.InlineKind
import dev.mobwriter.app.core.markdown.InlineMarkup
import dev.mobwriter.app.core.markdown.Presented
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 公式相对正文字号取 1.21 倍。Typora 和 MarkText 都用这个比例，
 * 让数学字体的 x 高和正文字母对齐，而不是另定一个像素值。
 */
private const val MathEmScale = 1.21f

/** 超过这些界限的公式不交给排版库，直接显示源码：深层嵌套会在排版时爆栈。 */
internal const val FormulaMaxLength = 4_000
internal const val FormulaMaxDepth = 48

private const val FormulaCheckedEntries = 256

private val EnvironmentPattern = Regex("""\\(begin|end)\{([^}]*)\}""")

/** 花括号、`\left`、`\begin` 的嵌套层数，和连续的控制词（`\sqrt\sqrt…`）个数，任一超限即为过深。 */
internal fun formulaTooComplex(tex: String): Boolean {
    if (tex.length > FormulaMaxLength) return true
    var braces = 0
    var scopes = 0
    var chain = 0
    var index = 0
    while (index < tex.length) {
        val char = tex[index]
        if (char == '\\') {
            var end = index + 1
            while (end < tex.length && tex[end].isLetter()) end++
            val word = tex.substring(index + 1, end)
            if (word.isEmpty()) {
                chain = 0
                index += 2
                continue
            }
            if (word == "left" || word == "begin") scopes++
            if (word == "right" || word == "end") scopes--
            chain++
            if (scopes > FormulaMaxDepth || chain > FormulaMaxDepth) return true
            index = end
            continue
        }
        if (char == '{') braces++
        if (char == '}') braces--
        if (braces > FormulaMaxDepth) return true
        if (!char.isWhitespace()) chain = 0
        index++
    }
    return false
}

private fun environmentsBalanced(tex: String): Boolean {
    val open = ArrayList<String>()
    for (match in EnvironmentPattern.findAll(tex)) {
        val name = match.groupValues[2]
        if (match.groupValues[1] == "begin") open.add(name)
        else if (open.removeLastOrNull() != name) return false
    }
    return open.isEmpty()
}

private fun LatexNode.hasUnrenderable(depth: Int = 0): Boolean =
    this is LatexNode.Command || this is LatexNode.Error ||
        (depth < 64 && children().any { it.hasUnrenderable(depth + 1) })

/** 解析无错误、没有不认识的命令时才排版。 */
internal fun formulaRenderable(tex: String): Boolean =
    tex.isNotBlank() && !formulaTooComplex(tex) && environmentsBalanced(tex) && runCatching {
        val parsed = LatexParser().parseWithDiagnostics(tex)
        parsed.errors.isEmpty() && !parsed.document.hasUnrenderable()
    }.getOrDefault(false)

/** 量好尺寸、可以直接画的公式。[source] 是公式源码，[rendered] 是交给排版库的写法。 */
internal class FormulaBox(
    val source: String,
    val rendered: String,
    val widthPx: Int,
    val heightPx: Int,
    val baselinePx: Int,
)

/** 记住哪些公式能排版，滑动时不重复解析。 */
class FormulaBoard {
    private val checked = LinkedHashMap<String, Boolean>()

    private fun renderable(source: String): Boolean = checked[source] ?: formulaRenderable(source).also { result ->
        if (checked.size >= FormulaCheckedEntries) checked.remove(checked.keys.first())
        checked[source] = result
    }

    /** 不能排版时返回 null，调用方显示源码。 */
    internal fun box(source: String, inline: Boolean, measurer: LatexMeasurerState, config: LatexConfig): FormulaBox? {
        if (!renderable(source)) return null
        val rendered = if (inline) "\\textstyle $source" else source
        val measured = runCatching { measurer.measure(rendered, config, false) }.getOrNull() ?: return null
        val width = ceil(measured.widthPx).toInt().coerceAtLeast(1)
        val height = ceil(measured.heightPx).toInt().coerceAtLeast(1)
        return FormulaBox(source, rendered, width, height, measured.baselinePx.roundToInt().coerceIn(0, height))
    }
}

@Composable
private fun rememberMathConfig(style: TextStyle): LatexConfig {
    val base: TextUnit = if (style.fontSize == TextUnit.Unspecified) 17.sp else style.fontSize
    val color = if (style.color == Color.Unspecified) Ink else style.color
    return remember(base, color) {
        LatexConfig(
            fontSize = base * MathEmScale,
            theme = LatexTheme.light(color = color, backgroundColor = Color.Transparent),
        )
    }
}

@Composable
fun rememberFormulaBoard(): FormulaBoard = remember { FormulaBoard() }

@Composable
private fun FormulaCanvas(box: FormulaBox, config: LatexConfig) {
    val density = LocalDensity.current
    Box(
        Modifier
            .size(with(density) { box.widthPx.toDp() }, with(density) { box.heightPx.toDp() })
            .semantics { contentDescription = box.source },
    ) {
        Latex(box.rendered, config = config, isDarkTheme = false)
    }
}

@Composable
fun FormulaImage(
    latex: String,
    display: Boolean,
    board: FormulaBoard,
    style: TextStyle,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val config = rememberMathConfig(style)
    val measurer = rememberLatexMeasurer(config)
    val source = latex.trim()
    val box = remember(source, display, measurer, config, board) {
        board.box(source, inline = !display, measurer, config)
    }
    BoxWithConstraints(
        modifier.padding(vertical = if (display) 8.dp else 0.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (box != null) {
            val maxPx = with(density) { maxWidth.toPx() }
            val overflows = maxPx.isFinite() && maxPx > 0f && box.widthPx > maxPx + 1f
            if (overflows) {
                OverflowFormula(box, config, Modifier.fillMaxWidth())
            } else {
                FormulaCanvas(box, config)
            }
        } else if (latex.isNotBlank()) {
            top.yukonga.miuix.kmp.basic.Text(
                latex,
                style = style.copy(fontFamily = FontFamily.Monospace, color = Moss),
            )
        }
    }
}

/**
 * 只有公式本身横向滚动，停在左右两端。垂直方向不消费，文章仍可上下滑。
 * 右侧淡出表示后面还有内容；滑到尽头后淡出消失。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun OverflowFormula(
    box: FormulaBox,
    config: LatexConfig,
    modifier: Modifier,
) {
    val scroll = rememberScrollState()
    val background = Paper
    val moreOnRight = scroll.maxValue > 0 && scroll.value < scroll.maxValue
    val holdHorizontal = remember {
        object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
                Offset(available.x, 0f)
        }
    }
    Box(
        modifier
            .clipToBounds()
            .nestedScroll(holdHorizontal)
            .drawWithContent {
                drawContent()
                if (!moreOnRight) return@drawWithContent
                val fade = 22.dp.toPx()
                drawRect(
                    brush = Brush.horizontalGradient(
                        colors = listOf(background.copy(alpha = 0f), background.copy(alpha = 0.62f)),
                        startX = size.width - fade,
                        endX = size.width,
                    ),
                    topLeft = Offset(size.width - fade, 0f),
                    size = Size(fade, size.height),
                )
            },
    ) {
        CompositionLocalProvider(
            LocalOverscrollFactory provides null,
            LocalLayoutDirection provides LayoutDirection.Ltr,
        ) {
            Box(Modifier.horizontalScroll(scroll)) {
                FormulaCanvas(box, config)
            }
        }
    }
}

/** 轻点进入编辑。横向或纵向滑过触摸阈值都不当作点击，避免滑动公式时误进源码。 */
internal fun Modifier.tapToEdit(onTap: () -> Unit): Modifier = pointerInput(onTap) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val start = down.position
        val pointer = down.id
        val slop = viewConfiguration.touchSlop
        var tap = true
        while (true) {
            val event = awaitPointerEvent()
            val change = event.changes.firstOrNull { it.id == pointer } ?: return@awaitEachGesture
            if ((change.position - start).getDistance() > slop || change.isConsumed) tap = false
            if (change.changedToUp()) {
                if (tap) onTap()
                return@awaitEachGesture
            }
        }
    }
}

@Composable
fun InlineRich(
    markdown: String,
    style: TextStyle,
    board: FormulaBoard,
    onLink: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val accent = Cinnabar
    val secondary = Moss
    val presented = remember(markdown) { InlineMarkup.present(markdown) }
    val annotated = remember(presented, accent, secondary) { presentText(presented, accent, secondary) }
    val parts = remember(presented, annotated) { splitInline(presented, annotated) }
    if (parts.none { it is InlinePiece.Math }) {
        ClickableText(annotated, modifier = modifier, style = style, onClick = { offset ->
            annotated.getStringAnnotations("link", offset, offset).firstOrNull()?.let { onLink(it.item) }
        })
        return
    }
    val density = LocalDensity.current
    val config = rememberMathConfig(style)
    val mathMeasurer = rememberLatexMeasurer(config)
    val formulas = remember(parts) { parts.mapNotNull { (it as? InlinePiece.Math)?.latex?.trim() }.filter { it.isNotEmpty() }.distinct() }
    val boxes = remember(formulas, mathMeasurer, config, board) {
        formulas.mapNotNull { latex -> board.box(latex, inline = true, mathMeasurer, config)?.let { latex to it } }.toMap()
    }
    val sourceStyle = SpanStyle(fontFamily = FontFamily.Monospace, color = secondary)
    val measurer = rememberTextMeasurer()
    val flowStyle = style.copy(
        lineHeightStyle = LineHeightStyle(
            alignment = LineHeightStyle.Alignment.Proportional,
            trim = LineHeightStyle.Trim.None,
        ),
    )
    val hits = remember { HitList() }
    SubcomposeLayout(
        modifier.pointerInput(onLink) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val up = waitForUpOrCancellation() ?: return@awaitEachGesture
                val href = hits.find(down.position.x, down.position.y)
                if (href != null) {
                    down.consume()
                    up.consume()
                    onLink(href)
                }
            }
        },
    ) { constraints ->
        val maxWidth = if (constraints.hasBoundedWidth) constraints.maxWidth else with(density) { 360.dp.roundToPx() }
        val probe = measurer.measure(AnnotatedString("国"), style = flowStyle)
        val refAscent = probe.firstBaseline.roundToInt().coerceAtLeast(1)
        val refDescent = (probe.size.height - probe.firstBaseline).roundToInt().coerceAtLeast(1)
        val slots = mutableListOf<Slot>()
        hits.clear()
        var x = 0
        var y = 0
        val line = mutableListOf<Slot>()

        fun closeLine() {
            if (line.isEmpty()) return
            val ascent = maxOf(refAscent, line.maxOf { it.ascent })
            val descent = maxOf(refDescent, line.maxOf { it.descent })
            val baseline = y + ascent
            line.forEach { slot ->
                slots += slot.copy(top = baseline - slot.ascent)
            }
            y += ascent + descent
            x = 0
            line.clear()
        }

        fun addSlot(slot: Slot) {
            if (x > 0 && x + slot.width > maxWidth) closeLine()
            line += slot.copy(left = x)
            x += slot.width
        }

        fun takeText(annotated: AnnotatedString) {
            var rest = annotated
            var guard = 0
            while (rest.isNotEmpty() && guard++ < rest.length + 2) {
                if (x > 0 && maxWidth - x < refAscent) closeLine()
                val room = (maxWidth - x).coerceAtLeast(1)
                val layout = measurer.measure(
                    rest,
                    style = flowStyle,
                    overflow = TextOverflow.Clip,
                    softWrap = true,
                    constraints = Constraints(maxWidth = room),
                )
                if (layout.lineCount <= 1) {
                    val width = layout.size.width.coerceAtLeast(0)
                    addSlot(textSlot(rest, layout, width))
                    break
                }
                val visible = layout.getLineEnd(0, true).coerceIn(0, rest.length)
                val rawConsumed = layout.getLineEnd(0, false).coerceIn(0, rest.length)
                val consumed = if (rawConsumed > visible) rawConsumed else visible.coerceAtLeast(1)
                if (visible == 0) {
                    closeLine()
                    rest = rest.subSequence(consumed.coerceAtMost(rest.length), rest.length)
                    continue
                }
                val slice = rest.subSequence(0, visible)
                val sliceLayout = measurer.measure(
                    slice,
                    style = flowStyle,
                    overflow = TextOverflow.Clip,
                    softWrap = false,
                    maxLines = 1,
                    constraints = Constraints(maxWidth = room + 8),
                )
                addSlot(textSlot(slice, sliceLayout, sliceLayout.size.width.coerceAtMost(room + 8)))
                closeLine()
                rest = rest.subSequence(consumed.coerceAtMost(rest.length), rest.length)
            }
        }

        parts.forEach { part ->
            when (part) {
                is InlinePiece.Text -> takeText(part.text)
                is InlinePiece.Math -> {
                    val source = part.latex.trim()
                    val box = boxes[source]
                    if (box == null) {
                        // 排不了版的公式显示源码
                        if (source.isNotEmpty()) takeText(AnnotatedString(source, sourceStyle))
                    } else if (box.widthPx > maxWidth && maxWidth > 0) {
                        if (x > 0) closeLine()
                        addSlot(
                            Slot(
                                width = maxWidth,
                                ascent = box.baselinePx,
                                descent = (box.heightPx - box.baselinePx).coerceAtLeast(0),
                                formula = box,
                                scrolls = true,
                            ),
                        )
                        closeLine()
                    } else {
                        addSlot(
                            Slot(
                                width = box.widthPx,
                                ascent = box.baselinePx,
                                descent = (box.heightPx - box.baselinePx).coerceAtLeast(0),
                                formula = box,
                            ),
                        )
                    }
                }
            }
        }
        closeLine()
        val height = y.coerceAtLeast(refAscent + refDescent)
        val width = maxWidth.coerceAtLeast(constraints.minWidth)
        val placeables = slots.mapIndexed { index, slot ->
            val placeable = subcompose(index) {
                val formula = slot.formula
                if (formula != null && slot.scrolls) {
                    OverflowFormula(formula, config, Modifier.fillMaxWidth())
                } else if (formula != null) {
                    FormulaCanvas(formula, config)
                } else if (slot.text != null) {
                    BasicText(
                        text = slot.text,
                        style = flowStyle,
                        overflow = TextOverflow.Clip,
                        softWrap = false,
                        maxLines = 1,
                    )
                }
            }.firstOrNull()?.measure(
                Constraints(
                    maxWidth = slot.width.coerceAtLeast(1) + if (slot.formula == null) 8 else 0,
                    maxHeight = if (slot.scrolls) {
                        Constraints.Infinity
                    } else {
                        (slot.ascent + slot.descent).coerceAtLeast(1)
                    },
                ),
            )
            placeable to slot
        }
        layout(width, height) {
            placeables.forEach { (placeable, slot) ->
                if (placeable == null) return@forEach
                val top = slot.top
                placeable.place(slot.left, top)
                val text = slot.text
                val layout = slot.layout
                if (text != null && layout != null) {
                    recordLinks(hits, text, layout, slot.left.toFloat(), top.toFloat())
                }
            }
        }
    }
}

private fun textSlot(text: AnnotatedString, layout: TextLayoutResult, width: Int): Slot {
    val ascent = layout.firstBaseline.roundToInt().coerceAtLeast(0)
    val descent = (layout.size.height - layout.firstBaseline).roundToInt().coerceAtLeast(0)
    return Slot(width = width.coerceAtLeast(1), ascent = ascent, descent = descent, text = text, layout = layout)
}

private class Slot(
    val width: Int,
    val ascent: Int,
    val descent: Int,
    val left: Int = 0,
    val top: Int = 0,
    val text: AnnotatedString? = null,
    val layout: TextLayoutResult? = null,
    val formula: FormulaBox? = null,
    val scrolls: Boolean = false,
) {
    fun copy(left: Int = this.left, top: Int = this.top) = Slot(
        width, ascent, descent, left, top, text, layout, formula, scrolls,
    )
}

private class Hit(val left: Float, val top: Float, val right: Float, val bottom: Float, val href: String)

private class HitList {
    private val hits = mutableListOf<Hit>()
    fun clear() = hits.clear()
    fun add(hit: Hit) { hits += hit }
    fun find(x: Float, y: Float): String? = hits.firstOrNull { x >= it.left && x <= it.right && y >= it.top && y <= it.bottom }?.href
}

private fun recordLinks(hits: HitList, text: AnnotatedString, layout: TextLayoutResult, x: Float, y: Float) {
    text.getStringAnnotations("link", 0, text.length).forEach { ann ->
        if (ann.end <= ann.start) return@forEach
        var left = Float.POSITIVE_INFINITY
        var top = Float.POSITIVE_INFINITY
        var right = Float.NEGATIVE_INFINITY
        var bottom = Float.NEGATIVE_INFINITY
        var index = ann.start
        while (index < ann.end && index < text.length) {
            val box = layout.getBoundingBox(index)
            left = min(left, box.left)
            top = min(top, box.top)
            right = maxOf(right, box.right)
            bottom = maxOf(bottom, box.bottom)
            index++
        }
        if (left < right) hits.add(Hit(x + left, y + top, x + right, y + bottom, ann.item))
    }
}

private fun presentText(presented: Presented, accent: Color, secondary: Color): AnnotatedString {
    return buildAnnotatedString {
        append(presented.text)
        presented.spans.forEach { span ->
            if (!span.href.isNullOrBlank()) {
                val href = span.href
                if (href != null) addStringAnnotation("link", href, span.start, span.end)
            }
            addStyle(linkStyle(span.kind, accent, secondary), span.start, span.end)
        }
    }
}

private fun linkStyle(kind: InlineKind, accent: Color, secondary: Color): SpanStyle = when (kind) {
    InlineKind.Bold -> SpanStyle(fontWeight = FontWeight.SemiBold)
    InlineKind.Italic -> SpanStyle(fontStyle = FontStyle.Italic)
    InlineKind.Strike -> SpanStyle(textDecoration = TextDecoration.LineThrough)
    InlineKind.Underline -> SpanStyle(textDecoration = TextDecoration.Underline)
    InlineKind.Highlight -> SpanStyle(background = accent.copy(alpha = 0.18f))
    InlineKind.Small -> SpanStyle(fontSize = 0.8.em)
    InlineKind.Subscript -> SpanStyle(fontSize = 0.75.em, baselineShift = BaselineShift.Subscript)
    InlineKind.Superscript -> SpanStyle(fontSize = 0.75.em, baselineShift = BaselineShift.Superscript)
    InlineKind.Code -> SpanStyle(fontFamily = FontFamily.Monospace, background = accent.copy(alpha = 0.12f))
    InlineKind.Link -> SpanStyle(color = accent, textDecoration = TextDecoration.Underline)
    InlineKind.Math -> SpanStyle(fontFamily = FontFamily.Monospace, color = secondary)
}

private sealed interface InlinePiece {
    data class Text(val text: AnnotatedString) : InlinePiece
    data class Math(val latex: String) : InlinePiece
}

private fun splitInline(presented: Presented, annotated: AnnotatedString): List<InlinePiece> = buildList {
    var cursor = 0
    for (math in presented.spans.filter { it.kind == InlineKind.Math }) {
        if (cursor < math.start) add(InlinePiece.Text(annotated.subSequence(cursor, math.start)))
        add(InlinePiece.Math(presented.text.substring(math.start, math.end)))
        cursor = math.end
    }
    if (cursor < annotated.length) add(InlinePiece.Text(annotated.subSequence(cursor, annotated.length)))
}
