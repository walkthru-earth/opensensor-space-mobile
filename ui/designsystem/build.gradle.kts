// The opensensor.space design system, shared by the Android app, the iOS framework and every
// Compose feature module. Brand palette, shapes, the bundled Quicksand and Cairo fonts with the type
// scale, the floating control style, the shared components (cards, buttons, rows, info sheet,
// signal bars, the bottom bar) and the vendored Material icons (AppIcons) live here once so every
// platform looks the same (docs/screens.md, "Design system"). Fonts, their OFL texts, the peacock
// and the component copy are Compose resources.
// opensensor.kmp.compose-feature sets the Android and iOS targets, Compose and the resources package.
// opensensor.kmp.compose-web adds the browser.
plugins {
    id("opensensor.kmp.compose-feature")
    id("opensensor.kmp.compose-web")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            // Feature modules style their screens with the Material 3 types this module themes.
            api(libs.compose.material3)
            // MoodStrip and the mood words take the air family's WhoStep and MoodBlock in their public API.
            api(project(":family:air"))
            implementation(project(":core:history"))
            // The spoken form of a formatted value.
            implementation(project(":core:units"))
            // ConnectionBanner takes the link state of :core:sync in its public API.
            // TransportChip and ThingTopBar also name the link of a Thing by its TransportKind.
            api(project(":core:sync"))
            // The link words both apps share (connecting, ready, pairing repair) come from that catalogue.
            implementation(project(":ui:strings"))
        }
        // Robolectric gives the Android host a real window and the real font scale tables, for the
        // FLAG_SECURE capture guard and the display numeral clamp.
        getByName("androidHostTest").kotlin.srcDir(rootProject.file("tools/ui-test/android"))
        getByName("androidHostTest").dependencies {
            implementation(libs.robolectric)
            implementation(libs.androidx.activity.compose)
        }
    }
}
