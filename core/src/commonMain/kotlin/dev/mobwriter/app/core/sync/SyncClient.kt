package dev.mobwriter.app.core.sync

import dev.mobwriter.app.core.github.HttpRequest
import dev.mobwriter.app.core.github.KtorTransport
import dev.mobwriter.app.core.net.HttpTimeouts
import dev.mobwriter.app.core.net.WebUri
import dev.mobwriter.app.core.net.httpCall
import dev.mobwriter.app.core.update.AppUpdate
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.IOException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

@Serializable
data class SyncSession(
    val userId: String,
    val username: String,
    val token: String,
    val nickname: String = "",
    val avatar: String = "",
)

@Serializable
data class Profile(
    val userId: String,
    val username: String,
    val nickname: String = "",
    val avatar: String = "",
)

@Serializable
data class Manuscript(val id: String, val revision: Long, val kind: String, val title: String, val markdown: String)

@Serializable
data class DocumentChange(val id: String, val revision: Long)

@Serializable
data class ChangePage(val changes: List<DocumentChange>, val cursor: Long, val more: Boolean)

@Serializable
data class ProviderStatus(val provider: String, val available: Boolean, val linked: Boolean, val installUrl: String = "")

@Serializable
data class GitHubTokenInfo(val accessToken: String, val expiresAt: Long = 0, val installUrl: String = "")

@Serializable
data class GitHubRepository(
    val owner: String,
    val name: String,
    val defaultBranch: String = "main",
    val private: Boolean = false,
    val hasPages: Boolean = false,
    val homepage: String = "",
    val canPush: Boolean = true,
)

@Serializable
data class GitHubRepositoryList(
    val installUrl: String = "",
    val repositories: List<GitHubRepository> = emptyList(),
)

class SyncError(val status: Int, message: String) : IOException(message)
data class SaveResult(val document: Manuscript, val conflict: Boolean)

class SyncClient(address: String, private val token: String = "") {
    private val base = normalize(address)
    private val json = Json { ignoreUnknownKeys = true }
    private suspend fun call(method: String, path: String, body: String? = null, conflictAllowed: Boolean = false): Pair<Int, String> {
        val headers = if (token.isNotBlank()) mapOf("Authorization" to "Bearer $token") else emptyMap()
        val response = httpCall(
            method, "$base/v1/$path", headers, body?.encodeToByteArray(),
            if (body == null) null else "application/json; charset=utf-8", timeouts,
        )
        val text = response.bytes.decodeToString()
        if (response.code !in 200..299 && !(response.code == 409 && conflictAllowed)) {
            val detail = runCatching { json.parseToJsonElement(text).jsonObject["error"]?.jsonPrimitive?.content }.getOrNull()
            throw SyncError(response.code, detail ?: "同步服务请求失败（${response.code}）")
        }
        return response.code to text
    }

    suspend fun register(username: String, password: String) {
        val body = buildJsonObject {
            put("username", username.trim())
            put("password", password)
            put("createSession", false)
        }
        call("POST", "accounts", body.toString())
    }

    suspend fun login(username: String, password: String): SyncSession {
        val body = buildJsonObject { put("username", username.trim()); put("password", password) }
        return json.decodeFromString(call("POST", "sessions", body.toString()).second)
    }

    suspend fun providers(): List<ProviderStatus> = json.decodeFromString(call("GET", "providers").second)
    suspend fun githubToken(): GitHubTokenInfo = json.decodeFromString(call("GET", "providers/github/token").second)
    suspend fun githubRepositories(): GitHubRepositoryList = json.decodeFromString(call("GET", "providers/github/repositories").second)
    suspend fun profile(): Profile = json.decodeFromString(call("GET", "profile").second)

    suspend fun updateProfile(nickname: String? = null, avatar: String? = null, username: String? = null): Profile {
        val body = buildJsonObject {
            if (nickname != null) put("nickname", nickname)
            if (avatar != null) put("avatar", avatar)
            if (username != null) put("username", username)
        }
        return json.decodeFromString(call("PATCH", "profile", body.toString()).second)
    }
    suspend fun authorize(provider: String): String {
        require(provider in setOf("github", "cloudflare", "vercel"))
        val url = json.parseToJsonElement(call("POST", "providers/$provider", "{}").second).jsonObject.getValue("url").jsonPrimitive.content
        require(url.startsWith("$base/v1/oauth/start/"))
        return url
    }
    suspend fun confirmAuthorization(receipt: String) {
        call("POST", "oauth/finish", buildJsonObject { put("receipt", receipt) }.toString())
    }
    suspend fun disconnect(provider: String) {
        require(provider in setOf("github", "cloudflare", "vercel"))
        call("DELETE", "providers/$provider")
    }

    suspend fun logout() { call("DELETE", "sessions/current") }
    suspend fun changes(after: Long): ChangePage = json.decodeFromString(call("GET", "documents?after=$after").second)
    suspend fun get(id: String): Manuscript = json.decodeFromString(call("GET", "documents/${documentId(id)}").second)
    suspend fun put(doc: Manuscript): SaveResult {
        val body = buildJsonObject {
            put("baseRevision", doc.revision); put("kind", doc.kind); put("title", doc.title); put("markdown", doc.markdown)
        }
        val (code, text) = call("PUT", "documents/${documentId(doc.id)}", body.toString(), conflictAllowed = true)
        return SaveResult(json.decodeFromString(text), code == 409)
    }

    @OptIn(ExperimentalUuidApi::class)
    private fun documentId(id: String): String = Uuid.parse(id).toString()

    companion object {
        private val timeouts = HttpTimeouts(requestMillis = 45_000)

        suspend fun officialAddress(owner: String, repo: String): String {
            require(AppUpdate.isRepositorySlug(owner) && AppUpdate.isRepositorySlug(repo))
            // The account directory belongs to the release that introduced the service.
            // It can be updated independently of subsequent app releases.
            val directory = "https://github.com/$owner/$repo/releases/download/v0.2.0/account-service.json"
            // 目录地址会跳到发布附件的域名，这里不带任何凭据，允许跟随
            val response = withTimeoutOrNull(15_000) {
                KtorTransport().execute(HttpRequest("GET", directory, emptyMap(), null))
            } ?: throw IOException("Account service unavailable")
            if (response.code !in 200..299) throw IOException("Account service unavailable")
            require(response.bytes.size <= 4096) { "Account directory too large" }
            val origin = Json.parseToJsonElement(response.bytes.decodeToString())
                .jsonObject.getValue("accountService").jsonPrimitive.content
            return normalize(origin)
        }

        fun normalize(address: String): String {
            val message = "请输入同步服务器的 HTTPS 地址。"
            val url = runCatching { WebUri(address.trim()).normalize() }.getOrNull()
            val host = url?.host
            require(
                url != null && host != null && url.scheme.equals("https", ignoreCase = true) &&
                    url.rawUserInfo == null && url.rawQuery == null && url.rawFragment == null,
            ) { message }
            val port = if (url.port == -1 || url.port == 443) "" else ":${url.port}"
            return "https://${host.lowercase()}$port${url.rawPath.orEmpty()}".trimEnd('/')
        }
    }
}
