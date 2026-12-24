package dev.mobwriter.app.ui

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp

/*
 * 按实际拿到的宽度分栏，不看平台。判断都是不依赖 Compose 的纯函数，单位是 dp 数值。
 */

internal const val TwoPaneMinWidth = 840f
internal const val ThreePaneMinWidth = 1200f
internal const val ListPaneWidth = 300f
internal const val InfoPaneWidth = 260f

/** 左栏收起后只留一条放展开按钮的窄边。 */
internal const val CollapsedRailWidth = 48f

/** 源码对照时每一栏至少这么宽，放不下两栏就保持单栏。 */
internal const val SourceColumnMinWidth = 360f

/** 双栏起，正文和各个页面限到这个宽度并居中。 */
internal val ReadableMaxWidth = 720.dp

/** 一种宽度下的分栏结果。单栏时 [listWidth]、[infoWidth] 都是 0。 */
internal data class PaneSpec(
    val twoPane: Boolean,
    val listWidth: Float,
    val infoWidth: Float,
    val mainWidth: Float,
)

/** 小于 840 单栏；840 起左侧列表加主栏；1200 起再加右侧文章信息。收起左栏不改变分界。 */
internal fun paneSpec(width: Float, listCollapsed: Boolean): PaneSpec {
    if (width < TwoPaneMinWidth) return PaneSpec(false, 0f, 0f, width)
    val list = if (listCollapsed) CollapsedRailWidth else ListPaneWidth
    val info = if (width >= ThreePaneMinWidth) InfoPaneWidth else 0f
    return PaneSpec(true, list, info, width - list - info)
}

/** 主栏能否左边放源码、右边放渲染结果。 */
internal fun fitsSourcePreview(mainWidth: Float): Boolean = mainWidth >= SourceColumnMinWidth * 2

/** 苹果系统上组合键用 Cmd，别的系统用 Ctrl；浏览器分不出系统，两个都认。 */
internal fun isShortcutModifier(platformName: String, ctrl: Boolean, meta: Boolean): Boolean = when {
    platformName.startsWith("Mac") || platformName.startsWith("iOS") || platformName.startsWith("iPad") -> meta && !ctrl
    platformName == "Web" -> ctrl != meta
    else -> ctrl && !meta
}

/** 按下的是「组合键 + 字母」时返回那个键；带 Shift、Alt 的不算，留给输入框和系统。 */
internal fun shortcutKey(event: KeyEvent, platformName: String): Key? {
    if (event.type != KeyEventType.KeyDown || event.isShiftPressed || event.isAltPressed) return null
    if (!isShortcutModifier(platformName, event.isCtrlPressed, event.isMetaPressed)) return null
    return event.key
}
