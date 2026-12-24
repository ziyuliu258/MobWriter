package dev.mobwriter.desktop

import java.io.File
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.file.StandardOpenOption
import java.security.SecureRandom
import kotlin.concurrent.thread

private const val Acknowledged = "ok"
private const val MessageLimit = 4096

/**
 * 同一份数据只让一个实例写：数据目录里放一把文件锁。
 * 后开的实例把命令行里的链接经本机回环交给先开的那个，然后退出；
 * 端口和口令写在数据目录里，只有能读这个目录的人发得进来。
 */
internal class SingleInstance private constructor(
    private val lock: FileLock?,
    private val server: ServerSocket?,
    private val token: String,
    private val portFile: File,
) {
    sealed interface Claim {
        class Primary(val instance: SingleInstance) : Claim

        /** 已经交给正在运行的实例。 */
        data object Forwarded : Claim

        /** 另一个实例拿着锁，但联系不上。 */
        data object Busy : Claim
    }

    /** [onMessage] 在后台线程调用；空串表示只是把窗口提到前面。 */
    fun listen(onMessage: (String) -> Unit) {
        val socket = server ?: return
        thread(name = "single-instance", isDaemon = true) {
            while (!socket.isClosed) {
                runCatching {
                    socket.accept().use { client ->
                        client.soTimeout = 2000
                        val input = client.getInputStream()
                        if (readLine(input) != token) return@use
                        val message = readLine(input) ?: return@use
                        if (message.isNotEmpty() && !message.startsWith("mobwriter://")) return@use
                        client.getOutputStream().write("$Acknowledged\n".encodeToByteArray())
                        client.getOutputStream().flush()
                        onMessage(message)
                    }
                }
            }
        }
    }

    fun close() {
        runCatching { server?.close() }
        runCatching { portFile.delete() }
        runCatching { lock?.release() }
    }

    companion object {
        fun claim(directory: File, message: String?): Claim {
            directory.mkdirs()
            val portFile = File(directory, "instance.port")
            val lock: FileLock? = try {
                val channel = FileChannel.open(
                    File(directory, "instance.lock").toPath(),
                    StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE,
                )
                channel.tryLock() ?: return forward(portFile, message.orEmpty()).also { channel.close() }
            } catch (_: OverlappingFileLockException) {
                return Claim.Busy
            } catch (_: Exception) {
                // 这个文件系统不支持锁：照常启动，不因此打不开应用。
                null
            }
            val token = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
            val server = runCatching { ServerSocket(0, 8, InetAddress.getLoopbackAddress()) }.getOrNull()
            if (server != null) runCatching {
                portFile.writeText("")
                // 口令只给当前用户读。
                portFile.setReadable(false, false)
                portFile.setReadable(true, true)
                portFile.writeText("${server.localPort}\n$token\n")
            }
            return Claim.Primary(SingleInstance(lock, server, token, portFile))
        }

        /** 先开的实例可能还在启动，端口文件要等一会儿。 */
        private fun forward(portFile: File, message: String): Claim {
            repeat(30) {
                val sent = runCatching {
                    val (port, token) = portFile.readLines()
                    Socket().use { socket ->
                        socket.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), port.toInt()), 1000)
                        socket.soTimeout = 2000
                        socket.getOutputStream().write("$token\n$message\n".encodeToByteArray())
                        socket.getOutputStream().flush()
                        readLine(socket.getInputStream()) == Acknowledged
                    }
                }.getOrDefault(false)
                if (sent) return Claim.Forwarded
                Thread.sleep(100)
            }
            return Claim.Busy
        }

        /** 读一行，超过上限当作无效。 */
        private fun readLine(input: InputStream): String? {
            val bytes = StringBuilder()
            while (bytes.length <= MessageLimit) {
                val next = input.read()
                if (next < 0) return null
                if (next == '\n'.code) return bytes.toString()
                bytes.append(next.toChar())
            }
            return null
        }
    }
}
