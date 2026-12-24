# Build, verify, release. Stack, hooks, CI, signing, the demo sensor

**Scope:** toolchain versions, permissions declared, the `verify` gate, git hooks, GitHub Actions, release signing, and the debug-only demo sensor used by tests and demos.
**Code:** `gradle/libs.versions.toml`, `gradle.properties`, `gradle/gradle-daemon-jvm.properties`, `build.gradle.kts` (`verify`), `app/build.gradle.kts`, `app/src/main/keepRules/opensensor.keep`, `app/lint-baseline.xml`, `.pre-commit-config.yaml`, `.editorconfig`, `.github/workflows/{verify,release,codeql,ios-device-release,ios-swift-tests,retry-ios-runner}.yml`, `.github/actions/`, `.github/dependabot.yml`, `build-logic/`, `tools/pins/`, `tools/ci/requirements.txt`, `tools/setup-hooks.sh`, `tools/setup-signing.sh`, `tools/check_no_demo.py`, `tools/check_page_size.py`, `tools/retry_unstarted_ios.py`, `core/demo/`, `app/src/debug/`, `app/src/release/`, `ios/shared/src/{iosDemo,iosNoDemo}/`, `AndroidManifest.xml`.
**Related:** [architecture.md](architecture.md) (modules the gate builds), [status.md](status.md) (what the gate proves and what it cannot).

## Gate

```mermaid
flowchart LR
  C[commit] --> H["pre-commit: whitespace/EOL · YAML/JSON/TOML · large files · private keys · gitleaks · ktlint (staged .kt)"]
  P[push] --> V["pre-push: ./gradlew verify"]
  V --> T[":app lintDebug + assembleDebug + testDebugUnitTest<br/>+ every shared module's host tests<br/>+ verifyIos on a Mac"]
  GH[GitHub PR or push to main] --> W["verify.yml: pre-commit --all-files + ./gradlew verify → debug APK + reports"]
  GH --> I["verify.yml: macOS → Kotlin iOS tests + one simulator Debug build of the app and the Swift test target"]
  N[nightly or by hand] --> D["ios-device-release.yml: macOS device Release build, on a v* tag an unsigned archive"]
  N --> S["ios-swift-tests.yml: Swift tests on a simulator"]
  GH --> Q["codeql.yml: actions, C, JS and Python scans on Linux · Swift scan on macOS 26 weekly and by hand only"]
  GH --> R["release.yml: build job (read-only, R8 + signing) → publish job (contents: write) · main → rolling 'latest' · v* tag → permanent release"]
```

