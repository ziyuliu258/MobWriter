package dev.mobwriter.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.layout.ContentScale
import dev.mobwriter.app.core.model.BackgroundChoice
import dev.mobwriter.app.data.BackgroundImageStore
import dev.mobwriter.app.platform.LocalPlatform

/** 自定义背景铺在页面底下，淡一些，文字仍以纸色为主。没有图时什么都不画。 */
@Composable
internal fun AppearanceBackground(choice: BackgroundChoice, modifier: Modifier = Modifier) {
    if (choice.isPlain) return
    val platform = LocalPlatform.current
    val bitmap = remember(choice.key) {
        BackgroundImageStore(platform).read(choice)?.let { platform.images.decode(it, maxEdge = 4096)?.bitmap }
    } ?: return
    Image(
        bitmap = bitmap,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = modifier.fillMaxSize().alpha(0.18f),
    )
}

@Composable
internal fun WithAppearanceBackground(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize()) {
        AppearanceBackground(LocalAppearance.current.background)
        content()
    }
}
