# Documents, by concern

One file per concern. Most start with a **Scope / Code / Related** header, so a few lines tell you whether
it is the right file, and then hold the facts and decisions of that concern only. [status.md](status.md)
records what was verified. A dated result describes the revision it ran on.

What the app does is in the [root README](../README.md). Read
[devices-and-discovery.md](devices-and-discovery.md) and [cross-platform-guide.md](cross-platform-guide.md)
before planning new work, and [architecture.md](architecture.md) to find who owns what.

## Routing table

| I need to… | Read | Then open the code in |
| --- | --- | --- |
| Know what is verified on Android, iOS simulator, and real devices | [status.md](status.md) | `../opensensor-space-firmware/docs/boards/*/bench-verified.md` |
| Keep design and sync behaviour the same on iOS and Android, see what still differs and why, add a sensor family or transport | [cross-platform-guide.md](cross-platform-guide.md) | `core/`, `ui/`, `feature/`, `ios/`, `app/` |
| Understand the product direction, device families, the public H3 discover map and sharing rules | [devices-and-discovery.md](devices-and-discovery.md) | `core/publicfeed/`, `feature/discover/` |
| Get a new board or sensor working with no app change, and know what still needs app code | [your-first-board.md](your-first-board.md) | `core/model/`, `core/protocol/`, `core/sync/`, `feature/device/` |
| Know which values identify a sensor and how the app recovers after a reset or reflash | [device-identity.md](device-identity.md) | `data/DeviceLinkOwner.kt`, `data/ble/`, `core/database/` |
| Build, run or check the web app | [web.md](web.md) | `web/` |
| Build or extend the iOS app and shared Kotlin core | [ios.md](ios.md), `../ios/AGENTS.md` | `ios/`, `core/*/src/iosMain/` |
| Understand modules, layers, who depends on whom, "what a change touches" | [architecture.md](architecture.md) | `settings.gradle.kts`, `build-logic/`, each `build.gradle.kts` |
| Change a screen, the nav graph, detail levels | [screens.md](screens.md) | `feature/*`, `ui/designsystem`, `app/…/ui/` |
| Permissions, privacy manifest, Play Data safety and App Store label | [store-compliance.md](store-compliance.md) | `app/src/main/AndroidManifest.xml`, `ui/permissions/`, `ios/App/` |
| Read or change the store texts and graphics, drafts in English and Arabic with the limits and the open decisions | [store-listing.md](store-listing.md) | `tools/store-graphics/` |
| Look up an opcode, frame type, error code, UUID, LAN framing constant | [protocol-quickref.md](protocol-quickref.md) | `core/protocol/…/Frames.kt`, `DeviceGatt.kt`, `LanProtocol.kt` |
| Read files over a sensor's USB serial console | [transports.md](transports.md#usb-serial-console) | `core/usb/` |
| Take in files a person chooses, the phone's zip or single recordings | [sync-engine.md](sync-engine.md#files-a-person-chooses) | `core/imports/` |
| Touch BLE / LAN pipes, pairing, the LAN token, mDNS, reconnect | [transports.md](transports.md) | `data/ble/`, `data/lan/`, `data/DeviceLinkOwner.kt`, `core/sync/link/` |
| Touch file download, verification, lost windows, resume, archive paths | [sync-engine.md](sync-engine.md) | `core/sync/`, `core/archive/`, `data/archive/`, `data/DeviceFacade.kt`, `ios/shared/` |
| Touch auto-sync, WorkManager, the foreground notification, WifiLock, or the triggers that start a run early (companion presence, advertising flags, Wi-Fi arrival) | [background-sync.md](background-sync.md) | `data/background/`, `data/lan/LanWifiLock.kt`, `core/protocol/…/Advertisement.kt`, `ios/App/BackgroundSync.swift` |
| Touch Room tables, migrations, DataStore keys, on-disk layout, backup | [data-model.md](data-model.md) | `core/database/` (sources and `schemas/`), `core/settings/`, `res/xml/data_extraction_rules.xml` |
| Touch the index → tiers → derived-day → chart pipeline, metrics, moods | [history-pipeline.md](history-pipeline.md) | `core/history/`, `family/air/`, `data/history/`, `feature/history/` |
| Reproduce history host benchmarks and understand their limits | [perf/history-2026-10-11.md](perf/history-2026-10-11.md) | `tools/history-benchmark/` |
| Know why a reading is flagged or noted, per sensor model, with the sources and their limits | [air-quality-checks.md](air-quality-checks.md) | `family/air/` (`QcRules`, `SensirionQc`) |
| Recover UTC after reboot, automatic clock sync, corrected day partitions | [time-reconciliation.md](time-reconciliation.md) | `core/archive/`, `core/history/`, `data/history/`, `ios/` |
| Touch the Parquet reader/writer, GeoParquet, codecs, fixtures, oracles | [parquet.md](parquet.md) | `core/parquet/`, `tools/*.py` |
| Build, sign, release, run hooks/CI, use the demo sensor | [build-and-release.md](build-and-release.md) | `tools/`, `.github/workflows/`, `core/demo/`, `data/demo/` |
| Set a sensor's private location, tap only H3 provisioning, precision and country policy | [device-location.md](device-location.md) | `feature/device/`, `feature/setup/`, `ui/map/` |
| See why the shell and navigation are shared | [adr/0001-shared-navigation.md](adr/0001-shared-navigation.md) | `feature/shell/` |
| See the design notes behind the Thing kinds and the metadata-driven app, dated and partly built | [thing plugins](superpowers/specs/2026-10-27-thing-plugins/README.md), [metadata-driven app](superpowers/specs/2026-11-17-metadata-driven-app/README.md) | None |
| Change the peacock art | [design/peacock](design/peacock/README.md) | `ui/designsystem/` |
| Read the privacy policies | [privacy-policy.md](privacy-policy.md), a draft for the phone apps, its Arabic draft for the lawyer [privacy-policy-ar.md](privacy-policy-ar.md), which no app shows, and [privacy-policy-web.md](privacy-policy-web.md) for the web app | None |
| Avoid a mistake that was already made | [lessons-learned.md](lessons-learned.md) | (grouped by the concern above) |

