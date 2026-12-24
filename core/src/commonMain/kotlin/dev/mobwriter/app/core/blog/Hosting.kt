package dev.mobwriter.app.core.blog

import dev.mobwriter.app.core.Blake3
import dev.mobwriter.app.core.attempt
import dev.mobwriter.app.core.github.GitHubClient
import dev.mobwriter.app.core.model.BlogException
import dev.mobwriter.app.core.model.BlogSettings
import dev.mobwriter.app.core.net.HttpTimeouts
import dev.mobwriter.app.core.net.WebUri
import dev.mobwriter.app.core.net.httpCall
import dev.mobwriter.app.core.sha1Hex
import kotlin.io.encoding.Base64
import kotlin.random.Random
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*

internal interface StaticDestination {
    suspend fun read(path: String): ByteArray
    suspend fun exists(path: String): Boolean
    suspend fun publish(files: Map<String, ByteArray>, message: String)
}

internal suspend fun staticDestination(settings: BlogSettings, github: GitHubClient): StaticDestination {
    if (settings.hosting?.provider == "webdav") return DavDestination(settings)
    if (settings.hosting != null) return CloudDestination.open(settings)
    val head = github.branchHead(settings.owner, settings.repo, settings.branch)
    fun full(path: String) = listOfNotNull(settings.outputDirectory?.takeIf(String::isNotEmpty), path).joinToString("/")
    return object : StaticDestination {
        override suspend fun read(path: String) = github.readBytes(settings.owner, settings.repo, full(path), head)
        override suspend fun exists(path: String) = github.fileExists(settings.owner, settings.repo, full(path), head)
        override suspend fun publish(files: Map<String, ByteArray>, message: String) =
            github.commitFiles(settings.owner, settings.repo, settings.branch, head, files.mapKeys { full(it.key) }, message)
    }
}

suspend fun verifyHosting(settings: BlogSettings, github: GitHubClient) {
    if (settings.hosting == null) github.verifyRepository(settings.owner, settings.repo, settings.branch)
    else {
        val source = staticDestination(settings, github)
        val site = PublishedSite.read(settings.siteUrl) { source.read("mobwriter/site.json") }
        require(site.hosting == settings.hosting && site.outputDirectory == settings.outputDirectory) { "发布项目与博客网址不匹配。" }
    }
}

internal fun assetUrl(base: WebUri, path: String): String {
    require(PublishedSite.safePath(path))
    return base.resolve(WebUri.of(null, null, null, -1, "./$path", null, null)).toASCIIString()
}

internal data class HostingResponse(val code: Int, val bytes: ByteArray, val lockToken: String?) {
    fun checked(): ByteArray {
        if (code !in 200..299) throw BlogException("托管平台请求失败（$code）。", code)
        return bytes
    }
}

internal object HostingHttp {
    const val JSON_TYPE = "application/json"
    private val timeouts = HttpTimeouts(requestMillis = 90_000)

    /** 不跟随重定向。浏览器里由浏览器决定。 */
    suspend fun call(method: String, url: String, authorization: String? = null, body: ByteArray? = null,
             contentType: String? = null, headers: Map<String, String> = emptyMap()): HostingResponse {
        val all = buildMap {
            if (authorization != null) put("Authorization", authorization)
            put("Cache-Control", "no-cache")
            putAll(headers)
        }
        val response = httpCall(method, url, all, body, contentType, timeouts)
        return HostingResponse(response.code, response.bytes, response.lockToken)
    }
}

@Serializable
internal data class DeployAsset(val size: Int, val sha: String, val cf: String) {
    companion object {
        fun of(name: String, bytes: ByteArray): DeployAsset {
            val extension = name.substringAfterLast('/').substringAfterLast('.', "")
            val hash = Blake3.hash(Base64.Default.encode(bytes).encodeToByteArray() + extension.encodeToByteArray(), 16)
            return DeployAsset(bytes.size, sha1Hex(bytes), hash.joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') })
        }
    }
}

/** Only enabled for a dedicated, fully static Pages/Vercel project. The plugin
 * inventories the complete output. Read unchanged bytes from the pinned production
 * deployment, never from mutable site aliases or other user-supplied hosts. */
internal class CloudDestination private constructor(private val settings: BlogSettings) : StaticDestination {
    private val target = requireNotNull(settings.hosting)
    private val cloudflare = target.provider == "cloudflare"
    private val bearer = "Bearer ${settings.token}"
    private val cfBase = "https://api.cloudflare.com/client/v4"
    private val projectEndpoint = if (cloudflare) "$cfBase/accounts/${target.account}/pages/projects/${target.project}"
        else "https://api.vercel.com/v9/projects/${target.project}"
    private val teamQuery = if (!cloudflare && target.account.isNotEmpty()) "?teamId=${target.account}" else ""
    private lateinit var deployed: Pair<String, String>
    private lateinit var deploymentUrl: WebUri
    private val inventoryPath = "mobwriter/files.json"
    private var cachedCatalog: ByteArray? = null
    private var cachedInventory: Map<String, DeployAsset>? = null

