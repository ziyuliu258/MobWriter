package dev.mobwriter.app.data

import dev.mobwriter.app.core.model.AccountSession
import dev.mobwriter.app.core.model.BlogAccount
import dev.mobwriter.app.core.model.BlogSettings
import dev.mobwriter.app.core.model.ImageCompressTier
import dev.mobwriter.app.core.model.ImageMode
import dev.mobwriter.app.core.model.PostDocument
import dev.mobwriter.app.core.model.PostSummary
import dev.mobwriter.app.core.nameUuid
import dev.mobwriter.app.core.newId
import dev.mobwriter.app.platform.AppPlatform
import dev.mobwriter.app.platform.Preferences
import kotlin.io.encoding.Base64
import kotlin.math.floor
import kotlin.time.Clock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.number
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal class AccountStore internal constructor(
    private val prefs: Preferences,
) {
    constructor(platform: AppPlatform, cloudScope: String = "") : this(openPrefs(platform, cloudScope))

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun load(): AccountSession {
        val raw = prefs.string(ACCOUNTS)
        if (raw != null) {
            val session = runCatching { json.decodeFromString<AccountSession>(raw) }.getOrNull()
                ?: return AccountSession()
            dropLegacyKeys()
            return session
        }
        val legacy = readLegacy()
        if (legacy.owner.isBlank() && legacy.repo.isBlank() && legacy.token.isBlank()) {
            return AccountSession()
        }
        val id = newId()
        val session = AccountSession(accounts = listOf(BlogAccount(id, legacy)), activeId = id)
        save(session)
        return session
    }

    fun save(session: AccountSession) {
        val encoded = json.encodeToString(session)
        val stale = legacyKeys()
        prefs.edit {
            put(ACCOUNTS, encoded)
            stale.forEach { remove(it) }
        }
    }

    private fun dropLegacyKeys() {
        val stale = legacyKeys()
        if (stale.isEmpty()) return
        prefs.edit { stale.forEach { remove(it) } }
    }

    private fun legacyKeys(): Set<String> = prefs.keys.filter { it != ACCOUNTS }.toSet()

    private fun readLegacy(): BlogSettings = BlogSettings(
        owner = prefs.string("owner") ?: "",
        repo = prefs.string("repo") ?: "",
        branch = prefs.string("branch") ?: "main",
        postsPath = prefs.string("posts") ?: "source/_posts",
        imageMode = if ((prefs.string("images") ?: "post") == "source") ImageMode.SourceImages else ImageMode.PostFolder,
        autoBuild = prefs.boolean("auto", true),
        workflow = prefs.string("workflow") ?: "publish.yml",
        token = prefs.string("token") ?: "",
    )

    companion object {
        private const val ACCOUNTS = "accounts"

        /** 密码或令牌等私密凭据只允许存到加密偏好里；加密失效时不回退到明文存储。 */
        private fun openPrefs(platform: AppPlatform, scope: String): Preferences {
            val name = if (scope.isEmpty()) "mobwriter.settings" else "mobwriter.settings." + nameUuid(scope.encodeToByteArray())
            return platform.securePreferences(name)
        }
    }
}

class DraftStore(platform: AppPlatform, accountId: String = "") {
    private val files = platform.files
    private val directory = "$ROOT/${draftFolderName(accountId)}"
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }
    private val compact = Json { ignoreUnknownKeys = true }

    fun save(key: String, document: PostDocument) {
        val stored = StoredDraft(Clock.System.now().toEpochMilliseconds(), document, key)
        files.write("$directory/$key.json", json.encodeToString(stored).encodeToByteArray())
    }

    fun load(key: String): StoredDraft? {
        val bytes = files.read("$directory/$key.json") ?: return null
        return runCatching { json.decodeFromString<StoredDraft>(bytes.decodeToString()) }.getOrNull()
    }

    fun delete(key: String) {
        files.delete("$directory/$key.json")
    }

    /** 上次拉到的文章列表（只在这台手机上，跟草稿放在同一个账号目录里，删账号一起删）。[source] 换了仓库就作废。 */
    fun loadCatalog(source: String): List<PostSummary>? = runCatching {
        val bytes = files.read("$directory/$CATALOG") ?: return@runCatching null
        compact.decodeFromString<StoredCatalog>(bytes.decodeToString()).takeIf { it.source == source }?.posts
    }.getOrNull()

    fun saveCatalog(source: String, posts: List<PostSummary>) {
        runCatching {
            files.write("$directory/$CATALOG", compact.encodeToString(StoredCatalog(source, posts)).encodeToByteArray())
        }
    }

    fun list(): List<StoredDraft> =
        files.list(directory)
            .filter(::isJson)
            .mapNotNull { name ->
                runCatching {
                    json.decodeFromString<StoredDraft>(files.read("$directory/$name")!!.decodeToString())
                }.getOrNull()
            }
            .sortedByDescending { it.savedAt }

    companion object {
        fun keyForRemote(path: String): String =
            "p-" + Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).encode(path.encodeToByteArray())

        fun newKey(): String = "n-" + newId()

        /** 只删除这一个账号的草稿目录。 */
        fun deleteAccountFiles(platform: AppPlatform, accountId: String) {
            val folder = draftFolderName(accountId)
            if (folder == SIGNED_OUT) return
            platform.files.deleteTree("$ROOT/$folder")
        }

        /** 升级前的草稿直接放在 drafts 目录。迁到当时正在使用的账号下面，别的账号碰不到。 */
        fun migrateLooseDrafts(platform: AppPlatform, accountId: String?) {
            val folder = accountId?.let(::draftFolderName) ?: return
            if (folder == SIGNED_OUT) return
            val files = platform.files
            for (name in files.list(ROOT).filter(::isJson)) {
                val source = "$ROOT/$name"
                val target = "$ROOT/$folder/$name"
                if (!files.exists(target)) {
                    val bytes = files.read(source) ?: continue
                    files.write(target, bytes)
                }
                if (files.exists(target)) files.delete(source)
            }
        }

        private fun isJson(name: String): Boolean = name.substringAfterLast('.', "") == "json"

        private fun draftFolderName(accountId: String): String {
            val cleaned = accountId.trim()
            if (cleaned.isEmpty() || cleaned.contains('/') || cleaned.contains('\\') || cleaned.contains("..")) {
                return SIGNED_OUT
            }
            return cleaned
        }

        private const val ROOT = "drafts"
        private const val SIGNED_OUT = "_signed_out"

        /** 扩展名不是 json，草稿列表不会把它当草稿读。 */
        private const val CATALOG = ".posts.cache"
    }
}

