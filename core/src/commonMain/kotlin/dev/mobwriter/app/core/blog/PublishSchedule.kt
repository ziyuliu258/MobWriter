package dev.mobwriter.app.core.blog

import dev.mobwriter.app.core.model.PostSummary
import dev.mobwriter.app.core.model.SiteEngine
import kotlinx.datetime.LocalDate
import kotlinx.datetime.number

/** 已排期和已到时间的文章。已排期按上线时间从早到晚。 */
data class ScheduleSplit(
    val scheduled: List<PostSummary>,
    val published: List<PostSummary>,
)

/**
 * 定时发布只认北京时间。应用不跑云端排期，到点重新构建靠用户仓库里自己的 Actions。
 * 工作流模板放在应用项目里，不会自动提交到博客仓库。
 */
object PublishSchedule {
    const val WORKFLOW_PATH = ".github/workflows/mobwriter-schedule.yml"
    const val HEXO_TEMPLATE = "deploy/schedule.yml"
    const val ASTRO_TEMPLATE = "deploy/schedule-astro.yml"

    /** `yyyy-MM-dd HH:mm[:ss]`，没有时区。 */
    private val hexoForm = Regex("""(\d{4})-(\d{2})-(\d{2}) (\d{2}):(\d{2})(?::(\d{2}))?""")
    private val dayForm = Regex("""(\d{4})-(\d{2})-(\d{2})""")

    /** 带时区的 ISO 8601，末尾可以带 `[区域名]`。 */
    private val offsetForm = Regex(
        """(\d{4})-(\d{2})-(\d{2})[Tt](\d{2}):(\d{2})(?::(\d{2})(?:\.\d{1,9})?)?(?:([Zz])|([+-])(\d{2}):(\d{2})(?::(\d{2}))?)(?:\[[^\[\]]+\])?""",
    )

    fun now(): BlogTime = BlogTime.now()

