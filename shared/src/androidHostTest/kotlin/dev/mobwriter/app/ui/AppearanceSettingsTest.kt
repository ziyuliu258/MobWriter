package dev.mobwriter.app.ui

import androidx.compose.runtime.remember
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isNotSelected
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.font.FontWeight
import dev.mobwriter.app.core.model.Appearance
import dev.mobwriter.app.core.model.ArticleType
import dev.mobwriter.app.core.model.BlogSettings
import dev.mobwriter.app.core.model.FontScale
import dev.mobwriter.app.core.model.PaletteChoice
import dev.mobwriter.app.data.AppearanceStore
import dev.mobwriter.app.data.FakePlatform
import dev.mobwriter.app.platform.LocalPlatform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.yukonga.miuix.kmp.theme.TextStyles

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-xxhdpi")
class AppearanceSettingsTest {
    @get:Rule
    val rule = createComposeRule()

    private val platform = FakePlatform()

    @Composable
    private fun Themed(appearance: Appearance, content: @Composable () -> Unit) {
        CompositionLocalProvider(LocalPlatform provides platform) {
            MobWriterTheme(appearance, content)
        }
    }

    /** 小屏上「外观」一行正好在悬浮底栏后面，先往上滑再点。 */
    private fun openAppearance() {
        rule.onNode(hasScrollToIndexAction()).performTouchInput { swipeUp() }
        rule.onNodeWithText("外观").performClick()
    }

    @Test
    fun standardTypographyMatchesTheComfortableSizeAndTheTwoScalesStaySeparate() {
        lateinit var standard: TextStyles
        lateinit var large: TextStyles
        lateinit var serif: FontFamily
        lateinit var body: TextStyle
        lateinit var smallBody: TextStyle
        lateinit var bigTitle: TextStyle
        rule.setContent {
            standard = miuixTextStylesFor(FontScale(FontScale.STANDARD))
            large = miuixTextStylesFor(FontScale.of(115))
            serif = BookSerif
            body = articleBodyStyle(FontScale(FontScale.STANDARD))
            smallBody = articleBodyStyle(FontScale.of(80))
            bigTitle = articleTitleStyle(FontScale.of(FontScale.MAX))
        }
        rule.waitForIdle()
        // Miuix 默认 17sp 的正文收小一档；标题和成段文字是衬线，界面标签不是。
        assertEquals(17f * 0.9f, standard.main.fontSize.value, 0.01f)
        assertEquals(20f * 0.9f, standard.title3.fontSize.value, 0.01f)
        assertEquals(serif, large.title3.fontFamily)
        assertEquals(serif, large.paragraph.fontFamily)
        assertEquals(FontWeight.Normal, large.title3.fontWeight)
        assertEquals(false, large.main.fontFamily == serif)
        assertEquals(standard.main.fontSize.value * 1.15f, large.main.fontSize.value, 0.01f)
        assertEquals(standard.footnote1.fontSize.value * 1.15f, large.footnote1.fontSize.value, 0.01f)
        assertEquals(standard.title1.fontSize.value * 1.15f, large.title1.fontSize.value, 0.01f)
        assertEquals(14.45f, body.fontSize.value, 0.01f)
        assertEquals(14.45f * 0.8f, smallBody.fontSize.value, 0.01f)
        assertEquals(23.8f * 1.3f, bigTitle.fontSize.value, 0.01f)
        assertEquals(
            ArticleType.headingSp(3) * 1.15f,
            articleHeadingSize(3, FontScale.of(115)).value,
            0.01f,
        )
        val paper = colorsFor(PaletteChoice.fromStored(null), dark = false)
        val claude = colorsFor(PaletteChoice.fromStored("claude"), dark = false)
        val custom = colorsFor(PaletteChoice.custom(0x336699), dark = false)
        assertEquals(paper.ink, custom.ink)
        assertEquals(false, paper.paper == claude.paper)
        assertEquals(false, paper.primary == claude.primary)
        assertEquals(false, paper.primary == custom.primary)
        assertEquals(false, claude.primary == custom.primary)
        assertEquals(1f, paper.primary.alpha, 0.001f)
        assertEquals(1f, custom.primary.alpha, 0.001f)
        assertEquals(1f, opaque(0x8E3B32).alpha, 0.001f)
        assertEquals(1.21f, ArticleType.FORMULA_EM, 0.0001f)
        assertEquals(ArticleType.scaled(ArticleType.BODY_SP, FontScale.of(115)) * 1.21f, ArticleType.formulaSp(FontScale.of(115)), 0.0001f)
    }

