package dev.mobwriter.app.platform

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import dev.mobwriter.app.data.PrivateAccountStore
import dev.mobwriter.app.data.PrivateLibrary
import dev.mobwriter.shared.platformName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 桌面、iOS 和 Web 的短提示。各端入口在界面上面叠一层 [ToastOverlay]。 */
class ToastState {
    internal class Message(val text: String)

    internal var current by mutableStateOf<Message?>(null)
        private set

    internal fun show(text: String) {
        current = Message(text)
    }

    internal fun dismiss(message: Message) {
        if (current === message) current = null
    }
}

@Composable
fun ToastOverlay(state: ToastState) {
    val message = state.current ?: return
    LaunchedEffect(message) {
        delay(3200)
        state.dismiss(message)
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        Box(
            Modifier
                .padding(start = 24.dp, end = 24.dp, bottom = 96.dp)
                .widthIn(max = 420.dp)
                .background(Color(0xE6262624), RoundedCornerShape(24.dp))
                .padding(horizontal = 18.dp, vertical = 10.dp),
        ) {
            BasicText(message.text, style = TextStyle(color = Color.White, fontSize = 14.sp))
        }
    }
}

/** 三个 Skia 端共有的部分：图片编解码、返回键、短提示和前台同步。 */
abstract class SkikoPlatform(final override val build: BuildInfo) : AppPlatform {
    val toasts = ToastState()

    override val name: String get() = platformName
    final override val images: ImageCodec get() = SkiaImageCodec
    override val installer: AppInstaller? get() = null

    override fun toast(message: String) = toasts.show(message)

    override fun openAuthPage(url: String): Boolean = openUrl(url)

    private val syncScope by lazy { MainScope() }
    private var syncJob: Job? = null
    private var syncPending = false

    /** 没有后台任务：稍等两秒合并连续的保存，然后在前台同步一次。 */
    override fun schedulePrivateSync() {
        syncPending = true
        if (syncJob?.isActive == true) return
        syncJob = syncScope.launch {
            while (syncPending) {
                delay(2000)
                syncPending = false
                syncNow()
            }
        }
    }

    private suspend fun syncNow() {
        val account = try {
            PrivateAccountStore(this).load()
        } catch (error: IllegalStateException) {
            toast(error.message ?: "无法打开加密的账号存储，请重试。")
            null
        } ?: return
        try {
            PrivateLibrary.open(this).sync(account)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // 没网或服务端出错：改动仍标记为待上传，下次保存或回到前台时再试。
        }
    }

    /** 桌面是 Esc，iOS 是边缘右滑。 */
    @Composable
    override fun BackHandler(enabled: Boolean, onBack: () -> Unit) {
        NavigationBackHandler(
            state = rememberNavigationEventState(NavigationEventInfo.None),
            isBackEnabled = enabled,
            onBackCompleted = onBack,
        )
    }

    @Composable
    override fun SystemBars(lightBackground: Boolean) = Unit

    @Composable
    override fun rememberWindowSnapshot(capture: Boolean): WindowSnapshot? = null
}
