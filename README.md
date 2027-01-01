# opensensor.space mobile (Android and iOS)

The phone app for [opensensor.space](https://opensensor.space), open sensors of every kind. It
collects the readings of your own sensors onto your phone, says what they mean in plain words, and
shows public readings on a map. Air quality is the first sensor family. The app is in English and
Arabic.

1. **Discover.** The first screen is a map of public air readings, drawn as H3 hexagon cells and
   never as exact points. Tap a cell to see its readings. You need no sensor for this.
2. **Collect.** Pair your own sensor over Bluetooth LE. The app then copies its Parquet files over
   Bluetooth or your Wi-Fi into an archive on the phone. A file counts as synced only after its
   size, CRC-32 and `PAR1` checks pass.
3. **Understand.** Today, History and Files work without internet. Simple speaks in plain words,
   and the Detailed and Developer levels show more.

## What it needs

| | Android | iOS |
| --- | --- | --- |
| Version | Android 12 or later, on an ARM phone or tablet with Bluetooth LE | iOS or iPadOS 18.5 or later |
| Get it | The APK of the rolling [`latest`](https://github.com/walkthru-earth/opensensor-space-mobile/releases/tag/latest) pre-release | Build it with Xcode. There is no TestFlight or App Store build yet |
| Application ID | `space.opensensor.app` | `space.opensensor.app` |

Neither app is in a store yet. What was checked on real phones, with dates, and what is still open is in
[docs/status.md](docs/status.md). A host test or a simulator run says nothing about a phone's radio.

To collect, you need a sensor that runs
[opensensor-space-firmware](https://github.com/walkthru-earth/opensensor-space-firmware) with sync protocol 3
or later. A board describes itself, so a new board or sensor needs no app change in most cases. See
[your first board](docs/your-first-board.md).

## What it does with data

- **Your readings stay on the phone** until you share or export them, or move to a new Android phone. The
  Android system transfer copies your files, sensor records and history to the new phone. Phone backups
  can hold the app's settings, but not your readings. The app has no account and no analytics of its
  own, and it uploads nothing.
- **A sensor can upload its own files, to storage you own or to a place of Walkthru.Earth hosted by source.coop.** This is off
  by default. You turn it on per sensor in its settings, after a confirmation that lists what is uploaded and
  states CC BY 4.0. What is at that place is public under CC BY 4.0. The storage keys go to the sensor over
  bonded Bluetooth, and the phone never stores them.
- **The app's own downloads are anonymous and read only.** They are the public readings, the basemap, and
  a board template when a file names one the phone lacks. The one switch *Show public sensors* in Settings
  turns these downloads off.
- **For a sensor with no storage, the app can ask a service of ours for a place.** It asks whether the service is open
  when you open Cloud upload. When you tap the button and come back from our page, it sends the ID of the sensor and a
  random number, also without a yes. The same switch turns both requests off.
- **The Android sticker scanner is Google's and is not anonymous.** Its library sends Google usage and
  diagnostic data with a device identifier, and *Show public sensors* does not control it. You can type
  the sticker code instead. See [store compliance](docs/store-compliance.md#google-code-scanner).
- **Wi-Fi sync stays on your network.** It connects only to sensors found there by mDNS, with a token
  fetched over bonded Bluetooth.
- **Location is approximate and only on a tap**, from *Near me* on Discover or *Use phone location* on the
  area map of a sensor. It moves the map, and on the area map it can pick the hexagon. Only the hexagon goes to your
  sensor, when you save. The position itself is never stored or sent.

The [privacy policy draft](docs/privacy-policy.md) and [store compliance](docs/store-compliance.md) have
the full account, and [device location](docs/device-location.md) covers the area of a sensor.

## Build and run

You need a JDK 25, the Android SDK and [`pre-commit`](https://pre-commit.com), and for iOS a Mac with
Xcode. [CONTRIBUTING.md](CONTRIBUTING.md) sets up a new Mac or Linux computer.

```sh
git clone https://github.com/walkthru-earth/opensensor-space-mobile.git
cd opensensor-space-mobile
tools/setup-hooks.sh               # once per clone, the git hooks
./gradlew --no-daemon verify       # the gate, lint, debug APK and host tests, plus the iOS checks on a Mac with Xcode
adb install app/build/outputs/apk/debug/app-debug.apk
```

For iOS, open `ios/OpenSensor.xcodeproj` and follow [docs/ios.md](docs/ios.md#build-and-run). With no
sensor at hand, open the demo sensor from My devices. Only debug builds have it.

A push to `main` that changes more than documents refreshes the `latest` APK, and a `v*` tag publishes a
permanent release. Signing, CI and releases are in [docs/build-and-release.md](docs/build-and-release.md).

## Where to read on

| You want to | Read |
| --- | --- |
| Find the right document for a task | [docs/README.md](docs/README.md) |
| Set up, run the gate and send a change | [CONTRIBUTING.md](CONTRIBUTING.md) |
| Know the rules every change keeps, as a person or a coding agent | [AGENTS.md](AGENTS.md) |
| Understand the modules and layers | [docs/architecture.md](docs/architecture.md) |
| Keep Android and iOS the same | [docs/cross-platform-guide.md](docs/cross-platform-guide.md) |
| Add a board or a sensor | [docs/your-first-board.md](docs/your-first-board.md) |

## Layout

The module list is `settings.gradle.kts`. Every `:core`, `:family`, `:ui` and `:feature` module is
Kotlin Multiplatform. `:core` and `:family:air` target the JVM, iOS and the browser, and `:core:database`,
`:family:registry`, `:ui` and `:feature` target Android and iOS. `:core:database`, `:ui`, `:feature:discover`, `:feature:files`,
`:feature:history`, `:feature:settings` and `:feature:shell` also target the browser. `:web` is the web app, Discover, My files and Settings, online at [app.opensensor.space](https://app.opensensor.space) since 2026-12-27 ([docs/web.md](docs/web.md)).

```
app/              Android app · data/{ble,lan,background,history,archive,sync,storage,settings,local,coroutines,demo,di} · ui/ screen hosts (Routes, ViewModels)
ios/App/          Xcode app · Swift adapters for Core Bluetooth, sockets, Bonjour, Keychain, background tasks
ios/shared/       iOS only Kotlin · AppRoot hosts the shared screens, bridges to the Swift adapters
build-logic/      convention plugins and the verify gates

core/model/       BoardTemplate, Datastream, AppProfile, Thing, H3Cell, bundled templates and registries
core/protocol/    contract mirror · UUIDs, frames, CONFIG, LAN framing, JSON, PAR1 and CRC-32 verify
core/parquet/     own Parquet reader and writer (GeoParquet 2.0, codec SPI) · test fixtures
core/net/         HTTP range reads and the disk block cache
core/storage/     storage classes, atomic files, budget, retention
core/archive/     archive layout, verifier, ArchiveStore and ArchiveIndex ports
core/sync/        LinkSession, DeviceSession, SyncEngine, CollectionController, clock and token policy
core/usb/         read only client for files over a sensor's USB serial console, no platform port yet
core/imports/     takes the phone's zip or single recordings a person chooses into the archive, no screen yet
core/history/     metrics from board templates, file index, tiers, daily Parquet
core/templates/   board templates a device serves or a file footer links to
core/database/    the Room KMP database
core/publicfeed/  Discover feed port, OpenAQ feed, H3
core/units/       display units
core/settings/    DataStore preferences, detail level
core/stac/        STAC File Item and Thing Collection of a synced file
core/thing/       ThingKind contract, registry, PublishGate · thing/testkit
core/demo/        the demo sensor of debug builds
family/air/       WHO scales, EPA correction, NowCast, moods, air metrics

ui/designsystem/  opensensor.space tokens, theme and shared components
ui/strings/       shared copy and the copy lint tests
ui/permissions/   permission timing and dialogs
ui/map/           MapLibre basemap, cell picker, place search
feature/          shared screens · shell, discover, devices, today, history, files, device, setup, settings, debug

tools/            fixture generators, release checks, hooks, signing, version pin tests, history benchmark
docs/             one file per concern, see docs/README.md
```

The firmware owns the sync protocol, in its
[`ble-sync-protocol.md`](https://github.com/walkthru-earth/opensensor-space-firmware/blob/main/docs/shared/ble-sync-protocol.md).
This app mirrors it and never changes a frame, opcode, UUID or JSON key first.

## License & Attribution (CC-BY-4.0)

Walkthru.Earth original code in this repository (`app/`, `core/`, `feature/`, `ui/`, `ios/`, `tools/`, `build-logic/`, build files and documentation) is licensed under the **Creative Commons Attribution 4.0 International Public License (CC-BY-4.0)**. See [`LICENSE`](LICENSE) and [`NOTICE`](NOTICE). The CC-BY-4.0 license does not cover the third-party parts listed below, which keep their own licenses.

> **Attribution requirement.** Any application, app store build, firmware image, hardware product, dataset, or documentation that uses or incorporates `opensensor-space-mobile` must include clear, visible attribution to **Walkthru.Earth** ([https://walkthru.earth](https://walkthru.earth)), for example
>
> *"Sensor sync and air quality views powered by [Walkthru.Earth](https://walkthru.earth) (`walkthru-earth/opensensor-space-mobile`), licensed under CC-BY-4.0."*

## Third-party notices

| Component | Location | License | Copyright |
| :--- | :--- | :--- | :--- |
| Android Studio architecture template, the portions this project started from | spread through the Android project, per-file headers replaced by [`NOTICE`](NOTICE) | Apache-2.0, see [apache.org/licenses/LICENSE-2.0](https://www.apache.org/licenses/LICENSE-2.0) | Copyright (C) 2022 The Android Open Source Project |
| [Cairo](https://github.com/Gue3bara/Cairo) font v3.130, from google/fonts `ofl/cairo` at commit `a2c83daed9bc723922de8d0a9512990bd3d91df4`, `slnt` axis pinned to 0 with fontTools | `ui/designsystem/src/commonMain/composeResources/` | SIL OFL 1.1, see [`Cairo-OFL.txt`](ui/designsystem/src/commonMain/composeResources/files/licenses/Cairo-OFL.txt) | Copyright 2009 The Cairo Project Authors |
| Quicksand font, the variable TTF from google/fonts `ofl/quicksand` | `ui/designsystem/src/commonMain/composeResources/` | SIL OFL 1.1, see [`Quicksand-OFL.txt`](ui/designsystem/src/commonMain/composeResources/files/licenses/Quicksand-OFL.txt) | Copyright 2011 The Quicksand Project Authors |
| [Uber H3](https://github.com/uber/h3) core library v4.5.0, `src/h3lib` only, `include/h3api.h` is `h3api.h.in` with the version filled in | `core/publicfeed/src/nativeInterop/h3c/`, compiled into the iOS app | Apache-2.0, see [`LICENSE`](core/publicfeed/src/nativeInterop/h3c/LICENSE) and [`NOTICE`](core/publicfeed/src/nativeInterop/h3c/NOTICE) | Copyright Uber Technologies, Inc., see the per-file headers |
| [GeoNames](https://www.geonames.org) cities15000, from [download.geonames.org/export/dump](https://download.geonames.org/export/dump/), modified by `tools/places/make_places.py` (fewer columns, rounded coordinates and population, curated Arabic names added) | `ui/map/src/commonMain/composeResources/files/places/cities15000.tsv.gzip` | CC BY 4.0, see [creativecommons.org/licenses/by/4.0](https://creativecommons.org/licenses/by/4.0/). Provided as is, without warranty of accuracy, timeliness or completeness | © GeoNames, credited in the map info of both apps |
| [Natural Earth](https://www.naturalearthdata.com) Admin 0 Countries 1:10m, version 5.1.1, simplified by `tools/places/make_countries.py` | `ui/map/src/commonMain/composeResources/files/places/countries.parquet` | Public domain, see [naturalearthdata.com/about/terms-of-use](https://www.naturalearthdata.com/about/terms-of-use/) | Made with Natural Earth. Free vector and raster map data @ naturalearthdata.com |
| [@protomaps/basemaps](https://github.com/protomaps/basemaps) 5.7.2, the light and dark map styles written by `tools/discover-fixture/make_basemap_style.mjs` | `ui/map/src/commonMain/composeResources/files/basemap/` | Code BSD-3-Clause, visual design CC0 1.0, see [`LICENSE.md`](feature/settings/src/commonMain/composeResources/files/notices/libraries/protomaps-basemaps/LICENSE.md) | Copyright 2019-2023 Protomaps LLC, Kelso Cartography |

Both apps show [`NOTICE`](NOTICE), the licence texts and the list of the libraries they ship under Settings, *About and help*, *Third-party notices*. `BundledNoticesTest` keeps the copies in `feature/settings` byte for byte equal to these files.

Libraries pulled in by Gradle (for example AndroidX, Kotlin, Compose Multiplatform, MapLibre and OkHttp) are not copied into this repository. Each keeps its own license. The [AboutLibraries](https://github.com/mikepenz/AboutLibraries) Gradle plugin 15.3.0 lists them at build time from the resolved runtime dependencies of the Android app and of the iOS framework, and both apps show that list. `checkLibraryNotices` fails the build for a shipped library without a licence, under a licence outside the allowed set, or under MIT, BSD or ISC without its own notice in [`files/notices/libraries/`](feature/settings/src/commonMain/composeResources/files/notices/libraries/index.txt). The same check requires a line for MapLibre Native FFI, Skiko and OkHttp, whose binaries carry code under other licences, and compares the MapLibre and DataStore notices byte for byte with those inside their resolved archives. That folder holds MapLibre Native's notices for its binaries (BSD-2-Clause, with those of its Rust crates, the Rust standard library and the Android NDK), Skia and the libraries Skiko links into the iOS app, MapLibre Compose, Regional Preferences, Spatial K, the protobuf code repackaged in AndroidX DataStore, the MPL-2.0 text for OkHttp's copy of the Public Suffix List and Protomaps basemaps. See [`docs/build-and-release.md`](docs/build-and-release.md#third-party-notices).
