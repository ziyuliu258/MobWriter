package dev.mobwriter.app.core.blog

import com.fleeksoft.ksoup.Ksoup
import com.fleeksoft.ksoup.nodes.TextNode
import com.fleeksoft.ksoup.safety.Safelist
import dev.mobwriter.app.core.github.GitHubClient
import dev.mobwriter.app.core.github.HttpTransport
import dev.mobwriter.app.core.markdown.PostCodec
import dev.mobwriter.app.core.markdown.serializeBlocks
import dev.mobwriter.app.core.model.*
import dev.mobwriter.app.core.net.WebUri
import dev.mobwriter.app.core.sha1Hex
import dev.mobwriter.app.core.sha256Hex
import kotlin.time.Clock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.html.HtmlGenerator
import org.intellij.markdown.parser.MarkdownParser

/** Update a static deployment branch in one commit, without a framework source checkout. */
internal class StaticPublisher(
    private val github: GitHubClient,
    private val settings: BlogSettings,
    private val readLocal: (String) -> ByteArray,
    private val uploads: HttpTransport,
    private val clock: Clock,
) {
    private val root = PublishedSite.siteRoot(settings.siteUrl)


    suspend fun publish(document: PostDocument): PublishReport {
        val destination = staticDestination(settings, github)
        suspend fun read(file: String) = destination.read(file)
        val site = PublishedSite.read(settings.siteUrl) { read("mobwriter/site.json") }
        require(site.outputDirectory == settings.outputDirectory && site.hosting == settings.hosting &&
            (site.hosting != null || site.repository == "${settings.owner}/${settings.repo}") &&
            site.branch == settings.branch && site.postsPath == settings.postsPath) { "博客绑定已改变，请重新绑定。" }
        val old = site.posts.find { it.path == document.path }
        if (document.path != null && old == null) throw BlogException("这篇文章已被移走，请刷新列表。")
        val name = HexoPaths.fileNameFor(document.title, document.slug)
        val path = old?.path ?: HexoPaths.join(settings.postsPath, name)
        if (old == null && site.posts.any { it.path == path }) throw BlogException("文章文件名已存在，请更改文件名。")
        val slug = name.removeSuffix(".md")
        val file = old?.file ?: "posts/$slug/index.html"
        require(PublishedSite.safeOutput(file))
        if (old == null && destination.exists(file)) throw BlogException("该网址已经被使用。")
        val url = old?.let { requireNotNull(PublishedSite.articleUrl(root, it.url)) }
            ?: root.resolve(WebUri.of(null, null, null, -1, "posts/$slug/", null, null))
        val uploaded = ImageUploader(github, settings, readLocal, uploads, clock).place(document)
        val files = linkedMapOf<String, ByteArray>()
        val media = old?.assets.orEmpty().toMutableSet()
        val blocks = uploaded.blocks.map { block ->
            if (block !is Block.Image || block.pendingFile == null) block else {
                val bytes = readLocal(block.pendingFile)
                val asset = "mobwriter/media/${sha256Hex(bytes)}.webp"
                files[asset] = bytes
                media.add(asset)
                block.copy(src = root.resolve(asset).toString(), pendingFile = null)
            }
        }
        val ready = uploaded.copy(blocks = blocks)
        val markdown = PostCodec.render(ready).encodeToByteArray()
        val revision = sha1Hex("blob ${markdown.size}\u0000".encodeToByteArray() + markdown)
        val post = PublishedPost(path, url.toString(), revision, document.title, document.date, document.tags,
            document.categories, document.series, document.seriesIndex, (old?.previous.orEmpty() + listOfNotNull(old?.sha)).distinct().filter { it != revision },
            file = file, revision = if (old?.sha == revision) old.revision else (old?.revision ?: 0) + 1,
            markdown = site.publishMarkdown && old?.markdown != false, assets = media.toList())
        if (post.markdown) files["mobwriter/markdown/$revision.md"] = markdown
        val page = if (old == null) {
            Ksoup.parse("<!doctype html><html><head><meta charset=utf-8><meta name=viewport content='width=device-width, initial-scale=1'></head><body><main><h1 data-mobwriter-title></h1><article data-mobwriter-body></article></main></body></html>", url.toString())
        } else Ksoup.parse(read(file).decodeToString(), url.toString())
        page.outputSettings().prettyPrint(false)
        val body = page.selectFirst("[data-mobwriter-body]") ?: throw BlogException("找不到可更新的正文。")
        body.html(renderBody(ready, url))
        page.selectFirst("[data-mobwriter-title],h1")?.text(document.title)
        page.title(if (old != null && page.title().contains(old.title)) page.title().replaceFirst(old.title, document.title) else document.title)
        if (body.selectFirst("pre.mermaid") != null && page.selectFirst("script[data-mobwriter-mermaid]") == null) {
            page.body().appendElement("script").attr("defer", "").attr("data-mobwriter-mermaid", "")
                .attr("src", root.resolve("mobwriter/mermaid.min.js").toString())
        }
        files[file] = page.outerHtml().encodeToByteArray()
        if (old == null || old.title != document.title) {
            val home = Ksoup.parse(read("index.html").decodeToString(), root.toString())
            home.outputSettings().prettyPrint(false)
            val existing = home.select("a[href]").toList().filter { it.absUrl("href") == url.toString() && (old == null || it.text() == old.title) }
            existing.forEach { it.text(document.title) }
            if (old == null && existing.isEmpty()) {
                val links = home.selectFirst("[data-mobwriter-posts]") ?: (home.selectFirst("main") ?: home.body())
                    .prependElement("ul").attr("data-mobwriter-posts", "")
                links.prependElement("li").appendElement("a").attr("href", url.rawPath.orEmpty()).text(document.title)
            }
            files["index.html"] = home.outerHtml().encodeToByteArray()
        }
        val updated = site.copy(posts = listOf(post) + site.posts.filter { it.path != path })
        files["mobwriter/site.json"] = Json.encodeToString(updated).encodeToByteArray()
        destination.publish(files, "更新文章：${document.title}")
        return PublishReport(path, revision, BuildStatus.Started, "网页已提交，请刷新博客查看上线结果。")
    }

    companion object {
        private val flavour = GFMFlavourDescriptor()
        private val allowed = Safelist.relaxed().addTags("u", "del", "s", "mark", "sup", "sub", "hr")
            .addAttributes("code", "class").preserveRelativeLinks(true)

        internal fun renderBody(document: PostDocument, url: WebUri): String {
            val source = serializeBlocks(document.blocks)
            val tree = MarkdownParser(flavour).buildMarkdownTreeFromString(source)
            val parsed = Ksoup.parseBodyFragment(HtmlGenerator(source, tree, flavour).generateHtml(), url.toString())
            parsed.outputSettings().prettyPrint(false)
            // 引擎认出公式后会去掉两边的 $，博客页面要靠它找到公式，补回来
            parsed.select("span.math").forEach {
                val mark = if (it.attr("inline") == "true") "$" else "$$"
                it.replaceWith(TextNode(mark + it.wholeText() + mark))
            }
            // GFM 把删除线写成带类名的 span，换回 del
            parsed.select("span.user-del").forEach { it.tagName("del") }
            val clean = Ksoup.parseBodyFragment(Ksoup.clean(parsed.body().html(), allowed, url.toString()), url.toString())
            clean.outputSettings().prettyPrint(false)
            clean.select("pre > code.language-mermaid").forEach { code ->
                code.parent()?.addClass("mermaid")?.text(code.wholeText().trimEnd('\n'))
            }
            return clean.body().html()
        }
    }
}
