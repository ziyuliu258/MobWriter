package dev.mobwriter.app.ui

import androidx.compose.ui.unit.Dp
import dev.mobwriter.app.platform.DesktopWindowState

internal actual val savedImageMessage: String = "已保存到下载目录"

internal actual val viewerTopInset: Dp get() = DesktopWindowState.titleBarHeight
