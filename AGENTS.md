# Agent map, opensensor.space mobile (Android + iOS)

Mobile companion for `../opensensor-space-firmware`. Android and iOS apps live in this repository with
shared Kotlin modules. The Gradle project is `opensensor-space-mobile`. The Android
application ID and the iOS bundle ID are `space.opensensor.app`. All Kotlin code lives under
the `space.opensensor` package.
Confirm the checkout and GitHub repository names from Git before recording
them; do not infer them from the directory name. Start with this file, then open only the
concern you are changing in `docs/README.md`.

| Task | Open next | Code |
| --- | --- | --- |
| Current status and real-phone evidence | `docs/status.md`, then `../opensensor-space-firmware/docs/boards/*/bench-verified.md` | None |
| Cross-platform design and sync rules | `docs/cross-platform-guide.md` | `core/`, `app/`, `ios/` |
| Device families, sensor-agnostic model, public H3 discover map | `docs/devices-and-discovery.md` | `core/publicfeed/`, `ui/map/`, `feature/discover/`, `tools/discover-fixture/` |
| iOS app, shared Kotlin, simulator and iPhone builds | `docs/ios.md`, `ios/AGENTS.md` | `core/`, `ios/` |
| App layers and dependencies | `docs/architecture.md`, `core/AGENTS.md` | `core/`, `app/` |
| BLE, LAN, sync, pairing, background work | `docs/transports.md`, `docs/sync-engine.md`, `docs/background-sync.md`, `app/src/main/java/space/opensensor/data/AGENTS.md` | `data/` |
| Room, history, Parquet | `docs/data-model.md`, `docs/history-pipeline.md`, `docs/parquet.md` | `data/history/`, `core/database/`, `core/` |
| Shared screens and controllers | `docs/screens.md`, `feature/AGENTS.md` | `feature/` |
| Design system, strings, permissions, map | `docs/screens.md`, `ui/AGENTS.md` | `ui/` |
| Android screen hosts (Routes, ViewModels) | `docs/screens.md`, `app/src/main/java/space/opensensor/ui/AGENTS.md` | `app/src/main/java/space/opensensor/ui/` |
| Build, hooks and release | `docs/build-and-release.md`, `build-logic/AGENTS.md`, `tools/AGENTS.md` | `build-logic/`, `tools/`, `.github/` |
| Store forms, permission timing, privacy manifest | `docs/store-compliance.md` | `ui/permissions/`, `ios/App/` |

## Boundaries

- The wire and telemetry contracts belong to `../opensensor-space-firmware/docs/shared/`. Resolve
  ambiguity there before changing this app's mirror. `ble-sync-protocol.md` owns
  the wire contract. Mobile requires `proto >= 3`. Preserve frame layouts,
  opcodes, UUIDs, JSON keys and Hive archive paths across both repositories.
- The phone archive is local and works without internet. BLE is always available;
  LAN connects only to devices found through `_ossync._tcp` mDNS, using a token
  obtained over bonded BLE. The only other network use is anonymous, read-only
  GETs of the public discover feed and basemap, and of a file's board template from
  its footer href on the firmware template host when nothing on the phone resolves it
  (`TemplateHrefs`, accepted only when its SHA-256 is the footer desc). One Settings
  switch turns all of them off (`docs/devices-and-discovery.md`). The phone uploads nothing itself.
  The board uploads to the owner's own object storage (firmware pages 8 to 12), set and changed
  only from the Cloud upload card of that device's settings (`:feature:device`). It is off by
  default, turned on per device only after a confirmation that states CC BY 4.0, and
  `:core:thing` keeps the publishing gate (`PublishGate`, `UploadConsent`). Write keys (`up.s3.key_id`,
  `up.s3.secret`, `up.sc.key`, `up.az.sas`) pass through the phone only on their way to the board.
  They are typed by the owner, held in memory, sent only over bonded Bluetooth in pairing mode
  random or fixed, and never stored, logged or read back. No analytics or accounts. Location permission is foreground and approximate only, asked from "Near me" on
  Discover or on the area map of setup and Device settings. The coarse fix becomes
  a resolution 8 cell in the platform adapter. It moves the map, and when no cell is chosen yet it
  becomes the drafted cell. The app sends only the drafted cell on explicit Save. Never persist,
  log or send the original fix.
  Device resolution is fixed at 8, with no resolution menu.
  Public data carries H3 cells, never coordinates. See `docs/device-location.md`.
- A downloaded file becomes synced only after size, CRC-32 and `PAR1` head/tail
  checks pass. Missing measurements stay null. Never ask firmware to delete,
  rename or rewrite archive files.
- Keep PIN, Wi-Fi PSK and LAN token out of logs, frames, screenshots and docs.
  LAN tokens remain encrypted at rest. Device-changing actions are explicit UI
  actions, with three automatic exceptions run silently once per connection on
  both phones by shared `:core:sync` policy. `SET_TIME` from `SmartSyncPolicy`,
  `GET_TOKEN` when no token is stored (`LanTokenPolicy`), and `lan.on=1` when
  the sensor reports it off below the Developer level (`LanAutoEnable`). None of
  them browses mDNS or asks for a permission. Reboot, token rotation, forgetting
  bonds and pairing mode `none` require confirmation. Debug raw commands cannot invoke `REBOOT` or `SET_CONFIG`.
