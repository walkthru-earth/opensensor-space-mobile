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
     * Data the person "is likely to want but does not expect to be present", and that is "non-essential
     * and replaceable" (Apple's documentation of the key), such as a cache. It can be far below the plain
     * free space. An iPhone 16 Pro gave 1.33 GB here on 2026-12-27, with 7.13 GB plain and 10.46 GB important.
     */
    OPPORTUNISTIC(NSURLVolumeAvailableCapacityForOpportunisticUsageKey),
}

/** The free space of the volumes of this phone. [read] is the system call, so a test can answer for it. */
class IosVolumeSpace(private val read: (path: String, key: NSURLResourceKey) -> Long? = ::readCapacity) {
    /**
     * Bytes free for [use] on the volume of [path], which need not exist yet. For [IosSpaceUse.IMPORTANT]
     * it is the larger of that figure and the plain free space, so one wrong 0 refuses nothing the person
     * asked for. For [IosSpaceUse.OPPORTUNISTIC] the plain free space stands in only for a missing figure.
     * Null when iOS gives neither, which never means full.
     */
    fun freeBytes(path: String, use: IosSpaceUse): Long? {
        val dir = existingAncestor(path)
        val figure = read(dir, use.key)
        if (use == IosSpaceUse.OPPORTUNISTIC && figure != null) return figure
        return listOfNotNull(figure, read(dir, NSURLVolumeAvailableCapacityKey)).maxOrNull()
    }

    private fun existingAncestor(dir: String): String {
        var current = dir
        while (current.length > 1 && !NSFileManager.defaultManager.fileExistsAtPath(current)) current = current.substringBeforeLast('/').ifEmpty { "/" }
        return current
    }
}

private fun readCapacity(path: String, key: NSURLResourceKey): Long? =
    (NSURL.fileURLWithPath(path, true).resourceValuesForKeys(listOf(key), null)?.get(key) as? NSNumber)?.longLongValue
