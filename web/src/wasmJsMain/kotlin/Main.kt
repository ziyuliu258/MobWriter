// main() 留在根包（文件不写 package）：Kotlin/Wasm 的 executable 从模块根部找入口。

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.window.ComposeViewport
import dev.mobwriter.app.platform.BuildInfo
import dev.mobwriter.app.platform.WebRoot
import dev.mobwriter.app.platform.createWebPlatform
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch

@OptIn(ExperimentalComposeUiApi::class)
fun main() {
    MainScope().launch {
        // 网页版没有应用内更新，不配置更新源。
        val platform = createWebPlatform(BuildInfo("", "", 1, "1.0.0"))
        // 挂载点 id 与 index.html 里的 <div id="composeApp"> 一致。
        ComposeViewport(viewportContainerId = "composeApp") {
            WebRoot(platform)
        }
    }
}