    private suspend fun catalogBytes(): ByteArray = cachedCatalog ?: download(inventoryPath).also { cachedCatalog = it }

    private suspend fun inventory(): Map<String, DeployAsset> = cachedInventory ?: run {
        Json.decodeFromString<Map<String, DeployAsset>>(catalogBytes().decodeToString()).also { assets ->
            require("index.html" in assets && "mobwriter/site.json" in assets && assets.keys.all(PublishedSite::safePath)) {
                "站点未提供完整的静态文件清单。"
            }
        }.also { cachedInventory = it }
    }

    private suspend fun prepare() {
        require(cloudflare || target.provider == "vercel")
        deployed = production()
        val host = deployed.second.removePrefix("https://").trimEnd('/')
        require(host.matches(Regex("[A-Za-z0-9.-]+")) && host.endsWith(if (cloudflare) ".pages.dev" else ".vercel.app"))
        deploymentUrl = WebUri("https://$host/" + settings.outputDirectory.orEmpty().trim('/').let { if (it.isEmpty()) "" else "$it/" })
    }

    private suspend fun api(method: String, url: String, body: ByteArray? = null, contentType: String? = null,
                            auth: String = bearer): JsonObject =
        Json.parseToJsonElement(HostingHttp.call(method, url, auth, body, contentType).checked().decodeToString()).jsonObject

    private suspend fun production(): Pair<String, String> {
        val project = api("GET", projectEndpoint + teamQuery)
        val live = if (cloudflare) {
            val info = project.getValue("result").jsonObject
            require(info.getValue("production_branch").jsonPrimitive.content == settings.branch) { "绑定的分支不是当前生产分支。" }
            info.getValue("canonical_deployment").jsonObject
        } else project.getValue("targets").jsonObject.getValue("production").jsonObject
        return live.getValue("id").jsonPrimitive.content to live.getValue("url").jsonPrimitive.content
    }

    private suspend fun download(path: String): ByteArray = HostingHttp.call("GET", assetUrl(deploymentUrl, path)).checked()
    override suspend fun read(path: String): ByteArray = download(path)
    override suspend fun exists(path: String) = inventory().containsKey(path)

    override suspend fun publish(files: Map<String, ByteArray>, message: String) {
        val assets = inventory().toMutableMap()
        files.forEach { (name, data) -> assets[name] = DeployAsset.of(name, data) }
        val catalog = Json.encodeToString(assets).encodeToByteArray()
        assets[inventoryPath] = DeployAsset.of(inventoryPath, catalog)
        suspend fun bytes(path: String): ByteArray {
            val data = if (path == inventoryPath) catalog else files[path] ?: download(path)
            require(DeployAsset.of(path, data) == assets.getValue(path)) { "站点文件与部署清单不一致，请重新构建。" }
            return data
        }
        suspend fun recheck() {
            if (production().first != deployed.first) throw BlogException("另一台设备刚完成部署，请重新发布。")
        }
        recheck()
        if (cloudflare) publishPages(assets, ::bytes, ::recheck, message) else publishVercel(assets, ::bytes, ::recheck)
    }

    private fun destination(path: String) =
        listOfNotNull(settings.outputDirectory?.takeIf(String::isNotEmpty), path).joinToString("/")