- The once-per-link claim and the `SmartSyncPolicy` clock rule are in `core/AGENTS.md`.
- `:core:*` stays reusable without Android or Hilt. Room lives only in `:core:database`,
  one Room KMP schema on the bundled SQLite driver for both phones, and it targets Android and iOS
  (`opensensor.kmp.android-library`). Every other `:core` module
  (`model`, `protocol`, `parquet`, `history`, `publicfeed`, `units`, `archive`,
  `storage`, `storage:testkit`, `net`, `net:testkit`, `sync`, `settings`, `stac`, `templates`, `thing`, `thing:testkit`, `demo`) compiles for JVM and iOS from `commonMain`.
  `:core:demo` is the debug demo sensor. Only Android's debug source set and the iOS Debug source
  set link it. `:app:checkNoDemoShipped` and `tools/check_no_demo.py` keep it out of release builds.
  Platform adapters stay in `jvmMain` and `iosMain` (streams, positional file reads, zlib,
  H3). Every `:feature:*` module and `:ui:designsystem`, `:ui:map`, `:ui:permissions` and `:ui:strings`
  are Compose for Android and iOS (`opensensor.kmp.compose-feature`). A sensor family (`:family:air`) holds its own science and plugs in through
  `DerivedMetricProvider`. No `:core` source names PM, WHO, EPA, Plantower or the moods, and
  `CoreStaysAirFreeTest` fails the gate if one does.
  `:ios:shared` is iOS only. Common code cannot import `java.*`; platform
  source sets may depend on common code, never the reverse.
  Transport and storage work stays out of composables. Sensor semantics come
  from the metric registry, never fabricated defaults.
- `:core:sync` owns one `LinkSession` per physical connection, the shared `SyncEngine`,
  `ArchiveCollector` and per-device `CollectionController`. Android `DeviceFacade` routes
  collection and UI through that controller. `DeviceLinkOwner` owns connections, manual
  commands and idle reconnect.
  iOS adopts the link and engine through `IosLink` and `SensorSync`, and Core Bluetooth runs
  on the `BlePhysicalLink` serial queue. `SensorCollections` holds one shared controller per
  device over `IosLinkProvider`, and every native sync entry point runs through it
  ([#81](https://github.com/walkthru-earth/opensensor-space-mobile/issues/81)).
- Platform entry points own their UI and OS services. Android Compose and Android
  framework APIs stay in `app/`; iOS app code and Apple frameworks stay in `ios/`.
  The current iOS screen uses Compose Multiplatform; native Swift files are adapters.
  Apply SwiftUI guidance only to native SwiftUI code. Keep KMP APIs consumed from
  Swift narrow and documented, and use the existing direct Xcode framework setup.
- Keep host/JVM tests, iOS simulator builds, Android phone runs, and iPhone runs
  distinct. A host or simulator result does not establish real-device radio behavior.
  Record app observations in `docs/status.md` and firmware/board observations in
  the relevant `bench-verified.md`; do not present a host fixture as hardware qualification.

## AI investigation and delegation

- For broad investigations or changes spanning independent concerns, use multiple
  subagents when available. Give each a bounded question or file set; ask for source
  links and concrete findings. Avoid overlapping edits. The lead agent reconciles
  findings against this repository, firmware-owned contracts, and dated evidence,
  then owns the integrated changes. Small, single-concern tasks do not need delegation.
- For evolving Kotlin, Apple, or toolchain behavior, check current primary sources
  and this repo's pinned versions. Do not copy version assumptions from a third-party
  skill into this project without checking its deployment target and build.
- The linked [SwiftUI Agent Skill](https://github.com/twostraws/swiftui-agent-skill)
  is a reference for SwiftUI reviews (state ownership, navigation, accessibility,
  performance, and API availability), not an installed dependency. Do not apply its
  SwiftUI rules to the current Compose iOS screen. See `ios/AGENTS.md` for local
  platform boundaries and review guidance.

## Gate

Use a JDK 25 (`gradle/gradle-daemon-jvm.properties` pins it, and
[`CONTRIBUTING.md`](CONTRIBUTING.md) sets one up with Homebrew), and run `./gradlew --no-daemon verify` before a commit
(lint, debug APK, `:app` unit tests, every shared module's host tests and `commonMain`
metadata compile, the `:tools` JVM compile; on a Mac also `verifyIos`, the iOS simulator tests, iOS source set
metadata compiles and framework link). Each convention
plugin adds its module to the gates, so a new module needs no list edit.
The app has no instrumented tests. The installed pre-commit hook checks hygiene,
secrets and ktlint; the pre-push hook runs `verify`. For setup and CI details see
`docs/build-and-release.md`. Phone behavior requires a phone run and dated evidence.

CI (`.github/workflows/verify.yml`) runs the same gates. On a pull request a newer push cancels
the older run, which then shows as cancelled. On `main` every run finishes. The "iOS native
validation" job has a 60 minute timeout. A run cancelled by a newer push is not a code failure.
A timed out job is often a slow macOS runner, but a hung test also times out, so read its log
before calling it either. `retry-ios-runner.yml` reruns an iOS job that never got a runner (cancelled
with no steps), up to attempt 3. It never reruns a job that ran a step. Two iOS checks run nightly and
by hand only, the unsigned device Release build (`ios-device-release.yml`, also required by a `v*`
tag release) and the Swift tests on a simulator (`ios-swift-tests.yml`). Pull requests and `main`
compile the Swift tests and run the same checks on the Mac host.
A change that only touches `docs/**` or Markdown starts no CI run and, after the first push of its branch,
no pre-push `verify`. `docs/privacy-policy.md` and files under `composeResources/` do start both (`paths` in
`verify.yml`). Rerun the job, or run `./gradlew --no-daemon verify` and
`verifyIos` locally before calling a change broken.
