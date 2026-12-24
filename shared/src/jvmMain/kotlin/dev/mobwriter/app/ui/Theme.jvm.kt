package dev.mobwriter.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import dev.mobwriter.app.platform.DesktopWindowState

/** 把主题的颜色交给自绘标题栏。 */
@Composable
internal actual fun ThemeSystemBars(paper: Color, ink: Color) {
    SideEffect {
        DesktopWindowState.paper = paper
        DesktopWindowState.ink = ink
    }
}