    @Test
    fun appearanceRowOpensTwoIndependentSlidersThatApplyImmediately() {
        val appearance = mutableStateOf(Appearance())
        var saved: BlogSettings? = null
        val store = AppearanceStore(platform)
        rule.setContent {
            val current by appearance
            Themed(current) {
                var page by remember { mutableStateOf("me") }
                if (page == "me") {
                    MeScreen(
                        onOpenAccount = {},
                        onOpenAppearance = { page = "look" },
                        appearance = current,
                        onAppearance = {
                            appearance.value = it
                            store.save(it)
                        },
                    ) { MainNavigationBar(MainTab.Me) {} }
                } else {
                    AppearanceScreen(
                        appearance = current,
                        onChange = {
                            appearance.value = it
                            store.save(it)
                        },
                        onClose = { page = "me" },
                    )
                }
            }
        }
        openAppearance()
        rule.onNodeWithText("深色").performClick()
        rule.runOnIdle { assertEquals(true, store.load().displayMode.isDark(false)) }
        rule.onNodeWithText("浅色").performClick()
        rule.runOnIdle { assertEquals(false, store.load().displayMode.isDark(true)) }
        rule.onNodeWithText("跟随系统").performClick()
        rule.onNodeWithText("界面字体大小").assertIsDisplayed()
        rule.onNodeWithText("文章字体大小").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("界面上的文字会按这个大小显示。").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("文章里的句子会按这个大小显示。").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("账户信息").assertDoesNotExist()
        rule.onNodeWithText("GitHub 令牌").assertDoesNotExist()
        rule.onNodeWithText("保存").assertDoesNotExist()
        rule.onNodeWithContentDescription("保存").assertDoesNotExist()
        rule.onNodeWithContentDescription("界面字体大小 标准").assertExists()
        rule.onNodeWithContentDescription("文章字体大小 标准").assertExists()

        rule.onNodeWithContentDescription("文章字体大小 标准").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) {
            it(FontScale.MAX.toFloat())
        }
        rule.waitForIdle()
        rule.onNodeWithContentDescription("文章字体大小 130%").assertExists()
        rule.onNodeWithContentDescription("界面字体大小 标准").assertExists()
        rule.onNodeWithContentDescription("返回").performClick()
        rule.onNodeWithText("界面 标准 · 文章 130% · 墨哺").assertIsDisplayed()
        rule.onNodeWithText("账户信息").assertIsDisplayed()

        openAppearance()
        rule.onNodeWithContentDescription("界面字体大小 标准").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) {
            it(FontScale.MIN.toFloat())
        }
        rule.waitForIdle()
        rule.onNodeWithContentDescription("界面字体大小 70%").assertExists()
        rule.onNodeWithContentDescription("文章字体大小 130%").assertExists()
        rule.onNodeWithContentDescription("返回").performClick()
        rule.onNodeWithText("界面 70% · 文章 130% · 墨哺").assertIsDisplayed()
        rule.onNodeWithText("界面字体大小").assertDoesNotExist()
        rule.onNodeWithText("账户信息").assertIsDisplayed()

        val stored = AppearanceStore(platform).load()
        assertEquals(FontScale.MIN, stored.ui.percent)
        assertEquals(FontScale.MAX, stored.article.percent)
        assertNull(saved)
    }

    @Test
    fun paletteAndBackgroundApplyImmediatelyAndStayOutOfTheAccount() {
        val appearance = mutableStateOf(Appearance())
        var saved: BlogSettings? = null
        val store = AppearanceStore(platform)
        rule.setContent {
            val current by appearance
            Themed(current) {
                var page by remember { mutableStateOf("me") }
                if (page == "me") {
                    MeScreen(
                        onOpenAccount = {},
                        onOpenAppearance = { page = "look" },
                        appearance = current,
                        onAppearance = {
                            appearance.value = it
                            store.save(it)
                        },
                    ) { MainNavigationBar(MainTab.Me) {} }
                } else {
                    AppearanceScreen(
                        appearance = current,
                        onChange = {
                            appearance.value = it
                            store.save(it)
                        },
                        onClose = { page = "me" },
                    )
                }
            }
        }
        openAppearance()
        rule.onNodeWithText("配色").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("背景").performScrollTo().assertIsDisplayed()
        rule.onNode(hasContentDescription("配色 墨哺") and isSelected()).assertExists()
        rule.onNode(hasContentDescription("背景 默认") and isSelected()).assertExists()
        rule.onNodeWithText("GitHub 令牌").assertDoesNotExist()

        rule.onNodeWithContentDescription("配色 Claude").performClick()
        rule.onNode(hasContentDescription("配色 Claude") and isSelected()).assertExists()
        rule.onNode(hasContentDescription("配色 墨哺") and isNotSelected()).assertExists()
        rule.onNodeWithContentDescription("返回").performClick()
        rule.onNodeWithText("界面 标准 · 文章 标准 · Claude").assertIsDisplayed()

        val stored = AppearanceStore(platform).load()
        assertEquals(PaletteChoice.preset(dev.mobwriter.app.core.model.Palette.Claude).key, stored.palette.key)
        assertEquals(true, stored.background.isPlain)
        assertNull(saved)
    }

    @Test
    fun aLargerInterfaceSizeLeavesTheAvatarAtItsCurrentSize() {
        val bitmap = ImageBitmap(8, 8)
        rule.setContent {
            Themed(Appearance(ui = FontScale.of(FontScale.MAX))) {
                MeScreen(onOpenAccount = {}, author = "Example", avatar = bitmap) {
                    MainNavigationBar(MainTab.Me) {}
                }
            }
        }
        val width = rule.onNodeWithContentDescription("头像").fetchSemanticsNode().boundsInRoot.width
        assertEquals(216f, width, 1.5f)
    }
}
