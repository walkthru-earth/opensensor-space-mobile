package space.opensensor.imports

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.Foundation.NSProcessInfo
import platform.Foundation.dataWithContentsOfFile
import platform.posix.memcpy

/** `build.gradle.kts` passes the fixture root as `SIMCTL_CHILD_GOLDEN_ROOT`. simctl strips the prefix. */
@OptIn(ExperimentalForeignApi::class)
actual fun goldenFile(path: String): ByteArray {
    val root = NSProcessInfo.processInfo.environment["GOLDEN_ROOT"] as? String
        ?: error("GOLDEN_ROOT is not set: run through ./gradlew :core:imports:iosSimulatorArm64Test")
    val data = NSData.dataWithContentsOfFile("$root/$path") ?: error("no file $path under GOLDEN_ROOT")
    val out = ByteArray(data.length.toInt())
    if (out.isNotEmpty()) out.usePinned { memcpy(it.addressOf(0), data.bytes, data.length) }
    return out
}
