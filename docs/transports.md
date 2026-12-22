# Transports, BLE, LAN, pairing, the token, reconnect

**Scope:** the two byte pipes behind `DeviceTransport`, how `DeviceLinkOwner` picks one, pairing, the LAN token lifecycle, link loss.
**Code:** Android `data/ble/BleLinkDriver.kt`, `BleScanner.kt`; `data/lan/TcpLinkDriver.kt`, `LanDiscovery.kt`, `LanWifiLock.kt`; `data/TransportFactory.kt`; `data/DeviceConnectionManager.kt`, `DeviceFacade.kt`, `DeviceLinkOwner.kt` (`connect`, `tryLan`, `reconnectLoop`, `activeTransport`), `DeviceIdentityClaims.kt`; `ui/permissions/LanPermission.kt`. Shared in `core/sync` commonMain: `data/ble/DeviceTransport.kt`, `DeviceSession.kt`, `FrameRecorder.kt`, `SnapshotPoller.kt`; `link/LinkSession.kt` (`Heartbeat`); `data/lan/LanTokenPolicy.kt`, `LanFailure.kt`, `LanHandshake.kt` (the HELLO verdict and the LAN limits of both phones); `data/DeviceContinuityPolicy.kt`, `TransportSelector.kt`, `ConnectionIntent.kt`. LAN framing (`len` u16 LE plus body) has one reader per phone. Android reads it with `core/protocol` jvmMain `LanFraming.kt` (`read`, `write`, `handshake`), and iOS splits socket bytes with `LanFrameBuffer` in `ios/App/LanFraming.swift`, which lends each body in place. Both take their limits from `LanProtocol.kt` and `LanHandshake.kt`.
**Related:** [protocol-quickref.md](protocol-quickref.md), [sync-engine.md](sync-engine.md) (what runs on top), [background-sync.md](background-sync.md) (unattended links, WifiLock).

## Choosing a link

```mermaid
flowchart TD
  C[connect address] --> Q{thing discovered on mDNS<br/>AND token stored?}
  Q -- yes --> L[TcpLinkDriver OSS1 handshake]
  L -- HELLO --> R[Ready · chip Wi-Fi LAN]
  L -- ERROR 14 / BYE 3 / BYE 10 --> X[clear token, mark stale] --> B
  L -- ERROR 7 / timeout / bad HELLO --> B[BleLinkDriver]
  Q -- no --> B
  B --> R2[Ready · chip Bluetooth]
  R2 --> T{proto ≥ 3 AND no token<br/>or stale?}
  T -- yes --> G[GET_TOKEN once → known_device.lanToken]
```

On Android, My devices **Scan** searches Bluetooth and `_ossync._tcp` mDNS from one action.
Existing access permits discovery while the screen is visible; the tap requests any missing
Bluetooth and Local Network permissions. Each radio can still show results if the other is
unavailable. LAN-only results without an enrolled Bluetooth identity and saved token are
informational. Opening an enrolled sensor never asks for Bluetooth. With Bluetooth allowed and on it uses the AUTO rule below. Otherwise,
a known sensor with a saved token, thing and current mDNS discovery may open LAN only. That
path has no BLE fallback or BLE auto-reconnect; if LAN cannot connect, its archive remains
available offline. Reconnect on the thing page is the tap that asks for Bluetooth. `TransportFactory` throws `TransportUnavailableException` (RADIO_OFF,
PERMISSION_MISSING or NO_ADAPTER) before any Bluetooth open. Connect and collection turn it into
`DisconnectCause.Unavailable`, which is never retried, and say which one applies.
A LAN connect refused with EPERM, the Local Network permission refusal, is the same
`Unavailable(PERMISSION_MISSING)` (`SocketErrors.connectException`), never a retried UNREACHABLE.

