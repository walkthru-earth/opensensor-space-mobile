# Agent map, opensensor.space mobile (Android + iOS)

Mobile companion for `../opensensor-space-firmware`, two apps over shared Kotlin modules. The Android
application ID and the iOS bundle ID are `space.opensensor.app`, and all Kotlin lives under the
`space.opensensor` package. Read the checkout and repository names from Git, never from a directory
name. Start here, then open only the concern you are changing. `docs/README.md` lists every document.

| Task | Open next | Code |
| --- | --- | --- |
| Current status and real-phone evidence | `docs/status.md`, then `../opensensor-space-firmware/docs/boards/*/bench-verified.md` | None |
| Cross-platform design and sync rules | `docs/cross-platform-guide.md` | `core/`, `ui/`, `feature/`, `app/`, `ios/` |
| Device families, sensor-agnostic model, public H3 discover map | `docs/devices-and-discovery.md` | `core/publicfeed/`, `ui/map/`, `feature/discover/`, `tools/discover-fixture/` |
| A new board or sensor with no app change | `docs/your-first-board.md` | `core/model/`, `core/protocol/`, `core/sync/`, `feature/device/` |
| Sensor identity, location and site | `docs/device-identity.md`, `docs/device-location.md` | `feature/device/`, `ui/map/`, `data/DeviceLinkOwner.kt` |
| iOS app, simulator and iPhone builds | `docs/ios.md`, `ios/AGENTS.md` | `ios/`, `core/` |
| Web app, its page, checks and production files | `docs/web.md` | `web/` |
| Modules, layers and dependencies | `docs/architecture.md`, `core/AGENTS.md` | `core/`, `family/`, `app/` |
| BLE, LAN, sync, pairing, background work | `docs/transports.md`, `docs/sync-engine.md`, `docs/background-sync.md`, `app/src/main/java/space/opensensor/data/AGENTS.md` | `core/sync/`, `data/`, `ios/` |
| Files over the USB serial console | `docs/transports.md` | `core/usb/` |
| Files a person chooses, zip or single | `docs/sync-engine.md` | `core/imports/` |
| Room, history, Parquet | `docs/data-model.md`, `docs/history-pipeline.md`, `docs/parquet.md` | `core/database/`, `core/history/`, `core/parquet/`, `data/history/` |
| Air quality science and row checks | `docs/air-quality-checks.md` | `family/air/` |
| Shared screens and controllers | `docs/screens.md`, `feature/AGENTS.md` | `feature/` |
| Design system, strings, permissions, map | `docs/screens.md`, `ui/AGENTS.md` | `ui/` |
| Android screen hosts (Routes, ViewModels) | `docs/screens.md`, `app/src/main/java/space/opensensor/ui/AGENTS.md` | `app/src/main/java/space/opensensor/ui/` |
| Build, hooks and release | `docs/build-and-release.md`, `build-logic/AGENTS.md`, `tools/AGENTS.md` | `build-logic/`, `tools/`, `.github/` |
| Store forms, permission timing, privacy manifest | `docs/store-compliance.md` | `ui/permissions/`, `ios/App/` |

`data/` is `app/src/main/java/space/opensensor/data/`.

## Boundaries

### Contract and archive

- The wire and telemetry contracts belong to `../opensensor-space-firmware/docs/shared/`, the wire to
  its `ble-sync-protocol.md`. Resolve ambiguity there before changing this app's mirror. Mobile requires
  `proto >= 3`. Preserve frame layouts, opcodes, UUIDs, JSON keys and Hive archive paths across both
  repositories.
- A downloaded file becomes synced only after size, CRC-32 and `PAR1` head and tail checks pass.
  Missing measurements stay null. Never ask firmware to delete, rename or rewrite archive files.

### Network, uploads and location

- The phone archive is local and works without internet. BLE is always available. LAN connects only to
  devices found through `_ossync._tcp` mDNS, using a token obtained over bonded BLE.
- The only other network use is anonymous, read-only GETs of the public discover feed and basemap, and
  of a file's board template from its footer href on the firmware template host when nothing on the phone
  resolves it (`TemplateHrefs`, accepted only when its SHA-256 is the footer desc). One Settings switch
  turns all of them off (`docs/devices-and-discovery.md`). No analytics or accounts.
  The same switch turns off the two requests to the desk of Walkthru.Earth, which gives a Fixed sensor its place. The first asks
  only whether it is open. The second goes when the person comes back from its page, also without a yes, and holds the Thing UUID and the receipt. `OFFERS_HOSTED_PLACE` takes both
  out of the app, and `PolicyHostsTest` ties it to the privacy policy. `OFFERS_TRIPS` is off and keeps a third one out, which asks the desk for tests
  from when on trips of a moving sensor count. The policy does not name it yet, so the owner turns it on with its sentences.
