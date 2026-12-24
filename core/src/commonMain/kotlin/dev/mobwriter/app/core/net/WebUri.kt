package dev.mobwriter.app.core.net

/**
 * 公共层用的网址类，行为对齐 `java.net.URI`（RFC 2396）：解析、`resolve`、`normalize`、`toString`。
 * 解析出来的实例原样保留输入文本；不合法时抛 [IllegalArgumentException]。
 */
class WebUri private constructor(
    val scheme: String?,
    /** 不透明地址（如 `mailto:`）冒号后面的全部内容；分层地址为 null。 */
    private val opaquePart: String?,
    val rawAuthority: String?,
    val rawUserInfo: String?,
    val host: String?,
    val port: Int,
    val rawPath: String?,
    val rawQuery: String?,
    val rawFragment: String?,
    private val original: String?,
) {
    val isOpaque: Boolean get() = opaquePart != null
    val isAbsolute: Boolean get() = scheme != null

    val userInfo: String? get() = rawUserInfo?.let(::decode)
    val path: String? get() = rawPath?.let(::decode)
    val query: String? get() = rawQuery?.let(::decode)
    val fragment: String? get() = rawFragment?.let(::decode)

    fun resolve(reference: String): WebUri = resolve(parse(reference))

    fun resolve(child: WebUri): WebUri {
        if (child.isOpaque || isOpaque) return child
        // 只有锚点：指向当前文档
        if (child.scheme == null && child.rawAuthority == null && child.rawPath == "" &&
            child.rawFragment != null && child.rawQuery == null
        ) {
            if (rawFragment != null && child.rawFragment == rawFragment) return this
            return WebUri(scheme, null, rawAuthority, rawUserInfo, host, port, rawPath, rawQuery, child.rawFragment, null)
        }
        if (child.scheme != null) return child
        if (child.rawAuthority != null) {
            return WebUri(
                scheme, null, child.rawAuthority, child.rawUserInfo, child.host, child.port,
                child.rawPath, child.rawQuery, child.rawFragment, null,
            )
        }
        val childPath = child.rawPath.orEmpty()
        val merged = if (childPath.startsWith("/")) childPath else resolvePath(rawPath.orEmpty(), childPath)
        return WebUri(
            scheme, null, rawAuthority, rawUserInfo, host, port,
            merged, child.rawQuery, child.rawFragment, null,
        )
    }

    private fun resolvePath(base: String, child: String): String {
        var prefix = base.substring(0, base.lastIndexOf('/') + 1)
        // 基地址只有主机名时补上斜杠，避免拼成 https://hostfile
        if (prefix.isEmpty() && rawAuthority != null && child.isNotEmpty()) prefix = "/"
        return normalizePath(prefix + child)
    }

    /** 去掉多余的 `.`、`..` 和重复斜杠。没有可改的就返回自己。 */
    fun normalize(): WebUri {
        val current = rawPath
        if (isOpaque || current.isNullOrEmpty()) return this
        val cleaned = normalizePath(current)
        if (cleaned == current) return this
        return WebUri(scheme, null, rawAuthority, rawUserInfo, host, port, cleaned, rawQuery, rawFragment, null)
    }

    /** 非 ASCII 字符按 UTF-8 百分号编码。 */
    fun toASCIIString(): String = encodeNonAscii(toString())

    override fun toString(): String = original ?: buildString {
        if (scheme != null) append(scheme).append(':')
        if (opaquePart != null) {
            append(opaquePart)
        } else {
            if (rawAuthority != null) append("//").append(rawAuthority)
            append(rawPath.orEmpty())
            if (rawQuery != null) append('?').append(rawQuery)
        }
        if (rawFragment != null) append('#').append(rawFragment)
    }

    private fun comparisonKey(): String = listOf(
        scheme?.lowercase(), opaquePart, rawUserInfo, host?.lowercase() ?: rawAuthority, port.toString(),
        rawPath, rawQuery, rawFragment,
    ).joinToString("\u0000") { it ?: "\u0001" }

    override fun equals(other: Any?): Boolean = other is WebUri && comparisonKey() == other.comparisonKey()

    override fun hashCode(): Int = comparisonKey().hashCode()

    companion object {
        /** 与 `java.net.URI(String)` 相同的入口。 */
        operator fun invoke(text: String): WebUri = parse(text)

        fun parse(text: String): WebUri {
            fun fail(): Nothing = throw IllegalArgumentException("网址格式无效：$text")

            val hash = text.indexOf('#')
            val main = if (hash >= 0) text.substring(0, hash) else text
            val fragment = if (hash >= 0) text.substring(hash + 1) else null
            if (fragment != null && !legal(fragment, QUERY_EXTRA)) fail()

            val colon = main.indexOf(':')
            val delimiter = main.indexOfFirst { it == '/' || it == '?' }
            var scheme: String? = null
            var rest = main
            if (colon >= 0 && (delimiter < 0 || colon < delimiter)) {
                val candidate = main.substring(0, colon)
                if (candidate.isEmpty() || !candidate[0].isAsciiLetter() ||
                    !candidate.all { it.isAsciiLetter() || it in '0'..'9' || it == '+' || it == '-' || it == '.' }
                ) {
                    fail()
                }
                scheme = candidate
                rest = main.substring(colon + 1)
                if (!rest.startsWith("/")) {
                    if (rest.isEmpty() || !legal(rest, QUERY_EXTRA)) fail()
                    return WebUri(scheme, rest, null, null, null, -1, null, null, fragment, text)
                }
            }

            var authority: String? = null
            if (rest.startsWith("//")) {
                var end = 2
                while (end < rest.length && rest[end] != '/' && rest[end] != '?') end++
                authority = rest.substring(2, end)
                rest = rest.substring(end)
                if (authority.isEmpty()) {
                    if (rest.isEmpty()) fail()
                    authority = null
                }
            }
            val question = rest.indexOf('?')
            val path = if (question >= 0) rest.substring(0, question) else rest
            val query = if (question >= 0) rest.substring(question + 1) else null
            if (!legal(path, PATH_EXTRA)) fail()
            if (query != null && !legal(query, QUERY_EXTRA)) fail()

            var userInfo: String? = null
            var host: String? = null
            var port = -1
            if (authority != null) {
                val server = parseServer(authority)
                if (server != null) {
                    userInfo = server.userInfo
                    host = server.host
                    port = server.port
                } else if (!legal(authority, REGISTRY_EXTRA)) {
                    fail()
                }
            }
            return WebUri(scheme, null, authority, userInfo, host, port, path, query, fragment, text)
        }

        /** 由各部分拼出地址，路径、查询串和锚点里不允许的字符会被编码。对应 `java.net.URI` 的多参数构造。 */
        fun of(
            scheme: String?,
            userInfo: String?,
            host: String?,
            port: Int,
            path: String?,
            query: String?,
            fragment: String?,
        ): WebUri {
            val text = buildString {
                if (scheme != null) append(scheme).append(':')
                if (host != null) {
                    append("//")
                    if (userInfo != null) append(quote(userInfo, ";:&=+$,")).append('@')
                    if (':' in host && !host.startsWith("[")) append('[').append(host).append(']') else append(host)
                    if (port != -1) append(':').append(port)
                }
                if (path != null) {
                    require(path.isEmpty() || path.startsWith("/") || (scheme == null && host == null)) {
                        "网址路径要以 / 开头"
                    }
                    append(quote(path, ":@&=+$,;/"))
                }
                if (query != null) append('?').append(quote(query, ";/?:@&=+$,[]"))
                if (fragment != null) append('#').append(quote(fragment, ";/?:@&=+$,[]"))
            }
            val built = parse(text)
            require(host == null || built.host != null) { "网址里的主机名无效" }
            return built
        }

        private class Server(val userInfo: String?, val host: String, val port: Int)

        private fun parseServer(authority: String): Server? {
            val at = authority.indexOf('@')
            val userInfo = if (at >= 0) authority.substring(0, at) else null
            val hostPort = if (at >= 0) authority.substring(at + 1) else authority
            if (userInfo != null && !legal(userInfo, ";:&=+$,")) return null
            val host: String
            val portText: String?
            if (hostPort.startsWith("[")) {
                val close = hostPort.indexOf(']')
                if (close < 0) return null
                host = hostPort.substring(0, close + 1)
                val tail = hostPort.substring(close + 1)
                if (tail.isNotEmpty() && !tail.startsWith(":")) return null
                portText = if (tail.isEmpty()) null else tail.substring(1)
                val address = host.substring(1, host.length - 1)
                if (':' !in address || !address.all { it.isHex() || it == ':' || it == '.' || it == '%' }) return null
            } else {
                val colon = hostPort.indexOf(':')
                host = if (colon >= 0) hostPort.substring(0, colon) else hostPort
                portText = if (colon >= 0) hostPort.substring(colon + 1) else null
                if (!isHostName(host)) return null
            }
            val port = when {
                portText.isNullOrEmpty() -> -1
                portText.all { it in '0'..'9' } -> portText.toIntOrNull() ?: return null
                else -> return null
            }
            return Server(userInfo, host, port)
        }

        private fun isHostName(host: String): Boolean {
            if (host.isEmpty()) return false
            val labels = host.removeSuffix(".").split('.')
            if (labels.any { label ->
                    label.isEmpty() || label.startsWith("-") || label.endsWith("-") ||
                        !label.all { it.isAsciiLetter() || it in '0'..'9' || it == '-' }
                }
            ) {
                return false
            }
            if (labels.last()[0].isAsciiLetter()) return true
            // 末段是数字时只能是 IPv4
            return labels.size == 4 && !host.endsWith(".") &&
                labels.all { part -> part.length <= 3 && (part.toIntOrNull() ?: -1) in 0..255 }
        }

        private const val MARKS = "-_.!~*'()"
        private const val PATH_EXTRA = ":@&=+$,;/"
        private const val QUERY_EXTRA = ":@&=+$,;/?[]"
        private const val REGISTRY_EXTRA = "$,;:@&=+"

        private fun Char.isAsciiLetter() = this in 'a'..'z' || this in 'A'..'Z'
        private fun Char.isHex() = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

        private fun isOtherCharacter(char: Char): Boolean =
            char.code >= 0x80 && !char.isISOControl() && !isSpaceSeparator(char.code)

        private fun isSpaceSeparator(code: Int): Boolean = code == 0x00A0 || code == 0x1680 ||
            code in 0x2000..0x200A || code == 0x2028 || code == 0x2029 || code == 0x202F ||
            code == 0x205F || code == 0x3000

        private fun legal(text: String, extra: String): Boolean {
            var index = 0
            while (index < text.length) {
                val char = text[index]
                if (char == '%') {
                    if (index + 2 >= text.length || !text[index + 1].isHex() || !text[index + 2].isHex()) return false
                    index += 3
                    continue
                }
                val ok = char.isAsciiLetter() || char in '0'..'9' || char in MARKS || char in extra ||
                    isOtherCharacter(char)
                if (!ok) return false
                index++
            }
            return true
        }

        private fun quote(text: String, extra: String): String {
            val out = StringBuilder()
            var index = 0
            while (index < text.length) {
                val char = text[index]
                val keep = char.isAsciiLetter() || char in '0'..'9' || char in MARKS || char in extra ||
                    isOtherCharacter(char)
                if (keep) {
                    out.append(char)
                    index++
                } else {
                    val width = if (char.isHighSurrogate() && index + 1 < text.length) 2 else 1
                    appendEscaped(out, text.substring(index, index + width))
                    index += width
                }
            }
            return out.toString()
        }

        private fun appendEscaped(out: StringBuilder, piece: String) {
            for (byte in piece.encodeToByteArray()) {
                val value = byte.toInt() and 0xff
                out.append('%')
                    .append("0123456789ABCDEF"[value shr 4])
                    .append("0123456789ABCDEF"[value and 0x0f])
            }
        }

        internal fun encodeNonAscii(text: String): String {
            if (text.all { it.code < 0x80 }) return text
            val out = StringBuilder()
            var index = 0
            while (index < text.length) {
                val char = text[index]
                if (char.code < 0x80) {
                    out.append(char)
                    index++
                } else {
                    val width = if (char.isHighSurrogate() && index + 1 < text.length) 2 else 1
                    appendEscaped(out, text.substring(index, index + width))
                    index += width
                }
            }
            return out.toString()
        }

        private fun decode(value: String): String {
            if ('%' !in value) return value
            val out = StringBuilder()
            var index = 0
            var pending = ByteArray(value.length / 3)
            var count = 0
            fun flush() {
                if (count > 0) out.append(pending.decodeToString(0, count))
                count = 0
            }
            while (index < value.length) {
                if (value[index] == '%' && index + 2 < value.length) {
                    pending[count++] = value.substring(index + 1, index + 3).toInt(16).toByte()
                    index += 3
                } else {
                    flush()
                    out.append(value[index])
                    index++
                }
            }
            flush()
            return out.toString()
        }

        private class Segment(val name: String, val slash: Boolean)

        internal fun normalizePath(path: String): String {
            val absolute = path.startsWith("/")
            var changed = path.startsWith("//")
            val segments = ArrayList<Segment>()
            var index = 0
            while (index < path.length && path[index] == '/') index++
            while (index < path.length) {
                val start = index
                while (index < path.length && path[index] != '/') index++
                val name = path.substring(start, index)
                val slash = index < path.length
                if (slash) index++
                while (index < path.length && path[index] == '/') {
                    index++
                    changed = true
                }
                if (name == "." || name == "..") changed = true
                segments += Segment(name, slash)
            }
            if (!changed) return path
            val kept = ArrayList<Segment>()
            for (segment in segments) {
                when (segment.name) {
                    "." -> Unit
                    ".." -> {
                        val last = kept.lastOrNull()
                        if (last != null && last.name != "..") kept.removeAt(kept.lastIndex) else kept += segment
                    }
                    else -> kept += segment
                }
            }
            return buildString {
                if (absolute) append('/')
                else if (kept.firstOrNull()?.name?.contains(':') == true) append("./")
                for (segment in kept) {
                    append(segment.name)
                    if (segment.slash) append('/')
                }
            }
        }
    }
}