`TransportPreference.AUTO` is the rule above; `GET_TOKEN` and the Developer *Fetch token* force BLE. Any LAN
connection failure falls back to BLE with no message, the cause goes to the diagnostics log. After connection, INFO must pass
`DeviceContinuityPolicy` before identity is persisted or files collected; a mismatch closes the
attempt and surfaces an error. Enrollment stays keyed by the Bluetooth address on both pipes.
The [canonical firmware contract](../../opensensor-space-firmware/docs/shared/ble-sync-protocol.md) owns the UUIDs,
advertising and mDNS names. Boards advertise `OS-xxxx` and publish the mDNS host `os-xxxx.local`,
where `xxxx` is the last four hex digits of `device_id`. Both phones find boards by the GATT
service UUID alone (Android `ScanFilter.setServiceUuid`, iOS `scanForPeripherals(withServices:)`)
and Wi-Fi boards by the `_ossync._tcp` service type, so the app has no name prefix. The advertised
name and the DNS-SD instance name are display data only. Identity comes from INFO `dev` and
`thing`. A Wi-Fi service is matched to a known Thing by its TXT `thash` alone (`LanServiceMatch`).

`DeviceConnectionManager` owns one controller per enrolled public Bluetooth endpoint. Each has
its own session, reconnect, manifest and sync state; selecting another device does not close it.
`DeviceIdentityClaims` refuses a second active controller claiming the same full hardware ID, so
two apparent endpoints cannot create duplicate collection sessions for one physical device on the same phone. Operations remain
serialized within each GATT pipe and each session. LAN transfers hold independent leases on a
shared `LanWifiLock`; the last transfer releases it.

## Concurrent Wi-Fi collection

Android `TcpLinkDriver` forwards frame bodies directly to the connection's `LinkSession`.
The socket reader never suspends on a reply consumer. The shared byte-budget inbox and
router bound response memory and close on overflow, while STATUS and LIVE are snapshot
streams. `TcpLinkDriverTest` and `LinkSessionTest` cover routing, startup and closure on the
host. Those tests do not qualify radio throughput.

The shared firmware supports up to three LAN clients per sensor alongside its
single BLE connection. Each phone has an independent file handle and offsets;
one phone connecting or opening a file does not disconnect another. A full
sensor returns busy instead of replacing an active phone. Each phone still
obtains its LAN token through Bluetooth pairing once, then reconnects over the
same local Wi-Fi without internet.

Android already keeps separate controllers for several sensors and limits
concurrent file transfers to two per phone. Its existing framed TCP transport
uses the same protocol with the firmware's multi-client pool. iOS collection
support and its validation scope are documented in [ios.md](ios.md).
Both phones start each `READ` at the advertised `max_read` and drop below it only after a lost or
timed-out window. Both sockets set TCP no-delay (`TcpLinkDriver`, `LanPolicy.swift`). Throughput
work never shrinks the LAN window or removes an integrity check. Firmware scheduling and radio
behaviour belong to the firmware
[LAN performance guide](../../opensensor-space-firmware/docs/shared/lan-performance.md).
Real multi-phone/multi-sensor throughput and radio behavior require phone and
board qualification; host tests alone do not establish these results.

On iOS the one Bluetooth link and each Wi-Fi session close once nothing holds them. Leaving a
sensor page asks for an idle close. While a run, a Collect all step, an Auto-sync step, a token
request or a GATT exchange holds the link, the close waits and runs when that work ends. Debug,
Device settings and Files lease the link straight from Kotlin. `IosLink.onLeaseChange` takes any
number of listeners, so the Wi-Fi idle close (`IdleSessions` in `ios/App/RunSlot.swift`) and the
heartbeat both hear the last lease end, and the waiting close runs then. Opening the sensor again
before that keeps the session. Both transports listen through `whenLeasesEnd`, which holds no
reference to the link, so a replaced link is freed. A
Bluetooth link that drops under a run is dialled again by the shared controller, and My devices
shows it reconnecting with the run's progress. A paused Wi-Fi run shows the same way. Stop calls
`SensorCollections.stopUserRun`, which finds the run by its sensor in any letter case and ends it in
every phase, also while it waits to retry or dials again before INFO named the sensor. It ends only
a run the user started (`RunOrigin.USER`), and drops that sensor's interrupted user run so it
never resumes. Collect all and Auto-sync keep their own cancel. Each
transport keeps the sensor of its run (`OwnedRun`) from start to result, so Disconnect and Forget
close a run with no connection. They also call `SensorCollections.stop`, which ends every run of
that sensor in any phase and leaves other sensors alone. `SensorCollections.isActive` matches the
sensor in any letter case too. Each new
Wi-Fi run counts its files from zero. Core Bluetooth reports no bonding step, so iOS never shows
the pairing phase, and a lost bond shows as a failed link until the next connect or Forget.

