@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package space.opensensor.storage

import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.Foundation.NSCocoaErrorDomain
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileWriteNoPermissionError
import platform.Foundation.NSFileWriteOutOfSpaceError
import platform.Foundation.NSFileWriteUnknownError
import platform.Foundation.NSPOSIXErrorDomain
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID
import platform.Foundation.NSUnderlyingErrorKey
import platform.Foundation.create
import platform.Foundation.dataWithContentsOfFile
import platform.posix.EIO
import platform.posix.ENOSPC
import platform.posix.ENOTSUP
import platform.posix.O_ACCMODE
import platform.posix.O_RDONLY
import platform.posix.memcpy
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class IosAtomicFilesTest : AtomicFilesContract() {
    override val root: String = NSTemporaryDirectory().trimEnd('/') + "/atomic-files-" + NSUUID().UUIDString()

    override fun newFiles(tempDir: String): AtomicFiles = IosAtomicFiles(tempDir)
    override fun newTree(): StorageTree = IosStorageTree()

    /** Records every read-only open, which is how a file or a directory is opened to sync it. */
    override fun newRecordingFiles(tempDir: String, synced: MutableList<String>): AtomicFiles =
        IosAtomicFiles(
            tempDir,
            object : PosixCalls by PosixCalls.System {
                override fun open(path: String, flags: Int, mode: Int): Int {
                    if (flags and O_ACCMODE == O_RDONLY) synced += path
                    return PosixCalls.System.open(path, flags, mode)
                }
            },
        )

    override fun writeRaw(path: String, bytes: ByteArray) {
        val fm = NSFileManager.defaultManager
        fm.createDirectoryAtPath(path.substringBeforeLast('/'), true, null, null)
        val data = if (bytes.isEmpty()) NSData() else bytes.usePinned { NSData.create(bytes = it.addressOf(0), length = bytes.size.toULong()) }
        check(fm.createFileAtPath(path, data, null))
    }

    override fun read(path: String): ByteArray? {
        if (!NSFileManager.defaultManager.fileExistsAtPath(path)) return null
        val data = NSData.dataWithContentsOfFile(path) ?: return null
        val out = ByteArray(data.length.toInt())
        if (out.isNotEmpty()) out.usePinned { memcpy(it.addressOf(0), data.bytes, data.length) }
        return out
    }

    @AfterTest
    fun cleanUp() {
        NSFileManager.defaultManager.removeItemAtPath(root, null)
    }

    /** The system calls, with one of them failing on demand. */
    private class FailingPosix : PosixCalls by PosixCalls.System {
        var fullFsyncErrno: Int? = null
        var writeErrno: Int? = null
        var directoryError: NSError? = null
        var fsyncFails = false
        var closeFails = false
        var fullFsyncCalls = 0
        var fsyncCalls = 0
        var lastErrno = 0

        override fun createDirectory(path: String): NSError? = directoryError ?: PosixCalls.System.createDirectory(path)

        override fun write(fd: Int, bytes: ByteArray, offset: Int, count: Int): Long {
            lastErrno = writeErrno ?: return PosixCalls.System.write(fd, bytes, offset, count)
            return -1
        }

        override fun fullFsync(fd: Int): Int {
            fullFsyncCalls++
            val error = fullFsyncErrno ?: return PosixCalls.System.fullFsync(fd)
            lastErrno = error
            return -1
        }

        override fun fsync(fd: Int): Int {
            fsyncCalls++
            if (!fsyncFails) return PosixCalls.System.fsync(fd)
            lastErrno = EIO
            return -1
        }

        override fun close(fd: Int): Int {
            val result = PosixCalls.System.close(fd)
            if (!closeFails) return result
            lastErrno = EIO
            return -1
        }

        override fun errno(): Int = if (lastErrno != 0) lastErrno else PosixCalls.System.errno()
    }

    @Test
    fun aFailingFullFsyncIsAStorageErrorAndNothingIsCommitted() {
        val posix = FailingPosix()
        val files = IosAtomicFiles("$root/tmp", posix)
        val partial = files.createTemp()
        writeRaw(partial, "downloaded".encodeToByteArray())
        posix.fullFsyncErrno = EIO

        assertFailsWith<StorageException> { files.commitNoReplace(partial, "$root/archive/a.parquet", StorageClass.Durable) }
        assertFailsWith<StorageException> { files.writeAtomically("$root/receipt.json", ByteArray(3), StorageClass.Durable) }

        assertEquals(null, read("$root/archive/a.parquet"))
        assertEquals(null, read("$root/receipt.json"))
        assertEquals(0, posix.fsyncCalls)
    }

    @Test
    fun onlyAFullDiskIsOutOfSpace() {
        val posix = FailingPosix()
        val files = IosAtomicFiles("$root/tmp", posix)
        for ((errno, full) in listOf(ENOSPC to true, EIO to false)) {
            posix.writeErrno = errno
            val failure = assertFailsWith<StorageException> { files.writeAtomically("$root/receipt.json", ByteArray(3), StorageClass.Durable) }
            assertEquals(full, isOutOfSpace(failure), "errno $errno")
            assertEquals(full, "ENOSPC" in failure.message.orEmpty(), "the text says it too")
        }
    }

    /** `errno` still holds the error of an earlier call here, so it must not decide. */
    @Test
    fun aDirectoryThatCannotBeCreatedIsJudgedByItsOwnError() {
        fun posix(code: Int) = NSError(NSPOSIXErrorDomain, code.toLong(), null)
        fun cocoa(code: Long, under: NSError? = null) = NSError(NSCocoaErrorDomain, code, under?.let { mapOf<Any?, Any?>(NSUnderlyingErrorKey to it) })
        val cases = listOf(
            Triple(cocoa(NSFileWriteOutOfSpaceError), EIO, true),
            Triple(cocoa(NSFileWriteUnknownError, posix(ENOSPC)), EIO, true),
            Triple(posix(ENOSPC), EIO, true),
            Triple(cocoa(NSFileWriteNoPermissionError, posix(EIO)), ENOSPC, false),
            // The same number in another domain means something else.
            Triple(NSError("test", ENOSPC.toLong(), null), ENOSPC, false),
        )
        for ((error, stale, full) in cases) {
            val calls = FailingPosix().apply {
                directoryError = error
                lastErrno = stale
            }
            val failure = assertFailsWith<StorageException> { IosAtomicFiles("$root/tmp", calls).createTemp() }
            assertEquals(full, isOutOfSpace(failure), "${error.domain} ${error.code}")
            assertEquals(full, "ENOSPC" in failure.message.orEmpty(), "the text says it too")
        }
    }

    /** The real call, below a path that is a file. */
    @Test
    fun aRealDirectoryFailureIsNotAFullStorage() {
        writeRaw("$root/file", ByteArray(1))
        val calls = FailingPosix().apply { lastErrno = ENOSPC }
        assertFalse(isOutOfSpace(assertFailsWith<StorageException> { IosAtomicFiles("$root/file/tmp", calls).createTemp() }))
    }

    @Test
    fun aVolumeWithoutFullFsyncFallsBackToFsync() {
        val posix = FailingPosix().apply { fullFsyncErrno = ENOTSUP }
        val files = IosAtomicFiles("$root/tmp", posix)

        files.writeAtomically("$root/receipt.json", "ok".encodeToByteArray(), StorageClass.Durable)

        assertContentEquals("ok".encodeToByteArray(), read("$root/receipt.json"))
        assertEquals(posix.fullFsyncCalls, posix.fsyncCalls)
        posix.fsyncFails = true
        assertFailsWith<StorageException> { files.writeAtomically("$root/receipt.json", "no".encodeToByteArray(), StorageClass.Durable) }
        assertContentEquals("ok".encodeToByteArray(), read("$root/receipt.json"))
    }

    @Test
    fun aFailingCloseIsAStorageError() {
        val posix = FailingPosix()
        val files = IosAtomicFiles("$root/tmp", posix)
        val partial = files.createTemp()
        posix.closeFails = true

        assertFailsWith<StorageException> { files.writeAtomically("$root/receipt.json", ByteArray(1), StorageClass.Rebuildable) }
        assertFailsWith<StorageException> { files.commitNoReplace(partial, "$root/archive/a.parquet", StorageClass.Durable) }
        assertEquals(null, read("$root/receipt.json"))
        assertEquals(null, read("$root/archive/a.parquet"))
    }

    @Test
    fun commitRefusesAnExistingFinalWithFullFsync() {
        val files = IosAtomicFiles("$root/tmp")
        val partial = files.createTemp()
        writeRaw("$root/archive/a.parquet", "first".encodeToByteArray())

        assertFailsWith<AlreadyCommitted> { files.commitNoReplace(partial, "$root/archive/a.parquet", StorageClass.Durable) }
        assertContentEquals("first".encodeToByteArray(), read("$root/archive/a.parquet"))
    }
}
