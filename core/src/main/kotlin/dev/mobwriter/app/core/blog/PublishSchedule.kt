package dev.mobwriter.app.core.blog

import dev.mobwriter.app.core.model.SiteEngine
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/**
 * 定时发布只把未来时间写进文章 Front-matter。
 * 墨哺没有云端定时服务器，也不会替用户把工作流提交进博客仓库。
 */
object PublishSchedule {
    val ZONE: ZoneId = ZoneId.of("Asia/Shanghai")

    /** 用户若要到点重新构建，自行把 [TEMPLATE] 复制到博客仓库的这个路径。 */
    const val WORKFLOW_PATH = ".github/workflows/mobwriter-schedule.yml"
    const val TEMPLATE = "deploy/schedule.yml"

    const val CONFIRMATION =
        "站点需要在构建时跳过未来日期的文章，再由你自己的 GitHub Actions 到点重新构建。否则文章一提交就可能马上出现在公开站点上。墨哺不提供云端定时服务器，应用本身不能保证文章会在预定时间出现在公开站点上。"

    const val WORKFLOW_MISSING =
        "仓库里还没有安装定时重新构建的工作流。可以自行把模板 deploy/schedule.yml 复制为博客仓库的 .github/workflows/mobwriter-schedule.yml。模板只使用 GitHub Secrets 占位，不会写入真实密钥，应用也不会未经同意把工作流提交进你的博客仓库。"

    const val IMMEDIATE_CONFIRMATION =
        "立即发布会把日期改成现在，并单独提交到文章目录。确认之后才会发出。取消排期不会顺带把它发出去。"

    const val CANCEL_CONFIRMATION =
        "取消排期后，这篇文章会退回草稿，并从文章目录移出，避免马上或到点被构建进站点。这一步默认不会立即发布。"

    private val hexoFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
    private val minuteFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
    private val isoFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX")
    private val displayFormat = DateTimeFormatter.ofPattern("yyyy年M月d日 HH:mm")

    /** 读不出时间时返回 null。没有时区的时间按 Asia/Shanghai。 */
    fun parse(raw: String): ZonedDateTime? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        runCatching { return OffsetDateTime.parse(text).atZoneSameInstant(ZONE) }
        runCatching { return LocalDateTime.parse(text, hexoFormat).atZone(ZONE) }
        runCatching { return LocalDateTime.parse(text, minuteFormat).atZone(ZONE) }
        runCatching { return LocalDateTime.parse(text, DateTimeFormatter.ISO_LOCAL_DATE_TIME).atZone(ZONE) }
        runCatching { return LocalDate.parse(text, DateTimeFormatter.ISO_LOCAL_DATE).atStartOfDay(ZONE) }
        return null
    }

    fun isScheduled(raw: String, now: Instant = Instant.now()): Boolean {
        val parsed = parse(raw) ?: return false
        return parsed.toInstant().isAfter(now)
    }

    fun format(instant: Instant, engine: SiteEngine): String {
        val zoned = instant.atZone(ZONE).withNano(0)
        return if (engine == SiteEngine.Astro) zoned.format(isoFormat) else zoned.toLocalDateTime().format(hexoFormat)
    }

    /** 界面上展示的时间，固定写成 Asia/Shanghai。 */
    fun display(instant: Instant): String {
        val zoned = instant.atZone(ZONE).withNano(0)
        return "${zoned.format(displayFormat)}（Asia/Shanghai）"
    }

    fun display(raw: String): String = parse(raw)?.let { display(it.toInstant()) } ?: raw.trim()

    /** 用户在手机上选的本地时间。展示和 Front-matter 再换算成 Asia/Shanghai。 */
    fun fromLocal(local: LocalDateTime, deviceZone: ZoneId): Instant =
        local.atZone(deviceZone).toInstant()

    fun rejectReason(instant: Instant, now: Instant = Instant.now()): String? =
        if (instant.isAfter(now)) null else "要选一个未来的时间。"

    fun defaultFuture(now: Instant = Instant.now()): Instant =
        now.plusSeconds(3_600).atZone(ZONE).withSecond(0).withNano(0).toInstant()
}
