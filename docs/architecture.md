# Architecture of Android, iOS, shared modules, and what a change touches

**Scope:** module boundaries, dependency direction, package layout, and platform ownership.
**Code:** `settings.gradle.kts`, `build-logic/`, every module's `build.gradle.kts`, `build.gradle.kts` (the `verify` task), and `app/src/main/java/space/opensensor/data/`.
**Related:** [data-model.md](data-model.md) (storage), [transports.md](transports.md) · [sync-engine.md](sync-engine.md) · [history-pipeline.md](history-pipeline.md) (the layers in detail).

## Module graph

The module list is `settings.gradle.kts`, and each arrow below is a production `project(...)`
dependency of a `build.gradle.kts`. Test only dependencies are left out, and so are the test modules
`:core:net:testkit` and `:core:storage:testkit` and the two `:tools` modules. A dotted arrow is a debug build only. The arrow marked browser only is a `wasmJsMain`
dependency, because `LocalFile` reads the files `:core:storage` keeps in memory there.

```mermaid
flowchart TB
  subgraph core["Kotlin core, no Android, Hilt or Log. JVM, iOS and browser, except :core:database (Android, iOS and browser)"]
    MO[":core:model<br/>board templates, app profile, datastreams, scales, thing join, SensorFamily, H3Cell"]
    PR[":core:protocol<br/>wire frames, codec, JSON, names, CRC and PAR1 rules"]
    PQ[":core:parquet<br/>reader and writer, ByteReader, RangeSource, page index, codec SPI, WKB"]
    ST[":core:storage<br/>atomic files, storage budget, quotas, memory caches"]
    UN[":core:units<br/>display units, axis ticks"]
    NT[":core:net<br/>HTTP range source, block cache"]
    AR[":core:archive<br/>layout, verifier, records, store ports"]
    SY[":core:sync<br/>LinkSession, DeviceSession, SyncEngine, ArchiveCollector, CollectionController"]
    US[":core:usb<br/>serial console port, read only client, SerialCollector"]
    IM[":core:imports<br/>chosen files and zips, places, ArchiveImporter"]
    HI[":core:history<br/>metrics from board templates, file index, tiers, daily Parquet, calendar windows"]
    TP[":core:templates<br/>served board templates, footer href fetch"]
    DB[":core:database<br/>Room KMP AppDatabase, DAOs, migrations"]
    PF[":core:publicfeed<br/>Discover feed port, H3, viewport cover, OpenAQ feed"]
    SE[":core:settings<br/>DataStore preferences, detail level, cache quotas"]
    SC[":core:stac<br/>STAC File Item and Thing Collection"]
    TH[":core:thing<br/>ThingKind contract, board kind, ThingKinds registry, PublishGate, PlatformNeedsTable"]
    TK[":core:thing:testkit<br/>ThingKindContract"]
    DM[":core:demo<br/>DemoSensor, debug builds only"]
  end
  subgraph family["Sensor families, JVM, iOS and browser, except :family:registry"]
    AQ[":family:air<br/>WHO 2021 scales, EPA correction, NowCast, moods, air metrics, PM quality checks"]
    FR[":family:registry (Compose, Android and iOS)<br/>AppFamilies, the one list of families and Thing kinds"]
  end
  subgraph ui["Shared UI, Compose Multiplatform, Android and iOS"]
    STR[":ui:strings<br/>UiText, shared copy, copy lint tests"]
    PM[":ui:permissions<br/>trigger table, permission policy, dialogs"]
    DS[":ui:designsystem<br/>tokens, theme, fonts, components, floating controls"]
    MP[":ui:map<br/>base map, styles, tile cache, cell outlines, Near me, CellPicker, place search"]
  end
  FE[":feature:*<br/>shell, discover, devices, today, history, files, device, setup, settings, debug"]
  APP[":app (Android)<br/>Hilt, WorkManager, Android adapters, screen hosts"]
  IS[":ios:shared (iOS only)<br/>AppRoot, bridges, static OpenSensorShared framework"]
  WEB[":web<br/>the web app, browser only"]
  IOS["ios/App (Xcode and Swift)<br/>Core Bluetooth, sockets, Bonjour, Keychain, background tasks"]
  MO --> UN
  DM --> SY & MO
  APP --> STR
  APP -.-> DM
  IS -.-> DM
  PR --> MO
  PQ -->|browser only| ST
  NT --> PQ & ST
  AR --> PQ & PR & ST
  SY --> AR & PR
  US --> SY
  IM --> SY & HI
  HI --> AR & MO & PQ & PR
  TP --> HI & SY & NT
  DB --> AR & HI & SY
  PF --> MO & NT & PQ & ST
  SE --> ST & UN
  SC --> HI & PR & PF
  TH --> HI & MO & PR & PF & SC & SY
  TK --> TH
  AQ --> HI & MO & PR & PF & UN
  FR --> TH & FE
  PM --> STR
  STR --> SY & UN
  DS --> HI & AQ & SY & UN & STR
  MP --> PF & DS & PM
  FE --> SY & HI & PF & SE & UN & DS & MP & PM & STR & SC
  APP --> FE & DB & HI & TP & MO & PQ & PR & PF & SE & ST & SY & TH & UN & AQ & FR & DS & MP & PM
  IS --> FE & AR & DB & HI & TP & PR & SE & SY & TH & UN & AQ & FR & DS & MP & PM & STR
  IOS --> IS
  WEB --> FE & DS & MP & STR & MO & NT & PF & SE & ST & UN & AQ
```

