# Build logic

The convention plugins every module applies. Change targets, bytecode level, test wiring or gate
membership here, once, never in a module build file. See `../docs/build-and-release.md` and
`../docs/architecture.md`.

| Plugin id | Class | For |
| --- | --- | --- |
| `opensensor.kmp.library` | `KmpLibraryConventionPlugin` | A module for the JVM, iOS and the browser (`wasmJs`). Every `:core` module except `:core:database`, and `:family:air` |
| `opensensor.kmp.android-library` | `KmpAndroidLibraryConventionPlugin` | A module for Android, iOS and the browser with no Compose and no JVM target. `:core:database` (Room) |
| `opensensor.kmp.compose-feature` | `ComposeFeatureConventionPlugin` | A shared Compose module for Android and iOS. Every `:feature` and `:ui` module, and `:family:registry` |
| `opensensor.web-app` | `WebAppConventionPlugin` | The web app, `:web` |
| `opensensor.kmp.compose-web` | `ComposeWebConventionPlugin` | The browser target of a shared Compose module, applied after `compose-feature`. Every `:ui` module, `:feature:discover`, `:feature:files`, `:feature:history`, `:feature:settings` and `:feature:shell` |
| `opensensor.kmp.ios-framework` | `IosFrameworkConventionPlugin` | The iOS only module that builds the static `OpenSensorShared` framework. `:ios:shared` |
| `opensensor.jvm.library` | `JvmLibraryConventionPlugin` | A plain Kotlin JVM module. `:tools:history-benchmark` and `:tools:pins` |
| `opensensor.android.application` | `AndroidApplicationConventionPlugin` | The Android app, `:app` |

## Rules

- `build.gradle.kts` registers the plugin ids. `OpenSensorConventions.kt` holds the settings all
  of them share, such as the SDK levels and the JVM bytecode target.
- `Gates.kt` names the root gates, `verify` (`Gates.HOST`), `verifyIos` (`Gates.IOS`) and `verifyWeb`
  (`Gates.WEB`), which `verify` never runs. The
  root build script registers the tasks and lists the `:app` checks and the `build-logic` tests. Each library
  plugin adds its own module tasks with `addToGate`, so a new module that applies one is gated at once
  and needs no list edit.
- `gateMetadataCompiles` adds the metadata compile of every shared source set. A source set only
  the iOS targets share joins `verifyIos`, the rest join `verify`.
- `WebConventions.kt` holds the browser target, its Karma settings and the array range check flag, which
  the module that links a `.wasm` needs too. With `OPENSENSOR_VERSION_NAME` it also drops the path of the checkout from
  the compiled names, for a web app to publish. `webTestFixtures(dir)` serves a folder of this checkout to a
  module's browser tests. Node, Yarn and Binaryen come from the three repositories in
  `settings.gradle.kts`, never from one the Kotlin plugin adds to a project.
- A module asks for `compose-web`, since most screens pair, sync or keep files, which a browser cannot do. A target
  for all would need platform code that does nothing.
- With `compose-web` a rendered test goes in `src/uiTest/kotlin` and runs on the iOS simulator and in the browser, with
  the helpers of `../tools/ui-test/`. Return `renderTests { }` from the test and wait with `awaitUntil`, never
  `waitUntil`, which blocks the browser's one thread. A test that needs an iOS API stays in `iosTest`.
- `iosBuildsEnabled` is true on a Mac with an iOS SDK and without `opensensor.skipIos=true`. The
  root build script reads it to decide whether `verify` runs `verifyIos`, and module build scripts
  read it to leave out iOS only work, such as the H3 C library build of `:core:publicfeed`.
- The Kotlin, Android and Compose Gradle plugins are `compileOnly` here. The root build declares
  them once, so every module and these conventions share one plugin classloader.
- Each Kotlin library plugin gives its module a `test` task, so one name runs its host tests. `:ios:shared` has
  no host tests.
- `LibraryNotices.kt` holds the licence rules and `checkLibraryNotices`, and `PrivacyPolicyUrl.kt` the policy
  address check of store builds. See `../docs/build-and-release.md`.
