// The shared MapLibre map of both apps (docs/architecture.md). The base map with its camera limits
// and camera rest callback, the bundled basemap and paper styles, zoom controls, the tile cache, the
// plain H3 cell outlines, Near me, the offline place search over bundled GeoNames cities15000 and
// the resolution 8 CellPicker of setup and Device settings. Callers draw their own sources and
// layers in the map's content slot. It
// targets Android directly (not the JVM like :core:*), because maplibre-compose ships a separate
// Android artifact and its desktop JVM variant needs Java 25.
// opensensor.kmp.compose-feature sets the Android and iOS targets, Compose and the resources package.
// opensensor.kmp.compose-web adds the browser.
plugins {
    id("opensensor.kmp.compose-feature")
    id("opensensor.kmp.compose-web")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            // H3Grid, LatLng and GeoBounds, the plain types of the camera and the cell outlines.
            api(project(":core:publicfeed"))
            api(project(":ui:designsystem"))
            // Near me follows the shared permission policy and its settings link.
            api(project(":ui:permissions"))
            // Latin digits for the place search.
            implementation(project(":core:units"))
            // Callers draw their layers in the map's content slot and drive its MapState.
            api(libs.maplibre.compose)
            // Near me, the location provider and the puck layer with its engine plugin.
            implementation(libs.maplibre.compose.location)
        }
        androidMain {
            // The tile cache of the two phones. A browser build of the engine has none.
            kotlin.srcDir("src/phoneMain/kotlin")
            dependencies {
                // The "Near me" coarse location prompt (NearMe.android.kt).
                implementation(libs.androidx.activity.compose)
            }
        }
        iosMain { kotlin.srcDir("src/phoneMain/kotlin") }
    }
}
