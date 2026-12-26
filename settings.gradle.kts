pluginManagement {
    // Convention plugins for the shared modules (see build-logic/ and docs/architecture.md).
    includeBuild("build-logic")
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // The tools of the browser target, which the Kotlin plugin would otherwise add to each project
        // (build-logic WebConventions.kt). Each repository serves its one module and nothing else.
        webTool("https://nodejs.org/dist", "org.nodejs:node", "v[revision]/[artifact](-v[revision]-[classifier]).[ext]")
        webTool("https://github.com/yarnpkg/yarn/releases/download", "com.yarnpkg:yarn", "v[revision]/[artifact](-v[revision]).[ext]")
        webTool(
            "https://github.com/WebAssembly/binaryen/releases/download",
            "com.github.webassembly:binaryen",
            "version_[revision]/[module]-version_[revision](-[classifier]).[ext]",
        )
    }
}

fun RepositoryHandler.webTool(address: String, module: String, layout: String) = exclusiveContent {
    forRepository {
        ivy {
            url = uri(address)
            patternLayout { artifact(layout) }
            metadataSources { artifact() }
        }
    }
    filter { includeModule(module.substringBefore(':'), module.substringAfter(':')) }
}

rootProject.name = "opensensor-space-mobile"

// Opt-in host history benchmark, no device archive or hardware access.
include(":tools:history-benchmark")
// Drift checks of version pins outside the version catalog (tools/pins/build.gradle.kts).
include(":tools:pins")

include(":app")
// Protocol, Parquet and history are Kotlin Multiplatform, shared with iOS.
include(":core:protocol")
include(":core:parquet")
include(":core:history")
// The shared model of what a thing measures: board templates, datastreams, scales (#183).
include(":core:model")
// The public Discover feed: port, H3, viewport cover, OpenAQ aggregates (docs/devices-and-discovery.md).
include(":core:publicfeed")
// Display units, metric or imperial, for every screen on both platforms (docs/screens.md, Settings).
include(":core:units")
// WHO 2021 air quality guideline scales and their palette, for every chart and the map.
include(":family:air")
// The one list of sensor families and Thing kinds both apps install at launch.
include(":family:registry")
// HTTP range reads for remote Parquet, OkHttp on Android and NSURLSession on iOS (issue #62).
include(":core:net")
// MemoryBlockStore for the net, history, publicfeed, templates and app tests.
include(":core:net:testkit")
// The shared sync engine (docs/sync-engine.md).
include(":core:sync")
include(":core:archive")
// USB sync over the read only commands of a sensor's serial console (docs/transports.md).
include(":core:usb")
include(":core:imports")
// The one Room database of both phones on the bundled SQLite driver (docs/data-model.md, #100).
include(":core:database")
// Storage classes, durable no-replace commits, free space and the startup janitor's walk (issue #60).
include(":core:storage")
// FakeStorageBudget for the storage, sync and app tests.
include(":core:storage:testkit")
include(":core:settings")
// The STAC File Item of a synced device file, regenerated to check the board's own sidecar (#190).
include(":core:stac")
// Board templates a board serves over BLE or a file footer links to, fetched, verified and cached (#191, #260).
include(":core:templates")
// The Thing kinds each app lists, the opensensor board kind and the PublishGate in front of FileItems (#219).
include(":core:thing")
// The ThingKindContract every kind passes from its own tests.
include(":core:thing:testkit")
// The demo sensor both phones open in debug builds only (#310).
include(":core:demo")
// The design system, shared Compose for Android and iOS (docs/screens.md, Design system).
include(":ui:designsystem")
// The shared MapLibre map, its styles, zoom controls, tile cache, cell outlines and Near me.
include(":ui:map")
// The shared English copy and the repository copy lint (docs/screens.md, Copy).
include(":ui:strings")
// When each permission is asked and where its settings link goes, for both apps.
include(":ui:permissions")
// The Discover map, shared Compose for Android and iOS.
include(":feature:discover")
// The Settings screen, shared Compose for Android and iOS (docs/screens.md).
include(":feature:settings")
// My devices, one shared list of nearby, known and Wi-Fi sensors (docs/screens.md, My devices).
include(":feature:devices")
// The Files screen, its inspector and the export, shared Compose for Android and iOS (docs/screens.md).
include(":feature:files")
// The History screen and its charts, shared Compose for Android and iOS (docs/history-pipeline.md).
include(":feature:history")
// The Today screen of one device, shared Compose for Android and iOS (docs/screens.md).
include(":feature:today")
// The Device section of one sensor, its configuration cards and confirmations, shared Compose for Android and iOS.
include(":feature:device")
// The setup wizard, with the steps the board template declares, shared Compose for Android and iOS (docs/screens.md, Add sensor).
include(":feature:setup")
// The Debug screen, shared Compose for Android and iOS, Developer level only (docs/screens.md, Debug).
include(":feature:debug")
// The app shell: bottom bar, per-tab Navigation 3 back stacks, Back rules (docs/adr/0001-shared-navigation.md).
include(":feature:shell")

// The web app, Discover and Settings in a browser (docs/web.md).
include(":web")

include(":ios:shared")
