# Transports, BLE, LAN, USB serial, pairing, the token, reconnect

**Scope:** the two byte pipes behind `DeviceTransport`, how `DeviceLinkOwner` picks one, pairing, the LAN token lifecycle, link loss, and the client for files over the USB serial console.
**Code:** Android `data/ble/BleLinkDriver.kt`, `BleScanner.kt`, `data/lan/TcpLinkDriver.kt`, `LanDiscovery.kt`, `LanWifiLock.kt`, `data/TransportFactory.kt`, `data/DeviceConnectionManager.kt`, `DeviceFacade.kt`, `DeviceLinkOwner.kt` (`connect`, `tryLan`, `reconnectLoop`, `activeTransport`), `DeviceIdentityClaims.kt`, `ui/permissions/LanPermission.kt`. iOS `ios/App/BluetoothCompanion.swift`, `BlePhysicalLink.swift`, `LanDiscovery.swift`, `LanSession.swift`, and `ios/shared` `SensorSync.kt` (`upkeep`), `IosLink.kt`. Shared in `core/sync` commonMain are `data/ble/DeviceTransport.kt`, `DeviceSession.kt`, `FrameRecorder.kt`, `SnapshotPoller.kt`, `link/LinkSession.kt` (`Heartbeat`), `data/lan/LanTokenPolicy.kt`, `LanFailure.kt`, `LanHandshake.kt` (the HELLO verdict and the LAN limits of both phones), `data/DeviceContinuityPolicy.kt`, `TransportSelector.kt`, `ConnectionIntent.kt`. LAN framing (`len` u16 LE plus body) has one reader per phone. Android reads it with `core/protocol` jvmMain `LanFraming.kt` (`read`, `write`, `handshake`), and iOS splits socket bytes with `LanFrameBuffer` in `ios/App/LanFraming.swift`, which lends each body in place. Both take their limits from `LanProtocol.kt` and `LanHandshake.kt`. The serial console client is `core/usb`.
**Related:** [protocol-quickref.md](protocol-quickref.md), [sync-engine.md](sync-engine.md) (what runs on top), [background-sync.md](background-sync.md) (unattended links, WifiLock).

## Choosing a link

