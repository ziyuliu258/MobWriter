package dev.mobwriter.app.core.github

import dev.mobwriter.app.core.attempt
import dev.mobwriter.app.core.model.BlogException
import dev.mobwriter.app.core.net.HttpTimeouts
import dev.mobwriter.app.core.net.PublicUrls
import dev.mobwriter.app.core.net.WebUri
import dev.mobwriter.app.core.net.httpCall
import dev.mobwriter.app.core.net.httpExecute
import dev.mobwriter.app.core.net.isRedirectCode
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.contentLength
import io.ktor.utils.io.readAvailable
import kotlin.concurrent.Volatile
import kotlin.io.encoding.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

data class HttpRequest(
    val method: String,
    val url: String,
    val headers: Map<String, String>,
    val body: String?,
    /** 二进制请求体。设置后不再使用 [body] 字符串。 */
    val bodyBytes: ByteArray? = null,
    /** 未设置时按 JSON 发送。图床上传用图片的媒体类型。 */
    val contentType: String? = null,
)

data class HttpResponse(val code: Int, val bytes: ByteArray) {
    fun text(): String = bytes.decodeToString()
}

fun interface HttpTransport {
    suspend fun execute(request: HttpRequest): HttpResponse
}

class KtorTransport : HttpTransport {
    override suspend fun execute(request: HttpRequest): HttpResponse {
        val body = when (request.method) {
            "GET", "HEAD" -> null
            else -> request.bodyBytes ?: (request.body ?: "").encodeToByteArray()
        }
        val type = if (body == null) null else request.contentType ?: "application/json; charset=utf-8"
        val authorized = request.headers.keys.any { it.equals("Authorization", ignoreCase = true) }
        var url = request.url
        var hops = 0
        while (true) {
            val response = httpCall(request.method, url, request.headers, body, type)
            if (!isRedirectCode(response.code) || hops >= 5) return HttpResponse(response.code, response.bytes)
            val location = response.location ?: return HttpResponse(response.code, response.bytes)
            hops++
            val current = parse(url)
            val next = resolve(current, location) ?: error("重定向地址无效")
            val nextScheme = next.scheme?.lowercase()
            if (current.scheme?.lowercase() == "https" && nextScheme != "https") error("重定向需要 HTTPS")
            if (authorized && (!next.host.equals(current.host, ignoreCase = true) || port(next) != port(current))) {
                error("授权请求被重定向到其他站点")
            }
            url = next.toString()
        }
    }

    /** 边下边交给 [sink]，供更新进度使用。重定向上限与 [execute] 相同。 */
    suspend fun stream(
        url: String,
        headers: Map<String, String>,
        maxBytes: Long,
        onProgress: (Float) -> Unit,
        sink: suspend (ByteArray) -> Unit,
    ) {
        var next = url
        var hops = 0
        while (true) {
            val location = httpExecute<String?>("GET", next, headers, null, null, HttpTimeouts()) { response ->
                val code = response.status.value
                if (isRedirectCode(code) && hops < 5) {
                    return@httpExecute response.headers["Location"] ?: error("下载被重定向但没有地址")
                }
                if (code !in 200..299) error("下载失败（$code）")
                val total = response.contentLength() ?: -1L
                val channel = response.bodyAsChannel()
                val buffer = ByteArray(32 * 1024)
                var downloaded = 0L
                while (true) {
                    val count = channel.readAvailable(buffer, 0, buffer.size)
                    if (count < 0) break
                    if (count == 0) continue
                    downloaded += count
                    if (downloaded > maxBytes) error("安装包太大")
                    sink(buffer.copyOf(count))
                    if (total > 0) onProgress((downloaded.toFloat() / total).coerceIn(0f, 1f))
                }
                null
            } ?: break
            hops++
            next = resolve(parse(next), location)?.toString() ?: error("下载被重定向但没有地址")
        }
        onProgress(1f)
    }

    private fun parse(url: String): WebUri = WebUri(url.replace(" ", "%20"))

    private fun resolve(base: WebUri, location: String): WebUri? {
        val next = runCatching { base.resolve(location.trim().replace(" ", "%20")) }.getOrNull() ?: return null
        val scheme = next.scheme?.lowercase()
        return next.takeIf { (scheme == "http" || scheme == "https") && !it.host.isNullOrBlank() }
    }

    private fun port(uri: WebUri): Int =
        if (uri.port != -1) uri.port else if (uri.scheme.equals("https", ignoreCase = true)) 443 else 80
}

data class RemoteEntry(val name: String, val path: String, val sha: String, val type: String)