```sh
export JAVA_HOME="/opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home"   # a JDK 25, see Build JDK below
tools/setup-hooks.sh                 # once per clone
./gradlew --no-daemon clean verify   # the gate; on a Mac with Xcode it includes verifyIos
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
Changes to `docs/` or Markdown alone skip the gate, except `docs/privacy-policy.md`, which tests read, and files
under `composeResources/`, which the apps ship. The one list is `paths` in `verify.yml`. The pre-push hook
reads it too (`tools/docs_only_push.py`) and skips Gradle when every file changed since `origin/main` is
such a document. A merge, a force push, a tag, a missing `origin/main` or an unreadable range still runs it. A branch without a PR runs it
with `workflow_dispatch`. On a pull request a newer push cancels the older run
(`concurrency.cancel-in-progress`). On `main` every run finishes, so each merged commit has its own
result and its run saves the `main` caches. In "iOS native validation" (60 minutes) the Kotlin tests
stop after 40 minutes and the Xcode build after 20. The caches are saved
right after the Kotlin tests, so a later step that hangs cannot lose them. The step limits add up
to more than the job limit, so a late hang can still reach the 60 minutes first and end the job
before its logs upload. A slow
macOS runner can still end a step at its limit, and so can a hung test. Read the log of the last
step that ran, then rerun the job when it shows a slow runner.

Two iOS checks run every night and by hand, not on pull requests or `main` pushes.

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

`retry-ios-runner.yml` reruns the failed jobs of `verify.yml` and of the two nightly workflows when an
iOS job never got a runner. GitHub cancels such a job after about 15 minutes with no steps, and the run
concludes as failure. `tools/retry_unstarted_ios.py` holds the rule. It reruns only when every other job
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
literal `ref` in each workflow (opensensor-space-firmware `48fec03`, the lean columns of firmware decision 0008), and set
`OPENSENSOR_FIRMWARE_DIR`. The sparse checkout also takes `tools/fixtures/stac/collection_cases.json` and `tools/fixtures/stac/templates/` for `FirmwareCollectionStorageTest` and `FirmwareCollectionCasesTest` (`:core:stac`, #266), which fail the same way when those files are missing. The `ref` stays a literal because CodeQL reports a checkout ref read
from a repository file as cache poisoning. With that variable set, a missing checkout fails the test. Locally the
test finds an `opensensor-space-firmware` folder beside the repository and skips without one. The
weekly `live-key-drift.yml` `templates` job runs the same test against firmware `main`, so a
template the app has not bundled yet turns that run red. The firmware folders are inputs of the
`:core:model` test task, so a cached result never stands in for other firmware bytes.

GitHub Actions runs `verify.yml` on pull requests, on pushes to `main` and by hand, never on a
schedule. Scheduled workflows run from the default branch. `live-key-drift.yml` runs weekly and by hand only, so a green pull request run says nothing
about the firmware `main` check. `release.yml` runs on pushes to `main`, on `v*` tags and by hand.
A push to `main` that only touches `docs/**` or Markdown builds nothing. The rolling tag still moves to
a code build when main is ahead of it by such commits only.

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
A green run and the local gates are the acceptance evidence.
Mobile CodeRabbit provides summaries only, so use a scoped source review before opening a PR.
Run `./ios/tests/verify-native.sh` for the native host checks. No host or simulator gate qualifies
phone radio, screen-off collection or board behavior.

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

Local setup, once per machine, is in [CONTRIBUTING.md](../CONTRIBUTING.md). It installs Homebrew's
`openjdk@25`, links it into `/Library/Java/JavaVirtualMachines` (Homebrew's own caveat) and exports
`JAVA_HOME` in `~/.zshenv`. Check both paths. `java_home -v 25` exits 0 and prints some JDK even when
no JDK 25 is installed, so read the path it prints, or list every JDK with `java_home -V`.

```sh
java -version                         # expect 25
/usr/libexec/java_home -v 25          # expect the openjdk@25 path
/usr/libexec/java_home -V             # lists every JDK it can see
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
| Native | Discover adds `maplibre-compose` (`maplibreCompose`) with its OpenGL Android runtime (MapLibre Native through `maplibre-native-ffi`) and `com.uber:h3` (`h3`, JNI). `app/build.gradle.kts` (`ExtractH3Jni`) copies the h3 arm64 and arm libraries out of the jar into `jniLibs` and excludes the jar copies. The APK packages only arm64-v8a and armeabi-v7a because H3 lacks x86 builds. `tools/check_apk_abis.py` checks that set. iOS compiles the vendored H3 C library (`core/publicfeed/src/nativeInterop/h3c`, its README names the version) with `xcrun clang` and binds it through cinterop. `H3VersionPinTest` (`:tools:pins`) fails when the C major and minor differ from `com.uber:h3`. The patch may differ, because h3-java numbers its own releases |
| Build | Gradle as `distributionUrl` in `gradle/wrapper/gradle-wrapper.properties` names it (configuration cache on), with the daemon on JDK 25 through the Daemon JVM criteria (see Build JDK). AGP (`androidGradlePlugin`), KSP (`ksp`) and Compose Multiplatform (`composeMultiplatform`) as `gradle/libs.versions.toml` pins them. R8 for release. Every `:core` module and `:family:air` target JVM (Java 17) and iOS, except `:core:database`, which targets Android and iOS (`opensensor.kmp.android-library`). Every `:ui` and `:feature` module uses `opensensor.kmp.compose-feature`, Compose Multiplatform for Android (`com.android.kotlin.multiplatform.library`) and iOS, with no JVM target. `:ios:shared` targets iOS only |
| SDK | `compileSdk` **37.2** (the Android 17 QPR2 minor SDK, `release(37) { minorApiLevel = 2 }`), `targetSdk` **37**, `minSdk` **31** (modern Bluetooth permission model; no legacy branches). One place, `build-logic` `OpenSensorConventions`, for `:app` and every shared Android target. A minor SDK adds APIs only, and `targetSdk` takes a major level |
| Style | ktlint `intellij_idea`, `max_line_length = off`, house rules off (`{ a; b }` one-liners, compact `when`, one-line enums, `_x` backing fields, `function-signature`) |

Bump `libs.versions.toml` only to versions you have verified build.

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

Keep one `iOS native validation` job in `verify.yml`, alongside the Linux checks. The device
Release build and the Swift simulator run have their own nightly workflows. The validation job runs on
pushes, pull requests and manual dispatch, so its check is present if made required in a
branch ruleset. Changes to `docs/` or Markdown alone start no run. The workflow
uses read-only repository permissions and cancels an older run only on a pull request. Validation needs
no Apple account, provisioning profile or signing secret.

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
| Explicit Xcode 27.2 through `DEVELOPER_DIR` | Matches the locally checked release build (27B52); avoids the runner's moving default and pre-release Xcode installations. |
| Temurin, version read from `gradle/gradle-daemon-jvm.properties`, + repository Gradle wrapper | Uses the same Java major as Linux CI and local builds, and keeps the project's pinned Gradle distribution. |
| `setup-gradle` with `cache-provider: external`, Gradle home through `actions/cache` | `setup-gradle` validates the wrapper and the job caches `~/.gradle/caches` and `~/.gradle/wrapper` itself, with a restore key, so a build file change starts from the previous entry (see CI caches). Do not also enable Gradle caching in `setup-java`. |
| Separate `~/.konan` cache | Reuses the native compiler, its dependencies and the compiler caches of every linked library, keyed by architecture, Xcode, Kotlin and the version catalog (see CI caches). No DerivedData cache. |
| Two Gradle workers | Limits simultaneous native compilation on the standard runner's 7 GB RAM. |
| `ios/tests/verify-native.sh` | Compiles native archive export, LAN framing/policy, RunSlot cancellation and Bluetooth GATT queue checks in Swift 6 with complete concurrency checking and warnings as errors. Shared transfer checks run in Kotlin tests. No radio or UI qualification. |
| `verifyIos` | Runs the simulator tests of every shared module (every `:core`, `:family`, `:ui` and `:feature` module and `:ios:shared`), compiles the `iosMain`, `appleMain` and `nativeMain` metadata, and links the Debug framework. |
| Xcode Debug simulator build | Compiles Swift adapters, app entry point and the Compose framework through the existing direct-integration build phase. |
| Xcode Release device build, signing disabled, own workflow, nightly, and as an archive on `v*` tags | Checks optimized Kotlin and Swift for device ARM64. Catches failures hidden by Debug/simulator builds; produces no distributable IPA. See [iOS archive](#ios-archive). |

The shared Xcode scheme has one hostless Swift Testing target, `OpenSensorTests`, which runs the
`verify-native.sh` checks on a simulator. `verify.yml` only compiles it, and `ios-swift-tests.yml` runs
it nightly through the scheme of the same name. Do not substitute `xcodebuild test` for the Kotlin
simulator tests or claim native UI test coverage. Give each test action an explicit installed
simulator destination and preserve its result bundle. No simulator result qualifies device
Bluetooth, Bonjour, permission prompts or background behavior.

Successful validation uploads a zipped simulator `.app`; install it only on an
ARM64 simulator. Completed and failed builds attempt to upload toolchain/build
logs, zipped `.xcresult` bundles, and Kotlin HTML/XML test reports, retained for 14
days. Zipping Apple bundles preserves their executable permissions and bundle layout.
The unsigned device product is a compile check, not an iPhone download.

Check the [runner image inventory](https://github.com/actions/runner-images/blob/main/images/macos/xcode-27-arm64-Readme.md)
and [Kotlin compatibility matrix](https://kotlinlang.org/docs/multiplatform/multiplatform-compatibility-guide.html)
together when updating Kotlin or Xcode. Do not fall back silently to the default if
the pinned Xcode disappears from the hosted image. The Xcode pin, the Gradle pin
(`gradle/wrapper/gradle-wrapper.properties`) and the AGP pin (`androidGradlePlugin` in
`gradle/libs.versions.toml`) can sit above the range that matrix lists for the pinned Kotlin
(`kotlin`). Passing project builds do not extend the vendor's published compatibility range, so
reassess compatibility during each toolchain update.

The workflow follows JetBrains' [KMP CI guidance](https://kotlinlang.org/docs/multiplatform/github-actions-for-kmp.html)
and [direct Xcode integration](https://kotlinlang.org/docs/multiplatform/multiplatform-direct-integration.html).
Its cache choice follows the [Gradle action documentation](https://github.com/gradle/actions/blob/main/docs/setup-gradle.md).
Local checks use the Xcode version actually installed on the developer's Mac;
record hosted results separately against the run's exact commit.

### iOS archive

`ios-device-release.yml` takes a `version` and a `build_number`. With both it runs `xcodebuild archive`,
unsigned, and passes them as `MARKETING_VERSION` and `CURRENT_PROJECT_VERSION`, which `ios/App/Info.plist`
reads. Local builds keep the `0.1.0` and `1` of the Xcode project. The run checks the version of the
archived app, matches the UUID of its dSYM to the app binary, scans it for the demo sensor and public
readings, and keeps the dSYMs as an artifact for 14 days. Without inputs, as every night, it only
compiles.

A `v*` tag passes its version and the `release.yml` run number, the same number as the Android
`versionCode`. A rerun of a tag keeps that number, and App Store Connect takes a build number once per
version, so tag again after an upload. An archive is a store build and fails without the privacy policy
address (see [Releases](#releases)). An unsigned archive cannot be installed or uploaded. It proves that the
store configuration builds.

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

KSP stays at 2.3.16 or later. Up to 2.3.15, a library change that gave `:app:kspDebugKotlin`
nothing to process left its output folder on its own classpath, and every later run failed with
"Number of loaded files in snapshots differs"
([google/ksp#3334](https://github.com/google/ksp/issues/3334)). On a branch with the older pin, run
`./gradlew :app:kspDebugKotlin -Pksp.incremental=false` once.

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

Each release publishes `mapping-<version>.txt.gz` next to the APK, and the release workflow fails if
the mapping is missing. The workflow compresses it with `gzip -9 -n`, so the same mapping always
gives the same bytes, and `SHA256SUMS.txt` lists the `.gz` file. Run
`gunzip mapping-<version>.txt.gz` first, then retrace a stack trace with `retrace` from the Android
SDK command-line tools and the unpacked `mapping-<version>.txt`.

**Local check without the release key.** `-Popensensor.localRelease=true` lets
`./gradlew :app:assembleRelease -Popensensor.localRelease=true` build the minified release signed with
the debug key. Without the flag, release tasks still require all four `OPENSENSOR_*` signing variables.
The flag is refused when `CI` is set, so it can not produce a published artifact. A debug-signed
release can not update an installed release build, so uninstall first when testing it on a phone.

`ndk.abiFilters` keeps `arm64-v8a` and `armeabi-v7a`. `tools/check_apk_abis.py` fails the verify
and release workflows when the APK or AAB holds any other ABI or one ABI lacks MapLibre or h3.
`tools/check_page_size.py` fails them when a 64-bit library cannot load with 16 KB memory pages, which
Play requires. It reads the alignment of the LOAD and RELRO segments, the offsets in the APK, and the
alignment the AAB asks Play for.

A pull request runs these checks and `tools/check_required_features.py` on the debug APK, on purpose.
A release build would slow every pull request, and the debug APK packs the same native libraries and
merges the same library manifests, plus the debug ones. The release workflow reads the release APK and
AAB before it publishes. So a problem that only R8 or the release source set causes shows up there.

**R8 runtime behavior is not yet qualified on a phone.** Before the first tagged release
with R8, install the minified APK on a phone and check BLE and LAN sync,
History charts, background sync, error messages and back stack restore after process death.

## Permissions (`AndroidManifest.xml`)

`PlatformNeedsTable` in `:core:thing` lists these per kind, and `ManifestPermissionsTest` holds the
merged manifest to it ([store-compliance.md](store-compliance.md#per-kind-gates-227)).

| Permission | Why | Runtime? |
| --- | --- | --- |
| `BLUETOOTH_SCAN` (`neverForLocation`), `BLUETOOTH_CONNECT` | the BLE pipe | yes |
| `INTERNET` | LAN sockets to hosts from mDNS `_ossync._tcp` discovery, and anonymous read-only GETs that "Show public sensors" turns off. These are the OpenAQ aggregates feed and the Protomaps PMTiles basemap on `data.source.coop` (`OpenAqAggregatesFeed.DEFAULT_ROOT`, `ui/map` `files/basemap/*.json`), glyphs and sprites from `protomaps.github.io`, and a board template by its footer href on `raw.githubusercontent.com` (`TemplateHrefs`). No other endpoint | – |
| `ACCESS_NETWORK_STATE` | merged from the maplibre-compose library manifest (not in our source manifest), a normal permission | – |
| `ACCESS_LOCAL_NETWORK` | mDNS + LAN on API 37+; denial leaves BLE working | yes, API 37+ only |
| `FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_DATA_SYNC` + `FOREGROUND_SERVICE_CONNECTED_DEVICE` | `SyncForegroundService` (types `connectedDevice` and `dataSync`) and the worker's `setForeground` | – |
| `POST_NOTIFICATIONS` | progress + summary notifications | yes, API 33+ |
| `WAKE_LOCK` | **only** `LanWifiLock` during LAN transfers; no CPU wake lock anywhere | – |
| `REQUEST_COMPANION_RUN_IN_BACKGROUND`, `REQUEST_COMPANION_USE_DATA_IN_BACKGROUND`, `REQUEST_COMPANION_START_FOREGROUND_SERVICES_FROM_BACKGROUND`, `REQUEST_OBSERVE_COMPANION_DEVICE_PRESENCE` | "wake when nearby": the system's presence exemptions apply only while an associated logger is in range ([background-sync.md](background-sync.md#triggers-starting-a-run-before-the-period-is-up)) | – (normal); the association itself is one system dialog |
| `RECEIVE_BOOT_COMPLETED` | restart the process after boot so the Wi-Fi-arrival and advertising-flag registrations are re-armed; schedules nothing itself | – |

Only approximate location (`ACCESS_COARSE_LOCATION`), requested when **Near me**
or the area map's **Use phone location** is tapped. No fine or background
permission. Device provisioning sends only the selected H3 cell after explicit
Save, never the phone fix. See [device-location.md](device-location.md). No analytics/crash SDKs, no accounts. `allowBackup` with
`dataExtractionRules` ([data-model.md](data-model.md#backup)).


## Releases

Every push to `main` refreshes the rolling **`latest`** pre-release (one APK with the two ARM ABIs,
`arm64-v8a` and `armeabi-v7a`, the only ones every native library ships, h3 has no x86 build, plus
`SHA256SUMS.txt`); a `v*` tag, three whole numbers such as `v1.2.0`, publishes a permanent release that
also carries the app bundle (`.aab`) for Google Play. One Gradle run builds the APK and the AAB, so they
share the commit, `versionCode`, signing key and R8 mapping, and pass the same scans. Artifact retention 14 days (org max).
Signing is **fail-closed**. Release tasks require all four `OPENSENSOR_*` signing variables and an
existing keystore. Gradle substitutes the debug signing config only for the explicit local
`-Popensensor.localRelease=true` check, which is refused on CI. The release job requires the
four keystore secrets plus `RELEASE_CERT_SHA256`, validates that the alias/private-key entry opens,
compares its certificate fingerprint to the configured value, builds the APK, and checks the APK signer with `apksigner`, and the AAB signer with `jarsigner` and `keytool`, which also refuses an AAB entry that nobody signed, before publishing. A missing,
partial, wrong, or debug configuration fails before release creation. A push to `main` runs only
`:app:checkNoDemoShipped` and `:app:assembleRelease`, because `verify.yml` tests the same commit at the
same time. It does not wait for that result, so check the `verify` run of the commit before relying on a
rolling APK. A run by hand and a `v*` tag run the full `verify` suite against the pinned firmware in the
same job, because a commit from a docs push has no `verify` run of its own. A `v*` tag also runs the iOS
device Release build in its own job, and publishes only when both pass. The expected project key is
`CN=OpenSensor, O=walkthru.earth`, SHA-256 `b039d9e8…f04f3f7`.

A **store** build also needs the public privacy policy address, `opensensor.privacyPolicyUrl` in
`gradle.properties`. `checkStorePrivacyPolicy` fails `:app:bundleRelease` and a non-Debug Xcode archive
(`ACTION=install` with a `CONFIGURATION` other than `Debug`) without it, and `release.yml` runs it before
the APK of a `v*` tag, which a store can take. `:app:assembleRelease`, the rolling APK, a Debug archive and
plain Xcode builds do not run it. A set value that is not an https address on a public host name fails
every build. The check reads only the form of the address, not whether the page is live, which is a step
of the release checklist in [store-compliance.md](store-compliance.md).

`tools/setup-signing.sh` generates `secrets/release.jks` (PKCS12, RSA 4096, 30 y) and
`secrets/.env` with the `OPENSENSOR_*` variables `app/build.gradle.kts` reads
(`OPENSENSOR_KEYSTORE_FILE/PASSWORD`, `OPENSENSOR_KEY_ALIAS/PASSWORD`, `OPENSENSOR_VERSION_CODE/NAME`) and
uploads the four Actions secrets. Local signed release:
`set -a; source secrets/.env; set +a; ./gradlew :app:assembleRelease`. `secrets/` is git-ignored.
**Back the keystore up.** Without it no future release installs over an existing one.

The workflow runs as two jobs, plus the iOS device build on a tag. The `build` job validates the keystore, builds and
checks the signed APK, and on a tag the AAB (after `verify`, unless a `main` push started it), writes the notes and uploads `dist/` with a `contents: read` token. It reads
the Gradle cache read-only and restores the Kotlin/Native cache without saving it, so a release
build never writes a cache entry. The `publish` job is the only
one with `contents: write`. It downloads `dist/`, checks that a rolling build may
still become `latest`, attests the APK and the AAB, then moves the tag and release, so a signing failure changes
nothing public. A build the check refuses, such as one that `main` has overtaken or one started by hand on
another branch, is neither attested nor published. A `v*` tag has no such check and is always attested.
The attestation is signed build provenance (`actions/attest`, which needs `id-token: write` and
`attestations: write`, held by this job only). Check a downloaded APK with
`gh attestation verify <file> --repo walkthru-earth/opensensor-space-mobile`.

Rolling publication uses GitHub's [reference REST API](https://docs.github.com/en/rest/git/refs)
with the publish job's `contents: write` token. It creates or updates `latest`
to the exact verified build SHA and checks that reference before publishing. A
queued build whose SHA is no longer `main` uploads its APK artifact but skips
rolling publication. GitHub may require workflow-write permission when tagging
commits whose workflow files differ from the default branch; REST is not a general
permission bypass. Never retarget an older APK to a newer source SHA to avoid that
restriction. See the [release API permission rules](https://docs.github.com/en/rest/releases/releases#create-a-release).

Update the rolling release in place. Keep its existing assets until the new upload
succeeds, then remove only generated APK/mapping assets from previous builds
(both `mapping-*.txt.gz` and the plain `mapping-*.txt` of older builds).
Do not delete the release or tag before a potentially failing update. The signed
APK artifact is uploaded before publication, so publication failures still leave
the verified build available. No `gh` CLI or additional credential is needed.

The rolling release is titled **Latest Android build (rolling)** because its assets
are Android APKs. Generated notes also describe iOS's current scope and link to the
`verify` workflow's simulator app artifacts and the [iOS archive](#ios-archive) section. Match the
successful validation run's SHA to the release commit before downloading its iOS
artifact. A simulator ZIP is not a signed iPhone app, and an unsigned device compile
check is not a TestFlight release. Do not claim an iOS validation run passed merely
because Android publication succeeded.

### CI supply chain

Every action in `.github/workflows/` is pinned to a full commit SHA with the release tag in a
trailing comment, for example `actions/checkout@<sha> # v7.0.1`. Resolve a new pin with
`git ls-remote https://github.com/<owner>/<repo> refs/tags/<tag>` and use the peeled `^{}` commit
for annotated tags. `.github/dependabot.yml` opens grouped weekly updates for Gradle (Kotlin
toolchain, Android build, Compose, AndroidX, other), GitHub Actions, pre-commit hooks and the
pre-commit version CI installs (pip, `tools/ci/requirements.txt`), after a seven day cooldown. Each
update must pass `verify.yml`. Real BLE, LAN and background behavior after an update still needs a
phone run before a release.

Three pins live outside the files Dependabot reads, and `:tools:pins` checks them in `verify`.

| Pin | Check |
| --- | --- |
| ktlint version and SHA-256 in `tools/hooks/ktlint.sh` | `KtlintPinTest`. The version also sits in the catalog (`ktlint`, library `ktlint-cli`), so a Dependabot Gradle update bumps it there and the test fails until the script carries the same version and the new release file's SHA-256 |
| Firmware commit of the `opensensor-space-firmware` checkout in `verify.yml` and `release.yml` | `FirmwareRefPinTest`. Both workflows name the same full commit. The weekly `live-key-drift.yml` compares the templates with firmware `main` |
| pre-commit in CI | `PreCommitPinTest`. The hooks job installs `tools/ci/requirements.txt`, one exact version, never a floating `pipx run pre-commit` |

`H3VersionPinTest` in the same module compares the vendored H3 C library with `com.uber:h3`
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
| Gradle home on macOS (`actions/cache/restore` and `actions/cache/save`) | "iOS native validation" on every `main` push | "iOS native validation" and "iOS device Release build" |
| `~/.konan` (`actions/cache/restore` and `actions/cache/save`) | the Linux gradle job and "iOS native validation" on `main`, when the exact key missed | every Gradle job |
| pre-commit hook environments | the hooks job on `main`, when the exact key missed | the hooks job |

The `~/.konan` key (`.github/actions/konan-cache-key`) is OS, architecture and the Kotlin version
on Linux, which links no iOS binary. On macOS `~/.konan` also holds the compiler cache of every
library an iOS binary links (`klib/cache/*-user-pl`), and a library bump needs new ones, so the
key adds the Xcode version and a hash of `gradle/libs.versions.toml`. A catalog change then saves a
new entry on `main`. With a key that ignored the catalog, a bump such as kotlinx-serialization 1.13
hit the old entry, the rebuilt caches were never saved, and every later run spent about 20 more
minutes rebuilding them.
The restore keys first drop the catalog hash and Kotlin version, then the Xcode version, so a bump
starts from the newest entry and builds only what changed. Before saving, `main` deletes the
compilers of older Kotlin versions, so that start does not carry them on. The entry grows a little
with each catalog change until the next Kotlin bump starts a fresh compiler directory.

Kotlin/Native keys each library cache by the whole set of libraries that library links against.
A module that resolves older transitive versions, for example lifecycle 2.9.6 through Compose where
`:ios:shared` has 2.11.0, makes its own copy of every Compose cache, about five copies in one build.
`alignIosLibraryVersions` in `build-logic` holds the iOS builds of every module to the versions the
shipped framework resolves, through dependency constraints that add no library. When a new split
appears, add the library to that list and to the catalog.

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
every screen run over it as over a radio. It speaks proto 3 with three small `PAR1…PAR1` files plus
one **1 MiB** benchmark file (about 8 s at its chunk pace, enough to watch the notification, Stop
and a `.partial` resume), correct CRCs, `live` JSON every **10 s** built from the bundled CoreS3
board template (`DemoLive`, so it names no sensor), a configuration on `GET_CONFIG`, where page 1 is the location page and pages 0 and 2 to 7 all
answer the page 0 snapshot (pairing, Wi-Fi, LAN, with no site or board keys), and pages 8 to 12 and any
longer body answer `ERROR` 1 `page` like a board without the upload layer (firmware `dc55ab8`), a Wi-Fi
scan list (`home`, `walkthru-field` and `CoffeeShop Guest` can be joined, anything else `failed`), a
token, an 8 KiB serial log, and a `REBOOT` that drops the link and applies pending `ble.*` changes.
It persists for the process, like NVS. Fault hooks for tests are `dropLeadingChunks(readIndex)` and
`closedDelayMs`. Extend it rather than mocking.

- **Android.** `app/src/debug` binds `DemoDevices` to `DebugDemoDevices` and is the only source set
  that depends on `:core:demo` (`debugImplementation`). `app/src/release` binds `DemoDevices.None`.
  My devices → More shows *Demo sensor* (`FA:KE:00:00:00:01`) and *Demo sensor over Wi-Fi*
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
  demo, and `release.yml` runs it on the signed release APK and its R8 mapping, which must carry
  no demo class or address. On iOS the same script reads the whole `.app` bundle. "iOS native
  validation" runs it with `--expect-present` on the Debug simulator app and compiles the shared
  Kotlin with `-Popensensor.iosDemo=false`. "iOS device Release build" runs it on the Release app.
- **No bundled readings.** `:app:checkNoCellsFeedShipped` runs in `verify`. It fails when the merged
  release assets hold a Parquet file with an `h3_index` column, so no reading for the Discover map,
  real or made up, can ship. `tools/check_no_cells_feed.py` scans the debug and release APKs, the
  Debug simulator app that CI offers for download and the iOS Release app the same way.

## Bundled places

The offline place search ships GeoNames cities15000 (CC BY 4.0) as
`ui/map/src/commonMain/composeResources/files/places/cities15000.tsv.gz`, 34,208 places in
523,936 bytes. `uv run tools/places/make_places.py` downloads the dump and writes it again,
byte for byte the same for the same download. `BundledPlacesTest` keeps it under 700,000 bytes.

The offline country of the area map ships Natural Earth 10m Admin 0 countries (public domain) as
`ui/map/src/commonMain/composeResources/files/places/countries.parquet`, 244 rows with 238 codes in
1,362,312 bytes of GZIP GeoParquet. `uv run tools/places/make_countries.py` downloads the zip from the versioned
`naciscdn.org/naturalearth/5.1.1/` path, stops when its SHA-256 or its `VERSION.txt` differ from the
pinned values, and writes it again with DuckDB spatial on PATH. `CountryIndexTest` keeps it under 1,500,000 bytes and
checks small, coastal, inland and border places. It is the one file the pre-commit
`check-added-large-files` hook (600 KB) excludes, since that test guards its size.

## Third-party notices

Settings, About, *Third-party notices* shows the same sheet on both phones (`NoticesSheet` in
`:feature:settings`). It has `NOTICE`, the list of the libraries the app ships, the licence texts
that list names, the own notices of its MIT and BSD libraries and of the libraries whose binaries
carry code under other licences, and the two font licences. Each section opens on a tap, so the
494 KB Android NDK notice and the Rust standard library notice (HTML in the AAR, shown as text) are
laid out only when read. A heading row says whether it is expanded or collapsed.

The library list comes from the [AboutLibraries](https://github.com/mikepenz/AboutLibraries)
Gradle plugin 15.3.0, applied to `:app` and `:ios:shared` and configured once in
`build-logic/src/main/kotlin/LibraryNotices.kt`. It reads the resolved runtime dependencies at build
time, offline, with the SPDX licence texts and the extra entries of `config/aboutlibraries/`
(license-list-data v3.29.0 texts, and `@protomaps/basemaps`, which npm and not Gradle supplies).
Android generates one list per variant into its resources as `R.raw.aboutlibraries`
(`prepareLibraryDefinitions<Variant>`). The iOS framework writes the iosArm64 list into its Compose
resources as `files/aboutlibraries.json`. The plugin's per target task (`exportLibraryDefinitionsIosArm64`)
finds no library on a native target, as it looks for a `<target>RuntimeClasspath` configuration, so
`:ios:shared` uses the module task filtered to `iosArm64CompileKlibraries`, the klibs the device
framework links.

Strict mode fails the list task for a library without a licence (`requireLicense`) or with a
licence outside Apache-2.0, MIT, BSD-2-Clause and BSD-3-Clause. The Android SDK License and the
ML Kit terms are allowed for the Google Play services and ML Kit groups of the code scanner only.
`checkLibraryNotices` (in `verify` for the Android debug and release lists, in `verifyIos` for the
iOS list) then fails when Apache-2.0, MIT or a BSD licence has no text in the list, when another
licence has neither text nor address, or when an MIT or BSD library has no line at its resolved
version in `files/notices/libraries/index.txt` of `:feature:settings`. The Android SDK License and the
ML Kit terms come with an address and no text, so the sheet shows their name and address. The check
does not require their text.
MapLibre Native FFI, Skiko and OkHttp need a line whatever licence the list names, because
their binaries carry code under other licences (`ALWAYS_NEEDS_NOTICE`), and every line that matches a
listed library must be at its resolved version. A line with `from=` folders names where the
library's own archive keeps its notices, the MapLibre runtime AAR and iOS klib and the DataStore
protobuf jar. The check opens the resolved archive and fails for a file in those folders that the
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
| a dependency in `libs.versions.toml` or a module's dependencies | the generated library lists of both apps; `checkLibraryNotices` in `verify` and `verifyIos` |
| `.editorconfig` ktlint rules | the pre-commit hook and CI's `pre-commit --all-files` |
| `app/src/main/keepRules/*.keep` or the release `optimization` block | the published APK; needs a host `-Popensensor.localRelease=true` build and a phone run |
| `app/lint-baseline.xml` | `lintDebug` in `verify`; new warnings fail the gate |
| action SHA pins, `.github/dependabot.yml` | every workflow run; keep the version comment in step with the SHA |
