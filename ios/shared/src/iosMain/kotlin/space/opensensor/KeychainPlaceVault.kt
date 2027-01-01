package space.opensensor

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import platform.CoreFoundation.CFDictionaryAddValue
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFMutableDictionaryRef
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
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.Foundation.dataUsingEncoding
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
import platform.Security.SecItemDelete
import platform.Security.SecItemUpdate
import platform.Security.SecRandomCopyBytes
import platform.Security.errSecItemNotFound
import platform.Security.errSecSuccess
import platform.Security.kSecAttrAccessible
import platform.Security.kSecAttrAccessibleWhenUnlockedThisDeviceOnly
import platform.Security.kSecAttrAccount
import platform.Security.kSecAttrService
import platform.Security.kSecClass
import platform.Security.kSecClassGenericPassword
import platform.Security.kSecMatchLimit
import platform.Security.kSecMatchLimitOne
import platform.Security.kSecRandomDefault
import platform.Security.kSecReturnData
import platform.Security.kSecValueData
import space.opensensor.device.PlaceVault
import space.opensensor.device.VaultOfThisInstall

/**
 * The receipts of hosted places in the Keychain, one item for each sensor. This device only, so none is in a backup that
 * another phone can read, in iCloud Keychain or in a transfer. iOS keeps an item when the app is deleted, so a new
 * install takes the old ones away ([VaultOfThisInstall]).
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal object KeychainPlaceVault : PlaceVault {
    private const val SERVICE = "space.opensensor.app.place"

    override suspend fun read(thing: String): String? = withContext(Dispatchers.IO) {
        memScoped {
            val found = alloc<CFTypeRefVar>()
            val status = dictionary(item(thing) + listOf(kSecReturnData to kCFBooleanTrue, kSecMatchLimit to kSecMatchLimitOne)) { SecItemCopyMatching(it, found.ptr) }
            if (status == errSecItemNotFound) return@memScoped null
            checkOk(status)
            val data = CFBridgingRelease(found.value) as? NSData ?: return@memScoped null
            NSString.create(data = data, encoding = NSUTF8StringEncoding)?.toString()
        }
    }

    override suspend fun write(thing: String, text: String) = withContext(Dispatchers.IO) {
        val data = CFBridgingRetain(NSString.create(string = text).dataUsingEncoding(NSUTF8StringEncoding))
        try {
            val attributes = listOf(kSecValueData to data, kSecAttrAccessible to kSecAttrAccessibleWhenUnlockedThisDeviceOnly)
            val status = dictionary(item(thing)) { query -> dictionary(attributes) { SecItemUpdate(query, it) } }
            if (status == errSecItemNotFound) checkOk(dictionary(item(thing) + attributes) { SecItemAdd(it, null) }) else checkOk(status)
        } finally {
            if (data != null) CFRelease(data)
        }
    }

    override suspend fun remove(thing: String) = withContext(Dispatchers.IO) {
        val status = dictionary(item(thing)) { SecItemDelete(it) }
        if (status != errSecItemNotFound) checkOk(status)
    }

    /** Deletes the items of every sensor. */
    suspend fun clear() = withContext(Dispatchers.IO) {
        val status = dictionary(all) { SecItemDelete(it) }
        if (status != errSecItemNotFound) checkOk(status)
    }

    private val all: List<Pair<CFStringRef?, Any?>> get() = listOf(kSecClass to kSecClassGenericPassword, kSecAttrService to SERVICE)

    private fun item(thing: String): List<Pair<CFStringRef?, Any?>> = all + (kSecAttrAccount to thing)

    /** A dictionary of [entries] for [use] alone. A Kotlin text goes in as a CFString. */
    private fun <T> dictionary(entries: List<Pair<CFStringRef?, Any?>>, use: (CFMutableDictionaryRef?) -> T): T {
        val made = CFDictionaryCreateMutable(null, 0, kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr)
        try {
            for ((key, value) in entries) {
                if (value is String) {
                    val text = CFBridgingRetain(NSString.create(string = value))
                    CFDictionaryAddValue(made, key, text)
                    if (text != null) CFRelease(text)
                } else {
                    @Suppress("UNCHECKED_CAST")
                    CFDictionaryAddValue(made, key, value as CFTypeRef?)
                }
            }
            return use(made)
        } finally {
            if (made != null) CFRelease(made)
        }
    }

    /** The number alone, as nothing else of a failure may be seen. */
    private fun checkOk(status: Int) = check(status == errSecSuccess) { "Keychain $status" }

    /** [size] bytes of the secure random source of iOS. */
    fun random(size: Int): ByteArray = ByteArray(size).also { bytes ->
        bytes.usePinned { check(SecRandomCopyBytes(kSecRandomDefault, size.convert(), it.addressOf(0)) == errSecSuccess) { "no random bytes" } }
    }
}
