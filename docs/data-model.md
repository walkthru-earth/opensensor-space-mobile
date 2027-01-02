# Data model, Room, DataStore, files on disk, backup

**Scope:** what the phone stores, where, and how it moves between phones. Not how it is computed (see history-pipeline) or fetched (see sync-engine).
**Code:** `core/database` commonMain `data/local/database/AppDatabase.kt`, `KnownDevice.kt`, `ThingEpoch.kt`, `SensorInstallation.kt`, `ArchivedFile.kt`, `History.kt`, `ListCursor.kt`, `ThingSource.kt`, `ThingPlace.kt`, `PrunedFile.kt`; `data/local/di/DatabaseModule.kt` (`opensensor.db`); `core/database/schemas/space.opensensor.data.local.database.AppDatabase/` (one JSON per version); `core/sync` commonMain `data/DeviceContinuityPolicy.kt`; `core/settings` `SettingsKeys.kt`, `SettingsRepository.kt`; `data/settings/AppSettings.kt`, `DiscoverStore.kt`; `data/sync/FileArchive.kt`; `core/history` `DerivedStore.kt`; `res/xml/data_extraction_rules.xml`.
**Related:** [sync-engine.md](sync-engine.md) (who writes `archived_file`), [history-pipeline.md](history-pipeline.md) (who writes the tiers), [transports.md](transports.md#lan-token-lifecycle) (the token).

## Finding and exporting the mobile archive

Android raw Parquet files live in app-private
`/data/user/0/space.opensensor.app/files/archive/<thing>/<relative Hive path>`.
Ordinary file managers cannot browse this directory. Open the sensor's **Files** screen,
then **⋮ → Save zip to…**, **Share archive as zip**, or **Share N Parquet files**.
Derived daily exports are separate from the original sensor files.

iOS raw files live in the app's private
`Library/Application Support/SensorArchive/<thing>/<relative Hive path>`, excluded from
cloud backup. **Files** (a button next to History on My devices) shares one file, all files,
or a zip of the archive, and saves the zip through Apple's Files picker, preserving
thing/Hive paths. Partial downloads are not exported. The original archive stays private and supports resume;
export is available without connecting a sensor. See [ios.md](ios.md)
for lifecycle and validation limits.

The web app has the same layout in the storage of the browser, see [web.md](web.md#browser-storage). No screen uses it yet.

## Room schema (`opensensor.db`)

One Room KMP schema in `:core:database` serves both phones, now at version 9 (`AppDatabase`), on Room 3 and the bundled SQLite driver. Android
keeps the file in its app database directory. iOS keeps it at
`Application Support/database/opensensor.db`, excluded from backup, and uses every table but
`sensor_installation`, which only the Android Device screen writes. Its
`known_device` rows never hold a LAN token, which stays in the Keychain (#303). Exported schemas live in `core/database/schemas/`.

```mermaid
erDiagram
  known_device {
    string address PK "enrolled Bluetooth endpoint, also used on LAN"
    string name
    string thing "uuid from info"
    string deviceId
    string firmware
    long lastSeenEpochMs
    long lastConnectedEpochMs
    string lanToken "AES-GCM ciphertext, nullable, REDACTED everywhere"
    int lanPort
    bool autoSync
    int companionAssociationId "nullable; CDM association behind wake-when-nearby"
  }
  thing_epoch {
    string address PK "composite key with thing"
    string thing PK "original generation UUID"
    string deviceId "nullable; no invented historical hardware identity"
    long firstSeenEpochMs
    bool observedFromAuthenticatedBle
  }
  archived_file {
    long id PK "auto; business key (thing,name) UNIQUE"
    string thing
    string name "verbatim Hive path"
    long bytes
    string sha256 "index (thing,sha256), the file:checksum digest"
    long crc32
    long syncedAtEpochMs
    string sourceDevice
    long indexedAtEpochMs "index columns →"
    string indexError
    long rows
    int rowGroups
    string bootId
    string purpose
    long utcRows
    long firstUtcNs
    long lastUtcNs
    long firstMonoUs
    long lastMonoUs
    long firstSeq
    long lastSeq
    long estFirstUtcNs "always null, see below"
    long estLastUtcNs
    string estAnchorFile
    string dictionarySha256 "index, a footer digest that names the template"
    string templateSha256 "index, the other one"
    long uploadedAtEpochMs "null until an upload status listing proves it"
  }
  metric_bucket {
    long id PK "UNIQUE (thing,metricId,resolution,startEpochS)"
    string thing
    string metricId "template column name or derived id such as pm25_epa"
    long resolution "900 · 3600 · 86400"
    long startEpochS
    int rows
    int validRows
    int estimatedRows "always 0"
    float mean
    float min
    float max
    long sampleIntervalMs "footer interval, 0 unknown"
  }
  derived_day {
    long id PK "UNIQUE (thing,epochDay)"
    string thing
    long epochDay
    string sourceSignature "DeriveSignature, SHA-256 of derive-v<VERSION> + sorted source lines"
    int sourceFiles
    int rows
    long builtAtEpochMs
    string dailyFile "null → retry next pass"
  }
  pruned_file {
    string thing PK "composite key with name"
    string name PK "verbatim Hive path"
    long bytes "size when removed, matched against the device list"
    long crc32
    long prunedAtEpochMs
  }
  list_cursor {
    string thing PK "one row per station"
    bytes cursor "32 opaque bytes from LIST_SINCE_END"
    long wholeAtEpochMs "phone time of the last whole listing"
    int sinceWhole "incremental runs since then"
  }
  sensor_installation {
    long id PK "auto"
    string address "index"
    string thing "index"
    string deviceId
    string vendor
    string model
    string serial
    string batch
    long startedAtEpochMs
    long endedAtEpochMs
    string source "barcode or manual"
  }
  thing_source {
    string thing_uuid PK "one row per Thing"
    string kind "ThingKind id, opensensor-board"
    int kind_version "the kind's contract version"
    string config_json "the kind's own settings, {} for a board"
  }
  thing_place {
    string thing_uuid PK "one row per own Thing"
    string cell "H3 cell in lowercase hex, never a coordinate"
    long updated_epoch_ms "phone time of the location read"
    boolean moving "cell is the last GNSS cell, empty before a fix"
  }
  known_device ||--o{ archived_file : "thing"
  known_device ||--o{ thing_epoch : "address (no foreign key, Forget deletes both)"
  archived_file }o--o{ metric_bucket : "derived per thing-day"
  archived_file }o--|| derived_day : "signature over sources"
  known_device ||--o{ pruned_file : "thing"
  known_device ||--o{ sensor_installation : "address (no foreign key)"
  known_device ||--o| list_cursor : "thing"
  thing_source ||--o| known_device : "thing_uuid, the Bluetooth adapter row"
  thing_source ||--o{ archived_file : "thing_uuid"
  thing_place |o--o| thing_source : "thing_uuid"
```

`metric_bucket` and `derived_day` are **caches**: drop them and derive again → identical rows.
The EPA corrected PM2.5 (`metricId = pm25_epa`, #92) is one more `metric_bucket` metric derived
from the raw cf1 and RH columns. Archived files and `archived_file` rows never change.

**Values under old column names.** A `metricId` is a column name. The app reads only the current column names
(firmware decision 0008), so a file of an older layout keeps its row count and gets no metric value. No old value
is ever shown under a new name. The file and its `archived_file` row stay, and Share, Export and Metrics still
open it. A new `DeriveSignature.VERSION` (now 11) makes every day stale, so `deriveStale` builds it again and
replaces its tier rows, with no Room migration
(`HistoryDeriverTest.tierRowsUnderOldColumnNamesGoAndTheirFileStays`).
`archived_file` keys a file by its Thing and full Hive path, since one slot name comes back every day.
A `data_` file without a slot name (`DataFileName.isIgnored`) is ignored. Its row and its bytes stay,
and every query that lists, counts or charts files leaves it out.
`archived_file` is the index of the archive, never its source of truth (a file the reader refuses
keeps its row with `indexError`).
A file is the same file wherever it sits when its Thing, its File Item id (the UTC date
of its folder and the file name, `2026-10-24_data_1300`) and its SHA-256 match (#273). `FileIdentity` in `:core:archive` holds the three,
and `FileChecksum` in `:core:model` is the one reader and writer of the `file:checksum` multihash. The
`(thing, sha256)` index answers `ArchiveIndex.withSha256` and `sameFile`. `uploadedAtEpochMs` is null
until an upload status listing proves the file is in the cloud with the same bytes. Then
`ArchiveIndex.markUploaded` sets it with one guarded `UPDATE`, which never marks a record with other
bytes and keeps the first mark. `ArchiveIndex.observeUploadedThings` answers the Things with a marked
file, which Discover reads for "Includes your sensor".
`list_cursor` keeps where each station's incremental `LIST_SINCE` left off, through `RoomListCursors`
behind the `ListCursors` port in `:core:sync` ([sync-engine](sync-engine.md#incremental-listing)). A
lost row only costs one whole listing. Forgetting a station keeps its row, and the next run still
lists in whole because the phone holds no file of it.
`thing_source` says where each Thing's data comes from, keyed by its UUID (#223). Its `kind` and
`kind_version` name the `ThingKind` that records it, and `config_json` holds that kind's settings,
never a PIN, a Wi-Fi password, a LAN token or a location. `known_device` stays the Bluetooth
adapter row of a board, so forgetting a board keeps its source. Every listing over Bluetooth or
Wi-Fi, or the first stored file of a link that reads whole files, records the board's source once through `ArchiveCollector`, behind the `ThingSources` port in `:core:sync`
(`RoomThingSources`), and a failed write never stops the run. In code a collection, a keep alive
lease and the iOS bridges name the Thing they reach by a `ThingId` (`:core:model`), a
`BleAddress` for a board or a `PhoneInstall` for this phone's own install.
`thing_place` keeps the H3 cell of each of the user's own Things, keyed by its UUID (#226).
Discover draws it as a pin and nothing else reads it. A location read or save in Device settings
writes the row through `ThingPlaces.recordFrom` (`:core:sync`, `RoomThingPlaces`). A fixed Thing
keeps its configured cell. A moving Thing sets `moving` (schema 7) and keeps its last
`location.gnss_cell`, or an empty cell before its first fix, never its configured cell (#263). A
Thing with no mobility, or a fixed one with no well formed cell, loses its row. It holds the cell
only, never the cell centre or a fix, and it never leaves the phone. Forget deletes the rows of every Thing the sensor named, the
current one and older epochs, so no cell of a forgotten sensor stays on the phone. The Discover
host also joins it with `known_device` on Android and the saved records on iOS.
`pruned_file` holds the files the user removed from this phone in Settings. Sync skips one while the
device lists the same name and size and the phone has no copy. Settings › Storage › Removed files ›
Download again empties it. Both phones use this table through `RoomPrunedFiles`, behind the `PrunedFiles` port in
`:core:archive`. On the first open of the iOS database, `LegacyReceiptImport` moves an older build's
`SensorArchive-pruned/pruned.v1` marks and `.verified.json` receipts into Room once. A receipt
becomes a record only if its file passes size, CRC-32 and `PAR1`, and a half-written, failing or
throwing receipt is skipped. The rows are checkpointed (`wal_checkpoint(FULL)`) before the
`receipts-imported` marker is written, and that launch deletes nothing. The next launch deletes every
receipt and `pruned.v1` without touching Room, so a row or mark removed in between stays removed.
Once none is left it writes `receipts-settled`, and from then on no launch walks the archive or
checkpoints. A launch cut short during the deletes, or one that cannot list the archive, leaves
`receipts-settled` unwritten, so the next one finishes them and never imports again. A first launch
that cannot list the archive writes no marker and imports on the next launch.

### Migrations

Version 2 adds `list_cursor` through `AutoMigration(from = 1, to = 2)`, which keeps every other
table. Version 3 adds `thing_source` through `Migration2To3`, and gives every Thing the phone
already knows, from `known_device`, `thing_epoch` or `archived_file`, an `opensensor-board` row at
contract version 1, so no stored Thing is lost on upgrade. Version 4 adds `thing_place` through
`AutoMigration(from = 3, to = 4)`. Version 5 adds the footer `dictionarySha256` and `templateSha256`
to `archived_file` through `Migration4To5`, each with an index for the template change check, and
reopens every row indexed without an error so the back-fill reads them. Version 6 adds
`uploadedAtEpochMs` and the `(thing, sha256)` index to `archived_file` through
`AutoMigration(from = 5, to = 6)`, and every file starts as not uploaded. Version 7 adds
`moving` to `thing_place` through `AutoMigration(from = 6, to = 7)`, and every stored place starts
as fixed. Version 8 changes no table, see
[Thing generations](#thing-generations-and-device-continuity). Version 9 changes no table either. `Migration8To9`
reopens every row indexed without an error, because the app reads another footer version from then on
([history pipeline](history-pipeline.md#a-file-of-another-footer-version)). No row goes. A schema change adds an
explicit or auto migration and the next `core/database/schemas/<n>.json`.

`sensor_installation` is an owner-entered identity record, not evidence of a calibration. It stores
the full sticker, vendor/model, batch, source (`barcode` or `manual`), phone UTC assertion time,
and logger/thing identifiers. The record is written after the logger echoes `SET_CONFIG`.
It does not backdate an installation or change archived raw rows. The shown PM₂.₅
is EPA corrected where the board stores CF=1 PM2.5 and a valid RH, and atmospheric raw otherwise, each with its label.

### Thing generations and device continuity

`known_device.thing` is the latest accepted thing UUID for an enrolled Bluetooth endpoint.
`thing_epoch` retains each observed generation under that endpoint. `recordIfAbsent` preserves
its first observation. There is no foreign key, since an epoch can be recorded before its row. Forget
on both phones calls `KnownDeviceDao.forget`, which deletes the `known_device` row and every epoch at
that address, epochs with no row included, in one transaction, so a sensor enrolled again lists no
older things (#351) and a failed Forget keeps both (#394). Nothing else deletes a row. On iOS a save
only adds or refreshes rows, so a failed or partial read of the saved records never leads to a delete,
and it keeps a valid saved `deviceId` that the read did not return (#407).
History can select these thing generations independently. They are associations, not permission
to replace a device or merge measurements from different things.

The current enrollment key remains the public Bluetooth address. A future durable phone-local
physical-device ID and endpoint reassignment need a separate migration and explicit ownership
policy. `info.dev` is a salted 12 hex id the board makes once, not a cryptographic fingerprint; the wire
contract contains no device public key or signed firmware-image identity. Changes to `boot`, `fw`
or the dictionary hash are normal metadata changes. A changed or missing previously recorded
full hardware ID is rejected before identity is overwritten, except the one reflash that salts it.
Over bonded BLE, with the same thing and an INFO `fw` other than the last session's (`known_device.firmware`),
the new ID is pinned quietly. An accepted thing change requires
the same full hardware ID over the enrolled BLE link; it adds an epoch, clears the old LAN token
and port, and fetches a replacement token over BLE. See [transports](transports.md#reset-reflash-and-identity-continuity).

Thing lineage never rewrites existing archive paths, database archive identities or file bytes.
An SD card can still contain older thing trees after NVS erase; firmware LIST traverses the
whole output tree. `SyncPlanner` leaves out every listed file whose Hive path names another thing
than the session's INFO, so a file is never collected under a thing it does not belong to. Do not
silently reparent old files or relabel their rows as the current generation. Collection routing and history interpretation must preserve that distinction
([canonical firmware contract](../../opensensor-space-firmware/docs/shared/ble-sync-protocol.md#phone-sync-algorithm)).

No destructive fallback. Every version's JSON is exported to `core/database/schemas/`, and every step from
version 1 stays, since published builds go back to version 1 and a phone can still be on an old one. A version
with no step fails to open and keeps its rows (`Migration7To8Test`). Version 8 (`Migration7To8`) clears every
`lanToken` that is not `enc1` ciphertext, with its `lanPort`, and overwrites the freed bytes. No other row changes.
The phone fetches a new token on the next bonded Bluetooth session with that sensor. Until then it cannot sync
with it over Wi-Fi, and Bluetooth sync keeps working.

Published builds up to 2026-12 wrote the file with Room 2. Room 3 keeps its tables, version and identity hash, so
such a file opens as it is, with the rows an update left in `opensensor.db-wal`. `Room2FilesTest` opens real files
of Room 2 on the Android host and the iOS simulator (`core/database/src/phoneTest/fixtures/room2`, invented rows).
`AppDatabaseConcurrencyTest` holds what the apps rely on in Room. A cancelled or failed transaction leaves no row and
no lock, a list never sees half of a transaction, and four opens of one file in one process run its steps once. The
steps of one start are one transaction, so when one fails the version, the tables and the rows stay as they were, and
the next start runs them again (`Migration7To8Test`).

WorkManager keeps its own database with Room 2. `:app` holds that Room at `androidxWorkRoom` (`libs.versions.toml`),
since WorkManager alone asks for an older one than the published builds ran.

In a browser `WebDatabase` opens the same schema, version and migrations, at `opensensor.db` in the folder
`opensensor-db/` of the browser's private storage (OPFS). My files opens it ([web.md](web.md#my-files)). SQLite is
the npm package `@sqlite.org/sqlite-wasm` in a worker of its own (`sqlite-worker.mjs`), in the mode
`opfs-sahpool`, which needs no COOP and COEP headers. `WebSqliteDriver` talks to it. The driver of androidx.sqlite
is not used, because it sends a `Long` as a JavaScript number and so rounds the times in nanoseconds of
`archived_file`.

- Only `WebArchiveDeleter` deletes the database, for a person who asked for it ([web.md](web.md#deleting)). No other path of ours
  may delete or empty it. The npm package does both by itself, the first when its files do
  not open at the start and the second when a file header is damaged. `sqlite-worker.mjs` turns the first off and
  checks the headers before the second. A database whose header lost its name is refused as damaged (code 11) and
  stays as it is.
- One tab has the archive and the database. The worker of `OpfsFiles` holds the lock of the page ([web.md](web.md#browser-storage)),
  and the one of the database runs only while that one does. It starts after the lock is there and ends before the
  lock goes. In another tab every open is busy (SQLite code 5), and the gate asks again.
- A page that the browser freezes or keeps for the Back button ends both workers. Until it wakes every call is busy, so nothing
  takes the lock again on the way to sleep. A page that used the database reads again when it wakes, and its open lists show
  what another tab wrote.
- The browser frees the files of an ended worker late, so the first open of a new one waits up to 3 seconds for them.
- A full storage is SQLite code 13 as on the phones. SQLite itself says 10 or 14 there, so the worker remembers why.
  `DatabaseProblem` has two more values for the web, `STORAGE_REFUSED` for a browser that gives no storage and `NOT_LOADED` when a
  worker or SQLite did not arrive. A worker that crashed or a browser without memory is `OTHER`. Only a browser that ends the
  worker without a word before SQLite is there looks like a slow line, and is called `NOT_LOADED` too.
- A worker that ends or answers nothing for 60 seconds counts as lost and is terminated, 5 minutes until it says
  that SQLite is there because of the download. The next open or statement starts a new one. So no migration may hold one single statement
  that can take 60 seconds, as it would be ended and rolled back at every start. Split it into steps.
- Room never replaces its connection, so `WebSqliteConnection` opens the file again below it and repeats the settings and the
  change table of Room. It does not create a missing file and refuses one of another version. A transaction that was
  open is rolled back and all its statements fail.
- The connection makes Room's change triggers for every table itself and keeps them. Room notes a table as watched before
  its triggers are there, so a list whose start failed would hear of no write until a reload.
- A write whose worker was lost before it answered may be saved. `mayBeSaved` says so for its error, and the open lists are
  read again. A caller looks at the rows before it sends such a write again.
- One statement returns all its rows in one message, which are then in memory twice for a moment. A screen that lists
  many rows needs a `LIMIT` or pages (#466).
- One connection serves reads and writes, with a rollback journal. A tab that closes inside a transaction
  leaves the rows before it.
- The browser may delete the file with the other data of the site.
- A module that links `:core:database` for the browser copies `sqlite-worker.mjs` into its own resources in
  `wasmJsProcessResources`. Kotlin does not copy the resources of a library, and webpack then does not find it.

`WebDatabaseTest` and `WebOwnerTabTest` hold this in Chrome with a server that sends neither header.

One `DatabaseGate` (`:core:storage`, built by `databaseGate` in `:core:database`) opens the database on both
phones. `tryOpen` reads the small tables nothing can rebuild, and after a failure also checks every page. It
never deletes, renames or resets the file. A failure is one of three problems, a full phone (SQLite code 13, or
less than 10 MiB free when nothing found damage), a file from a newer app (its stored version, read without
changing it) or anything else. Room opens the same instance again on a later try.

Only one open runs at a time, and everyone who asks meanwhile takes its result. A reader that comes after a failure
starts none. One caller waits at most 8 seconds and then goes on without the database, while the open runs to its end.

Both apps read and write only through `GatedDaos`. The DAO getters of `AppDatabase` are internal to `:core:database`,
so no other module can go around the gate. Its flows go through `whileOpen`, which waits for the open and
starts again after a failed read. Its suspend reads go through `read`, which closes the gate when one fails, does
not touch the file while the gate is closed, and throws to the caller. So a page damaged outside the small tables
brings the same message when it is first read. `HistorySeriesReader` and `CellTrackReader` call the index inside a
flow, so they take the gate too.

Its suspend writes go through `write`. A failed write throws to its caller and leaves the gate open, so with a full
phone a sync ends with its own storage text while History, Files and sharing keep working. Only a write that found
damage (SQLite code 11 or 26) makes the gate check every page, once per open, and the gate closes when that check
fails. On iOS the first use of the archive tables also runs the one time import of old receipts. The saved sensors
read without it. A failed import counts as a failed read, because without it the files are not listed, and the gate
then opens again only once the import worked.

A busy or locked database (codes 5 and 6, or a checkpoint that another reader held up) never brings the message.
`awaitOpen` and flows try again after 1 second, then after pauses that double up to 30 seconds, with one waiter
asking for all. A return to the app asks at once. `tryOpen` keeps the state it had, and a suspend call throws to
its caller.

A ViewModel that calls a DAO on a tap uses `attempt`, since an uncaught error in its scope ends the app on both
phones. The janitor, index and derive wait for the gate before they start. One that already runs when the gate closes
is not stopped, its next database call fails
(`DatabaseGateTest`, `AppDatabaseGateTest`, `IosArchiveDatabaseTest`, `DiscoverWithoutDatabaseTest`,
`HistoryWithDamagedPagesTest`, `SyncOnFullDiskTest`, `SensorSyncTest`). The message is in `docs/screens.md`.

A missing file, or one of zero bytes, opens as a new database without a message. The next start of
`HistoryStartup` lists the recordings again on both phones. `StorageJanitor` finds every archive file without a
row, checks it, and adds it with the source `adopted` and the current time as its sync time. The index and derive
passes after it rebuild History.

What a person would lose with the database file, and where it comes back from:

| Lost | Comes back |
| --- | --- |
| The list of recordings, History and daily files | By itself at the next app start, from the files on the phone |
| Sensor module records (`sensor_installation`), each serial, batch and date | Never. The board returns only the sticker it holds now |
| Known sensors, names and last seen times | Connect to each sensor again. iOS still lists a sensor whose token is in the Keychain, and shows the name it announces on the Wi-Fi while it is there, else Unnamed sensor. That name is never saved, since any device on the network can choose it. On Android the recordings of a sensor have no page until then |
| Auto-sync and wake when nearby on Android | Set them again. iOS keeps Auto-sync in its settings |
| LAN tokens on Android | The next bonded Bluetooth session |
| Saved cells of own Things | The next location read. The last cell of a moving Thing that never returns is gone |
| Earlier Thing IDs of a sensor, sync times and the source of each file | Never. Files keep their own Thing ID in their path |
| Files marked as removed | Never, so sync can download them again |

Archive files, clock anchors, settings, nicknames, iOS Keychain tokens and system Bluetooth bonds are not in
the database. Neither is the upload switch. It is `up.on` on the board, so a board that uploads keeps
uploading until the owner turns it off on that board. The app never sends `up.on=0` on its own.

`SecureKnownDeviceDao` encrypts new values with AES-256-GCM under a
non-exportable Android Keystore key. Row reads return the ciphertext unchanged, so ViewModels never
hold plaintext, and an upsert of a read row stores the same ciphertext again. Only
`LanCredentialStore.lanCredential(address)` decrypts, in the data layer, when a LAN transport is built. If an
encrypted value cannot be authenticated (`AEADBadTagException`, also the result when the key was
regenerated, for example after device-to-device transfer), its key was permanently invalidated, or it
is not a well formed `enc1` value (a plaintext value is not one), `lanCredential` clears only that row's `lanToken` and `lanPort` with one conditional update that matches the ciphertext it read, so a token renewed meanwhile survives. It preserves
the device and settings, and returns no credential until a later bonded BLE session refreshes it. A
transient `KeyStoreException` or `UnrecoverableKeyException` propagates and keeps the credential.
Unrelated crypto, programming and database failures also propagate.

### Write semantics

- **`@Upsert` on an entity with an auto id and a unique index updates nothing** (it runs `UPDATE … WHERE id = ?` with id 0). `archived_file` and `derived_day` use `@Insert(onConflict = REPLACE)`, the id carries no meaning. `known_device` (address is the PK) may use `@Upsert`.
- **`openSession` never writes a `KnownDevice` snapshot.** `connect()` already inserts a placeholder row with `insertIfAbsent` before the link opens. After `info`, `openSession` calls `insertIfAbsent` again with default settings, which adds a row only if it is still missing and returns -1 otherwise. An existing row gets `recordConnection`, which writes identity and timestamps only, so Auto-sync, the companion association and the LAN credential keep their latest value. A hardware id pinned again after a reflash goes through `recordRepinnedConnection` instead, which writes the name that `SensorName` picked, unless a scan saved another one since the row was read ([device-identity.md](device-identity.md#name-of-a-sensor)). Identity checks run before that write, and a thing change clears the old token and port first with `setLanToken`. Clearing an unusable credential, or a token the LAN refused or rotated, uses `clearLanTokenIfStored`, one conditional update on the ciphertext that failed.
- **`ArchiveIndex.update` is one Room transaction** (`ArchivedFileDao.update`, `@Transaction`), so index repair and a sync never lose each other's columns. `RoomArchiveIndexTest` (`:core:database` commonTest, Android host and iOS simulator) runs 64 concurrent updates on one key.
- `derived_day.dailyFile == null` means the daily Parquet failed → its signature is treated as stale next pass.

## DataStore (`:core:settings`, `SettingsRepository`)

One Preferences DataStore on both platforms, `datastore/settings.preferences_pb`. Android keeps it
under `filesDir` (the file the old `preferencesDataStore("settings")` wrote, so an upgrade keeps every
value). iOS keeps it under Application Support and imports its old `NSUserDefaults` keys
`discover.showPublicSensors` and `settings.unitSystem` once, then removes them. Android reads it
through `AppSettings`. `SettingsRepositoryTest` holds the golden key list. In the browser
`openWebSettings` keeps the same preferences in `localStorage` under `opensensor.settings`, so they
outlive the tab. A browser may still clear them, for example Safari after seven days of use without a visit.

- A browser that refuses `localStorage` gets settings in memory with public sensors off, as for a damaged file.
  They last until the page closes, and `WebSettings.kept` is false so the web app can say so.
- A full `localStorage` still gives the saved values. A save then fails with an `IOException`, as on a full phone.
- Another open tab of the app reads a change when the browser tells it about the write. Nothing locks the
  settings between tabs, so two tabs that save at the same moment can lose one of the two changes.

| Key | Type | Meaning |
| --- | --- | --- |
| `detail_level` | string (`SIMPLE` / `DETAILED` / `DEVELOPER`) | the detail level |
| `show_public_sensors` | boolean | Discover network switch, missing = on |
| `unit_system` | string (`AUTO` / `METRIC` / `IMPERIAL`) | display units, missing = `AUTO`. Display only, Room, Parquet and exports stay SI |
| `language` | string (BCP 47 tag) | the chosen app language, missing = Automatic. Android 12 only, Android 13 and later and iOS keep it in the system |
| `theme` | string (`SYSTEM` / `LIGHT` / `DARK`) | the colour theme, missing or unknown = `SYSTEM` |
| `derived_quota_bytes` | long | `RetentionPolicy.derivedQuotaBytes`, missing or negative = the default |
| `map_cache_bytes` | long | `RetentionPolicy.mapCacheBytes`, missing or negative = the default |
| `nickname:<id>` | string | one phone only nickname per sensor, keyed by its lowercase id, from the wizard or Device settings. Never sent to the sensor |
| `ble_refused:<id>` | boolean | set while bonded Bluetooth refuses the identity of the sensor, else missing. Android only, iOS keeps it with the Auto-sync switch |
| `refused_confirmed:<id>` | long | how many files that its store refuses the owner confirmed for the sensor, missing for none |

`SettingsKeys` is the storage contract and names every key. `SettingsRepository.forgetSensor` removes
what the file holds for a sensor when the owner forgets it.

The sensors whose Add sensor wizard opened by itself and was closed are in a small Preferences DataStore of their
own, `not-backed-up/dismissed_setups.preferences_pb` (`DismissedSetupStore`), under the same directories as the
settings. Its one key `setup_dismissed` holds the lowercase ids with a comma between them, the newest last, at most 64
([sync-engine.md](sync-engine.md#thing-setup)). They can be of sensors of other people, so the file is in no
backup, and they are never sent to a sensor and never logged. A file that cannot be read counts as an empty list. Forgetting
a sensor does not change the list. A sensor that was added in the wizard is not on it, so after Forget the wizard may open
by itself for that sensor again.

Android keeps a second Preferences DataStore, `datastore/discover.preferences_pb` (`DiscoverStore`).
It holds what the Discover map remembers, the last camera (`camera_lat`, `camera_lng`,
`camera_zoom`), the chosen `property` and `window`, and `first_run_done`. It never holds a location
fix. iOS keeps the same values in `NSUserDefaults` under `discover.*` keys.

## Files under `filesDir`

```
archive/<thing>/<hive path>.parquet              verified device files, byte-exact SD mirror   (sync-engine)
archive-partial/<thing>/<name>.partial(.meta)    in-progress downloads                           (sync-engine)
clock-anchors/                                   boot clock receipts                             (time-reconciliation)
storage-tmp/.ostmp-*                             temps of the atomic writes below
datastore/                                       the two Preferences files above, on iOS the mark `places-installed`
not-backed-up/                                   the dismissed sensors, in no backup
```

Derived day files live in the OS cache directory, Android `cacheDir/derived/v1/` and
iOS `Library/Caches/derived/v1/`, so the OS may drop them and backups skip them.

```
derived/v1/<thing>/day=YYYY-MM-DD.parquet        one Parquet per UTC thing-day               (history-pipeline)
derived/v1/<thing>/day=YYYY-MM-DD.manifest.json  sources (name, crc32, time_anchor), coverage    (history-pipeline)
```

Derived files are written atomically (temp + rename) and **never inside `archive/`**, so the raw
zip stays the byte-exact mirror and the derived zip is the small analysis-ready export.

### Storage classes and atomic writes (#60)

`:core:storage` gives every directory a `StorageClass` through `StorageRoots`.

| Class | Directories | Janitor |
| --- | --- | --- |
| Durable | `archive/`, the Room database, `clock-anchors/` (iOS `SensorArchive/`, `SensorArchive-clock-anchors/`) | never deletes |
| Rebuildable | `cacheDir/derived/v1/` (iOS `Library/Caches/derived/v1/`), the map tile cache `cacheDir/maplibre-cache.db`, the feed block cache `cacheDir/feed-blocks/` (iOS `Library/Caches/feed-blocks/`), the board template cache `cacheDir/board-templates/` (iOS `Library/Caches/board-templates/`) | the derived quota, day files only. The map and feed block caches have caps of their own, and the template cache keeps the newest 16 (`BoardDescriptors.MAX_TEMPLATES`) |
| Scratch | `archive-partial/`, `storage-tmp/`, `cache/export/` (iOS `tmp/opensensor-export/`) | temps after 1 h (derived builds stream into theirs), released export runs after 1 h (a leased run stays, `ExportRuns`), partials of an unknown thing after 1 h, any partial after 30 days |
| Settings | `datastore/`, `not-backed-up/` | never deletes |

Every writer goes through `AtomicFiles`. Temps are `storage-tmp/.ostmp-*` beside the roots, on the
same volume. `commitNoReplace` refuses an existing destination with `AlreadyCommitted` and leaves
the partial. Android has no hard links for apps (SELinux), so the JVM adapter takes a process lock,
checks the destination and runs `ATOMIC_MOVE`. iOS uses `renamex_np(RENAME_EXCL)`. Durable data is
flushed with `F_FULLFSYNC` on iOS (fsync only when the volume does not support it) and the parent
directory is synced on both platforms. Clock receipts are written once with `createNoReplace`.

`StorageJanitor` runs once per process as the first step of the shared `HistoryStartup.start`,
before the back-fill, from `OpenSensorApplication` on Android and `IosArchive.startIndexRepair` on iOS. It also finds final files without an index record (a crash
between commit and record), checks size, CRC-32, SHA-256 and `PAR1`, and indexes them with
`sourceDevice = "adopted"` through `ArchiveIndex.putIfAbsent` (Room `INSERT OR IGNORE` on both
phones), so a record the engine writes meanwhile is never replaced. A final that
fails `PAR1` stays in place, counted as unverifiable. A stale partial is re-listed before it is
deleted, since opening a partial rewrites its meta. The 30 day sweep re-lists under the thing's
`DeviceCoordinator` writer lease, the one the sync engine holds while it writes that file, so a resume that
starts during the sweep keeps its partial. A record whose file is missing from the same listing is dropped when opening
the file says that nothing is there, and kept on any other error. The rows of one sensor go in batches of 500, each
in one transaction. Before they go, their days are marked as waiting, so what History shows for them stays
([history pipeline](history-pipeline.md)). The saved list cursor
of that sensor is set due, so its next sync takes a whole LIST and downloads the file again when the sensor still has it. The log line has counts only. `StorageBudget` reports free bytes per class for the free-space gate of #55.

### Quotas and memory pressure (#61)

`RetentionPolicy` (`:core:storage`) caps Rebuildable data, 64 MiB of derived day files, 20 MiB
of map tiles and 16 MiB of feed blocks by default. Inside the OS cache allowance the derived quota is
what is left after the map cap and the 16 MiB block cap (`derivedQuotaWithin`). Durable data has no cap. The policy is stored in the shared settings DataStore
(`derived_quota_bytes`, `map_cache_bytes`, `SettingsRepository.setRetention`), and a missing or negative
value reads as the default. Both apps read the derived quota from it at each enforcement and the map cap
at process start. No screen edits the quotas yet. `QuotaEnforcer` counts and deletes only derived `.parquet` day files, the
oldest written first, until their total is under the cap, and keeps the manifests. Any other
file, a manifest included, never counts, so it cannot hold the total over the cap. A missing day
file with a matching manifest is rebuilt when something reads it. A changed day loses its old file
and manifest before it builds, so a failed build leaves no file of the older sources. On both phones
the daily export calls `HistoryDeriver.ensureDailyFiles()` first, which builds every day whose
sources changed since its record or that has sources and no record yet, with its tiers, gives an
evicted day its file back and drops a day with no source left, by the derive pass's rule (#395). It
then lists and zips the day files inside
`DerivedQuota.holding`, so no eviction runs until the zip is staged. iOS does it through
`IosArchive.dailyFiles` and lists `derived/v1` with the iOS `directoryEntries` (#301). A day that
fails to build is not listed, a day an older app built and a waiting file still holds is left out
(`DerivedStore.shareable`), and the other days of that thing still build. `ArchiveExport.dailyEntries`
takes a manifest only beside its own day's Parquet file, so an evicted day whose rebuild failed adds
no manifest alone (#395). Clear History cache deletes every file under `derived/v1` but the
manifests, whatever wrote it, while the quota only ever evicts day files.
When the last hold ends, after
success, failure or cancellation, the quota is applied at once, and a Clear History cache tapped during
the hold runs then. The quota also runs after a derive pass that rebuilt
a day and in the janitor. The feed `BlockCache` (#94) reads its quota at every write from
`blockCacheQuotaWithin`, the smaller of its cap and the OS cache allowance left after the map cache
(Android `getCacheQuotaBytes`). The quota is 0 while the volume has under 256 MiB free for
Rebuildable data, so the cache gives its files back under storage pressure, and the OS may purge the
directory at any time. It evicts the least recently used block first, before each write, so it never
holds more than the quota. It applies the quota again once at process start, right after the
startup sweep in `HistoryStartup.start`, on both phones, also when the sweep failed. The map cap is set through MapLibre
`MapRuntimeOptions.maximumCacheSizeBytes`. iOS reads the stored cap before the first map. Android sets the
default at once and then the stored cap, so a map that already started keeps the default until the next
start. Settings shows the bytes per class
and clears the History cache, which also empties the feed block cache, or the map cache. Sensor files have no clear button.

`MemoryPressure` carries the OS signal to memory caches. Android maps `onTrimMemory`
`TRIM_MEMORY_UI_HIDDEN` and `TRIM_MEMORY_RUNNING_LOW` to Moderate, and `TRIM_MEMORY_BACKGROUND` and
above and `TRIM_MEMORY_RUNNING_CRITICAL` to Critical. iOS sends
Critical on `UIApplicationDidReceiveMemoryWarningNotification`. A `MemoryTrimmable` cache trims to half
its budget on Moderate and clears on Critical. The one such cache holds the daily rows of the public feed
(`OpenAqAggregatesFeed`, a `ByteBudgetLru` of 4 MiB) on both phones.

These relative paths are defined once, in `ArchiveLayout` (`:core:archive`), for both phones. The
root is Android `filesDir`. iOS keeps its finals under `Application Support/SensorArchive/` and its
partials under `archive-partial/`. `ArchiveLayout` names the older partial and `.verified.json`
receipt forms, so iOS adopts old partials and imports old receipts once. On both phones the "is
synced" receipt is the `archived_file` record (`ArchiveRecord` behind the `ArchiveIndex` port), never a file. The archive
ports have no file delete. A verified copy is removed only when the user removes old format files in
Settings (`LegacyFileCleanup`, [parquet](parquet.md#removing-old-files-from-the-phone)), never by sync or the janitor (audit C, B6).
Each removal leaves a `PrunedFiles` record, so sync does not download the file again while the
device lists it at the same size. The record comes first. Only when that write itself says the disk
is full (`isDiskFull`, SQLite code 13 or the system's no space error, never little free space alone), the file goes
first and the record follows into the space it left, at once or at the end of the run. When it still does not fit,
the sensor offers the file again (`RemovalOnFullDiskTest`), and Settings says so. When the phone stops after the
delete and before the row is settled, `StorageJanitor` drops the row at the next start (`StorageJanitorTest`). A whole LIST that no longer names the file drops the record, and
so does Download again.

## Backup

Android follows `res/xml/data_extraction_rules.xml`. iOS excludes the archive, the database directory and `not-backed-up/` from backup.

```mermaid
flowchart LR
  PREFS[("UI preferences<br/>both datastore files")] --> C["Cloud Auto Backup<br/>encrypted-capable devices only"]
  DB[(opensensor.db)] -."excluded: contains bearer secret".-> C
  DB --> T["Device-to-device transfer"]
  PREFS --> T
  AR["archive/"] --> T
  CA["clock-anchors/"] --> T
  AP["archive-partial/"] -.excluded.-> X[( )]
  DS["not-backed-up/"] -.excluded.-> X
  KEY["Android Keystore key"] -.never backed up.-> X
```

Cloud backup excludes the complete Room database: Android extraction rules cannot redact one column,
and `known_device.lanToken` is a bearer credential. Only non-secret UI preferences are eligible.
The receipt of a hosted place is in no backup and no transfer. On Android it is encrypted in
`noBackupFilesDir/places`, on iOS it is a Keychain item of this device only. The store that a sensor belongs to is kept in the same way. Both stay until the sensor is removed from the app or has a new UUID. iOS keeps such an item when the app is deleted, so the first
start without `datastore/places-installed` deletes what an earlier install left and then writes that file.
The archive is reproducible and commonly exceeds Auto Backup's 25 MB quota, so it is excluded too.
A user-initiated device-to-device transfer still carries the settings, the database, the archive and the clock receipts. Because Android
Keystore keys do not transfer, the encrypted token may be unreadable on the destination and must be
fetched again over Bluetooth. The LAN protocol remains plaintext TCP: at-rest encryption and backup
exclusion do not encrypt traffic on the local network. The manifest sets only `dataExtractionRules`,
which is what Android 12 and newer read.

## Uses → affects

| Edit… | Affects… |
| --- | --- |
| any entity | a new explicit or auto migration, `core/database/schemas/<n+1>.json`, `exportSchema` check in CI |
| `archived_file` index columns | `ArchivedFile.toRecord()` and `ArchiveRecord` (pure), `ArchiveIndexRepair`, `HistoryIndexer`, `withUtcBetween` (filters `purpose`) |
| `metric_bucket` meaning | bump `DeriveSignature.VERSION` (part of every day's signature on both phones) |
| `derived_day.sourceSignature` inputs | which days rebuild after a sync, keep `name:crc32` + anchor |
| `known_device` columns | `insertIfAbsent` defaults, `recordConnection` and `recordRepinnedConnection` in `openSession`; `KnownDevice.toString` redaction |
| `thing_epoch` / continuity policy | History's generation picker, reset provenance, credential renewal; never archive path rewriting |
| `FileArchive.root` | `data_extraction_rules.xml` device-transfer include, Export zips, `HistoryIndexer` |
