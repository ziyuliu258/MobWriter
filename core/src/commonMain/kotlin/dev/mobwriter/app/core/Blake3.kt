package dev.mobwriter.app.core

/** BLAKE3 的默认哈希模式（无密钥、无派生）。Cloudflare Pages 用它给文件编号。 */
internal object Blake3 {
    private const val CHUNK_LEN = 1024
    private const val BLOCK_LEN = 64
    private const val CHUNK_START = 1
    private const val CHUNK_END = 2
    private const val PARENT = 4
    private const val ROOT = 8

    private val IV = intArrayOf(
        0x6A09E667, 0xBB67AE85.toInt(), 0x3C6EF372, 0xA54FF53A.toInt(),
        0x510E527F, 0x9B05688C.toInt(), 0x1F83D9AB, 0x5BE0CD19,
    )
    private val PERMUTATION = intArrayOf(2, 6, 3, 10, 7, 0, 4, 13, 1, 11, 12, 5, 9, 14, 15, 8)

    fun hash(input: ByteArray, length: Int = 32): ByteArray {
        val root = node(input, 0, input.size, 0L)
        val out = ByteArray(length)
        var written = 0
        var counter = 0L
        while (written < length) {
            val words = compress(root.chaining, root.block, counter, root.blockLength, root.flags or ROOT)
            var index = 0
            while (index < 64 && written < length) {
                out[written++] = (words[index / 4] ushr (8 * (index % 4))).toByte()
                index++
            }
            counter++
        }
        return out
    }

    private class Node(
        val chaining: IntArray,
        val block: IntArray,
        val counter: Long,
        val blockLength: Int,
        val flags: Int,
    ) {
        fun value(): IntArray = compress(chaining, block, counter, blockLength, flags).copyOf(8)
    }

    private fun node(input: ByteArray, offset: Int, length: Int, chunk: Long): Node {
        if (length <= CHUNK_LEN) return chunkNode(input, offset, length, chunk)
        // 左子树取小于总长的最大 2 的幂个分块
        val full = (length - 1) / CHUNK_LEN
        var leftChunks = 1
        while (leftChunks * 2 <= full) leftChunks *= 2
        val leftLength = leftChunks * CHUNK_LEN
        val left = node(input, offset, leftLength, chunk).value()
        val right = node(input, offset + leftLength, length - leftLength, chunk + leftChunks).value()
        val block = IntArray(16)
        left.copyInto(block, 0)
        right.copyInto(block, 8)
        return Node(IV, block, 0L, BLOCK_LEN, PARENT)
    }

    private fun chunkNode(input: ByteArray, offset: Int, length: Int, counter: Long): Node {
        val blocks = if (length == 0) 1 else (length + BLOCK_LEN - 1) / BLOCK_LEN
        var chaining = IV
        for (index in 0 until blocks - 1) {
            chaining = compress(
                chaining, words(input, offset + index * BLOCK_LEN, BLOCK_LEN), counter, BLOCK_LEN,
                if (index == 0) CHUNK_START else 0,
            ).copyOf(8)
        }
        val start = (blocks - 1) * BLOCK_LEN
        val size = length - start
        val flags = CHUNK_END or if (blocks == 1) CHUNK_START else 0
        return Node(chaining, words(input, offset + start, size), counter, size, flags)
    }

    private fun words(input: ByteArray, offset: Int, length: Int): IntArray {
        val out = IntArray(16)
        for (index in 0 until length) {
            out[index / 4] = out[index / 4] or ((input[offset + index].toInt() and 0xff) shl (8 * (index % 4)))
        }
        return out
    }

    private fun compress(chaining: IntArray, block: IntArray, counter: Long, blockLength: Int, flags: Int): IntArray {
        val state = intArrayOf(
            chaining[0], chaining[1], chaining[2], chaining[3],
            chaining[4], chaining[5], chaining[6], chaining[7],
            IV[0], IV[1], IV[2], IV[3],
            counter.toInt(), (counter ushr 32).toInt(), blockLength, flags,
        )
        var message = block
        for (round in 0 until 7) {
            mix(state, 0, 4, 8, 12, message[0], message[1])
            mix(state, 1, 5, 9, 13, message[2], message[3])
            mix(state, 2, 6, 10, 14, message[4], message[5])
            mix(state, 3, 7, 11, 15, message[6], message[7])
            mix(state, 0, 5, 10, 15, message[8], message[9])
            mix(state, 1, 6, 11, 12, message[10], message[11])
            mix(state, 2, 7, 8, 13, message[12], message[13])
            mix(state, 3, 4, 9, 14, message[14], message[15])
            val source = message
            message = IntArray(16) { source[PERMUTATION[it]] }
        }
        for (index in 0 until 8) {
            state[index] = state[index] xor state[index + 8]
            state[index + 8] = state[index + 8] xor chaining[index]
        }
        return state
    }

    private fun mix(state: IntArray, a: Int, b: Int, c: Int, d: Int, x: Int, y: Int) {
        state[a] = state[a] + state[b] + x
        state[d] = (state[d] xor state[a]).rotateRight(16)
        state[c] = state[c] + state[d]
        state[b] = (state[b] xor state[c]).rotateRight(12)
        state[a] = state[a] + state[b] + y
        state[d] = (state[d] xor state[a]).rotateRight(8)
        state[c] = state[c] + state[d]
        state[b] = (state[b] xor state[c]).rotateRight(7)
    }
}
