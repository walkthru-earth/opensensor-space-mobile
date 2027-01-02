# Sync engine, pull, verify, archive

**Scope:** the file transfer from planner to engine to archive, integrity, lost windows, the drain of old frames, resume, and the requests that change the sensor.
**Code:** `core/sync` commonMain `link/`, `collection/`, `data/ble/DeviceSession.kt`,
`data/sync/SyncEngine.kt` and `ArchiveCollector.kt`. Android `data/DeviceFacade.kt`,
`DeviceLinkOwner.kt`, `data/archive/` and `data/sync/FileArchive.kt`. iOS `core/archive`
iosMain and `ios/shared` iosMain `SensorSync.kt`, `IosLink.kt` and `FilesBridge.kt`.
**Tests:** Shared `LinkSessionTest`, `DeviceSessionTest`, `SyncEngineTest`,
`WholeFileTest`, `ArchiveCollectorTest`, `ListSinceCollectorTest`, `CollectionControllerTest`, drain, owed CLOSE and window recovery
regressions. Android facade and `ConcurrentArchiveTest`. iOS simulator `SensorSyncTest`.
**Related:** [transports.md](transports.md) (the pipe underneath), [data-model.md](data-model.md) (what is recorded), [history-pipeline.md](history-pipeline.md) (what runs after).

## One engine on both phones

Android and iOS run the same `SyncEngine` and `ArchiveCollector` from `:core:sync`. Each
platform supplies only an `ArchiveStore`, an `ArchiveIndex` and a byte pipe. On iOS the pipe is
`IosLink`, one per connection over `LinkSession`. Swift owns the `NWConnection` or the Core Bluetooth peripheral, sends each whole
request frame and hands back each reply frame. `SensorCollections` runs one collection per sensor off
the main thread and reports progress (at most four times a second) and one `SyncResult` on the main
thread. `SensorSync` holds the engine and the per connection upkeep under it. The engine only lists, opens, reads and closes files. It never asks the sensor to delete,
rename or rewrite one. Swift keeps LAN framing, keepalive, STATUS and LIVE pushes, and the BLE
token request. The HELLO verdict and the LAN limits come from the shared `LanHandshake` through
`SyncWire`.

Outcomes cross to Swift as `SyncResult` with `keepsLink` and `resumable`. The Today card words
its `endReason` through `:ui:strings`, as on Android. Link and Wi-Fi access events that happen outside a
collection reach the shared state as a typed `CompanionNotice`, so iOS never builds its own
sentence for them.

### Where iOS still differs from Android

