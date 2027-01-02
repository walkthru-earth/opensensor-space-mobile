// The Debug screen (docs/screens.md, Debug), shared Compose in `commonMain` for the Android app and
// the iOS framework. It is reachable only at the Developer detail level. A plain DebugController
// over a DebugSource port exposes a StateFlow. Android adapts its connection repository, iOS lends
// short links from its Swift transports. The raw command denylist and the frame redaction live in
// `:core:sync`, so both platforms refuse REBOOT and SET_CONFIG and hide the same secrets.
// opensensor.kmp.compose-feature sets the Android and iOS targets, Compose and the resources package.
plugins {
    id("opensensor.kmp.compose-feature")
}

kotlin {
    compilerOptions {
        optIn.add("androidx.compose.material3.ExperimentalMaterial3Api")
    }

    sourceSets {
        commonMain.dependencies {
            api(project(":core:sync"))
            api(project(":ui:designsystem"))
            // Latin digits for a typed raw command.
            implementation(project(":core:units"))
            // The shared "N ago" formatter and its words.
            implementation(project(":ui:strings"))
            // Pretty printing of the status and config JSON.
            implementation(libs.kotlinx.serialization.json)
            // Local time of day for frame and trace lines.
            implementation(libs.kotlinx.datetime)
        }
        // Robolectric lays out the code blocks in Arabic.
        getByName("androidHostTest").kotlin.srcDir(rootProject.file("tools/ui-test/android"))
        getByName("androidHostTest").dependencies {
            implementation(libs.androidx.activity.compose)
            implementation(libs.robolectric)
        }
    }
}