This is the Android router. iOS follows the same order, and what differs is in
[Links on iOS](#links-on-ios).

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
Existing access permits discovery while the screen is visible. The tap asks for any missing
Bluetooth and Local Network permissions. Each radio can still show results if the other is
unavailable. LAN-only results without an enrolled Bluetooth identity and saved token are
informational. Opening an enrolled sensor never asks for Bluetooth. With Bluetooth allowed and on it uses the AUTO rule below. Otherwise,
a known sensor with a saved token, thing and current mDNS discovery may open LAN only. That
path (`LAN_ONLY`) never falls back or reconnects over Bluetooth. If LAN cannot connect, its archive
stays available offline. Reconnect on the thing page is the tap that asks for Bluetooth. `TransportFactory` throws `TransportUnavailableException` (RADIO_OFF,
PERMISSION_MISSING or NO_ADAPTER) before any Bluetooth open. Connect and collection turn it into
`DisconnectCause.Unavailable`, which is never retried, and say which one applies.
A LAN connect refused with EPERM, the Local Network permission refusal, is the same
`Unavailable(PERMISSION_MISSING)` (`SocketErrors.connectException`), never a retried UNREACHABLE.

`TransportPreference.AUTO` is the rule above. `BLE_ONLY` serves Reconnect over Bluetooth and the
reconnect after a companion setup. It replaces an open LAN link of the same sensor
(`DeviceLinkOwner.wifiToBluetooth`), and a link lost later comes back over Bluetooth, so the app stays there while a
key is typed and saved. With the radio off or the permission missing the LAN link stays open. When the board gives no answer
over Bluetooth the app opens LAN again. Both are said on the snackbar. A link lost later gets three tries over Bluetooth. When
the last one ends with no answer or with Bluetooth off, the app goes back to LAN and says it (`DeviceLinkOwner.wifiAfterBluetooth`).
A lost pairing, a refused identity and an old
firmware do not go back to LAN, as the page has to show them. On iOS Bluetooth opens beside the LAN session, so
`IosDeviceConfigSource.reconnectOverBluetooth` watches it (`bluetoothOpen`) and says the same, and
`LivePage.overBluetooth` opens Bluetooth again after a visit to another app, with the LAN session beside it, so the page goes on
over LAN when Bluetooth is out of reach. `GET_TOKEN` works on a Bluetooth link only, so on a
LAN link the Developer card shows Reconnect over Bluetooth in place of *Fetch token*. A LAN connection failure falls
back to BLE with no message, and the cause goes to the log. The one exception is firmware below
protocol 3, which BLE would refuse too, so the connect ends there. After connection, INFO must pass
`DeviceContinuityPolicy` before the identity is saved or a file is collected. A mismatch closes the
attempt and shows an error. A new hardware ID over LAN is the one mismatch that goes on. Only Bluetooth
may accept it (`DisconnectCause.bluetoothDecides`), so the app closes the LAN link with no message and
opens Bluetooth once. `LAN_ONLY` does not go on and shows the error. On iOS `openSensor` goes on to
Bluetooth after any failed LAN session. Enrollment stays keyed by the Bluetooth address on both pipes.
The [canonical firmware contract](../../opensensor-space-firmware/docs/shared/ble-sync-protocol.md) owns the UUIDs,
advertising and mDNS names. Boards advertise `OS-xxxx` and publish the mDNS host `os-xxxx.local`,
where `xxxx` is the last four hex digits of `device_id`. Both phones find boards by the GATT
service UUID alone (Android `ScanFilter.setServiceUuid`, iOS `scanForPeripherals(withServices:)`)
and Wi-Fi boards by the `_ossync._tcp` service type, so the app has no name prefix. The advertised
name and the DNS-SD instance name are display data only. Identity comes from INFO `dev` and
`thing`. A Wi-Fi service is matched to a known Thing by its TXT `thash` alone (`LanServiceMatch`).

`DeviceConnectionManager` owns one controller per enrolled public Bluetooth endpoint. Each has
its own session, reconnect, manifest and sync state. Selecting another device does not close it.
`DeviceIdentityClaims` refuses a second active controller claiming the same full hardware ID, so
two apparent endpoints cannot create duplicate collection sessions for one physical device on the same phone. Operations remain
serialized within each GATT pipe and each session. LAN transfers share one
[Wi-Fi lock](background-sync.md#wi-fi-lock-lanwifilock).

## Concurrent Wi-Fi collection

Android `TcpLinkDriver` forwards frame bodies directly to the connection's `LinkSession`.
The socket reader never suspends on a reply consumer. The shared byte-budget inbox and
router bound response memory and close on overflow, while STATUS and LIVE are snapshot
streams. `TcpLinkDriverTest` and `LinkSessionTest` cover routing, startup and closure on the
host. Those tests do not qualify radio throughput.

The shared firmware supports up to three LAN clients per sensor alongside its
single BLE connection. Each phone has an independent file handle and offsets.
One phone connecting or opening a file does not disconnect another. A full
sensor returns busy instead of replacing an active phone. Each phone still
obtains its LAN token through Bluetooth pairing once, then reconnects over the
same local Wi-Fi without internet.

Each phone runs at most two file transfers at a time, across all sensors.
Both phones start each `READ` at the advertised `max_read` and drop below it only after a lost or
timed-out window. Both sockets set TCP no-delay (`TcpLinkDriver`, `LanPolicy.swift`). Throughput
work never shrinks the LAN window or removes an integrity check. Firmware scheduling and radio
behaviour belong to the firmware
[LAN performance guide](../../opensensor-space-firmware/docs/shared/lan-performance.md).
Real throughput with several phones or sensors needs a phone and board run. Host tests do not establish it.

## Links on iOS

The one Bluetooth link and each Wi-Fi session close once nothing holds them. Leaving a
sensor page asks for an idle close. While a run, a Collect all step, an Auto-sync step, a token
request or a GATT exchange holds the link, the close waits and runs when that work ends. Debug,
Device settings and Files lease the link straight from Kotlin. `IosLink.onLeaseChange` takes any
number of listeners, so the Wi-Fi idle close (`IdleSessions` in `ios/App/RunSlot.swift`) and the
heartbeat both hear the last lease end, and the waiting close runs then. Opening the sensor again
before that keeps the session. Both transports listen through `whenLeasesEnd`, which holds no
reference to the link, so a replaced link is freed. A
Bluetooth link that drops under a run is dialled again by the shared controller, and My devices
shows it reconnecting with the run's progress. A paused Wi-Fi run shows the same way,
and Today and Files keep its count until the link is back. Stop calls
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
| Discovery | GATT scan for the service UUID (`BleScanner`), any advertised name, timeboxed by `ScanPlan`, `LOW_LATENCY` until 2 s after the first result or 10 s, then `BALANCED`, stop at 45 s. First starts and restarts share a process-local budget of five starts per 30 s with `AdvertFlagScan`. Exhausted discovery returns a scan failure without a radio start. Step down and flag re-registration reserve one slot for discovery. The policy is conservative, Android vendor limits and process restarts can differ. My devices folds adverts in `NearbyAdverts` (seen map at most every 250 ms, Room `touch` at most once per device per 60 s) | mDNS `_ossync._tcp` via `NsdManager` (`LanDiscovery`), TXT `proto`/`thash`/`fw`. `thash` is matched against the hash of each known Thing (`LanServiceMatch`), and a service with no valid `thash` is skipped. Browsed only while the app is started and the permission is held |
| Auth | LE Secure Connections bond. Passkey and PIN modes require encrypted, authenticated access. The explicit lab mode `none` uses encrypted Just Works without MITM authentication | `"OSS1"` + 32-byte token, obtainable **only** over BLE. The socket itself is unencrypted by contract and does not authenticate server identity |
| Framing | one notification per frame. `payload_max = min(MTU − 3, 512)`, Android silently drops notifications above the 512 byte GATT attribute limit. Control requests ≤ 512 B | `len` u16 LE + frame. `payload_max` from `HELLO` (1024), `mtu` reports `payload_max + 3` |
| Pushes | `status` / `live` characteristics. The firmware omits a snapshot notification larger than `MTU − 3` (snapshots are at most 480 B), so below MTU 483 the phone also long reads both every 10 s (`SnapshotPoller` on Android, `BleSnapshotReads` on iOS). Reads start once setup is done and stop with the link. On Android a tick skips while a transfer holds or borrows the link, and otherwise queues behind other GATT ops on `opMutex`. It runs whenever the session is open, also with the app in the background while a link the UI opened stays up. On iOS a tick skips while a run, command, lease, token request or any GATT op holds the link, and runs only while the link is kept for on screen or running work | `STATUS` 0x48 / `LIVE` 0x49 frames, **split off by type byte in the one reader loop**, since they may sit between two `CHUNK`s. `DeviceSession` is the same for both pipes |
| Liveness | GATT link state | `STATUS` keep-alive after 120 s idle, link declared dead after 180 s without a byte (`Heartbeat.LAN`, read as `LanHandshake.KEEPALIVE_AFTER_IDLE` and `IDLE_BOUND`). iOS checks both every 15 s |
| Timeouts | Android connect 30 s (`CONNECT_TIMEOUT_MS`), or 15 s unattended (`BACKGROUND_BLE_CONNECT_MS`), one GATT operation such as `requestMtu` 10 s, bonding 120 s. iOS connect 30 s, then 90 s for discovery and pairing | `LanHandshake.CONNECT_TIMEOUT` 5 s, `HELLO_TIMEOUT` 8 s, `STATUS_PUSH_WAIT` 10 s (`readStatus`), `LIVE_PUSH_WAIT` 15 s (`readLive`), the same on both phones. Replies wait at least 30 s (`RequestSpec.LAN_REPLY_WAIT`) |
| Framing loss | n/a (per-notification) | zero-length or oversize frame, or EOF mid-frame → close the socket (a resync could deliver a wrong `CHUNK`) |
| Kept alive by | Android, a foreground service during a transfer (`connectedDevice`, else `dataSync`, and `dataSync` for a worker). iOS, a background task. Nothing while idle | the same, and on Android `LanWifiLock` while a LAN transfer runs |
| Serialization | **one GATT op at a time**, `opMutex` around every read/write/descriptor call. A callback completes the pending op only when its kind and characteristic match (`PendingGattOperation`), so a late callback is dropped | one socket, one reader loop |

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

Firmware with a display shows a random six digit passkey. Headless firmware uses a fixed PIN per
device, which the owner gets when they provision the board. The system shows the pairing dialog. On
Android the app calls `createBond()` before the first characteristic access when there is no bond. On
GATT status 5, 15 or 133 during pairing it waits for `BOND_BONDED` and retries the operation once.
Reconnects are silent.
`allowBonding = false` (unattended path) treats "not bonded" as a failure, never a passkey dialog
nobody can answer. MTU < 247 is refused.

### Reset, reflash and identity continuity

The wire INFO has no cryptographic fingerprint. `dev` is a salted 12 lowercase hex id the board makes once (#172),
`thing` is a random UUID persisted in NVS `parquet/thing`, `boot` is a fresh random identifier per boot,
`fw` is a text label and `dict` hashes the telemetry dictionary, not the firmware binary. `desc`
names the board template the firmware serves
([protocol-quickref.md](protocol-quickref.md#board-template-descriptordownload-boarddescriptors)).
Advertising names, the 16-bit advertising boot suffix and mDNS TXT are public hints, not
authorization to replace trust. LAN HELLO identity checks detect inconsistencies, but the current
plaintext bearer-token handshake authenticates the phone rather than the server.

| Observed change | Implemented app policy |
| --- | --- |
| Same enrolled endpoint, hardware ID and thing, new boot, firmware or dictionary | Accept the connection, list again and resume as usual |
| Same enrolled BLE endpoint and thing, changed hardware ID and an INFO `fw` other than the last session's | The reflash that salts `dev`. Pin the new hardware ID quietly (`hardwareRepinned`) over bonded BLE only |
| Same enrolled BLE endpoint and hardware ID, changed thing | Keep old history, record a new thing epoch, clear old LAN token/port and refetch over BLE |
| Changed thing learned over LAN | Reject. The change is accepted only over the enrolled BLE link |
| Changed hardware ID learned over LAN | Reject there and ask bonded BLE once. LAN never pins an ID |
| Changed full hardware ID otherwise, missing previously pinned ID, malformed ID or changed endpoint | Reject. The user enrolls the replacement |
| Old firmware without `dev`, same thing | Collect as usual. A new thing cannot be automatically linked without a previously matching full hardware ID |

Normal reset and uploads that preserve NVS should retain thing, BLE bonds, LAN token and Wi-Fi
configuration. A full NVS erase creates a new thing/PIN/token and loses bonds and provisioned
Wi-Fi. Android may still report `BOND_BONDED` after firmware lost its keys. The app does not silently
forget bonds, downgrade security or pair from a worker. Stale bond repair requires the foreground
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

Thing generations preserve the original archive and Hive paths. They do not reparent old data
([data model](data-model.md#thing-generations-and-device-continuity)). The policies and migration
are covered by host checks. Multi-device radio behavior, erased-NVS Android recovery and fingerprint
replacement have **not been verified on a phone**. Measured runs remain in the
[CoreS3 bench record](../../opensensor-space-firmware/docs/boards/m5stack-cores3/bench-verified.md#phone-over-lan-and-ble-oneplus-7-pro-android-16).
Other boards need their own records.

## Automatic Wi-Fi sync and token

Below the Developer level the owner never sees the token or the Sync over Wi-Fi switch. Both
phones run the same shared rules (`LanTokenPolicy`, `LanAutoEnable`). The token step runs over Bluetooth
only. The other two run once per connection, over Bluetooth or Wi-Fi. Android runs them in
`DeviceLinkOwner.openSession`, iOS in `SensorSync.upkeep`, right after the
[clock check](time-reconciliation.md#connection-and-storage).

- **Token.** A connection over Bluetooth with protocol 3 or later and no stored token sends
  `GET_TOKEN` and stores the answer, with no message. A refused or timed out `GET_TOKEN`, or a
  full client pool, is logged and tried again on the next connection. A sensor reset (a new
  thing generation) clears the old token and the same connection fetches the new one.
- **Wi-Fi sync on.** A sensor that reports `lan.on=0` gets `SET_CONFIG lan.on=1` once
  (`LanAutoEnable`, `DeviceSession.enableLanOnce`). Old firmware without the field is left alone.
  At Developer the switch is shown and its state is respected, so a Developer may keep it off.
  The setting lives on the sensor, so a second phone below Developer turns it back on at its
  next connection. This is intended. Wi-Fi sync is the default every owner gets, and a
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

`LanTokenPolicy` is the shared rule for which close causes prove a token dead (`invalidatesToken(cause)`). On Android every LAN close with such a cause clears the stored token, also an idle one. iOS removes the Keychain token of that sensor only when a run ends that way (`SyncResult.dropsLanToken`) or a handshake is refused. When an idle iOS session closes the token stays (`LanDiscovery.sessionClosed`), and the next refused handshake removes it. The rest of this section is Android. In `DeviceLinkOwner` the clear is one conditional update on the ciphertext that link authenticated with, so a token renewed meanwhile survives. A clear, not only a stale mark, because a stored token is never fetched again.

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
transport (`tryLan`, the facade `syncInBackground` worker path). **Never logged, never displayed.** `KnownDevice.toString`,
`Frame.Token.toString`, `FrameRecorder` and the raw-command view redact it. Failed GCM
authentication (`AEADBadTagException`, which is also what a regenerated key gives), a key Android
invalidated for good, or a value that is not well formed `enc1` ciphertext (plaintext included) clears only the token and port, keeps the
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

On Android `DeviceLinkOwner` owns the idle reconnect, three attempts five seconds apart
(`RECONNECT_ATTEMPTS`, `RECONNECT_DELAY_MS`) with the transport preference of the connect. A link
lost on a refused or missing credential starts none, and a failed Bluetooth bond or a refused identity ends the attempts. iOS has no
retry loop for an idle link. The open sensor page reconnects when the app comes back on screen, and after a
reset of the Bluetooth stack while the app is on screen (`BluetoothCompanion.swift`). The Android watcher checks the connection claim and collection reservation before
starting, so it cannot race a new collection or deliberate disconnect. `cancelReconnect`
invalidates even an idle retry decided by the watcher but not yet launched.

An active collection suppresses that idle watcher. `CollectionController` owns its typed
loss handling and retries from CONNECT and a fresh listing, including loss during preparation.
PROCESS stays held through retry waiting and finalization. The foreground service follows
those leases.
See [collection retry](sync-engine.md#resume-after-a-lost-link).

## `REBOOT` reconnect

After `REBOOTING(delay_ms)` both phones wait `delay_ms` (held between 100 ms and 5 s), drop the link, wait 6 s
(`REBOOT_RECONNECT_DELAY_MS`) and connect again. iOS skips this when the user has opened another sensor or Collect all runs. `ble.*` changes show as pending (`CONFIG.flags` bit 0) until then.

## Local-network permission (API 37+)

**Path B, broad `ACCESS_LOCAL_NETWORK` runtime permission**, not the per-device picker
(`DiscoveryRequest.FLAG_SHOW_PICKER`), because the app manages devices persistently and reconnects on its
own. It is in the NEARBY_DEVICES group with the Bluetooth permissions so it is *usually* granted with
them, but a runtime permission can be missing while its group is granted, and below API 37 the
constant does not exist. `LanPermission` returns "granted" below 37 and asks above. A denial hides
LAN with an explanation while BLE keeps working. `INTERNET` covers these local sockets
and the anonymous, read-only GETs of the public feed, the basemap and a board template behind
the "Show public sensors" switch, and the two requests of [a place with nothing typed](devices-and-discovery.md#a-place-with-nothing-typed) behind the same one. The phone uploads nothing
([devices-and-discovery.md](devices-and-discovery.md#network-boundary)).

## `NsdManager`, two code paths

API 34+ uses `registerServiceInfoCallback` (continuous, `getHostAddresses`). API 31–33 uses one-shot
`resolveService`, which rejects concurrent calls (`FAILURE_ALREADY_ACTIVE`) → resolves are queued.

## Link rules

| Question | Decision |
| --- | --- |
| `HELLO.payload_max` ≠ 1024 | Trusted from 64 to 1024 (`LanHandshake`). Both phones refuse a HELLO outside that range. Longer frames are a framing error that drops the link. Before `HELLO` the cap is 1024. |
| `LIST_SINCE` on either pipe | The same frames on Bluetooth and LAN. A `payload_max` below 48 cannot carry `LIST_SINCE_END` (the firmware would answer `ERROR` 7), so the app sends plain `LIST` instead. |
| LAN `readLive()` / `readStatus()` | Nothing can request a `LIVE`, so `readLive` returns the latest push or waits ≤ 15 s. `readStatus` returns the latest push or sends `STATUS` and waits ≤ 10 s. |
| `WIFI_SCAN_END.status` ≠ 0 | The scan's error (15 → "Wi-Fi unavailable"), not a partial success. APs received before it are discarded. |
| `LOG` slices | Kept as bytes, decoded after concatenation (a boundary may split UTF-8). `LOG_END.returned` ≠ bytes received → "a slice may be missing" but the text is shown (for humans, not data). |
| `SET_CONFIG` recording | `FrameRecorder` keeps the opcode only, since a value can be a secret. `Frame.Token` is redacted. |
| Secrets on LAN | A patch with `wifi.psk`, `ble.pin` or an upload key (`up.s3.key_id`, `up.s3.secret`, `up.sc.key`, `up.az.sas`, `up.az.sas.add`, all `ConfigPatch.carriesSecret`) goes over Bluetooth only, which is encrypted. For the passphrase and the PIN the check is the pipe kind, not the pairing mode, so pair mode `none` (encrypted, no MITM protection) is lab only per the firmware docs. The Cloud upload card asks for more. It sends a key only over bonded Bluetooth in pairing mode random or fixed (`uploadSecretsAllowed`), and `DeviceUploadController.save` stops before anything is sent with `NEEDS_PAIRING` or `NEEDS_BLUETOOTH`. `DeviceSession.setConfig` reads the real driver kind (`LinkSession.kind`), not the screen label, and throws `SecretNeedsBluetoothException` before writing on LAN. iOS borrows the Bluetooth link alone for such a patch (`bluetoothLinkFor`). The snackbar offers Reconnect over Bluetooth (#155). |
| Demo "LAN" | `DemoSensor(simulateLan = true)` is not a socket. It has `payload_max` 1024, and `GET_TOKEN` → `ERROR` 13. The real pipe is unit-tested over loopback (`TcpLinkDriverTest`) and otherwise only on hardware. |

## USB serial console

Current firmware prints and accepts text on its serial console, and four of its commands are enough to
copy finished files. `parquet status` and `parquet schema` say which sensor it is, `parquet list` names
the files and `parquet get <name>` prints one as hex lines. `:core:usb` holds the shared half of that
link. It has no UI and no platform adapter, so neither phone uses it and nothing opens a port yet. The
firmware owns the commands ([serial console](../../opensensor-space-firmware/docs/shared/security-hardening.md),
`os_logger.cpp` and `os_logger_export.h`).

Everything below is checked against `FakeConsole`, a fixture that copies the printed formats, by the same
tests on the JVM, in the iOS simulator and in headless Chrome. On 2026-12-26 the client also copied the whole
archive of one CoreS3 on a Mac, through a bench adapter that is not in this repository
([status](status.md#usb-cable-bench-run-on-a-mac)), and then through Web Serial in Chrome from a test page. The UART
bridge boards have not run it.

| Part | Rule |
| --- | --- |
| `SerialPort` | Open, read, write and close of one byte stream. An adapter implements it and never logs what it carries. Every call must be cancellable. The client leaves a call behind that is not, but it cannot bound one that blocks the thread |
| `SerialSettings.CONSOLE` | 115200 baud, 8N1, DTR and RTS both on |
| `SerialCommand` | The closed list of lines the app can write, `status`, `schema`, `list` and `get`. A file name passes `ArchiveLayout.isArchiveName` and holds none of five reserved words. The board handles a line with `config-hex`, `erase-archive` or `factory-reset` as a command that carries a secret, and `owner-pin` and `wifi-profile` are commands that print one |
| `SerialReply` | Finds a reply between and behind log lines, also when a line was cut and the next one follows it directly. Log text is never kept |
| `SerialArchiveClient` | One command at a time, with a bound on each line, file, listing and wait (`SerialLimits`). It asks a damaged file or a busy board again, three tries in all. A listing may take 15 minutes plus a second for every 20 files it named, so a long one that keeps coming is read to its end |
| `SerialCollector` | Identity, admission in `DeviceCoordinator`, then `ArchiveCollector.collectWhole` ([sync engine](sync-engine.md#a-link-that-reads-whole-files)) |

**Late answers.** One task of the board answers the commands in order, but an answer does not say which
command it belongs to. The rest of a listing the client gave up on would read as a whole new one, and a
late `PARQUET ERROR operation=get` as the refusal of the next file. So after a command whose end was not
seen, and at the start of a session, the client sends `parquet status` first. The answer to a status
sent after a command proves that the command is done. Status answers look alike too, so the client
counts the ones still owed when it sends a command, skips that many and asks again for each. A lost
answer costs one more question. Without the proof the run ends and no listing is returned
(`LateReplyTest`).

**The stream can hold secrets.** Another program or a person can type a PIN or a Wi-Fi password there,
so no exception, outcome or log line quotes it. `SerialCommandTest` reads every byte written to the
port and fails when one is outside the read only list, also when the board lists hostile names.

**Which sensor it is.** `parquet status` prints the full Thing id, the one BLE INFO and the file paths
carry, so a file saved over the cable and one saved over Bluetooth have the same (thing, name).
`parquet schema` prints the dictionary and template digests `TemplateIndex.resolve` needs. A client that
cannot read a whole Thing id stops, and it never takes the id from a file name. Six things are open.

- The console does not print the hardware id (`dev`), the firmware version or the protocol version, so
  `DeviceContinuityPolicy` and the firmware minimum cannot run on this link. Records say `usb` as their
  source.
- The firmware calls both replies text for people. Their format is not part of its written contract.
- `PARQUET LIST END` has no file count. A lost line cannot be told from a missing file, so a listing
  never proves that a file is gone, and a later run finds the file a lost line hid.
- A status answer still owed to an earlier session, such as a page that was reloaded, cannot be told
  from the first one of a new session.
- The free space check counts the listed sizes as they are, as for Bluetooth and Wi-Fi, so one absurd
  size can end a run for lack of space.
- `parquet get` has no offset and no abort, and it gives the CRC-32 last. A lost cable starts the file
  again.

**DTR and RTS.** The USB port of the ESP32-S3 (CoreS3, ePaper-3.97) resets the chip when RTS is on and
DTR is off, and does nothing when both are on (ESP32-S3 Technical Reference Manual, table 33.3-2).
Clearing both, DTR first, passes through that state. An adapter therefore leaves both on and does not
pulse them. Opening the port of a board with a USB to UART bridge (Waveshare V2, CrowPanel) can restart
it whatever the app sets, and rows that were not yet written to a file are then lost. A restart during
a command is seen by its `PARQUET BEGIN` line, and the command is sent again.

Web Serial has no DTR or RTS option on `open()`. In the Chromium source read on 2026-12-26, Chrome on macOS and Linux leaves both
lines to the operating system, and on Windows it turns both on. macOS raises both when it opens a port and drops
both together when it closes one. A plain `open()` did not restart a CoreS3 in 8 opens in Chrome 159 on macOS
([status](status.md#web-serial-in-chrome-test-page-only)). A Web Serial adapter must not call `setSignals()`. Windows
and Linux are known from the source code only.

## Uses → affects

| Edit… | Affects… |
| --- | --- |
| `DeviceTransport` interface | all three transports, `DeviceSession`, `DeviceLinkOwner`, `TransportFactory` |
| `TcpLinkDriver` reader loop | push demux (`LIVE` between `CHUNK`s), `TcpLinkDriverTest` asserts it |
| `BleLinkDriver.allowBonding` / timeouts | `AutoSyncRunner` path (`bleUnattended`), a passkey dialog in the background is a bug |
| `LanTokenPolicy` | `DeviceLinkOwner.tryLan`, token refetch after Ready, snackbar copy |
| `DeviceContinuityPolicy` / `DeviceIdentityClaims` | INFO acceptance, thing epochs, credential renewal and prevention of duplicate physical-device owners |
| `DeviceConnectionManager` | per-device ownership and snapshots. Selection must not close another controller |
| `LanDiscovery` TXT parsing, `LanServiceMatch` | `BackgroundSyncPolicy.linksFor` (thing match), Device screen LAN card, iOS `LanDiscovery.swift` through `CompanionState.lanThing` |
| `DeviceFacade.activeTransport` | the top-bar chip on four screens |

## Automatic UTC on connection

Both phones check the sensor clock once per connection, over Bluetooth or Wi-Fi, before a listing. The
rules, the fallback for old firmware and the saved receipt are in
[time-reconciliation.md](time-reconciliation.md#connection-and-storage).
