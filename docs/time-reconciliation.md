# Automatic UTC and local Parquet reconciliation

**Scope:** how both phones set the sensor clock on connection and how the phone archive reads
the time of a row.
**Code:** `core/sync` commonMain `data/sync/SmartSyncPolicy.kt`, `data/ble/DeviceSession.kt`
(`synchronizeClockOnce`); `core/history` `OpenSensorFooter.kt` (`FileClock`).
**Related:** [sync-engine.md](sync-engine.md#smart-sync-and-state-changing-requests),
[history-pipeline.md](history-pipeline.md), [parquet.md](parquet.md).

The ESP32 owns sample timing. It writes no row before it has UTC, so every row of a file has its time.

## Connection and storage

Android and iOS run one shared clock policy (`SmartSyncPolicy`) after authentication and before
listing files, at most once per connection over Bluetooth or Wi-Fi (`DeviceSession.synchronizeClockOnce`,
claimed on the link, so a Smart Sync run on the same connection does not check again). It is
silent. No message, no button, and a failure only reaches the diagnostics log.
A fresh `STATUS` snapshot reports clock source, current `utc_ms` and `clk_age_s`. The rules, in order:

1. A phone clock earlier than the app build floor (`PHONE_CLOCK_FLOOR_MILLIS`) is
   wrong and is never sent.
2. A proto 3 sensor that did not answer `STATUS` (no push in 5 s and no cached read) is left
   alone. Nothing is known about its clock.
3. Send phone UTC when no anchor exists or the clock came from RTC after a power cut.
4. A network (`clk=3`, SNTP) anchor is replaced only when the phone measured the difference from
   a pushed `STATUS` and found it within a minute plus expected drift and half the request delay.
   A cached read carries no usable `utc_ms`, so a network anchor read that way is kept at any age.
   Beyond a minute one side was set by hand, and a hand-set phone is the likelier fault.
5. Any anchor under six hours old is kept, whatever the difference. Two phones whose clocks
   disagree, by seconds or by minutes, then set the sensor at most once per six hours between
   them and never flip-flop it.
6. An anchor at least six hours old is refreshed, and so is one whose age the sensor does not
   report when it differs by more than two seconds plus half the request delay.

The cost of rule 5 is that a phone with a wrong clock that set the sensor first is not corrected
by another phone for up to six hours. A sensor on Wi-Fi corrects itself sooner through SNTP.
The six-hour cadence uses the existing 50 ppm drift assumption (about 1.08 seconds), not
measured oscillator accuracy. A recent host or network clock survives reconnects, switching
transports and creating a new iOS byte pipe without another `SET_TIME`. The phone sends UTC,
so a time zone change on the phone changes nothing on the sensor. Legacy firmware with a usable UTC clock but no age/drift fields keeps
that anchor. A check that is cancelled, or fails before `STATUS` answers, made no decision and
runs again on the next call on the same connection. So does a `SET_TIME` that got no reply, a
timeout or a transport error, as the Wi-Fi sync switch does. A `STATUS` timeout, or an `ERROR`
reply to `SET_TIME` other than busy, is a decision and is not retried until the next connection.
A failed clock check does not
prevent downloading verified original files. There is no user-facing device-time setting or confirmation.
Only the Developer level shows the Clock card on Today, read only, with the source, age and drift.
The optional microsecond remainder in `SET_TIME` retains the phone's millisecond precision;
legacy firmware falls back to integer seconds. Only the acknowledged UTC/monotonic pair is
persisted as evidence, bound to the connection's original thing and full boot ID.

A phone does not need internet to supply its system clock or reconcile files. On supported
Wi-Fi firmware, SNTP supplies a network anchor independently. Loss of a radio link does not
invalidate the clock while the same boot continues. A reboot starts a new boot identity. A valid RTC can
seed it, otherwise the board records nothing until a new anchor.

Files an older firmware wrote without UTC sit under `thing=<id>/unsynced/boot=<id>/` with names that are not
a slot name. Of the `data_` files the app takes only those with a slot name (`DataFileName`, firmware decision
0007), so it neither lists nor collects these. They stay on the card.

## Time since boot

A row has `event_time_utc_us` and no monotonic column (firmware decision 0008). The footer `clock` holds one
anchor, the UTC and the time since boot of the same instant, in microseconds. `FileClock.sinceBootUs` reads

`since_boot_us = event_time_utc_us - anchor_utc_us + anchor_mono_us`

History uses it for the settling time of a column (`opensensor:settle_s`) and Metrics for the uptime span.
A file without a clock has no time since boot, and none of its rows count as settling.

## No estimated time

An older app dated rows without UTC from their time since boot and a clock receipt. No board writes such a
row now, and the column the estimate read is gone, so the app dates no row on its own. At the first start after
the update `ArchiveIndexRepair.clearEstimates` takes the estimated span off the index of older files. The files stay.
A row without UTC is counted and is not on a chart.

The phone still saves each accepted clock answer as an immutable app-private receipt, bound to the thing and
the boot ID. It is evidence only. Nothing reads it to date a file.

## Limits

Microsecond resolution is not microsecond accuracy. Phone clock error, Bluetooth latency, SNTP error and
oscillator drift remain. Host tests and builds do not establish radio behavior, RTC retention or power-cut
durability. Those require separately recorded Android, iPhone and board runs.

## Format and timer references

[Parquet UTC logical timestamps](https://parquet.apache.org/docs/file-format/types/logicaltypes/)
define epoch-based millisecond, microsecond and nanosecond representations. The firmware's
monotonic clock is boot-relative; see [Espressif ESP Timer](https://docs.espressif.com/projects/esp-idf/en/v6.1/esp32s3/api-reference/system/esp_timer.html).
The platform's [system-time documentation](https://docs.espressif.com/projects/esp-idf/en/v6.1/esp32s3/api-reference/system/system_time.html)
describes SNTP synchronization separately from RTC retention. Actual build versions and
board evidence remain in the firmware repository.

## Shared mobile clock policy implementation

`DeviceSession.synchronizeClockOnce` in `core/sync/commonMain` is the per-connection entry. Its
check subscribes before sending `STATUS`, so the response cannot outrun its waiter. BLE and LAN
status pushes reach the same policy on Android and iOS. A five-second fallback reads platform
status for quality and anchor age, but excludes potentially cached UTC from drift comparisons.
Cancellation propagates and never sends a late clock command. Only real `TIME_SET`
acknowledgements create receipts. File sync does not issue `FLUSH`, so the current
unfinished interval stays on the logger, and live readings remain available.
