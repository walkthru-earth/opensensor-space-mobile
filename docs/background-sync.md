# Background sync, WorkManager, the foreground notification, WifiLock

**Scope:** everything that must outlive the screen. That is periodic Auto-sync (**Sync by itself** on the screen), collection from several devices, the foreground protection of a user run and of a worker, the Wi-Fi lock, and the **triggers** that start a run before the period is up (companion presence, the advert flags, Wi-Fi arrival). The first part is Android, then comes [iOS](#ios-auto-sync).
**Code:** the shared decision logic in `core/sync` commonMain `data/background/BackgroundSync.kt` (`BackgroundSyncRunner`, `BackgroundSyncPolicy`), which Android calls `AutoSyncRunner` through the typealiases in `AutoSyncRunner.kt`. Android `data/background/AutoSyncScheduler.kt`, `SyncWorker.kt`, `AppAutoSyncGateway.kt`, `SyncForegroundService.kt`, `SyncNotifications.kt`, `data/DeviceConnectionManager.kt`, `DeviceFacade.kt`, `DeviceLinkOwner.kt`, `CollectionAdmission.kt`, `DeviceIdentityClaims.kt`. The triggers are `CompanionPresence.kt` + `CompanionPresenceService.kt`, `AdvertFlagScan.kt` (+ `AdvertScanReceiver`), `SyncTriggers.kt` (+ `WifiArrivalReceiver`, `BootReceiver`, `SyncTrigger`). Also `core/protocol/.../Advertisement.kt`, `data/lan/LanWifiLock.kt`, `LanDiscovery.kt`, `LanDiscoveryState.kt`, `ui/permissions/NotificationPermission.kt` and `AndroidManifest.xml` (services, receivers, `REQUEST_COMPANION_*`, `SystemForegroundService` merge, `WorkManagerInitializer` removal).
**Tests:** `AutoSyncRunnerTest` (links, per-device ownership, bounded parallel collection, cancellation, "nothing new", `lanOnly`) over the demo sensor, `DeviceOwnershipTest`, `ConcurrentArchiveTest`, `LanTransferLeasesTest`, `AdvertisementTest` (advertising payload bytes). `SyncWorkerBudgetTest`, `SyncWorkerTargetTest`, `SyncServiceOwnershipTest`, `AndroidKeepAliveTest` and facade tests cover deadlines, the follow-up after a cut collection, stop mapping, command generations and lease accounting. These are host tests. WorkManager, OS service and radio behavior still need a phone.
**Design and evidence:** [`../opensensor-space-firmware/docs/shared/background-sync-triggers.md`](../../opensensor-space-firmware/docs/shared/background-sync-triggers.md) (why these triggers, what Android does, what to measure) and the contract [`../opensensor-space-firmware/docs/shared/ble-sync-protocol.md`](../../opensensor-space-firmware/docs/shared/ble-sync-protocol.md). Phone evidence is in the [CoreS3 bench record](../../opensensor-space-firmware/docs/boards/m5stack-cores3/bench-verified.md) and [status.md](status.md). The advertising-flag wake has one recorded phone run. Companion presence, Wi-Fi arrival and simultaneous multi-device collection are host-tested only.
**Related:** [transports.md](transports.md), [sync-engine.md](sync-engine.md).

## Rule

**Unattended work runs in WorkManager with a `dataSync` foreground notification. A sync the user starts
runs under `SyncForegroundService`. Never a bare thread.** No `Thread`, no
`GlobalScope`, no alarm, no sticky service, no CPU wake lock. The one sanctioned `WAKE_LOCK` use is
the `WifiManager.WifiLock` below.

While the database cannot open, no background run starts, since nothing could record its files. `SyncWorker`,
`DeriveWorker`, `CompanionPresenceService`, the Wi-Fi and advert receivers and the iOS `BackgroundSyncBridge` each
try `DatabaseGate.tryOpen` once, then end with no link, no notification and no retry. The periodic schedule stays,
so the next period tries again. On iOS the saved sensors stay unread, so `sensorOpened` also refuses every link.

## Who starts what

```mermaid
flowchart TD
  SW["known_device.autoSync on (any row)"] --> P["PeriodicWorkRequest 15 min · KEEP<br/>battery not low · backoff exp 5 min (the floor)"]
  M2["Home › Collect from all N devices"] --> O2["OneTimeWorkRequest expedited · KEEP auto-sync-collect-all<br/>KEY_ALL_KNOWN"]
  T1["CDM: device came into BLE range<br/>CompanionPresenceService"] --> O3["OneTimeWorkRequest expedited · KEEP auto-sync-trigger-address<br/>KEY_THING + KEY_TRIGGER"]
  T2["Bluetooth controller, device advertises new_files / no_utc<br/>AdvertScanReceiver"] --> O3
  T3["phone joined Wi-Fi<br/>WifiArrivalReceiver"] --> O4["OneTimeWorkRequest expedited · KEEP auto-sync-trigger-all<br/>KEY_TRIGGER + KEY_LAN_ONLY"]
  P --> W[SyncWorker]
  O2 --> W
  O3 --> W
  O4 --> W
  W --> F["setForeground(run notification ID, dataSync)<br/>may be refused in background → plain job"]
  W --> R[AutoSyncRunner.run]
  R --> L["browse mDNS ≤ 10 s once for all things"]
  L --> D{up to two devices per run}
  D --> LAN["LAN if thing found AND token"]
  D --> BLE["BLE by address if bonded<br/>15 s, allowBonding=false"]
  LAN -- unavailable or failed --> BLE
  LAN -- authenticated --> C["manager → device controller<br/>run-owned session"]
  BLE --> C
  C --> B["shared CollectionBudget<br/>two active transfers across all runs + UI"]
  B --> S["CollectionController → ArchiveCollector → SyncEngine<br/>touched-day derive, charging backfill for the rest"]
  S --> N["summary notification only if new files or failures"]
```

## Triggers, starting a run before the period is up

The 15-minute periodic request is the **floor**. Three sources enqueue expedited one-time
`SyncWorker` requests with `KEEP` and `KEY_TRIGGER`. Presence/advertisement work is unique per device
(`auto-sync-trigger-<address>`), so a pending request for one device does not swallow an event of another.
Wi-Fi arrival uses `auto-sync-trigger-all` for a run over all Auto-sync devices, LAN only. Every enqueue
checks its unique name first and returns `ALREADY_QUEUED` instead of claiming a run that `KEEP` drops.

| Trigger | Mechanism | Fires when | Needs from the device |
| --- | --- | --- | --- |
| **Wake when nearby** (`SyncTrigger.PRESENCE`) | Companion Device Manager. Device screen › Auto-sync › *Set up wake when nearby* → `CompanionDeviceManager.associate` with a `BluetoothLeDeviceFilter` on the logger's **address**, single-device, one system confirm dialog (the logger must be advertising, so a BLE session is dropped for it and restored. LAN stays). The association id is saved first. Then `startObservingDevicePresence` (`ObservingDevicePresenceRequest` on API 36, address string on 31–35). The system binds `CompanionPresenceService`. `EVENT_BLE_APPEARED` / `onDeviceAppeared` → `syncNow(address, PRESENCE)` if the device's Auto-sync switch is on and its association id is saved, so an association the system still holds after *Turn off* starts nothing. A logger already in range appears as soon as it is observed, so its row must be there by then. An id that cannot be saved is disassociated and never observed. Disappeared → nothing. Association id in `known_device.companionAssociationId`. *Turn off* or *Forget* disassociates. | The logger comes into BLE range (once per arrival. AOSP scans `SCAN_MODE_LOW_POWER`, `FIRST_MATCH \| MATCH_LOST`, MAC filter, and calls it gone about 10 s after the last report). | A stable public address, the CoreS3 default. |
| **Advertising flags** (`SyncTrigger.ADVERTISEMENT`) | `AdvertFlagScan` calls `BluetoothLeScanner.startScan(filters, LOW_POWER + FIRST_MATCH \| MATCH_LOST, PendingIntent)` with two offloaded filters per **bonded** Auto-sync device, `deviceAddress` AND `serviceData(SERVICE, [0, flag], mask [0, flag])` for `new_files` and for `no_utc`. `AdvertScanReceiver` decodes `Advertisement`, skips when `changeKey` (`boot16:fin:flags`) equals the last run's or within 5 min, else `syncNow(address, ADVERTISEMENT)`. Registered at process start and re-armed by every periodic run, since a Bluetooth toggle drops it. Unregistered when no bonded Auto-sync device exists. Re-registration is serialized and shares `ScanStartBudget` with discovery. A denied start retains the current registration and leaves one start slot for discovery. Needs `isOffloadedFilteringSupported()`, otherwise it is absent, with a log line. | The **device** decides. It sets `new_files` when a file finalizes and clears it after a `LIST`. It sets `no_utc` while it has no UTC anchor (reboot). | The advertising service data payload (`Advertisement`). |
| **Wi-Fi arrival** (`SyncTrigger.WIFI`) | `SyncTriggers` calls `ConnectivityManager.registerNetworkCallback(NetworkRequest{TRANSPORT_WIFI}, PendingIntent)` → `WifiArrivalReceiver` → `syncOnTrigger(WIFI, lanOnly = true)` when ≥ 1 Auto-sync device has a LAN token, throttled to one start per 10 min (the callback also fires at registration when already on Wi-Fi). `lanOnly` keeps Bluetooth out of a run that says nothing about range. Re-registered at every process start (it survives process death but not a reboot, so `BootReceiver` starts the process). | The phone joins any Wi-Fi network (reading the SSID needs location, so "home" is unknown. A miss costs one 10 s mDNS browse). | Nothing. |

**Exemptions that come with CDM** (AOSP `CompanionExemptionProcessor`, *while an associated device is present*). `REQUEST_COMPANION_RUN_IN_BACKGROUND` → permanent power-save allowlist. `REQUEST_COMPANION_USE_DATA_IN_BACKGROUND` → background data allowed, which covers the background network restriction that closes LAN sockets after screen-off. `REQUEST_COMPANION_START_FOREGROUND_SERVICES_FROM_BACKGROUND` → the worker's `setForeground` should stop being refused. All normal permissions, no location. Whether they hold on an OEM ROM is not verified on a phone.

Both receivers that use `goAsync()` (`WifiArrivalReceiver`, `AdvertScanReceiver`) run their work in
the injected `@ApplicationScope` (a `SupervisorJob` with a logging exception handler) through
`launchReceiverWork`, bounded by `withTimeout(9 s)` below the system's 10 s allowance, and call
`PendingResult.finish()` on every path. A failure is logged by class name and never cancels other
work in the scope.

## Scheduling (`AutoSyncScheduler`)

| Request | Details |
| --- | --- |
| Periodic | Unique name, `KEEP`, **15 min** (`PeriodicWorkRequest.MIN_PERIODIC_INTERVAL_MILLIS`, Android picks the moment, later under Doze). Exists exactly while ≥ 1 `known_device.autoSync` row is on (the scheduler observes the count, and the switch only flips the row) and is cancelled when the last goes off. The only constraint is **battery not low**. There is no network constraint, because the BLE path needs no network. |
| Collect all / one device | `OneTimeWorkRequest`, `setExpedited(RUN_AS_NON_EXPEDITED_WORK_REQUEST)`, `KEEP`. `auto-sync-collect-all` with `KEY_ALL_KNOWN` for all. `AutoSyncScheduler.syncNow` with `SyncTrigger.MANUAL` names `auto-sync-now-<address>` with `KEY_THING` (a `ThingId` key, `ble:<address>`) for one device, and no screen calls it. Every per-device request also carries the tag `auto-sync-device-<address>`. A `KEY_THING` the worker cannot read as a Bluetooth `ThingId` skips the run, so a one-device request never widens to every device (`SyncWorker.dispatch`, `SyncWorkerTargetTest`). Expedited work may carry network/storage constraints only → no battery rule. |
| Triggered | The names above, `KEEP`, with input `KEY_TRIGGER` and `KEY_THING` or `KEY_LAN_ONLY`. Workers may overlap. A device that another run holds is skipped, and the others go on. |
| Retry | `Result.retry()` with exponential backoff from 5 min, at most `MAX_RETRIES` 2 per period, **only** for transient conditions (a link exception, or a transfer that broke before every planned file had an outcome, `BackgroundSyncResult.incomplete`). Not reachable is not an error. It gives one log line and waits for the next period. Per-file failures are not retried inside the period. |

## Decision logic (`BackgroundSyncRunner`)

- **Which devices.** The rows with Auto-sync on. A run for one device (`onlyAddress`, from presence or an
  advert) takes that device. Collect all (`allKnown`) takes every known device, the last connected first.
- **Links** (`BackgroundSyncPolicy.linksFor`). One mDNS browse per run (`LAN_BROWSE_MS` 10 s), which ends
  early once every wanted thing is found. Each service is matched by its TXT `thash` against every known
  Thing and then narrowed to the wanted ones (`LanServiceMatch.matchWanted`). LAN comes first when the
  thing is found **and** a token is stored. BLE follows, also after a failed LAN connect, **only if
  bonded**. It connects straight to the stored address, with no scan, in 15 s
  (`BACKGROUND_BLE_CONNECT_MS`) and with `allowBonding = false`. `lanOnly` (the Wi-Fi trigger) leaves BLE
  out. So does a sensor whose identity bonded Bluetooth refused (`refusedOverBluetooth`), until a connection
  over Bluetooth is accepted or Collect all asks again. A new hardware ID seen over LAN is a skip, so BLE
  follows and decides. Nothing keeps a browse result between runs, so a board the browse missed syncs over its bond
  (`BackgroundSyncRunnerTest`).
- **Wi-Fi gate.** `AppAutoSyncGateway.browseLan` returns empty when no Wi-Fi network is up, so the browse
  never runs for nothing. It checks the active network, then probes for up to 1 s. A LAN without internet
  counts. On API 31 to 33 all browses share one `LegacyResolver` queue
  ([transports.md](transports.md#nsdmanager-two-code-paths)).
- **Two at a time.** A run tries up to two devices at once (`MAX_CONCURRENT_DEVICES`), with LAN then BLE
  in turn for each. `CollectionBudget` caps active transfers at two across every worker and user run
  together. Two is a careful choice, not a hardware limit, and simultaneous runs on real devices are not
  verified.
- **The user comes first.** `CollectionAdmission` refuses every worker collection while any user
  collection is active, waits and cleanup included, and a user start while a worker collects. An idle
  open session blocks only its own device. The device owner checks again before each link. A background
  run never stops a user run. The Files screen shows a worker that holds the device
  (`DeviceFacade.ownership == BACKGROUND`), and Collect all is off app-wide while anything runs
  (`observeAnyActive()`, `anyCollectionActive`).
- **One owner per board.** After INFO a claim on the full `info.dev` stops two addresses from holding one
  board (`DeviceIdentityClaims`). A worker closes only its own session.
- **Files.** Two runs never write one file, see
  [concurrent archive safety](sync-engine.md#concurrent-archive-safety). Copies already on the phone do not
  count as new in the summary.
- **Never** pairs, scans, or takes over another owner's session.
- **Derive.** `deriveAfterSync(start)` runs after a run that brought files and rebuilds only the days those
  files touch. Other stale days wait for `DeriveWorker` (unique `history-derive-backfill`, while charging),
  which runs the full `deriveStale()`. Every derive is one `HistoryOrchestrator.derivePass`, so derives
  run one at a time.

## Foreground work

| Path | Mechanism |
| --- | --- |
| User-started transfer | `SyncForegroundService` (`connectedDevice`, or `dataSync` when Android refuses that for a missing permission), started by a controller **while the app is in the foreground** (API 31+ start rule). It owns no logic and aggregates manager snapshots for active interactive transfers/reconnects into one ongoing notification (files, bytes, progress, and one device's reconnect message only when it is the sole active device). **Stop** and API 35+ timeout cancel interactive transfers/reconnects across controllers, leaving workers to their own cancel actions. Updates are paced at `NOTIFY_INTERVAL_MS` 1 s and skipped while the screen is off (`ShadePacing.postPaced`). The final state always posts. Lifetime follows only PROCESS leases, including preparation, retries and finalization. Stop calls `controller.stop(USER)` even while leased, and a timeout calls `controller.stop(FGS_TIMEOUT)`. A refused or destroyed service tells only the runs it protected. |
| Worker | `setForeground(ForegroundInfo(runNotificationId, …, FOREGROUND_SERVICE_TYPE_DATA_SYNC))` with the same `SyncNotifications.progress`. Each worker has its own notification ID, derived from the WorkRequest id (`SyncWorker.notificationIdFor`, at or above 10 000 so it never collides with the fixed IDs), so a retry or a restarted process reuses it, and its own WorkManager cancel intent. It aggregates only controllers whose `backgroundOwner` equals that run ID. Its Stop cancels that run's device jobs. `ForegroundServiceStartNotAllowedException` (app in background) → log one line, continue as a plain job. With notifications permission a progress notification can still be posted. With a companion association and the device present, `REQUEST_COMPANION_START_FOREGROUND_SERVICES_FROM_BACKGROUND` should make the refusal go away, unverified. |
| Manifest | WorkManager's `SystemForegroundService` merged with `foregroundServiceType="dataSync"` (`tools:node="merge"`), or Android 14+ throws. The default `WorkManagerInitializer` removed from `InitializationProvider` because of the Hilt worker factory. |
| Notifications | Channels `sync_progress` and `sync_summary`. `FOREGROUND_ID` is 1001 and `SUMMARY_ID` is 1003. Summary appears only when something arrived or failed, with a device count for several sources. `POST_NOTIFICATIONS` is requested on the first Sync tap / Auto-sync switch-on (API 33+). Denial hides ordinary progress/summary notifications. |

The service exists because Android's background network restriction closes the app's live TCP
sockets shortly after screen-off. The companion exemption above covers the same restriction for
the whole time the logger is present, and the service covers a transfer without it.

## Wi-Fi lock (`LanWifiLock`)

One shared `WifiManager.WifiLock` has a separate `acquireLease()` owner for each active LAN transfer,
interactive and worker alike through `CollectionController`. The lease is acquired after the shared
transfer permit in LAN LIST/PLAN, transfer and finalization states, and closed in `finally`. The first owner acquires the
radio lock. The last releases it. Closing a lease twice cannot release another transfer's lock,
and a failed acquisition creates no owner. BLE, transfers waiting for a permit, and idle links
hold no lease. The accounting is host-tested, and the lock with several transfers is not yet
measured on a phone. Mode `WIFI_MODE_FULL_HIGH_PERF` on every API
on purpose. On API 31 to 33 it is active with the screen off, while `FULL_LOW_LATENCY` is only active
with the screen **on** and the app in the foreground (AOSP `WifiLockManager` checks
`IMPORTANCE_FOREGROUND`, and a `dataSync` service does not count). On API 34+ the framework turns
HIGH_PERF into LOW_LATENCY anyway (`high_perf_lock_deprecated`). **So on Android
14+ this lock does not protect a screen-off LAN sync.** The automatic resume does
([sync-engine.md](sync-engine.md#resume-after-a-lost-link)).

## OEM battery killers

The test phone is a **OnePlus 7 Pro**. OxygenOS/ColorOS are the worst on dontkillmyapp.com.
"Don't optimize" is often not enough. It may need "Allow background activity" and exclusion from
deep-optimization / sleep-standby lists. A swiped-away app may still be killed. WorkManager survives
(re-scheduled), a bare thread would not. **Nothing measured yet**, see [status.md](status.md#open-phone-runs).

## iOS Auto-sync

Host and simulator evidence only. Phone runs are recorded in [status.md](status.md).

**Code:** `ios/App/BackgroundSync.swift` (`AutoSync`, the OS side), `AppDelegate.swift`
(`AppServices` owns the adapters, so a launch without a screen works), the Auto-sync extensions in
`BluetoothCompanion.swift` and `LanDiscovery.swift`, `ios/shared/.../AutoSync.kt`
(`AutoSyncSettings`, `BackgroundSyncBridge`, `BackgroundSteps`), `AutoSyncSwitch.kt` (the lead of the Device section, over the shared `AutoSyncCard` of
`:feature:device` that Android shows too), and the shared
`BackgroundSyncRunner` and `BackgroundSyncPolicy` in `:core:sync`.
**Tests:** `AutoSyncTest` (switch store, due rules, the bridge over fake Swift ports, step mapping, the cancelled step link rule),
`BackgroundSyncRunnerTest` in `:core:sync`. The Swift scheduler, wakes and notifications are phone only.

| Piece | iOS behaviour |
| --- | --- |
| Switch | Per known sensor, first in its Device section, off by default. Turning it on asks for notifications only while iOS never asked. The switch stays on whatever the answer. Forget turns it off. Stored in UserDefaults `devices.autosync.v1`, peripheral ids, last run and wake times and whether Bluetooth refused the board |
| Scheduled run | One `BGProcessingTask` (`space.opensensor.app.autosync`), no network or power requirement, earliest begin one policy period ahead. Nothing is scheduled while every switch is off. The shared runner picks the due sensors and tries Wi-Fi first when the thing was browsed with saved access, then the bonded peripheral |
| Retry | Only a step that ran to the end with no error counts as a run. A lost or broken step stays due, so when the shared policy asks for a retry the next request after its backoff runs it again, up to the retry bound, then the normal period. A Wi-Fi connect or access failure is a skip, so the runner goes on to the paired Bluetooth link, as on Android |
| Bluetooth wake | On leaving the screen, and after each run, sensors that are due and were not woken within the period get a pending connect with state restoration (`space.opensensor.app.central`). iOS completes it near the sensor, even after ending the app, and the run takes that sensor under a background time lease. Every wake is recorded before its run, whatever comes of it, and the woken sensor is never armed again inside its own run. So a sensor in range whose steps keep skipping wakes the app at most once a period (`AutoSyncSettings.armable`). A sensor that Bluetooth refused gets no pending connect |
| Bluetooth rule | Only saved peripheral identifiers, never a scan. iOS shows no pairing prompt off screen, so a lost bond fails the step. A link the user holds is never taken. A step may use an idle link the user opened, and a cancelled or expired step closes only a link it opened, or any link off screen (`BackgroundSteps.cancelClosesLink`). A step runs the same automatic steps as any connection, so it can send `SET_TIME`, `GET_TOKEN` and `lan.on=1` ([transports.md](transports.md#automatic-wi-fi-sync-and-token)). It sends no other request that changes the sensor |
| Continued task | Only a Collect all pass uses one. No screen offers a background sync of one sensor. iOS 26 and later submit one `BGContinuedProcessingTaskRequest` per pass, with strategy `fail` under a unique `space.opensensor.app.sync.<uuid>` id. iOS shows its progress (steps done of steps planned) and Cancel, which ends the pass and the step in flight. When iOS refuses the task, or on iOS 18, the pass ends when the app leaves the screen, and the step in flight goes on under its background time lease. A task ends once, whether the pass or its expiry comes first, and an expiry cancels only its own pass |
| Collect all | One sensor at a time through the shared controller. A user action stops the pass only for a sensor the pass holds or still plans, or a Bluetooth open while a Bluetooth step runs (`DevicesBridge.userFirst`). An action on another sensor leaves it going. On iOS 26 and later a pass counts as continuing in the background only once iOS launched its continued task. Until then, and after a refusal or a timeout, each step holds its run's background time |
| Interrupted run | A run iOS stops off screen is kept, with the existing paused notice. When the app is active again it starts once, after the open sensor page reconnects. It stays queued until a transport accepts it, so a run still cleaning up or a busy link only delays it. A page reopened over Bluetooth for another sensor keeps Bluetooth, so the Bluetooth resume is dropped (`LivePage.letsResumeUseBluetooth`) and its saved files stay. An interrupted Collect all step resumes as a plain sync. Forget drops it |
| Pending requests | Turning a switch on or leaving the screen schedules the `BGProcessingTask` only when no request is pending, so a waiting request keeps its earliest begin |
| Radio off and on | Pending connects are released when Bluetooth turns off and armed again when it is back on, so a wake near the sensor still arrives |
| Summary | One notification, replaced by the next, only when there are new files or failures. Words come from the shared catalogue, so Arabic follows the app language. Tapping it opens My devices. No ids or tokens in it |
| Logs | `Logger` category `autosync`, the runner's lines marked private |

Phone checks still owed, to be recorded in [status.md](status.md), are iPhone locked, in Low Power Mode,
after iOS ends the app, restoration wake near the logger, the iOS 26 Collect all continued task with Cancel,
and the iOS 18 fallback.

## Uses → affects

| Edit… | Affects… |
| --- | --- |
| `BackgroundSyncPolicy.linksFor` | link order for the worker **and** Collect all, `AutoSyncRunnerTest` and `BackgroundSyncRunnerTest` |
| `AutoSyncGateway` interface | `AppAutoSyncGateway` (Android) and the test fake |
| Controller ownership / `CollectionBudget` | interactive and worker transfers, `DeviceOwnershipTest`, `AutoSyncRunnerTest` |
| Worker owner and notification IDs | run-scoped progress/cancel. Worker/interactive exclusion is host-tested, OS notifications and quota need a phone check |
| `DeviceCoordinator` / immutable commit | `SyncEngine`, partial resume and summaries, `DeviceCoordinatorTest`, `ConcurrentArchiveTest`, `SyncEngineTest` |
| `SyncNotifications.progress` text | both the service and the worker (same notification) |
| `known_device.autoSync` column | scheduler's observed count. Enrollment writes identity columns only through `recordConnection`, never the switch ([lesson](lessons-learned.md#room--data)), `DeviceFacadeTest` |
| `SyncForegroundService` start point | must remain a foreground-app moment (`CollectionController.start` PROCESS lease), else API 31+ refuses |
| `LanWifiLock.acquireLease` | each controller's lease cleanup, `LanTransferLeasesTest`. The last owner releases, never over BLE or idle |
| Shared legacy mDNS resolver | foreground and overlapping worker browses, API 31–33 phone check |
| `Advertisement` layout | mirror of the firmware contract (`ble-sync-protocol.md`, "Advertising payload"). Change there first, then `AdvertFlagScan` filter bytes and `AdvertisementTest` |
| `SyncTrigger` enum | `AutoSyncScheduler.syncNow/syncOnTrigger`, `SyncWorker` log line, the periodic-run detection that re-arms the flag scan |
| `companionAssociationId` column | `CompanionPresence.observe` at start, `forget()` disassociation, Device screen "wake when nearby" line |

## Android worker runtime budget (#74)

Each attempt has an eight-minute deadline covering foreground setup,
discovery, collection, scan rearming, history derivation and summary. Collection gets all of it but
the last minute (`SyncWorker.FOLLOW_UP_RESERVE_MS`). Every collection is followed up, also one that the
deadline or a runner failure cut (`runAttempt`, `boundedRunThenFollowUp`,
[#59](https://github.com/walkthru-earth/opensensor-space-mobile/issues/59)). First the summary is
posted. It cannot suspend, so it goes out even when cleanup after the cut used the whole minute. In
the rest of that minute the follow-up rearms the flag scan after a periodic run and then derives the
touched days. A cut collection has no report, so the worker counts from `RunTally`. Each device result
reaches it as the gateway returns it (`workerRunGateway`), and a device cut mid transfer hands over the
files it verified before the stop through `DeviceFacade.syncInBackground`'s `onCancelled`, read only
after its cleanup. When the derive does not finish and the run saved files, the worker queues the
charging backfill (`DeriveBackfill`), which rebuilds every stale day. Such a run still ends by its
report, success unless a failure was transient, because a retry would sync again and still not
rebuild those days. A backfill asked for while one runs waits behind it (`APPEND_OR_REPLACE`), because
the running pass may have read the index before the new files. One asked for while another has not
started yet is dropped, since that one reads the index when it starts. A WorkManager stop (quota, the
user's Stop) cancels the attempt and is not retried here. Before the cancellation leaves the worker,
it posts the summary of what was saved and queues the backfill, both without waiting on the stopped
work. Cancellation propagates, with cleanup joined before the job returns. PROCESS comes from this worker's own `setForeground`
or its bounded ordinary job, never a second app service. Android 16 may stop it earlier for job
quota. Foreground work does not exempt it. User cancellation maps to USER, foreground timeout
to FGS_TIMEOUT, and quota or the local deadline to SYSTEM.

The sources are the official [long-running worker guide](https://developer.android.com/develop/background-work/background-tasks/persistent/how-to/long-running),
[Android 16 quota changes](https://developer.android.com/about/versions/16/behavior-changes-all),
[CoroutineWorker execution limit](https://developer.android.com/reference/androidx/work/CoroutineWorker),
and [WorkManager release notes](https://developer.android.com/jetpack/androidx/releases/work).
Host tests verify accounting and cancellation. Android quota and radio behavior still need a phone run.
