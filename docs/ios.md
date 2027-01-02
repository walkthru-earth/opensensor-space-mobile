# iOS app

**Scope:** what the iOS app runs, where each part lives, and how to build and check it.
**Code:** `core/*/src/commonMain`, `ui/`, `feature/`, `ios/shared`, `ios/App`, `ios/OpenSensor.xcodeproj`.
**Related:** [cross-platform-guide.md](cross-platform-guide.md), [architecture.md](architecture.md),
[transports.md](transports.md), [sync-engine.md](sync-engine.md), [background-sync.md](background-sync.md),
[build-and-release.md](build-and-release.md), [status.md](status.md), [`../ios/AGENTS.md`](../ios/AGENTS.md).

## Shape

Every `:core` module compiles for the JVM, `iosArm64` and `iosSimulatorArm64` from `commonMain`, with
platform adapters in `jvmMain` and `iosMain`. `:core:database` is the exception, it targets Android
instead of the JVM because Room ships an Android artifact of its own. On iOS, `core:parquet` reads with positional `pread`
and inflates GZIP with the system zlib, and H3 is the vendored C library through cinterop.

The UI is Compose Multiplatform. `ios/shared` (iOS only) holds `AppRoot.kt`, the bridges and `SensorSync`, and builds the static `OpenSensorShared` framework that Xcode links directly. The
screens are the same shared `feature/*` modules Android draws, in the shared `AppShell`, which
starts on My devices when the phone has a sensor and else on Discover. Swift in `ios/App` keeps Core Bluetooth, Network
framework sockets and Bonjour, the Keychain, background tasks and the sticker scanner. The share sheet, the
document picker and location are Kotlin `iosMain` actuals of the shared modules.

## Bluetooth

`BluetoothCompanion` keeps UI state on the main actor. `BlePhysicalLink` runs Core Bluetooth on one
serial queue, so discovery, GATT operations, notifications and write completions keep their order.
The central manager is created at launch whenever Bluetooth access is already allowed, which
shows no prompt. Without access it is created on the first tap that needs Bluetooth, and that is
when iOS asks. Core Bluetooth owns pairing prompts. A refused bond ends the connection without a retry
and asks the user to pair again from iOS Settings. A known sensor connects through its saved
identifier even when it is not advertising.

## Wi-Fi

