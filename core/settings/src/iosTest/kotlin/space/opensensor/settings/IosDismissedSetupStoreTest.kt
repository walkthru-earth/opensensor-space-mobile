package space.opensensor.settings

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import platform.Foundation.NSFileManager
import platform.Foundation.NSNumber
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.Foundation.NSUUID
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
class IosDismissedSetupStoreTest {
    private val files = NSFileManager.defaultManager
    private val support = NSTemporaryDirectory() + "dismissed-" + NSUUID().UUIDString

    @AfterTest
    fun clear() {
        files.removeItemAtPath(support, null)
    }

    private fun leftOutOfBackup(path: String): Boolean = memScoped {
        val value = alloc<ObjCObjectVar<Any?>>()
        // A new URL each time, as an NSURL keeps the values it read before.
        assertTrue(NSURL.fileURLWithPath(path).getResourceValue(value.ptr, NSURLIsExcludedFromBackupKey, null))
        (value.value as NSNumber).boolValue
    }

    @Test
    fun theFileIsInAFolderThatNoBackupHolds() = runTest {
        val file = "$support/${DismissedSetupStore.RELATIVE_PATH}"
        val store = iosDismissedSetupStore(support)
        store.set("AA", true)
        // Each save puts a new file in place of the old one, so the mark has to be on the folder.
        store.set("BB", true)
        assertEquals(setOf("aa", "bb"), store.ids.first())
        assertTrue(files.fileExistsAtPath(file), "the ids are in $file")
        assertTrue(leftOutOfBackup(file.substringBeforeLast('/')))
        assertFalse(leftOutOfBackup(support), "the settings beside it stay in the backup")
    }

    @Test
    fun aFolderThatCannotBeMadeReadsAsAnEmptyList() = runTest {
        files.createFileAtPath(support, null, null)
        assertEquals(emptySet(), iosDismissedSetupStore(support).ids.first())
    }

    @Test
    fun theSettingsKeepTheirOwnFolder() {
        assertFalse(iosSettingsFilePath().contains(DismissedSetupStore.RELATIVE_PATH.substringBefore('/')))
    }
}
