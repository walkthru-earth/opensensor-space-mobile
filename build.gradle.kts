// Declare Kotlin plugins once so Android, JVM and Native modules (and the build-logic conventions,
// which only compile against the Kotlin Gradle plugin) share the same plugin classloader.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.kotlin.multiplatform.library) apply false
    alias(libs.plugins.kotlin.multiplatform) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.compose.compiler) apply false
    alias(libs.plugins.compose.multiplatform) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.androidx.room) apply false
    alias(libs.plugins.aboutlibraries) apply false
    // Puts build-logic on this script's classpath for `iosBuildsEnabled` below.
    id("opensensor.kmp.library") apply false
}

// The gates (AGENTS.md). Only the :app tasks are listed here. Every shared module joins the gates
// through its convention plugin (build-logic/src/main/kotlin/Gates.kt), so no module can be missed.
val verifyIos = tasks.register("verifyIos") {
    group = "verification"
    description = "iOS simulator tests of every shared module and the OpenSensorShared framework link"
}

// Apart from `verify`, so no machine needs Chrome for the host gate.
tasks.register("verifyWeb") {
    group = "verification"
    description = "Browser tests of every shared module with a web target, in headless Chrome"
}

// On a Mac with Xcode, `verify` also runs `verifyIos`. Linux CI, a Mac with only the Command Line
// Tools and `-Popensensor.skipIos=true` skip it (`iosBuildsEnabled` in build-logic Gates.kt).
val runIos = iosBuildsEnabled

tasks.register("verify") {
    group = "verification"
    description = "lintDebug, assembleDebug, :app unit tests, the no-demo and no-cells-feed release checks, every shared module's host tests, and verifyIos on a Mac"
    dependsOn(":app:lintDebug", ":app:assembleDebug", ":app:testDebugUnitTest", ":app:checkNoDemoShipped", ":app:checkNoCellsFeedShipped", ":app:checkBundledFilesShipped")
    // The conventions are an included build, so their tests join by hand.
    dependsOn(gradle.includedBuild("build-logic").task(":test"))
    if (runIos) dependsOn(verifyIos)
}

// The JDK that runs Gradle is pinned in gradle/gradle-daemon-jvm.properties (docs/build-and-release.md).
// No download URLs are written, so a machine without a matching JDK fails fast instead of downloading
// one. CI reads the same file for actions/setup-java. Change it with
// `./gradlew updateDaemonJvm --jvm-version=<major>`.
tasks.named<UpdateDaemonJvm>("updateDaemonJvm") {
    toolchainPlatforms.empty()
}