class GitHubClient(
    private val transport: HttpTransport,
    token: String,
    private val refreshToken: (suspend () -> String?)? = null,
) {
    @Volatile
    private var currentToken: String = token
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun listDirectory(owner: String, repo: String, path: String, branch: String): List<RemoteEntry> {
        val response = call("GET", contentsUrl(owner, repo, path, branch), null)
        if (response.code == 404) {
            throw BlogException("找不到目录 $path。请确认这是 Hexo 仓库，并且文章目录填写正确。", 404)
        }
        ensure(response)
        val element = json.parseToJsonElement(response.text())
        if (element !is JsonArray) throw BlogException("「$path」不是文件夹。")
        return element.map { item ->
            val obj = item.jsonObject
            RemoteEntry(
                name = obj.text("name"),
                path = obj.text("path"),
                sha = obj.text("sha"),
                type = obj.text("type"),
            )
        }
    }

    suspend fun readText(owner: String, repo: String, path: String, branch: String): Pair<String, String> {
        val file = readObject(owner, repo, path, branch)
        return decodeText(file) to file.text("sha")
    }

    suspend fun readBytes(owner: String, repo: String, path: String, branch: String): ByteArray {
        val meta = call("GET", contentsUrl(owner, repo, path, branch), null)
        if (meta.code == 404) throw BlogException("找不到 $path", 404)
        ensure(meta)
        val file = json.parseToJsonElement(meta.text()).jsonObject
        val inline = file["content"]?.jsonPrimitive?.contentOrNull
        if (!inline.isNullOrBlank()) return mime.decode(inline)
        val sha = file.text("sha")
        if (sha.isBlank()) throw BlogException("读不到这个文件。")
        val blobUrl = "https://api.github.com/repos/${encode(owner)}/${encode(repo)}/git/blobs/${encode(sha)}"
        val raw = call("GET", blobUrl, null, accept = "application/vnd.github.raw")
        ensure(raw)
        return decodeDownloaded(owner, repo, raw.bytes)
    }

    /** 只取已有文件的 sha。没有这个文件时返回 null，不把内容读进内存。 */
    suspend fun existingContentSha(owner: String, repo: String, path: String, branch: String): String? {
        val response = call("GET", contentsUrl(owner, repo, path, branch), null)
        if (response.code == 404) return null
        ensure(response)
        val element = json.parseToJsonElement(response.text())
        if (element !is JsonObject) return null
        return element.text("sha").ifBlank { null }
    }

    suspend fun write(
        owner: String,
        repo: String,
        path: String,
        bytes: ByteArray,
        message: String,
        branch: String,
        sha: String?,
    ): String {
        val payload = buildJsonObject {
            put("message", message)
            put("content", Base64.Default.encode(bytes))
            put("branch", branch)
            if (!sha.isNullOrBlank()) put("sha", sha)
        }.toString()
        val response = call("PUT", contentsUrl(owner, repo, path, null), payload)
        if (response.code == 409 || response.code == 422) {
            throw BlogException("这篇文章刚被别处改过，请返回后重新打开再发布。", response.code)
        }
        ensure(response)
        val content = json.parseToJsonElement(response.text()).jsonObject["content"]?.jsonObject
        return content?.text("sha").orEmpty().ifBlank { sha.orEmpty() }
    }

    suspend fun delete(owner: String, repo: String, path: String, message: String, branch: String, sha: String) {
        val payload = buildJsonObject {
            put("message", message)
            put("sha", sha)
            put("branch", branch)
        }.toString()
        val response = call("DELETE", contentsUrl(owner, repo, path, null), payload)
        if (response.code == 404) return
        ensure(response)
    }

    suspend fun dispatch(owner: String, repo: String, workflow: String, branch: String): Int {
        val url = "https://api.github.com/repos/${encode(owner)}/${encode(repo)}/actions/workflows/${encode(workflow)}/dispatches"
        val payload = buildJsonObject { put("ref", branch) }.toString()
        return call("POST", url, payload).code
    }

    suspend fun branchHead(owner: String, repo: String, branch: String): String {
        val response = call("GET", "https://api.github.com/repos/${encode(owner)}/${encode(repo)}/git/ref/heads/${encodePath(branch)}", null)
        ensure(response)
        return json.parseToJsonElement(response.text()).jsonObject.getValue("object").jsonObject.text("sha")
    }

    suspend fun fileExists(owner: String, repo: String, path: String, branch: String): Boolean {
        val response = call("GET", contentsUrl(owner, repo, path, branch), null)
        if (response.code == 404) return false
        ensure(response)
        return true
    }

    suspend fun commitFiles(owner: String, repo: String, branch: String, parent: String, files: Map<String, ByteArray>, message: String) {
        val base = "https://api.github.com/repos/${encode(owner)}/${encode(repo)}/git"
        suspend fun api(method: String, path: String, body: JsonObject? = null): JsonObject {
            val response = call(method, "$base/$path", body?.toString())
            ensure(response)
            return json.parseToJsonElement(response.text()).jsonObject
        }
        val baseTree = api("GET", "commits/$parent").getValue("tree").jsonObject.text("sha")
        val entries = buildJsonArray {
            for ((path, bytes) in files) {
                val blob = api("POST", "blobs", buildJsonObject {
                    put("encoding", "base64")
                    put("content", Base64.Default.encode(bytes))
                })
                add(buildJsonObject { put("path", path); put("mode", "100644"); put("type", "blob"); put("sha", blob.text("sha")) })
            }
        }
        val tree = api("POST", "trees", buildJsonObject { put("base_tree", baseTree); put("tree", entries) })
        val commit = api("POST", "commits", buildJsonObject {
            put("tree", tree.text("sha")); put("message", message); put("parents", buildJsonArray { add(parent) })
        })
        api("PATCH", "refs/heads/${encodePath(branch)}", buildJsonObject { put("sha", commit.text("sha")); put("force", false) })
    }

    suspend fun verifyRepository(owner: String, repo: String, branch: String) {
        val url = "https://api.github.com/repos/${encode(owner)}/${encode(repo)}"
        val result = call("GET", url, null)
        ensure(result)
        val permissions = json.parseToJsonElement(result.text()).jsonObject["permissions"]?.jsonObject
        if (permissions?.text("push") == "false") throw BlogException("此账号没有这个项目的写入权限。")
        ensure(call("GET", "$url/branches/${encode(branch)}", null))
    }

    suspend fun listBranches(owner: String, repo: String): List<String> {
        val response = call("GET", "https://api.github.com/repos/${encode(owner)}/${encode(repo)}/branches?per_page=20", null)
        ensure(response)
        val element = json.parseToJsonElement(response.text())
        if (element !is JsonArray) return emptyList()
        return element.mapNotNull { it.jsonObject.text("name").takeIf(String::isNotBlank) }
    }

    suspend fun listTreePaths(owner: String, repo: String, branch: String): List<RemoteEntry>? {
        val url = "https://api.github.com/repos/${encode(owner)}/${encode(repo)}/git/trees/${encodePath(branch)}?recursive=1"
        val response = call("GET", url, null)
        if (response.code !in 200..299) return null
        val root = runCatching { json.parseToJsonElement(response.text()).jsonObject }.getOrNull() ?: return null
        if (root["truncated"]?.jsonPrimitive?.contentOrNull == "true") return null
        val tree = root["tree"] as? JsonArray ?: return null
        return tree.mapNotNull { item ->
            val obj = item.jsonObject
            if (obj.text("type") != "blob") return@mapNotNull null
            val path = obj.text("path")
            if (path.isBlank()) return@mapNotNull null
            RemoteEntry(
                name = path.substringAfterLast('/'),
                path = path,
                sha = obj.text("sha"),
                type = "file",
            )
        }
    }

    suspend fun readPublicFile(url: String): ByteArray {
        require(WebUri(url).scheme == "https")
        val result = transport.execute(HttpRequest("GET", url, mapOf("User-Agent" to "MobWriter", "Cache-Control" to "no-cache"), null))
        if (result.code !in 200..299) throw BlogException("读不到博客页面（${result.code}）。请确认网址及博客插件。", result.code)
        return result.bytes
    }

    /** 读取公开网页或订阅源。明文 HTTP 只允许本机；其他 http 在发出请求前拒绝。 */
    suspend fun readPublicText(url: String): String {
        PublicUrls.requireFetchable(url)
        val result = transport.execute(
            HttpRequest(
                method = "GET",
                url = url,
                headers = mapOf(
                    "User-Agent" to "MobWriter",
                    "Accept" to "text/html,application/xhtml+xml,application/xml,text/xml,application/json;q=0.9,*/*;q=0.8",
                    "Cache-Control" to "no-cache",
                ),
                body = null,
            ),
        )
        if (result.code !in 200..299) throw BlogException("无法打开页面（${result.code}）。", result.code)
        return result.text()
    }

    /** 拉取站点上的图片。不附带 GitHub 令牌。 */
    suspend fun readPublicBytes(url: String): ByteArray {
        PublicUrls.requireFetchable(url, "图片需使用 HTTPS。明文 HTTP 无法加载。")
        val response = transport.execute(
            HttpRequest(
                method = "GET",
                url = url,
                headers = mapOf(
                    "Accept" to "image/*,*/*",
                    "User-Agent" to "MobWriter",
                ),
                body = null,
            ),
        )
        if (response.code !in 200..299 || response.bytes.isEmpty()) {
            throw BlogException("头像加载失败", response.code)
        }
        return response.bytes
    }

    private suspend fun readObject(owner: String, repo: String, path: String, branch: String): JsonObject {
        val response = call("GET", contentsUrl(owner, repo, path, branch), null)
        if (response.code == 404) throw BlogException("找不到 $path", 404)
        ensure(response)
        val element = json.parseToJsonElement(response.text())
        if (element !is JsonObject) throw BlogException("$path 不是文件")
        return element
    }

    private suspend fun decodeDownloaded(owner: String, repo: String, bytes: ByteArray): ByteArray {
        if (bytes.isEmpty() || bytes[0] != '{'.code.toByte()) return bytes
        val file = json.parseToJsonElement(bytes.decodeToString()).jsonObject
        val inline = file["content"]?.jsonPrimitive?.contentOrNull
        if (!inline.isNullOrBlank()) return mime.decode(inline)
        val sha = file.text("sha")
        if (sha.isBlank()) throw BlogException("读不到这个文件。")
        val blobUrl = "https://api.github.com/repos/${encode(owner)}/${encode(repo)}/git/blobs/${encode(sha)}"
        val raw = call("GET", blobUrl, null, accept = "application/vnd.github.raw")
        ensure(raw)
        if (raw.bytes.isNotEmpty() && raw.bytes[0] == '{'.code.toByte()) {
            val nested = json.parseToJsonElement(raw.text()).jsonObject["content"]?.jsonPrimitive?.contentOrNull
            if (!nested.isNullOrBlank()) return mime.decode(nested)
        }
        return raw.bytes
    }

    private suspend fun call(
        method: String,
        url: String,
        body: String?,
        accept: String = "application/vnd.github+json",
    ): HttpResponse {
        if (currentToken.isBlank() && refreshToken != null) {
            refreshToken.invoke()?.takeIf(String::isNotBlank)?.let { currentToken = it }
        }
        if (currentToken.isBlank()) throw BlogException("还没有填写 GitHub 令牌。")
        suspend fun executeWith(tok: String): HttpResponse = transport.execute(
            HttpRequest(
                method = method,
                url = url,
                headers = mapOf(
                    "Authorization" to "Bearer $tok",
                    "Accept" to accept,
                    "X-GitHub-Api-Version" to "2022-11-28",
                    "User-Agent" to "MobWriter",
                ),
                body = body,
            ),
        )
        val first = executeWith(currentToken)
        if (first.code == 401 && refreshToken != null) {
            val fresh = refreshToken.invoke()?.takeIf(String::isNotBlank)
            if (fresh != null && fresh != currentToken) {
                currentToken = fresh
                return executeWith(fresh)
            }
        }
        return first
    }

    private fun ensure(response: HttpResponse) {
        if (response.code in 200..299) return
        val message = runCatching {
            json.parseToJsonElement(response.text()).jsonObject["message"]?.jsonPrimitive?.contentOrNull
        }.getOrNull()
        val text = when (response.code) {
            401 -> "令牌无效或已过期。"
            403 -> message ?: "没有权限写入这个仓库。令牌需要内容读写，自动构建还需要 Actions 权限。"
            404 -> message ?: "找不到仓库或文件。"
            else -> message ?: "GitHub 请求失败（${response.code}）。"
        }
        throw BlogException(text, response.code)
    }

    private fun decodeText(file: JsonObject): String {
        val encoded = file["content"]?.jsonPrimitive?.contentOrNull
            ?: throw BlogException("这篇文件太大，手机端暂时打不开。")
        return mime.decode(encoded).decodeToString()
    }

    private fun JsonObject.text(name: String): String =
        this[name]?.jsonPrimitive?.contentOrNull.orEmpty()

    companion object {
        private val mime = Base64.Mime.withPadding(Base64.PaddingOption.PRESENT_OPTIONAL)

        fun encodePath(path: String): String =
            path.trim().trim('/').split('/').filter { it.isNotEmpty() }.joinToString("/") { encode(it) }

        /** 与 `URLEncoder` 一致，只是空格写成 `%20`。 */
        fun encode(value: String): String {
            val out = StringBuilder()
            for (byte in value.encodeToByteArray()) {
                val code = byte.toInt() and 0xff
                val char = code.toChar()
                if (char in 'a'..'z' || char in 'A'..'Z' || char in '0'..'9' || char in ".-*_") {
                    out.append(char)
                } else {
                    out.append('%').append(code.toString(16).uppercase().padStart(2, '0'))
                }
            }
            return out.toString()
        }

        fun contentsUrl(owner: String, repo: String, path: String, branch: String?): String {
            val encoded = encodePath(path)
            val base = if (encoded.isEmpty()) {
                "https://api.github.com/repos/${encode(owner)}/${encode(repo)}/contents"
            } else {
                "https://api.github.com/repos/${encode(owner)}/${encode(repo)}/contents/$encoded"
            }
            return if (branch.isNullOrBlank()) base else "$base?ref=${encode(branch)}"
        }
    }
}
