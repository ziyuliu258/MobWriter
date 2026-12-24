package dev.mobwriter.app.ui

import androidx.compose.ui.window.DialogProperties
import dev.mobwriter.app.platform.newLock

internal actual fun newCacheGuard(): CacheGuard = object : CacheGuard {
    private val lock = newLock()
    override fun <T> run(block: () -> T): T = lock.withLock(block)
}

internal actual fun viewerDialogProperties(): DialogProperties = DialogProperties(usePlatformDefaultWidth = false)
