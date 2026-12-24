package dev.mobwriter.app.core

import dev.mobwriter.app.core.net.WebUri
import java.net.URI
import kotlin.test.Test
import kotlin.test.assertEquals

/** [WebUri] 逐项对照 `java.net.URI`。 */
class WebUriTest {
    private val samples = listOf(
        "https://example.org", "https://example.org/", "HTTPS://Example.ORG:443/Blog/",
        "http://127.0.0.1:4000/", "http://[::1]:8080/a", "http://localhost", "https://u:pw@host.example:8/p%20q?x=1&y=%E4%B8%AD#frag",
        "https://example.org/中文/路径?关键=值#锚点", "https://中文.example/x", "https://a_b.example/", "https://host:abc/",
        "https://example.org/p?", "https://example.org/p#", "https:///nohost", "//example.net/a/b", "/root/only",
        "relative/path", "./a:b", "../up", "?q=1", "#top", "", "mailto:someone@example.com", "javascript:void(0)",
        "data:image/png;base64,AAAA", "https://example.org/x?y=[1]", "https://xn--fiq228c.example/",
        "https://127.0.0.2/", "https://999.1.1.1/", "https://host.1/", "https://-bad.example/", "https://trailing.example./",
        "a b", "http://host/[x]", "http://host/a|b", "http://host/%zz", "1abc:foo", ":x", "https://", "http://ho st/",
        "https://example.org/<x>", "a#b#c",
    )

    @Test
    fun parsingAcceptsAndSplitsTheSameWay() {
        for (text in samples) {
            val expected = runCatching { describe(URI(text)) }.getOrNull()
            val actual = runCatching { describe(WebUri(text)) }.getOrNull()
            assertEquals(expected, actual, text)
        }
    }

    @Test
    fun resolveMatches() {
        val bases = listOf(
            "https://example.org/blog/a/b.html", "https://example.org/blog/", "https://example.org/",
            "https://example.org/blog/a/?q=0#f",
        )
        val references = listOf(
            "c", "./c", "../c", "../../c", "../../../c", "/x/y", "/x/./y/../z", "//other.example/z",
            "https://x.example/y", "?q=1", "#s", "#f", "", "..", ".", "a/./b/../c", "c//d", "中文/页.html",
            "mobwriter/site.json", "../private/",
        )
        for (base in bases) for (reference in references) {
            assertEquals(
                describe(URI(base).resolve(reference)),
                describe(WebUri(base).resolve(reference)),
                "$base + $reference",
            )
        }
    }

    @Test
    fun normalizeMatches() {
        val paths = listOf(
            "https://h.example/a/./b/../c/", "https://h.example/a//b", "https://h.example/..", "https://h.example/a/..",
            "https://h.example//a", "https://h.example/./", "https://h.example/a/b/.", "a/../b:c", "../a", "a/b/../../..",
            "https://h.example", "https://h.example/plain/?x=/../#/..", "mailto:a@b.example",
        )
        for (text in paths) assertEquals(describe(URI(text).normalize()), describe(WebUri(text).normalize()), text)
    }

    @Test
    fun buildingFromPartsQuotesTheSameCharacters() {
        val awkward = "/中文 path/a?b#c%20[d]{e}|f^g\"h<i>\\j;k,l=m&n+o\$p@q:r!s~t*u'v(w)"
        assertEquals(
            describe(URI("https", null, "example.org", -1, awkward, "k=v w#[x]", "f g#")),
            describe(WebUri.of("https", null, "example.org", -1, awkward, "k=v w#[x]", "f g#")),
        )
        assertEquals(
            describe(URI("https", "u ser:p@w", "h.example", 8080, "/x%y", null, null)),
            describe(WebUri.of("https", "u ser:p@w", "h.example", 8080, "/x%y", null, null)),
        )
        for (relative in listOf("./a b/中", "./assets/img 1.webp", "./a#b", "posts/中文-slug/")) {
            val expected = URI(null, null, relative, null)
            val actual = WebUri.of(null, null, null, -1, relative, null, null)
            assertEquals(describe(expected), describe(actual), relative)
            val base = "https://site.example/sub/"
            assertEquals(URI(base).resolve(expected).toASCIIString(), WebUri(base).resolve(actual).toASCIIString())
        }
    }

    private fun describe(uri: URI) = listOf(
        uri.scheme, uri.rawAuthority, uri.rawUserInfo, uri.userInfo, uri.host, uri.port, uri.rawPath, uri.path,
        uri.rawQuery, uri.query, uri.rawFragment, uri.fragment, uri.isOpaque, uri.toString(), uri.toASCIIString(),
    ).joinToString("\u0001")

    private fun describe(uri: WebUri) = listOf(
        uri.scheme, uri.rawAuthority, uri.rawUserInfo, uri.userInfo, uri.host, uri.port, uri.rawPath, uri.path,
        uri.rawQuery, uri.query, uri.rawFragment, uri.fragment, uri.isOpaque, uri.toString(), uri.toASCIIString(),
    ).joinToString("\u0001")
}
