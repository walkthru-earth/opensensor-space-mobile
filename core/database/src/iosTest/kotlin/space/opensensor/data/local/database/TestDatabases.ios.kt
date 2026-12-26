package space.opensensor.data.local.database

import androidx.room3.Room
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID
import platform.Foundation.create
import platform.Foundation.dataWithContentsOfFile
import platform.Foundation.writeToFile

actual fun inMemoryAppDatabase(): AppDatabase = AppDatabase.configured(Room.inMemoryDatabaseBuilder<AppDatabase>())

actual fun fileAppDatabase(path: String): AppDatabase = openAppDatabase(path)

/** Made on disk, as on Android, so a test can write its own database file in it first. */
@OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
actual fun newTempDir(): String = (NSTemporaryDirectory().trimEnd('/') + "/app-database-test-" + NSUUID().UUIDString()).also {
    NSFileManager.defaultManager.createDirectoryAtPath(it, withIntermediateDirectories = true, attributes = null, error = null)
}

@OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
actual fun fileBytes(path: String): ByteArray {
    val data = checkNotNull(NSData.dataWithContentsOfFile(path)) { "no file" }
    return data.bytes?.readBytes(data.length.toInt()) ?: ByteArray(0)
}

@OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
actual fun deleteTempDir(dir: String) {
    NSFileManager.defaultManager.removeItemAtPath(dir, null)
}

@OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)
actual fun writeFile(path: String, bytes: ByteArray) {
    val data = if (bytes.isEmpty()) NSData() else bytes.usePinned { NSData.create(bytes = it.addressOf(0), length = bytes.size.toULong()) }
    check(data.writeToFile(path, atomically = false))
}

/** `build.gradle.kts` passes the folder as `SIMCTL_CHILD_DATABASE_FIXTURE_ROOT`. simctl strips the prefix. */
actual fun fixtureBytes(path: String): ByteArray {
    val root = NSProcessInfo.processInfo.environment["DATABASE_FIXTURE_ROOT"] as? String
        ?: error("DATABASE_FIXTURE_ROOT is not set: run through ./gradlew :core:database:iosSimulatorArm64Test")
    return fileBytes("$root/$path")
}
