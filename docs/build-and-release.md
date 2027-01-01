# Build, verify, release. Stack, hooks, CI, signing, the demo sensor

**Scope:** the `verify` gate, git hooks, GitHub Actions, toolchain versions, permissions, release signing, the store builds, the demo sensor of debug builds, bundled places and third-party notices.
**Code:** `build.gradle.kts` (`verify`), `build-logic/`, `gradle/libs.versions.toml`, `gradle.properties`, `gradle/gradle-daemon-jvm.properties`, `app/build.gradle.kts`, `app/src/main/keepRules/opensensor.keep`, `app/lint-baseline.xml`, `app/src/main/AndroidManifest.xml`, `.pre-commit-config.yaml`, `.editorconfig`, `.github/`, `tools/` ([map](../tools/AGENTS.md)), `core/demo/`, `app/src/debug/`, `app/src/release/`, `ios/shared/src/{iosDemo,iosNoDemo}/`.
**Related:** [architecture.md](architecture.md) (modules the gate builds), [status.md](status.md) (what the gate proves and what it cannot), [store-compliance.md](store-compliance.md) (store forms and the owner's steps).

## Gate

```mermaid
flowchart LR
  C[commit] --> H["pre-commit: whitespace/EOL · YAML/JSON/TOML · large files · private keys · gitleaks · ktlint (staged .kt)"]
  P[push] --> V["pre-push: ./gradlew verify"]
  V --> T[":app lintDebug + assembleDebug + testDebugUnitTest<br/>+ every shared module's host tests<br/>+ verifyIos on a Mac"]
  GH[GitHub PR or push to main] --> W["verify.yml: pre-commit --all-files + ./gradlew verify → debug APK + reports"]
  GH --> B["verify.yml: ./gradlew verifyWeb → shared tests in headless Chrome"]
  GH --> I["verify.yml: macOS → Kotlin iOS tests + one simulator Debug build of the app and the Swift test target"]
  M[by hand on main] --> U["web-publish.yml: checks and builds the web app → GitHub Pages"]
  N[nightly or by hand] --> D["ios-device-release.yml: macOS device Release build, on a v* tag an unsigned archive"]
  N --> S["ios-swift-tests.yml: Swift tests on a simulator"]
  GH --> Q["codeql.yml: actions, C, JS and Python scans on Linux · Swift scan on macOS 26 weekly and by hand only"]
  GP[GitHub PR only] --> DR["dependency-review.yml: new dependencies with a known vulnerability"]
  GH --> R["release.yml: build job (read-only, R8 + signing) → publish job (contents: write) · main → rolling 'latest' · v* tag → permanent release"]
```

```sh
# JAVA_HOME names a JDK 25, see Build JDK below
tools/setup-hooks.sh                 # once per clone
./gradlew --no-daemon clean verify   # the gate; on a Mac with Xcode it includes verifyIos
./gradlew --no-daemon verifyWeb      # the shared tests in headless Chrome, not part of verify
./gradlew --no-daemon :app:assembleRelease -Popensensor.localRelease=true   # R8 check, debug key, never publish
adb install app/build/outputs/apk/debug/app-debug.apk
```

Lint fails the build on errors and on any new warning (`warningsAsErrors = true`). Accepted
warnings are recorded in `app/lint-baseline.xml`. Fix a baselined warning rather than
adding to the file. Regenerate it with `./gradlew :app:updateLintBaseline` only after reviewing every
new entry. The dependency version notices (`GradleDependency`, `NewerVersionAvailable`,
`AndroidGradlePluginVersion`) are disabled because Dependabot owns updates and those checks would
fail the gate on a date rather than on a code change. `testOptions.unitTests.isReturnDefaultValues = true` so `android.util.Log` in a class
under JVM test does not throw. A ktlint hook that reformats a file fails the commit once; re-stage
and commit again. CI has **no phone or Android emulator**; the iOS job runs shared Kotlin
tests on a simulator. BLE, mDNS, permissions and background behavior require hardware
checks, recorded separately in [status.md](status.md) and the firmware repo's `bench-verified.md`.

The repository is public, so standard GitHub-hosted runners, `xcode-27` included, are
[free and unlimited](https://docs.github.com/en/actions/reference/runners/github-hosted-runners).
macOS runners are scarce, though, and a job can wait for one, so `verify.yml` runs once per change.
Pull requests run on `pull_request` only, not again on the branch push. `main` runs on push.
Changes to `docs/` or Markdown alone skip the gate, except the two privacy policies, which tests read, and files
under `composeResources/`, which the apps ship. The one list is `paths` in `verify.yml`. The pre-push hook
reads it too (`tools/docs_only_push.py`) and skips Gradle when every file changed since `origin/main` is
such a document. A missing `origin/main`, a commit that is not checked out or an unreadable range still runs it.
If GitHub drops the idle connection of a push during a long gate, push again with
`GIT_SSH_COMMAND="ssh -o ServerAliveInterval=30" git push`. A branch without a PR runs `verify.yml`
with `workflow_dispatch`. On a pull request a newer push cancels the older run
(`concurrency.cancel-in-progress`). On `main` every run finishes, so each merged commit has its own
result and its run saves the `main` caches.

"iOS native validation" has 60 minutes. Its Kotlin tests stop after 40 minutes, the Xcode build after
20 and the compile without the demo after 15. The caches are saved right after the Kotlin tests, so a
later step that hangs cannot lose them. The step limits add up to more than the job limit, so a late
hang can reach the 60 minutes first and end the job before its logs upload. A slow macOS runner can end
a step at its limit, and so can a hung test. Read the log of the last step that ran, then rerun the job
when it shows a slow runner.

### Nightly iOS checks

Two iOS checks run once a day and by hand, not on pull requests or `main` pushes.

- `ios-device-release.yml`, job "iOS device Release build" (45 minutes). `release.yml` also calls it on
  a `v*` tag, and the tag publishes nothing when it fails. It only reads the Gradle and Kotlin/Native
  caches, so it never saves over the ones the validation job writes.
- `ios-swift-tests.yml`, job "iOS Swift tests on simulator" (30 minutes). `verify.yml` runs the same
  checks on the Mac host and compiles the target on every run. The scheme `OpenSensorTests` builds only
  the hostless target, so this job needs no JDK, Gradle or cache. `tools/boot_simulator.py` boots the
  simulator first, with 4 minutes per attempt and one more attempt on a fresh device. When both fail,
  the step "Boot the simulator" names the simulator and calls it a runner fault. Rerun that job by hand,
  because `retry-ios-runner.yml` never reruns a job that ran a step. The Kotlin tests of `verifyIos` need
  no such step. Gradle runs them with `simctl spawn --standalone`, which boots no simulator.

The cron times (07:23 and 07:43 UTC) are the earliest start, not the real one. GitHub starts scheduled
runs of this repository hours late. The weekly runs of 2026-12-14 to 2026-12-21 began 7 to 20 hours after
their cron time, one of them on the next day. So a missing nightly result in the morning is no failure.
Start the workflow by hand when you need the result now, and read the commit of a nightly run before you
rely on it.

`retry-ios-runner.yml` reruns the failed jobs of `verify.yml` and of the two nightly workflows when an
iOS job never got a runner. GitHub cancels such a job after about 15 minutes with no steps, and the run
concludes as failure. When another job of that run is then rerun by hand, the new attempt carries the iOS job over and
concludes as cancelled, like a run that a newer push or a person cancelled. So a cancelled run is retried only
when GitHub's annotation on the job says "The job was not acquired by Runner", and then only that job runs again.
`tools/retry_unstarted_ios.py` holds the rule. It reruns only when every other job
passed or was skipped and the attempt is below 3. A pull request run also needs its pull request open with
the same head. That head is read again right before the rerun, because a rerun of an old head would
cancel the newer run. Scheduled, manual and `main` runs have no pull request, so they retry without that
check. A job that ran a step
and did not pass is never rerun, so a flaky test stays visible. The hooks job runs the script's self test
on recorded runs (`tools/fixtures/ios_retry.json`). The workflow runs from the default branch only and
never checks out pull request code.

CI runs ktlint on every file, while the local hook checks only staged files, so run
`pre-commit run --all-files` before a merge that touches many Kotlin files.

The `:ui:strings` host audits read source files across the repository. Their Gradle inputs include
the scanned presentation Kotlin, Android and Compose string catalogues, and platform language
and permission declarations (`ui/strings/build.gradle.kts`). A change to those files must rerun
the audits even when `:ui:strings` compiled classes have not changed, so a previous passing result
cannot hide new untranslated copy or missing semantics. A release by hand or from a `v*` tag runs the same host audits
through `verify`. Release-only APK optimization and signer checks remain additional steps.

`FirmwareTemplatesTest` (`:core:model`) compares `core/model/bundled/templates` with
opensensor-space-firmware `docs/shared/templates` byte for byte (#261). The `verify.yml` gradle job
and the `release.yml` `build` job check the firmware out at the commit the bundle was copied from, a
literal `ref` in each workflow (`FirmwareRefPinTest` keeps the two equal), and set `OPENSENSOR_FIRMWARE_DIR`. The sparse checkout also takes `tools/fixtures/stac/collection_cases.json` and `tools/fixtures/stac/templates/` for `FirmwareCollectionStorageTest` and `FirmwareCollectionCasesTest` (`:core:stac`, #266), which fail the same way when those files are missing. The `ref` stays a literal because CodeQL reports a checkout ref read
from a repository file as cache poisoning. With that variable set, a missing checkout fails the test. Locally the
test finds an `opensensor-space-firmware` folder beside the repository and skips without one. The
weekly `live-key-drift.yml` runs the same test against firmware `main`, so a
template the app has not bundled yet turns that run red. The firmware folders are inputs of the
`:core:model` test task, so a cached result never stands in for other firmware bytes.

Scheduled workflows run from the default branch. `live-key-drift.yml` runs weekly and by hand only, so a
green pull request says nothing about firmware `main`. It has three jobs. One compares the LIVE digests of
firmware `main` with the ones the app knows (`tools/check_live_key_drift.py`). One runs the template, notice
bit and Thing Collection tests against firmware `main`. One reads the live Discover Collection and fails when
it lists no cells file the app can draw (`tools/check_discover_collection.py`).

`codeql.yml` is the CodeQL advanced setup, so GitHub's default setup stays off in the repository
settings (GitHub rejects advanced uploads while default setup is on). It scans with the `default`
query suite and the `/language:<lang>` categories default setup used. The `actions`, `c-cpp` (the
vendored H3 C library), `javascript-typescript` and `python` jobs need no build (`build-mode: none`),
take about a minute on Linux, and run on pull requests, pushes to `main`, weekly and by hand. On a
pull request a newer push cancels the older run. "Analyze (swift)" traces the Debug simulator build
of the app with the read-only Gradle cache. It is the longest scan, so it runs weekly (Monday) and by
hand only, never on a pull request or a push. CodeQL cannot trace a build on macOS 27 or with Xcode 27
([changelog](https://github.blog/changelog/2026-10-19-codeql-changes-for-macos-27-xcode-27-and-swift-6-4/)),
so this one job runs on `macos-26` with Xcode 26.6, unlike the Xcode 27.2 of "iOS native validation".
Kotlin is not scanned, because CodeQL extracts Kotlin only from a traced Gradle build.

A green run and the local gates are the acceptance evidence. CodeRabbit reviews pull requests, without the
tests, fixtures and copied files that `.coderabbit.yaml` leaves out.
Run `./ios/tests/verify-native.sh` for the native host checks.

## Build JDK

Gradle runs on **JDK 25**, pinned once in `gradle/gradle-daemon-jvm.properties` (`toolchainVersion=25`).
That file is Gradle's Daemon JVM criteria, stable since Gradle 9.2. It takes precedence over `JAVA_HOME`
and `org.gradle.java.home`, so the terminal, Android Studio (Panda and newer read it) and CI all start the
Gradle daemon on a JDK 25. The file has no download URLs, so Gradle never downloads a JDK. It uses a JDK 25
it finds through `JAVA_HOME`, `/usr/libexec/java_home` on macOS, `/usr/lib/jvm` on Linux and the other
[auto-detection locations](https://docs.gradle.org/current/userguide/toolchains.html#sec:auto_detection).
Without one the build stops at once with `Unable to download toolchain matching the requirements
({languageVersion=25, ...})`.

The build JDK does not set the bytecode. Every module compiles to Java 17, Android's floor
(`OpenSensorConventions.jvmTarget`), class file major 61. `:app` gets it from the
`opensensor.android.application` convention, together with its SDK levels, so the app and the shared
modules cannot drift apart. Without it AGP would compile `:app` to Java 11.

A `./gradlew` started without a JDK 25 in reach fails at once. macOS auto-detection reads `/usr/libexec/java_home`, which lists
only JDKs under `/Library/Java/JavaVirtualMachines` and `~/Library/Java/JavaVirtualMachines`. Homebrew's
`openjdk@25` is keg-only and is not there until you link it, so without the link it counts only when
`JAVA_HOME` points at it. Two common cases run without your shell's `JAVA_HOME`. The pre-push
`gradle-verify` hook, when a GUI git client or an IDE runs the push. And the Xcode build phase
(`ios/OpenSensor.xcodeproj/project.pbxproj`). That phase uses `JAVA_HOME` when it is the pinned major,
then asks `/usr/libexec/java_home` for the pinned major, checks the `release` file of the JDK it gets
back, and fails with an `error:` line pointing at `CONTRIBUTING.md` when neither is a JDK 25.

Local setup, once per machine, is in [CONTRIBUTING.md](../CONTRIBUTING.md). On Linux it takes the JDK from Pixi
and sets `JAVA_HOME`. On a Mac it installs Homebrew's
`openjdk@25`, links it into `/Library/Java/JavaVirtualMachines` (Homebrew's own caveat) and exports
`JAVA_HOME` in `~/.zshenv`. On a Mac check both paths. `java_home -v 25` exits 0 and prints some JDK even when
no JDK 25 is installed, so read the path it prints, or list every JDK with `java_home -V`.

```sh
java -version                         # expect 25
/usr/libexec/java_home -v 25          # Mac only, expect the openjdk@25 path
/usr/libexec/java_home -V             # Mac only, lists every JDK it can see
```

Android Studio is optional. If you use it, keep its Gradle JDK setting (Settings, Build, Execution,
Deployment, Build Tools, Gradle) on Daemon JVM criteria. CI reads `toolchainVersion` from the same file
through the local action `.github/actions/build-jdk-version`, which fails unless the key appears once as
a plain major version, and passes it to `actions/setup-java`. The version lives in one place. To move to
another JDK, run `./gradlew updateDaemonJvm --jvm-version=<major>` on a machine that has that JDK and
commit the file. The root `build.gradle.kts` configures that task to write no download URLs.

## Stack

| | |
| --- | --- |
| Language / UI | Kotlin (`kotlin`), Jetpack Compose through its BOM (`androidxComposeBom`, material3 included), the shared `:ui:designsystem` theme and vendored icons (no dynamic color, no `material-icons-extended`), Navigation 3 (`nav3Core` and `jetbrainsNavigation3`). Versions are the `gradle/libs.versions.toml` keys named here |
| DI / data | Hilt (`hilt`), Room (`androidxRoom`, schema `AppDatabase.version`, exported under `core/database/schemas/`), DataStore Preferences (`androidxDatastore`), WorkManager (`androidxWork`) + `androidx.hilt:hilt-work` (`androidxHilt`), kotlinx.serialization (`kotlinxSerialization`), kotlinx-datetime (`kotlinxDatetime`, shared calendar math), coroutines (`coroutines`). Versions are the `gradle/libs.versions.toml` keys named here |
| Native | Discover adds `maplibre-compose` (`maplibreCompose`, MapLibre Native's Rust engine through `maplibre-native-ffi`, on OpenGL ES on Android), its `location` library for the Near me puck, and `com.uber:h3` (`h3`, JNI). `app/build.gradle.kts` (`ExtractH3Jni`) copies the h3 arm64 and arm libraries out of the jar into `jniLibs` and excludes the jar copies. The APK packages only arm64-v8a and armeabi-v7a because H3 lacks x86 builds. `tools/check_apk_abis.py` checks that set. iOS compiles the vendored H3 C library (`core/publicfeed/src/nativeInterop/h3c`, its README names the version) with `xcrun clang` and binds it through cinterop. `H3VersionPinTest` (`:tools:pins`) fails when the C major and minor differ from `com.uber:h3`. The patch may differ, because h3-java numbers its own releases. The browser target uses the npm package `h3-js` (`h3Js`), whose major and minor the same test holds to the C library and to the lockfile |
| Build | Gradle as `distributionUrl` in `gradle/wrapper/gradle-wrapper.properties` names it (configuration cache on), with the daemon on JDK 25 through the Daemon JVM criteria (see Build JDK). AGP (`androidGradlePlugin`), KSP (`ksp`) and Compose Multiplatform (`composeMultiplatform`) as `gradle/libs.versions.toml` pins them. R8 for release. Every `:core` module and `:family:air` target JVM (Java 17), iOS and the browser (`wasmJs`), except `:core:database`, which targets Android and iOS (`opensensor.kmp.android-library`). Every `:ui` and `:feature` module uses `opensensor.kmp.compose-feature`, Compose Multiplatform for Android (`com.android.kotlin.multiplatform.library`) and iOS, with no JVM target. `:ios:shared` targets iOS only |
| SDK | `compileSdk` **37.2** (the Android 17 QPR2 minor SDK, `release(37) { minorApiLevel = 2 }`), `targetSdk` **37**, `minSdk` **31** (modern Bluetooth permission model; no legacy branches). One place, `build-logic` `OpenSensorConventions`, for `:app` and every shared Android target. A minor SDK adds APIs only, and `targetSdk` takes a major level |
| Style | ktlint `intellij_idea`, `max_line_length = off`, house rules off (`{ a; b }` one-liners, compact `when`, one-line enums, `_x` backing fields, `function-signature`) |

Bump `libs.versions.toml` only to versions you have verified build.

## Web build

`opensensor.kmp.library` gives every `:core` module and `:family:air`, and `opensensor.kmp.android-library` gives
`:core:database`, a `wasmJs` browser target (`build-logic/src/main/kotlin/WebConventions.kt`), and `opensensor.kmp.compose-web` gives it to every
`:ui` module, `:feature:discover`, `:feature:files`, `:feature:history`, `:feature:settings` and `:feature:shell`. The web app is `:web`
([web.md](web.md)), which `web-publish.yml` puts online by hand. `verifyWeb` lays its site out, checks it, opens it in Chrome and runs each module's `wasmJsBrowserTest`, the shared `commonTest` and `uiTest` and the module's
`wasmJsTest`, in headless Chrome through Karma. It finds an installed Google Chrome or reads `CHROME_BIN`. Chrome for Testing does not pass ([CONTRIBUTING.md](../CONTRIBUTING.md#the-gate)).

- `tools/web-test/karma.config.d/` serves the test fixtures of a module, since a browser reads no files, and
  the HTTP range server that `FetchRangeEngineTest` runs against. It also serves the Compose resources of a UI module,
  whose strings, fonts and pictures a browser loads after the first frame.
  Its `opensensor.js` lets a page stay busy for 2 minutes, since Karma otherwise drops one that does not answer a ping within 5 s. A
  frozen Chrome fails the task in under 3 minutes and a crashed one in under 7.
- `-Xwasm-enable-array-range-checks` makes a bad array index throw, as on the phones. Without it the index
  is a WebAssembly trap that no `catch` sees. The compiler applies it where the final `.wasm` is linked, so
  `opensensor.web-app` sets it as well.
- One `.wasm` links at a time in the whole build (`linkOneWasmAtATime`). A UI module links all of Compose, which takes
  up to 2 GB of the Kotlin daemon's 3 GB, and several links at once run it out of memory.
- Gradle downloads Node, Yarn and Binaryen from the three repositories `settings.gradle.kts` declares. Each
  one serves its own module and nothing else, so `FAIL_ON_PROJECT_REPOS` stays on. The Kotlin plugin fixes only their
  versions, so `gradle/verification-metadata.xml` holds their SHA-256 for macOS and Linux and every build checks them. A Kotlin
  bump that brings another version fails until its checksums are there. Take them from `SHASUMS256.txt` of the Node release
  and the `.sha256` files of the Binaryen release. That file trusts every other dependency, so Maven libraries have no checksum here.
- Karma, webpack and their dependencies are not in our `yarn.lock`. The Kotlin plugin installs them from a lockfile of its own, which
  is inside its jar (`KotlinToolingSetupTask`, `YarnBasics.prepareTooling`). In 2.5.0 it has the integrity hash of 487 of 488 packages. The
  other one is Karma, a fork on GitHub fixed by its commit, which only the browser tests run.
- `kotlin-js-store/wasm/yarn.lock` pins the npm packages the modules use, `h3-js` and
  `@js-joda/timezone`, the named time zones of kotlinx-datetime. The build
  fails when it is out of date. Run `./gradlew kotlinWasmUpgradeYarnLock` and commit the result. Dependabot
  does not read npm versions in Gradle files, so bump `h3Js` by hand together with the vendored H3 C library, and
  `jsJodaTimezone` when kotlinx-datetime moves to a newer `@js-joda/core`, for current time zone rules.
- Gradle does not see these packages, so the library notices of the web app name them by hand in
  `config/aboutlibraries-web/`. `WebNoticesTest` fails when a version differs from the lockfile.

## iOS build

The iOS app lives in `ios/OpenSensor.xcodeproj`, with the Compose framework in
`:ios:shared`, which targets iOS only. `verifyIos` runs the simulator tests of every shared module,
including the `:ios:shared` presentation-state tests, and links the framework. Each convention
plugin adds its module's tasks to `verify` and `verifyIos` (`build-logic/src/main/kotlin/Gates.kt`),
including the metadata compile of every shared source set. Only that compile checks `commonMain` on
its own (an expect class must declare the members it inherits), and `assemble` runs it, so a broken
`commonMain` fails `assemble` even when every target compiles. `commonMain` joins `verify`, the iOS only source sets join `verifyIos`.
For the same reason `opensensor.jvm.library` adds `compileKotlin` and `test` of the `:tools` modules to `verify`.
On a Mac with Xcode `verify` runs `verifyIos` too, so the pre-push hook covers iOS. Linux CI skips
it, and `-Popensensor.skipIos=true` skips it locally. A Mac with only the Command Line Tools has no
iOS SDK, so it skips `verifyIos` as well. When Gradle configures the build (the first run, or after
a build script or setting changes, not a configuration cache reuse) it prints a notice that names
Xcode and that setting. In
each of these cases the build also leaves out the H3 C library build and cinterop of
`:core:publicfeed` and turns off the iOS only metadata compiles, so `verify` needs no iOS SDK
(`iosBuildsEnabled` in `Gates.kt`). Xcode compiles the Swift app. Signing teams stay in local Xcode settings
or command-line overrides. See [ios.md](ios.md) for commands,
current feature scope and simulator versus phone qualification.

### GitHub Actions iOS validation

Keep one `iOS native validation` job in `verify.yml`, alongside the Linux checks. It needs no Apple account,
provisioning profile or signing secret.

The project's chosen validation toolchain is **Xcode 27.2 / iOS 27.2 SDK** for every
run, including PRs. Pin the installed release explicitly, not the image default (27.1). The `xcode-27` image is
[generally available](https://github.blog/changelog/2026-10-15-xcode-27-runner-image-generally-available/).
The iOS 18.5 deployment target is a minimum, not a maximum; building with a newer
SDK does not require dropping older devices. See
[Apple's Xcode requirements](https://developer.apple.com/xcode/system-requirements)
and the [Xcode 27 image inventory](https://github.com/actions/runner-images/blob/main/images/macos/xcode-27-arm64-Readme.md).

| Choice | Reason / behavior |
| --- | --- |
| `xcode-27` (standard ARM64 runner) | Matches `iosSimulatorArm64`; validates the latest chosen Apple SDK without an Intel target or a multi-version matrix. |
| Explicit Xcode 27.2 through `DEVELOPER_DIR` | Avoids the runner's moving default and pre-release Xcode installations. |
| Temurin, version read from `gradle/gradle-daemon-jvm.properties`, + repository Gradle wrapper | Uses the same Java major as Linux CI and local builds, and keeps the project's pinned Gradle distribution. |
| `setup-gradle` with `cache-provider: external`, Gradle home through `actions/cache` | `setup-gradle` validates the wrapper and the job caches `~/.gradle/caches` and `~/.gradle/wrapper` itself, with a restore key, so a build file change starts from the previous entry (see CI caches). Do not also enable Gradle caching in `setup-java`. |
| Two Gradle workers | Limits simultaneous native compilation on the standard runner's 7 GB RAM. |
| `ios/tests/verify-native.sh` | Compiles native archive export, LAN framing/policy, RunSlot cancellation, Bluetooth GATT queue and refused bond checks in Swift 6 with complete concurrency checking and warnings as errors. Shared transfer checks run in Kotlin tests. No radio or UI qualification. |
| Xcode Debug simulator build | Compiles Swift adapters, app entry point and the Compose framework through the existing direct-integration build phase. |
| Xcode Release device build, signing disabled, own workflow, nightly, and as an archive on `v*` tags | Checks optimized Kotlin and Swift for device ARM64. Catches failures hidden by Debug/simulator builds; its IPA is unsigned and only for developers. See [iOS archive](#ios-archive). |

Do not substitute `xcodebuild test` for the Kotlin simulator tests or claim native UI test coverage. Give each
test action an explicit installed simulator destination and preserve its result bundle.

Successful validation uploads a zipped simulator `.app`. Install it only on an ARM64 simulator, and check that the
run is of the commit you want. Completed and failed builds attempt to upload toolchain/build
logs, zipped `.xcresult` bundles, and Kotlin HTML/XML test reports, retained for 14
days. Zipping Apple bundles preserves their executable permissions and bundle layout.

Check the [runner image inventory](https://github.com/actions/runner-images/blob/main/images/macos/xcode-27-arm64-Readme.md)
and [Kotlin compatibility matrix](https://kotlinlang.org/docs/multiplatform/multiplatform-compatibility-guide.html)
together when updating Kotlin or Xcode. Do not fall back silently to the default if
the pinned Xcode disappears from the hosted image. The Xcode pin, the Gradle pin
(`gradle/wrapper/gradle-wrapper.properties`) and the AGP pin (`androidGradlePlugin` in
`gradle/libs.versions.toml`) can sit above the range that matrix lists for the pinned Kotlin
(`kotlin`). Passing project builds do not extend the vendor's published compatibility range, so
reassess compatibility during each toolchain update.

### iOS archive

`ios-device-release.yml` takes a `version` and a `build_number`. With both it runs `xcodebuild archive`,
unsigned, and passes them as `MARKETING_VERSION` and `CURRENT_PROJECT_VERSION`, which `ios/App/Info.plist`
reads. Local builds keep the `0.1.0` and `1` of the Xcode project. The run checks the version of the
archived app, matches the UUID of its dSYM to the app binary, scans it for the demo sensor and public
readings, and keeps the dSYMs as an artifact for 14 days. Without inputs, as every night, it only
compiles and keeps the unsigned app for 14 days as the artifact `opensensor-space-ios-unsigned-ipa`. No phone
installs that file until a developer signs it with their own Apple account
([ios.md](ios.md#install-on-your-iphone-from-linux)).

A `v*` tag passes its version and the `release.yml` run number, the same number as the Android
`versionCode`. A rerun of a tag keeps that number, and App Store Connect takes a build number once per
version. So after an upload, use a new tag for the next build. An archive is a store build and fails without the privacy
policy address (see [Store builds](#store-builds)). An unsigned archive cannot be installed or uploaded. It
proves that the store configuration builds. The archive itself is not kept, only its dSYMs and logs, and
those dSYMs match no app that anyone has installed.

The signing and upload steps do not exist yet. When the owner has the account and secrets of
[store-compliance.md](store-compliance.md#owner-steps-in-order), add them as a separate job, started by
hand, behind an `ios-release` [GitHub environment](https://docs.github.com/en/actions/reference/workflows-and-actions/deployments-and-environments)
with a reviewer. Import the certificate into a temporary keychain and delete it in an `always()` step
([GitHub's procedure](https://docs.github.com/en/actions/how-tos/deploy/deploy-to-third-party-platforms/sign-xcode-applications)).
Never keep a keychain, profile or private key as an artifact. TestFlight comes first, and the App Store
submission stays a separate step.

## Gradle settings (`gradle.properties`)

The build cache, parallel execution and the configuration cache are on. The configuration cache
uses the stable key `org.gradle.configuration-cache=true` with `problems=fail`, so a build script
that reads the environment or files outside providers fails at once instead of silently disabling
the cache. The Gradle daemon has a 4 GB heap and the Kotlin daemon 3 GB, sized for Kotlin/Native
linking of the iOS framework and R8 on the release APK. A second run of the gate reports
"Configuration cache entry reused".

A local JVM or Android compile can fail once with "The following FqNames can't be derived from
DirtyData.dirtyLookupSymbols". This is a Kotlin 2.5.0 bug
([KT-93012](https://youtrack.jetbrains.com/issue/KT-93012)), not a code error. Run the same command
again and it passes. Do not set `kotlin.jvm.enableIncrementalCompilationOfCommonSources=true` against
it before a stable Kotlin 2.5.20. On 2.5.0 it breaks builds more often, even after a comment edit, and
a rerun does not clear that failure ([KT-92405](https://youtrack.jetbrains.com/issue/KT-92405),
[KT-90955](https://youtrack.jetbrains.com/issue/KT-90955)).

KSP stays at 2.3.16 or later. Older versions can break every later `:app:kspDebugKotlin` run with "Number of
loaded files in snapshots differs" ([google/ksp#3334](https://github.com/google/ksp/issues/3334)).

## Release build optimization (R8)

The release build type uses the AGP 9.3+ `optimization { enable = true }` block, which turns on R8
code optimization and resource shrinking with the default `proguard-android-optimize` rules. Project
keep rules live in `app/src/main/keepRules/opensensor.keep`, the source set the new DSL reads. See
[Enable app optimization](https://developer.android.com/topic/performance/app-optimization/enable-app-optimization).

| Rule | Why |
| --- | --- |
| `-keepnames class * extends java.lang.Throwable` | messages fall back to `e::class.simpleName`, which people and diagnostics see |
| `-keepnames` for `ConnectionState`, `Frame`, `Request` and their subtypes | their simple names appear in the Debug screen, frame log and protocol errors |
| `-keepattributes InnerClasses,EnclosingMethod` | `getSimpleName` of a nested class reads these attributes |
| kotlinx.serialization companion rules for `space.opensensor.**` | `serializer<T>()` lookups of the app's `@Serializable` types, in addition to the library's consumer rules |
| `-keepnames class * implements NavKey` | Navigation 3 saves keys by class name and restores them with `Class.forName` |
| `-keepattributes SourceFile,LineNumberTable` | readable stack traces after retrace |
| `-keep class com.uber.h3core.** { *; }` | the h3 JNI library binds `NativeMethods` by name and constructs `LatLng`, `H3Exception` and `ArrayList` from native code |
| `-keepclassmembers` for the constructor of every `ComponentRegistrar` | ML Kit, behind the sticker scanner, makes them by name from its manifest. Its `firebase-components` 16.1.0 keeps only the classes, and since AGP 9 (`android.r8.strictFullModeForKeepRules`) that no longer keeps the constructor |

`tools/check_manifest_constructors.py app/build/outputs/apk/release/app-release.apk` fails when a class
the manifest names is missing or lost that constructor. The release workflow runs it on the release APK.
The AAB comes from the same R8 run. A new library that makes classes by name needs the same look at its rules.

Each release publishes `mapping-<version>.txt.gz` next to the APK, and the release workflow fails if
the mapping is missing. The workflow compresses it with `gzip -9 -n`, so the same mapping always
gives the same bytes, and `SHA256SUMS.txt` lists the `.gz` file. Run
`gunzip mapping-<version>.txt.gz` first, then retrace a stack trace with `retrace` from the Android
SDK command-line tools and the unpacked `mapping-<version>.txt`.

**Local check without the release key.** `./gradlew :app:assembleRelease -Popensensor.localRelease=true`
builds the minified release signed with the debug key. Without the flag, release tasks require all four `OPENSENSOR_*` signing variables.
The flag is refused when `CI` is set, so it can not produce a published artifact. A debug-signed
release can not update an installed release build, so uninstall first when testing it on a phone.

`ndk.abiFilters` keeps `arm64-v8a` and `armeabi-v7a`. `tools/check_apk_abis.py` fails the verify
and release workflows when the APK or AAB holds any other ABI or one ABI lacks MapLibre, its location puck plugin or h3.
`tools/check_page_size.py` fails them when a 64-bit library cannot load with 16 KB memory pages, which
Play requires. It reads the alignment of the LOAD and RELRO segments, the offsets in the APK, and the
alignment the AAB asks Play for.

A pull request runs these checks and `tools/check_required_features.py` on the debug APK, on purpose.
A release build would slow every pull request, and the debug APK packs the same native libraries and
merges the same library manifests, plus the debug ones. The release workflow reads the release APK and
AAB before it publishes. So a problem that only R8 or the release source set causes shows up there.

**R8 runtime behavior is not yet qualified on a phone.** Before the first tagged release, install the
minified APK on a phone and check BLE and LAN sync, History charts, background sync, error messages and back stack restore after process death.

## Permissions (`AndroidManifest.xml`)

`PlatformNeedsTable` in `:core:thing` lists these per kind, and `ManifestPermissionsTest` holds the
merged manifest to it ([store-compliance.md](store-compliance.md#per-kind-gates-227)).

| Permission | Why | Runtime? |
| --- | --- | --- |
| `BLUETOOTH_SCAN` (`neverForLocation`), `BLUETOOTH_CONNECT` | the BLE pipe | yes |
| `INTERNET` | LAN sockets to hosts from mDNS `_ossync._tcp` discovery, and anonymous read-only GETs that "Show public sensors" turns off. These are the OpenAQ aggregates feed and the Protomaps PMTiles basemap on `data.source.coop` (`OpenAqAggregatesFeed.DEFAULT_ROOT`, `ui/map` `files/basemap/*.json`), glyphs and sprites from `protomaps.github.io`, and a board template by its footer href on `raw.githubusercontent.com` (`TemplateHrefs`). No other endpoint | – |
| `ACCESS_NETWORK_STATE` | `SyncTriggers` hears when Wi-Fi arrives, and the map engine asks for its tiles through Android's `HttpEngine`, which needs it. A normal permission | – |
| `ACCESS_LOCAL_NETWORK` | mDNS + LAN on API 37+; denial leaves BLE working | yes, API 37+ only |
| `FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_DATA_SYNC` + `FOREGROUND_SERVICE_CONNECTED_DEVICE` | `SyncForegroundService` (types `connectedDevice` and `dataSync`) and the worker's `setForeground` | – |
| `POST_NOTIFICATIONS` | progress + summary notifications | yes, API 33+ |
| `WAKE_LOCK` | **only** `LanWifiLock` during LAN transfers; no CPU wake lock anywhere | – |
| `REQUEST_COMPANION_RUN_IN_BACKGROUND`, `REQUEST_COMPANION_USE_DATA_IN_BACKGROUND`, `REQUEST_COMPANION_START_FOREGROUND_SERVICES_FROM_BACKGROUND`, `REQUEST_OBSERVE_COMPANION_DEVICE_PRESENCE` | "wake when nearby": the system's presence exemptions apply only while an associated logger is in range ([background-sync.md](background-sync.md#triggers-starting-a-run-before-the-period-is-up)) | – (normal); the association itself is one system dialog |
| `RECEIVE_BOOT_COMPLETED` | restart the process after boot so the Wi-Fi-arrival and advertising-flag registrations are re-armed; schedules nothing itself | – |

Only approximate location (`ACCESS_COARSE_LOCATION`), requested when **Near me**
or the area map's **Use phone location** is tapped. No fine or background
permission. Device provisioning sends only the selected H3 cell after explicit
Save, never the phone fix. See [device-location.md](device-location.md). The app has no
accounts and no analytics or crash reporting of its own. Google's sticker scanner brings ML Kit usage logging
([store-compliance.md](store-compliance.md#google-code-scanner)). `allowBackup` with
`dataExtractionRules` ([data-model.md](data-model.md#backup)).

## Releases

`release.yml` publishes two kinds of release from this repository. No store release exists yet.

**Release condition, moving sensors.** No app with the notice about trips
([pull request 532](https://github.com/walkthru-earth/opensensor-space-mobile/pull/532)) goes out before
[opensensor-registry pull request 67](https://github.com/walkthru-earth/opensensor-registry/pull/67) is merged and its gateway is
deployed. The gateway before it refuses every file of a moving sensor, also of an owner who agreed to the notice. This covers the
rolling `latest` build too. A merge to `main` publishes that one by itself, so pull request 532 is merged only after the
deploy. It covers each `v*` tag and each store upload as well. Remove this paragraph once the gateway is deployed.

| | Rolling `latest` | `v*` tag |
| --- | --- | --- |
| Starts on | a push to `main` that touches more than `docs/` or Markdown, or by hand | a pushed tag of `v` and three whole numbers, such as `v1.2.0`. Any other form is refused |
| Tests in the run | `:app:checkNoDemoShipped` only on a push, since `verify.yml` tests the same commit at the same time. The full `verify` when started by hand | the full `verify`, and the iOS device archive in its own job |
| Needs the privacy policy address | no | yes, see [Store builds](#store-builds) |
| Android files | one signed APK | the signed APK and the app bundle (`.aab`) for Google Play |
| iOS files | none | none in the release. The dSYMs of an unsigned archive stay as a workflow artifact, see [iOS archive](#ios-archive) |
| Release | the pre-release "Latest Android build (rolling)", replaced in place | permanent, marked as the latest release |

Both also carry the gzipped R8 mapping and `SHA256SUMS.txt`. The APK and the AAB have signed build provenance, the
mapping has none. The APK holds
`arm64-v8a` and `armeabi-v7a`. The `versionCode` is the number of the `release.yml` run, so it only grows
across both kinds. On a tag one Gradle run builds the APK and the AAB, so they share the commit,
`versionCode`, signing key and R8 mapping, and pass the same scans. A rolling APK does not wait for the
`verify` run of its commit, so check that run before relying on it.

```mermaid
flowchart TD
  S[push to main or by hand] --> B
  T[v tag] --> P{three whole numbers and policy address set}
  P -->|no| X[stop, nothing published]
  P -->|yes| B[build job. verify or the short tasks, sign, scan]
  B -->|a check fails| X
  B -->|tag| I[iOS archive job]
  I -->|fails| X
  B -->|main| M{main still at this build}
  M -->|no| K[keep the workflow artifact only]
  M -->|yes| A[attest]
  I --> A
  A --> R[publish the release]
```

**Build job.** It runs with a `contents: read` token, reads the Gradle cache read-only and restores the
Kotlin/Native cache without saving it. Signing is **fail-closed**. The job needs the four keystore secrets
plus `RELEASE_CERT_SHA256`, opens the key entry and compares its certificate with that value before
Gradle starts. Then it checks the signer of the APK with `apksigner`, and of the AAB with `jarsigner`,
`keytool` and `openssl`, which also refuse an unsigned entry and a certificate outside its dates. After that
come the scans for ABIs, 16 KB pages, required features, the demo sensor and public readings. The files stay
as a workflow artifact for 14 days, the organisation maximum. The expected certificate is
`CN=AQ Sync, O=walkthru.earth`, SHA-256 `b039d9e8…f04f3f7`.

**Publish job.** It is the only job that can write tags and releases. It attests the files first
(`actions/attest`), then moves the tag and the release, so a signing failure changes nothing public. A rolling
build publishes only while `main` is at its commit, or ahead of it by `docs/` and Markdown commits alone. A build
that `main` has overtaken, and one started by hand on another branch, is neither attested nor published. When
pushes come close together GitHub may also cancel a waiting run, and the newest one publishes. A tag has no such
check.

The rolling release is updated in place. The job moves `latest` to the exact built commit through the
[REST API](https://docs.github.com/en/rest/git/refs) and reads it back, uploads the new files, and only then
removes the APK and mapping of older builds. Never point `latest` at another commit than the one its APK was
built from. GitHub refuses a tag on a commit whose workflow files differ from the default branch when the token has no
workflow permission ([rules](https://docs.github.com/en/rest/releases/releases#create-a-release)).

### Check a downloaded release

```sh
TAG=v1.2.0   # or latest
gh release download "$TAG" --repo walkthru-earth/opensensor-space-mobile --dir "release-$TAG"
cd "release-$TAG"
sha256sum -c SHA256SUMS.txt          # every listed file must say OK. On a Mac, shasum -a 256 -c SHA256SUMS.txt
for file in *.apk *.aab; do
  gh attestation verify "$file" --repo walkthru-earth/opensensor-space-mobile
done
```

`latest` has no `.aab`, so name the APK alone there.

### Upload to Google Play

The upload is by hand. A store cannot take a file back, so do it only in this order.

1. Wait until the whole `release.yml` run of the tag is green, the `publish` job included. A run that stopped
   while publishing can leave a release with some files missing or old, although the AAB is there.

   ```sh
   gh run list --repo walkthru-earth/opensensor-space-mobile --workflow release.yml --branch v1.2.0 --limit 1 \
     --json status,conclusion
   ```

   It must say `completed` and `success`. An empty list means that the tag has no run.
2. Download that release into a new folder and run the [check above](#check-a-downloaded-release). Every file
   in `SHA256SUMS.txt` must be there and match, and the AAB must pass `gh attestation verify`.
3. Upload that same `.aab` to internal testing in Play Console, and keep the folder with its mapping.

When a step fails, rerun the failed jobs or make a new tag, then start again at step 1. Never upload a file from a workflow
artifact, a local build or an unfinished release. The APK for Huawei AppGallery follows the same steps.

### Store builds

A store build needs the public privacy policy address, `opensensor.privacyPolicyUrl` in
`gradle.properties`. **It is blank today, so every `v*` tag fails** until the owner publishes the policy and
sets it. `checkStorePrivacyPolicy` fails `:app:bundleRelease` and a non-Debug Xcode archive
(`ACTION=install` with a `CONFIGURATION` other than `Debug`) without it, and `release.yml` runs it on a tag,
whose APK a store can take. `:app:assembleRelease`, the rolling APK, a Debug archive and plain Xcode builds do
not run it. A set value that is not an https address on a public host name fails every build. The check reads
only the form of the address, not whether the page is live.

What else the owner has to do before a store release is in
[store-compliance.md](store-compliance.md#owner-steps-in-order).

### Signing key

`tools/setup-signing.sh` creates `secrets/release.jks` (PKCS12, RSA 4096, 30 years) and `secrets/.env` with
the four variables Gradle reads (`OPENSENSOR_KEYSTORE_FILE`, `OPENSENSOR_KEYSTORE_PASSWORD`,
`OPENSENSOR_KEY_ALIAS`, `OPENSENSOR_KEY_PASSWORD`), then uploads the four keystore secrets to GitHub. It does
not set `RELEASE_CERT_SHA256`. Set that one by hand from the certificate fingerprint the script prints. `secrets/` is
git-ignored. **Back the keystore up.** Without it no future release installs over an existing one.

Release tasks require those four variables and an existing keystore. For a local signed release run
`set -a; source secrets/.env; set +a; ./gradlew :app:assembleRelease`. CI also sets `OPENSENSOR_VERSION_CODE`
and `OPENSENSOR_VERSION_NAME`. A local build uses 1 and 1.0.

### CI supply chain

Every action in `.github/workflows/` is pinned to a full commit SHA with the release tag in a
trailing comment, for example `actions/checkout@<sha> # v7.0.1`. Resolve a new pin with
`git ls-remote https://github.com/<owner>/<repo> refs/tags/<tag>` and use the peeled `^{}` commit
for annotated tags. `.github/dependabot.yml` opens grouped weekly updates for Gradle (Kotlin
toolchain, Android build, Compose, AndroidX, other), GitHub Actions, pre-commit hooks and the
pre-commit version CI installs (pip, `tools/ci/requirements.txt`), after a seven day cooldown. Each
update must pass `verify.yml`. Real BLE, LAN and background behavior after an update still needs a
phone run before a release.

`dependency-review.yml` fails a pull request that adds a dependency with a known vulnerability of high severity
or above. It runs on pull requests only, can only read the repository and writes no comment. It reads the
dependency graph of GitHub, which is on in the repository settings. It covers `tools/ci/requirements.txt` and
`kotlin-js-store/wasm/yarn.lock`. It finds nothing for the GitHub Actions, because GitHub does not match its
advisories to actions pinned by commit SHA, and the pins stay. It finds nothing for the Gradle packages of the
apps, because automatic dependency submission is off and the graph does not hold them.

Three pins live outside the files Dependabot reads, and `:tools:pins` checks them in `verify`.

| Pin | Check |
| --- | --- |
| ktlint version and SHA-256 in `tools/hooks/ktlint.sh` | `KtlintPinTest`. The version also sits in the catalog (`ktlint`, library `ktlint-cli`), so a Dependabot Gradle update bumps it there and the test fails until the script carries the same version and the new release file's SHA-256 |
| Firmware commit of the `opensensor-space-firmware` checkout in `verify.yml` and `release.yml` | `FirmwareRefPinTest`. Both workflows name the same full commit. The weekly `live-key-drift.yml` compares the templates with firmware `main` |
| pre-commit in CI | `PreCommitPinTest`. The hooks job installs `tools/ci/requirements.txt`, one exact version, never a floating `pipx run pre-commit` |

`H3VersionPinTest` in the same module compares the vendored H3 C library with `com.uber:h3`, `h3-js` and the npm lockfile
(Stack, Native). `PolicyHostsTest` there compares the hosts written in shipped code with the privacy
policy. A new host fails until the policy names it or the test lists why the app does not request it. The
storage addresses offered for the sensor's own upload are listed exactly as written, so another host of
the same provider fails too.
`verify` also runs the tests of `build-logic` itself, such as `PrivacyPolicyUrlTest`.

### CI caches

GitHub keeps 10 GB of cache per repository and evicts the least recently used entry above that,
and an entry nobody restores for 7 days. So only `main` saves, and every pull request and release
job restores only.

| Cache | Saved by | Read by |
| --- | --- | --- |
| Gradle on Linux (`setup-gradle`, `cache-read-only` off `main`) | the Linux gradle job on `main` | the Linux gradle and release jobs |
| Dependency files on Linux (`actions/cache/restore` and `actions/cache/save`) | the Linux gradle job on `main`, when a file was added | the Linux gradle job |
| Gradle home on macOS (`actions/cache/restore` and `actions/cache/save`) | "iOS native validation" on every `main` push | "iOS native validation" and "iOS device Release build" |
| `~/.konan` (`actions/cache/restore` and `actions/cache/save`) | the Linux gradle job and "iOS native validation" on `main`, when the exact key missed | the Gradle jobs of `verify.yml`, `release.yml` and `ios-device-release.yml` |
| pre-commit hook environments | the hooks job on `main`, when the exact key missed | the hooks job |

The `~/.konan` key (`.github/actions/konan-cache-key`) is OS, architecture and the Kotlin version
on Linux, which links no iOS binary. On macOS `~/.konan` also holds the compiler cache of every
library an iOS binary links (`klib/cache/*-user-pl`), and a library bump needs new ones, so the
key adds the Xcode version and a hash of `gradle/libs.versions.toml`. A catalog change then saves a
new entry on `main`. Without the hash a library bump would hit the old entry, and every run would build the
changed caches again.
The restore keys first drop the catalog hash and Kotlin version, then the Xcode version, so a bump
starts from the newest entry and builds only what changed. Before saving, `main` deletes the
compilers of older Kotlin versions, so that start does not carry them on. The entry grows a little
with each catalog change until the next Kotlin bump starts a fresh compiler directory.

Kotlin/Native keys each library cache by the whole set of libraries that library links against.
A module that resolves other transitive versions than `:ios:shared` makes its own copy of every Compose cache.
`alignIosLibraryVersions` in `build-logic` holds the iOS builds of every module to the versions the
shipped framework resolves, through dependency constraints that add no library. When a new split
appears, add the library to that list and to the catalog.

The Gradle action removes the dependencies a run did not use before it saves, so a small and a full run on `main` leave
two different dependency entries of 1 GB that take turns. The home entry names one of them. Saving a key that exists does not count as a use, so the
idle one could be evicted while the next run still asked for it, and Maven Central then answered 429 to the full
download. The dependency files have an entry of their own for that reason. Every Linux gradle run restores it by the hash of the catalog,
so it is never the oldest, and `main` saves it again only when a file was added.

The Linux Gradle action keys its home entry by job id and falls back to the newest entry of the
same OS. The read-only release job has never saved one, so it restores the newest Linux entry the
verify gradle job saved on `main`. The macOS Gradle home key is a hash of the catalog, the wrapper,
the build scripts and `build-logic`, then the commit. Each `main` push saves its entry, so the
build cache holds the outputs of the latest sources. A run restores the newest entry of the same
build files, then the newest of the runner, so a build change starts from the previous entry
instead of an empty home. The basic provider of the Gradle action has no such
fallback and saves only in a post step, which a cancelled job skips.

On `main` "iOS native validation" saves both caches right after the Kotlin tests. When those tests
fail or reach their time limit, it saves what they built under the key plus `-partial-`, the run
id and the attempt. The next run restores that entry through the restore key and finishes the work, so one cold
run that times out does not leave every later run cold too.

## Demo sensor (debug builds, `:core:demo`)

One in-process board, `DemoSensor` in `:core:demo` `commonMain`, drives both apps in debug builds
(#310). It implements the `DeviceTransport` port, so the shared `DeviceSession`, `SyncEngine` and
every screen run over it as over a radio. It speaks proto 3 with three small files of 90, 60 and 30 rows
on 2026-09-15 plus one benchmark file of about **1 MiB** (about 8 s at its chunk pace, enough to watch the
notification, Stop and a `.partial` resume), correct CRCs, `live` JSON every **10 s** built from the
bundled CoreS3 board template (`DemoLive`, so it names no sensor). `DemoParquet` writes the files from the
same template, real Parquet with the `opensensor` footer, so History, the inspector and exports have demo
data. It gives a configuration on `GET_CONFIG`, where page 1 is the location page and pages 0 and 2 to 7 all
answer the page 0 snapshot (pairing, Wi-Fi, LAN, with no site or board keys), and pages 8 to 12 and any
longer body answer `ERROR` 1 `page` like a board without the upload layer (firmware `dc55ab8`), a Wi-Fi
scan list (`home`, `walkthru-field` and `CoffeeShop Guest` can be joined, anything else `failed`), a
token, an 8 KiB serial log, and a `REBOOT` that drops the link and applies pending `ble.*` changes.
It persists for the process, like NVS. Fault hooks for tests are `dropLeadingChunks(readIndex)` and
`closedDelayMs`. Extend it rather than mocking.

- **Android.** `app/src/debug` binds `DemoDevices` to `DebugDemoDevices` and is the only source set
  that depends on `:core:demo` (`debugImplementation`). `app/src/release` binds `DemoDevices.None`.
  The More menu of My devices shows *Demo sensor* (`FA:KE:00:00:00:01`) and *Demo sensor over Wi-Fi*
  (`FA:KE:00:00:00:02`, `payload_max` 1024 and `GET_TOKEN` → `ERROR` 13, **not a socket**).
  `TransportFactory.demo` and `isDemoAddress` read `DemoDevices`, so `src/main` names no demo
  class or address.
- **iOS.** `IosDemo` in `ios/shared` stands in for the Swift Bluetooth adapter for one fixed
  peripheral id. `mainViewController` routes that id to it and every other id to Swift unchanged,
  and `SensorSync.collections` lends its link to the shared collections, so Today, Files, Device
  settings, Debug and sync run the same Kotlin. My devices shows a bug icon that opens it. Swift has
  no demo code. Callers reach the demo only through `DemoBuild`, and `ios/shared/build.gradle.kts`
  picks its source set from the Xcode `CONFIGURATION`. Only exactly `Debug` builds `src/iosDemo`,
  which holds `IosDemo` and the only `:core:demo` dependency. Release, or any other configuration,
  builds `src/iosNoDemo`, a `DemoBuild` that offers and opens nothing, so its framework never links
  the module. `opensensor.iosDemo` cannot turn the demo on there. A Gradle run outside Xcode has no
  `CONFIGURATION` and gets the demo, so `verifyIos` runs `IosDemoTest`. It builds no app.
  `-Popensensor.iosDemo=false` forces the no-demo source set anywhere.
- **Release checks.** `:app:checkNoDemoShipped` runs in `verify`. It fails when
  `releaseRuntimeClasspath` reaches `:core:demo`, when `debugRuntimeClasspath` loses it, or when
  the code, resources or keep rules of `src/main` or `src/release` name the demo package or a
  `FA:KE:` address. Markdown there is not read. `verify.yml` runs
  `tools/check_no_demo.py --expect-present` on the debug APK to prove the scan still sees the
  demo, and `release.yml` runs it on the signed release APK, the AAB of a tag and the R8 mapping, which must carry
  no demo class or address. On iOS the same script reads the whole `.app` bundle. "iOS native
  validation" runs it with `--expect-present` on the Debug simulator app and compiles the shared
  Kotlin with `-Popensensor.iosDemo=false`. "iOS device Release build" runs it on the Release app.
- **No bundled readings.** `:app:checkNoCellsFeedShipped` runs in `verify`. It fails when the merged
  release assets hold a Parquet file with an `h3_index` column, so no reading for the Discover map,
  real or made up, can ship. `tools/check_no_cells_feed.py` scans the debug and release APKs, the
  AAB of a tag, the Debug simulator app that CI offers for download and the iOS Release app the same way.
- **Every bundled file arrives.** `:app:checkBundledFilesShipped` runs in `verify`. It fails when a file under
  `composeResources/files/` of a shared module is missing from the merged release assets or has other bytes there.
  The Android asset merge unzips a file that ends in `.gz` and drops that ending, so a gzip file ends in `.gzip`.

## Bundled places

The offline place search ships GeoNames cities15000 (CC BY 4.0) as
`ui/map/src/commonMain/composeResources/files/places/cities15000.tsv.gzip`, 34,208 places in
523,936 bytes. `uv run tools/places/make_places.py` downloads the dump and writes it again,
byte for byte the same for the same download. `BundledPlacesTest` keeps it under 700,000 bytes.

The offline country of the area map ships Natural Earth 10m Admin 0 countries (public domain) as
`ui/map/src/commonMain/composeResources/files/places/countries.parquet`, 244 rows with 238 codes in
1,362,312 bytes of GZIP GeoParquet. `uv run tools/places/make_countries.py` downloads the zip from the versioned
`naciscdn.org/naturalearth/5.1.1/` path, stops when its SHA-256 or its `VERSION.txt` differ from the
pinned values, and writes it again with DuckDB spatial on PATH. `CountryIndexTest` keeps it under 1,500,000 bytes and
checks small, coastal, inland and border places. The pre-commit `check-added-large-files` hook (600 KB)
excludes two files, this one and the Rust standard library notice of MapLibre Native, since a test or check guards each.

## Third-party notices

Settings, *About and help*, *Third-party notices* shows the same sheet in every app (`NoticesSheet` in
`:feature:settings`). It has `NOTICE`, the list of the libraries the app ships, the licence texts
that list names, the own notices of its MIT, BSD and ISC libraries and of the libraries whose binaries
carry code under other licences, and the two font licences. Each section opens on a tap, so the
494 KB Android NDK notice and the Rust standard library notice (HTML in the AAR, shown as text) are
laid out only when read. A heading row says whether it is expanded or collapsed.

The library list comes from the [AboutLibraries](https://github.com/mikepenz/AboutLibraries)
Gradle plugin 15.3.0, applied to `:app`, `:ios:shared` and `:web` and configured once in
`build-logic/src/main/kotlin/LibraryNotices.kt`. It reads the resolved runtime dependencies at build
time, offline, with the SPDX licence texts and the extra entries of `config/aboutlibraries/`
(and `@protomaps/basemaps`, which npm and not Gradle supplies).
Android generates one list per variant into its resources as `R.raw.aboutlibraries`
(`prepareLibraryDefinitions<Variant>`). The iOS framework writes the iosArm64 list into its Compose
resources as `files/aboutlibraries.json`. The plugin's per target task (`exportLibraryDefinitionsIosArm64`)
finds no library on a native target, as it looks for a `<target>RuntimeClasspath` configuration, so
`:ios:shared` uses the module task filtered to `iosArm64CompileKlibraries`, the klibs the device
framework links. `:web` filters it to `wasmJsRuntimeClasspath` and adds `config/aboutlibraries-web/`, the npm packages and the
C code in its `.wasm` files. The texts of all three are in one folder, so each app ships those of the others too, and shows
only the ones its list names.

Strict mode fails the list task for a library without a licence (`requireLicense`) or with a
licence outside Apache-2.0, MIT, BSD-2-Clause and BSD-3-Clause. The Android SDK License and the
ML Kit terms are allowed only for the Google groups that the code scanner brings, and ISC only for the
`regional-preferences` library that MapLibre Compose brings (`ALLOWED_FOR`).
`checkLibraryNotices` (in `verify` for the Android debug and release lists, in `verifyIos` for the
iOS list, in `verifyWeb` for the web list) then fails when Apache-2.0, MIT or a BSD licence has no text in the list, when another
licence has neither text nor address, or when an MIT, BSD or ISC library has no line at its resolved
version in `files/notices/libraries/index.txt` of `:feature:settings`. The Android SDK License and the
ML Kit terms come with an address and no text, so the sheet shows their name and address. The check
does not require their text.
MapLibre Native FFI, Skiko and OkHttp need a line whatever licence the list names, because
their binaries carry code under other licences (`ALWAYS_NEEDS_NOTICE`), and every line that matches a
listed library must be at its resolved version. A line with `from=` folders names where the
library's own archive keeps its notices, the MapLibre runtime AAR and iOS klib and the DataStore
protobuf jar. Where the AAR and the klib hold different files of one name, `rust.md`, the iOS one is
shipped under `ios/` and the browser one under `web/`. The check opens the resolved archive and fails for a file in those folders that the
line does not ship, or ships with other bytes. Git keeps the folder's bytes (`-text` in
`.gitattributes`), and the end-of-file, whitespace and large-file hooks skip it. Skiko's klib carries
no notices, so its line lists the licence files of Skia and the libraries it links at the commits
Skia's `DEPS` pins, with the sources in the comments of `index.txt`. A dependency bump that moves
one of those libraries therefore fails the gate until its notices are copied again from the new
artifact or tag, as the comments in `index.txt` say. To add a library, add it, run
`./gradlew :app:checkLibraryNotices`, and follow what it reports.

## Uses → affects

| Edit… | Affects… |
| --- | --- |
| `libs.versions.toml` | all modules |
| `verify` task in root `build.gradle.kts`, `build-logic/src/main/kotlin/Gates.kt` | pre-push hook and `verify.yml` (both call it) |
| manifest permissions | AGENTS.md non-negotiables; `LanPermission`, `NotificationPermission`, `RuntimeAccess` |
| `DemoSensor` behaviour | `DemoSensorTest`, `DeviceFacadeTest`, `AutoSyncRunnerTest`, `ConcurrentArchiveTest`, `IosDemoTest` and the debug demo on both phones |
| a dependency in `libs.versions.toml` or a module's dependencies | the generated library lists of the apps; `checkLibraryNotices` in `verify`, `verifyIos` and `verifyWeb` |
| `.editorconfig` ktlint rules | the pre-commit hook and CI's `pre-commit --all-files` |
| `app/src/main/keepRules/*.keep` or the release `optimization` block | the published APK; needs a host `-Popensensor.localRelease=true` build and a phone run |
| `app/lint-baseline.xml` | `lintDebug` in `verify`; new warnings fail the gate |
| action SHA pins, `.github/dependabot.yml` | every workflow run; keep the version comment in step with the SHA |