    /** 空字符串、无法识别的文本返回 null。没有时区的时间按北京时间理解。 */
    fun parse(raw: String): BlogTime? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        parseOffset(text)?.let { return it }
        hexoForm.matchEntire(text)?.let { match ->
            val (year, month, day, hour, minute, second) = match.destructured
            return wallTime(year.toInt(), month.toInt(), day.toInt(), hour.toInt(), minute.toInt(), second.ifEmpty { "0" }.toInt())
        }
        val match = dayForm.matchEntire(text) ?: return null
        val (year, month, day) = match.destructured
        return runCatching { BlogTime.of(year.toInt(), month.toInt(), day.toInt()) }.getOrNull()
    }

    /** 不带时区的写法里，超过当月天数的日子按当月最后一天算（和原来一致）。 */
    private fun wallTime(year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int): BlogTime? {
        if (month !in 1..12 || day !in 1..31) return null
        val last = when (month) {
            2 -> if (year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)) 29 else 28
            4, 6, 9, 11 -> 30
            else -> 31
        }
        return runCatching { BlogTime.of(year, month, minOf(day, last), hour, minute, second) }.getOrNull()
    }

    private fun parseOffset(text: String): BlogTime? {
        val match = offsetForm.matchEntire(text) ?: return null
        val values = match.groupValues
        val wall = runCatching {
            BlogTime.of(
                values[1].toInt(), values[2].toInt(), values[3].toInt(),
                values[4].toInt(), values[5].toInt(), values[6].ifEmpty { "0" }.toInt(),
            )
        }.getOrNull() ?: return null
        var offset = 0L
        if (values[7].isEmpty()) {
            val hours = values[9].toInt()
            val minutes = values[10].toInt()
            val seconds = values[11].ifEmpty { "0" }.toInt()
            val total = hours * 3600L + minutes * 60L + seconds
            if (minutes > 59 || seconds > 59 || total > 18 * 3600L) return null
            offset = if (values[8] == "-") -total else total
        }
        // wall 是把各字段当北京时间读出来的，换回写明的时区
        return BlogTime.fromEpochSeconds(wall.epochSeconds + 8 * 3600L - offset)
    }

    /** 严格晚于 [now] 才算已排期。当前这一秒的自动时间不算。 */
    fun isFuture(raw: String, now: BlogTime = now()): Boolean {
        val parsed = parse(raw) ?: return false
        return parsed.isAfter(now)
    }

    fun format(time: BlogTime, engine: SiteEngine): String {
        val clock = "${time.hour.pad(2)}:${time.minute.pad(2)}:${time.second.pad(2)}"
        return if (engine == SiteEngine.Astro) "${time.dateText()}T$clock+08:00" else "${time.dateText()} $clock"
    }

    /** 留空则写成现在的北京时间；填了就原样保留，立即发布不会改掉它。 */
    fun immediateDate(edited: String, engine: SiteEngine, now: BlogTime = now()): String {
        val trimmed = edited.trim()
        if (trimmed.isEmpty()) return format(now, engine)
        return trimmed
    }

    fun display(time: BlogTime): String =
        "${time.year}年${time.month}月${time.day}日 ${time.hour.pad(2)}:${time.minute.pad(2)}（北京时间）"

    fun display(raw: String): String = parse(raw)?.let(::display) ?: raw.trim()

    /** 日期 `yyyy-MM-dd`，时间 `HH:mm`，都按北京时间。 */
    fun fromFields(date: String, time: String): BlogTime? {
        val day = runCatching { LocalDate.parse(date.trim()) }.getOrNull() ?: return null
        val parts = time.trim().split(':')
        if (parts.size !in 2..3) return null
        val hour = parts[0].toIntOrNull() ?: return null
        val minute = parts[1].toIntOrNull() ?: return null
        val second = parts.getOrNull(2)?.toIntOrNull() ?: 0
        if (hour !in 0..23 || minute !in 0..59 || second !in 0..59) return null
        return BlogTime.of(day.year, day.month.number, day.day, hour, minute, second)
    }

    fun fieldsOf(raw: String): Pair<String, String>? {
        val time = parse(raw) ?: return null
        return time.dateText() to "${time.hour.pad(2)}:${time.minute.pad(2)}"
    }

    fun suggestedFields(now: BlogTime = now()): Pair<String, String> = now.plusDays(1).dateText() to "09:00"

    fun split(posts: List<PostSummary>, now: BlogTime = now()): ScheduleSplit {
        val (scheduled, published) = posts.partition { isFuture(it.date, now) }
        return ScheduleSplit(scheduled.sortedBy { parse(it.date) }, published)
    }

    fun templatePath(engine: SiteEngine): String =
        if (engine == SiteEngine.Astro) ASTRO_TEMPLATE else HEXO_TEMPLATE

    /**
     * 确认框正文。站点必须在构建时跳过未来日期，再到点用用户自己的 Actions 重建；
     * 应用没有云端排期，不能保证公开站点会在所选时间出现这篇文章。
     */
    fun confirmation(whenLabel: String, engine: SiteEngine, workflowInstalled: Boolean): String = buildString {
        append("文章会在确认后写入文章目录，Front-matter 使用")
        append(whenLabel)
        append("。")
        append(when (engine) {
            SiteEngine.Hexo -> "站点生成时需要跳过未来日期的文章（Hexo 请把 future 设为 false），再由你自己的 GitHub Actions 到点重新构建；否则文章可能一提交就出现在站点上。"
            SiteEngine.Astro -> "站点生成时需要跳过未来日期的文章（Astro 请在构建时排除），再由你自己的 GitHub Actions 到点重新构建；否则文章可能一提交就出现在站点上。"
        })
        append("墨哺没有云端排期服务，不能单独保证文章会在所选时间出现在公开站点上。")
        if (!workflowInstalled) append(missingWorkflowExplanation(engine))
    }

    fun missingWorkflowExplanation(engine: SiteEngine): String {
        val template = templatePath(engine)
        return "仓库里还没有安装定时重新构建的工作流。可选模板在应用项目的 $template，只使用 GitHub Secrets 占位，不会自动提交到你的博客仓库。未安装时，到点不会自动重新构建。"
    }

    fun publishNowConfirmation(): String =
        "将离开排期，把日期改成现在的北京时间并立刻提交。这是另一次确认；取消则继续按原定时间排期。"

    fun cancelConfirmation(): String =
        "取消排期后，文章会移回草稿，不会上线。这样可以避免一取消就出现在站点上。"
}
