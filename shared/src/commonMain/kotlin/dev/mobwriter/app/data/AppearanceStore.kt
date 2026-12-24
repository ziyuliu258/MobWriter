package dev.mobwriter.app.data

import dev.mobwriter.app.core.model.Appearance
import dev.mobwriter.app.core.model.BackgroundChoice
import dev.mobwriter.app.core.model.DisplayMode
import dev.mobwriter.app.core.model.FontFace
import dev.mobwriter.app.core.model.FontScale
import dev.mobwriter.app.core.model.PaletteChoice
import dev.mobwriter.app.core.model.PostGrouping
import dev.mobwriter.app.platform.AppPlatform
import dev.mobwriter.app.platform.Preferences

/** 外观存在单独的偏好里，账号仓库清掉旧键时碰不到它。 */
internal class AppearanceStore internal constructor(
    private val prefs: Preferences,
) {
    constructor(platform: AppPlatform) : this(platform.preferences(FILE))

    fun load(): Appearance = Appearance(
        displayMode = DisplayMode.entries.find { it.name == prefs.string("displayMode") } ?: DisplayMode.System,
        ui = FontScale.fromStored(prefs.string(UI)),
        article = FontScale.fromStored(prefs.string(ARTICLE)),
        palette = PaletteChoice.fromStored(prefs.string(PALETTE)),
        background = BackgroundChoice.fromStored(prefs.string(BACKGROUND)),
        grouping = PostGrouping.fromStored(prefs.string(GROUPING)),
        uiFont = FontFace.fromStored(prefs.string(UI_FONT), FontFace.Sans),
        articleFont = FontFace.fromStored(prefs.string(ARTICLE_FONT), FontFace.Serif),
    )

    fun save(appearance: Appearance) {
        prefs.edit {
            put("displayMode", appearance.displayMode.name)
            put(UI, appearance.ui.percent.toString())
            put(ARTICLE, appearance.article.percent.toString())
            put(PALETTE, appearance.palette.key)
            put(BACKGROUND, appearance.background.key)
            put(GROUPING, appearance.grouping.key)
            put(UI_FONT, appearance.uiFont.key)
            put(ARTICLE_FONT, appearance.articleFont.key)
        }
    }

    companion object {
        const val FILE = "mobwriter.appearance"
        private const val UI = "ui"
        private const val ARTICLE = "article"
        private const val PALETTE = "palette"
        private const val BACKGROUND = "background"
        private const val GROUPING = "grouping"
        private const val UI_FONT = "uiFont"
        private const val ARTICLE_FONT = "articleFont"
    }
}