Of the features `:web` takes `:feature:discover`, `:feature:settings` and `:feature:shell` alone. Each feature module takes only what its screen needs. All but `:feature:setup` also take `:ui:strings`,
and `:feature:discover` also takes `:core:sync`.

| Feature module | Depends on |
| --- | --- |
| `:feature:shell` | `:core:storage`, `:ui:designsystem`, `:ui:strings` |
| `:feature:discover` | `:core:history`, `:core:publicfeed`, `:core:settings`, `:core:units`, `:ui:designsystem`, `:ui:map` |
| `:feature:devices` | `:core:history`, `:core:settings`, `:core:sync`, `:ui:designsystem`, `:ui:permissions`, `:ui:strings` |
| `:feature:today` | `:core:history`, `:core:settings`, `:core:sync`, `:core:units`, `:ui:designsystem` |
| `:feature:history` | `:core:history`, `:core:settings`, `:core:units`, `:ui:designsystem`, `:ui:map` |
| `:feature:files` | `:core:history`, `:core:settings`, `:core:sync`, `:ui:designsystem`, `:ui:strings` |
| `:feature:device` | `:core:history`, `:core:publicfeed`, `:core:settings`, `:core:stac`, `:core:sync`, `:ui:designsystem`, `:ui:map`, `:ui:permissions` |
| `:feature:setup` | `:feature:device`, `:ui:permissions` |
| `:feature:settings` | `:core:settings`, `:core:units`, `:ui:designsystem` |
| `:feature:debug` | `:core:sync`, `:ui:designsystem` |

`:family:registry` depends on `:core:thing` and `:feature:today` alone.

