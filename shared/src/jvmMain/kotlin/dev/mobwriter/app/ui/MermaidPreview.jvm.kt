package dev.mobwriter.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.hrm.diagram.core.ir.Severity
import com.hrm.diagram.core.ir.SourceLanguage
import com.hrm.diagram.core.theme.DiagramTheme
import com.hrm.diagram.render.Diagram
import com.hrm.diagram.render.compose.DiagramView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withTimeoutOrNull
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal actual fun createMermaidRenderer(): MermaidRenderer = remember { NativeMermaidRenderer() }

/** 桌面端没有浏览器内核，用纯 Kotlin 的 diagram 库直接画；画不出来就显示源码。 */
private class NativeMermaidRenderer : MermaidRenderer {
    private val worker = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** 先在后台完整解析一遍，出问题就不交给界面去画。返回 null 表示能画。 */
    private fun inspect(source: String): String? = runCatching {
        val session = Diagram.session(SourceLanguage.MERMAID)
        try {
            session.append(source)
            val snapshot = session.finish()
            val failure = snapshot.diagnostics.firstOrNull { it.severity == Severity.ERROR }
            when {
                failure != null -> failure.message.take(280)
                snapshot.drawCommands.isEmpty() -> "这种写法桌面端还画不出来"
                else -> null
            }
        } finally {
            session.close()
        }
    }.getOrElse { "这种写法桌面端还画不出来" }

    private suspend fun check(source: String): String? {
        if (source.isBlank()) return "图表代码为空"
        if (source.length > MermaidDiagramLimit) return "图表代码过长"
        val task = worker.async { inspect(source) ?: "" }
        val answer = withTimeoutOrNull(MermaidTimeoutMillis) { task.await() } ?: return "图表渲染超时"
        return answer.ifEmpty { null }
    }

    @Composable
    override fun Diagram(source: String, dark: Boolean, maxWidth: Dp) {
        var checked by remember(source) { mutableStateOf(false) }
        var problem by remember(source) { mutableStateOf<String?>(null) }
        LaunchedEffect(source) {
            problem = check(source)
            checked = true
        }
        Column(Modifier.fillMaxWidth()) {
            val failure = problem
            when {
                !checked -> MermaidPlaceholder("正在渲染 Mermaid…")
                failure != null -> {
                    MermaidPlaceholder("Mermaid 图表无法渲染", failure)
                    Text(
                        source.take(MermaidDiagramLimit),
                        fontFamily = FontFamily.Monospace,
                        style = MiuixTheme.textStyles.body2,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
                else -> DiagramView(
                    source = source,
                    theme = if (dark) DiagramTheme.Dark else DiagramTheme.Default,
                    modifier = Modifier.fillMaxWidth(),
                    languageHint = SourceLanguage.MERMAID,
                )
            }
            Text(
                "预览可能与发布效果不同",
                color = Muted,
                style = MiuixTheme.textStyles.footnote1,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }

    override fun close() {
        worker.cancel()
    }
}
