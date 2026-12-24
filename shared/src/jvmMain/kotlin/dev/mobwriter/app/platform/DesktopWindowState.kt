package dev.mobwriter.app.platform

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.io.File

/** 桌面窗口和界面之间共享的几样：主题当前的纸色、墨色，以及自绘标题栏占掉的高度。 */
object DesktopWindowState {
    var paper by mutableStateOf(Color(0xFFF8F7F3))
    var ink by mutableStateOf(Color(0xFF1F1E1B))

    /** 用系统标题栏时为 0。 */
    var titleBarHeight by mutableStateOf<Dp>(0.dp)
}

/** 偏好、草稿和文稿所在的目录。单实例锁也放在这里。 */
fun mobWriterDataDirectory(): File = desktopDataDirectory()
