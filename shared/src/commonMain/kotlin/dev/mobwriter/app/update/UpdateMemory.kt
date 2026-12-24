package dev.mobwriter.app.update

import dev.mobwriter.app.platform.AppPlatform
import dev.mobwriter.app.platform.Preferences
import kotlin.time.Clock

/** 更新检查的间隔、已忽略的版本，以及装上新版本后要展示的说明。 */
internal class UpdateMemory(platform: AppPlatform) {
    private val prefs = platform.preferences("mobwriter.update")

    fun shouldAutoCheck(now: Long = Clock.System.now().toEpochMilliseconds()): Boolean =
        now - prefs.long(CHECKED_AT) >= INTERVAL_MS

    fun markChecked(now: Long = Clock.System.now().toEpochMilliseconds()) = store { put(CHECKED_AT, now) }

    fun dismissedVersion(): String = prefs.string(DISMISSED).orEmpty()

    fun dismiss(versionName: String) = store { put(DISMISSED, versionName) }

    fun rememberNotes(versionName: String, notes: String) = store { put(notesKey(versionName), notes.take(4000)) }

    fun notesFor(versionName: String): String = prefs.string(notesKey(versionName)).orEmpty()

    fun lastSeenVersion(): String = prefs.string(SEEN).orEmpty()

    fun markSeen(versionName: String) = store { put(SEEN, versionName) }

    /** 这些只是提示用的记录，写不进去也不打断使用。 */
    private fun store(block: Preferences.Editor.() -> Unit) {
        runCatching { prefs.edit(block) }
    }

    private fun notesKey(versionName: String) = "notes:$versionName"

    private companion object {
        const val CHECKED_AT = "checkedAt"
        const val DISMISSED = "dismissed"
        const val SEEN = "seen"
        const val INTERVAL_MS = 24L * 60L * 60L * 1000L
    }
}
