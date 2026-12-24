package dev.mobwriter.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.window.WindowDraggableArea
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.WindowScope
import dev.mobwriter.app.platform.DesktopWindowState
import dev.mobwriter.app.platform.FrameArea
import dev.mobwriter.app.platform.WindowsFrame
import kotlin.math.roundToInt

internal val WindowsTitleBarHeight = 36.dp
internal val MacTitleBarHeight = 28.dp

private val ButtonWidth = 46.dp
private val CloseRed = Color(0xFFC42B1C)

/** 左上角红绿灯按钮占掉的宽度。 */
private val TrafficLightsWidth = 78.dp

@Composable
private fun AppTitle(modifier: Modifier) {
    BasicText("墨哺", modifier = modifier, style = TextStyle(color = DesktopWindowState.ink, fontSize = 13.sp))
}

/** Windows 自绘标题栏：应用名加三个按钮。空白处的拖动、双击、右键菜单由系统处理。 */
@Composable
internal fun WindowsTitleBar(frame: WindowsFrame, onMinimize: () -> Unit, onToggleMaximize: () -> Unit, onClose: () -> Unit) {
    var minimizeArea by remember { mutableStateOf<FrameArea?>(null) }
    var maximizeArea by remember { mutableStateOf<FrameArea?>(null) }
    var closeArea by remember { mutableStateOf<FrameArea?>(null) }
    val heightPx = with(LocalDensity.current) { WindowsTitleBarHeight.toPx() }.roundToInt()

    // 量到的位置告诉窗口过程，系统命中测试要用。
    LaunchedEffect(frame, heightPx, minimizeArea, maximizeArea, closeArea) {
        frame.update(heightPx, maximizeArea, listOfNotNull(minimizeArea, closeArea))
    }

    Row(
        Modifier.fillMaxWidth().height(WindowsTitleBarHeight).background(DesktopWindowState.paper),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppTitle(Modifier.padding(start = 14.dp))
        Box(Modifier.weight(1f))
        CaptionButton("最小化", onMinimize, { minimizeArea = it }) { color -> minimizeGlyph(color) }
        CaptionButton(
            label = if (frame.maximized) "还原" else "最大化",
            onClick = onToggleMaximize,
            placed = { maximizeArea = it },
            hovered = frame.maximizeHovered,
        ) { color -> if (frame.maximized) restoreGlyph(color) else maximizeGlyph(color) }
        CaptionButton("关闭", onClose, { closeArea = it }, hoverFill = CloseRed, hoverInk = Color.White) { color ->
            closeGlyph(color)
        }
    }
}

@Composable
private fun CaptionButton(
    label: String,
    onClick: () -> Unit,
    placed: (FrameArea) -> Unit,
    hovered: Boolean = false,
    hoverFill: Color? = null,
    hoverInk: Color? = null,
    glyph: androidx.compose.ui.graphics.drawscope.DrawScope.(Color) -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pointerOver by interaction.collectIsHoveredAsState()
    val over = hovered || pointerOver
    val ink = DesktopWindowState.ink
    val fill = if (!over) Color.Transparent else hoverFill ?: ink.copy(alpha = 0.08f)
    val color = if (over) hoverInk ?: ink else ink
    Box(
        Modifier.width(ButtonWidth).fillMaxHeight()
            .onGloballyPositioned { coordinates: LayoutCoordinates ->
                val bounds = coordinates.boundsInWindow()
                placed(FrameArea(bounds.left, bounds.top, bounds.right, bounds.bottom))
            }
            .background(fill)
            .hoverable(interaction)
            .semantics { contentDescription = label }
            .clickable(role = Role.Button, onClickLabel = label, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(10.dp)) { glyph(color) }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.minimizeGlyph(color: Color) {
    drawLine(color, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), 1.dp.toPx())
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.maximizeGlyph(color: Color) {
    drawRect(color, style = Stroke(1.dp.toPx()))
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.restoreGlyph(color: Color) {
    val step = size.width * 0.22f
    val stroke = Stroke(1.dp.toPx())
    drawRect(color, topLeft = Offset(0f, step), size = Size(size.width - step, size.height - step), style = stroke)
    drawLine(color, Offset(step, 0f), Offset(size.width, 0f), 1.dp.toPx())
    drawLine(color, Offset(size.width, 0f), Offset(size.width, size.height - step), 1.dp.toPx())
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.closeGlyph(color: Color) {
    drawLine(color, Offset(0f, 0f), Offset(size.width, size.height), 1.dp.toPx())
    drawLine(color, Offset(size.width, 0f), Offset(0f, size.height), 1.dp.toPx())
}

/** macOS 保留红绿灯按钮，这一条只放应用名，负责拖动和双击缩放。 */
@Composable
internal fun WindowScope.MacTitleBar(onToggleMaximize: () -> Unit) {
    WindowDraggableArea {
        Box(
            Modifier.fillMaxWidth().height(MacTitleBarHeight).background(DesktopWindowState.paper)
                .pointerInput(onToggleMaximize) { detectTapGestures(onDoubleTap = { onToggleMaximize() }) },
            contentAlignment = Alignment.CenterStart,
        ) {
            AppTitle(Modifier.padding(start = TrafficLightsWidth))
        }
    }
}