## Side by side

| | Bluetooth LE (`BleLinkDriver`) | LAN (`TcpLinkDriver`) |
| --- | --- | --- |
| Discovery | GATT scan for the service UUID (`BleScanner`), any advertised name, timeboxed by `ScanPlan`: `LOW_LATENCY` until 2 s after the first result or 10 s, then `BALANCED`, stop at 45 s; initial starts and restarts share a process-local five-starts-per-30-s budget with `AdvertFlagScan`. Exhausted discovery returns a scan failure without a radio start. Step down and flag re-registration reserve one slot for discovery. The policy is conservative, Android vendor limits and process restarts can differ. My devices folds adverts in `NearbyAdverts` (seen map at most every 250 ms, Room `touch` at most once per device per 60 s) | mDNS `_ossync._tcp` via `NsdManager` (`LanDiscovery`), TXT `proto`/`thash`/`fw`. `thash` is matched against the hash of each known Thing (`LanServiceMatch`), and a service with no valid `thash` is skipped; browsed only while the app is started and the permission is held |
| Auth | LE Secure Connections bond; passkey/PIN modes require encrypted, authenticated access; explicit lab `none` mode uses encrypted Just Works without MITM authentication | `"OSS1"` + 32-byte token, obtainable **only** over BLE; the socket itself is unencrypted by contract and does not authenticate server identity |
| Framing | one notification per frame; `payload_max = min(MTU − 3, 512)`, Android silently drops notifications above the 512-byte GATT attribute limit; control requests ≤ 512 B | `len` u16 LE + frame; `payload_max` from `HELLO` (1024), `mtu` reports `payload_max + 3` |
| Pushes | `status` / `live` characteristics. The firmware omits a snapshot notification larger than `MTU − 3` (snapshots are at most 480 B), so below MTU 483 the phone also long reads both every 10 s (`SnapshotPoller` on Android, `BleSnapshotReads` on iOS). Reads start once setup is done and stop with the link. On Android a tick skips while a transfer holds or borrows the link, and otherwise queues behind other GATT ops on `opMutex`. It runs whenever the session is open, also with the app in the background while a link the UI opened stays up. On iOS a tick skips while a run, command, lease, token request or any GATT op holds the link, and runs only while the link is kept for on screen or running work | `STATUS` 0x48 / `LIVE` 0x49 frames, **demultiplexed by type byte in the transport's single reader loop**, they may sit between two `CHUNK`s; `DeviceSession` is byte-for-byte identical for both pipes |
| Liveness | GATT link state | `STATUS` keep-alive after 120 s idle, link declared dead after 180 s without a byte (`Heartbeat.LAN`, read as `LanHandshake.KEEPALIVE_AFTER_IDLE` and `IDLE_BOUND`). iOS checks both every 15 s |
| Timeouts | connect 15 s unattended (`BACKGROUND_BLE_CONNECT_MS`), `requestMtu` 10 s | `LanHandshake.CONNECT_TIMEOUT` 5 s, `HELLO_TIMEOUT` 8 s, `STATUS_PUSH_WAIT` 10 s (`readStatus`), `LIVE_PUSH_WAIT` 15 s (`readLive`), the same on both phones. Replies wait at least 30 s (`RequestSpec.LAN_REPLY_WAIT`) |
| Framing loss | n/a (per-notification) | zero-length or oversize frame, or EOF mid-frame → close the socket (a resync could deliver a wrong `CHUNK`) |
| Kept alive by | `dataSync` foreground service during a transfer; nothing while idle | the same + `LanWifiLock` only while a LAN transfer runs |
| Serialization | **one GATT op at a time**, `opMutex` around every read/write/descriptor call; a callback completes the pending op only when its kind and characteristic match (`PendingGattOperation`), so a late callback is dropped | one socket, one reader loop |