- The phone uploads nothing itself. The board uploads (firmware pages 8 to 12), to the owner's own object
  storage or to a place that Walkthru.Earth runs at source.coop, which hosts the files, for an owner who has none. What is there is
  public under CC BY 4.0. The target is set and changed only from the Cloud upload card of that device's
  settings (`:feature:device`). It is off by default and turned on per device only after a confirmation that
  states CC BY 4.0, and for a hosted place also that it is public, that source.coop hosts it and that Walkthru.Earth runs it. The app sends
  nothing that starts an upload or a test at a hosted place before the owner said yes to that place. Every save there turns
  upload off, and turning on, a test and a retry go only through `DeviceUploadController.begin`, which reads the target again
  and sends nothing when that fails. Another phone, or a command line, can still move the target between that read and the
  request, and the board cannot refuse it (`docs/devices-and-discovery.md`). A hosted place is for sensors whose page 9 has `public_endpoint`, set to
  Fixed, or to Moving with a GNSS receiver. A moving sensor there needs one more yes, to the notice about its trips with its tick
  (`DeviceConfigDialog.PublishTrips`), on the tap on Moving and on every turn on and retry. One rule holds for both (`TripRule`). The target
  is read at that tap and again after the yes, and a target that cannot be read sends nothing. A yes on the page of the desk for trips counts as that one too, for exactly its target (`TripsController`). The notice promises no hiding of a home area. `:core:thing` keeps
  the gate for any publishing by the phone (`PublishGate`, `UploadConsent`), which clears nothing without the
  owner's consent for that Thing.
- Write keys (`up.s3.key_id`, `up.s3.secret`, `up.sc.key`, `up.az.sas`) pass through the phone only on
  their way to the board. They are typed by the owner, held in memory, sent only over bonded Bluetooth
  in pairing mode random or fixed, and never stored, logged or read back.
  The two hosted stores, the public network and the one for tests, follow from one choice at the Developer level, and a sensor ID is never in both (`StoreChoice`).
  For a hosted place the key ID is the Thing UUID, which the app fills in, and the owner types the secret only, or the desk
  gives it to the app after the yes on its page. That yes is the consent for exactly the target set with it.
  The receipt of that try is kept in the encrypted store of the phone alone, until the person removes the sensor from the app or the board has a new UUID. Neither goes into a log,
  a message, an exception, a saved state, the clipboard or a backup.
- Location permission is foreground and approximate only, asked from "Near me" on Discover or "Use phone
  location" on the area map of setup and Device settings. The coarse fix becomes a resolution 8 cell in
  the platform adapter. It moves the map, and when no cell is chosen yet it becomes the drafted cell.
  The app sends only the drafted cell on explicit Save. Never persist, log or send the original fix.
  Device resolution is fixed at 8, with no resolution menu. Public data carries H3 cells, never
  coordinates. See `docs/device-location.md`.

### Secrets and device changes

- Keep PIN, Wi-Fi PSK and LAN token out of logs, frames, screenshots and docs. LAN tokens remain
  encrypted at rest.
- Device-changing actions are explicit UI actions, with three automatic exceptions run silently once per
  connection on both phones by shared `:core:sync` policy. They are `SET_TIME` from `SmartSyncPolicy`,
  `GET_TOKEN` when no token is stored (`LanTokenPolicy`), and `lan.on=1` when the sensor reports it off
  below the Developer level (`LanAutoEnable`). None of them browses mDNS or asks for a permission.
  `core/AGENTS.md` has the once-per-link claim and the clock rule. One more request can follow an action of the owner. When
  upload was turned on and the target read back is not the one agreed to, the app turns it off again (`up.on=0`), for up to
  5 minutes also on the next link. It does the same when the target cannot be read back, but only at a hosted place or one it
  cannot recognise. The owner's own storage then stays on and the card says that it is not confirmed.
- Reboot, token rotation, forgetting bonds and pairing mode `none` require confirmation. Debug raw
  commands cannot invoke `REBOOT`, `SET_CONFIG` or `SET_TIME`.

### Modules

