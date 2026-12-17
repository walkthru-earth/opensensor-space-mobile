// The firmware contract mirror. `commonMain` compiles for Android's JVM and for iOS; `jvmMain` keeps
// the java.io adapters (file verification and hashing, LAN framing over streams) and the
// MessageDigest SHA-256. `iosMain` holds the CommonCrypto SHA-256.
plugins {
    id("opensensor.kmp.library")
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation(libs.kotlinx.serialization.json)
            // The bundled board templates and app profiles that LIVE profiles come from (#184).
            api(project(":core:model"))
        }
        jvmTest.dependencies {
            implementation(libs.junit)
            implementation(libs.kotlinx.serialization.json)
        }
    }
}

dependencies {
    // Real device Parquet files for the CRC-32 and verification equivalence test.
    "jvmTestImplementation"(testFixtures(project(":core:parquet")))
}

// FirmwareNoticesTest reads the firmware notice header from outside the build, so a cached result
// never stands in for a run against other firmware bytes. The candidates are the
// OPENSENSOR_FIRMWARE_DIR checkout and every sibling folder the test looks for, missing ones included.
val firmwareDir = providers.environmentVariable("OPENSENSOR_FIRMWARE_DIR")
val firmwareNotices = files(
    firmwareDir.map { listOf(File(it, "firmware/common/src/os_notices.h")) }.orElse(emptyList()),
    generateSequence(projectDir) { it.parentFile }.map { File(it, "opensensor-space-firmware/firmware/common/src/os_notices.h") }.toList(),
)

tasks.withType<Test>().configureEach {
    inputs.property("firmwareDirSet", firmwareDir.map { true }.orElse(false))
    inputs.files(firmwareNotices)
        .withPropertyName("firmwareNotices")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}
