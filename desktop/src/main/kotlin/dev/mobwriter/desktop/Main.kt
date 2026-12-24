package dev.mobwriter.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.FrameWindowScope
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowState
import androidx.compose.ui.window.application
import dev.mobwriter.app.platform.BuildInfo
import dev.mobwriter.app.platform.DesktopPlatform
import dev.mobwriter.app.platform.DesktopWindowState
import dev.mobwriter.app.platform.ToastOverlay
import dev.mobwriter.app.platform.WindowsFrame
import dev.mobwriter.app.platform.mobWriterDataDirectory
import dev.mobwriter.app.ui.MobWriterApp
import dev.mobwriter.app.ui.finishAuthorization
import java.awt.Desktop
import java.awt.Dimension
import javax.swing.JOptionPane
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** 更新源只从启动参数或环境变量读，默认没有。 */
private fun setting(property: String, environment: String): String =
    (System.getProperty(property) ?: System.getenv(environment)).orEmpty().trim()

/** 窗口过程的回调挂在这里，和进程一样长。 */
private var windowsFrame: WindowsFrame? = null

fun main(args: Array<String>) {
    val link = args.firstOrNull { it.startsWith("mobwriter://") }
    // 要在创建平台实现之前拿锁：之后就会往数据目录写东西。
    val instance = when (val claim = SingleInstance.claim(mobWriterDataDirectory(), link)) {
        is SingleInstance.Claim.Primary -> claim.instance
        SingleInstance.Claim.Forwarded -> return
        SingleInstance.Claim.Busy -> {
            JOptionPane.showMessageDialog(null, "墨哺已经在运行。", "墨哺", JOptionPane.INFORMATION_MESSAGE)
            return
        }
    }

    val messages = Channel<String>(Channel.UNLIMITED)
    link?.let { messages.trySend(it) }
    instance.listen { messages.trySend(it) }
    // macOS 不走命令行参数，链接经系统事件送来。
    runCatching {
        if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.APP_OPEN_URI)) {
            Desktop.getDesktop().setOpenURIHandler { event -> messages.trySend(event.uri.toString()) }
        }
    }

    val platform = DesktopPlatform(
        BuildInfo(
            updateOwner = setting("mobwriter.updateOwner", "MOBWRITER_UPDATE_OWNER"),
            updateRepo = setting("mobwriter.updateRepo", "MOBWRITER_UPDATE_REPO"),
            versionCode = setting("mobwriter.versionCode", "MOBWRITER_VERSION_CODE").toIntOrNull() ?: 1,
            versionName = System.getProperty("jpackage.app-version") ?: "1.0.0",
        ),
    )
    val memory = WindowMemory(platform)

    application {
        val state = remember { memory.restore() }
        val quit = {
            memory.save(state)
            instance.close()
            exitApplication()
        }
        Window(onCloseRequest = quit, title = "墨哺", state = state) {
            var macTitleBar by remember { mutableStateOf(false) }
            var frame by remember { mutableStateOf<WindowsFrame?>(null) }
            val toggleMaximize = {
                state.placement =
                    if (state.placement == WindowPlacement.Maximized) WindowPlacement.Floating else WindowPlacement.Maximized
            }

            LaunchedEffect(Unit) {
                window.minimumSize = Dimension(MinWindowWidth, MinWindowHeight)
                when {
                    isWindows -> {
                        frame = installFrame()
                        if (frame != null) DesktopWindowState.titleBarHeight = WindowsTitleBarHeight
                    }
                    isMac -> {
                        macTitleBar = useTransparentTitleBar()
                        if (macTitleBar) DesktopWindowState.titleBarHeight = MacTitleBarHeight
                    }
                }
                // 边框换好以后再最大化，还原时才回得到记下的大小。
                if (memory.maximized) state.placement = WindowPlacement.Maximized
                // 停下来半秒再记，拖动过程中不反复写盘。
                snapshotFlow { listOf(state.placement, state.position, state.size, state.isMinimized) }
                    .collectLatest {
                        delay(500)
                        memory.save(state)
                    }
            }

            val scope = rememberCoroutineScope()
            LaunchedEffect(Unit) {
                var first = true
                for (message in messages) {
                    // 启动时自带的链接不需要抢焦点。
                    if (!first || message.isEmpty()) bringToFront(state)
                    first = false
                    if (message.isNotEmpty()) {
                        scope.launch { finishAuthorization(platform, message)?.let(platform::toast) }
                    }
                }
            }

            Box(Modifier.fillMaxSize().background(DesktopWindowState.paper)) {
                Box(Modifier.fillMaxSize().padding(top = DesktopWindowState.titleBarHeight)) {
                    MobWriterApp(platform)
                }
                val installed = frame
                if (installed != null) {
                    WindowsTitleBar(installed, { state.isMinimized = true }, toggleMaximize, quit)
                } else if (macTitleBar) {
                    MacTitleBar(toggleMaximize)
                }
                ToastOverlay(platform.toasts)
            }
        }
    }
}

private val osName = System.getProperty("os.name").orEmpty()
private val isWindows = osName.startsWith("Windows")
private val isMac = osName.startsWith("Mac")

/** 等窗口显示出来再接管；装不上返回 null，保持系统标题栏。 */
private suspend fun FrameWindowScope.installFrame(): WindowsFrame? {
    var waited = 0
    while (!window.isShowing && waited < 3000) {
        delay(16)
        waited += 16
    }
    if (!window.isShowing) return null
    val installed = WindowsFrame.install(window) ?: return null
    windowsFrame = installed
    // AWT 记着的边距要等一次尺寸变化才会更新，动一个像素再放回去。
    delay(50)
    val size = window.size
    window.setSize(size.width, size.height + 1)
    delay(50)
    window.setSize(size.width, size.height)
    return installed
}

private fun FrameWindowScope.useTransparentTitleBar(): Boolean = runCatching {
    window.rootPane.putClientProperty("apple.awt.fullWindowContent", true)
    window.rootPane.putClientProperty("apple.awt.transparentTitleBar", true)
    window.rootPane.putClientProperty("apple.awt.windowTitleVisible", false)
}.isSuccess

private fun FrameWindowScope.bringToFront(state: WindowState) {
    state.isMinimized = false
    window.isVisible = true
    // 系统不一定让后台进程抢前台，置顶一下再取消。
    val onTop = window.isAlwaysOnTop
    window.isAlwaysOnTop = true
    window.toFront()
    window.requestFocus()
    window.isAlwaysOnTop = onTop
}
