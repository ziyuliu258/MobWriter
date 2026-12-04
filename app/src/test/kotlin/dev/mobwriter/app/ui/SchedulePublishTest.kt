package dev.mobwriter.app.ui

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import dev.mobwriter.app.core.blog.BlogService
import dev.mobwriter.app.core.blog.PublishSchedule
import dev.mobwriter.app.core.github.GitHubClient
import dev.mobwriter.app.core.github.HttpRequest
import dev.mobwriter.app.core.github.HttpResponse
import dev.mobwriter.app.core.github.HttpTransport
import dev.mobwriter.app.core.model.BlogSettings
import dev.mobwriter.app.core.model.PostDocument
import dev.mobwriter.app.core.model.SiteEngine
import dev.mobwriter.app.data.DraftStore
import java.io.File
import java.net.URLDecoder
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-xxhdpi")
class SchedulePublishTest {
    @get:Rule
    val rule = createComposeRule()

    @Test
    fun schedulingSubmitsOnlyAfterConfirmation() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        File(context.filesDir, "drafts").deleteRecursively()
        val git = RecordingGit()
        val blog = blog(git)
        val viewModel = EditorViewModel(blog, DraftStore(context, "schedule"), "n-schedule", null)
        show(viewModel, blog)
        rule.runOnIdle { viewModel.title = "定时稿" }
        rule.onNodeWithContentDescription("更多").performClick()
        rule.onNodeWithText("定时发布").performClick()
        rule.onNodeWithText(PublishSchedule.CONFIRMATION, substring = true).performScrollTo().assertIsDisplayed()
        rule.waitUntil(timeoutMillis = 5_000) {
            rule.onAllNodes(hasText(PublishSchedule.WORKFLOW_MISSING, substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithText("（Asia/Shanghai）", substring = true).assertIsDisplayed()
        assertTrue(git.writes.isEmpty())
        rule.onNodeWithText("确认排期").performScrollTo().performClick()
        rule.waitUntil(timeoutMillis = 5_000) { git.writes.isNotEmpty() }
        assertEquals("source/_posts/定时稿.md", git.writes.single().first)
        assertTrue(PublishSchedule.isScheduled(dateLine(git.writes.single().second).removePrefix("date: ")))
        assertTrue(git.writes.none { it.first.contains(".github/workflows") })
    }

    @Test
    fun articleInfoShowsAndEditsTheDate() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        File(context.filesDir, "drafts").deleteRecursively()
        val git = RecordingGit()
        git.files["source/_posts/已排期的文章.md"] = post("已排期的文章", "2099-01-02 09:30:00")
        val blog = blog(git)
        val viewModel = EditorViewModel(blog, DraftStore(context, "date"), "p-date", "source/_posts/已排期的文章.md")
        show(viewModel, blog)
        rule.onNodeWithContentDescription("更多").performClick()
        rule.onNodeWithText("文章信息").performClick()
        rule.onNodeWithText("2099-01-02 09:30:00").assertIsDisplayed()
        rule.onNodeWithText("2099年1月2日 09:30（Asia/Shanghai）。留空则立即发布时写入现在的时间。").assertIsDisplayed()
        rule.onNode(hasSetTextAction().and(hasText("2099-01-02 09:30:00", substring = true)))
            .performTextReplacement("2099-06-01 10:00:00")
        rule.runOnIdle { assertEquals("2099-06-01 10:00:00", viewModel.date) }
    }

    @Test
    fun rescheduleSubmitsTheNewTimeOnlyAfterConfirmation() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        File(context.filesDir, "drafts").deleteRecursively()
        val git = RecordingGit()
        git.files["source/_posts/已排期的文章.md"] = post("已排期的文章", "2099-01-02 09:30:00")
        val blog = blog(git)
        val viewModel = EditorViewModel(blog, DraftStore(context, "reschedule"), "p-reschedule", "source/_posts/已排期的文章.md")
        show(viewModel, blog)
        rule.runOnIdle { viewModel.onDateChange("2099-06-01 10:00:00") }
        rule.onNodeWithContentDescription("发布").performClick()
        rule.onNodeWithText(PublishSchedule.CONFIRMATION, substring = true).performScrollTo().assertIsDisplayed()
        assertTrue(git.writes.isEmpty())
        rule.onNodeWithText("确认排期").performScrollTo().performClick()
        rule.waitUntil(timeoutMillis = 5_000) { git.writes.isNotEmpty() }
        assertEquals("source/_posts/已排期的文章.md", git.writes.single().first)
        assertEquals("date: 2099-06-01 10:00:00", dateLine(git.writes.single().second))
        assertTrue(git.deletes.isEmpty())
    }

