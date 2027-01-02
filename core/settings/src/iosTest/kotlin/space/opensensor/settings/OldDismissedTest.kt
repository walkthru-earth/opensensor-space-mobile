package space.opensensor.settings

import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalForeignApi::class)
class OldDismissedTest {
    private val files = NSFileManager.defaultManager
    private val support = NSTemporaryDirectory() + "dismissed-" + NSUUID().UUIDString

    @AfterTest
    fun clear() {
        files.removeItemAtPath(support, null)
    }

    @Test
    fun theListOfAnEarlierVersionGoesAndTheSettingsStay() {
        for (dir in listOf(SettingsKeys.OLD_DISMISSED_DIR, "datastore")) {
            files.createDirectoryAtPath("$support/$dir", withIntermediateDirectories = true, attributes = null, error = null)
            files.createFileAtPath("$support/$dir/a", null, null)
        }
        removeOldDismissed(support)
        removeOldDismissed(support)
        assertFalse(files.fileExistsAtPath("$support/${SettingsKeys.OLD_DISMISSED_DIR}"))
        assertTrue(files.fileExistsAtPath("$support/datastore/a"))
    }
}
