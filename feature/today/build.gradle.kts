// The Today screen of one device (docs/screens.md), shared Compose in `commonMain` for the Android
// app and the iOS framework. A plain TodayController over the TodaySource port exposes a StateFlow and
// the confirmation dialogs. Android adapts DeviceFacade, iOS adapts the companion state.
// The live reading is the shared protocol model, its meaning comes from the metric registry, and the
// copy is a Compose resource, one catalogue for both apps.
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
            api(project(":core:history"))
            api(project(":core:settings"))
            api(project(":core:units"))
            api(project(":ui:designsystem"))
            // The shared "N ago" formatter and its words.
            implementation(project(":ui:strings"))
            // Page 1 is read for the GPS line only while the screen shows.
            implementation(libs.jetbrains.lifecycle.runtime.compose)
        }
        commonTest.dependencies {
            implementation(project(":core:model"))
        }
        // Robolectric lays out the device card in Arabic.
        getByName("androidHostTest").kotlin.srcDir(rootProject.file("tools/ui-test/android"))
        getByName("androidHostTest").dependencies {
            implementation(libs.androidx.activity.compose)
            implementation(libs.robolectric)
        }
    }
}
