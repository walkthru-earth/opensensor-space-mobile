@file:OptIn(ExperimentalForeignApi::class)

package space.opensensor.storage

import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSFileManager
import platform.Foundation.NSNumber
import platform.Foundation.NSURL
import platform.Foundation.NSURLResourceKey
import platform.Foundation.NSURLVolumeAvailableCapacityForImportantUsageKey
import platform.Foundation.NSURLVolumeAvailableCapacityForOpportunisticUsageKey
import platform.Foundation.NSURLVolumeAvailableCapacityKey

/** What a write is for, in Apple's words. iOS answers a different free space figure for each. */
enum class IosSpaceUse(internal val key: NSURLResourceKey) {
    /** Data the person asked for or expects on the phone, such as a sync or an export. */
    IMPORTANT(NSURLVolumeAvailableCapacityForImportantUsageKey),

    /**
     * Data nobody asked for, such as a cache. iOS can answer less here than for [IMPORTANT], so this
     * never decides whether something the person asked for fits.
     */
    OPPORTUNISTIC(NSURLVolumeAvailableCapacityForOpportunisticUsageKey),
}

/** The free space of the volumes of this phone. [read] is the system call, so a test can answer for it. */
class IosVolumeSpace(private val read: (path: String, key: NSURLResourceKey) -> Long? = ::readCapacity) {
    /**
     * Bytes free for [use] on the volume of [path], which need not exist yet. Without a figure for
     * [use] it is the plain free space, and null when iOS gives neither. Null never means full.
     */
    fun freeBytes(path: String, use: IosSpaceUse): Long? {
        val dir = existingAncestor(path)
        return read(dir, use.key) ?: read(dir, NSURLVolumeAvailableCapacityKey)
    }

    private fun existingAncestor(dir: String): String {
        var current = dir
        while (current.length > 1 && !NSFileManager.defaultManager.fileExistsAtPath(current)) current = current.substringBeforeLast('/').ifEmpty { "/" }
        return current
    }
}

private fun readCapacity(path: String, key: NSURLResourceKey): Long? =
    (NSURL.fileURLWithPath(path, true).resourceValuesForKeys(listOf(key), null)?.get(key) as? NSNumber)?.longLongValue
