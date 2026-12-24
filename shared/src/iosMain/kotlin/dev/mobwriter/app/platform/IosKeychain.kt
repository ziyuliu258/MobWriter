@file:OptIn(ExperimentalForeignApi::class)

package dev.mobwriter.app.platform

import kotlinx.cinterop.COpaquePointerVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.set
import kotlinx.cinterop.value
import platform.CoreFoundation.CFDictionaryCreate
import platform.CoreFoundation.CFDictionaryRef
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringRef
import platform.CoreFoundation.CFTypeRef
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.Foundation.CFBridgingRelease
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSData
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
import platform.Security.SecItemUpdate
import platform.Security.errSecItemNotFound
import platform.Security.errSecSuccess
import platform.Security.kSecAttrAccessible
import platform.Security.kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
import platform.Security.kSecAttrAccount
import platform.Security.kSecAttrService
import platform.Security.kSecClass
import platform.Security.kSecClassGenericPassword
import platform.Security.kSecMatchLimit
import platform.Security.kSecMatchLimitOne
import platform.Security.kSecReturnData
import platform.Security.kSecValueData

private const val Service = "dev.mobwriter"
private const val Unavailable = "无法打开加密的账号存储，请重试。"

/** 一份加密偏好就是钥匙串里的一项。读写失败一律抛错，不退回明文文件。 */
internal class KeychainBlobStore(private val account: String) : BlobStore {
    override fun load(): ByteArray? = memScoped {
        val result = alloc<CFTypeRefVar>()
        val status = withItem(kSecReturnData to kCFBooleanTrue, kSecMatchLimit to kSecMatchLimitOne) { query ->
            SecItemCopyMatching(query, result.ptr)
        }
        when (status) {
            errSecItemNotFound -> null
            errSecSuccess -> (CFBridgingRelease(result.value) as? NSData)?.toByteArray()
                ?: throw IllegalStateException(Unavailable)
            else -> throw IllegalStateException(Unavailable)
        }
    }

    override fun save(bytes: ByteArray) {
        val data = CFBridgingRetain(bytes.toNSData())
        try {
            var status = withItem { query ->
                dictionary(listOf(kSecValueData to data)) { changes -> SecItemUpdate(query, changes) }
            }
            if (status == errSecItemNotFound) {
                status = withItem(
                    kSecValueData to data,
                    kSecAttrAccessible to kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
                ) { item -> SecItemAdd(item, null) }
            }
            check(status == errSecSuccess) { Unavailable }
        } finally {
            data?.let { CFRelease(it) }
        }
    }

    /** 用「服务 + 账号」指向这一项，再加上 [extra]。 */
    private fun <T> withItem(vararg extra: Pair<CFStringRef?, CFTypeRef?>, block: (CFDictionaryRef?) -> T): T {
        val service = CFBridgingRetain(Service)
        val name = CFBridgingRetain(account)
        try {
            val base: List<Pair<CFStringRef?, CFTypeRef?>> =
                listOf(kSecClass to kSecClassGenericPassword, kSecAttrService to service, kSecAttrAccount to name)
            return dictionary(base + extra, block)
        } finally {
            service?.let { CFRelease(it) }
            name?.let { CFRelease(it) }
        }
    }

    private fun <T> dictionary(entries: List<Pair<CFStringRef?, CFTypeRef?>>, block: (CFDictionaryRef?) -> T): T =
        memScoped {
            val keys = allocArray<COpaquePointerVar>(entries.size)
            val values = allocArray<COpaquePointerVar>(entries.size)
            entries.forEachIndexed { index, (key, value) ->
                keys[index] = key
                values[index] = value
            }
            val dictionary = CFDictionaryCreate(
                null,
                keys,
                values,
                entries.size.convert(),
                kCFTypeDictionaryKeyCallBacks.ptr,
                kCFTypeDictionaryValueCallBacks.ptr,
            )
            try {
                block(dictionary)
            } finally {
                dictionary?.let { CFRelease(it) }
            }
        }
}
