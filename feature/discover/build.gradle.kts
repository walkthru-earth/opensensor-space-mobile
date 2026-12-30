// The Discover map (docs/devices-and-discovery.md Part 2). Shared Compose in `commonMain` for the
// Android app and the iOS framework. The map itself, its styles, zoom, tile cache and Near me come
// from :ui:map. Discover draws the public cells, own pins and legend on it.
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
            api(project(":core:publicfeed"))
            // The own pins show the newest local reading (LatestReadings) from the host's tiers.
            api(project(":core:history"))
            // DiscoverScreen takes the resolved UnitSystem from its host.
            api(project(":core:units"))
            // DiscoverScreen takes the host's DetailLevel (Simple speaks in moods).
            api(project(":core:settings"))
            // followPhone reads each own Thing's saved cell (ThingPlaces).
            api(project(":core:sync"))
            api(project(":ui:designsystem"))
            // The shared map, its camera rest, zoom controls and Near me.
            api(project(":ui:map"))
            // Ages read in the shared words of every screen (rememberAgoFormatter).
            implementation(project(":ui:strings"))
            // Back first returns an open sheet to peek, on both apps (NavigationBackHandler).
            implementation(libs.jetbrains.navigationevent.compose)
        }
    }
}
