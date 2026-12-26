// The permission policy both apps follow (docs/store-compliance.md, "Permission timing"). One table
// from user action to permission, the status model with iOS UNKNOWN for local network, the ask,
// rationale and settings decisions, and the shared dialogs. The OS seams (the Android launchers in
// `:app`, Core Location and Core Bluetooth on iOS) stay on their platforms. Each phone also opens
// the app's system settings page (AppSettings), which a browser has no way to do.
// opensensor.kmp.compose-feature sets the Android and iOS targets, Compose and the resources package.
// opensensor.kmp.compose-web adds the browser.
plugins {
    id("opensensor.kmp.compose-feature")
    id("opensensor.kmp.compose-web")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            // The dialog button labels a caller leaves out come from the shared catalogue.
            implementation(project(":ui:strings"))
            // The Permissions row reads again on resume.
            implementation(libs.jetbrains.lifecycle.runtime.compose)
        }
    }
}
