// The History screen (docs/history-pipeline.md, docs/screens.md), shared Compose in `commonMain` for
// the Android app and the iOS framework. A plain HistoryController over the `:core:history` ports
// (HistorySeriesReader, HistoryTiers, ArchiveIndex) exposes a StateFlow. Hilt wraps it on Android,
// AppRoot builds it on iOS. The charts draw with a TextMeasurer, never a platform canvas, and the
// copy is a Compose resource, one catalogue for both apps.
// opensensor.kmp.compose-feature sets the Android and iOS targets, Compose and the resources package.
// opensensor.kmp.compose-web adds the browser.
plugins {
    id("opensensor.kmp.compose-feature")
    id("opensensor.kmp.compose-web")
}

kotlin {
    compilerOptions {
        optIn.add("androidx.compose.material3.ExperimentalMaterial3Api")
    }

    sourceSets {
        commonMain.dependencies {
            api(project(":core:history"))
            api(project(":core:settings"))
            api(project(":core:units"))
            api(project(":ui:designsystem"))
            // The track card's map (#263), on the shared basemap and H3 outlines.
            implementation(project(":ui:map"))
            // Shared action words such as Back.
            implementation(project(":ui:strings"))
            // System back from a day to the month it was opened from.
            implementation(libs.jetbrains.navigationevent.compose)
        }
        // Robolectric draws the guideline label, whose paint keeps its style on Android only, and small phones.
        getByName("androidHostTest").kotlin.srcDir(rootProject.file("tools/ui-test/android"))
        getByName("androidHostTest").dependencies {
            implementation(project(":family:air"))
            implementation(libs.androidx.activity.compose)
            implementation(libs.robolectric)
        }
    }
}
