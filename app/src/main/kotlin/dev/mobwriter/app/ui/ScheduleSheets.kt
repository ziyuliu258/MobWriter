package dev.mobwriter.app.ui

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.mobwriter.app.core.blog.BlogService
import dev.mobwriter.app.core.blog.PublishSchedule
import dev.mobwriter.app.core.model.PostSummary
import dev.mobwriter.app.data.DraftStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

internal sealed interface PendingSchedule {
    val post: PostSummary

    data class Reschedule(override val post: PostSummary) : PendingSchedule
    data class Cancel(override val post: PostSummary) : PendingSchedule
    data class Immediate(override val post: PostSummary) : PendingSchedule
}

/**
 * 选一个未来的本地时间，按 Asia/Shanghai 显示。点主按钮才提交。
 */
@Composable
internal fun ScheduleConfirmSheet(
    initial: Instant,
    picking: Boolean,
    workflowMissing: Boolean,
    now: () -> Instant,
    onDismiss: () -> Unit,
    onConfirm: (Instant) -> Unit,
) {
    val context = LocalContext.current
    val deviceZone = remember { ZoneId.systemDefault() }
    var picked by remember(initial, picking) {
        mutableStateOf(LocalDateTime.ofInstant(initial, deviceZone).withSecond(0).withNano(0))
    }
    val instant = if (picking) picked.atZone(deviceZone).toInstant() else initial
    val reason = PublishSchedule.rejectReason(instant, now())
    InkSheet(
        onDismiss = onDismiss,
        title = if (picking) "定时发布" else "确认定时发布？",
        primary = "确认排期",
        onPrimary = { if (reason == null) onConfirm(instant) },
        primaryEnabled = reason == null,
    ) {
        Text(PublishSchedule.display(instant))
        Text("你选择的是这台手机上的本地时间，上面按 Asia/Shanghai 显示。确认之后才会提交到文章目录。")
        if (picking) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(
                    text = "选择日期",
                    onClick = {
                        DatePickerDialog(
                            context,
                            { _, year, month, day ->
                                val monthValue = month + 1
                                val length = java.time.YearMonth.of(year, monthValue).lengthOfMonth()
                                picked = picked.withYear(year).withMonth(monthValue).withDayOfMonth(day.coerceAtMost(length))
                            },
                            picked.year,
                            picked.monthValue - 1,
                            picked.dayOfMonth,
                        ).show()
                    },
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    text = "选择时间",
                    onClick = {
                        TimePickerDialog(
                            context,
                            { _, hour, minute -> picked = picked.withHour(hour).withMinute(minute) },
                            picked.hour,
                            picked.minute,
                            true,
                        ).show()
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        }
        Text(PublishSchedule.CONFIRMATION)
        if (workflowMissing) Text(PublishSchedule.WORKFLOW_MISSING)
        if (reason != null) Text(reason)
    }
}

/** 主页上对一篇已排期文章改期、退回草稿或立即发布。确认之前不会提交。 */
@Composable
internal fun HomeScheduleDialogs(
    pending: PendingSchedule?,
    blog: BlogService,
    catalog: PostCatalog,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var workflowMissing by remember(pending) { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(pending) {
        if (pending is PendingSchedule.Reschedule) {
            workflowMissing = withContext(Dispatchers.IO) { !blog.scheduleWorkflowInstalled() }
        }
    }
    val action = pending
    if (action is PendingSchedule.Reschedule) {
        val initial = PublishSchedule.parse(action.post.date)?.toInstant()
            ?: PublishSchedule.defaultFuture(blog.now())
        ScheduleConfirmSheet(
            initial = initial,
            picking = true,
            workflowMissing = workflowMissing,
            now = blog::now,
            onDismiss = onDismiss,
            onConfirm = { instant ->
                val post = action.post
                onDismiss()
                scope.launch {
                    guard({ failure = it }) {
                        withContext(Dispatchers.IO) {
                            blog.schedule(blog.load(post.path), instant)
                        }
                        catalog.replaceDraftDate(post.path, PublishSchedule.format(instant, blog.settings.engine))
                        catalog.refreshNow()
                    }
                }
            },
        )
    }
    if (action is PendingSchedule.Cancel) {
        InkSheet(
            onDismiss = onDismiss,
            title = "取消排期？",
            primary = "退回草稿",
            onPrimary = {
                val post = action.post
                onDismiss()
                scope.launch {
                    guard({ failure = it }) {
                        val saved = withContext(Dispatchers.IO) {
                            val document = blog.load(post.path)
                            val report = blog.cancelSchedule(document)
                            document.copy(path = report.path, sha = report.sha)
                        }
                        catalog.saveDraft(DraftStore.keyForRemote(post.path), saved)
                        catalog.refreshNow()
                    }
                }
            },
        ) { Text(PublishSchedule.CANCEL_CONFIRMATION) }
    }
    if (action is PendingSchedule.Immediate) {
        InkSheet(
            onDismiss = onDismiss,
            title = "立即发布？",
            primary = "立即发布",
            onPrimary = {
                val post = action.post
                onDismiss()
                scope.launch {
                    guard({ failure = it }) {
                        val formatted = withContext(Dispatchers.IO) {
                            val at = blog.now()
                            blog.publishImmediately(blog.load(post.path), at)
                            PublishSchedule.format(at, blog.settings.engine)
                        }
                        catalog.replaceDraftDate(post.path, formatted)
                        catalog.refreshNow()
                    }
                }
            },
        ) { Text(PublishSchedule.IMMEDIATE_CONFIRMATION) }
    }
    failure?.let { message ->
        InkSheet(
            onDismiss = { failure = null },
            title = "没有完成",
            primary = "好",
            onPrimary = { failure = null },
        ) { Text(message) }
    }
}

private suspend fun guard(onError: (String) -> Unit, block: suspend () -> Unit) {
    try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        onError(error.message ?: "请检查网络和令牌")
    }
}
