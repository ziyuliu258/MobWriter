package dev.mobwriter.app.core

import kotlin.test.Test
import kotlin.test.assertEquals

/** 官方测试向量：输入是 0..250 循环的字节。已和 `io.github.rctcwyvrn:blake3` 的结果核对过。 */
class Blake3Test {
    @Test
    fun matchesTheReferenceVectorsAcrossChunkBoundaries() {
        val vectors = mapOf(
            0 to "af1349b9f5f9a1a6a0404dea36dcc9499bcb25c9adc112b7cc9a93cae41f3262",
            1 to "2d3adedff11b61f14c886e35afa036736dcd87a74d27b5c1510225d0f592e213",
            63 to "e9bc37a594daad83be9470df7f7b3798297c3d834ce80ba85d6e207627b7db7b",
            64 to "4eed7141ea4a5cd4b788606bd23f46e212af9cacebacdc7d1f4c6dc7f2511b98",
            65 to "de1e5fa0be70df6d2be8fffd0e99ceaa8eb6e8c93a63f2d8d1c30ecb6b263dee",
            1023 to "10108970eeda3eb932baac1428c7a2163b0e924c9a9e25b35bba72b28f70bd11",
            1024 to "42214739f095a406f3fc83deb889744ac00df831c10daa55189b5d121c855af7",
            1025 to "d00278ae47eb27b34faecf67b4fe263f82d5412916c1ffd97c8cb7fb814b8444",
            2048 to "e776b6028c7cd22a4d0ba182a8bf62205d2ef576467e838ed6f2529b85fba24a",
            2049 to "5f4d72f40d7a5f82b15ca2b2e44b1de3c2ef86c426c95c1af0b6879522563030",
            3072 to "b98cb0ff3623be03326b373de6b9095218513e64f1ee2edd2525c7ad1e5cffd2",
            3073 to "7124b49501012f81cc7f11ca069ec9226cecb8a2c850cfe644e327d22d3e1cd3",
            8192 to "aae792484c8efe4f19e2ca7d371d8c467ffb10748d8a5a1ae579948f718a2a63",
            31744 to "62b6960e1a44bcc1eb1a611a8d6235b6b4b78f32e7abc4fb4c6cdcce94895c47",
        )
        for ((length, expected) in vectors) {
            val input = ByteArray(length) { (it % 251).toByte() }
            assertEquals(expected, hex(Blake3.hash(input)), "长度 $length")
            assertEquals(expected.substring(0, 32), hex(Blake3.hash(input, 16)), "长度 $length 截短")
        }
    }

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
}
