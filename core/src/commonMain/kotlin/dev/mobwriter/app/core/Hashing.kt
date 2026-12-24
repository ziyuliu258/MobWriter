package dev.mobwriter.app.core

import okio.ByteString.Companion.toByteString

internal fun sha1Hex(bytes: ByteArray): String = bytes.toByteString().sha1().hex()

internal fun sha256Hex(bytes: ByteArray): String = bytes.toByteString().sha256().hex()

internal fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray =
    data.toByteString().hmacSha256(key.toByteString()).toByteArray()

/** 与 `java.util.UUID.nameUUIDFromBytes(name).toString()` 完全一致（MD5，版本 3）。 */
fun nameUuid(name: ByteArray): String {
    val hash = name.toByteString().md5().toByteArray()
    hash[6] = ((hash[6].toInt() and 0x0f) or 0x30).toByte()
    hash[8] = ((hash[8].toInt() and 0x3f) or 0x80).toByte()
    val hex = hash.toByteString().hex()
    return "${hex.substring(0, 8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-" +
        "${hex.substring(16, 20)}-${hex.substring(20)}"
}