    private suspend fun publishVercel(assets: Map<String, DeployAsset>, bytes: suspend (String) -> ByteArray, recheck: suspend () -> Unit) {
        val payload = buildJsonObject {
            put("name", target.project); put("project", target.project); put("target", "production")
            put("projectSettings", buildJsonObject { put("framework", JsonNull); put("buildCommand", ""); put("installCommand", ""); put("outputDirectory", ".") })
            put("files", buildJsonArray {
                assets.forEach { (path, asset) -> add(buildJsonObject { put("file", destination(path)); put("sha", asset.sha); put("size", asset.size) }) }
            })
        }
        val create = "https://api.vercel.com/v13/deployments$teamQuery"
        suspend fun deploy() = HostingHttp.call("POST", create, bearer, payload.toString().encodeToByteArray(), HostingHttp.JSON_TYPE)
        val initial = deploy()
        if (initial.code in 200..299) return
        val error = runCatching { Json.parseToJsonElement(initial.bytes.decodeToString()).jsonObject["error"]?.jsonObject }.getOrNull()
        if (error?.get("code")?.jsonPrimitive?.content != "missing_files") initial.checked()
        val needed = error?.get("missing")?.jsonArray?.map { it.jsonPrimitive.content }?.toSet().orEmpty()
        require(needed.isNotEmpty()) { "托管平台未返回缺失文件列表。" }
        for ((path, asset) in assets.entries.distinctBy { it.value.sha }) {
            if (asset.sha !in needed) continue
            HostingHttp.call("POST", "https://api.vercel.com/v2/files$teamQuery", bearer,
                bytes(path), "application/octet-stream", mapOf("x-vercel-digest" to asset.sha)).checked()
        }
        recheck()
        deploy().checked()
    }

    private suspend fun publishPages(assets: Map<String, DeployAsset>, bytes: suspend (String) -> ByteArray, recheck: suspend () -> Unit, message: String) {
        val jwt = api("GET", "$projectEndpoint/upload-token").getValue("result").jsonObject.getValue("jwt").jsonPrimitive.content
        suspend fun assetCall(path: String, json: JsonElement) = api("POST", "$cfBase/pages/assets/$path",
            json.toString().encodeToByteArray(), HostingHttp.JSON_TYPE, "Bearer $jwt")
        val hashes = buildJsonObject { put("hashes", buildJsonArray { assets.values.map { it.cf }.distinct().forEach { add(it) } }) }
        val missing = assetCall("check-missing", hashes).getValue("result").jsonArray.map { it.jsonPrimitive.content }.toSet()
        for ((path, asset) in assets.entries.distinctBy { it.value.cf }) {
            if (asset.cf !in missing) continue
            val mime = when (path.substringAfterLast('.')) {
                "js", "mjs" -> "text/javascript"; "css" -> "text/css"; "webp" -> "image/webp"
                else -> guessContentType(path)
            }
            val content = bytes(path)
            assetCall("upload", buildJsonArray { add(buildJsonObject {
                put("key", asset.cf); put("value", Base64.Default.encode(content)); put("base64", true)
                put("metadata", buildJsonObject { put("contentType", mime) })
            }) })
        }
        assetCall("upsert-hashes", hashes)
        recheck()
        val manifest = buildJsonObject { assets.forEach { (path, asset) -> put("/" + destination(path), asset.cf) } }
        val boundary = "mobwriter-" + Random.nextLong().toULong().toString(16) + Random.nextLong().toULong().toString(16)
        val form = multipart(boundary, listOf("manifest" to manifest.toString(), "branch" to settings.branch, "commit_message" to message))
        api("POST", "$projectEndpoint/deployments", form, "multipart/form-data; boundary=$boundary")
    }

    private fun multipart(boundary: String, fields: List<Pair<String, String>>): ByteArray = buildString {
        for ((name, value) in fields) {
            append("--").append(boundary).append("\r\n")
            append("Content-Disposition: form-data; name=\"").append(name).append("\"\r\n")
            append("Content-Length: ").append(value.encodeToByteArray().size).append("\r\n\r\n")
            append(value).append("\r\n")
        }
        append("--").append(boundary).append("--\r\n")
    }.encodeToByteArray()

    companion object {
        suspend fun open(settings: BlogSettings): CloudDestination = CloudDestination(settings).also { it.prepare() }

        private val contentTypes = mapOf(
            "html" to "text/html", "htm" to "text/html", "txt" to "text/plain", "xml" to "text/xml",
            "json" to "application/json", "svg" to "image/svg+xml", "png" to "image/png", "jpg" to "image/jpeg",
            "jpeg" to "image/jpeg", "gif" to "image/gif", "avif" to "image/avif", "ico" to "image/x-icon",
            "pdf" to "application/pdf", "woff" to "font/woff", "woff2" to "font/woff2", "ttf" to "font/ttf",
            "mp3" to "audio/mpeg", "mp4" to "video/mp4", "zip" to "application/zip",
        )

        private fun guessContentType(path: String): String =
            contentTypes[path.substringAfterLast('.', "").lowercase()] ?: "application/octet-stream"
    }
}
