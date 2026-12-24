# Protocol quick reference, the mirror, not the contract

**Scope:** constants as implemented in `:core:protocol`, for lookup. The **owner** is
`../opensensor-space-firmware/docs/shared/ble-sync-protocol.md`. Change a layout, opcode, UUID, JSON key
or error code there (and in the firmware) first.
**Code:** `core/protocol/…/data/protocol/Frames.kt`, `DeviceGatt.kt`, `LanProtocol.kt`, `DeviceConfig.kt`, `ConfigField.kt`, `JsonModels.kt`, `ParquetVerify.kt`. `DeviceUuids` and `LanFraming` in `jvmMain` wrap the shared constants for Android.
**Related:** [transports.md](transports.md) (pipes), [sync-engine.md](sync-engine.md) (how the file opcodes are driven).

## Request → response shape

```mermaid
sequenceDiagram
  participant P as Phone
  participant D as Device
  P->>D: request (opcode + args) ≤ 512 B
  D-->>P: response frame(s) … terminal frame
  D-->>P: STATUS / LIVE pushes (any time, on LAN even between CHUNKs)
  Note over P,D: ERROR(op, code) may replace any response. op echoes the request opcode, or is 0
```

## GATT (`DeviceGatt`)

| Attribute | UUID (`255f595e-XXXX-47ed-8e0d-59994199b680`) | Role |
| --- | --- | --- |
| SERVICE | `0001` | the only scan filter. The board name (`OS-xxxx` today) is display data, never matched |
| INFO | `0002` | read once, `proto`, `fw`, `thing`, `max_read`, … |
| STATUS | `0003` | read and notify, status JSON (≤ 480 B) |
| LIVE | `0004` | read and notify, live JSON (10 s sample, ≤ 480 B) |
| CONTROL | `0005` | write, one request |
| RESPONSE | `0006` | notify, one frame per notification |

`MTU_REQUEST = 517`, `MTU_MINIMUM = 247`, `DeviceGatt.PROTOCOL_VERSION = 3`, and the app refuses a device below it (`ProtocolGate`). BLE `payload_max = min(MTU − 3, 512)`. Below MTU 483 a snapshot can exceed one notification and is skipped, so the app long reads STATUS and LIVE every 10 s.

**Advertising service data** (`Advertisement`), under SERVICE in the ADV PDU. The name and UUID list are in the scan response, and the Android `ScanRecord` merges both. The bytes are `ver` u8 = 1 · `flags` u8 (bit 0 `no_utc`, 1 `new_files`, 2 `sd`, 3 `lan`, 4 `fail`, 5 `clk_restored`, 6 `setup` from CoreS3 `v6.24` and Waveshare `v2.18`, 0 on older firmware, read by `Advertisement.needsSetup`) · `fin` u32 LE · `boot16` u16 LE (last four hex digits of `info.boot`) · 2 reserved. `Advertisement.decode` reads them on both phones and gives `null` when they are absent (older firmware). `flagFilter(flag)` gives the data and mask pair of a hardware `ScanFilter` on Android.

## Opcodes (`Opcode`)

| Opcode | Request | Answer |
| --- | --- | --- |
| `0x01` | LIST | `FILE` × n, then `LIST_END(count u32, partials, sd_kib, sd_used_kib)` |
| `0x02` | OPEN(name) | `OPENED(handle, size, crc32, name)` |
| `0x03` | READ(handle, offset, length) | `CHUNK(handle, offset, data)` × n, then `READ_END(next_offset, status)` |
| `0x04` | CLOSE(handle) | `CLOSED` |
| `0x05` | SET_TIME(epoch_s, optional subsecond_us) | `TIME_SET` |
| `0x06` | FLUSH | `FLUSHED(rows, fin)` |
| `0x07` | STATUS | no response frame, the `status` push is the ack |
| `0x08` | GET_CONFIG(optional page byte) | `CONFIG`, or `CONFIG_CHUNK` × n on BLE |
| `0x09` | SET_CONFIG(lines `key=value\n`) | `CONFIG` |
| `0x0A` | WIFI_SCAN | `WIFI_AP` × n, then `WIFI_SCAN_END(count, status)` |
| `0x0B` | REBOOT | `REBOOTING(delay_ms)` |
| `0x0C` | LOG_TAIL(max_bytes u16) | `LOG` × n, then `LOG_END(total, returned)` |
| `0x0D` | GET_TOKEN | `TOKEN` (BLE only, `ERROR` 13 on LAN) |
| `0x0E` | GET_DIAG | `DIAG(boot_seq, counts, events)`, or `ERROR` 7 on a link narrower than 38 bytes |
| `0x0F` | ABORT | `ABORTED(op)`, the opcode it stopped, 0 when idle |
| `0x10` | LIST_SINCE(cursor 32 B) | `FILE` × n, then `LIST_SINCE_END` (`ERROR` 11 on older firmware, `ERROR` 1 for a cursor it cannot read) |
| `0x11` | GET_DESCRIPTOR(offset u32, length u16) | `DESCRIPTOR_CHUNK(total, offset, bytes)` (`ERROR` 17 when none) |

