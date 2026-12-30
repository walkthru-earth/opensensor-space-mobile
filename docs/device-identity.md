# Device identity and recovery

**Scope:** which values identify a sensor, what the app does when one changes, and the names
that stay fixed under the opensensor.space brand.
**Code:** `data/DeviceLinkOwner.kt`, `data/DeviceIdentityClaims.kt`, `data/ble/BleLinkDriver.kt`,
`data/ble/BleStaleBondDetector.kt`, `core/sync` `data/DeviceContinuityPolicy.kt`, `core/database`
(`thing_epoch`), `core/protocol/.../JsonModels.kt`.
**Related:** [transports.md](transports.md), [sync-engine.md](sync-engine.md),
[data-model.md](data-model.md), [devices-and-discovery.md](devices-and-discovery.md).

## Names that stay fixed

| Concern | Rule |
| --- | --- |
| App identity | Application ID and iOS bundle ID `space.opensensor.app` and the release certificate. Changing either installs a new app with an empty archive |
| Wire | Service UUIDs, `_ossync._tcp`, `OSS1`, framing and opcodes. The firmware owns them and they change only in lockstep with opensensor-space-firmware `docs/shared` |
| Supported device | Any device that implements the shared sync contract. An ESP32-S3 radio alone does not imply it |
| Unknown schema | Verified files are collected and exported. Live cards stay unavailable instead of guessing |
| One owner per device | The phone keeps one controller per physical device. Firmware handles are per connection |

Never show or log a stored PIN, Wi-Fi PSK or LAN token.

## Identity values