Both phones read one `LanHandshake` in `:core:sync`. Android `TcpLinkDriver` uses it directly and
iOS `LanSession` reads it through `SyncWire`, so neither holds a LAN number of its own. The TCP
connect gets 5 s. A connect on a LAN takes milliseconds, so a slower one is a stale mDNS record
or a sleeping radio, and falling back to Bluetooth is faster than waiting. HELLO gets 8 s from the
token write. The device answers at once, and the extra time covers a device busy writing its card.
These are the values Android ran on the bench.

## Pairing (BLE)

The bond-state receiver is registered with `RECEIVER_EXPORTED` on purpose. `ACTION_BOND_STATE_CHANGED`
comes from the Bluetooth app, a privileged app that does not run as the system UID, and
developer.android.com ("Context-registered receivers") says a `RECEIVER_NOT_EXPORTED` receiver misses
broadcasts from such apps. The action is protected, so no other app can send it.

Display-equipped firmware shows a random six-digit pairing passkey; headless firmware uses a
per-device fixed PIN obtained through the owner's physical provisioning path. Android handles
the pairing dialog. `createBond()` before first characteristic access if unbonded; GATT status 5 / 15 / 133
during pairing → wait for `BOND_BONDED`, retry the operation once. Reconnects are silent.
`allowBonding = false` (unattended path) treats "not bonded" as a failure, never a passkey dialog
nobody can answer. MTU < 247 is refused.

### Reset, reflash and identity continuity