Rules (non-negotiables and AI delegation guidance) live in [`../AGENTS.md`](../AGENTS.md).
Each code area has its own rules file, [`../core/AGENTS.md`](../core/AGENTS.md),
[`../feature/AGENTS.md`](../feature/AGENTS.md), [`../ui/AGENTS.md`](../ui/AGENTS.md),
[`../ios/AGENTS.md`](../ios/AGENTS.md), [`../build-logic/AGENTS.md`](../build-logic/AGENTS.md),
[`../tools/AGENTS.md`](../tools/AGENTS.md), and for Android the
[data layer](../app/src/main/java/space/opensensor/data/AGENTS.md) and the
[screen hosts](../app/src/main/java/space/opensensor/ui/AGENTS.md). The protocol
contract lives in the firmware repository,
[`ble-sync-protocol.md`](https://github.com/walkthru-earth/opensensor-space-firmware/blob/main/docs/shared/ble-sync-protocol.md), never here.

## How the concerns connect

```mermaid
flowchart LR
  F[devices-and-discovery] --> U[screens]
  F --> D
  P[protocol-quickref] --> T[transports]
  T --> S[sync-engine]
  S --> B[background-sync]
  S --> D[data-model]
  D --> H[history-pipeline]
  Q[parquet] --> S
  Q --> H
  H --> U
  T --> U
  B --> U
  X[cross-platform-guide] -.rules for.-> S & U & F
```

Read left to right. A byte on the wire (`protocol`) travels a pipe (`transports`), is verified and
archived (`sync-engine`), interactively or by the worker (`background-sync`), into files + Room
(`data-model`), which the `history-pipeline` turns into tiers and charts for the `screens`.
`parquet` is the codec both the sync verifier and the history pipeline read with.
`devices-and-discovery` defines what a device and a metric are, and the public map that sits
beside your own devices. `cross-platform-guide` holds the rules that keep both phones the same.

## Conventions in these files

- **Code paths** that start with `data/` are relative to `app/src/main/java/space/opensensor/`. Every
  other path starts at the repository root. A name such as `core/protocol/…/Frames.kt` skips the source folders.
- **"Uses → affects"** sections say what a file consumes and what breaks or changes downstream if
  you edit it. Search there before editing.
- A date is the day a decision was made or a fact was measured. "Unverified" means neither
  [status.md](status.md) nor the firmware's `bench-verified.md` records it.
- Host/JVM tests, iOS simulator builds, Android phone runs, and iPhone runs are separate
  evidence. A result for one platform does not qualify another.
