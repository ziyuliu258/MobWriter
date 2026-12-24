package dev.mobwriter.desktop

import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.WindowState
import dev.mobwriter.app.platform.AppPlatform
import java.awt.GraphicsEnvironment
import java.awt.Rectangle
import kotlin.math.roundToLong

internal const val MinWindowWidth = 400
internal const val MinWindowHeight = 600
private const val DefaultWidth = 1280L
private const val DefaultHeight = 800L

/** 窗口的大小、位置和最大化状态。位置和大小记的是还原状态下的值。 */
internal class WindowMemory(platform: AppPlatform) {
    private val prefs = platform.preferences("mobwriter.window")

    val maximized: Boolean get() = prefs.boolean("maximized")

    /** 先按还原状态摆好；要不要最大化由调用方在窗口准备好之后决定。 */
    fun restore(): WindowState {
        val width = prefs.long("width", DefaultWidth).coerceAtLeast(MinWindowWidth.toLong()).toInt()
        val height = prefs.long("height", DefaultHeight).coerceAtLeast(MinWindowHeight.toLong()).toInt()
        val keys = prefs.keys
        val position = if ("x" in keys && "y" in keys) {
            val x = prefs.long("x").toInt()
            val y = prefs.long("y").toInt()
            if (onScreen(x, y, width)) WindowPosition.Absolute(x.dp, y.dp) else null
        } else {
            null
        }
        return WindowState(
            position = position ?: WindowPosition(Alignment.Center),
            size = DpSize(width.dp, height.dp),
        )
    }

    /** 上次的显示器可能已经拔掉了：标题栏那一条至少要有一段能抓得到。 */
    private fun onScreen(x: Int, y: Int, width: Int): Boolean {
        val strip = Rectangle(x, y, width, 36)
        return runCatching {
            GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices.any { device ->
                val visible = device.defaultConfiguration.bounds.intersection(strip)
                visible.width >= 100 && visible.height >= 20
            }
        }.getOrDefault(false)
    }

    fun save(state: WindowState) {
        if (state.isMinimized) return
        val placement = state.placement
        val position = state.position
        val size = state.size
        runCatching {
            prefs.edit {
                put("maximized", placement == WindowPlacement.Maximized)
                if (placement == WindowPlacement.Floating && position is WindowPosition.Absolute) {
                    put("x", position.x.value.roundToLong())
                    put("y", position.y.value.roundToLong())
                    put("width", size.width.value.roundToLong())
                    put("height", size.height.value.roundToLong())
                }
            }
        }
    }
}
