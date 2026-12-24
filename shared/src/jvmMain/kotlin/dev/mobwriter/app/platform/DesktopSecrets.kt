package dev.mobwriter.app.platform

import com.sun.jna.platform.win32.Crypt32Util
import java.io.File
import java.io.IOException
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

private const val Service = "dev.mobwriter"
private const val Account = "master-key"
private const val KeyBytes = 32
private const val IvBytes = 12
private const val Unavailable = "无法打开加密的账号存储，请重试。"

/**
 * 令牌文件用一把随机的 AES-256 密钥加密，密钥交给系统保管：
 * Windows 用 DPAPI 包一层存成文件，macOS 进钥匙串，Linux 进 Secret Service（`secret-tool`）。
 * 系统这一层用不了就抛错，不落明文。
 */
internal class MasterKey(private val dataDirectory: File) {
    private var cached: ByteArray? = null

    @Synchronized
    fun get(): ByteArray = cached ?: try {
        when (desktopOs) {
            DesktopOs.Windows -> windowsKey()
            DesktopOs.Mac -> macKey()
            DesktopOs.Linux -> linuxKey()
        }.also { cached = it }
    } catch (error: IllegalStateException) {
        throw error
    } catch (error: Throwable) {
        throw IllegalStateException(Unavailable, error)
    }

    private fun fresh(): ByteArray = ByteArray(KeyBytes).also { SecureRandom().nextBytes(it) }

    private fun windowsKey(): ByteArray {
        val file = File(dataDirectory, "master.key")
        if (file.isFile) return Crypt32Util.cryptUnprotectData(file.readBytes()).also { check(it.size == KeyBytes) }
        val key = fresh()
        writeAtomically(file, Crypt32Util.cryptProtectData(key))
        return key
    }

    private fun macKey(): ByteArray {
        val find = run(listOf("security", "find-generic-password", "-s", Service, "-a", Account, "-w"))
        if (find.code == 0) return decode(find.output)
        // 44 是「没有这一项」。其他错误（钥匙串锁着、被拒绝）不能当成没有，否则会换掉原来的密钥。
        if (find.code != 44) throw IllegalStateException(Unavailable)
        val key = fresh()
        // 密钥从标准输入交给 security，不出现在进程参数里。
        val command = "add-generic-password -s $Service -a $Account -w ${encode(key)}\n"
        run(listOf("security", "-i"), command)
        val stored = run(listOf("security", "find-generic-password", "-s", Service, "-a", Account, "-w"))
        if (stored.code != 0 || !decode(stored.output).contentEquals(key)) throw IllegalStateException(Unavailable)
        return key
    }

    private fun linuxKey(): ByteArray {
        val find = try {
            run(listOf("secret-tool", "lookup", "service", Service, "account", Account))
        } catch (error: IOException) {
            throw IllegalStateException("没有找到 secret-tool，请先安装 libsecret 工具后重试。", error)
        }
        if (find.code == 0 && find.output.isNotBlank()) return decode(find.output)
        // 没查到时退出码非零且没有报错文字；有报错说明服务本身用不了。
        if (find.error.isNotBlank()) throw IllegalStateException(Unavailable)
        val key = fresh()
        val stored = run(
            listOf("secret-tool", "store", "--label=MobWriter", "service", Service, "account", Account),
            encode(key),
        )
        if (stored.code != 0) throw IllegalStateException(Unavailable)
        return key
    }

    private fun encode(key: ByteArray): String = Base64.getEncoder().encodeToString(key)

    private fun decode(text: String): ByteArray =
        Base64.getDecoder().decode(text.trim()).also { check(it.size == KeyBytes) }

    private class Outcome(val code: Int, val output: String, val error: String)

    private fun run(command: List<String>, input: String? = null): Outcome {
        val process = ProcessBuilder(command).start()
        process.outputStream.use { stream -> input?.let { stream.write(it.encodeToByteArray()) } }
        if (!process.waitFor(60, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            throw IllegalStateException(Unavailable)
        }
        return Outcome(
            process.exitValue(),
            process.inputStream.readBytes().decodeToString(),
            process.errorStream.readBytes().decodeToString(),
        )
    }
}

/** 整份 AES-GCM 加密。打不开（密钥不对、文件损坏）就抛错，不当成空的覆盖掉。 */
internal class EncryptedBlobStore(private val file: File, private val key: MasterKey) : BlobStore {
    override fun load(): ByteArray? {
        val secret = key.get()
        if (!file.isFile) return null
        return try {
            val bytes = file.readBytes()
            cipher(Cipher.DECRYPT_MODE, secret, bytes.copyOfRange(0, IvBytes))
                .doFinal(bytes, IvBytes, bytes.size - IvBytes)
        } catch (error: Exception) {
            throw IllegalStateException(Unavailable, error)
        }
    }

    override fun save(bytes: ByteArray) {
        val iv = ByteArray(IvBytes).also { SecureRandom().nextBytes(it) }
        writeAtomically(file, iv + cipher(Cipher.ENCRYPT_MODE, key.get(), iv).doFinal(bytes))
    }

    private fun cipher(mode: Int, secret: ByteArray, iv: ByteArray): Cipher =
        Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(secret, "AES"), GCMParameterSpec(128, iv))
        }
}