| Area | Android | iOS |
| --- | --- | --- |
| Verify and SHA-256 | Shared engine | Shared engine, size, CRC-32, `PAR1` and SHA-256 in one pass over the finished partial |
| Partials | App files | Application Support `archive-partial`. A partial in the older layout that `ArchiveLayout` names is adopted when size and CRC match |
| Index | Room `ArchiveIndex` | the same Room `ArchiveIndex` from `:core:database`. `LegacyReceiptImport` imports receipt files once, and a record with no hash is filled on the next verify |
| Safe names | Shared check | Shared check. A name the plan rejects is reported and never downloaded |
| Byte counter | Card shows bytes received | `receivedBytes` counts only this run, on both links |
| List after a sync | Whole list only when it can change the screen | Whole list after every run while the Files page of that sensor is open ([below](#ui-progress-and-terminal-state)) |
| One link per sensor | `DeviceIdentityClaims` refuses a second endpoint of the same board | `SensorCollections` refuses a second run for the same sensor with `SyncEnd.IN_USE` |
| LAN `AUTH_FAILED` | Renews the token over BLE and falls back to Bluetooth | Drops the saved Keychain token (`SyncResult.dropsLanToken`). A sensor open can fall back to an already permitted Bluetooth link, and the next Bluetooth link fetches a new token quietly (`tokenWanted`) |
| LAN busy | Falls back to Bluetooth with no message | A sensor open can fall back to Bluetooth when permitted. An already running sync reports `msg_sync_end_busy` without interrupting its link |
| HELLO mismatch | `msg_identity_*`. A new hardware ID goes on to Bluetooth first | Same keys and the same step to Bluetooth. A new hardware ID and a different thing both say that Bluetooth must check it |
| Today Smart Sync | Syncs over the link the router picked | Routes to Wi-Fi when an idle LAN session for the same sensor is open. The shared Today card shows its progress and result |
| Phone storage fault | `msg_file_failed` for that file, the run goes on | The run goes on and ends with `msg_sync_end_storage`. The link stays |
| Lost foreground sync | Shared `CollectionController` retries preparation and transfer while PROCESS remains held | The same controller and `RetryPolicy` through `SensorCollections`. A retry that finds no open link asks Swift to dial again. Stop and disconnect cancel pending attempts |
| BLE writes | With response | `control` with response. The MTU comes from `maximumWriteValueLength(for: .withoutResponse)` capped at 512, plus the 3 byte header (`BlePhysicalLink.attMtu`) |
| Background | `SyncWorker` on WorkManager | UIKit background-task leases for active BLE and LAN transfers. iOS 26 continued tasks support eligible collection, with bounded lease fallback |

The keepalive rules are the same on both phones.

## One file

```mermaid
sequenceDiagram
  participant E as SyncEngine
  participant S as DeviceSession
  participant D as Device
  E->>S: OPEN name
  S->>D: OPEN
  D-->>S: OPENED(handle,size,crc32,name)
  loop offset < size (window ≤ max_read 16 KiB, AdaptiveReadWindow)
    E->>S: READ handle, offset, window
    D-->>S: CHUNK × n (absolute offsets) … READ_END(next_offset)
    S-->>E: contiguous bytes, or WindowLostException(receivedUpTo)
    E->>E: on loss: re-READ from own offset (≤ 5×, 300 ms × attempt)
  end
  E->>E: verify size + CRC-32 + PAR1 → rename .partial → archive/
  E->>S: CLOSE handle, or oweClose on Stop, sent by the link after the drain
  D-->>S: CLOSED
```

Sync is a **pull of immutable files**. The device is never asked to delete, rename or rewrite.

Android `DeviceFacade` owns one collection controller per address and routes Sync all,
Smart Sync, one-file sync and worker requests into it. `DeviceLinkOwner` lends connections
and owns manual commands and idle reconnect. iOS routes every sync through the same controller
([#81](https://github.com/walkthru-earth/opensensor-space-mobile/issues/81)). `SensorCollections` is
one app-wide instance that holds one controller per device over `IosLinkProvider`. Sync, Smart
Sync, one-file sync, Collect all steps and Auto-sync steps on Bluetooth and Wi-Fi all call
`runs.collect`, and a retry that finds no open link asks Swift to dial it again. Swift answers each
dial with a `DialResult`. A refusal is `Unreachable` and retried. Bluetooth that is off, not
allowed or missing throws `TransportUnavailableException` of that kind, which ends the run at once
as `BLUETOOTH_OFF` or `PERMISSION_MISSING`. `IosKeepAlive` hands out the background time leases a
run holds.

On iOS each result carries `SyncResult.endReason` (`SyncEndReason`), mapped from the typed
`DisconnectCause` and `CollectionFailure` as Android does. A lost or stale bond ends as
`PAIRING_REPAIR`, which the thing page and My devices show as a failed link that needs pairing
again. A stop by the user or the app reads `STOPPED` and one by the OS `INTERRUPTED`, from the
shared `CollectionState.endReason()`. `SyncResult.dropsLanToken` is true for `TOKEN_REJECTED` and
`TOKEN_ROTATED`, the causes `LanTokenPolicy.invalidatesToken` names, and Swift then removes the
Keychain token. A BYE in place of HELLO goes through `peerClosedCause` the same way, so a rotated
token is dropped and sessions-full reads as busy. A run iOS stops when the app leaves the screen is kept as interrupted
(`SensorCollections.interrupt`). When the app is active again, `AppServices.resumeInterrupted`
hands `SensorCollections.resumeInterrupted` the Swift entry points. The run stays queued until its
controller accepts a start, then leaves the queue once. While the cancelled run still cleans up,
or a transport refuses for now (`ResumeOutcome.WAITING`), it is tried again after any run's
`finished`, when Bluetooth settles idle and when Bonjour reports sensors (`retryInterrupted`).
Leaving the screen holds the queue (`holdInterrupted`). Forget and a deliberate disconnect
(`SensorCollections.stop`) drop it. A Bluetooth resume yields to a page reopened over Bluetooth
for another sensor and is dropped (`ResumeOutcome.SKIPPED`). Today shows how a run ended
(`SyncMood` STOPPED or FAILED with one `syncEndLine`), and its Stop ends only this phone's running
sync, never a worker's.

### A link that reads whole files

The USB serial console prints one whole file and gives its CRC-32 last, so it has no `OPEN`, window or
resume. `ArchiveCollector.collectWhole` runs the same plan, free space check, progress and summary for
it, and `SyncEngine.storeWhole` the same name check, tombstone check, writer lease, commit and record.
The bytes are checked in memory for size, CRC-32 and `PAR1` first. Bad bytes never touch a partial that
Bluetooth or Wi-Fi left. Good bytes are written from zero, read back, checked again and committed. They
take the place of such a partial, so both free space checks count a file without its partial, while the
progress total counts it whole. The listing never counts as whole, so it forgets no record. Since
a file may be refused, a Thing gets its `thing_source` with its first stored file and not with the listing. Its
callers are `:core:usb` ([transports](transports.md#usb-serial-console)) and `:core:imports`.

### Files a person chooses

`ArchiveImporter` in `:core:imports` takes any number of chosen files at once, the archive zip of the phone
(`ArchiveExport`), single recordings, or a folder of them. It reads each one through `ImportSource`, in slices, first
finds every recording and its place, then compares and stores them per sensor through `collectWhole` with
`sourceDevice = "import"`. Every file ends in one list of `ImportResult`, added, already here, or not added with a
`NotAddedReason`. Only what the operating system adds (`__MACOSX`, `.DS_Store`) is passed over and in none of them.

- **What a chosen file is** is read from its first bytes, never from its extension. The extension only picks the reason when
  they are neither a zip nor Parquet. Inside a zip, only an entry that ends in `.parquet` is read.
- **The zip** (`StoredZip`) must hold stored entries. A compressed or locked one is refused as a whole
  (`ZIP_COMPRESSED`), and so is the daily export (`DAILY_EXPORT`). The numbers in the zip are not trusted. Every
  range must lie in the file, no two entries may share a byte, and each entry's own header must agree.
- **The place in a zip or a folder** is its path, `<thing>/<archive name>`, or a card path from `thing=` on. The footer
  must name the same sensor, and the first row must lie in the day and the slot of a dated path, so a date that does not
  exist is refused too (`OTHER_TIME`). So is a file with more than 24 hours between its earliest and its latest row, told
  from the decoded rows. The longest real one spans 1,790 s. The index takes its times from the footer, so a file whose
  footer states other times than its rows have is `DAMAGED`.
- **A footer of an older version** is refused with `OLD_NAME`, in a zip and as a single file, since the app has no code that
  reads it ([history pipeline](history-pipeline.md#a-file-of-another-footer-version)).
- **The place of a single file** (`ImportPlace.ofSingle`) comes from the file. The footer names the sensor and the first
  row the day, since the board names a file after its first row. The name must agree with both. It may be `data_1300.parquet`
  or one that `stageCopies` gives, with a browser's ` (1)` or `-1` behind it. The number of a further file (`_02`) stands
  only in the name, so a file under any other name is refused and never placed by a guess. A file whose first
  row has no time has no place. Folders from `thing=` on that are no archive path, or
  that hold a second copy such as `data_1300-1.parquet`, must still be those of the sensor and the day.
- **The same or another file** is told by size and CRC-32, not by the size alone as for a board. Another file under a taken
  name is `CONFLICT`, and the stored copy stays. For a zip it is the CRC-32 its directory states, so a second import of a
  large zip reads none of the files that are here. A record whose file is gone does not count, the file is stored again. `SyncEngine` drops such a record before it stores other bytes in its place, so
  a failed write of the new record leaves a file without one, which the next import or the janitor takes in. An import that finds only such files writes a missing `thing_source`.
- **Before the store** the bytes must match their CRC-32, belong to their place, decode in every column and index. A
  single file has no CRC-32 from anywhere, so the second read must match the first.
- **A failure** of one file or one sensor leaves the others alone. Only a full storage ends the import.
- **Memory.** One recording at a time, at most 16 MiB (`MAX_FILE_BYTES`), and the directory of the zip, at most 100,000
  entries. A few kilobytes of Parquet can decode to gigabytes, so one file may cost 32 MiB of pages and values, 100,000 rows
  and 1,000 columns (`DecodeBudget`, [parquet](parquet.md#corrupt-files)). More is `TOO_LARGE`. The largest of 3,432
  recordings measured on 2026-12-26 has 88 KB, 180 rows and 74 KB of pages, and the widest has 88 columns.
- **The page of a browser** gets its turn after every 50,000 values or 5,000 zip entries (`Pauses`).

The checks alone took 2.2 ms for each file of 15 KB from a zip in Chrome on a MacBook Air, 2026-12-26
(`speedOfTheChecks`), with an archive in memory. The browser storage took 17.7 ms for each
(5.3 s for 300 files, [web](web.md)), so most of an import's time goes there and to the database.

## Planner (`SyncPlanner`)

The planner groups the listing by `HivePartition` (`Dated`, `Unsynced`, `Benchmarks`, `Legacy` or
`Other`), checks the names, and compares them with the archive index and the partials. The result is
`SyncPlan.toDownload` and `missingBytes`.
A `data_` file without a slot name (`DataFileName`, firmware decision 0007) goes to `SyncPlan.ignored`.
A STAC item beside a data file (`data_1300.json`) goes to `SyncPlan.sidecars`. Neither is downloaded,
and no screen lists or counts them (`SyncPlan.unread`). The diagnostics log counts the ignored ones. Both stay on the card. Verified files are skipped, so a resume only pulls what
is missing. Each controller attempt takes a fresh listing and archive snapshot. A listed file with no
phone copy and a `PrunedFiles` record of the same thing, name and size is `REMOVED`. The user
removed it in Settings, so it is not downloaded and counts as done. The engine checks that record once
more under the writer lease before it opens the file (`FileOutcome.Removed`). The FILE frame has no CRC, so
the size is the match. A phone copy always wins. A whole listing drops the records of names it no
longer has, since the device dropped that file. A run for one selected file and an incremental
listing keep them.
A `Dated` or `Unsynced` entry whose Hive path names another Thing than the session INFO is left out
of the plan too (`SyncPlan.otherThing`,
[device-identity.md](device-identity.md#files-from-another-thing-on-the-same-sd-card)).
`FileSyncState` is one of `NOT_SYNCED · PARTIAL · SYNCING · SYNCED · REMOVED · MISMATCH · INVALID_NAME`.

## Incremental listing

`ArchiveCollector.list` picks the listing for each run, on Android and iOS alike. Firmware that
has `LIST_SINCE` puts `ls`, the card's FAT serial, in STATUS. The collector reads `ls` from the
status the clock step already fetched on this session, or asks for one. Without `ls` the run sends
plain `LIST`. With it the run sends `LIST_SINCE` with the station's saved cursor, and the board
names only the files written since then, then `LIST_SINCE_END` with the next cursor. The cursor is
32 opaque bytes, kept per thing in the `list_cursor` table (`ListCursors`, `RoomListCursors`).
The phone reads only its first 4 bytes, the mount epoch, and sends the rest back unchanged.

The run sends the zero cursor, which asks for a whole listing and a first cursor, when

- the station has no saved cursor, or the saved one cannot be read
- `ls` is 0 (no card) or differs from the saved cursor's mount epoch (a new or reformatted card)
- this phone holds no file of the station, for example after the archive was cleared
- the audit is due, 24 h after the last whole listing, on the tenth run since it, or when the
  phone clock went back before it (`AUDIT_INTERVAL_MS`, `AUDIT_EVERY_SYNCS`). `StorageJanitor` makes it due
  for a sensor whose file is missing on the phone

A reply flagged `full` counts as a whole listing too, since the board walked everything. `ERROR`
11 is firmware without `LIST_SINCE`, and the run sends plain `LIST`. `ERROR` 1 on a saved cursor
is a cursor the board cannot read, and the run asks again with the zero cursor. A run for one
selected file always sends plain `LIST` and leaves the cursor alone.

`DeviceSession.listSince` checks that the count in `LIST_SINCE_END` matches the FILE frames, as
`LIST` does. The next cursor is saved only after the transfer, and only when every listed file was
saved, skipped or left for a reason a retry cannot fix (an unsafe name or a local conflict). A run
that throws, or one with a file that failed, keeps the old cursor, so the board names the same
files again. A walk that ends early sends no `LIST_SINCE_END`, so nothing is saved. An incremental
listing proves nothing about names it does not carry, so it never drops a `PrunedFiles` record.
A file the board keeps refusing, or one whose CRC never matches, holds the cursor where it was.
Each later run lists from there again, which costs a longer listing but never skips a file, and the
audit still runs on schedule.
Every listed file still passes the same size, CRC-32 and `PAR1` checks before it counts as synced.
The run's file total counts the files already on this phone that an incremental listing left out,
so progress and the finished message read as after a whole listing.
The Android Files screen merges an incremental listing into the last whole one by name
(`ManifestState.withNew`).

```mermaid
sequenceDiagram
  participant P as Phone (ArchiveCollector)
  participant B as Board
  P->>B: STATUS (or the one from the clock step)
  B-->>P: status push, ls
  alt no ls
    P->>B: LIST
    B-->>P: FILE x n, LIST_END
  else ls present
    Note over P: zero cursor if none saved, ls changed,<br/>no local files or the audit is due
    P->>B: LIST_SINCE cursor
    alt ERROR 11
      P->>B: LIST
      B-->>P: FILE x n, LIST_END
    else ERROR 1 on a saved cursor
      P->>B: LIST_SINCE zero cursor
      B-->>P: FILE x n, LIST_SINCE_END full, next
    else answered
      B-->>P: FILE x k, LIST_SINCE_END flags, next
    end
  end
  P->>B: OPEN, READ, CLOSE per missing file
  Note over P: size, CRC-32 and PAR1 checked per file
  Note over P: next cursor saved only when no file failed
```

## Integrity (`ParquetVerify`)

Synced ⇔ exactly `size` bytes **and** own CRC-32 == `OPENED.crc32` **and** head/tail `PAR1`. Then
committed without replacement through `AtomicFiles` under the **verbatim Hive path**,
SHA-256 calculated and recorded, then indexed in the Room `archived_file` table on both phones. An
`OPENED.name` that differs from the requested name is a `Mismatch`. A resumed partial that fails the
check is thrown away and the file is read once more from zero on the same handle. Nothing incomplete is
ever presented as data.

## Disk writes and Stop (#55)

The engine reads frames on the link and writes chunks through `ArchiveWriter`, one coroutine per
file on the injected `io` dispatcher. Its queue holds 2 chunks. When it is full the `READ`
callback suspends, so the next window is not requested until the disk caught up. The window is
the credit. A write failure is kept, the rest of the queue is dropped, and the file ends as
`Failed(storage = true)` with its partial kept for resume.

A file that settled (synced, mismatch, device `ERROR`) gets a normal `CLOSE`. A file that was
cancelled or failed mid-`READ` calls `oweClose(handle)` and returns. The link aborts the `READ`,
drains it, then sends the `CLOSE` and consumes `CLOSED` before the next request. There is no
`NonCancellable` close and no 3 s wait.

## Free space (#55)

Before any `OPEN`, a run needs the plan's missing bytes plus 32 MiB headroom in the Durable
class of `StorageBudget` (#60), through `requireRoom` in `ArchiveRoom.kt`. When they fit, it
reserves them. If not, it ends with `InsufficientSpaceException` and nothing is opened or
removed. Free space that cannot be read also opens nothing, but ends as a storage error and never as "not enough space". After a file fails to store, the check runs again for what is left, so a disk that
filled mid-run ends the run with its partial kept. Android uses `AndroidStorageBudget` and shows
"Not enough space on this phone". iOS uses `IosStorageBudget`, which takes the larger of the important usage figure and the plain free space (`IosVolumeSpace`), and ends as `STORAGE_FAILED`.

## Concurrent archive safety

The writer lease of the archive's one `DeviceCoordinator` (`core/sync`) guards OPEN through CLOSE in `SyncEngine`, including partial resume,
verification, immutable commit and Room indexing. Other devices with different file identities can
transfer concurrently. A second writer for the same identity waits cancellably and then rechecks
any committed destination against the current OPENED size/CRC/PAR1 and recorded SHA-256.
Identical content is reused without changing its recorded source. `alreadyArchived` excludes it from
worker new-file counts. Conflicting or corrupt existing bytes are retained and reported, never
replaced. `commit` also refuses an existing destination with `AlreadyCommitted` (`AtomicFiles.commitNoReplace`,
#60). The engine then adopts the existing file through the same size, CRC, `PAR1` and SHA-256
check, so a final that appears between the plan and the commit is never replaced. A crash between
the commit and the index record is repaired by `StorageJanitor` at the next start.
Every archive index write also takes the coordinator's thing gate, after the lease when there is
one. Sync, `ArchiveIndexRepair`, the janitor and `LegacyFileCleanup` share one coordinator per
archive, made once by Hilt on Android and by `IosArchive` on iOS, so the cleanup never interleaves
with a row written back for the same thing. Readers never take it. `ConcurrentArchiveTest` covers this on the
host. Concurrent transfers from real boards are not verified.

The per-address controller reserves interactive/background ownership and the manager rejects
competing full hardware IDs. Current proto 3 firmware has independent logical handles
per BLE connection and LAN peer. Phone ownership policy remains per physical device.
Files of an earlier thing on the same card are described in
[device-identity.md](device-identity.md#files-from-another-thing-on-the-same-sd-card).

## Archive layout (`ArchiveLayout`)

```
filesDir/archive/<thing>/<relative hive name>          verified, immutable (drop-in mirror of the SD card / tools/export_parquet.py)
filesDir/archive-partial/<thing>/<name>.partial         in-progress, chunks at absolute offsets
filesDir/archive-partial/<thing>/<name>.partial.meta    "<size> <crc32>" from OPENED
```

Root for names without a thing (`benchmarks/…`, `legacy-parquet/…`) is still
`archive/<thing uuid from info>/<name>`, so dated files sit at `…/<uuid>/thing=<uuid>/year=…`. The
repeat is on purpose, so two devices can never collide. Partials resume by absolute offset after a
re-`OPEN` confirms `size`/`crc32` are unchanged.

`ArchiveLayout` in `core/archive` builds every path above and decides the resume once.
`ArchiveLayout.resumeFrom` resumes at the partial's length only when the partial exists, its meta
decodes to the OPENED size and CRC, and it is not longer than that size. Anything else gives 0 and
the store resets the partial. Android `FileArchive`, iOS `IosArchiveStore` and the web's `OpfsArchiveStore` only do the file I/O.

## Lost window (`DeviceSession.read` + `SyncEngine`)

```mermaid
flowchart LR
  A[CHUNK.offset ≠ expected<br/>or READ_END.next_offset ≠ received] --> B[session drains that READ to its READ_END]
  B --> C[throw WindowLostException receivedUpTo]
  C --> D{attempt ≤ WINDOW_RETRIES 5?}
  D -- yes --> E[delay 300 ms × attempt, re-READ from own offset] --> A
  D -- no --> F[FileOutcome.Failed, next file]
  E -. counted .-> G["windowsRecovered → 'recovered N lost windows'"]
```

The **window** fails, never the sync, and the device's `next_offset` is never trusted over our byte
count. Continuity is checked **in the session**, so the "one request, one ordered reply" invariant
holds for every caller ([lesson](lessons-learned.md#protocol--sync)). `ProtocolViolationException`
is reserved for malformed streams (wrong handle, undecodable frame). The device's `max_read`
(16 KiB) is the `READ` window cap on **both** links and the window starts there. `ReadWindow.kt`
records why BLE does not start smaller. When `info.max_read` is missing the app uses `DEFAULT_MAX_READ`
4096. The window is also never above half the inbox budget of the link (`ReadWindow`).

Under the cap, each link adapts its window (`AdaptiveReadWindow`, #98, shared by Android and iOS
through `DeviceSession.readWindow`). A lost window halves it, rounded down to whole `CHUNK` frames
(`min(payload_max, 512 on BLE) − 7` bytes), never below 4 frames. Eight clean windows in a row add
one 4-frame step back, never above `max_read`. A reply that stalls past the first-frame or
inter-frame timeout on a link that is still up halves the window the same way. The link has
already sent `ABORT` and drained that `READ` to its terminal, so the engine asks again from its own
offset with the smaller window, under the same retry budget, and a timeout never counts as clean.
A send timeout, or a timeout past the budget, ends the attempt, and a reconnect starts again at
`max_read`. The size, CRC-32 and `PAR1` checks still gate the commit. The window lives as long as the link, so the next
file on a weak link starts small. The window changes only the `READ` length, the wire frames are
the contract's. The engine logs one line per real change. The lines go to logcat under the tag `SyncEngine` on Android and to the device log
through `syncLog` on iOS. A file that could not be stored is named there by its file name alone, never by its
folders, and a sensor id inside that name is redacted.

## Requests over the link (#55)

`DeviceSession` is a typed view over one `LinkSession`. It holds no lock, no drain and no poll.
Every request goes through the link's FIFO queue, and a request that failed or was cancelled
before its terminal frame is drained by the link's router before the next one is written (see
below). Views are cheap, so any number of them may share one link. `rawCommand` uses
`exchangeRaw` and returns the bytes as received until the terminal or 1.5 s of quiet.

`READ` keeps continuity. A gap marks the window lost, later chunks of that window are dropped
until `READ_END`, and only then `WindowLostException` is thrown, so a late window never reaches
the next `READ`. `LIST` and `LIST_SINCE` check the count in `LIST_END` or `LIST_SINCE_END` and
throw `ProtocolViolationException` on a mismatch, with the link still Ready.

`RequestSpec.of(request, kind)` picks the waits per transport. On Bluetooth it allows 20 s between
reply frames and normally 15 s for the first frame. WIFI_SCAN allows 20 s. OPEN, FLUSH and REBOOT
allow 60 s for the first frame. On LAN every wait is at least 30 s (`RequestSpec.LAN_REPLY_WAIT`).
The 30 s are the app's own choice. The firmware contract ("LAN transport") gives 15 s for the first frame, 20 s
for WIFI_SCAN and 20 s between frames. The app waits longer because the board can hold a frame for 30 s or
more while its send ring is full, and a phone with a shorter wait can time out first. OPEN, FLUSH and REBOOT keep 60 s on LAN too. The connection-open deadline is
separate, 180 s through `DeviceSession.over` to cover Bluetooth connect and bonding.
Timeouts carry `DisconnectCause.Timeout` with the failed phase.

## Link session (`core/sync` `link/`, proto 3, #54)

`DeviceSession`, `SyncEngine` and `ArchiveCollector` run on it. Android native
`TcpLinkDriver` and `BleLinkDriver` feed its `FrameSink`. `TransportLinkDriver` adapts the
demo sensor and compatibility `DeviceTransport` paths. iOS uses the connection's `IosLink`.

- One session per physical connection. A single router coroutine owns every reply frame. A
  request is registered before its write, owns the link until its terminal frame
  (`TerminalRules`, the only opcode to terminal table), and callers queue in FIFO order.
- The driver's reader never waits. Unconsumed reply bytes count against a budget (1 MiB LAN,
  256 KiB BLE) and passing it closes the link with `ResponseOverflow`.
- A cancelled, timed out or early-finished request is drained by the router at once, not by
  the next request. On a proto 3 peer it sends `ABORT` and waits for `ABORTED` too. Past its
  `DrainBound` (4096 frames, 4 MiB, 30 s) the link closes with `DrainExceeded`. A stopped
  reply ends in `ABORTED` naming the op plus `ERROR` 16 in either order, and a late `ERROR` 16
  never ends a later request. `ABORTED` op 0 with no reply frame yet ends the drain, because
  the device runs commands in order.
- `oweClose(handle)` queues a `CLOSE` without waiting. The router sends it once the request in
  flight and its drain have ended, consumes the `CLOSED`, and only then admits the next request.
  A stopped transfer uses it, so Stop returns at once and never waits behind the abandoned `READ`.
  Its 30 s wait for `CLOSED` starts once the `CLOSE` write is done, so a slow LAN write does not
  eat the reply wait. The write itself stays bounded by its 10 s write deadline.
- A close from the driver first forwards frames already received, so a reply just before EOF
  (`REBOOTING`, `BYE`, close) still reaches its caller.
- Reply timeouts measure progress, 20 s between frames on Bluetooth and 30 s on LAN. A timeout
  fails the request and keeps the link.
- The optional `Heartbeat` (LAN 120 s ping, 180 s deadline) reads only reader RX marks from an
  injected `TimeSource`. Nothing polls.
- Loss is a typed `DisconnectCause`. `retryable` is false for `Auth`, `Deliberate`,
  `FramingViolation`, `Rejected`, `Unavailable` and `UpdateFirmware`. `Rejected` is a peer the app refused after
  it answered (another identity, hardware held elsewhere, a failed setup step). A `BYE` refuses new requests and attaches its reason
  to the close. `peerClosedCause` types three reasons. `token-rotated` (10) is `Auth(TOKEN_ROTATED)`,
  `auth-failed` (3) is `Auth(TOKEN_REJECTED)` and `sessions-full` (4) is `Busy`. Any other BYE stays
  `PeerClosed(bye)`. `LanTokenPolicy.invalidatesToken(cause)` is true for both `Auth` token kinds.
  Android `TcpLinkDriver` applies `peerClosedCause` to a BYE at the handshake too. A Bluetooth GATT connect that fails
  with a plain status (`BleLinkDriver.ConnectFailedException`) is `Unreachable`, a connect timeout is `Timeout(OPEN)`.
- `open` applies `requireProto3`, so firmware below proto 3 ends as `UpdateFirmware`.

## Collection controller (`core/sync` `collection/`, #56)

`CollectionController` is one device's collection as a single state machine, from the tap to its
outcome. Preparation is part of the collection, so a lost link during `LIST` is retried like a
lost link during a `READ`. One controller per device, so two devices run independent machines.
Android `DeviceFacade` (#74) creates one controller per address. `DeviceLinkOwner` lends links
and handles idle connections and commands. Collection retry has one owner, the shared controller.
Workers pass an explicit LAN or BLE policy, a fresh mDNS target or a bounded bonded BLE connect,
and PROCESS protection from their WorkManager job. They never use interactive BLE or pairing.

```mermaid
stateDiagram-v2
  [*] --> Preparing: start(intent), PROCESS taken before the first suspension
  Preparing --> Preparing: CONNECT, CLOCK, LIST, PLAN
  Preparing --> Transferring
  Transferring --> Finalizing: every planned file has an outcome
  Finalizing --> Done
  Preparing --> Waiting: retryable loss
  Transferring --> Waiting: retryable loss
  Waiting --> Preparing: CONNECT, then a fresh LIST
  Preparing --> Failed: Auth, storage, device error, retries spent
  Transferring --> Failed
  Preparing --> Stopped: stop() or a Deliberate close
  Transferring --> Stopped
  Waiting --> Stopped
```

- **Ownership.** The controller job alone owns the PROCESS lease, the WIFI lease, the shared
  `Semaphore` permit and the lent `CollectionLink`. One outermost `finally` lets them go in reverse
  order, each step on its own, so an adapter that throws is logged by class and never keeps the
  permit or PROCESS held. Every lease is wrapped so it closes once, whoever calls it.
- **One lender.** A run started right after a Stop waits, before its permit and connect, until
  the stopped run let go of its link. A run stopped while it waits still ends after the one
  before it, so quick restarts keep the order. `LinkProvider.connect` that is cancelled after it
  lent a link releases that lend itself, since the controller never saw it. A connect must
  honour cancellation or end within a bounded time, or every later request of that device waits.
- **Logs never decide.** A `log` callback that throws is ignored, so it never changes an outcome.
- **PROCESS** is taken inside `start`, before the job is launched, and held in every non-terminal
  state, `Waiting` included. A refused PROCESS lease ends as `Failed(KeepAliveRefused)` with no
  connect.
- **WIFI** is held only when the link is LAN and the state is `Preparing(LIST or PLAN)`,
  `Transferring` or `Finalizing`. One `syncLeases` call runs on every transition. A refused WIFI
  lease is logged once and the collection goes on, since the lock only keeps the radio fast. It
  is asked again only after the link stops carrying data.
- **Stop** moves the state to `Stopped`, then cancels the job. Every transition holds one lock
  and checks by identity that its run still owns the state, so Stop always wins. Stop never
  closes the link. The abandoned request drains behind its `ABORT` and the link stays Ready.
  Each run owns a private copy of its intent, so a restart with the same intent object never
  lets the old job write. A job cancelled by its scope, not by `stop`, ends `Stopped(SYSTEM)`.
- **Retry.** A retryable `DisconnectCause` publishes `Waiting(attempt, retryAtEpochMs)`, waits per
  `RetryPolicy` (2 s doubling to 60 s, 5 attempts, no retry starts after 30 min) and starts again at
  `Preparing(CONNECT)` with a fresh `LIST`. An attempt that received bytes resets the count.
  A connect that finds nothing (`Unreachable` or `Timeout(OPEN)`, see `connectPhase`) retries only
  `RetryPolicy.connectRetries` times in a row (1), so an absent device ends fast. `Auth` and
  `Unavailable` (a `TransportUnavailableException` for radio off, missing permission or no adapter)
  fail at once with no wait, `Deliberate` ends `Stopped(APP)`. Spent retries end
  `Failed(Link(lastCause))`. Partial files resume by offset through the collector. The shared
  permit is handed back for the `Waiting` backoff and taken again before the next connect, so a
  device that is away never blocks one in reach. PROCESS stays held.
- **Outcomes** stay in `state`. `events` is a bounded channel of terminal states for one toast
  consumer and drops the oldest when nobody reads.
- **Logs** carry the intent id, state names, causes and counts, never names of networks, tokens or
  a PIN.

`StopSource.FGS_TIMEOUT` distinguishes
the Android service deadline from a user Stop. A generation-specific refused foreground start
ends only its protected intents as `Failed(KeepAliveRefused)`.

`CollectionSummary.files` is the scoped listing total. `newFiles` and `newBytes` count only
`Synced` outcomes with `alreadyArchived == false`, including outcomes from earlier retry
attempts. Worker summaries use those new totals.

## UI progress and terminal state

`CollectionState` is the authoritative Android lifecycle. `DeviceFacade` projects it to
`SyncProgress` for Files and notifications, keeping `running` true through preparation,
retry waiting and finalization. Done maps to COMPLETED, Failed to FAILURE and Stopped to
STOPPED. `SyncProgress.endReason` names why a run ended, set from
`CollectionState.endReason()` (below). Each reason has its own short message
(`DeviceMessage.SyncEnded`), pairing repair and not enough space keep their own paths. The last
`SyncProgress` and the archive summary survive a disconnect. The summary reads Room for the bound
thing and counts every archived row, like the Things card. `DeviceFacade.ownership` says
whether a device is idle, held by an interactive run or by a background worker. A restart during
cleanup takes over the old reservation and hands it back only after that run let go. A collection
that ends on a dead link clears it, so workers do not skip the device. PROCESS lease ownership determines service lifetime, even during terminal cleanup.
Per-file outcomes remain separate from controller failure. iOS receives typed `SyncResult`.
`CollectionState.endReason()` (in `SyncEndReason.kt`) gives the `SyncEndReason` for
`SyncProgress.endReason`. Done is COMPLETED, Failed uses `CollectionFailure.endReason()`, Stopped by
USER or APP is STOPPED and by SYSTEM or FGS_TIMEOUT is INTERRUPTED. Null while active or idle.

**Session errors end the attempt.** An `ERROR` about the session is not a per-file `DeviceError`.
`SyncEngine` rethrows `AUTH_FAILED`, `BUSY` and any `ERROR` with op 0 during `OPEN` or `READ`, so no
later file is tried in that attempt. The controller then decides, the same on both phones. `BUSY` is the
retryable cause `Busy`, so the run waits and starts again. `AUTH_FAILED` becomes `Auth(TOKEN_REJECTED)`
and ends the run at once. Any other `ERROR` with op 0 ends it as `CollectionFailure.Device`. A protocol
fault, such as a wrong handle or a frame that cannot be decoded, is `FramingViolation` and is not retried
either. The last two read as `SyncEndReason.OTHER`, with the `msg_sync_aborted` words
(`ArchiveCollectorTest`, `CollectionControllerTest`). Hardware that Bluetooth refused is `Rejected` with its
identity reason, reads as `DIFFERENT_HARDWARE` and is not retried.

**This phone's storage fails one file.** Every `ArchiveStore` and `ArchiveIndex`
call in `SyncEngine` (exists, open, write, sync, verify read, discard, commit, receipt) turns a
failure into `FileOutcome.Failed(storage = true)` for that file, `FileProblem.STORAGE` in the
summary, and the next file runs. The engine logs the file name, the exception class and its
message, never bytes or secrets. The bytes on disk stay as a partial for the next run. iOS ends such a
run with `SyncEnd.STORAGE_FAILED` (`msg_sync_end_storage`) and keeps the link. Android shows
`msg_file_failed` for that file. A directory at a final path is a per-file storage failure too
(`ArchiveCollectorTest`, `SensorSyncTest` on the simulator).

**The list after a sync differs per phone.** On Android the run's own listing is already on screen
(`collectionListed`). A run the user started reads the whole list again, before it publishes Done and
with its leases still held, only when that listing has a file the phone lacks or there is no listing
(`DeviceLinkOwner.collectionFinished`, `holdsEveryListedFile`). Then a file failed, or the board dropped
it and a short list could not say so. A file written during the run shows with the next one.
On iOS the run does not hand its listing to the screen. The Files page of the sensor lists on its own
lease, with a plain `LIST`, when the link comes up and after every run that leaves the link open, also when nothing was
missing (`IosDeviceFiles` in `FilesBridge.kt`). With no Files page open iOS sends no extra list.
On both phones a failed refresh keeps the files and the previous listing. On Android the post-sync derive
(`deriveAfterSync`) and the timeline report start after finalization in the link owner's scope, so a
derive that waits for a slow back-fill never holds the link, and the next collection can start
(`DeviceFacadeTest`, #125). The worker skips the second
LIST because its owned link closes after collection. Stop cancels finalization and retains its
own terminal reason.

**A refresh never blanks the listing** (`ManifestState`, `core/sync` commonMain `data/ManifestState.kt`). `Loading` and
`Error` carry the last `Loaded` in `last`. The plan comes from `last`, and the Files screen keeps
the list with "refreshing…" or "Refresh failed: …, showing the last listing." above it. Only a
new session on Android (`resetDerivedState`), or another thing on iOS, drops it. There is no blind retry
of `LIST` on the same session. A lost link reconnects and lists again. A timeout means the device is not
answering, and a second request would only queue behind the first.

**Explicit whole-device sync takes a fresh listing.** Android Sync all and Smart
Sync reserve the same operation gate before launching, take a fresh listing, and plan directly from the
returned snapshot and current archive, never from the plan on screen. A failed listing keeps known files
visible, reports a typed failure, starts no download and cannot say that all is up to date. The Files
screen hides its all synced message while the latest refresh is loading or failed. Stop and disconnect
also cancel preparation before the first OPEN (`DeviceFacadeTest`). The shared `DeviceSession.list` rejects a
FILE-frame count that differs from LIST_END on both phone platforms without delaying the next
request and with the link still Ready (`DeviceSessionTest`). These checks
cannot detect a firmware scan that silently skips card entries and reports its own smaller count.
The firmware must report scan failure instead of LIST_END in that case.

## Resume after a lost link

The shared controller alone retries an active collection, on both phones, by the retry rule
[above](#collection-controller-coresync-collection-56). A retry starts again at CONNECT, checks the clock
and lists again. Partial bytes are used only after a new OPENED confirms size and CRC. An Android worker is
also bound by its eight minute attempt. A link lost while no collection runs is
[another matter](transports.md#lost-link-and-reconnect).

## Smart Sync and state-changing requests

The clock is set automatically, before the list, by the rules in
[time-reconciliation.md](time-reconciliation.md#connection-and-storage). A clock check that fails does not
stop the collection of files over a healthy link.

`FLUSH`, `SET_CONFIG`, `REBOOT` (and `ble.clear_bonds` / `lan.rotate_token` inside `SET_CONFIG`)
remain explicit actions. Reboot, rotate token, forget bonds and pairing mode `none` need a
confirmation dialog. The automatic requests are `SET_TIME`, `GET_TOKEN`
and `lan.on=1` ([transports.md](transports.md#automatic-wi-fi-sync-and-token)).

`REBOOT` (0x0B) has exactly **one** source, the shared confirmation dialog of the Device page
(`DeviceConfigController`). Android sends it through `DeviceFacade.rebootAndReconnect()`, iOS through
`IosDeviceConfigSource.reboot()`. The dialog refuses it while a sync of that sensor runs, over
Bluetooth or Wi-Fi (`canDisrupt`), and each phone checks again before it sends (on iOS the Bluetooth run). Android takes the operation gate in the
same step, so a second confirm cannot send a second one. `DeviceSession.rawCommand` itself refuses
`REBOOT`, `SET_CONFIG` and manual `SET_TIME` (`RawCommandPolicy.DENYLIST`, `RawCommandRefusedException`) before anything is
written, and the Debug raw-command box keeps its own check as a second guard.

**Atomic command and collection admission.** `DeviceLinkOwner.tryBeginCommand` and
`reserveCollection` check and record ownership under one lock. Config, provisioning, token
fetch/rotation and reboot cannot run alongside a collection. `CollectionAdmission` excludes
interactive and worker collections process-wide, and the shared `CollectionBudget` caps
active transfers at two. A worker also supplies its run ID and bounded PROCESS protection.
Stop targets the controller intent and cleanup completes before ownership is released.

## Thing setup

`ThingSetupPolicy.needsSetup(advertFlags, config)` in `core/sync` is the one rule both
phones use to say a Thing still needs setup (#272). It reads the advert flags byte and the CONFIG page 1.
Both may be null when the phone has not seen them. It sends nothing and changes nothing. Only the board's own
word counts. The steps of its template without a bit never ask, because a sensor set up with another phone, an older
app or an older template has none.

- Advert bit 6 `setup` (`Advertisement.needsSetup`) set means setup is needed. CoreS3 `v6.24` and
  Waveshare `v2.18` set it (firmware #147).
- Page 1 `thing.setup` 1 means setup is needed.
- A fixed Thing without a cell on page 1 needs setup, the fact the board itself goes by. Older firmware
  reports no `thing.setup`, so there it is the only sign.
- Without bit 6 and without page 1, nothing is claimed.

`SetupPlan` merges the manifest, the device's setup record (`thing.setup_v`, `thing.setup_ack`, read
through `SetupAck`) and the app floors into the ordered steps both wizards walk.

- The steps keep the manifest order. Find, Pair, Permission and Done belong to the app and are never
  in a plan.
- A catalog id (`StepId.KNOWN`) is drawn by the app's own page, and any keys listed for it are ignored.
  Only location and mobility can be required, as only they have a fact on page 1.
- A board id whose `config_keys` survive `SetupPlan.fieldsOf` is a generic form. Those keys are board
  keys on page 7 only. A secret, an app key, a key under a reserved prefix (`ble.`, `wifi.`, `lan.`,
  `location.`, `thing.`, `owner.`, `sensor.`, `ntp.`, `up.`) and a type `ConfigFields.declared` cannot read are left
  out, and an action key always confirms. Without such keys an optional board id is dropped, and a
  required one is unsupported, so its page asks for an update of the app.
- Location is required on a fixed Thing whatever the manifest says. A `fixed` Thing, or a page with
  no `thing.mobility` that still reports a `location` object, needs an H3 cell in `location.cell`.
  Any valid cell counts. When the manifest omits location, a fixed Thing gets the app's own location
  step first, with no ack bit. A `moving` Thing never needs a cell. A mobility this build does not
  know is not fixed.
- A declared step is done when its fact holds and the device holds bit `i` of `setup_ack` for the
  plan's `setup_v`. A `setup_v` that differs reads as nothing done. Steps past the 31st are dropped.
- `SetupPlan.ackWith(ids)` is the `setup_ack` to send once steps are done or skipped, the device's bits
  plus their own.
- `SetupPlan.boardSetUp` is the rule above on page 1. The wizard opens no step for such a board
  (`SetupUiState.alreadySetUp`) and its Station page opens. Once a step shows, the walk goes on to its end, also in the wizard that
  takes over after Android ended the app (`goesOn`).
- `SetupPlan.manifestOf(info, served)` resolves the manifest from the board's served or bundled
  template, or `SetupManifest.NONE`.
- The wizard sets the bits. Next on a step, after any save, and Skip send
  `ConfigPatch.Builder.setupAck(setup_v, ack)` with the step's bit and the bits of steps hidden at
  this detail level, through `DeviceConfigController.ackSetup`. The page moves on only when the page 1
  read back holds those bits for that `setup_v`. A step with no bit, or a plan with no declared steps,
  sends nothing. Done sends the hidden bits still clear before it closes.

A caller passes advert flags only from an advert newer than its last page 1 read. Right after a
save, a cached advert can still carry bit 6 while a fresh page 1 already says setup is done. The
setup wizard confirms each step by reading page 1 again after its `setup_ack` write, as the firmware
[migration note](../../opensensor-space-firmware/docs/shared/mobile-migration.md) asks.

The bit does not enter `changeKey`, so it never starts a sync by itself.

`ThingSetupWatch` in `core/sync` applies the rule for My devices on both phones. Platforms only feed
it.

- The foreground Bluetooth scan gives each sensor's advert flags and when it was heard. Android reads
  the service data in `BleScanner`, iOS in `BlePhysicalLink` (`CompanionState.deviceFound` with the
  service data). An advert without service data gives null flags.
- Each page 1 read the user already starts (Device settings, the setup wizard Location page) calls
  `pageRead` with the read time. Android does it in `DeviceLinkOwner.recordPlace`, iOS in
  `IosDeviceConfigSource.recordPlace`. The watch never asks for page 1 itself.
- Advert flags count only when heard after that sensor's last page 1 read, as above. They then replace the
  page of a board that reports `thing.setup`, so a setup that another phone finished clears the need. A sighting with
  no heard time counts only before the first session end.
- `DevicesController` turns the needs into a `needsSetup` row flag and a `setupCount`. Only when
  exactly one sensor that was not dismissed needs setup and it was not opened this session does `setupOpens` emit it, a
  one-shot event My devices collects while it is on screen. `claimAutoOpen` caps these automatic
  opens at one per foreground session across all sensors. Any wizard that shows spends it too (`shown`), when it opens
  and when it closes. With two or more sensors that need setup, dismissed ones
  included, My devices shows one count chip that opens Find.
- `DismissedSetups` keeps the sensors whose automatic wizard was closed (`offerClosed`). `SetupController` reports it only for a run
  that opened as an offer and closed without pairing the offered sensor, so a wizard opened by a tap does not count. Pairing a sensor
  in the wizard takes it off the list (`added`), and forgetting a sensor does not. The list lives in a file of its own
  (`DismissedSetupStore`, the newest 64) that is in no backup, and it is never sent to a sensor and never logged. Until the phone read it after a start every sensor
  counts as dismissed, so no wizard opens too early. A choice counts at once, before it is saved.
- `TabNavigator.finishSetup` acts only while the My devices root is on top. An automatic open always
  lands on Find with the sensor offered (`SetupKey.offer`), added or not, so nothing connects until
  the user taps it. A tap on "Finish setup" resumes an added sensor at its first step not done. Any wizard run for a
  sensor spends its open (`opened`).
- Leaving the foreground calls `endSession`, which forgets the page 1 reads, the opens and the cap,
  and skips any advert heard before it. A scan result kept from the last session cannot open the
  wizard, and firmware without bit 6 asks again only after a fresh page 1 read. All of this stays in
  memory. Only the dismissed sensors outlive the session.
- The watch sends nothing. Pairing stays the user's tap on Find, and every save stays an explicit
  SET_CONFIG from the wizard or Device settings.

## Uses → affects

| Edit… | Affects… |
| --- | --- |
| `WINDOW_RETRIES` / backoff | `SyncEngineTest`, "recovered N" copy, worst-case file time |
| `FileArchive` paths | Export zips (byte-exact mirror), `HistoryIndexer` file lookup, `data_extraction_rules.xml` (`archive/` in device transfer) |
| `SyncEngine` post-verify upsert | `archived_file` row + index columns ([data-model.md](data-model.md)), `HistoryDeriver` signature (`name:crc32`) |
| `DeviceSession` request/terminal mapping | `TerminalRules`, `DemoSensor`, `FakeArchiveDevice` |
| `CollectionState` and typed disconnect causes | facade progress, active retry, service loss and worker result mapping |
