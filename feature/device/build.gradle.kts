// The Device section of one sensor (docs/screens.md, Device): pairing, Wi-Fi, Sync over Wi-Fi, paired
// phones, the sensor location on the area map and the fitted sensor sticker. Shared Compose in `commonMain` for the Android app and the iOS
// framework. A plain DeviceConfigController over the DeviceConfigSource port owns the confirmations,
// the validation and the Wi-Fi join poll. Android adapts DeviceFacade, iOS borrows the
// Bluetooth link from BluetoothCompanion. Every write is one `SET_CONFIG` built by `ConfigPatch`.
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
            implementation(project(":core:publicfeed"))
            implementation(project(":ui:permissions"))
            // The area map of Location, CellPicker with its place search.
            implementation(project(":ui:map"))
            api(project(":core:history"))
            api(project(":core:settings"))
            // Latin digits for a typed number.
            implementation(project(":core:units"))
            // The Thing Collection preview of the Cloud upload card (#266), built from the owner site
            // and the upload target only.
            implementation(project(":core:stac"))
            // The requests to the desk that gives a sensor its place (PlaceDesk).
            api(project(":core:net"))
            implementation(libs.kotlinx.serialization.json)
            api(project(":ui:designsystem"))
            // Shared action words such as Cancel.
            implementation(project(":ui:strings"))
            implementation(libs.jetbrains.lifecycle.runtime.compose)
            // The system Back of the pages Share with everybody and Give away.
            implementation(libs.jetbrains.navigationevent.compose)
        }
        androidMain.dependencies {
            implementation(libs.androidx.activity.compose)
        }
        commonTest {
            // The Acme soil probe template and a full `opensensor` footer, test fixtures of the core
            // modules, for the end to end test of a board no app code names.
            kotlin.srcDir(rootProject.file("core/model/src/acmeFixture/kotlin"))
            kotlin.srcDir(rootProject.file("core/history/src/legacyFooterFixtures/kotlin"))
            // The demo sensor answers Give away in real frames. Tests only, no release build links it.
            dependencies { implementation(project(":core:demo")) }
        }
        // Robolectric lays out Android's own dialogs, which differ from the iOS ones.
        getByName("androidHostTest").kotlin.srcDir(rootProject.file("tools/ui-test/android"))
        getByName("androidHostTest").dependencies {
            implementation(libs.robolectric)
        }
    }
}