No `:core` module names air quality. `:family:air` (#188) holds the WHO 2021 scales and palette,
the EPA PM2.5 correction, the moods, the air metrics of each Thing, the PM sensor status and sticker, the
public cell summary, the PM NowCast (`PmNowCast`) and the quality checks (`QcRules`, `LiveQc`). It plugs in through one contract. `AirFamily` is a
`SensorFamily`. It finds its columns by
`opensensor:property` (`AirColumns`), never by name, so any board that declares a PM2.5 property is
air, and the EPA correction applies only to a Plantower CF=1 PM2.5 with RH. `AirUi` in `:feature:today` ties the family to its hero,
which a board gets from the `particles` capability. `AppFamilies` in `:family:registry` lists every
family and Thing kind once, and each app entry point (`ThingModule` on Android, `ThingKindsIos.kt` on
iOS) calls `AppFamilies.launch`. Core
modules use `AirFamily` in their tests only, as the real fixture of the air boards. `CoreStaysAirFreeTest`
in `:family:air` fails the gate when a production source under `core/` names an air term.

`:core:usb` reads files over a sensor's serial console and hands them to `ArchiveCollector`
([transports](transports.md#usb-serial-console)). No app module depends on it yet, since no platform
opens a serial port.

`:core:imports` takes the files a person chooses, the phone's zip or single recordings, and hands them to
the same collector ([sync engine](sync-engine.md#files-a-person-chooses)). It sits above `:core:sync` and
`:core:history`, since it places a file by its footer and rows. No screen uses it yet.

`:core:history` exposes `:core:model`, `:core:parquet`, `:core:protocol` and `:core:archive` as `api`.
Its production code depends on neither `:core:sync` nor `:core:net`. It takes the writer gates as
`ArchiveWriters` from `:core:archive`, and `HistoryStartup` takes the storage sweep, the feed block
quota and the footer href fetch as plain suspend functions that each app passes in. `:core:templates`
sits above it and holds `BoardDescriptors` (a template served over `GET_DESCRIPTOR` through the open
`DeviceSession`) and `TemplateHrefs` (a template fetched from a footer href over `HttpRangeEngine`).
Both fill History's `ServedTemplates`. `:core:database` exposes `:core:archive`, `:core:sync` and
`:core:history`, whose ports its public adapters implement (`RoomHistoryTiers` and `RoomDerivedDays`
adapt `HistoryTiers` and `DerivedDays`). `CoreModuleEdgesTest` pins that list.
`CorePackagesAreNotSplitTest` in `:family:air` fails the gate when two `:core` modules declare the
same package. Separately,
`:core:publicfeed` exposes `:core:parquet`, `:core:net` (its
`OpenAqAggregatesFeed` takes an `HttpRangeEngine` and reads through `HttpRangeSource`) and
kotlinx-datetime (daily rows carry a local date). `:core:net` exposes `:core:parquet`. Android
`DiscoverViewModel` (`OkHttpRangeEngine`) and iOS `AppRoot` (`UrlSessionRangeEngine`) each build one
`OpenAqAggregatesFeed` per process for Discover. A `:core` class cannot import
`android.*`, and the build enforces it. Every `:core` module compiles for the JVM, iOS and the browser (Kotlin/Wasm) from
`src/commonMain`, except `:core:database`, which targets Android, iOS and the browser because Room ships
an Android artifact of its own. Platform edges live in `src/jvmMain` (Java files, streams, positional `FileChannel` reads,
`java.util.zip`, `com.uber:h3`, OkHttp), `src/iosMain` (`pread`, system zlib, H3 C
cinterop, `NSURLSession`) and `src/wasmJsMain` (files in memory, `h3-js`, `fetch`, `localStorage`).
`:web` is the web app, a browser only module with the screens a browser can use ([web.md](web.md)).
Tests live in `src/commonTest` (JVM, iOS simulator and browser) or `src/jvmTest` / `src/iosTest` / `src/wasmJsTest`. Calendar
windows use kotlinx-datetime. Android passes its `ZoneId` through `toKotlinTimeZone()`.

Every `:ui` and `:feature` module targets Android (the AGP KMP library target, not `jvm`) and
iOS, and those with `opensensor.kmp.compose-web` the browser too. `:ios:shared` targets iOS only, so its `commonMain` consumes them directly, and its
`AppRoot` hosts the shared screens. `ios/App` supplies native app integration, Core Bluetooth,
sockets and Bonjour discovery, lifecycle, the Keychain and background tasks. Both platforms run
the shared sync engine and one shared collection controller per device, Android through
`DeviceFacade` and iOS through `SensorCollections`. See [ios.md](ios.md) for build commands.

Navigation is shared ([ADR 0001](adr/0001-shared-navigation.md)). `:feature:shell` holds the
sealed `AppKey : NavKey` hierarchy, `AppNavConfig` (a `SavedStateConfiguration` built with
`subclassesOfSealed`, so no reflection on iOS), the Compose free `TabNavigator` and `AppShell`, which
draws the one bottom bar around one Navigation 3 `NavDisplay` with a back stack per tab. It uses the
JetBrains `navigation3-ui` and `lifecycle-viewmodel-navigation3`, which resolve on Android to the
same androidx binaries. Both apps host `AppShell` and pass their screens in as entries. Android
entries keep `hiltViewModel()`, iOS entries hold plain controllers in a `viewModel { }` holder.
Screens that take Back first use `NavigationBackHandler`, never `BackHandler`.

## Build conventions (`build-logic/`)

`settings.gradle.kts` includes `build-logic/` through `pluginManagement { includeBuild(...) }`.
It holds eight convention plugins, so a new module is one `plugins {}` line. SDK levels and the
bytecode target come from `OpenSensorConventions.kt`.

| Plugin | Applied by | Sets |
| --- | --- | --- |
| `opensensor.kmp.library` | every `:core` module except `:core:database`, and `:family:air` | Kotlin Multiplatform with `jvm`, `iosArm64`, `iosSimulatorArm64` and `wasmJs` for browsers, `kotlin-test` in `commonTest`, a `test` task that runs `jvmTest`. Adds `jvmTest` to `verify`, `iosSimulatorArm64Test` to `verifyIos` and `wasmJsBrowserTest` to `verifyWeb` |
| `opensensor.kmp.android-library` | `:core:database` | the AGP KMP Android library target, `iosArm64`, `iosSimulatorArm64` and `wasmJs`, no Compose and no `jvm` target, for a library that ships an Android artifact of its own (Room). `kotlin-test` in `commonTest`, a `test` task that runs `testAndroidHostTest`. Adds `testAndroidHostTest` to `verify`, `iosSimulatorArm64Test` to `verifyIos` and `wasmJsBrowserTest` to `verifyWeb` |
| `opensensor.kmp.compose-feature` | every `:ui` and `:feature` module, and `:family:registry` | the AGP KMP Android library target (namespace `space.opensensor.<module>`, Android resources, host tests), `iosArm64`, `iosSimulatorArm64`, Compose runtime, foundation, Material 3, UI and resources, kotlinx-coroutines-core, internal resources class in `<namespace>.resources`, `kotlin-test` and kotlinx-coroutines-test in `commonTest` (runs in the Android host test and on the simulator), Compose UI test in `iosTest`, a `test` task that runs `testAndroidHostTest`. Adds `testAndroidHostTest` to `verify` and `iosSimulatorArm64Test` to `verifyIos` |
| `opensensor.kmp.compose-web` | every `:ui` module, `:feature:discover`, `:feature:files`, `:feature:history`, `:feature:settings` and `:feature:shell`, after `compose-feature` | the `wasmJs` browser target, and `src/uiTest`, the rendered Compose tests that run on the iOS simulator and in the browser. A module asks for it, because the screens that pair and sync have no browser version. Adds `wasmJsBrowserTest` to `verifyWeb` |
| `opensensor.kmp.ios-framework` | `:ios:shared` | iOS only Kotlin Multiplatform with the static `OpenSensorShared` framework for each iOS target, the same Compose setup as `compose-feature`, `kotlin-test` and kotlinx-coroutines-test in `commonTest`. Adds `iosSimulatorArm64Test` and `linkDebugFrameworkIosSimulatorArm64` to `verifyIos` |
| `opensensor.web-app` | `:web` | the `wasmJs` browser target as a program with the script `opensensor.js` and no source maps, the same Compose setup as `compose-feature`, the helpers of `tools/ui-test` in `wasmJsTest`. Adds `wasmJsBrowserTest` to `verifyWeb` |
| `opensensor.jvm.library` | `:tools:history-benchmark`, `:tools:pins` | Kotlin/JVM with Java and Kotlin bytecode 17, `kotlin-test` for tests. Adds `compileKotlin` and `test` to `verify` |
| `opensensor.android.application` | `:app` | AGP's application plugin with the SDK levels and Java and Kotlin bytecode 17 |

The conventions compile against the Kotlin, Android and Compose Gradle plugins as `compileOnly`.
The root `build.gradle.kts` declares every plugin once with `apply false`, so all modules share one
plugin classloader. Bytecode 17 is a compiler target, not `jvmToolchain(17)`, so the build needs one JDK only.
Gradle runs on JDK 25, pinned in `gradle/gradle-daemon-jvm.properties`, which Android Studio, the terminal and CI
all follow ([build-and-release.md](build-and-release.md#build-jdk)). A `jvmToolchain(17)` would need a second JDK or a download.

The real Parquet fixtures live once in `core/parquet/src/test/resources` and are published as
`:core:parquet` test fixtures (a hand-declared variant with the `java-test-fixtures` capability,
because a multiplatform module cannot apply that plugin). `:core:history` and `:core:protocol` tests
declare `testFixtures(project(":core:parquet"))` instead of pointing at another module's
directory. `:app` also adds that directory to its unit-test resources.

### Gates

The root build registers `verify`, `verifyIos` and `verifyWeb` and lists only the `:app` tasks (`lintDebug`,
`assembleDebug`, `testDebugUnitTest`, `checkNoDemoShipped`, `checkNoCellsFeedShipped`, `checkBundledFilesShipped`) and the
`build-logic` tests. `checkLibraryNotices` joins from each app module. Each convention plugin adds its own module's test tasks
(`build-logic/src/main/kotlin/Gates.kt`), so a new module is gated as soon as it applies a
convention. On a Mac with an iOS SDK `verify` also runs `verifyIos`. Set `-Popensensor.skipIos=true` to skip
it. `verifyIos` includes `:core:parquet:iosSimulatorArm64Test`, which decodes the real fixtures on
the simulator. `verifyWeb` runs the same shared tests in headless Chrome and stays apart, so `verify` needs
no browser. The app has no instrumented tests, so every Kotlin test
runs in a gate. The Swift checks run apart, see [ios.md](ios.md#build-and-run).

## Layers inside `:app`

```mermaid
flowchart LR
  UI["feature/* shared screens<br/>hosted by ui/* Routes and address-bound ViewModels"] --> MANAGER["DeviceConnectionManager<br/>process-scoped controller registry + snapshots"]
  MANAGER --> REPO["DeviceFacade per address<br/>CollectionController state + UI flows"]
  REPO --> OWNER["DeviceLinkOwner<br/>connect, identity, commands, idle watch"]
  OWNER --> SESS["core/sync DeviceSession<br/>one request at a time over one LinkSession"]
  SESS --> TR{{"LinkDriver"}}
  TR --> BLE["data/ble/BleLinkDriver"]
  TR --> LAN["data/lan/TcpLinkDriver"]
  TR --> DEMO["core/demo DemoSensor<br/>(debug, through DemoDevices)"]
  REPO --> COLLECT["core/sync CollectionController<br/>PROCESS, retry, ArchiveCollector"]
  COLLECT --> SYNC["core/sync SyncEngine → data/sync/FileArchive"]
  SYNC --> ROOM[("Room (core/database) + filesDir")]
  ROOM --> HIST["data/history/* (Indexer, Deriver, Repository)"]
  HIST --> UI
  WORK["data/background/SyncWorker<br/>run-owned foreground progress"] --> MANAGER
  DERIVE["data/background/DeriveWorker<br/>the backfill a post-sync derive deferred, while charging"] --> HIST
  OWNER --> CLAIM["DeviceIdentityClaims<br/>one owner per full hardware ID"]
  COLLECT --> BUDGET["CollectionBudget<br/>two active transfers process-wide"]
```

## Package map

| Path (under `app/src/main/java/space/opensensor/`) | Holds |
| --- | --- |
| `data/DeviceConnectionManager.kt`, `data/DeviceFacade.kt`, `data/DeviceLinkOwner.kt`, `data/TransportFactory.kt`, `data/AndroidLink.kt`, `data/PlanFlow.kt` | Process-owned registry, one facade and shared collection controller per address. The link owner owns transport, identity, commands and idle reconnect. `PlanFlow` recomputes the sync plan of one device |
| `data/DeviceIdentityClaims.kt`, `data/CollectionAdmission.kt` | Full hardware identity claims, the two-transfer `CollectionBudget` and the admission that excludes worker and interactive collections |
| `data/ble/` | `BleScanner`, `BleLinkDriver` (GATT, serialized ops, `LinkDriver`), `BleDisconnectCauses` (pure status table), `BleBondAwaiter`, `BleStaleBondDetector` |
| `data/lan/` | `TcpLinkDriver` (`LinkDriver`), `SocketErrors` (pure errno table), `LanDiscovery` (NsdManager, shared resolver), `LanDiscoveryState` (foreground browse), `LanWifiLock` (transfer leases) |
| `data/sync/`, `data/archive/` | `FileArchive`, `FileArchiveStore` and the Hilt bindings of the shared planner, collector and engine |
| `data/background/` | `SyncForegroundService`, `SyncNotifications`, `SyncWorker`, `DeriveWorker`, `AutoSyncScheduler`, `AutoSyncRunner` (pure), `AppAutoSyncGateway`, and the triggers `CompanionPresence` + `CompanionPresenceService`, `AdvertFlagScan` + `AdvertScanReceiver`, `SyncTriggers` + `WifiArrivalReceiver` + `BootReceiver` |
| `data/history/` | `HistoryIndexer`, `HistoryRepository` and `HistoryModule`, the Hilt wiring of the shared `HistoryDeriver` of `:core:history` |
| `data/coroutines/` | `suspendRunCatching`, `@ApplicationScope`, `WallClock` and `MonotonicTime` |
| `data/local/` | `di/DatabaseModule` (opens the shared `AppDatabase` of `:core:database`), `security/LanTokenCipher` and `SecureKnownDeviceDao` |
| `data/settings/`, `data/storage/` | The Android view of `:core:settings` (`AppSettings`, `DiscoverStore`) and of `:core:storage` (`AndroidStorageBudget`, `AppStorageControls`) |
| `data/di/` | `ThingModule` (`AppFamilies.launch`, which gives the `ThingKinds`), coroutine and data bindings |
| `data/demo/DemoDevices.kt` | The demo sensor port. `app/src/debug` binds it to the in-process `DemoSensor` of `:core:demo`, `app/src/release` binds it empty |
| `ui/` | Android hosts of the shared screens. `Navigation.kt` supplies the Android entries to the shared `AppShell` (`:feature:shell`), each `*Route.kt` and `*ViewModel.kt` hosts one `:feature` screen, `permissions/` launches the system dialogs, and `ui/files` adds the Android slots and the chart by file |

`DeviceSession`, `FrameRecorder`, `LanTokenPolicy`, `LanAutoEnable`, `DeviceContinuityPolicy`,
`SmartSyncPolicy` and `SyncEngine` are shared code in `core/sync/src/commonMain`.

The iOS entry point is `ios/OpenSensor.xcodeproj`. Its Swift adapters own Apple services, and
`ios/shared` hosts the shared screens and holds the bridges to them. Follow [`../ios/AGENTS.md`](../ios/AGENTS.md)
for iOS-specific guidance. SwiftUI review rules apply only if native SwiftUI views are introduced.

| Core module | Ownership |
| --- | --- |
| `protocol` | Wire frames, codec, JSON models, names, CRC and Parquet completion rules |
| `parquet` | Closeable positional readers, zero-copy byte views, footer cache, page index, range planning, codecs and writer |
| `net` | HTTP range reads through OkHttp on JVM, NSURLSession on iOS and `fetch` in the browser |
| `history` | Metrics built from board templates, indexing, aggregation, calendars, grouped `DayPass`, daily output and persistent tiers |
| `publicfeed` | Discover feed port, the OpenAQ feed, H3 and viewport cover |
| `units` | Display units and axis ticks |
| `storage` | Durable/Derived/Scratch roots, atomic no-replace commits, free-space budget, quota and memory pressure, `ioDispatcher` for blocking file work, and `DatabaseGate`, the state of the phone's database. In the browser rebuildable files live in memory (`MemoryFiles`) and recordings in the browser's storage (`OpfsFiles`, [web.md](web.md#browser-storage)) |
| `archive` | Layout, verifier, records, `HivePartition`, the `ArchiveWriters` writer and thing gates, and store/index ports. Android uses file adapters, iosMain supplies `IosArchiveStore` and `LegacyReceiptImport`, wasmJsMain `OpfsArchiveStore` |
| `database` | The Room KMP schema (`AppDatabase`, entities, DAOs, migrations, exported schemas in `core/database/schemas/`), `RoomArchiveIndex` and `RoomPrunedFiles`. `src/phoneMain` has the bundled SQLite driver of both phones, wasmJsMain the driver and worker of the browser. iosMain opens `Application Support/database/opensensor.db` through `IosArchiveDatabase` |
| `sync` | `LinkSession`, typed `DeviceSession` views, `SyncEngine`, `ArchiveCollector`, `CollectionController`, policies, progress and `StorageJanitor` |
| `settings` | Shared DataStore preferences, keys and detail level. iOS supplies its Application Support path and one-time UserDefaults import, the browser its `localStorage` |
| `model` | Board templates, the app profile, datastreams, the `SensorFamily` contract, scales, `Thing.join` and the pure `H3Cell` check |
| `stac` | The STAC File Item and Thing Collection of a synced file, and `CanonicalJson` |
| `templates` | `BoardDescriptors` (the template a board serves over its link) and `TemplateHrefs` (the template a file footer links to), both filling History's `ServedTemplates` |
| `thing`, `thing:testkit` | The `ThingKind` contract, the `ThingKinds` registry, `PublishGate`, `PlatformNeedsTable` and the contract checks every kind runs |

### Shared sync rules in `:core:protocol`

- `ParquetVerify` is the one completion rule. A file is synced only when its size matches, its
  CRC-32 equals `OPENED.crc32`, and it starts and ends with `PAR1`. The size is checked first, so a
  short file is never hashed. Platform adapters measure size, CRC-32 and the head and tail bytes
  and pass them to the common `verify`. The JVM `File` and `InputStream` overloads and
  `sha256Hex` are extensions in `jvmMain`, so callers outside the package import them by name.
- `Crc32` is streaming (`update(bytes, offset, length)`, `value`, `reset`). The JVM uses
  `java.util.zip.CRC32`, iOS uses the table-driven `PortableCrc32`, and `commonTest` proves both
  agree with the IEEE check value and with each other.
- `SafeName.isValid` mirrors the firmware `safe_parquet_name()` rule. It allows only
  `[0-9a-z._=/-]`, rejects `..`, `//` and a leading `/`, needs a name before `.parquet`, and caps the
  name at 399 bytes, with a phone segment cap of 241 bytes so a `.partial.meta` or an older iOS build's
  `.verified.json` beside it still fits 255 bytes. The shared
  `SyncPlanner` uses it on both platforms.

### PM NowCast in `:family:air`

`PmNowCast.of(hourly)` is the US EPA NowCast for particles as AirNow publishes it
([#93](https://github.com/walkthru-earth/opensensor-space-mobile/issues/93)). It reads the 12 hourly
means before the running hour, needs two of the three latest, weighs each older hour by the lowest
over the highest hour floored at 0.5, leaves a missing hour out of both sums, and truncates PM2.5 to
0.1 µg/m³ and PM10 to 1 µg/m³. `pm25NowCast` in `:feature:today` feeds it the 12 whole UTC hours of
the phone archive's hourly tier before the current UTC hour, corrected PM2.5 first, then raw. Each
hour counts when any verified row is in it, there is no completeness threshold.

### PM quality checks in `:family:air`

The rules go by the sensor model and are the same on every board. The table below is `QcRules`, for a
Plantower sensor. `SensirionQc` holds the rules of the SEN63C and SPS30. The reasons and sources of both are
in [air-quality-checks.md](air-quality-checks.md). Any other model has no rules.

`QcRules.flags(rows)` returns one `QcFlags` bitmask per `QcRow` and never changes a value
([#91](https://github.com/walkthru-earth/opensensor-space-mobile/issues/91)). `LiveQc` runs the rules of the sensor the hero shows (`LiveReading.airNow`). For a Plantower sensor it
keeps a rolling window of the last 40 valid LIVE samples per particle sensor. LIVE is the same row the board
queues for storage, so the window gives the checks their neighbours. A sample read again (the same
`seq`) joins once, and a new device or thing starts new windows. The Sensirion rules judge one sample alone. `TodayController` feeds
the flags of the newest sample to `NowReading`. A spike needs the row after it, so the newest live
sample is never a spike. The indexer and the daily builder store the flags beside the values, and
History and Discover show them, see
[Stored row checks](history-pipeline.md#stored-row-checks-91).

| Bit | Flag | Rule |
| --- | --- | --- |
| 1 | `PM25_ABOVE_PM10` | PM2.5 above PM10 by more than 1 µg/m³, the rounding of two whole µg/m³ values |
| 2 | `FLATLINE` | All particle count bins unchanged for 30 or more neighbouring rows |
| 4 | `SPIKE` | One row steps away from both neighbours by more than 20 µg/m³ and 20 percent (twice the PMS5003 datasheet consistency), with no count bin moving the same way by half the relative mass change |
| 8 | `HIGH_HUMIDITY` | RH above 85 percent, only on boards with RH |

Rows are neighbours when the later one comes at most three median steps after the earlier one.
A longer step, a repeated time or a time going back ends a flatline run and clears a spike. A missing
measurement is `NaN` or null counts, and the check that needs it does nothing. The bit values are
part of the derived tier format, so a bit is never reused or renumbered. Bits 16 (`FAN_SPEED`) and 32
(`HUMIDITY_ABOVE_RECOMMENDED`) come from `SensirionQc` only.

## Rules that keep the modules honest

- **Pure modules receive plain records, never entities.** `ArchivedFile.toRecord()` gives an `ArchiveRecord`, and `HistoryIndexer` wraps `ArchiveIndexRepair`, which reads each file with `ParquetIndexer`. Room's KSP also refuses an entity implementing an interface from another module ([lessons](lessons-learned.md#build--tooling)).
- **A new sensor is data in its board template**, not code. `Metrics.of` (`:core:history`) builds its metrics from the template's datastreams, and `MetricCatalog` holds them. Only a derived metric or a row check needs code, in a sensor family. See [your-first-board.md](your-first-board.md) and [history-pipeline.md](history-pipeline.md#metric-registry).
- **A new analysis is a pure object in `:core:history`** with a test over the real fixtures, fed by `:app` from Room/files. Never a query inside a composable.
- **A new transport is a `LinkDriver`** behind `TransportFactory` and one `LinkSession`. The session, engine and archive do not change ([transports.md](transports.md)).
- **Transport work never lives in a composable or Activity**. Manager-owned controllers keep session/sync state through rotation and navigation. Opening another device selects another controller without closing existing connections.
- **No native Parquet codec.** `:core:parquet` decodes UNCOMPRESSED, LZ4_RAW, SNAPPY, GZIP and ZSTD on every platform. LZ4_RAW, SNAPPY and ZSTD are decoded in common Kotlin, ZSTD for reading only. iOS inflates GZIP with the system zlib, the browser with our own Kotlin decoder.

## Concurrent collection and ownership

`DeviceFacade` owns collection intent and UI projections. Its shared `CollectionController`
owns active retries and leases. `DeviceLinkOwner` serializes physical connection changes,
manual commands and idle reconnect, and publishes live readings, manifest, controls and events. Address-bound ViewModels observe only that controller. The manager
publishes device snapshots for My devices and notifications. `AutoSyncRunner` visits up to two devices
concurrently, and a shared `CollectionBudget` also caps active interactive and worker transfers together
at two. `CollectionAdmission` atomically prevents worker and interactive collections from
overlapping, including preparation, waiting and cleanup. Per-device reservation is atomic
with command admission. This is a conservative software policy, **not a measured Android BLE connection limit**.

A worker claims its controller with its WorkManager run ID. An existing session or reconnect for
that device prevents a background claim. A connection to another device does not. Interactive
reconnect, sync and device commands cannot hijack a worker-owned controller, and UI configuration
controls treat worker ownership as busy. Once `info` is verified, `DeviceIdentityClaims`
prevents two endpoint aliases from owning the same full hardware ID. Session close cancels and
joins the transfer before closing the pipe and releasing its identity claim. Reconnect, cancellation
and progress remain per device. Worker cancellation closes only that run's sessions.

The proto 3 firmware has one logical file handle per BLE connection and per LAN peer.
Android still prevents endpoint aliases from concurrently claiming one physical device on
the same phone. This phone policy is separate from firmware's independent peer handles.
The owner contract is the firmware's [`ble-sync-protocol.md`](https://github.com/walkthru-earth/opensensor-space-firmware/blob/main/docs/shared/ble-sync-protocol.md).

The archive's one `DeviceCoordinator` (`core/sync`), through its writer lease in `SyncEngine`, serializes the entire OPEN/read/verify/commit/index/CLOSE sequence for
one `(thing, name)`, with cancellable waiters. Different identities transfer independently.
An existing destination must verify against OPENED size/CRC/PAR1 and its recorded SHA-256 before
reuse. A conflict preserves existing bytes and provenance, and a commit refuses to replace a destination.
Reuse returns `alreadyArchived` so background summaries count only newly collected files. Hive
paths remain verbatim. `LanWifiLock` uses owner-specific, idempotently closed leases. The first
active LAN transfer acquires the radio lock and the last releases it. BLE and queued transfers hold
no Wi-Fi lease. On API 31 to 33, mDNS resolution uses one shared resolver queue across foreground and
worker browses.

These rules are covered by host tests (`AutoSyncRunnerTest`, `DeviceOwnershipTest`,
`ConcurrentArchiveTest`, `LanTransferLeasesTest`). Phone evidence is in [status.md](status.md) and
the [CoreS3 bench record](https://github.com/walkthru-earth/opensensor-space-firmware/blob/main/docs/boards/m5stack-cores3/bench-verified.md).

History derives a grouped day once with `DayPass`, producing tiers and daily Parquet.
Both phones sign each derived day with the shared `DeriveSignature` and its one version. Its collection plans use projected thing archive identities rather
than full history rows. iOS persists tiers and enforces the derived quota after building.
The [host benchmark](perf/history-2026-10-11.md) measures allocation on a synthetic corpus,
not phone cold-open latency or a qualified latency improvement.

## Uses → affects (edit here, check there)

| If you change… | It is consumed by… | So re-check… |
| --- | --- | --- |
| `core/protocol/Frames.kt` (opcodes, layouts) | `DeviceSession`, `DemoSensor`, `FrameRecorder`, `DebugScreen` raw box | the firmware contract first (owner), `FrameCodec*Test`, `DemoSensorTest` |
| `DeviceTransport` interface | `BleLinkDriver`, `TcpLinkDriver`, `DemoSensor` (through `TransportLink` on Android, `IosDemo` on iOS), `DeviceSession`, `DeviceLinkOwner` | `TcpLinkDriverTest` loopback, `:core:sync` `SyncEngineTest` |
| `Metrics` and `MetricCatalog` | `Aggregator`, `HistoryDeriver`, `DailyDerivedBuilder`, History picker, charts, Today cards | `AggregationTest`, `HistoryDeriverTest`, Room `metric_bucket` rows (id strings) |
| Room entities | `SyncEngine`, `HistoryIndexer/Deriver/Repository`, ViewModels | a new migration + `core/database/schemas/<n>.json`, `DeriveSignature.VERSION` if tier meaning changed |
| `ParquetWriter` output | `DailyDerivedBuilder`, `tools/validate_parquet_samples.py` | PyArrow + DuckDB oracle run |
| `CollectionState` / `SyncProgress` | facade UI projections, Files, service and worker | `CollectionControllerTest`, facade tests, lease accounting and notification text |
| Manager/controller ownership, transfer budget | address-bound ViewModels, runner, worker, foreground service | `DeviceOwnershipTest`, `AutoSyncRunnerTest`, cancellation and per-device progress |
| `DeviceCoordinator` admission and writer leases / immutable commit | `SyncEngine`, partial resume, janitor, index repair, old file cleanup, archive index and export | `DeviceCoordinatorTest`, `ConcurrentArchiveTest`, `SyncEngineTest`; preserve existing files on conflicts |
| `HistoryStartup` and `HistoryOrchestrator` pass order | janitor, feed block quota, back-fill and its retry and every derive pass on both phones | `HistoryOrchestratorTest`, `AppStartupTest`, `IosArchiveStartupTest`, `HistoryDeriverTest`, `ThingDaysTest` |
| LAN transfer leases / shared mDNS resolver | all interactive and worker LAN transfers | `LanTransferLeasesTest`; phone checks on API 31 to 33 and screen-off LAN |
| `DetailLevel` | every screen's `level.detailed` and `level.developer` gate, Debug destination | `SettingsRepositoryTest` |
