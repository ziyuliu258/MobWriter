package dev.mobwriter.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import dev.mobwriter.app.platform.AndroidSystemBars

@Composable
internal actual fun ThemeSystemBars(paper: Color, ink: Color) {
    AndroidSystemBars(lightBackground = paper.luminance() > 0.5f)
}