| Value | Meaning | After a reset or reflash |
| --- | --- | --- |
| BLE address | Public, stable transport address. The enrollment key | Scan filters and the Android presence association use it |
| `info.dev` | Salted 12 lowercase hex id, made once on the board (#172) | Stable across boots. The reflash that adds the salt changes it once. Correlation evidence, not a credential |
| `info.thing` | Random Thing UUID in NVS `parquet/thing` | Survives a normal reset, recreated after an NVS erase |
| `info.boot` | Random 128-bit boot ID | Changes every boot, never means a new device |
| `info.fw` | Firmware version text | Supported versions are accepted automatically |
| `info.dict` and `schema` | Measurement dictionary digest and schema ID | Refresh interpretation only |
| Bond and LAN token | Enrollment keys and bearer credential | An erase can remove both while the phone keeps its bond |

Room keeps one `thing_epoch` row per enrolled address and thing, so an earlier thing's
history stays reachable after a thing change. Missing identity fields never match every device.

## What the app does

| Event | App behaviour |
| --- | --- |
| Same device, same `dev` and thing, new boot | Reconnects, reopens files, verifies partial size and CRC, resumes from the received offset |
| Firmware or dictionary change | Refreshes the profile. Unknown interpretation stays unavailable |
| Device away longer than the retries | Android tries three reconnects five seconds apart (`RECONNECT_ATTEMPTS`), iOS has no retry loop, then the device waits for a wake, periodic work or an explicit connect ([transports.md](transports.md#lost-link-and-reconnect)) |
| Same device and `dev`, new thing | Adds an epoch, drops the stale LAN token and fetches a new one over bonded BLE |
| Same device and thing, new `dev` and new `fw`, over bonded BLE | The reflash that salts the id. Pins the new `dev` quietly (`Decision.Accept.hardwareRepinned`). iOS keys its Keychain credential by `dev`, so it drops the credential of the old `dev` and fetches a new token. Android keys the LAN token by the Bluetooth address and keeps it, because the board keeps its token in NVS over the reflash and HELLO checks the new `dev`. Android writes the diagnostic line "hardware id pinned again after reflash", with no id. The name of the sensor changes with `dev`, see [name of a sensor](#name-of-a-sensor) |
| Token refused or unreadable ciphertext | Clears only that device's token and refreshes it over BLE |
| Firmware lost its bond keys | Retries stop and the page shows the pairing repair message. Android finds a stale bond with `BleStaleBondDetector` too ([transports.md](transports.md#reset-reflash-and-identity-continuity)). Other devices keep collecting |
| New `dev` seen over LAN | Never accepted there (`HARDWARE_CHANGE_REQUIRES_BLE`). The app goes on to bonded Bluetooth once, in the same connect or collection, and the row above decides. When Bluetooth is off, not allowed or left out, or the board is out of its reach, the page says that the sensor ID changed and that Bluetooth must check it. Once holds per try. When the board does not answer over Bluetooth, the normal bounded retries ask Wi-Fi and Bluetooth again. A lost pairing or an old firmware keeps its own words |
| `dev` changes any other way over bonded BLE, or a changed address without continuity | Rejected as an identity mismatch, and the page says that this is different hardware. An idle reconnect stops, and a background run leaves Bluetooth out for this sensor until a connection over Bluetooth is accepted ([background-sync.md](background-sync.md)). The user enrolls the replacement |

The app never re-pairs silently, never uses hidden bond APIs, never forgets a bond on its own and
never sends configuration or reset commands to recover. A name, its `OS-xxxx` suffix, advert boot
field or mDNS TXT never authorises replacing trust. TXT carries only `proto`, `thash` and `fw`
([protocol-quickref.md](protocol-quickref.md#lan-framing-lanprotocol) says how `thash` is made). The phone hashes each Thing it knows (`LanProtocol.thingHash`) and dials only a service whose
`thash` matches one of them (`LanServiceMatch`). A missing or malformed `thash`, or one that matches
two known Things, is skipped. HELLO after the token still confirms the Thing and `dev`. The LAN bearer
token authenticates the phone to the device, not the reverse, so TXT and INFO comparisons are
consistency checks only.

## Name of a sensor

A board names itself with its prefix and the last four digits of `dev`, in Bluetooth adverts, in GAP and in
mDNS (firmware `ble-sync-protocol.md`, Advertising). So the name changes when `dev` changes, and Android and
iOS can hold the older one for long. `SensorName` in `:core:sync` compares a name with `dev`, without regard
to upper and lower case. It never decides trust.

- **After a reflash with a new `dev`** a saved name of the new `dev` stays. Else the name the phone holds for
  the link is saved when it is one of the new `dev`. Else a saved name of the old `dev` gets the last four
  digits of the new one, so it is right without a scan. Else the saved name stays. A saved name of another form,
  such as Kitchen, never changes here. Without a saved name the one of the link is saved.
- **A scan** that hears a name saves it on Android, so it also repairs a wrong one. A name it saves while the
  connection is written stays (`recordRepinnedConnection`). iOS saves the name on the next connection.
- **On a later connection** a name from an older `dev` is left out while the saved one is right. On iOS
  CoreBluetooth or an earlier scan can hold it, on Android the tapped row can show it. A setup taken up again
  offers no name to the connection, so a name that a scan saved since stays.
- **Pages** show the saved name, and the one of the link or the scan only while none is saved. A list of
  nearby sensors shows the name just heard, else the saved one, else the one the phone holds. The Name and Done
  pages of the Add sensor wizard follow the saved name while they show.
- The nickname of the owner lives in the settings, and nothing here reads or writes it.

## Files from another thing on the same SD card

After an NVS erase the card can hold thing A files while INFO reports thing B. `SyncPlanner` leaves
out every LIST entry whose Hive path names another Thing than INFO (`SyncPlan.otherThing`). Such a
file is not downloaded, not shown as an error or as invalid, and does not hold back the all synced
state (`ManifestState.confirmsAllSynced`). Files of thing A already on the phone stay under
`archive/<A>/` and are never relabeled. Files of thing A not collected before the reset stay on the
card. The app keeps earlier epochs, and `DailyParquetBuilder` refuses a source whose Parquet metadata
names another thing, so it never joins the new thing's daily files. Raw paths and bytes never move.

## Measurement capabilities

Interpretation comes from a board template. The app resolves it from the template the board
served over `GET_DESCRIPTOR`, from a file's footer href when its SHA-256 is the footer desc
(`TemplateHrefs`), or from the bundled copy (`TemplateIndex`). CoreS3 sends `imu_t`, shown as board
temperature. The other three boards send `t`, ambient temperature, and `rh`. Any board with a verified
template has a LIVE view, with labels, units and decimals from the template and the registry
(`DeviceCapabilities.from`). A dict with no template has no LIVE view, and nothing shows guessed
labels or units ([protocol-quickref.md](protocol-quickref.md#json-jsonmodels)). History availability comes from the file's columns and validity gates,
not from a dictionary entry. Only PM values get health bands. The metric model is in
[devices-and-discovery.md](devices-and-discovery.md).
