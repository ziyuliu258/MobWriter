package dev.mobwriter.app.core

import dev.mobwriter.app.core.blog.BlogService
import dev.mobwriter.app.core.blog.PublishSchedule
import dev.mobwriter.app.core.github.GitHubClient
import dev.mobwriter.app.core.github.HttpRequest
import dev.mobwriter.app.core.github.HttpResponse
import dev.mobwriter.app.core.github.HttpTransport
import dev.mobwriter.app.core.model.Block
import dev.mobwriter.app.core.model.BlogException
import dev.mobwriter.app.core.model.BlogSettings
import dev.mobwriter.app.core.model.PostDocument
import dev.mobwriter.app.core.model.SiteEngine
import java.io.File
import java.net.URLDecoder
import java.time.Clock
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ScheduleTest {
    private val now = Instant.parse("2026-12-04T03:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val later = Instant.parse("2099-01-02T01:30:00Z")
    private val evenLater = Instant.parse("2099-06-01T02:00:00Z")

    @Test
    fun shanghaiDisplayConvertsALocalSelection() {
        val shanghai = ZoneId.of("Asia/Shanghai")
        val picked = PublishSchedule.fromLocal(LocalDateTime.of(2026, 12, 5, 9, 30), shanghai)
        assertEquals("2026年12月5日 09:30（Asia/Shanghai）", PublishSchedule.display(picked))
        val fromUtc = PublishSchedule.fromLocal(LocalDateTime.of(2026, 12, 5, 1, 30), ZoneOffset.UTC)
        assertEquals(picked, fromUtc)
        assertEquals("2026年12月5日 09:30（Asia/Shanghai）", PublishSchedule.display(fromUtc))
        assertEquals("2099-01-02 09:30:00", PublishSchedule.format(later, SiteEngine.Hexo))
        assertEquals("2099-01-02T09:30:00+08:00", PublishSchedule.format(later, SiteEngine.Astro))
        assertEquals(later, PublishSchedule.parse(PublishSchedule.format(later, SiteEngine.Astro))!!.toInstant())
        assertTrue(PublishSchedule.isScheduled("2099-01-02 09:30:00", now))
        assertFalse(PublishSchedule.isScheduled("2020-01-01 00:00:00", now))
        assertFalse(PublishSchedule.isScheduled("", now))
        assertNull(PublishSchedule.rejectReason(later, now))
        assertEquals("要选一个未来的时间。", PublishSchedule.rejectReason(now, now))
    }

    @Test
    fun scheduleWritesTheFutureDateIntoThePostsDirectory() {
        val git = RecordingGit()
        val blog = blog(git)
        val report = blog.schedule(document("定时稿"), later)

        assertEquals("source/_posts/定时稿.md", report.path)
        assertEquals(listOf("source/_posts/定时稿.md"), git.writes.map { it.first })
        assertTrue(git.deletes.isEmpty())
        assertTrue(git.writes.single().second.contains("date: 2099-01-02 09:30:00"))
        assertTrue(report.detail.contains(PublishSchedule.CONFIRMATION))
        assertFalse(blog.scheduleWorkflowInstalled())
        assertTrue(git.writes.none { it.first.contains(".github/workflows") })
    }

    @Test
    fun rescheduleReplacesTheFrontMatterTime() {
        val git = RecordingGit()
        val blog = blog(git)
        val first = blog.schedule(document("定时稿"), later)
        val second = blog.schedule(document("定时稿").copy(path = first.path, sha = first.sha), evenLater)

        assertEquals(first.path, second.path)
        assertEquals("date: 2099-06-01 10:00:00", dateLine(git.writes.last().second))
        assertFalse(git.writes.last().second.contains("2099-01-02 09:30:00"))
        assertTrue(git.deletes.isEmpty())
    }

    @Test
    fun cancelScheduleMovesThePostToDrafts() {
        val git = RecordingGit()
        val blog = blog(git)
        val scheduled = blog.schedule(document("定时稿", "正文还在"), later)
        git.writes.clear()
        val draft = blog.cancelSchedule(document("定时稿", "正文还在").copy(path = scheduled.path, sha = scheduled.sha))

        assertTrue(draft.path.startsWith("source/_drafts/"))
        assertEquals(listOf(scheduled.path), git.deletes)
        assertEquals(listOf(draft.path), git.writes.map { it.first })
        assertTrue(git.writes.single().second.contains("正文还在"))
        assertTrue(git.writes.none { it.first.contains(".github/workflows") })
    }

    @Test
    fun immediatePublishUsesTheClockAndStaysInThePostsDirectory() {
        val git = RecordingGit()
        val blog = blog(git)
        val scheduled = blog.schedule(document("定时稿"), later)
        git.writes.clear()
        val live = blog.publishImmediately(
            document("定时稿").copy(path = scheduled.path, sha = scheduled.sha, date = "2099-01-02 09:30:00"),
        )

        assertEquals(scheduled.path, live.path)
        assertEquals("date: 2026-12-04 11:00:00", dateLine(git.writes.single().second))
        assertFalse(git.writes.single().second.contains("2099"))
        assertTrue(git.deletes.isEmpty())
        assertFalse(live.detail.contains("云端定时服务器"))
    }

    @Test
    fun pastTimeIsRejectedAndNothingIsWritten() {
        val git = RecordingGit()
        val blog = blog(git)
        val error = assertFailsWith<BlogException> {
            blog.schedule(document("定时稿"), Instant.parse("2020-01-01T00:00:00Z"))
        }
        assertEquals("要选一个未来的时间。", error.message)
        assertTrue(git.writes.isEmpty())
    }

    @Test
    fun astroScheduleUsesAnOffsetTimestamp() {
        val git = RecordingGit()
        val blog = blog(git, postsPath = "src/content/blog", engine = SiteEngine.Astro)
        val report = blog.schedule(document("定时稿"), later)
        assertEquals("src/content/blog/定时稿.md", report.path)
        assertTrue(git.writes.single().second.contains("date: 2099-01-02T09:30:00+08:00"))
    }

    @Test
    fun scheduleTemplateUsesSecretPlaceholdersOnly() {
        val text = templateFile().readText()
        assertTrue(text.contains("secrets.HEXO_PRIVATE_CONFIG"))
        assertTrue(text.contains("secrets.HEXO_DEPLOY_KEY"))
        assertTrue(text.contains("secrets.HEXO_KNOWN_HOSTS"))
        assertTrue(text.contains("secrets.HEXO_SSH_CONFIG"))
        assertTrue(text.contains("cron:"))
        assertTrue(text.contains("不会自动把这个文件提交"))
        assertTrue(text.contains("future: false"))
        assertFalse(text.contains("-----BEGIN"))
        assertFalse(Regex("""gh[pousr]_[A-Za-z0-9]{20,}""").containsMatchIn(text))
        assertFalse(Regex("""github_pat_[A-Za-z0-9_]{20,}""").containsMatchIn(text))
        assertFalse(Regex("""(?<!\d)(?:\d{1,3}\.){3}\d{1,3}(?!\d)""").containsMatchIn(text))
    }

    private fun blog(
        git: RecordingGit,
        postsPath: String = "source/_posts",
        engine: SiteEngine = SiteEngine.Hexo,
    ) = BlogService(
        GitHubClient(git, "token"),
        BlogSettings(
            owner = "example-owner",
            repo = "example-blog",
            branch = "main",
            postsPath = postsPath,
            engine = engine,
            token = "token",
            autoBuild = false,
        ),
        clock = clock,
    )

    private fun document(title: String, body: String = "正文") = PostDocument(
        title = title,
        blocks = listOf(Block.Paragraph(body)),
    )

    private fun dateLine(markdown: String) = markdown.lineSequence().first { it.startsWith("date:") }

    private fun templateFile(): File {
        var dir: File? = File(System.getProperty("user.dir"))
        repeat(4) {
            val candidate = dir?.resolve("deploy/schedule.yml")
            if (candidate != null && candidate.isFile) return candidate
            dir = dir?.parentFile
        }
        error("deploy/schedule.yml not found")
    }
}

private class RecordingGit : HttpTransport {
    val writes = mutableListOf<Pair<String, String>>()
    val deletes = mutableListOf<String>()
    private val files = mutableMapOf<String, String>()

    override fun execute(request: HttpRequest): HttpResponse {
        val path = URLDecoder.decode(request.url.substringAfter("/contents/").substringBefore("?"), Charsets.UTF_8)
        return when (request.method) {
            "PUT" -> {
                val text = decodeContent(request.body)
                writes += path to text
                files[path] = text
                HttpResponse(201, """{"content":{"sha":"sha-${writes.size}"}}""".toByteArray())
            }
            "DELETE" -> {
                deletes += path
                files.remove(path)
                HttpResponse(200, "{}".toByteArray())
            }
            "GET" -> {
                val text = files[path] ?: return HttpResponse(404, """{"message":"Not Found"}""".toByteArray())
                val encoded = Base64.getEncoder().encodeToString(text.toByteArray())
                HttpResponse(200, """{"sha":"exists","encoding":"base64","content":"$encoded"}""".toByteArray())
            }
            else -> HttpResponse(204, ByteArray(0))
        }
    }

    private fun decodeContent(body: String?): String {
        val encoded = Regex(""""content"\s*:\s*"([^"]+)"""").find(body ?: error("missing body"))!!.groupValues[1]
        return String(Base64.getDecoder().decode(encoded), Charsets.UTF_8)
    }
}