@Serializable
data class StoredDraft(val savedAt: Long, val document: PostDocument, val key: String = "")

object ImageIntake {
    const val MAX_IMAGE_BYTES = 12 * 1024 * 1024

    /** 解码失败时的提示。原图可能带定位信息，不能落盘或上传。 */
    internal const val UNDECODABLE_MESSAGE = "这张图片无法解码，没有插入。原图不会保存，以免定位和设备信息被带出去。"

    /** 写入结果。体积是插入前的原文件字节，和重新编码后的文件字节。 */
    data class SavedImage(
        val path: String,
        val originalBytes: Int,
        val savedBytes: Long,
        val tier: ImageCompressTier,
    ) {
        fun summary(): String =
            "${tier.label()} · ${formatBytes(originalBytes.toLong())} → ${formatBytes(savedBytes)}"
    }

    sealed interface SaveResult {
        data class Saved(val image: SavedImage) : SaveResult
        data class Rejected(val message: String) : SaveResult
    }

    /**
     * 沿用插入时的缩放和有损 WebP 编码。[tier] 只改最长边和质量。
     * 默认 [ImageCompressTier.Standard]：最长边 1920，质量 80。方向先应用，EXIF 不写回。
     * 解码失败时不写原文件。
     */
    fun save(
        platform: AppPlatform,
        bytes: ByteArray,
        tier: ImageCompressTier = ImageCompressTier.Standard,
    ): SaveResult {
        val encoded = platform.images.compressWebp(bytes, tier.maxEdge, tier.webpQuality)
        if (encoded == null || encoded.isEmpty()) {
            return if (platform.images.decode(bytes, 64) == null) {
                SaveResult.Rejected(UNDECODABLE_MESSAGE)
            } else {
                SaveResult.Rejected("这张图片无法编码，没有插入。原图不会保存，以免定位和设备信息被带出去。")
            }
        }
        val now = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault())
        fun two(value: Int) = value.toString().padStart(2, '0')
        val stamp = "${now.year}${two(now.month.number)}${two(now.day)}-${two(now.hour)}${two(now.minute)}${two(now.second)}"
        val path = "images/img-$stamp-${newId().take(8)}.webp"
        platform.files.write(path, encoded)
        return SaveResult.Saved(SavedImage(platform.files.locate(path), bytes.size, encoded.size.toLong(), tier))
    }
}

internal fun ImageCompressTier.label(): String = when (this) {
    ImageCompressTier.Clear -> "清晰"
    ImageCompressTier.Standard -> "标准"
    ImageCompressTier.Compact -> "省空间"
}

internal fun ImageCompressTier.detail(): String = "最长边 $maxEdge，WebP 质量 $webpQuality"

internal fun formatBytes(bytes: Long): String {
    val safe = bytes.coerceAtLeast(0)
    if (safe < 1024L) return "$safe B"
    val kib = safe / 1024.0
    if (kib < 1024.0) return "${oneDecimal(kib)} KiB"
    return "${oneDecimal(kib / 1024.0)} MiB"
}

/** 保留一位小数，五入。和 `String.format(Locale.US, "%.1f", value)` 对非负数结果一致。 */
private fun oneDecimal(value: Double): String {
    val tenths = floor(value * 10 + 0.5).toLong()
    return "${tenths / 10}.${tenths % 10}"
}

@Serializable
private data class StoredCatalog(val source: String, val posts: List<PostSummary>)
