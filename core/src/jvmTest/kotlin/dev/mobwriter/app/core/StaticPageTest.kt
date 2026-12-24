package dev.mobwriter.app.core

import dev.mobwriter.app.core.blog.StaticPublisher
import dev.mobwriter.app.core.model.Block
import dev.mobwriter.app.core.model.PostDocument
import dev.mobwriter.app.core.net.WebUri
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** 直接发布成网页时写进文章页的 HTML。 */
class StaticPageTest {
    private fun page(vararg blocks: Block): String =
        StaticPublisher.renderBody(PostDocument(blocks = blocks.toList()), WebUri("https://example.org/blog/a/"))

    @Test
    fun formulasKeepTheDelimitersTheBlogLooksFor() {
        assertEquals("<p>行内 \$a_1 + b_2\$ 公式</p>", page(Block.Paragraph("行内 \$a_1 + b_2\$ 公式")).trim())
        val display = page(Block.Math("\\frac{a}{b} \\\\ x_1^2 < 3"))
        assertEquals(2, Regex(Regex.escape("\$\$")).findAll(display).count(), display)
        assertContains(display, "\\frac{a}{b} \\\\ x_1^2 &lt; 3")
        assertFalse(display.contains("<span"), display)
    }

    @Test
    fun strikethroughAndMermaidKeepTheirMarkup() {
        assertContains(page(Block.Paragraph("~~删除~~")), "<del>删除</del>")
        assertContains(page(Block.Code("mermaid", "flowchart LR\nA-->B")), "<pre class=\"mermaid\">flowchart LR\nA--&gt;B</pre>")
    }
}
