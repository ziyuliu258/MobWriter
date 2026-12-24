package dev.mobwriter.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import dev.mobwriter.app.platform.AppPlatform
import dev.mobwriter.app.platform.LocalPlatform

/** 界面测试的宿主：给一个平台，再套上主题。 */
@Composable
internal fun ScreenHost(platform: AppPlatform, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalPlatform provides platform) {
        MobWriterTheme { content() }
    }
}
