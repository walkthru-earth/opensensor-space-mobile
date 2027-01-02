# Android data layer

Read only the matching concern in repository-root `docs/README.md` before
editing. Core codec and analysis
logic belongs in `:core:*`, and this layer adapts Android BLE, LAN, files, Room and
WorkManager. Each physical connection has one shared `LinkSession`, and `DeviceSession` is
a typed view. `DeviceFacade` routes interactive and worker collection through one
`CollectionController` per address. `DeviceLinkOwner` owns connections, identity, manual
commands and idle reconnect. `DeviceConnectionManager` keeps one process-owned `DeviceFacade` per
BLE endpoint, so a UI selection never closes another device.
The shared `ArchiveCollector` plans and the shared `SyncEngine` downloads through archive ports.

| Change | Owner | Contract / test |
| --- | --- | --- |
| GATT, pairing, frames | `ble/`, `DeviceLinkOwner.kt` | `docs/transports.md`, `docs/protocol-quickref.md`, demo sensor tests (`:core:demo`) |
| TCP, discovery, token, WifiLock | `lan/` | `docs/transports.md`, mDNS addresses only, token from bonded BLE |
| Plan, read windows, resume, archive | `DeviceFacade.kt`, `core/sync/` | `docs/sync-engine.md`, demo sensor faults and CRC/PAR1 verification |
| Worker, foreground lifetime, triggers | `background/` | `docs/background-sync.md`, all triggers enqueue the same worker |
| Index, derived history, Room | `history/`, `local/security/`, `core/database/` | `docs/history-pipeline.md`, `docs/data-model.md` |
| Archive files, sync engine bindings | `archive/`, `sync/` | `docs/sync-engine.md`, `docs/data-model.md` |
| Storage budget and controls | `storage/` | `docs/data-model.md` |
| Thing kinds registry | `di/ThingModule.kt` | `docs/devices-and-discovery.md`, a plain list with no self registration |

- Serialize GATT operations and session requests. A lost chunk or bad
  `READ_END.next_offset` retries from locally verified bytes. Never trust a
  device-reported offset over received bytes. Keep read windows measured.
- No user-facing sentences here. Snackbar events carry a `DeviceMessage` code with typed
  arguments (`DeviceMessage.kt` in `:core:sync`), and `:ui:strings` maps it to words. Exception text and
  protocol detail go to the log or a Developer-level field only.
- No secret is logged. `SET_CONFIG` is recorded as opcode only. Pairing and
  state-changing calls need the explicit paths and confirmations in root
  `AGENTS.md`. `DeviceSession.rawCommand` refuses `REBOOT`, `SET_CONFIG` and `SET_TIME`.
- Forget and connect exclude each other. `DeviceLinkOwner.tryBeginForget` takes the command slot
  and sets `forgetting` under one `stateLock`, and `endForget` clears both, so `connect` refuses
  (returns false, reports Busy) while a forget or a collection holds the device. An accepted
  connect clears the last failure and counts in `connectsRunning` until its job ends.
  `connectFailure` is that failure as recorded, without the `connectionState` lag.
  `forget(address, quiet)` returns false when another command held the device or a newer connect
  took the link, and a quiet try reports nothing, so a retrying caller tells the user once.
- The clock check (`synchronizeClockQuietly`, through `synchronizeClockOnce`), the quiet token
  fetch, `enableLanOnce` after GET_CONFIG (skipped at the Developer level, read through the
  injected `DeveloperLevel`) and the read only `lastBleDropOnce` report to diagnostics only. A failed LAN connect falls back to BLE
  silently. `DeviceMessage` has no code for the clock, the LAN fallback or a token renewal. Keep them silent.
- Plaintext LAN tokens stay in the data layer. DAO rows carry ciphertext, and only
  `LanCredentialStore` decrypts, when a LAN transport is built.
- Wrap suspend calls in `suspendRunCatching`, never `runCatching`.
  Inject dispatchers, `@ApplicationScope`, `WallClock` and `MonotonicTime`
  (`data/coroutines/`, `data/di/CoroutinesModule.kt`). Commands and collection reservations
  check and set under the link owner's lock. `CollectionAdmission` atomically excludes
  interactive and worker collections process-wide. `CollectionBudget` shares two transfer
  permits across both. Ownership remains held through cleanup.
- Interactive PROCESS leases start the `connectedDevice` foreground service from the tap,
  with `dataSync` as the permission fallback. They cover preparation, retry waiting and
  finalization. Active retries belong to `CollectionController`, idle reconnect to the link owner.
  Workers use their own `dataSync` foreground notification or bounded ordinary job, never
  a second app service. Each attempt has an eight-minute deadline including preparation and
  finalization. `SyncWorker.notificationIdFor` derives a stable ID from the WorkRequest.
  Workers do not pair or scan. LAN WIFI leases cover LIST/PLAN, transfer and finalization
  after a permit is acquired, and are released in `finally`.
- Network use outside BLE and LAN is the anonymous, read-only GETs of the discover feed, the
  basemap and a board template by its footer href, and the two requests to the desk of Walkthru.Earth that get a
  sensor its place (`data/di/PlaceModule.kt`, `docs/devices-and-discovery.md`). The phone uploads no readings and no files. No other remote call belongs in this layer.
- Preserve immutable Hive paths and thing epochs. `:core:database` keeps every Room migration
  from schema 1 to `AppDatabase.version`, with the exported schemas in `core/database/schemas/`.
  `ThingSourceMigrationTest`, `ThingPlaceMigrationTest` and `Migration7To8Test` cover the steps, the last one to version 9 included. There is no
  destructive fallback, `sensor_installation` cannot be made again.
- Work that no screen started asks `DatabaseGate` before it reads Room (`tryOpen` in a worker, receiver or
  service, `awaitOpen` at app start). Every DAO comes from `GatedDaos`, so a failed read brings the message by
  itself, and a failed write only throws to its caller. A ViewModel wraps a suspend DAO call in `DatabaseGate.attempt`.
