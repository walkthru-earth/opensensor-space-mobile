# Setup wizard and config forms

> **Status, checked 2026-12-24.** Built in #225, then replaced by the
> [setup manifest](../2026-11-17-metadata-driven-app/setup-manifest.md). No kind declares a step list in
> the app. The board template lists its steps, [`SetupPlan`](../../../../core/sync/src/commonMain/kotlin/space/opensensor/data/sync/SetupPlan.kt) adds the app floors, and the device keeps which steps are done.
> The wizard as it works now is in [screens.md](../../../screens.md) and
> [sync-engine.md](../../../sync-engine.md#thing-setup), its location page in
> [device-location.md](../../../device-location.md).
>
> - Still true. The closed set of field types, the `ConfigField` table with its gates and secrets, the
>   confirmation table, and that sharing is never a setup step.
> - Gone. `SetupFlows`, the sealed `SetupStep` list and the Site probe.
> - Open. The phone and health flows of section 4 ([#228](https://github.com/walkthru-earth/opensensor-space-mobile/issues/228),
>   [#229](https://github.com/walkthru-earth/opensensor-space-mobile/issues/229)).

Part of [Thing plugins](README.md). 2026-10-27, updated 2026-11-09 for #272.

## 1. Where it started

- The wizard had fixed pages (`FIND → NAME → LOCATION → SITE → WIFI → DONE`) and Device settings a fixed list of cards. The sensor card was gated by one column name.
- Location was required and had no Skip, because a Thing cannot be set up without a fixed or moving location. Site and Wi-Fi could be skipped.
- The nickname stays in the phone settings store (`SettingsRepository`), so it never reaches the sensor or the public feed.
- `SET_CONFIG` keys are rows of `ConfigFields`, each with its secret flag and gate. `SECRET_KEYS` is built from it.

## 2. Step graph per kind

The design was that each `ThingKind` declares an ordered list of steps in `SetupFlows`. Each step is a shared Compose page in `:feature:setup`, and first setup and later settings reuse the same forms.

```kotlin
sealed interface SetupStep { val id: String; val skippable: Boolean; val required: Boolean; val isPage: Boolean }
// Permission(UserAction), Find, Pair, Name, Location(required), Site, Fields(id, keys), Done
```

- A Permission step only binds `PermissionTriggers` to the next page's tap. It is never a wall. Permission and Pair are not pages.
- Sharing is never a step. Upload is turned on only from that Thing's settings (`devices-and-discovery.md`, AGENTS.md). Done may at most link to the setting.
- `SetupController` walks the pages over a `SetupPort` (`nearby`, `startFind`, `stopFind`, `connect`, `link`, `nickname`, `saveNickname`). `SetupLink` is the link as the platform sees it, and `SetupFailure` gives one message per failed phase (`UPDATE_FIRMWARE`, `PAIRING`, `UNREACHABLE`, `BLUETOOTH`).
- Find on iOS could later use [AccessorySetupKit](https://developer.apple.com/documentation/accessorysetupkit) (the iOS target is 18.5). Find on Android could use [Companion Device Manager](https://developer.android.com/develop/connectivity/bluetooth/companion-device-pairing) `associate()`, which the app already uses for presence.

## 3. Fields from data

A small closed set of field types, not full JSON Schema. No mature Compose or KMP JSON Schema renderer exists, and Home Assistant selectors show a closed set scales well. These are the types in `core/protocol/.../ConfigField.kt`.

```kotlin
sealed interface FieldType   // Text(minBytes, maxBytes), Digits(length), IntBetween(min, max), Choice(values),
                             // Toggle, Action, H3Cell, Country
enum class Applies { IMMEDIATELY, NEXT_SAMPLE, NEXT_BOOT, ONCE }
sealed interface Confirm     // Never, Always, When(value)

data class ConfigField(
    val key: String,
    val type: FieldType,
    val applies: Applies,
    val secret: Boolean = false,     // Bluetooth only, never in a log or frame
    val confirm: Confirm = Confirm.Never,
    val disrupts: Boolean = false,   // waits for a quiet link, DeviceConfigUiState.canDisrupt
)
```

- Placement. `ConfigField` and the `ConfigFields` allowlist hold only wire facts and live in `:core:protocol`. The dialogs live in `:feature:device` as `DeviceConfigDialog.Field` rows in `DeviceConfigDialog.FIELDS`, so no core module reaches into a feature or settings module.
- Confirmations come from data. `ble.pair` is `Confirm.When("none")`. Clearing bonds and rotating the token are `Confirm.Always` and `disrupts`. Reboot stays its own action. `DeviceConfigController.confirm()` stays the single place that sends a confirmed write.
- A key that needs a confirmation but has no `DeviceConfigDialog.FIELDS` row fails the table test in `:feature:device`.

| Key | `Confirm` | `DeviceConfigDialog` | `DeviceMessage.ConfigChange` |
| --- | --- | --- | --- |
| `ble.pair` | `When("none")` | `PairingNone` | `PAIRING` |
| `ble.clear_bonds` | `Always`, disrupts | `ForgetBonds` | `BONDS_CLEARED` |
| `lan.rotate_token` | `Always`, disrupts | `RotateToken` | none, the token is refetched |
| reboot, an action and not a field | own dialog | `Reboot` | none |

- Secrets are marked in the table. A secret field is never logged, drafted, sent over LAN or used as a default. `SECRET_KEYS` is built from it. The redaction tests stay.
- Labels stay in the app.
- App floor rules win over any schema. `ConfigFields.merge` lets a schema make a known key stricter, never looser. It keeps an unknown key only outside the app's reserved prefixes.
- The template's `config_keys` block carries the board's own keys, limits and labels. The typed builders stay for the app's keys.

## 4. Phone and health flows

Phone Thing. Pick sensors (barometer, optional mic), mic calibration, session rules, location, review. No pairing or Wi-Fi steps.
- Recording is an explicit session, since neither platform gives background sampling.
- The mic records dBFS marked uncalibrated until an offset exists. Where it is stored is stac-opensensor#2 section C.
- Precise location would be a new `AccessKind`, asked only from Start recording. Owner question 5.

Health. Pick read types, the system permission sheet, then a "stays on this phone" note. No location, sharing or publish steps.

## 5. Prior art

- [Home Assistant config flow](https://developers.home-assistant.io/docs/config_entries_config_flow_handler), [options flow](https://developers.home-assistant.io/docs/config_entries_options_flow_handler), [selectors](https://github.com/home-assistant/core/blob/dev/homeassistant/helpers/selector.py).
- [Matter commissioning](https://developers.home.google.com/matter/primer/commissioning). Fixed phases with one failure message per phase.
- [ESPHome](https://esphome.io) and [Improv Wi-Fi](https://www.improv-wifi.com/ble/). Host-side schema validation, Wi-Fi provisioning over BLE as one small state machine.
- [JSON Forms](https://github.com/eclipsesource/jsonforms). Data schema split from UI hints.
- [Meshtastic `ConfigRoute`](https://github.com/meshtastic/Meshtastic-Android/blob/main/feature/settings/src/commonMain/kotlin/org/meshtastic/feature/settings/navigation/ConfigRoute.kt). Wire config sections as the unit of settings. Avoid its hand written screen per section.

## 6. First step

1. Done, then replaced by the manifest. Slice 3 with steps as a `SetupStep` list and one `opensensor-board` kind.
2. Done. The `ConfigField` table drives `confirm()` and `SECRET_KEYS`.
3. Done. `ble.pin_set` replaces the echoed PIN. The Location page sends `thing.mobility` from the Fixed or Moving tap.
4. Done as `config_keys` in the template `firmware` block.
