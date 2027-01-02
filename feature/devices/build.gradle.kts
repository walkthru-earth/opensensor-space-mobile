// The My devices screen (docs/screens.md, My devices), shared Compose in `commonMain` for the Android
// app and the iOS framework. One list of nearby, known and Wi-Fi sensors with Forget and Collect all.
// A plain DevicesController reads narrow ports (known devices, the radios, the archive glance and
// Collect all). Android backs them with Room, BleScanner and WorkManager, iOS with the Keychain
// credential, CoreBluetooth, NWBrowser and the receipt index. No transport work in composables.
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
            api(project(":core:settings"))
            api(project(":core:history"))
            // ThingSetupWatch, the shared rule for which sensors ask for setup (#272).
            api(project(":core:sync"))
            api(project(":ui:designsystem"))
            api(project(":ui:permissions"))
            implementation(project(":ui:strings"))
            implementation(libs.jetbrains.lifecycle.runtime.compose)
        }
        // Robolectric lays out a station card in Arabic and the whole page on small phones.
        getByName("androidHostTest").kotlin.srcDir(rootProject.file("tools/ui-test/android"))
        getByName("androidHostTest").dependencies {
            implementation(libs.androidx.activity.compose)
            implementation(libs.robolectric)
        }
    }
}