`LanDiscovery` browses `_ossync._tcp` in `local.` with `NWBrowser`. Scan on My devices starts a
bounded browse with the Bluetooth search, and the real browse is what shows the Local Network
prompt. A denial is reported only for `kDNSServiceErr_PolicyDenied`
([TN3179](https://developer.apple.com/documentation/technotes/tn3179-understanding-local-network-privacy)),
and the browse keeps going so allowing access resumes it.

The token is fetched quietly once per bonded Bluetooth connection when none is stored. `GET_TOKEN`
goes over the encrypted BLE characteristics, and the token is stored only in the Keychain, with
`AfterFirstUnlockThisDeviceOnly`. It passes through the shared codec in memory and never reaches
the UI or a log. `SyncWire.decode` zeroes its Kotlin copy of the frame, and `SyncReply.consumeToken`
hands the token out once and zeroes the Kotlin bytes, as the handshake does. Save Wi-Fi access is a Developer level action. The `OSS1` HELLO must
match the enrolled thing and full hardware ID, so discovery alone cannot enroll a replacement.
`SyncWire.helloCheck` gives the shared `LanHandshake` verdict, the same check Android runs, and
the connect and HELLO bounds (5 s and 8 s), keepalive, idle bound and frame cap come from `SyncWire` too.
A LAN `AUTH_FAILED` drops the saved token. Each `LanSession` is an actor on its own serial queue,
keeps one receive of up to 64 KiB outstanding, splits `len` u16 frames and forbids cellular
interfaces. Frames cross into Kotlin as `NSData` (`SyncWireData.kt`). Once the shared link
exists, Swift reads only a reply's type byte (`SyncWire.frameKind`). `LanFrameBuffer` lends each
body in place, so a file frame is copied once, into Kotlin, and decoded once, by `LinkSession`. Swift itself decodes only STATUS and LIVE pushes.

## Sync and archive

File sync runs the shared engine from `:core:sync`. Each connection holds one `IosLink` over
`LinkSession`, and each sync, command or request takes a lease of it. `SensorCollections` holds one
`CollectionController` per device over `IosLinkProvider`. Sync, one-file sync, Collect all steps
and Auto-sync steps all call `runs.collect`, and a retry with no open link asks Swift to dial
again. `SensorSync` reports progress at most four times a second and finishes with one result.

The archive is `Application Support/SensorArchive/<thing>/<Hive path>`, with partials under
`archive-partial/<thing>/`, through `IosArchiveStore` in `:core:archive`. The index and pruned marks
live in the shared Room database `Application Support/database/opensensor.db` (`IosArchiveDatabase` in
`:core:database`), which uses the same protection class and is excluded from backup. A final name
appears only after size, CRC-32 and `PAR1` pass, and its record also holds SHA-256. On its first open
the database imports the `.verified.json` receipts and `pruned.v1` marks an older build left. Only a
receipt whose file passes size, CRC-32 and `PAR1` becomes a record, and a receipt that fails or
throws is skipped. The rows are checkpointed into the file before the `receipts-imported` marker is
written. The next launch deletes the old files without touching Room, then writes `receipts-settled`,
after which the import does nothing. The root uses
`completeUntilFirstUserAuthentication`, so collection keeps writing after the phone locks, and is excluded from backup. `IosArchive` runs the shared `HistoryDeriver`
of `:core:history`, the one Android runs, keeps the tiers in Room and repairs the index at launch.
`SensorArchive.swift` holds only the thing ID check Swift applies before saving a credential.

Sync messages use `:ui:strings`. Link and Wi-Fi access events outside a run reach `CompanionState`
as a typed `CompanionNotice`, so iOS shows Android's words in English and Arabic.

## Off screen

| Work | How it continues |
| --- | --- |
| A run the user started | A UIKit background task. When iOS ends it, the run stops as interrupted, keeps its bytes, and starts again over the same transport when the app is back |
| Collect all | One `BGContinuedProcessingTask` per pass on iOS 26 and later, with system progress and Cancel. Older iOS ends the pass when the app leaves |
| Auto-sync | `BGProcessingTask` and a pending Bluetooth connect, see [background-sync.md](background-sync.md#ios-auto-sync) |
| Idle links | Discovery and idle links close when the app leaves. An open page reconnects on return |

A force quit stops everything. Downloaded bytes and index records stay for the next sync.

## Screens over iOS services

- **My devices.** `DevicesBridge` feeds the shared list from `CompanionState`, known records in
  the Room `known_device` and `thing_epoch` tables Android uses (never a credential), the Keychain
  credential list (ids only) and the Room index. The saved records are read once at start off the
  main thread (#351). INFO that arrives before that read answered waits for it, up to 2 seconds
  (`DevicesBridge.afterRecordsRead`, called from `BluetoothCompanion`), and goes on only on the same
  connection. The events after INFO on that connection, STATUS and the end of discovery among them,
  wait with it and run in their order once INFO was handled, and nothing settles meanwhile. So a
  Collect all or Auto-sync step at launch or Bluetooth restore never sees a ready link with no
  identity. A read slower than that leaves the open refused with Verification failed, and it opens
  on the next try. Saves only add or refresh rows, and only Forget removes one (#394). A save never
  replaces a hardware id the read did not return, so after a failed read a changed id is not saved
  and the next start checks it. Forget takes the Things to clear from the store, not only from the
  list read at start (#407).
- **Today.** `CompanionTodaySource` reads INFO, STATUS and LIVE for the open link. Forget, in
  the Today menu after confirmation, drops the Discover cells, then the record, the Keychain
  access and Auto-sync (`DevicesBridge.forgetLater`). It runs in a scope that outlives Today, and a
  failed removal keeps the record so Forget can run again. It says the bond is removed in iOS Settings. Today so far
  reads the hourly tier. Sync and Finalize use a ready LAN session first, then Bluetooth. Both can be
  open at once, so Today and Files show the running sync, else the one that ended last, chosen by one
  function (`runFor`). The end of a Bluetooth sync stays after its link closed, until a new Bluetooth sync, another
  sensor on Bluetooth or Forget. The
  engine sets the device clock automatically from phone UTC.
- **Device settings.** `IosDeviceConfigSource` borrows a short LAN or Bluetooth link per request.
  On the Developer Sync over Wi-Fi card, Get Wi-Fi token and Replace token reuse Save Wi-Fi
  access, so the token is stored only in the Keychain and never reaches the UI. Below Developer the token is fetched quietly once per
  Bluetooth connection, as on Android.
  `GET_TOKEN` and rotation need a live bonded Bluetooth link.
- **Files.** Share one, share all, share zip and save zip stage copies under
  `tmp/opensensor-export/<run>` and open `UIActivityViewController` or the document picker. Only
  verified files are exported and the run is removed when the sheet closes. Runs coexist, and a
  run the screen could not remove ages out after one hour (`ExportRuns`). Share daily files zips
  `Library/Caches/derived/v1` under the names Android uses (#301). `IosArchive.dailyFiles` first
  builds every day whose sources changed or that no pass derived yet, and each current day the quota
  or iOS evicted, and drops a day with no source left (`HistoryDeriver.ensureDailyFiles`), then
  lists them with `directoryEntries`. The derived quota is paused
  (`DerivedQuota.holding`) from that pass until the zip is staged.
- **Debug.** Borrows a short link for raw commands, `LOG_TAIL`, `GET_CONFIG` and `STATUS`, with the
  shared denylist and redaction.
- **Sticker scan.** VisionKit `DataScannerViewController` (`StickerScanner.swift`), shown only where
  `isSupported`. The camera is asked on the Scan tap, and only the decoded string reaches Kotlin.
- **Demo sensor.** A Debug build shows a bug icon on My devices that opens the shared `DemoSensor`
  of `:core:demo` (#310). `IosDemo` reads it into `CompanionState`
  like a Bluetooth sensor and serves an `IosLink` over it, `mainViewController` routes its fixed
  peripheral id to it and every other id to Swift, and `SensorSync.collections` lends its link to
  the shared collections. Today, Files, Device settings, Debug and Sync run the same Kotlin as for a
  real sensor. Swift has no demo code. Only the Xcode `Debug` configuration compiles `src/iosDemo`.
  Release, or any other configuration, compiles `src/iosNoDemo`, so it neither links nor offers the
  demo ([build and release](build-and-release.md)). Once opened it is a
  known sensor, so Collect all and Auto-sync include it, but they sync it only while it is open,
  as the demo never dials.

## Build and run

Use an Apple Silicon Mac with Xcode. On Linux see [Install on your iPhone from Linux](#install-on-your-iphone-from-linux) and [Build on Linux](#build-on-linux). CI builds with Xcode 27.2. The app needs iOS or iPadOS 18.5 or later.

```sh
./gradlew --no-daemon verify            # includes verifyIos on a Mac with Xcode
xcodebuild -project ios/OpenSensor.xcodeproj -scheme OpenSensor \
  -configuration Debug -destination 'generic/platform=iOS Simulator' \
  -derivedDataPath ios/build/DerivedDataSim build
sh ios/tests/verify-native.sh
```

`verifyIos` runs every shared module's iOS simulator tests, including `ios/shared`, and links the
framework. Skip it with `-Popensensor.skipIos=true`. The Xcode build compiles Swift 6 with complete
concurrency checking. `verify-native.sh` runs the Swift checks for LAN claims,
framing, keepalive, policy, cancellation, bond failures and the GATT queue on the Mac host, and the hostless
`OpenSensorTests` target runs them on a simulator. CI details are in
[build-and-release.md](build-and-release.md#github-actions-ios-validation).

To run on an iPhone, open `ios/OpenSensor.xcodeproj`, pick your team in Signing and Capabilities and
choose the phone. Team and provisioning stay local and are never committed. Keep
`CADisableMinimumFrameDurationOnPhone = true` in `Info.plist`, Compose needs it on high refresh
iPhones.

### Install on your iPhone from Linux

**Tried once.** On 2026-12-31 GitHub's build installed and opened on an iPhone 16 Pro with iOS 27.3, and so did a
[build made on Linux](#build-on-linux) ([status](status.md), note 21). No sensor was connected. GitHub's Mac builds the app, and [xtool](https://github.com/xtool-org/xtool) signs it with your own
Apple account and installs it. This needs no Xcode. To build your own changes on Linux, see [Build on Linux](#build-on-linux).

Without Xcode, Linux still checks the iOS Kotlin of the modules that do not build on `:core:publicfeed`, for example with
`./gradlew :core:sync:compileKotlinIosArm64`. No gate runs that on Linux.

1. Sign in to the [GitHub CLI](https://cli.github.com) with `gh auth login`, since GitHub gives the file only to signed-in people. Then
   take the unsigned IPA of the newest nightly run on `main` that has one. GitHub keeps it for 14 days, and it is a Release build, so it
   has no demo sensor. The first command prints the run id, or nothing when no run on `main` has the file.

   ```sh
   gh api 'repos/{owner}/{repo}/actions/artifacts?name=opensensor-space-ios-unsigned-ipa&per_page=100' \
     --jq '[.artifacts[] | select(.workflow_run.head_branch == "main" and (.expired | not))][0].workflow_run.id // empty'
   gh run download <run id> --name opensensor-space-ios-unsigned-ipa --dir ios/build/ipa
   ```

   With write access to the repository you can build your own branch with `gh workflow run ios-device-release.yml --ref <branch>` and use
   the id of that run.

2. Install `usbmuxd`, `zip` and `unzip` from your distribution. Download the
   [xtool AppImage](https://github.com/xtool-org/xtool/releases/latest) for your computer, rename it to `xtool`, make it executable
   with `chmod +x xtool` and move it to a folder on your `PATH`.
3. Connect the iPhone with a cable, unlock it and tap Trust. Then sign in once and install.

   ```sh
   xtool auth
   xtool install ios/build/ipa/OpenSensor-unsigned.ipa
   ```

Use `xtool auth`, not `xtool setup`. The setup also asks for Xcode, which `install` does not need. We installed with
xtool 2.0.0-beta.6. For 1.27.0, the current release, the steps come from its source.

- **Sign-in.** An API key needs a paid Apple Developer membership. The password login works with any Apple account, but it uses private
  Apple interfaces and a third-party service for device data, so xtool advises a second Apple account. Neither belongs in this
  repository or in CI.
- **Certificates.** Look at `xtool ds certificates list` before you install. With a free account that already has a certificate from
  Xcode, xtool goes on only after it revoked that certificate. It asks first, and a no ends the install, but by then it has
  registered the phone in the account. So if you also build on a Mac, use a second Apple account here. When we said yes, the app
  from Xcode still opened that day, but the app ID that Xcode had registered was gone from the account. The next install
  used xtool's certificate again and asked nothing. With a paid account xtool makes a new certificate without asking.
- **Another app to iOS.** xtool puts `XTL-` and an id of your account before the bundle ID. So this app stands beside one
  installed from Xcode and shares no readings with it. Collect all may stop when this app leaves the screen, because iOS 26 wants
  the [task name](https://developer.apple.com/documentation/backgroundtasks/bgcontinuedprocessingtaskrequest/init(identifier:title:subtitle:))
  to start with the bundle ID. So do not judge that feature here.
- **On the phone.** Turn on Developer Mode under Settings, Privacy & Security. That restarts the phone. iOS shows the switch only
  after a computer asked for it, which Xcode does and xtool does not. If it is missing, run `idevicedevmodectl reveal` from
  [libimobiledevice](https://libimobiledevice.org) (`libimobiledevice-utils` on Fedora), which we have not tried yet. Run
  `xtool install` again if it failed. Then trust the developer under Settings, General, VPN & Device Management and open the app by
  hand. `xtool launch` failed when we tried it before that step.
- **Time limit.** With a free Apple account the app stops opening
  [7 days](https://developer.apple.com/support/compare-memberships/) after the install. Install it again then.

### Build on Linux

**Experimental.** One build opened and ran on an iPhone, Bluetooth and sensor data are not tested ([status](status.md), note 21).
`tools/ios-linux/build.sh` builds the unsigned Release app on an x86_64 Linux
computer. Use it to try a change on your own phone. What ships comes from the Mac builds, and only a Mac runs the iOS tests.

JetBrains supports no final Apple binary on Linux ([hosts](https://kotlinlang.org/docs/native-target-support.html#hosts)). The script
runs the unchanged Kotlin compiler, tells it that its host is a Mac and names the SDK and the linker in its properties. It takes the
iOS runtime from the macOS distribution of the same Kotlin version. A new Kotlin version can break this, so the script stops at a
version it was not tried with.

You need the Android build setup of [CONTRIBUTING.md](../CONTRIBUTING.md), clang and about 25 GB of free disk space, and also:

- **Swift 6.4 or newer** for your distribution, from [swift.org](https://www.swift.org/install/linux/). With its installer Swiftly
  the command is `swiftly install --use 6.4`. It takes about 4 GB. `swift` must be on your `PATH` for `build.sh`.
  After an unpacked download run `export PATH="$PATH:<Swift folder>/usr/bin"`, then check with `swift --version`.
- **xtool 2.0**, a beta, tried with [2.0.0-beta.6](https://github.com/xtool-org/xtool/releases). xtool 1.x builds no Xcode project. Put
  the 2.0 AppImage in the place of the 1.x one, under the same name `xtool`. It also signs and installs.

Then get Xcode:

1. Read the [Xcode licence](https://www.apple.com/legal/sla/). It covers use on Apple computers, so decide for yourself if you may
   use Xcode here.
2. Download the Xcode `.xip` from [Apple](https://developer.apple.com/download/all/?q=Xcode) with your own account. Tried with 27.3,
   a download of 2.1 GB. Never commit or share it or a file from it.
3. Give it to xtool. It first unpacks everything, about 11 GB, and then keeps only the parts it uses, about 2 GB. You can delete the
   `.xip` after that.

   ```sh
   xtool xcode install --slim <path to the .xip>
   ```

Then build, and install with your own account as [above](#install-on-your-iphone-from-linux):

```sh
tools/ios-linux/build.sh            # the Kotlin framework and the app
tools/ios-linux/build.sh --swift    # the app only, after a change in ios/App
xtool install ios/xtool/OpenSensor.ipa
```

"Unsigned" means without a certificate here. The app of this script has an ad hoc signature, which names nobody. xtool replaces it at the
install.

The script checks its needs first and changes nothing when one is missing. After that it removes the old app, and a full run also the
old framework, so a run that fails leaves no old build that looks new.

The framework link needs about 14 GB of free memory and took 27 minutes on a busy 12 core computer. With less free the script stops,
because the system may stop the link. `--any-memory` goes on anyway.
The app after it takes 2 to 3 minutes. `WORKERS` sets the Gradle workers, 3 if unset. The Kotlin files stay in
`~/.cache/opensensor-ios-linux`, about 1.4 GB. The script checks the SHA-256 of the macOS distribution it downloads. The Kotlin compiler
itself fetches LLVM and libffi from `download.jetbrains.com` over HTTPS, and the script does not check those two.

A simulator cannot exercise Bluetooth, Local Network prompts, background time or real transfer
reliability. Record iPhone results with dates in [status.md](status.md).

## KMP and Apple guidance

- Android services stay in `:app`, Apple services in `ios/App` or the iOS source sets.
- Keep the Kotlin framework API small and documented for Swift. Check
  [source sets](https://kotlinlang.org/docs/multiplatform/multiplatform-discover-project.html) and
  [Objective-C interop](https://kotlinlang.org/docs/native-objc-interop.html) before changing the boundary.
- The iOS screens are Compose. Apply the
  [SwiftUI Agent Skill](https://github.com/twostraws/swiftui-agent-skill) only to native SwiftUI code,
  and check its version assumptions against the iOS 18.5 target.
- Plist keys do not show the Local Network prompt, a real browse does. Keep waiting states apart
  from a denial.
