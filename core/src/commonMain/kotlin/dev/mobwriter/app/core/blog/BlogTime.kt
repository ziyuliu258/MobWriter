package dev.mobwriter.app.core.blog

import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.number
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime

/** 北京时间固定比 UTC 早 8 小时，没有夏令时。 */
private const val BEIJING_SECONDS = 8 * 3600L

/** 北京时间的一个时刻，精确到秒。 */
class BlogTime private constructor(val epochSeconds: Long) : Comparable<BlogTime> {
    private val local: LocalDateTime
        get() = Instant.fromEpochSeconds(epochSeconds + BEIJING_SECONDS).toLocalDateTime(TimeZone.UTC)

    val year: Int get() = local.year
    val month: Int get() = local.month.number
    val day: Int get() = local.day
    val hour: Int get() = local.hour
    val minute: Int get() = local.minute
    val second: Int get() = local.second

    fun isAfter(other: BlogTime): Boolean = epochSeconds > other.epochSeconds

    fun plusDays(days: Int): BlogTime = BlogTime(epochSeconds + days * 86_400L)

    /** `yyyy-MM-dd` */
    internal fun dateText(): String = "${year.pad(4)}-${month.pad(2)}-${day.pad(2)}"

    override fun compareTo(other: BlogTime): Int = epochSeconds.compareTo(other.epochSeconds)
    override fun equals(other: Any?): Boolean = other is BlogTime && other.epochSeconds == epochSeconds
    override fun hashCode(): Int = epochSeconds.hashCode()
    override fun toString(): String = "${dateText()}T${hour.pad(2)}:${minute.pad(2)}:${second.pad(2)}+08:00"

    companion object {
        fun now(clock: Clock = Clock.System): BlogTime = BlogTime(clock.now().epochSeconds)

        fun fromEpochSeconds(seconds: Long): BlogTime = BlogTime(seconds)

        /** 按北京时间给出各字段。日期或时间不存在时抛 [IllegalArgumentException]。 */
        fun of(year: Int, month: Int, day: Int, hour: Int = 0, minute: Int = 0, second: Int = 0): BlogTime {
            val wall = LocalDateTime(year, month, day, hour, minute, second, 0)
            return BlogTime(wall.toInstant(TimeZone.UTC).epochSeconds - BEIJING_SECONDS)
        }
    }
}

internal fun Int.pad(width: Int): String = toString().padStart(width, '0')
