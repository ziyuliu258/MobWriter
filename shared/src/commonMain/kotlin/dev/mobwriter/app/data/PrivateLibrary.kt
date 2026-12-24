package dev.mobwriter.app.data

import dev.mobwriter.app.core.IoDispatcher
import dev.mobwriter.app.core.newId
import dev.mobwriter.app.core.sync.Manuscript
import dev.mobwriter.app.core.sync.SyncClient
import dev.mobwriter.app.core.sync.SyncSession
import dev.mobwriter.app.platform.AppPlatform
import dev.mobwriter.app.platform.ManuscriptHead
import dev.mobwriter.app.platform.ManuscriptRow
import dev.mobwriter.app.platform.ManuscriptTable
import dev.mobwriter.app.platform.Preferences
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.time.Clock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal val HostingChanges = MutableStateFlow(0L)

internal data class CloudAccount(val address: String, val session: SyncSession) {
    val scope = "$address|${session.userId}"
    fun api() = SyncClient(address, session.token)
}

internal class PrivateAccountStore(platform: AppPlatform) {
    private val prefs: Preferences = runCatching {
        platform.securePreferences("mobwriter.private.account")
    }.getOrElse { throw IllegalStateException("无法打开加密的账号存储，请重试。", it) }
    private fun address(): String = prefs.string("address").orEmpty()

    suspend fun officialAddress(owner: String, repo: String): String {
        val cached = prefs.string("officialOrigin")
        val age = Clock.System.now().toEpochMilliseconds() - prefs.long("officialOriginChecked")
        if (cached != null && age in 0 until DAY_MILLIS) return cached
        val origin = SyncClient.officialAddress(owner, repo)
        // 只是缓存，写不进去不影响这次使用
        runCatching {
            prefs.edit {
                put("officialOrigin", origin)
                put("officialOriginChecked", Clock.System.now().toEpochMilliseconds())
            }
        }
        return origin
    }

    fun load(): CloudAccount? {
        val token = prefs.string("token") ?: return null
        val session = SyncSession(
            userId = prefs.string("id").orEmpty(),
            username = prefs.string("name").orEmpty(),
            token = token,
            nickname = prefs.string("nickname").orEmpty(),
            avatar = prefs.string("avatar").orEmpty(),
        )
        return CloudAccount(address(), session)
    }

    fun save(account: CloudAccount) {
        prefs.edit {
            put("address", account.address)
            put("id", account.session.userId)
            put("name", account.session.username)
            put("nickname", account.session.nickname)
            put("avatar", account.session.avatar)
            put("token", account.session.token)
        }
    }

    fun forget() {
        prefs.edit {
            remove("token")
            remove("id")
            remove("name")
            remove("nickname")
            remove("avatar")
        }
    }

    private companion object {
        const val DAY_MILLIS = 24L * 60L * 60L * 1000L
    }
}

internal typealias PrivateEntry = ManuscriptRow
internal typealias PrivateSummary = ManuscriptHead

internal class PrivateLibrary private constructor(private val table: ManuscriptTable) {
    /** 本机文稿有变化时加一。 */
    val changes: StateFlow<Long> get() = changeCounter

    fun get(scope: String, id: String): PrivateEntry? = table.get(scope, id)

    fun list(scope: String): List<PrivateSummary> = table.list(scope)

    private fun write(scope: String, doc: Manuscript, dirty: Boolean, generation: Long): PrivateEntry {
        val row = ManuscriptRow(doc, dirty, generation)
        table.put(scope, row)
        return row
    }

    private fun <T> transaction(block: () -> T): T = try {
        table.transaction(block)
    } finally {
        changeCounter.update { it + 1 }
    }

    fun save(scope: String, doc: Manuscript, expected: Long): PrivateEntry = transaction {
        val current = get(scope, doc.id)
        if (current != null && current.generation != expected) {
            write(scope, copyOf(doc), true, 1)
        } else {
            write(scope, doc.copy(revision = current?.doc?.revision ?: 0), true, expected + 1)
        }
    }

    fun removeLocal(scope: String, id: String) = transaction {
        table.remove(scope, id)
    }

    private fun copyOf(doc: Manuscript) = doc.copy(
        id = newId(), revision = 0,
        title = doc.title.ifBlank { "未命名" }.take(1000) + "（编辑副本）",
    )

    suspend fun sync(account: CloudAccount) = withContext(IoDispatcher) {
        syncMutex.withLock {
            val scope = account.scope
            val api = account.api()
            suspend fun push() {
                for (id in list(scope).filter { it.dirty }.map { it.id }) {
                    val sent = get(scope, id) ?: continue
                    if (!sent.dirty) continue
                    val result = api.put(sent.doc)
                    transaction {
                        val local = get(scope, id) ?: return@transaction
                        if (result.conflict) {
                            write(scope, copyOf(local.doc), true, 1)
                            write(scope, result.document, false, local.generation + 1)
                        } else {
                            // A keystroke while the request was in flight is based on the acknowledged version.
                            write(
                                scope, local.doc.copy(revision = result.document.revision),
                                local.generation != sent.generation, local.generation,
                            )
                        }
                    }
                }
            }
            push()
            var cursor = table.cursor(scope)
            do {
                val page = api.changes(cursor)
                for (change in page.changes) {
                    if ((get(scope, change.id)?.doc?.revision ?: 0) >= change.revision) continue
                    val remote = api.get(change.id)
                    transaction {
                        val local = get(scope, change.id)
                        if (local?.dirty == true) write(scope, copyOf(local.doc), true, 1)
                        write(scope, remote, false, (local?.generation ?: 0) + 1)
                    }
                }
                cursor = page.cursor
                table.setCursor(scope, cursor)
            } while (page.more)
            push()
        }
    }

    companion object {
        // 同一进程里不管建了几个 platform，都读写同一个库：锁和变化通知放在这里共用
        private val syncMutex = Mutex()
        private val changeCounter = MutableStateFlow(0L)

        @OptIn(ExperimentalAtomicApi::class)
        private val opened = AtomicReference<List<Pair<AppPlatform, PrivateLibrary>>>(emptyList())

        @OptIn(ExperimentalAtomicApi::class)
        fun open(platform: AppPlatform): PrivateLibrary {
            while (true) {
                val current = opened.load()
                current.firstOrNull { it.first === platform }?.let { return it.second }
                val created = PrivateLibrary(platform.manuscripts)
                if (opened.compareAndSet(current, (current + (platform to created)).takeLast(4))) return created
            }
        }
    }
}