`DeviceSession.logTail` asks for 65535 bytes by default, the most `max_bytes` carries, and the
device clips the answer to its log ring.

Opcode `0x10` and frame type `0x10` (FILE) are separate number spaces. `ListCursor` is opaque. The
phone reads only its first 4 bytes, the `mount_epoch` u32 LE, and sends the rest back as received.
The zero cursor asks for a whole listing. `LIST_SINCE_END` is 48 bytes, `count` u32, `partials`
u16, `sd_kib` u32, `sd_used_kib` u32, `flags` u8 (bit 0 `full`, bit 1 `unsynced_full`), then the
next cursor. See [incremental listing](sync-engine.md#incremental-listing) for when the app sends it.

## Frame types (`FrameType`)

| Type | Frame | Link |
| --- | --- | --- |
| `0x10` | FILE | both |
| `0x11` | LIST_END | both |
| `0x20` | OPENED | both |
| `0x21` | CHUNK | both |
| `0x22` | READ_END | both |
| `0x23` | CLOSED | both |
| `0x30` | TIME_SET | both |
| `0x31` | FLUSHED | both |
| `0x40` | CONFIG | both |
| `0x41` | WIFI_AP | both |
| `0x42` | WIFI_SCAN_END | both |
| `0x43` | REBOOTING | both |
| `0x44` | LOG | both |
| `0x45` | LOG_END | both |
| `0x46` | TOKEN | BLE |
| `0x47` | HELLO | LAN, the handshake answer |
| `0x48` | STATUS push | LAN |
| `0x49` | LIVE push | LAN |
| `0x4A` | CONFIG_CHUNK | BLE, when CONFIG exceeds one notification |
| `0x4B` | BYE(reason, generation, err, queued, uptime_s) | LAN, sent once before the device closes the socket |
| `0x4C` | DIAG | both |
| `0x4D` | ABORTED | both |
| `0x4E` | LIST_SINCE_END | both |
| `0x4F` | DESCRIPTOR_CHUNK | both |
| `0x7F` | ERROR(op, code, detail) | both |

A `BYE` can be lost, so a socket that ends without one has an unknown reason. `DisconnectReason`
names the reason codes that `BYE` and `DIAG` carry.

## Error codes (`ProtocolError`)

| Code | Meaning | App reaction |
| --- | --- | --- |
| 1 malformed request · 2 invalid name · 3 not a finalized Parquet file or its STAC sidecar · 4 open failed · 5 bad handle · 6 range outside file · 8 storage unavailable · 9 invalid epoch (before the 2026-10-29 floor of the firmware or after 2100, or a bad microsecond fraction) · 10 nothing to flush · 11 unknown opcode | | the outcome of that request (`FileOutcome.DeviceError` for a file). The link stays up |
| 7 | busy. The firmware sends it for a full command queue, a transfer in progress, another LIST running (`list`), a LIST ended by a storage remount (`remount`), a LIST or READ stopped early (`preempted`), a link too narrow for the answer (`mtu`) and an OTA upload owned by another session (`ota-owner`) | `DeviceBusyException`, retried later. At the LAN handshake the phone falls back to BLE |
| 12 | invalid config | names the key. Nothing changed on the device |
| 13 | not allowed on this link | `GET_TOKEN` over LAN, or an upload secret over LAN (`ble-only`) or in pairing mode `none` (`ble-auth`). The app's own `GET_TOKEN` and every secret go over Bluetooth only. A Developer can still type `GET_TOKEN` as a Debug raw command on a LAN link, since `RawCommandPolicy.DENYLIST` does not hold it, and the board refuses it. The Cloud upload card also checks the pairing mode before it sends, and shows `ble-auth` as pairing needed and any other detail as Bluetooth needed (`DeviceUploadController`) |
| 14 | authentication failed | At the LAN handshake the stored token is dead. The app clears it and fetches a new one over BLE (`LanTokenPolicy`) |
| 15 | Wi-Fi unavailable | `WIFI_SCAN_END.status` → typed "Wi-Fi unavailable" |
| 16 | aborted | the answer to a request that `ABORT` stopped (`TerminalRules.isAbortError`) |
| 17 | no descriptor | The board serves no template. The app keeps the bundled one (`NoDescriptorException`) |

An `ERROR` ends the request in flight when its op equals the request opcode or is 0
(`TerminalRules`). An `ERROR` for another op, and a late `ERROR` 16, is dropped and logged
(`LinkEvent.ForeignDropped`), and the request keeps waiting for its own answer.

The firmware contract also defines LAN OTA, opcodes `0x12` to `0x15`, frame `0x50 OTA_STATE` and
error 18. The app implements none of them. It also does not read the STATUS keys `qf` and `qb` or
the CONFIG `ntp.*` keys.

## LAN framing (`LanProtocol`)

| Constant | Value |
| --- | --- |
| mDNS service | `_ossync._tcp` (TXT `proto`, `thash`, `fw`). `thash` is the first 8 lowercase hex of SHA-256 over `opensensor-mdns-thing-v1` followed by the Thing id (`THING_HASH_DOMAIN`, `thingHash`) |
| `DEFAULT_PORT` | 47390 |
| Handshake | unframed `"OSS1"` + 32-byte token, phone → device within `HANDSHAKE_TIMEOUT_MS` 5 s. The answer is a framed `HELLO(payload_max, proto)`, `ERROR` 14 or 7, or a `BYE` |
| Frame | `len` u16 LE + frame. `PAYLOAD_MAX` 1024 device→phone, `REQUEST_MAX` 512 phone→device |
| Idle | `DEVICE_IDLE_LIMIT_MS` 300 s. The phone sends `STATUS` after `KEEPALIVE_AFTER_IDLE_MS` 120 s |

`HELLO.payload_max` is trusted from 64 to 1024 (`LanHandshake.MIN_PAYLOAD_MAX` and `PAYLOAD_MAX`),
and both phones refuse a HELLO outside that range. `mtu` reports `payload_max + 3` so the same
`MTU − 3` arithmetic yields it.

## Board template (`DescriptorDownload`, `BoardDescriptors`)

`info` and `HELLO` carry `desc`, the first 16 hex of the SHA-256 of the board template the firmware
serves. No `desc` means the board serves none, and the phone never asks.

- Request `GET_DESCRIPTOR` is 7 bytes, op, offset u32 LE, length u16 LE (at least 1). Golden
  `11000200000004` asks for 1024 bytes at offset 512.
- Reply `DESCRIPTOR_CHUNK` is total u32 LE, offset u32 LE (the echo), then the bytes. It carries
  min(length, total − offset, payload_max − 9) bytes, so the phone asks for payload_max − 9.
- The phone asks for the next missing offset each time. It drops a chunk for another offset and
  asks again. A lost reply costs one more request for the same offset. A fourth miss in a row at one
  offset (`RETRIES_PER_OFFSET` 3) fails the download, and so does a total over 256 KiB (`MAX_BYTES`).
  A changed total restarts once from offset 0, and a second change fails the download.
- The bytes are kept only when their SHA-256 starts with `desc`, they parse as an
  `OpenSensorTemplate` and their `firmware.dict` is `info.dict`.
- Before any file is synced the phone has only the 16 hex prefix. Each synced raw file's `opensensor`
  footer then gives the trusted full `template.sha256` (`BoardDescriptors.confirm`, called by the
  index repair). A served template that shares its prefix but not that digest is deleted from the
  cache and from `ServedTemplates`. The next connect downloads again and rejects bytes that still
  differ. The digests live in memory only. Bundled templates are never evicted, the build pins
  their full desc.
- A bundled or cached template whose full SHA-256 starts with `desc` skips the download.
- Verified templates are cached as `<sha256>.json` in the `board-templates` cache directory
  (`StorageRole.Templates`) and resolve ahead of the bundled ones (`ServedTemplates`).
- At most 16 templates are kept on disk and in memory (`BoardDescriptors.MAX_TEMPLATES`). The
  oldest goes first.
- The request goes out only on an open link, which on BLE includes the bond. Android asks after
  connect setup, iOS on a command lease of the new link.

## CONFIG keys (`DeviceConfig`)

Every app key is a row of `ConfigFields` (`core/protocol`) with its secret flag and confirm gate.
`SECRET_KEYS` and the Device settings confirmations come from that table. A board template declares
its own keys in `firmware.config_keys` ([decision 0003](../../opensensor-space-firmware/docs/shared/decisions/0003-metadata-driven-apps.md)).
`ConfigFields.declared` reads one entry (`boolean`, `integer` with a two number range, `enum`, or
`text` with an optional byte range up to 64, and `applies` of `immediately`, `next sample`, `next boot`
or `action`). Any other type, decimal among them, does not parse. `ConfigFields.merge` then applies the
floor.

- A secret, or a key in `SECRET_KEYS`, is dropped. Secrets are never declarable.
- An app key keeps the app's type, timing and protections, and only gains a stricter confirmation
  or `disrupts`.
- A board key is kept only outside the reserved prefixes `ble.`, `wifi.`, `lan.`, `location.`,
  `thing.`, `owner.`, `sensor.`, `ntp.` and `up.` (`ConfigFields.RESERVED_PREFIXES`), with a dotted lowercase name of at most 48 bytes and four parts, read
  back from page 7. A board `action` always confirms, disrupts and applies once.

`ConfigPatch.Builder.field` sends one merged board key. It refuses a secret, reserved or unmerged
field and a value outside its type (`ConfigProblem.FIELD_VALUE`, the message never holds the value).

The keys of the default page, sent in `SET_CONFIG`, are

`ble.pair` (random / fixed / none) · `ble.pin` (six ASCII digits, **write only**. `CONFIG.ble`
reports only `pin_set` and `pin_default`) · `ble.clear_bonds=1` · `wifi.on` · `wifi.ssid` (1–32 bytes) · `wifi.psk` (empty or 8–63 bytes,
**write only, never echoed or logged**) · `lan.on` · `lan.rotate_token=1` · Waveshare
`sensor.vendor=Plantower`, `sensor.model=PMS5003T`, `sensor.serial=PMS5003T-YYYYMMDD` plus 1–9 unit digits.
`CONFIG.sensor` echoes these three fields. A mismatched physical model is rejected.

The other keys are `location.*`, `thing.mobility`, `thing.setup_ack`, `thing.setup_v`, the owner site
(`owner.*` and `thing.deployment_id`) and `up.*`. The site keys go in a `SET_CONFIG` of their own, and so
do the `up.*` keys (`ConfigPatch.Builder.build`).

No value holds a line break, and `wifi.ssid` and `wifi.psk` hold no control character (below 0x20, or
0x7F). The phone checks this before it sends. `CONFIG.flags` bit 0 says that a `ble.*` change waits for
the next reboot.

### CONFIG pages

`GET_CONFIG` with an empty body returns the `ble`, `wifi`, `lan` and `sensor` snapshot. One more byte
asks for a page (`Request.GetConfigPage`). Every page has the same framing and the 480 byte JSON limit.

| Page | Content | Read by |
| --- | --- | --- |
| 1 | `location` and `thing` | `getLocationPage`, see [private device location](#private-device-location) |
| 2 to 4 | Time policy, its status and the NTP servers | The app does not ask |
| 5, 6 | Owner site, and its description | `getSite` |
| 7 | Board keys of the template | `getBoardSettings` |
| 8, 9, 10, 12 | Upload target, endpoint, prefix with source URL, host | `getUploadTarget` |
| 11 | Upload status | `getUploadStatus` |

An `ERROR` 1 `page` or `ERROR` 11 on page 8, or a page 8 with no `up`, hides the Cloud upload card. It is
no proof that the board does not upload. Once a link showed the pages, a later such answer is a failed read. The pages never carry a write key.

BLE may return ordered `CONFIG_CHUNK` frames instead of one `CONFIG`. Each has flags u8, total JSON
bytes u16 LE, offset u16 LE, then a raw UTF-8 slice. The phone rejects gaps, overlaps, flags or a
total that change, and an incomplete reply before it parses the JSON. LAN sends one `CONFIG`.

## Verification (`ParquetVerify`)

Complete ⇔ byte count == `OPENED.size` **and** CRC-32 (IEEE) ==
`OPENED.crc32` **and** first/last 4 bytes are `PAR1`. Anything else is discarded, never data.

## JSON (`JsonModels`)

These are the `info`, `status`, `live` and `CONFIG` payloads. **No reading is `null`, never `0`.** `bat`/`pct` in
`live` are shown raw with a "board report, unqualified" label (16,372 → 23 mV seen with no battery).
Feature gates use `info.proto` / `info.fw`, never guesses. The one exception is `LIST_SINCE`, gated by
`status.ls` (`DeviceStatus.listSinceEpoch`, the card's FAT serial, 0 with no card, absent on older
firmware) as the firmware contract says.

`status.nt` is the u16 of notice bits (`DeviceStatus.noticeBits`, null on older firmware). Bit 0
`setup_needed`, 1 `storage_stopped`, 2 `time_needed`, 3 `hold_full`, 4 `flash_fallback`, 5
`battery_low`, 6 `upload_stopped` (`StatusNotice`). `StatusNotices.raised` lists the raised bits in the
firmware priority, bit 5, 0, 1, 3, 2, 4, 6, and `StatusNotices.top` is the first, the one the board screen shows. Other bits
are ignored. Today shows that one notice (see [screens.md](screens.md)). `DeviceStatus.savesRows` is true
only when `nt` is present, raises no fault (`StatusNotice.isFault`) and holds no bit this app does not
know. A text may promise that the sensor records or saves files only while it is true, so an unknown
status promises nothing.

`LiveSample` parses LIVE as a map by key name, in any order. `seq` is a typed
header field. Every other key is a number or null, `utc` included. The template `live_keys` map
`utc` to the column `event_time_utc_us`, microseconds since the epoch, and `LiveReading.utc` reads
it through that column. A null or fractional `utc` has no instant. Floats such as `1.00`
and `1.0` parse as numbers, and the app keeps its own display rounding. The firmware sends every key
the template declares in `live_keys`. A null key means no reading now, so the card shows a dash. An
absent key means the board has no such field. The app shows cards by the template declaration, so a
declared key missing from a sample also shows a dash, and the particle cards need the `st` key. A
null never means unsupported. On
overflow every key is null, and that sample replaces the last one, so every live value clears. A key
the template does not declare is ignored, so a newer board adding a key breaks nothing.
`LiveReading` reads a sample through the `Thing` of the template the board served for `info.desc`,
else the bundled one for the `info.dict` digest, so a newer schema string over the same dictionary
keeps its view. A column's value comes from its LIVE key, its unit
from the column and its label from the app profile. The thing joins the bundled board template
under `core/model/bundled/templates/` with the app profile under `core/model/bundled/profiles/`
(`BundledCatalog.thing`). The templates are opensensor-space-firmware `docs/shared/templates` copied byte for
byte, `<board>/<dict>.json` and `index.json`, and their `live_keys` list the keys in board LIVE order.
Only the current digest of each board is bundled, the lean columns of firmware decision 0008. Every board sends
`utc`, `seq`, `st`, `pm1`, `pm25` and `pm10`, the state and the values of its main particle sensor. `st` is 0
missing, 1 warming, 2 stale, 3 sensor error and 4 valid, and on the Waveshare SIM7670G also 5 model mismatch
and 6 sleeping. CoreS3 (`66a8ddb5…`) also sends `imu_t`, the IMU die
temperature, shown as board temperature, and `lst`, the light sensor state. Waveshare SIM7670G (`af5cb12e…`)
sends `t`, ambient air temperature, `rh` and `bstate`, the battery health code, then `sen`, `m1`, `m25`, `m10`,
`m4` and `co2` of its SEN63C and `sps` and `s25` of its SPS30, where `sen` and `sps` have the values of `st`. `pct`
is the raw gauge value there and can pass 100, so the app shows at most 100 % (`batteryPercentText`). No board
sends `mono` or `pms`. `LiveReading.value` is null while the status that gates a column (`opensensor:valid_when`) is not
valid, so an absent, warming up or failed sensor has no reading, never a zero. CrowPanel e-paper SEN63C (`4d346d34…`) and
Waveshare ePaper-3.97 SEN63C (`158c62c6…`) add `pm4`, `t`, `rh` and `co2` to the common keys. A new firmware digest is a copy of the
published templates and a fixture refresh, with no code change. A board whose template it served,
or a file footer href fetched, has a LIVE view as soon as the bytes verify against the desc, with
labels, decimals and units from the template and the registry (`DeviceCapabilities.from`). Any other
digest has no LIVE view, and Today says so only after `INFO` arrived. `LiveKeyFixturesTest`
holds every digest from opensensor-space-firmware `tools/fixtures/live_keys/`, checks the bundled template live keys
against the current ones and lists the retired ones, and the weekly `live-key-drift` workflow fails
when opensensor-space-firmware main has a digest missing there. LIVE is a snapshot, not archive data.

`LOG_TAIL` may contain storage watchdog lines. They are informational. A storage stall resets the
device after about 60 s, which ends the link. The existing `RetryPolicy` and the re-planned LIST of a
new session resume the run, and verified files already on the phone are never fetched again.

## Private device location

Page 1 carries the `location`
object with cell, maximum `resolution`, actual `cell_resolution`, derived
center `lat`/`lon` and declared `country`, plus the `thing` object with
`mobility` (`fixed` or `moving`, default `fixed`) and, from CoreS3 `v6.24` and Waveshare `v2.18`,
`setup` (1 or 0, matching advert bit 6, read as `ThingConfig.needsSetup`), and the setup record
`setup_ack` and `setup_v` (decision 0003). `DeviceSession.getLocationPage` sends
`Request.GetConfigPage(LOCATION)` and returns null when older firmware rejects that selector. When
it returns the legacy object the page has no `location`, which reads as unsupported. A missing
location object is not an unset supported location.

The setup record is `SetupAck`. Bit `i` of `setup_ack` marks step `i` of the template `firmware.setup`
done. `setup_v` is `SetupAck.version` of the ordered step ids. It takes the first four bytes of
SHA-256 over the ids joined by `\n` in UTF-8, reads them big endian, clears the top bit and maps 0 to
1, so it is never 0. A `setup_v` that differs from the phone's reads as no step done
(`SetupAck.done`). The phone sends both with
`ConfigPatch.Builder.setupAck`, `thing.setup_v` first. A list holds at most 31 steps. The record
never proves a required step, those stay derived from the config.

Page byte `7` (`Request.GetConfigPage.BOARD_SETTINGS`) holds the board keys the template declares,
nested by prefix (`{"panel":{"theme":"dark"}}`). `DeviceSession.getBoardSettings` reads it as
`BoardSettings`, flat `SET_CONFIG` keys with booleans as `1` or `0`, and drops reserved and secret
keys. An `ERROR` is thrown.

Waveshare `v2.18` adds `location.gnss_cell` (firmware #147), the receiver's fix from the last 15 s as a
resolution 8 cell, or `""` without a fresh fix. CoreS3 has no receiver and omits it.
`LocationConfig.gnssCell` keeps it only when it is a resolution 8 cell, so absent and `""` both read as
null there. `gnssCellText` keeps the difference.

`ConfigPatch.Builder.location(cell, country)` sends only `location.cell`, `location.resolution=8` and
`location.country`. The cell is empty or a resolution 8 cell. SET_CONFIG acknowledges the legacy page, and the app then reads
page 1 and checks its saved values. No raw GPS coordinates cross this API.
`ConfigPatch.Builder.thingMobility` writes `thing.mobility`. The app sends it only from the Fixed or
Moving tap (`DeviceConfigController`). `location.phone_cell` is the H3 cell of the phone's own fix,
which the board keeps in RAM for a limited time and writes with `location_source` 3. The firmware
accepts it. The app names the key (`ConfigPatch.KEY_LOCATION_PHONE_CELL`) and does not send it yet
([#264](https://github.com/walkthru-earth/opensensor-space-mobile/issues/264)).
`Request.GetConfigPage.SITE` (page 5) returns
`owner.title`, `owner.provider`, `owner.url` and `thing.deployment_id`, and `SITE_DESCRIPTION` (page 6)
returns `owner.description` (`DeviceSession.getSite`).
See [device-location.md](device-location.md)
and the firmware-owned [wire contract](../../opensensor-space-firmware/docs/shared/ble-sync-protocol.md).