    @Test
    fun cancelScheduleReturnsTheArticleToDrafts() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        File(context.filesDir, "drafts").deleteRecursively()
        val git = RecordingGit()
        git.files["source/_posts/已排期的文章.md"] = post("已排期的文章", "2099-01-02 09:30:00", "还没上线")
        val drafts = DraftStore(context, "cancel")
        val blog = blog(git)
        val viewModel = EditorViewModel(blog, drafts, "p-cancel", "source/_posts/已排期的文章.md")
        show(viewModel, blog)
        rule.onNodeWithContentDescription("更多").performClick()
        rule.onNodeWithText("取消排期").performClick()
        rule.onNodeWithText(PublishSchedule.CANCEL_CONFIRMATION, substring = true).assertIsDisplayed()
        assertTrue(git.writes.isEmpty())
        assertTrue(git.deletes.isEmpty())
        rule.onNodeWithText("退回草稿").performClick()
        rule.waitUntil(timeoutMillis = 5_000) { git.deletes.isNotEmpty() }
        rule.waitForIdle()
        assertEquals("已退回草稿", viewModel.notice?.title)
        assertNotNull(drafts.load("p-cancel"))
        assertEquals(listOf("source/_posts/已排期的文章.md"), git.deletes)
        assertTrue(git.writes.single().first.startsWith("source/_drafts/"))
        assertTrue(git.writes.single().second.contains("还没上线"))
        assertNotNull(drafts.load("p-cancel"))
        assertTrue(git.writes.none { it.first.contains(".github/workflows") })
    }

    @Test
    fun immediatePublishConfirmationCanBeDismissedAndThenWritesNow() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        File(context.filesDir, "drafts").deleteRecursively()
        val git = RecordingGit()
        git.files["source/_posts/已排期的文章.md"] = post("已排期的文章", "2099-01-02 09:30:00")
        val fixed = Instant.parse("2026-06-01T02:00:00Z")
        val blog = blog(git, Clock.fixed(fixed, ZoneOffset.UTC))
        val viewModel = EditorViewModel(blog, DraftStore(context, "now"), "p-now", "source/_posts/已排期的文章.md")
        show(viewModel, blog)
        rule.onNodeWithContentDescription("更多").performClick()
        rule.onNodeWithText("立即发布").performClick()
        rule.onNodeWithText(PublishSchedule.IMMEDIATE_CONFIRMATION, substring = true).assertIsDisplayed()
        assertTrue(git.writes.isEmpty())
        rule.onNodeWithText("取消").performClick()
        rule.runOnIdle { assertTrue(git.writes.isEmpty()) }
        rule.onNodeWithContentDescription("更多").performClick()
        rule.onNodeWithText("立即发布").performClick()
        rule.onNodeWithText("立即发布").performClick()
        rule.waitUntil(timeoutMillis = 5_000) { git.writes.isNotEmpty() }
        assertEquals("source/_posts/已排期的文章.md", git.writes.single().first)
        assertEquals("date: 2026-06-01 10:00:00", dateLine(git.writes.single().second))
        assertFalse(git.writes.single().second.contains("2099"))
        assertTrue(git.deletes.isEmpty())
    }

    @Test
    fun plainPublishStillSubmitsImmediately() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        File(context.filesDir, "drafts").deleteRecursively()
        val git = RecordingGit()
        val blog = blog(git)
        val viewModel = EditorViewModel(blog, DraftStore(context, "plain"), "n-plain", null)
        show(viewModel, blog)
        rule.runOnIdle { viewModel.title = "马上发" }
        rule.onNodeWithContentDescription("发布").performClick()
        rule.waitUntil(timeoutMillis = 5_000) { git.writes.isNotEmpty() }
        assertEquals("source/_posts/马上发.md", git.writes.single().first)
        assertFalse(dateLine(git.writes.single().second).contains("2099"))
        rule.onNodeWithText(PublishSchedule.CONFIRMATION, substring = true).assertDoesNotExist()
    }

    @Test
    fun homeListsScheduledPostsBesideDrafts() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        File(context.filesDir, "drafts").deleteRecursively()
        val git = RecordingGit()
        git.files["source/_posts/later.md"] = post("明天见", "2099-01-02 09:30:00")
        git.files["source/_posts/past.md"] = post("旧文章", "2026-03-18 08:00:00")
        val drafts = DraftStore(context, "home-schedule")
        drafts.save("n-local", PostDocument(title = "未完成的草稿"))
        val blog = blog(git)
        rule.setContent {
            MobWriterTheme {
                PostListScreen(blog, drafts, onOpen = {}, onSearch = {}, onNew = {}, onOpenDraft = {}, bottomBar = {})
            }
        }
        rule.waitUntil(timeoutMillis = 5_000) {
            rule.onAllNodes(hasText("明天见")).fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithText("草稿").assertIsDisplayed()
        rule.onNodeWithText("已排期").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("2099年1月2日 09:30（Asia/Shanghai）").assertIsDisplayed()
        rule.onNodeWithText("2099年1月").assertDoesNotExist()
        val draftTop = rule.onNodeWithText("草稿").fetchSemanticsNode().positionInRoot.y
        val scheduledTop = rule.onNodeWithText("已排期").fetchSemanticsNode().positionInRoot.y
        assertTrue(draftTop < scheduledTop)
        rule.onNodeWithText("取消排期").performScrollTo().performClick()
        rule.onNodeWithText(PublishSchedule.CANCEL_CONFIRMATION, substring = true).assertIsDisplayed()
        assertTrue(git.deletes.isEmpty())
        rule.onNodeWithText("退回草稿").performClick()
        rule.waitUntil(timeoutMillis = 5_000) { git.deletes.isNotEmpty() }
        assertEquals(listOf("source/_posts/later.md"), git.deletes)
        assertTrue(git.writes.single().first.startsWith("source/_drafts/"))
    }

    private fun show(viewModel: EditorViewModel, blog: BlogService) {
        rule.setContent {
            MobWriterTheme {
                EditorScreen(viewModel, blog, emptyList(), emptyList(), onBack = {}, onPickImage = {})
            }
        }
        rule.waitUntil(timeoutMillis = 5_000) { !viewModel.loading }
    }

    private fun blog(git: RecordingGit, clock: Clock = Clock.systemUTC()) = BlogService(
        GitHubClient(git, "token"),
        BlogSettings(
            owner = "example-owner",
            repo = "example-blog",
            branch = "main",
            postsPath = "source/_posts",
            engine = SiteEngine.Hexo,
            token = "token",
            autoBuild = false,
        ),
        clock = clock,
    )

    private fun post(title: String, date: String, body: String = "正文") = """
        ---
        title: $title
        date: $date
        ---

        $body
    """.trimIndent() + "\n"

    private fun dateLine(markdown: String) = markdown.lineSequence().first { it.startsWith("date:") }

    private class RecordingGit : HttpTransport {
        val writes = mutableListOf<Pair<String, String>>()
        val deletes = mutableListOf<String>()
        val files = mutableMapOf<String, String>()
        private val shas = mutableMapOf<String, String>()

        override fun execute(request: HttpRequest): HttpResponse {
            val path = URLDecoder.decode(request.url.substringAfter("/contents/").substringBefore("?"), Charsets.UTF_8)
            return when (request.method) {
                "PUT" -> {
                    val text = decodeContent(request.body)
                    writes += path to text
                    files[path] = text
                    shas[path] = "sha-${writes.size}"
                    HttpResponse(201, """{"content":{"sha":"${shas[path]}"}}""".toByteArray())
                }
                "DELETE" -> {
                    deletes += path
                    files.remove(path)
                    HttpResponse(200, "{}".toByteArray())
                }
                "GET" -> when {
                    path == "source/_posts" -> directory()
                    files[path] != null -> file(path)
                    else -> HttpResponse(404, """{"message":"Not Found"}""".toByteArray())
                }
                else -> HttpResponse(204, ByteArray(0))
            }
        }

        private fun directory(): HttpResponse {
            val entries = files.keys.filter { it.substringBeforeLast('/') == "source/_posts" }.joinToString(",") { path ->
                val name = path.substringAfterLast('/')
                val sha = shas.getOrPut(path) { "sha-$name" }
                """{"name":"$name","path":"$path","sha":"$sha","type":"file"}"""
            }
            return HttpResponse(200, "[$entries]".toByteArray())
        }

        private fun file(path: String): HttpResponse {
            val sha = shas.getOrPut(path) { "sha-${path.substringAfterLast('/')}" }
            val encoded = Base64.getEncoder().encodeToString(files.getValue(path).toByteArray())
            return HttpResponse(200, """{"sha":"$sha","encoding":"base64","content":"$encoded"}""".toByteArray())
        }

        private fun decodeContent(body: String?): String {
            val encoded = Regex(""""content"\s*:\s*"([^"]+)"""").find(body ?: error("missing body"))!!.groupValues[1]
            return String(Base64.getDecoder().decode(encoded), Charsets.UTF_8)
        }
    }
}
