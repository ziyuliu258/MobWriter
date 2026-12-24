package dev.mobwriter.app.core

import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals

/** 账号偏好的文件名里带着这个 UUID，和旧版差一位老用户就读不到账号。 */
class NameUuidTest {
    @Test
    fun matchesJavaNameUuidFromBytes() {
        val names = listOf(
            "", "a", "image-host-credentials", "https://sync.example.org|user-1",
            "https://同步.example.org|用户", "x".repeat(200),
        ) + (0 until 200).map { "https://host-$it.example/|$it" }
        for (name in names) {
            val bytes = name.encodeToByteArray()
            assertEquals(UUID.nameUUIDFromBytes(bytes).toString(), nameUuid(bytes), name)
        }
    }
}