The wire INFO has no cryptographic fingerprint. `dev` is a salted 12 lowercase hex id the board makes once (#172),
`thing` is a random UUID persisted in NVS `parquet/thing`, `boot` is a fresh random identifier per boot,
`fw` is a text label and `dict` hashes the telemetry dictionary, not the firmware binary. `desc`
is the first 16 hex of the SHA-256 of the board template the firmware serves over
`GET_DESCRIPTOR`. Both links fetch it after open, BLE only once bonded, see
`docs/protocol-quickref.md`.
Advertising names, the 16-bit advertising boot suffix and mDNS TXT are public hints, not
authorization to replace trust. LAN HELLO identity checks detect inconsistencies, but the current
plaintext bearer-token handshake authenticates the phone rather than the server.

| Observed change | Implemented app policy |
| --- | --- |
| Same enrolled endpoint/full hardware ID/thing; new boot, firmware or dictionary | Accept the connection; refresh the manifest and use the normal resume policy |
| Same enrolled BLE endpoint and thing; changed hardware ID and an INFO `fw` other than the last session's | The reflash that salts `dev`. Pin the new hardware ID quietly (`hardwareRepinned`) over bonded BLE only |
| Same enrolled BLE endpoint/full hardware ID; changed thing | Preserve old history, record a new thing epoch, clear old LAN token/port and refetch over BLE |
| Changed thing learned over LAN | Reject; reconnect over the enrolled BLE link before accepting a generation |
| Changed full hardware ID otherwise or over LAN, missing previously pinned ID, malformed ID or changed endpoint | Reject automatic continuity; replacement needs explicit enrollment/ownership handling |
| Legacy optional `dev` absent; same thing | Allow generic collection; a new thing cannot be automatically linked without a previously matching full hardware ID |

Normal reset and uploads that preserve NVS should retain thing, BLE bonds, LAN token and Wi-Fi
configuration. A full NVS erase creates a new thing/PIN/token and loses bonds and provisioned
Wi-Fi. Android may still report `BOND_BONDED` after firmware lost its keys. The app does not silently
forget bonds, downgrade security or pair from a worker: stale-bond repair requires the foreground
and Android's pairing/settings interaction. There is no guaranteed fully automatic reconnection
after all device trust material is erased, nor a hidden `removeBond` recovery path.
The app recognises the stale bond and stops retrying with `Auth(BOND_MISSING)` and the pairing
repair banner from `ACTION_KEY_MISSING` (API 36), a link close with HCI 0x06 or 0x3D, or, below
API 36, the second consecutive peer or host close (19 or 22) of a bonded link that had reached
the bond check or the CCCD writes but was not yet Ready (`BleStaleBondDetector`). The same closes
during the settle, service discovery or MTU only show the repair hint and keep the normal retries,
because Android may encrypt a bonded link right after connect but flaky stacks also drop there.
133 and a bare disconnect never count. No stale bond on a phone has produced them, while healthy
bonds do at the edge of range.

A stored token the board no longer accepts fails the first `OSS1` handshake with `ERROR` 14 and
is cleared (`LanTokenPolicy`, Android Room and iOS Keychain alike). The next Bluetooth connection
fetches the new one quietly. The app has no NTP settings, so NTP runs on the firmware defaults.

Thing generations preserve the original archive and Hive paths; they do not reparent old data
([data model](data-model.md#thing-generations-and-device-continuity)). The policies and migration
are covered by host checks; multi-device radio behavior, erased-NVS Android recovery and fingerprint
replacement have **not been verified on a phone**. Measured runs remain in the
[CoreS3 bench record](../../opensensor-space-firmware/docs/boards/m5stack-cores3/bench-verified.md#phone-over-lan-and-ble-oneplus-7-pro-android-16);
other boards need their own records.

## Automatic Wi-Fi sync and token

Below the Developer level the owner never sees the token or the Sync over Wi-Fi switch. Both
phones run the same shared rules (`LanTokenPolicy`, `LanAutoEnable`) once per Bluetooth connection.

- **Token.** A connection over Bluetooth with protocol 3 or later and no stored token sends
  `GET_TOKEN` and stores the answer, with no message. A refused or timed out `GET_TOKEN`, or a
  full client pool, is logged and tried again on the next connection. A sensor reset (a new
  thing generation) clears the old token and the same connection fetches the new one.
- **Wi-Fi sync on.** A sensor that reports `lan.on=0` gets `SET_CONFIG lan.on=1` once
  (`LanAutoEnable`, `DeviceSession.enableLanOnce`). Old firmware without the field is left alone.
  At Developer the switch is shown and its state is respected, so a Developer may keep it off.
  The setting lives on the sensor, so a second phone below Developer turns it back on at its
  next Bluetooth connection. This is intended. Wi-Fi sync is the default every owner gets, and a
  Developer who needs it off for a test keeps other phones away from that sensor meanwhile.
  A switch that is cancelled, answered BUSY or left unanswered is tried again on the same
  connection. Any other error reply is the sensor's answer and keeps the once per connection claim.
- **Last Bluetooth drop.** BLE never sends `BYE`, so after the config step each connection sends
  `GET_DIAG` once (`DeviceSession.lastBleDropOnce`, read only). The newest Bluetooth event of the
  ring (link 0) goes to the device log as its reason, errno or HCI code and boot, through
  `DisconnectEvent.describe`, on Android to the sync diagnostics and on iOS to the sync log. BUSY
  asks again on the next run of that connection. `ERROR` 7 `"mtu"` on a link too narrow for the
  header, and any other reply, keep the claim.
- **Token fetch on iOS.** The quiet fetch stays wanted until the link is idle and a request
  starts, so a command in flight only delays it. A fetch the user did not ask for that wedges the
  link closes it with the plain disconnected notice, never an error.
- **No prompts.** None of this browses mDNS. The Local Network prompt comes only from the Scan
  tap on My devices or the Developer Allow button. A background run never asks for it. Setup Find
  scans over Bluetooth only. On iOS a phone updated with Wi-Fi sync access already in the
  Keychain counts as having asked once, so on-screen browsing keeps working after the update.
- **Developer.** The Sync over Wi-Fi card, the no-token tag on My devices, Fetch token and
  Rotate token stay on the Device page.

## LAN token lifecycle

`LanTokenPolicy` (pure, unit-tested). `DeviceLinkOwner` clears the stored token whenever `invalidatesToken(cause)` holds for a LAN close. The clear is one conditional update on the ciphertext that link authenticated with, so a token renewed meanwhile survives. A clear, not only a stale mark, because a stored token is never fetched again.

```mermaid
stateDiagram-v2
  [*] --> None
  None --> Stored: BLE session Ready, proto ≥ 3 → GET_TOKEN
  Stored --> Stored: LAN HELLO ok
  Stored --> Stale: LAN ERROR 14 or BYE 3 (refused) → lanToken cleared
  Stored --> Stale: LAN BYE 10 (rotated), at the handshake or mid-session → lanToken cleared
  Stale --> Stored: next BLE session refetches quietly, Android and iOS
  Stored --> Stale: unreadable encrypted value → token + port cleared
  Stored --> Stale: verified BLE thing-generation change → token + port cleared
  Stored --> None: Forget device / deliberate Rotate token
```

`known_device.lanToken` (nullable) holds AES-GCM ciphertext. Rows read through the DAO, and so
every ViewModel, see only that ciphertext, enough for `hasLanToken`. The plaintext hex comes only from
`LanCredentialStore.lanCredential(address)`, which `DeviceLinkOwner` calls at the moment it builds a LAN
transport (`tryLan`, the facade `syncInBackground` worker path). **Never logged, never displayed**: `KnownDevice.toString`,
`Frame.Token.toString`, `FrameRecorder` and the raw-command view redact it. Startup finishes the
one-time plaintext migration before Auto-sync scheduling or triggers can read credentials. Failed GCM
authentication (`AEADBadTagException`, which is also what a regenerated key gives), a key Android
invalidated for good, or a malformed `enc1` value clears only the token and port, keeps the
known-device row, and falls back to BLE. The next bonded BLE session fetches a fresh token. A
`KeyStoreException`, an `UnrecoverableKeyException` or another transient Keystore error keeps the
credential and uses BLE for this connect only.
An accepted same-hardware thing-generation change also clears the token and port before the
post-INFO identity write and requests a fresh token on that BLE connection. Rejected identity changes
cannot overwrite credentials or trigger automatic trust replacement.
Any LAN failure other than `AUTH_FAILED` keeps a readable token. Unrelated DAO/programmer failures are
not converted into token loss ([data-model.md](data-model.md#backup)).

The LAN probe in `tryLan` is removed from the session slot and its transport is closed on every
failure path, including an unexpected exception and cancellation, and an unexpected exception falls
back to BLE like a connect failure.

## Lost link and reconnect

`DeviceLinkOwner` owns idle UI reconnect, three attempts five seconds apart under the
normal transport rule. It checks the connection claim and collection reservation before
starting, so it cannot race a new collection or deliberate disconnect. `cancelReconnect`
invalidates even an idle retry decided by the watcher but not yet launched.

An active collection suppresses that idle watcher. `CollectionController` owns its typed
loss handling and retries from CONNECT and a fresh listing, including loss during preparation.
PROCESS stays held through retry waiting and finalization. The foreground service follows
those leases.
See [collection retry](sync-engine.md#resume-after-a-lost-link).

## `REBOOT` reconnect

After `REBOOTING(delay_ms)`: wait `delay_ms`, drop the session, wait `REBOOT_RECONNECT_DELAY_MS`
6 s, reconnect with the normal rule. `ble.*` changes show as pending (`CONFIG.flags` bit 0) until then.

## Local-network permission (API 37+)

**Path B, broad `ACCESS_LOCAL_NETWORK` runtime permission**, not the per-device picker
(`DiscoveryRequest.FLAG_SHOW_PICKER`): the app manages devices persistently and reconnects on its
own. It is in the NEARBY_DEVICES group with the Bluetooth permissions so it is *usually* granted with
them, but a runtime permission can be missing while its group is granted, and below API 37 the
constant does not exist. `LanPermission` returns "granted" below 37 and asks above; a denial hides
LAN with an explanation while BLE keeps working. `INTERNET` covers these local sockets
and the anonymous, read-only GETs of the public feed, the basemap and a board template behind
the "Show public sensors" switch. The phone uploads nothing
([devices-and-discovery.md](devices-and-discovery.md#network-boundary)).

## `NsdManager` two code paths

API 34+: `registerServiceInfoCallback` (continuous, `getHostAddresses`). API 31–33: one-shot
`resolveService`, which rejects concurrent calls (`FAILURE_ALREADY_ACTIVE`) → resolves are queued.

## Link rules

| Question | Decision |
| --- | --- |
| `HELLO.payload_max` ≠ 1024 | Trusted from 64 to 1024 (`LanHandshake`). Both phones refuse a HELLO outside that range. Longer frames are a framing error that drops the link. Before `HELLO` the cap is 1024. |
| `LIST_SINCE` on either pipe | The same frames on Bluetooth and LAN. A `payload_max` below 48 cannot carry `LIST_SINCE_END` (the firmware would answer `ERROR` 7), so the app sends plain `LIST` instead. |
| LAN `readLive()` / `readStatus()` | Nothing can request a `LIVE`, so `readLive` returns the latest push or waits ≤ 15 s; `readStatus` returns the latest push or sends `STATUS` and waits ≤ 10 s. |
| `WIFI_SCAN_END.status` ≠ 0 | The scan's error (15 → "Wi-Fi unavailable"), not partial success; APs received before it are discarded. |
| `LOG` slices | Kept as bytes, decoded after concatenation (a boundary may split UTF-8). `LOG_END.returned` ≠ bytes received → "a slice may be missing" but the text is shown (for humans, not data). |
| `SET_CONFIG` recording | Recorded as opcode only (PSK is a secret); `Frame.Token` redacted. |
| Secrets on LAN | A patch with `wifi.psk`, `ble.pin` or an upload key (`up.s3.key_id`, `up.s3.secret`, `up.sc.key`, `up.az.sas`, `up.az.sas.add`, all `ConfigPatch.carriesSecret`) goes over Bluetooth only, which is encrypted. The check is the pipe kind, not the pairing mode, so pair mode `none` (encrypted, no MITM protection) is lab only per the firmware docs. `DeviceSession.setConfig` reads the real driver kind (`LinkSession.kind`), not the screen label, and throws `SecretNeedsBluetoothException` before writing on LAN. iOS borrows the Bluetooth link alone for such a patch (`bluetoothLinkFor`). The snackbar offers Reconnect over Bluetooth (#155). |
| Demo "LAN" | `DemoSensor(simulateLan = true)` is not a socket: `payload_max` 1024 and `GET_TOKEN` → `ERROR` 13. The real pipe is unit-tested over loopback (`TcpLinkDriverTest`) and otherwise only on hardware. |

## Uses → affects

| Edit… | Affects… |
| --- | --- |
| `DeviceTransport` interface | all three transports, `DeviceSession`, `DeviceLinkOwner`, `TransportFactory` |
| `TcpLinkDriver` reader loop | push demux (`LIVE` between `CHUNK`s), `TcpLinkDriverTest` asserts it |
| `BleLinkDriver.allowBonding` / timeouts | `AutoSyncRunner` path (`bleUnattended`), a passkey dialog in the background is a bug |
| `LanTokenPolicy` | `DeviceLinkOwner.tryLan`, token refetch after Ready, snackbar copy |
| `DeviceContinuityPolicy` / `DeviceIdentityClaims` | INFO acceptance, thing epochs, credential renewal and prevention of duplicate physical-device owners |
| `DeviceConnectionManager` | per-device ownership and snapshots; selection must not close another controller |
| `LanDiscovery` TXT parsing, `LanServiceMatch` | `BackgroundSyncPolicy.linksFor` (thing match), Device screen LAN card, iOS `LanDiscovery.swift` through `CompanionState.lanThing` |
| `DeviceFacade.activeTransport` | the top-bar chip on four screens |

## Automatic UTC on connection

After verified INFO identity and before any archive listing, Android automatically sends the
phone's UTC through SET_TIME. iOS does the same when its Bluetooth connection becomes ready;
LAN collection synchronizes before the listing. A successful Bluetooth handshake is reused by the
immediately following collection on that connection. A failed handshake leaves UTC unconfirmed and permits collection of the
files with a slot name if the transport survives; later connections retry automatically. Manual clock buttons, consent settings and raw SET_TIME commands
are unavailable on both platforms.

The shared session sends epoch seconds plus microseconds and falls back to the legacy
seconds-only request only on MALFORMED_REQUEST. Reconciliation records the acknowledged UTC
and device monotonic pair, bound to the full thing and boot identity from INFO or HELLO.
A legacy reply contributes whole seconds only; request fractions are never invented in an
acknowledgement. Hardware radio and power-loss qualification remains separate from host tests.
