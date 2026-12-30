// The Settings screen (docs/screens.md, Settings), shared Compose in `commonMain` for the Android app
// and the iOS framework. A plain SettingsController over `:core:settings` exposes a StateFlow, like
// DiscoverController. Hilt wraps it on Android, AppRoot builds it on iOS. The copy is a Compose
// resource, one catalogue for both apps.
// opensensor.kmp.compose-feature sets the Android and iOS targets, Compose and the resources package.
// opensensor.kmp.compose-web adds the browser.
plugins {
    id("opensensor.kmp.compose-feature")
    id("opensensor.kmp.compose-web")
}

// The privacy policy address of gradle.properties, one constant for both apps (PrivacyPolicy.kt).
val generatePrivacyPolicyUrl = tasks.register<GeneratePrivacyPolicyUrl>("generatePrivacyPolicyUrl") {
    url.set(privacyPolicyUrl)
    output.set(layout.buildDirectory.dir("generated/privacyPolicy/commonMain/kotlin"))
}

// BundledPrivacyPolicyTest reads the policies and their copies as files, so a changed text alone has to run it.
tasks.withType<Test>().configureEach {
    inputs.files(
        rootProject.file("docs/privacy-policy.md"),
        rootProject.file("docs/privacy-policy-web.md"),
        file("src/commonMain/composeResources/files/privacy/privacy-policy.md"),
        file("src/wasmJsMain/composeResources/files/privacy/privacy-policy-web.md"),
    ).withPropertyName("privacyPolicies").withPathSensitivity(PathSensitivity.RELATIVE)
}

kotlin {
    compilerOptions {
        optIn.add("androidx.compose.material3.ExperimentalMaterial3Api")
    }

    sourceSets {
        commonMain { kotlin.srcDir(generatePrivacyPolicyUrl) }
        commonMain.dependencies {
            api(project(":core:settings"))
            api(project(":core:units"))
            api(project(":ui:designsystem"))
            // The privacy note, shared with My devices, and the line for a failed save.
            implementation(project(":ui:strings"))
            // The permission kinds, their state and the link to the phone's settings.
            api(project(":ui:permissions"))
            // Reads the generated library list of Third-party notices (LibraryList.kt).
            implementation(libs.kotlinx.serialization.json)
        }
        // Robolectric has Android's ICU, which writes the dates of the picker, and Android's own dialog layout.
        getByName("androidHostTest").dependencies {
            implementation(libs.robolectric)
            implementation(libs.androidx.activity.compose)
        }
    }
}
