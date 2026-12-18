package space.opensensor.data.history

import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSFileManager
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID
import space.opensensor.data.history.parquet.LocalFileReader
import space.opensensor.storage.AtomicFiles
import space.opensensor.storage.IosAtomicFiles
import space.opensensor.storage.IosStorageTree
import space.opensensor.storage.StorageTree

/**
 * The :core:parquet fixture directory of this checkout. `build.gradle.kts` passes it to the simulator
 * process as `SIMCTL_CHILD_PARQUET_FIXTURES`; simctl strips the prefix.
 */
private val fixtureRoot: String
    get() = NSProcessInfo.processInfo.environment["PARQUET_FIXTURES"] as? String
        ?: error("PARQUET_FIXTURES is not set: run through ./gradlew :core:history:iosSimulatorArm64Test")

actual fun rawFixtureBytes(path: String): ByteArray = LocalFileReader("$fixtureRoot/$path").use { reader -> reader.read(0, reader.size.toInt()) }

@OptIn(ExperimentalForeignApi::class)
actual fun newTestDir(prefix: String): String {
    val path = "${NSTemporaryDirectory().trimEnd('/')}/$prefix-${NSUUID().UUIDString}"
    check(NSFileManager.defaultManager.createDirectoryAtPath(path, true, null, null)) { "cannot create $path" }
    return path
}

@OptIn(ExperimentalForeignApi::class)
actual fun deleteTestDir(path: String) {
    NSFileManager.defaultManager.removeItemAtPath(path, null)
}

actual fun platformAtomicFiles(tempDir: String): AtomicFiles = IosAtomicFiles(tempDir)

actual fun platformStorageTree(): StorageTree = IosStorageTree()

actual fun saveDerivedSample(name: String, bytes: ByteArray) = Unit
