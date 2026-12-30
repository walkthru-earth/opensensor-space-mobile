@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package space.opensensor.data.history

import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID
import space.opensensor.storage.StorageException
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DerivedDirectoryTest {
    private val fm = NSFileManager.defaultManager
    private val root = NSTemporaryDirectory().trimEnd('/') + "/derived-directory-" + NSUUID().UUIDString()

    @AfterTest
    fun cleanUp() {
        fm.removeItemAtPath(root, null)
    }

    /** A storage error says why, so a full phone while a day is built can be told apart. */
    @Test
    fun aFolderThatCannotBeMadeIsAStorageError() {
        val files = derivedFileSystem(root)
        files.makeDirs("$root/a/b")
        assertTrue(fm.createFileAtPath("$root/file", null, null))
        assertFalse(assertFailsWith<StorageException> { files.makeDirs("$root/file/c") }.outOfSpace)
    }
}