- `:core:*` stays reusable without Android or Hilt. Room lives only in `:core:database`, one Room KMP
  schema that targets Android, iOS and the browser. The phones use the bundled SQLite driver. Every
  other `:core` module, the testkits included, and `:family:air` compile for the JVM, iOS and the browser (Kotlin/Wasm) from
  `commonMain`. `core/AGENTS.md` lists them.
  `:core:demo` is the debug demo sensor. Only Android's debug and test source sets and the iOS Debug source
  set link it. `:app:checkNoDemoShipped` and `tools/check_no_demo.py` keep it out of release builds.
  Platform adapters stay in `jvmMain`, `iosMain` and `wasmJsMain` (streams, positional file reads, zlib,
  H3, `fetch`). Every `:feature:*` module and `:ui:designsystem`, `:ui:map`, `:ui:permissions` and `:ui:strings`
  are Compose for Android and iOS (`opensensor.kmp.compose-feature`). The four `:ui` modules, `:feature:discover`,
  `:feature:files`, `:feature:history`, `:feature:settings` and `:feature:shell` also target the browser (`opensensor.kmp.compose-web`). A sensor family (`:family:air`) holds its own science and plugs in through
  `SensorFamily`, listed once for both apps in `:family:registry` (`AppFamilies`). No `:core` source names PM, WHO, EPA, Plantower or the moods, and
  `CoreStaysAirFreeTest` fails the gate if one does.
  `:ios:shared` is iOS only, `:web` browser only. Common code cannot import `java.*`. Platform
  source sets may depend on common code, never the reverse.
  Transport and storage work stays out of composables. Sensor semantics come
  from the board template and the metrics built from it (`Metrics.of`), never fabricated defaults.
- `:core:sync` owns one `LinkSession` per physical connection, the shared `SyncEngine`,
  `ArchiveCollector` and one `CollectionController` per device. Every sync entry point on both phones runs
  through that controller, Android through `DeviceFacade` and iOS through `SensorCollections`.
- Platform entry points own their UI hosts and OS services. Android services and Hilt stay in `app/`, Swift
  and Apple services in `ios/`. A shared module reaches the OS only through small `expect` and `actual`
  seams in its `androidMain`, `iosMain` and, with a browser target, `wasmJsMain`. The iOS screens are Compose Multiplatform and the Swift
  files are adapters. Keep the Kotlin API that Swift uses narrow and documented, and keep the direct
  Xcode framework setup.
- Keep host/JVM tests, iOS simulator builds, Android phone runs and iPhone runs distinct. A host or
  simulator result does not establish real-device radio behavior. Record app observations in
  `docs/status.md` and firmware or board observations in the relevant `bench-verified.md`. Do not present
  a host fixture as hardware qualification.

## AI investigation and delegation

- For broad investigations or changes spanning independent concerns, use multiple subagents when
  available. Give each a bounded question or file set, and ask for source links and concrete findings.
  Avoid overlapping edits. The lead agent reconciles findings against this repository, firmware-owned
  contracts and dated evidence, then owns the integrated changes. Small, single-concern tasks do not
  need delegation.
- For evolving Kotlin, Apple or toolchain behavior, check current primary sources and this repo's pinned
  versions. Do not copy version assumptions from a third-party skill without checking its deployment
  target and build. SwiftUI guidance applies only to native SwiftUI code, see `ios/AGENTS.md`.

## Gate

Use a JDK 25 (`gradle/gradle-daemon-jvm.properties` pins it, and [`CONTRIBUTING.md`](CONTRIBUTING.md)
sets one up) and run `./gradlew --no-daemon verify` before a commit. It runs lint, the debug APK, the
`:app` unit tests, every shared module's host tests and `commonMain` metadata compile, the `:tools` and
`build-logic` tests, the library notices check, and the checks that a release ships no demo sensor and no
public readings. On a Mac with Xcode it also runs `verifyIos`, the iOS simulator tests, iOS metadata
compiles and framework link. A new module joins through its convention plugin and needs no list edit.

`./gradlew --no-daemon verifyWeb` runs the shared tests in headless Chrome and checks the production files of `:web`. `verify` leaves it out, so run
it too when a change touches `:core`, `:family:air` or a UI module with a browser target. It needs Google Chrome, or its path in `CHROME_BIN`.

The app has no instrumented tests. The pre-commit hook checks hygiene, secrets and ktlint, and the
pre-push hook runs `verify`. Phone behavior requires a phone run and dated evidence.

CI (`.github/workflows/verify.yml`) runs the same gates, with `verifyIos` and the Swift host checks in the
"iOS native validation" job and `verifyWeb` in the "./gradlew verifyWeb" job. A change that only touches `docs/**` or Markdown starts no run
and no pre-push `verify`. The three privacy policies in `docs/` and files under `composeResources/` start both (`paths` in
`verify.yml`). The device
Release build (`ios-device-release.yml`, which a `v*` tag release also requires) and the Swift simulator
tests (`ios-swift-tests.yml`) run nightly and by hand, never on a pull request.

- On a pull request a newer push cancels the older run. That is not a code failure. On `main` every run
  finishes.
- "iOS native validation" stops after 60 minutes. That is often a slow macOS runner, but a hung test also
  times out, so read its log before calling it either.
- `retry-ios-runner.yml` reruns an iOS job that never got a runner, up to attempt 3. It never reruns a
  job that ran a step. Rerun that one by hand, or run `verify` and `verifyIos` locally, before calling a
  change broken.

Setup and CI details are in `docs/build-and-release.md`.
