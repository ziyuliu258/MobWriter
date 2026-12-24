package dev.mobwriter.app.ui

import androidx.compose.runtime.Composable
import dev.mobwriter.app.platform.LocalPlatform
import dev.mobwriter.app.platform.WindowSnapshot

/**
 * 在**被盖住的那个窗口**里调用（不是弹层里）：[capture] 变成 true 时截一次，变回 false 时丢掉。
 * 截不到（桌面、iOS、Web）返回 null，调用方保持面板不透明。
 */
@Composable
fun rememberWindowSnapshot(capture: Boolean): WindowSnapshot? = LocalPlatform.current.rememberWindowSnapshot(capture)
