package dev.mobwriter.app.ui

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties

internal actual fun newCacheGuard(): CacheGuard = object : CacheGuard {
    override fun <T> run(block: () -> T): T = synchronized(this) { block() }
}

internal actual fun viewerDialogProperties(): DialogProperties =
    DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)

internal actual val savedImageMessage: String = "已保存到相册"

internal actual val viewerTopInset: Dp = 0.dp
