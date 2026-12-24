package dev.mobwriter.app.core.net

import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.setBody
import io.ktor.client.request.url
import io.ktor.client.statement.HttpResponse as ClientResponse
import io.ktor.client.statement.bodyAsBytes
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.content.ByteArrayContent

/** 浏览器里的请求由浏览器自己跟随重定向，手动处理只能拿到看不见内容的响应。 */
internal expect val browserFollowsRedirects: Boolean

/** 各端引擎由 classpath 决定。重定向交给调用处按自己的规则处理。 */
internal val sharedHttpClient: HttpClient by lazy {
    HttpClient {
        followRedirects = browserFollowsRedirects
        expectSuccess = false
        install(HttpTimeout)
    }
}

internal class HttpTimeouts(
    val connectMillis: Long? = 20_000,
    val socketMillis: Long? = 90_000,
    val requestMillis: Long? = null,
)

internal class RawResponse(val code: Int, val bytes: ByteArray, val location: String?, val lockToken: String?)

/** 发一次请求，读完响应体后交给 [handle]。不在这里处理重定向。 */
internal suspend fun <T> httpExecute(
    method: String,
    url: String,
    headers: Map<String, String>,
    body: ByteArray?,
    contentType: String?,
    timeouts: HttpTimeouts,
    handle: suspend (ClientResponse) -> T,
): T = sharedHttpClient.prepareRequest {
    url(WebUri.encodeNonAscii(url.replace(" ", "%20")))
    this.method = HttpMethod(method)
    headers.forEach { (name, value) -> header(name, value) }
    if (body != null) {
        setBody(ByteArrayContent(body, contentType?.let(ContentType::parse)))
    }
    timeout {
        timeouts.connectMillis?.let { connectTimeoutMillis = it }
        timeouts.socketMillis?.let { socketTimeoutMillis = it }
        timeouts.requestMillis?.let { requestTimeoutMillis = it }
    }
}.execute { response -> handle(response) }

internal suspend fun httpCall(
    method: String,
    url: String,
    headers: Map<String, String> = emptyMap(),
    body: ByteArray? = null,
    contentType: String? = null,
    timeouts: HttpTimeouts = HttpTimeouts(),
): RawResponse = httpExecute(method, url, headers, body, contentType, timeouts) { response ->
    RawResponse(response.status.value, response.bodyAsBytes(), response.headers["Location"], response.headers["Lock-Token"])
}

internal fun isRedirectCode(code: Int): Boolean =
    code == 300 || code == 301 || code == 302 || code == 303 || code == 307 || code == 308
