// The iOS app's shared Kotlin: the Compose screens and the Swift-facing API, built as the static
// OpenSensorShared framework (opensensor.kmp.ios-framework). iOS only, with no JVM target, so
// `commonMain` consumes the Android and iOS Compose feature modules directly. The convention adds
// Compose, kotlin-test and kotlinx-coroutines-test. `commonTest` runs on the iOS simulator in
// `verifyIos`.
plugins {
    id("opensensor.kmp.ios-framework")
    alias(libs.plugins.aboutlibraries)
}

// The library list under Settings, About and help, Third-party notices (build-logic LibraryNotices.kt). It
// is generated from iosArm64CompileKlibraries, the klibs the device framework links, into the iOS
// Compose resources as files/aboutlibraries.json. The plugin's per target task matches no native
// configuration (it looks for <target>RuntimeClasspath), so the whole-module task takes the
// configurations whose name contains that one, which is only itself. checkLibraryNotices in
// `verifyIos` fails for a library without a licence or its notices, and compares the MapLibre
// notices with those of its klib.
val iosLibraryDir = layout.buildDirectory.dir("generated/aboutLibraries/ios")
configureLibraryNotices {
    collect.all.set(true)
    collect.filterVariants.add("iosArm64CompileKlibraries")
    export.outputFile.set(iosLibraryDir.map { it.file("files/aboutlibraries.json") })
}
compose.resources {
    publicResClass = false
    packageOfResClass = "space.opensensor.ios.resources"
    customDirectory("iosMain", tasks.named("exportLibraryDefinitions").map { iosLibraryDir.get() })
}
checkLibraryNotices(
    files(iosLibraryDir.map { it.file("files/aboutlibraries.json") }).builtBy("exportLibraryDefinitions"),
    noticeArchives("iosArm64CompileKlibraries", null),
    gate = "verifyIos",
)

// The debug demo sensor (#310) is in the framework of the Xcode Debug configuration only. Xcode's
// build phase runs embedAndSignAppleFrameworkForXcode with CONFIGURATION set, and any value but
// exactly `Debug` (Release, a custom one) compiles `src/iosNoDemo` without `:core:demo`, whatever
// `opensensor.iosDemo` says. Gradle runs outside Xcode leave CONFIGURATION unset and build with the
// demo, so verifyIos runs IosDemoTest. They make no app. `-Popensensor.iosDemo=false` builds without
// it anywhere, which the iOS CI job compiles so the Release source set stays green.
val iosDemo: Boolean = providers.environmentVariable("CONFIGURATION").map { it == "Debug" }.orElse(true)
    .zip(providers.gradleProperty("opensensor.iosDemo").map(String::toBoolean).orElse(true)) { xcode, wanted -> xcode && wanted }
    .get()

// An App Store build is an Xcode archive, which runs the build phase with ACTION=install. It needs the
// published privacy policy address. A plain build, Debug or Release, runs with ACTION=build and does
// not (docs/store-compliance.md).
val checkStorePrivacyPolicy = registerStorePrivacyPolicyCheck()
if (providers.environmentVariable("ACTION").orNull == "install" && providers.environmentVariable("CONFIGURATION").orNull != "Debug") {
    tasks.matching { it.name == "embedAndSignAppleFrameworkForXcode" }.configureEach { dependsOn(checkStorePrivacyPolicy) }
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation(project(":core:protocol"))
            implementation(project(":core:history"))
            implementation(project(":core:units"))
            implementation(project(":core:settings"))
            implementation(project(":core:sync"))
            implementation(project(":core:templates"))
            implementation(project(":core:archive"))
            // The ThingKinds registry (ThingKindsIos.kt).
            implementation(project(":core:thing"))
            // The WHO moods of the air family (CompanionState).
            implementation(project(":family:air"))
            // The sensor families and Thing kinds the app installs at launch (ThingKindsIos.kt).
            implementation(project(":family:registry"))
            // The Room index and removed-file marks, shared with Android (IosArchiveDatabase).
            implementation(project(":core:database"))
            implementation(project(":feature:discover"))
            // The shared map. The app sizes and clears its tile cache (MapCache).
            implementation(project(":ui:map"))
            implementation(project(":feature:history"))
            // Files, the inspector and export over the phone archive (docs/screens.md, Files).
            implementation(project(":feature:files"))
            implementation(project(":feature:settings"))
            // Today of the connected sensor, the same screen and confirmations as Android.
            implementation(project(":feature:today"))
            // My devices, the shared list of nearby, known and Wi-Fi sensors.
            implementation(project(":feature:devices"))
            implementation(project(":feature:debug"))
            // Device settings of a Bluetooth sensor, the same cards and confirmations as Android.
            implementation(project(":feature:device"))
            // The Add sensor wizard, the same steps as Android.
            implementation(project(":feature:setup"))
            // The shared shell: bottom bar, per-tab stacks, Back and the iOS edge swipe.
            implementation(project(":feature:shell"))
            // viewModel { } holders for controllers kept per navigation entry.
            implementation(libs.jetbrains.lifecycle.viewmodel.compose)
            implementation(project(":ui:designsystem"))
            // The companion copy, resolved from UiText at the composable edge.
            implementation(project(":ui:strings"))
            implementation(project(":ui:permissions"))
        }
        commonTest.dependencies {
            implementation(project(":core:storage:testkit"))
        }
        // The demo sensor is for debug builds only (#310), see iosDemo below.
        iosMain { kotlin.srcDir(if (iosDemo) "src/iosDemo/kotlin" else "src/iosNoDemo/kotlin") }
        if (iosDemo) {
            iosMain.dependencies { implementation(project(":core:demo")) }
            iosTest { kotlin.srcDir("src/iosDemoTest/kotlin") }
        }
    }
}

// IosBundleGateTest reads Info.plist, PrivacyInfo.xcprivacy and the Xcode project from this checkout.
// simctl hands SIMCTL_CHILD_ variables to the test process without the prefix.
val iosDir: String = projectDir.parentFile.absolutePath
tasks.withType<org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeSimulatorTest>().configureEach {
    environment("SIMCTL_CHILD_OPENSENSOR_IOS_DIR", iosDir)
    // So an edited plist, privacy manifest, entitlements file or project reruns the gate.
    inputs.dir("$iosDir/App").withPropertyName("iosApp").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.file("$iosDir/OpenSensor.xcodeproj/project.pbxproj").withPropertyName("iosProject").withPathSensitivity(PathSensitivity.RELATIVE)
}
