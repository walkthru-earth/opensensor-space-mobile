# Screens, what the user sees, and which data path feeds it

**Scope:** navigation graph, every destination's behaviour, detail levels, the transport chip.
**Code:** `feature/shell` (`AppKey.kt`, `TabNavigator.kt`, `AppShell.kt`), `ui/Navigation.kt` (Android entries), `ios/shared/.../AppRoot.kt` (iOS entries), `feature/<screen>/` (shared screens, cards and controllers), `app/.../ui/<screen>/` (Android hosts, `*Route.kt` or `*Screen.kt` with a `*ViewModel.kt`), `data/settings/AppSettings.kt`.
**Related:** [history-pipeline.md](history-pipeline.md) (what History/Today read), [transports.md](transports.md) (what the Device screen writes), [background-sync.md](background-sync.md) (Auto-sync card, background runs).

## Navigation (Navigation 3 keys)

```mermaid
flowchart LR
  subgraph Bar["One bottom bar (app root)"]
    Discover["DiscoverKey<br/>Discover (start)"]
    Scan["ScanKey<br/>My devices"]
    Settings["SettingsKey<br/>Settings"]
  end
  Scan --> Today["TodayKey(address)"]
  Today <--> History["HistoryKey"]
  Today <--> Files["FilesKey"]
  Today <--> Device["DeviceKey"]
  Today -. Developer .-> Debug["DebugKey"]
  Files -. Detailed .-> Metrics["FileMetricsKey(thing, name)"]
  Discover -. Add your sensor .-> Setup["SetupKey(resume, pick, offer)<br/>Add sensor wizard"]
  Scan -. a sensor asks for setup .-> Setup
  Setup --> Today
```

**One bottom bar.** Both apps host the shared `AppShell`
(`:feature:shell`, [ADR 0001](adr/0001-shared-navigation.md)), one `Scaffold` whose bottom bar
(`BrandBottomBar`) holds Discover, My devices and Settings, around one `NavDisplay`. Android passes
its screens in from `MainNavigation`, iOS from `AppRoot`. No screen draws its own bottom bar. Discover is always the start tab, with or without a paired
device, and nothing is asked at launch.

- Each tab has its own Navigation 3 back stack, decorated separately, so an open device keeps its
  ViewModels while another tab is shown. The rules live in `TabNavigator` (plain class in
  `commonMain`, covered by `TabNavigatorTest` on the host and the iOS simulator). Every key is an
  `AppKey` saved through `AppNavConfig`.
- Reselecting the active tab pops it to its root.
- Back (Android predictive back, the iOS start edge swipe) pops the active tab's stack. At the
  root of My devices or Settings it returns to Discover. At the Discover root the Android app
  closes. On Discover the full property list of a cell returns to the cell first, and an open
  cell sheet returns to peek, through a `NavigationBackHandler`
  in the shared `DiscoverScreen` that wins over the shell's.
- A sensor opens on its Station page (`TodayScreen`), the hub of that sensor. The gear in its
  header opens Device settings, and a **More** card at the end opens History and Files at every
  level and Debug at Developer. Each is a plain push (`TabNavigator.push`), so Back always returns
  to the Station page, and the back arrow of the Station page returns to My devices. The bottom
  bar stays visible with My devices selected.
- The bottom bar is hidden only on Debug, Metrics and the Add sensor wizard, full-screen pages
  with their own back arrow.
- "Add your sensor" on Discover opens the Add sensor wizard over the My devices root, so closing it
  lands on My devices. A device screen that loses its session returns there too. Settings is reached only from the bottom bar.
  After pairing the wizard waits for page 1, then walks the sensor's `SetupPlan`
  ([sync-engine.md](sync-engine.md#thing-setup)), one page per step in the board template's order.
  Name, Location or Mobility, Site, Wi-Fi, Pairing and Paired phones are the Device settings cards.
  Pairing and Paired phones show from Detailed, and LAN never has a page. A board step is a
  `GenericFieldsForm` of its declared keys titled with its template `label` in the app language, or
  "Sensor settings" without one, and its action keys always confirm first. A required step
  this app cannot draw says to update the app and offers Leave. Location has no Skip on a fixed
  Thing. Mobility has no page of its own when Location is planned, the Location page shows the
  Fixed or Moving choice. Its area is picked on the full screen area map, the same one Device
  settings opens ([device-location.md](device-location.md)), and Moving needs no cell
  ([device-location.md](device-location.md#mobility-and-gnss)). Next waits until the sensor confirms
  a saved H3 cell or Moving. Only the area map's Save sends an area, so while the drafted area or
  country is not what the sensor stores (`DeviceLocationState.unsaved`), Next and Retry stay off and
  the page asks to save a location. One pure rule, `mayAdvance` in `SetupGate.kt`, decides this for
  Next and Retry before they send, and `mayMoveOn` asks it again once their bit is kept, without the
  form's own sending flag. It holds the page that draws the area map by its id, so a plan that drops
  the Location step while it shows does not open the way. Next, Retry and Skip stay off while a form
  sends. Next on Site or a board step saves the changed values and moves on once the sensor confirms
  them. Next and Skip then set the step's bit in `thing.setup_ack` and move on only once the sensor
  reads it back. When it does not, the page says the sensor did not confirm the
  step and Retry sends only the bit again. A setup left before Done resumes at the first step not done.
  After pairing, the close arrow and system back both ask
  "Leave setup?" first, and old firmware fails on Find with the update message. A sensor under Nearby
  on My devices that this phone has not added opens the wizard with it picked, never Today, so setup
  always comes first on both platforms. Find lists the picked sensor with its Pairing state before
  the wizard's own scan hears it.
- My devices opens the wizard by itself when exactly one sensor asks for setup (#272), at most once
  per foreground session. The shared `ThingSetupWatch` in `:core:sync` applies `ThingSetupPolicy` to
  the advert flags of the foreground Bluetooth scan (bit 6) and to the last page 1 the phone read
  from that sensor, with the board template's setup steps. The automatic open lands on Find with the sensor
  offered at the top, and nothing connects until the user taps it. Backing out spends the open, and
  the row keeps a compact "Finish setup" chip (added) or a "needs setup" tag (not added). A tap on
  "Finish setup" resumes an added sensor at its first step not done. When two or more sensors ask, My devices shows
  one "N sensors need setup" chip that opens Find, and never opens the wizard by itself. Leaving the
  foreground ends the session (Android `MainActivity.onStop`, iOS `sceneDidEnterBackground`). The
  watch only reads, so it sends nothing to the sensor.
- Each thing action has one home. Today holds Smart Sync, its Stop, Reconnect or Disconnect in the
  header, Forget in the header menu, and Debug at Developer. Files holds the archive list and Sync all. Device holds the sensor
  settings, Wi-Fi access, paired phones and Auto-sync. Every thing page reads one
  `ThingStatus` (connection, reconnecting, sync running, held in background). A page held by a
  background worker or Collect all says so and waits, it never offers Reconnect.

Every destination except Discover, Scan and Settings is keyed by the device's **Bluetooth address**, on both pipes, the
address keys the enrolled Room row and controller, including reconnect after a worker closes its
session. Archive/history use thing epochs; a full
`info.dev` check guards continuity. Returning to Devices retains other controllers and their work.

Each Navigation 3 entry owns its ViewModel and saveable UI state. Popping a detail page or
replacing a sibling tab clears that screen's jobs; the process-owned controller and any
WorkManager collection continue. Room and repository flows update visible screens without
manual reload. A screen refreshes device state after reconnect, when its request key changes,
or when the user requests it. Compose recomposition only renders the latest state.

### When the saved sensors cannot open

`AppShell` takes the app's `DatabaseGate`. While the database cannot open, `DatabaseProblemScreen` covers the app
with one message for a full phone, a file from a newer app or anything else, what the person can do, and that
nothing was deleted. Try again opens it again, and so does one quiet try each time the app returns to the screen.
There is no button that resets or deletes. See the public map opens Discover and Settings opens Settings, both of
which work without the user's own sensors, so the network switch is always in reach. Settings leaves out only the
old format files and the removed files (`SettingsController.savedSensorsOpen`). Every other page shows the message
until the database opens (`DatabaseProblemTest`). A save that fails for space, or a busy
database, never shows this message (`docs/data-model.md`). A choice in
Settings, Auto-sync or wake when nearby that cannot be saved shows its stored value again, with the one line
`setting_not_saved`. The name in Add sensor shows the same line and stays on its page. A cache that
could not be cleared says so under its row, with the size that is there.

## Detail levels (`DetailLevel`, DataStore)

| Level | Shows | Notes |
| --- | --- | --- |
| **Simple** (default) | The reading now (hero card), today so far, sync state in words with one primary action, the automatically synchronized clock, History and Files one tap away. Device settings as state in words and their actions | Designed first. No identifiers, hex, byte offsets, CRC, MTU, RSSI numbers, schema or firmware build strings, log tails or diagnostics |
| **Detailed** | + other particle sizes, particle counts, other measured columns, other sensors that measure the same quantity, board temperature and battery, storage counters, device card (firmware, protocol), **Finalize buffered rows**, Files chart and **Metrics** inspector (rows, time span, columns), transfer rate, the sensor, pairing and paired phones cards, token replacement | `AppSettings.detailed` |
| **Developer** | + identifiers and internals everywhere (thing, device and boot IDs, schema, dictionary, max_read, payload, endpoint, MAC, dBm, file names, partial counts, CF=1 raw values, codec, heap, uptime, footer, row groups, metadata) and the **Debug** destination | `AppSettings.advancedMode`. An old `advanced_mode = true` with no `detail_level` reads as Developer |

Only presentation changes. Every level reads the same data, and nothing the Simple experience
needs may depend on Developer. A new field states its level in code (`level.detailed`,
`level.developer`). In ViewModel state, `advancedMode` always means Developer and `detailed`
means Detailed or Developer. Files reads `detailLevel` directly.

Both apps use the shared detail-level setting and the same thing pages, so technical values stay behind
Detailed and Developer on both.

### What each level shows

| Screen | Simple | Detailed adds | Developer adds |
| --- | --- | --- | --- |
| Devices (Scan) | Name, paired and known tags, signal bars, archive line (mood for a banded metric, primary metric, day, synced ago), peacock guide when nothing is nearby, connect and privacy notes behind the top bar info button | Coverage percent and file count on the archive line | MAC address, RSSI dBm, thing prefix |
| Connection banner | Connected, Connecting, Setting up the link, pairing repair message | Failure reason | Service discovery, MTU, LAN authentication steps, reconnect reason and attempt count |
| Today | Hero by the family of the Thing (the peacock expression, number, mood pill, advice and snapshot note in its info sheet on air boards, the first primary reading, unit and scale step name on other things), today so far, temperature and humidity on ambient boards, Smart Sync, the sensor's notice line. The sensor clock is set automatically and not shown | Readings since midnight, placed and unplaced counts, Finalize, PM10 and PM1, particles, every other measured column no card shows (CO2, PM4), board and battery with its state, storage (problem counters only when not zero) with Finalize, device card | Thing in the top bar, sample number, CF=1 raw, raw counts, mV and USB mV, codec, partials, uptime, heap, dropped, errors and missed always, anchor generation, last sample instant on the read only Clock card, schema, IDs, dictionary, max_read, payload |
| Device | Device name and link in words, Auto-sync one line, wake when nearby, Wi-Fi state, scan and join. The pairing card only when it needs attention (default PIN, pending restart). Wi-Fi sync stays on and its token renews by itself | Firmware and protocol, sensor sticker card, pairing mode and Restart, paired phones and Clear, Bluetooth reachability line, network name, passphrase state, IP address, phone installation record | Display flag, RSSI, MAC, access point security and channel. The Sync over Wi-Fi card with its switch, server line, mDNS host, port, clients, discovered address, discovery errors, token held, Get token and Replace token. The Wi-Fi token line on Auto-sync and the no-token tag on My devices. IDs, endpoint, settings read age |
| Files | Local time per file, friendly size, state, Sync all, peacock when all synced, file count | Chart by file, Metrics inspector, transfer rate, current file progress, LIST failure text | File names, UTC folder subtitles, partial and microSD counts, FILE frame mismatch, resumed offsets, recovered windows |
| Metrics (Detailed only) | n/a | Size, rows, columns, UTC first and last, valid particle rows, column min and max | Footer, codec, schema, writer, statistics, index source, decode time, uptime span, sequence, boot, row groups, column types and footer agreement, key value metadata |
| History | Chart, metric chips, range, archive summary, Current and Earlier thing chips | (unchanged) | Thing ID on chips, Developer source card |
| Debug | Not reachable | Not reachable | Whole screen (pops itself when the level drops) |

## Copy and the info affordance

Every card shows a title, its value or state in words, and one primary action. A card may add one
short supporting line when the state needs it (a warning, "Restart the sensor to apply the
change"). Anything longer lives behind a small outlined **i** next to the card title:
`InfoButton(InfoContent(title, paragraphs…))` in `:ui:designsystem` (`InfoButton.kt`), placed through
`CardHeader(title, info = …)`. A card switch is a `SwitchRow` under the header, one labelled row that toggles from anywhere and reads as one switch. It opens `InfoSheet`, a bottom sheet with
the heading and short paragraphs. Its content description is "More about <title>". The same
pattern serves radio options: pairing modes show only their label, and their descriptions are
paragraphs of the pairing info sheet. Confirmation dialogs stay (reboot, token rotation, forget
paired phones, pairing mode none, finalize) with one or two short sentences. Copy rules
in `cross-platform-guide.md` apply, and missing values print "n/a", never a dash, through `notAvailableText()` on Today.
`CopyLintTest` in `:ui:strings` fails on a dash, semicolon (Arabic ؛ included) or sentence colon in any
`strings.xml`, every language included. The data layer
never writes sentences. Its snackbars are `DeviceMessage` codes (`DeviceMessage.kt` in `:core:sync`)
that `DeviceMessageText.kt` in `:ui:strings` maps once for both phones, Android snackbars and the iOS
link notices and sync lines alike. Today and Device settings pass the same codes on
(`TodaySource.notices` is a flow of `DeviceMessage`, and `DeviceConfigNotice.Device` wraps one), so no
screen words a code again. Exception detail stays in the log or a Developer-level line. Every
"N ago" line reads through `rememberAgoFormatter` in `:ui:strings`. Words that more than one module
shows live once in `:ui:strings`, and Android screens in `:app` read them from there too.
`CopyLintTest` fails on a key in more than one catalogue. The only exceptions are the words of
Android's sync notification, listed with the reason in `ui/strings/repeated-keys.txt`, and their
copies must say the same in every language. English text still repeated under another key is listed
in `ui/strings/repeated-values.txt`, which may only shrink.

| Screen | Behind the info button |
| --- | --- |
| Devices | How to connect, the pairing code, the privacy note. Collect from all |
| Today | Right now (NowCast or live, its averaging line, mood cues), Smart Sync, Clock at Developer (automatic UTC) |
| Device | Auto-sync and wake when nearby, Wi-Fi (passphrase storage), Sync over Wi-Fi at Developer (token, local network), pairing modes, paired phones, sensor sticker |
| Files | Chart by file legend |
| History | Valid readings, coverage, earlier things |
| Settings | What a detail level changes, Smart Sync never rewrites files |

### Languages

English and Arabic. Android lists both in the system per-app language picker
(`res/xml/locales_config.xml`, Android 13 and later), iOS in the app's Language setting
(`knownRegions`, `CFBundleLocalizations`). Arabic lays every screen out right to left. Rows, cards,
the bottom bar and sheets mirror because layouts use start and end. Back and paging arrows mirror
through `autoMirror`. Canvas charts keep time running left to right in both directions. Digits
are Latin (0 to 9) in every language on both phones, dates, times and notifications included. A number
goes into an Android string as `%1$s`, never `%1$d`, a date from an iOS formatter goes through
`latinDigits` in `:core:units`, and `LatinDigitsLintTest` fails on a new mix. A number field reads Latin,
Arabic-Indic and Persian digits, its change handler passes the text through `latinDigits`. The old files dates have
their own fields (`DateRangeEntry`), Material's read one set only. A passphrase, a name and a key stay as typed. Both points need a phone check. How to add a language is in
[cross-platform-guide.md](cross-platform-guide.md#languages-and-right-to-left). The Arabic copy is
machine drafted and waits for a native speaker's review.

## Permission timing

There is no permission wall. The app opens on Discover and asks only from the tap that needs a
permission. The shared `:ui:permissions` module holds the policy for both apps. `PermissionTriggers`
is the one table from user action to permission, `PermissionFlow` decides ask, explain or settings,
and `RuntimeAccess` runs it. `PermissionFlowTest` (commonTest, Android host and iOS simulator)
covers the table, both decision paths and the iOS status mapping. The Android launchers stay in
`app/.../ui/permissions/RuntimeAccess.kt`, the iOS ones in `ios/App` and the Near me actuals in `:ui:map`.

An in-app rationale appears only when Android reports one is due. Android offers the app's
system settings page after a denial with no rationale due, but only when a rationale was due
before that prompt or the permission was already asked in this session. Closing a first-ever
prompt with Back or a tap outside is quiet, since Android 11 and later do not count it. The page
opens through `rememberOpenAppSettings` (the app details intent on Android,
`UIApplication.openSettingsURLString` on iOS). iOS shows each prompt once and never
explains first. A fresh "no" is quiet. The next tap, or the Bluetooth and Local Network messages
on the iOS screen, offer Settings. Restricted access gets no link, since the user cannot change it.
iOS has no Local Network status API (TN3179), so it stays unknown until the browser reports
`PolicyDenied`. Store answers live in [store-compliance.md](store-compliance.md).

| Permission | Android trigger | iOS trigger | Without it |
| --- | --- | --- | --- |
| Bluetooth (`BLUETOOTH_SCAN` neverForLocation, `BLUETOOTH_CONNECT`; iOS Core Bluetooth) | Scan, Collect from all, Reconnect, Reconnect over Bluetooth. Turning the adapter on uses the system dialog from the same tap. Opening a sensor never asks, it opens on its archive and connects only over a ready link (#147). Once held, Devices scans while visible | My devices Scan or Collect from all tap, and Reconnect on a sensor page or in Device settings. With existing access it also scans on tab entry. First access creates `CBCentralManager` | Archive views (History, Files) still open. A sensor opens without a link until Reconnect |
| Local network (`ACCESS_LOCAL_NETWORK`, API 37+; iOS Local Network) | My devices Scan tap, and Allow local network or the Sync over Wi-Fi switch on the Developer card. Setup, the token and background runs never ask. Discovery runs only once held | My devices Scan or an automatic scan with existing Bluetooth access starts `NWBrowser`; Allow local network on the Developer Sync over Wi-Fi card also starts a browse | Bluetooth sync works. The token fetch still runs |
| Notifications (`POST_NOTIFICATIONS`, API 33+) | Sync now, Sync all, file sync, Collect from all, Auto-sync on, Set up wake when nearby. Asked once per screen | Not requested | The sync runs, its progress notification is hidden |
| Camera (iOS only, AVFoundation video) | Not requested. Google Code Scanner runs in Play services with no camera permission | Scan on the sensor sticker card in Device settings, straight to the system prompt with no rationale. A later tap after a denial offers Settings. Restricted gets a note only | Typing the sticker always works |
| Location (`ACCESS_COARSE_LOCATION` only, never fine) | Discover **Near me** only moves the map. The **Use phone location** button of the area map (setup Location and Device settings) obtains a one-shot fix, converts it to a resolution 8 cell and moves the map there. With no cell chosen yet that cell is drafted. A tap on a cell picks it, and **Save** sends only that cell and the country, which is filled offline when empty. No exact fix is stored or sent | Same explicit taps, When In Use with reduced accuracy | The map opens on the last area or the time zone region |

## Design system

The identity follows the website (`walkthru-earth.github.io`). Tokens live in the shared
`:ui:designsystem` module (`BrandTokens.kt`, used by Android and iOS) with the website role names (`main`, `ink`, `paper`, `surface`,
`accent`, `deep`, `text`, `muted`, `border`), light and dark, copied from `lib/brand.ts`
palette `sensing`. `BrandTokensTest` pins every value and checks text contrast on both themes.

- **Colour.** `brandColorScheme` maps roles to Material 3. Light primary is `ink` on `paper`,
  dark primary is `main` blue with `ink` text. The primary action (`PillButton`) and any
  selection use `FloatingControl.Selected` (Signal blue with ink) in both themes. The brand scheme is the default on
  every phone. Wallpaper dynamic colour stays off (identity first). Air-quality colours
  are the six WHO 2021 steps (`WhoStep.color`, mapped once by `WhoStep.color()` /
  `AirMood.color()`), a scientific scale, never brand colours, and Signal blue never judges a
  value. Ink on a step uses `onColor()`.
- **Type.** Quicksand (OFL variable TTF from google/fonts) for text, Cairo (OFL variable TTF
  version 3.130 from google/fonts `ofl/cairo`, the website's file with its `slnt` axis pinned to 0) for Arabic-script
  locales, right-to-left layouts and display numbers, because Quicksand has
  proportional digits and no `tnum` while Cairo's digits share one width. Both fonts and the
  type scale live in `:ui:designsystem` (`Typography.kt`, Compose resources under
  `composeResources/font/`), and both apps wrap content in the one `OpenSensorTheme`, so they
  render the same faces. Each weight pins the variable `wght` axis through `FontVariation.Settings`, which
  Compose resources apply on Android and on iOS (Skia `makeClone`). The language comes from
  `Configuration.locales[0]` on Android and `NSLocale.preferredLanguages` on iOS.
  `TypographyTest` checks the Arabic-script and right-to-left rule, the tabular display styles and that every
  weight sits inside the bundled axis. License texts ship in `composeResources/files/licenses/`.
- **Shape and components.** One content card radius, 32 dp (`CardShape`, used by `BrandCard`,
  tones Plain, Soft, Hero and Alert). Every content card on every screen is a `BrandCard` or
  wraps one (`SectionCard` adds an eyebrow title), list rows included. Screen lists pad their
  sides by `ScreenPadding` (16 dp) and space their cards by `CardGap` (12 dp). File names,
  endpoints and logs use the theme's `mono()` style. `ThemeLintTest` in `:ui:strings` fails on a
  raw card radius, `RoundedCornerShape`, `FontFamily`, `sp` size or `Color(0x` literal in a
  screen, and on a screen list without the two tokens, with a short allowlist for map swatches,
  map labels and a sensor declared colour. History follows the rule with no allowed entry, its
  chart is a `BrandCard`. The components live in `:ui:designsystem` for both apps. Every
  control uses a curved card, never a circle or full pill. `PillButton` (Signal blue with ink
  text and a trailing arrow, the one primary action) and `OutlinePillButton` use
  `FloatingControl.Shape`. Chips, `MoodPill`, small buttons and segmented rows use
  `FloatingControl.SmallShape` (`FloatingControl.segmentShape`), tags and the transport chip use
  `FloatingControl.BadgeShape`. Selected chips, the active segment, the selected Wi-Fi network
  and the bottom bar indicator use `FloatingControl.chipColors`, `segmentedColors` and
  `FloatingControl.Selected`, Signal blue with ink text (6.5 to 1 contrast). The bottom bar is
  `BrandBottomBar`, one component for Android and iOS, its selected icon on a curved card, not a pill. Circles stay only for
  round things (status dots, the mascot, ring charts, radio buttons and switches).
  `SignalBars` completes the set.
  Icons are `AppIcons`, the Material vectors the apps use, vendored node for node so neither app
  ships `material-icons-extended`.
- **Floating controls.** Anything over the map or a list uses `FloatingSurface`,
  `FloatingIconButton` or `FloatingTextButton` (the Scan and Sync all actions) and the
  `FloatingControl` shapes and tint (curved cards, Signal blue only for the selection or the one
  primary action, `primary = true`). Chips over a map take `FloatingControl.chipColors(overContent = true)`.
  A search over a map is `PlaceSearchField`, compact until tapped.
  The rules are in `docs/cross-platform-guide.md`, "Floating controls".
- **Mascot.** One peacock represents air moods and app states on Android and iOS. The original
  website reference (`ui/designsystem/src/commonMain/composeResources/drawable/peacock.webp`,
  from `public/mascots/`) stays the full welcome artwork. Compact, static portraits derived from
  that reference live beside it and are selected through `PeacockExpression`, `PeacockIcon` and
  `AirQualityPeacock` in `:ui:designsystem`. In-app portraits are at least 48 dp and keep the
  character's face, crest and feather gestures readable. They accompany live readings, archive
  summaries and History's ring, and replace generic faces or emoji in guide, empty, progress and
  success states. All art ships with the app and works offline, with no Internet asset fetch.
  The expression supplements the translated state or mood label, advice, value and unit.
  WHO thresholds, step colours and chart scales retain their scientific meaning. An image beside
  a label that already explains its state is decorative (`contentDescription = null`).
  Today uses one prominent portrait, 176 dp or 136 dp on narrow screens. Its head, crest and
  wing gesture extend above a smaller white backplate. The daily average and Smart Sync cards
  add their own values or state without repeating the character or the live mood label.

| Situation | Peacock expression |
| --- | --- |
| Fresh air / Fair | Happy / Calm |
| Getting hazy | Concerned |
| Poor / Smoky | Masked, with a serious expression |
| Thick smoke | Feather shield across the beak |
| Missing readings or an empty result | Confused, with the translated explanation beside it |
| Sensor warming up, stale or unavailable | Working, Sleeping or Concerned, with the sensor state in words |
| Collection in progress / verified success, in Files and notifications | Working / Happy |
| Android reconnect or sync failures | Concerned |

Android notifications use the same compact portraits as coloured large icons. Their small status
icon is a white-and-transparent peacock silhouette because Android tints notification icons.
Portraits preload off the main thread and are cached; the silhouette is also the immediate fallback.
The system controls notification icon sizing. This does not add an air-quality alert or an iOS
notification permission request.

## Route and screen split

A screen is a shared stateless `XScreen(state, onAction)` with its cards and its `XController` in
`feature/<screen>/`. On Android a stateful host in `app/.../ui/<screen>/` wraps it (ViewModel,
one-off events through `CollectEvents` while STARTED, launchers, permissions, confirmation
dialogs), and on iOS `AppRoot` does. Device, Today, Files, Discover and Setup have a `*Route.kt`.
The other Android hosts are `DebugScreen.kt`, `HistoryScreen.kt`, `SettingsScreen.kt` and
`ScanScreen.kt`. The Android only Auto-sync card is in
`ui/device/cards/`. Previews in
`ui/device/ScreenPreviews.kt` render light and dark at Simple and Developer from fake state.
The Wi-Fi `connecting` poll lives in `DeviceViewModel`. Capability questions (sensor sticker,
live profile, configurable) come from `DeviceCapabilities.from(info, live)` in
`:core:history` `commonMain`, never from schema strings in the UI. The 1 Hz clock is read only
by leaf texts (`TickingText`, `FreshnessLabel`), and the hero uses `rememberIsFresh`, which
flips once when a reading goes stale.

## Destinations

| Screen | Behaviour | Data path |
| --- | --- | --- |
| **Discover** | Public H3 map. Simple speaks in moods (mood legend, mood strip of areas, mood cell sheet). Detailed and Developer show the scale the feed publishes, WHO for PM2.5 and PM10. PM2.5 is labelled PM2.5 raw, because the feed's pre-aggregated means carry no humidity to correct with. The one feed is OpenAQ, read only with Show public sensors on. A label top right says "OpenAQ, data to 8 Oct", or "OpenAQ, data to 8 Oct, cached 2 h ago" when it shows the kept index offline. It has no 1h window, a "Data OpenAQ" attribution, and a failed read with nothing kept shows Retry. With the switch off the sheet says so and offers a button that turns it on. The info of the label and the legend lists each source with its date. Own pins are local only, and each "Your sensors" row shows the newest local reading with Live while linked, else its age. Simple reads that value from the rows that passed the stored checks (#91). Detailed and Developer show it as measured, with one flag line and an info icon when its quarter had flagged rows. A cell sheet says "Includes your sensor" only for a feed that folds in shared sensors once that sensor has uploaded. A moving sensor's pin says how old its place is, as in "12 min ago" (#263, `device-location.md`). See `devices-and-discovery.md` | `DiscoverController` over `OpenAqAggregatesFeed`, following `showPublicSensors` from settings on both apps. `observeOwnStatus` over the history tiers, the links and `ArchiveIndex.observeUploadedThings` |
| **Devices** (Home) | Scans for service UUID `255f595e-0001-…`, lists each board by its advertised name (`OS-xxxx` today) with RSSI + bond state, remembers known devices. Active controller rows show per-device connection/progress and open that controller. Each known device's card shows what the **phone archive** holds (files, last sync, last UTC day with valid readings of the thing's main metric as average + coverage by the average decimals rule ([history-pipeline.md](history-pipeline.md)) in the owner's units, from `LatestDays`, with a mood when that metric has a WHO scale and the step name of any other scale, PM2.5 corrected when that day has corrected buckets, else PM2.5 raw), no link needed. ≥ 2 known devices → **Collect from all N devices** (one worker pass, LAN if discovered + token else bond, up to two concurrent devices, missing files only; each already-owned device is skipped). One shared screen for both apps (`:feature:devices`, `MyDevicesScreen` over `DevicesController`). It merges nearby, known and Wi-Fi sensors into one list. Opening a sensor never asks for Bluetooth. It opens on the phone archive and connects only when Bluetooth is allowed and on, or over Wi-Fi when it has a link, and Reconnect in the thing header asks (#147). The Scan button floats at the end below the list, and the list stops above it, so no row is ever under it, at rest or scrolled, at any font size (#146). Existing access allows discovery while My devices is visible; Scan starts both searches and asks for missing Bluetooth and Local Network access from that tap. Either radio can still show results when the other is unavailable. A Wi-Fi result without a saved token first needs Bluetooth enrollment. Android collects in its worker. iOS collects one sensor at a time while the app is open. iOS cards show the same day line from its archive tiers. iOS link rows show connecting, connected, reconnecting (a dropped link under a run, or a paused Wi-Fi run) and failed (a lost bond), plus the Auto-sync mark. iOS has no pairing phase. | Ports `KnownDeviceStore`, `DeviceRadio`, `CollectAllPort`. Android `ScanViewModel` over `BleScanner`, `KnownDeviceDao`, `metric_bucket` DAY tier, `AutoSyncScheduler.collectAll`. iOS `DevicesBridge` over `CompanionState`, saved known records, `LanCredentials.list`, the Room index and `LatestDays.observe` over the archive tiers |
| **Today** | LIVE is read through the thing of the board's dictionary, its verified template (bundled, served or fetched) and app profile. CoreS3 shows board temperature (`imu_t`, never shown as air temperature), Waveshare ambient temperature (`t`) and humidity. Particle bins show only the keys the template declares. Cards follow the template, so a column it does not declare has no card. A null key or a declared key missing from a sample shows a dash, and an overflow sample clears every value. The particle cards also need the sample to carry the status column that gates PM2.5, or PM2.5 itself, even as null, on a board whose template names no status. A status that is not valid hides every PM value of its sensor. Without a status each value stands on its own. Before INFO arrives the live card waits quietly. Only INFO with a dictionary whose template nothing verifies shows the explanatory unsupported placeholder, and collection still works. **Hero card** (`MetricHeroCard`, PM2.5 from `NowReading`): the EPA NowCast of the last 12 whole UTC hours of the phone archive (`pm25NowCast`, corrected PM2.5 first, then raw) once two of the three latest hours are there, else the live value, corrected from the live CF=1 value and RH when RH is valid, else the atmospheric raw value. One large six-mood peacock portrait rising above a small tilted backplate, big number labelled "PM2.5 corrected" or "PM2.5 raw" by the basis of the value shown, one short averaging line under it at every level ("NowCast of the last 12 hours" in Detailed, "Based on the last 12 hours" in Simple, "Live reading" before a NowCast), Detailed adds the live value under a NowCast and the raw value under a corrected one, mood pill, advice and comparison, the averaging explained first in its info sheet. A live value the rolling `LiveQc` checks flag (#91) shows "Flagged as suspect" with an info icon listing the reasons in Detailed, and in Simple shows no mood, only "This reading looks off, so it is not rated." The value itself is never changed. **Today so far** = the *local* day's weighted average + coverage from the hourly tier, corrected PM2.5 when the day has it, else raw, with its label (re-evaluated every minute), or an indication that time synchronization is pending. Sensor state (warming up / stale / error) in words before any number. **Notice line**, at every level while the link is ready, under the connection banner and outside the list, shows the raised STATUS `nt` bit of highest priority (`TodayUiState.notice`, `StatusNotices.top`, bit 5, 0, 1, 3, 2, 4, 6), the same one the board screen shows, in the board's words ("Battery low, not recording, connect power" first). Faults show as a warning strip, `flash_fallback` ("Saving to internal memory, check the storage card") and `upload_stopped` ("Upload stopped, fix it in the OpenSensor app") as a quiet note, since rows are still saved. The `upload_stopped` note has a **Cloud upload** button that opens Device settings, where the Cloud upload card is. Firmware without `nt` shows none. At 1.3 font scale and up, or under 300 dp wide, the portrait sits above the number instead of beside it (`heroStacked`), and the quieter hero text keeps 4.5 to 1 contrast (`heroQuiet`). **Smart Sync** checks clock quality, synchronizes UTC automatically, downloads/verifies missing files and reports real/estimated/unplaceable readings plainly. The back arrow returns to My devices and keeps the connection. Disconnect closes only this device. A **More** card ends the page with History and Files at every level and Debug at Developer, each a plain push that Back returns from (#117). Always: automatic clock state. Detailed adds **Finalize buffered rows**, every measurement card and the device card (`status.open`/`open_rg` only when present). A board with several sensors for one quantity shows the sensor of its declared primary as the headline, else the first in template order, named in its label, and Detailed adds the **Other sensors** card (`OtherSensorsCard`), one group per other sensor with its own state and values, n/a while it has no reading. While the headline sensor is absent and another particle sensor of the board is there (`LiveReading.airNow`), the hero and the measurement cards show that one under its own name, for example a Waveshare V2 with only a SEN63C. Nothing is stored or merged under the plain columns, the NowCast of the absent sensor is not used, and **Other sensors** then lists the absent one and the columns no other card shows, such as CO2. "No particle sensor" shows only when none answers. **Today so far** takes the raw PM2.5 of another sensor last, when the day has no headline PM2.5. Cards come from the template and the primary column. The capabilities of the Thing pick a `FamilyPresenter` from `HeroRegistry`, the air one for a Thing whose LIVE shows PM2.5. Detailed adds a metrics card only when a measured column shows on no other card, and on an air thing only once a LIVE sample is there. A battery voltage the template calls measured lists there from Detailed until the board card shows it at Developer. An auxiliary one on a board without a state of charge lists there at Developer. A thing that is not air gets `GenericMetricHero`, so a soil board shows soil cards. The board card shows the battery percent and its state from the template classes (Waveshare `bstate`, CoreS3 `chg`), in words beside the icon. **Forget** sits in the header menu, needs no link and asks first. Android keeps the system bond, iOS removes the app record and the Keychain Wi-Fi access and says the bond is removed in iOS Settings. One shared screen and copy for both apps (`:feature:today`, `TodayScreen` over `TodayController`), which owns the Finalize and Forget confirmation dialogs. Debug shows at Developer level only. On iOS an enrolled sensor opens the shared Today destination from My devices. Today reads INFO, STATUS and LIVE from an authenticated LAN session when present, and prefers it for Sync, UTC synchronization and Finalize; Bluetooth is used when LAN is unavailable. The gear in the header opens the shared Device settings, which borrow authenticated LAN when available, while obtaining or rotating the Wi-Fi token requires Bluetooth. The sync bar has no byte total. On iOS the freshness labels and sync times are the instants the messages and the run arrived, kept by `CompanionState`, so looking again never moves them. A sensor page the user left open reconnects when the app is back on screen, unless Collect all holds the link. Disconnect or leaving the page ends that. | Port `TodaySource`. Android `TodayViewModel` over `DeviceFacade`, `live`/`status` pushes, `DeviceCapabilities.reading(live)` + `NowReading.of(reading, nowCast, liveFlags)`, `HistoryRepository` for Today so far and the NowCast. iOS `CompanionTodaySource` over `CompanionState`, `IosArchive` and `BluetoothCompanion.command` |

Today shows the battery percent as at most 100 %, since a Waveshare gauge can report more. History and the
Files chart show the stored value.
| **History** | Day · Week · Month · Year of one logger **from the archive** (no session), whole local days (1/7/30/365). Day = a local-day **ring** + one hourly column per elapsed hour (23 or 25 across daylight saving changes; repeated 01:00 hours show their UTC offsets). Each ring hour grows outward by its WHO step and sits on the neutral track inside a 3 to 1 border, so the step colour reads true and the step never rests on colour alone, and screen readers step through the ring hour by hour after its summary. At a font scale of 1.3 or more the day's value moves below the ring. Week = hourly columns. Month/Year = **local-day calendar heatmap** + daily/weekly columns. A calendar day fills its cell from the bottom by its WHO step inside a 3 to 1 border, Month rows are 48 dp tall so each day is a full touch target, and a month label that would overlap the one before it is left out. Bars are hourly, daily or weekly values rolled up by each metric's template aggregate, a mean unless the template says sum, mode, minimum, maximum or point (a caption says which), coloured by their own WHO 2021 step on a neutral background (neutral ink for metrics without a WHO scale), faded by coverage, hollow-dashed on estimated time; y axis from zero, 95th percentile with a floor, snapped up to a WHO edge for PM2.5 and PM10, off-scale spikes capped and labelled; dashed, labelled WHO 24 h guideline line for PM2.5 (15) and PM10 (45). The touch readout names the mood and WHO step in words. A metric on any other published scale takes its steps, colours, names, line label and period from that scale and never reads as WHO. Values show the column's decimals, at least one for an average. Neutral signed metrics include negative values and a zero baseline. Tap or drag sideways to read a column, a vertical swipe over the chart scrolls the page. Paging back uses local dates and stops at the first archived day, and a **Today** button returns to the current span. An open span follows the clock across local midnight. Metric chips come from the board template datastreams of the thing's files and show only metrics with valid archived buckets. They open on the primary metric (`AppProfile.derive`), PM2.5 corrected on the bundled air boards. Simple offers only the primary metric, with PM2.5 corrected and not raw. A board with no primary metric offers them all. Detailed and Developer offer every measured metric, PM2.5 corrected then PM2.5 raw. A thing without humidity has no corrected buckets, so its first available metric (PM2.5 raw) replaces the default. Earlier authenticated thing epochs can be selected separately. Rows the stored checks flagged (#91) stay in the chart in Detailed and Developer, with one flag line and an info icon under the summary. Simple leaves them out of the values, the WHO step and the coverage fade, and shows no flag. A day read from its raw files, today for example, carries no flags. Today so far shows the plain mean of the hourly tier. Day and Week add a Track card when the rows reported a fix or name more than one cell, a still map of the thing's own H3 cells by location source and a strip of the span with its no-fix stretches outlined (#263, `device-location.md`). One shared screen for both apps (`:feature:history`). On iOS the History button on My devices opens the whole phone archive, and the More card of the Station page opens that sensor's history. | `HistoryController` → `HistoryWindow` → `HistorySeriesReader.observe` → rows (Day) or tiers (Week/Month/Year); `Columns.rebinHours/rebinLocalDays/rebinLocalWeeks`. See [history-pipeline.md](history-pipeline.md#shared-screen-featurehistory-18) |
| **Files › Chart by file** | One column per synced file in **file order** (not time): a 3-row FLUSH file is as visible as a full window; files without a UTC time say so; label jumps show where the logger was off. Metric chips follow History. The chart opens on PM2.5 corrected, Simple offers corrected only and Detailed adds PM2.5 raw. When no read file has a humidity reading it opens on PM2.5 raw and offers no corrected chip. A raw choice falls back to corrected when the level returns to Simple. 96 files/page, tap → name · rows · valid rows · span · mean/min/max, all three by the average decimals rule. Archive only. | `HistoryRepository.fileSummaries` → `FileSummary`, chips from `fileChartMetrics` |
| **Files** | Device manifest grouped by **local calendar day** (dated files: the SD path `day=` and the name's `HHMM` are UTC, so `FileGrouping` converts the window start to the phone's zone; the header's subtitle names the UTC folder(s), each row shows its local start time, and a further file of the slot its number, "13:00, file 2") then benchmarks / legacy. **Sync all** downloads what the archive lacks with per-file + overall progress and "recovered N lost windows". A `data_` file without a slot name is not shown and not synced. Per-file state: not synced · partial · syncing · synced (verified) · removed from phone · mismatch · invalid name. A file the user removed in Settings stays removed and is not downloaded, and counts as done for Sync all. A `LIST` refresh (manual, post-connect, post-sync) keeps the previous list on screen, "refreshing…" while in flight, "Refresh failed: …, showing the last listing." on failure (`ManifestState.last`); the red full-width "LIST failed" card appears only when no listing exists yet. Share/Inspect resolves the exact storage `(INFO/enrolled thing, filename)`, including legacy/benchmark paths and retained producer-thing paths; missing ownership refuses a cross-device fallback. Sharing or saving asks first unless every file says the sensor was fixed, because files of a moving sensor hold a dated track of areas. The question stays open through a rotation ([device-location.md](device-location.md#mobility-and-gnss)). Rows have no tap of their own. Each offers its actions as separate 48 dp buttons that name the file, Share when synced, Sync while it is only on the sensor and the link is ready, and Metrics (Detailed). The no-listing failure card has a **Try again** button while the link is ready, and an empty phone archive shows a short guide. Byte counts read KB, MB and GB in steps of 1024, chosen after rounding so a count just under 1 MB reads 1.0 MB, through `byteSize` in `:core:units`, which the Android sync notifications and messages share. Auto-sync lives only in Device. One shared screen for both apps (`:feature:files`), the device listing, sync controls, link banner and chart come in through slots on Android, and its back arrow returns to the Station page. Without a device listing it shows the phone archive grouped by local day. On iOS the Files button next to History on My devices lists the whole phone archive, and the More card of the Station page opens that sensor's files. | `FilesController` (`:feature:files`), `SyncPlanner`, repository `sync` state |
| **Export** (from Files) | Share one file, share all files loose, share or save a zip of the raw archive, and **Share daily files (derived)**, which zips `derived/v1/<thing>/day=….parquet` and manifests on both phones, under the same entry names. Each phone first brings the day files up to date, Android through `HistoryDeriver.ensureDailyFiles` and iOS through `IosArchive.dailyFiles` (#301). It builds a day with changed or new sources and a day the quota or the OS evicted, and drops a day with no source left (#395). A day an older app built stays out of the zip until it is built again (`DerivedStore.shareable`). Android shares through the chooser and saves through SAF. iOS shares through `UIActivityViewController` and saves through `UIDocumentPickerViewController(forExporting:asCopy:)`. Every share, and the iOS save, stages copies in its own run directory (Android `cacheDir/export`, iOS `tmp/opensensor-export`), removed once the sheet closes. Runs coexist, so a later export never removes a file an earlier share still offers or another thing's controller is still staging. A run that is staging or shown holds a lease in `ExportRuns`. An Android share has no close signal, so its run is released when the chooser opens and removed by age, one hour after that, by the next export's sweep or the startup janitor. A leased run is never swept (#161). The Android **Save zip to…** streams the zip straight into the `CreateDocument` target through `ExportPresenter.saveStreaming`, so it needs no cache copy as large as the archive, and a failed write deletes the half document. Shares stay staged because the chooser gives no close signal and its targets read a finished file by URI, often with its size, after the chooser returns. A pipe would have no owner to keep it open. The daily zip is share only, so it stays staged, and adding a daily save would be a new menu entry. iOS `UIDocumentPickerViewController(forExporting:)` exports an existing file URL, so its save stays staged. A staged zip is checked against the free space of that directory, and an export that would not fit says so before anything is written (#61). Every zip goes through `ArchiveExport.writeZip`, which closes each source after its copy. Every export holds exactly the verified records the page lists, by their keys, the connected thing's alone when it is known and every thing's on the phone archive page. A final without an index record, such as a `PAR1` failure the janitor keeps, is never exported. A listed final that is gone by the time its zip is written is left out, and `writeZip` and `StagedFile.skipped` count it. The Files snackbar says how many were left out once the sheet or picker returns. The zip fails when no Parquet file is left, and a manifest goes in only beside its own day's Parquet file, so a daily zip never holds a manifest alone (#395). Any other open or read error, such as a denied permission, still fails the export (#168). The daily zip keeps only the `derived/v1/<thing>/` folders of those same things (#156). Exports only read the archive. | `FilesController` over `ArchiveExport` (`:core:archive`), `ExportPresenter` per platform |
| **Device** | **Auto-sync** card (any proto): per-device switch; **wake when nearby** line + *Set up wake when nearby* (one system dialog; a BLE session is dropped for it and restored) / *Turn off*. Every other card comes from the board template's `firmware.settings`, in its order (`DeviceSection.of`, drawn by `deviceSettingsItems`). `location`, `mobility` and `site` share the one Location and site card, `wifi`, `pairing`, `lan` and `bonds` are the cards below, and `name` has no card. Any other section is a card titled with its template `label` in the app language, or **Sensor settings** without one, a `GenericFieldsForm` of its declared page 7 keys with *Save on device*, its action keys confirming first, and a section with no key the app may show is left out. A template without `settings` shows no card here. The level gates stay, pairing from Detailed or when it needs attention, paired phones and the sticker card from Detailed, Sync over Wi-Fi at Developer only. The `sensor` section on a board with sensor identity: **air quality sensor** card selects the supported Plantower PMS5003T, scans its barcode with Google Code Scanner or accepts manual sticker entry and shows the batch. Board acknowledgement precedes the phone's installation history entry. Barcode scanning may download a Google Play services module on first use; manual entry remains available. v2 (Detailed): Bluetooth pairing mode (Random code, Fixed PIN, No code, descriptions in the card's info sheet), the fixed PIN typed masked with *Show PIN*, dropped when Fixed PIN or the page is left. While the PIN or Wi-Fi passphrase field is on screen it is kept out of captures, `FLAG_SECURE` on Android, and on iOS a cover before the app switcher snapshot plus a forced mask while the screen is recorded or mirrored. iOS cannot block a still screenshot, so a screenshot hides a revealed PIN or passphrase again (#164). **Restart device** (confirm). The default PIN warning and the pending restart notice also show at Simple. **Wi-Fi**: state/IP/RSSI, *Scan networks* → pick → hidden passphrase → *Save and connect*, polled while `connecting`, radio on/off. **Sync over Wi-Fi** (Developer only): server on/off, token held?, *Get Wi-Fi token* (BLE only), *Replace token* (confirm), *Allow local network* (API 37+, asked from the action). Below Developer the phone fetches the token and switches the server back on by itself, once per Bluetooth connection. **Clear paired phones** (Detailed, confirm). **Cloud upload** (every level, after the template's cards, only when the board answers page 8, `DeviceSection.Upload`): status from page 11 in words (state, files waiting, last upload, last problem, next try, a warning when `taken` is above 0, that the store already has other files with these names and the owner's are still on the card, SAS end warning), the *Upload files* switch (on reads page 11 again first and, when `collection` is not `ok`, asks **Upload without a summary?**, then asks for the CC BY 4.0 consent, off is sent as it is), *Set up storage* or *Change storage* with a provider preset (AWS S3, Cloudflare R2, Backblaze B2, Wasabi, DigitalOcean Spaces, Hetzner, MinIO, RustFS, Ceph RGW, Garage, SeaweedFS, Google Cloud Storage, Azure Blob, source.coop, other S3) that fills the store values and links its guide, the values of that kind checked with `UploadRules` as typed, never trimmed, keys masked with no reveal, *Replace* or *Keep stored* for a stored key and no Show, key fields enabled only on Bluetooth with pairing random or fixed, host fields from Detailed, style, never overwrite, plain HTTP and the CA from Developer or for other S3. *Test upload* polls page 11 every 2 s for up to 150 s and shows each step, with *Turn off never overwrite* when the store refuses the header. *Try again now* when the uploader stopped, *Forget storage* (confirm). Under the buttons, while the form is closed, a read only **What the sensor will publish** panel (#266) shows the Thing Collection the board will write from the saved site and target, each fact as one spoken element (site name, published by, hosted by, copy of, files go to, license), *Show the summary file* and *Copy the summary file*. When the board will refuse it says why instead, no organisation, no host link or no original data link. **Upload without a summary?** (`CollectionGapDialog`) names what is missing for each page 11 `collection` value, `no_target`, `no_provider`, `no_host_url` and `no_source_url`, and says so plainly when the value is missing or unknown (`CollectionGap`). Its main action is *Fill in the owner details*, which scrolls to the Site card and focuses the missing field, or *Change storage* when the storage settings hold the fix. *Upload anyway* goes on to the consent, so the owner is never blocked. Upload that is already on is never turned off. The card shows the same reason under its status, with *Fill in the owner details* or, for a storage reason, its own *Change storage* button, and the panel does not repeat a known reason. A site save reads page 11 again, so the hint clears by itself. With a stored target the Location and site card shows even when no template declares it. A new kind or S3 flavour starts fresh and asks every key again. Wi-Fi has no separate Check again, the state refreshes while the page is open. **Location and site**: Fixed or Moving where the firmware reports it, the area, the country (filled offline from the bundled Natural Earth file when empty, editable from Detailed) and, on firmware with site keys, the owner name, organisation, link, description and deployment ID with **Save site** ([device-location.md](device-location.md)). Without site keys the card is **Location** and shows no site fields. Reconnect sits in the top bar only when the thing offers it. It and Reconnect over Bluetooth ask for Bluetooth from the tap. Pairing choices are 48 dp rows 8 dp apart. The Wi-Fi radio, Sync over Wi-Fi and Auto-sync switches are labelled `SwitchRow`s. A field that cannot be saved says why under it and is read out (passphrase under 8 or over 63 UTF-8 bytes, a sticker for another model, a country that is not two letters, `FormChecks`, a site value that breaks a firmware rule, `SiteRules`). A refused key names the card it is set from (`ConfigFields.groupOf`). Every write is one validated `SET_CONFIG`. The cards, the four confirmations and their copy are one shared section (`:feature:device`, `DeviceConfigController`). Android draws them inside its Device screen. iOS shows them as the Device section of a thing (`DeviceKey`, an Auto-sync switch first for a known peripheral), over authenticated LAN or Bluetooth, with the VisionKit sticker scan (Scan shown only on A12 and later, camera asked on that tap) and manual entry, and no installation history or endpoint line (parity P53 to P63). Worker-owned sessions mark controls busy; interactive sync/config/raw commands wait for that run to finish. Disruptive buttons are disabled while a sync runs (`canDisrupt = canEdit && !syncRunning`). | `DeviceSession.getConfig/setConfig/wifiScan/reboot/getToken` via repository |
| **Settings** (tab) | **Detail level**. Device UTC synchronizes automatically with no clock setting. **Show public sensors**, the one switch for Discover network use. **Units**, Automatic (default, the phone's measurement system, imperial for the US, Liberia and Myanmar), Metric or Imperial, applied live to every reading, chart label and spoken summary on Today, History, Files and Discover. Conversion lives once in `:core:units` (°C to °F, hPa to inHg, mm to in, m/s and km/h to mph, m to ft, km to mi and a few more), and a converted value keeps the precision of its column. A board template names units by UCUM code, and `UcumDisplay` shows each as its symbol (`ug/m3` as µg/m³, `Cel` as °C, `[ppm]` as ppm, an annotation such as `{count}` as no unit). `Cel` converts like °C. µg/m³, ppm, %, mV and unknown units keep their value. Bands, moods, colours, chart geometry and stored data stay SI. One shared screen and copy for both apps (`:feature:settings`). Both platforms use automatic UTC regardless of legacy clock preferences. Notes behind the info button. **Storage** shows sensor files, History cache, map cache and temporary files in MB, with Clear on the two caches. **Old format files** (info button) finds device files in the old layout for the dates the person chose, a UTC date range limited to the days the phone archive spans plus one, or all dates by its own button (`OldFilesChoice`). Without a choice Find asks for the dates, and Apply takes a whole valid range only. It shows the count and MB, and removes the files from the phone after one confirmation that names the dates. Files that could not be read are shown as a count, never as none found. It may run while a sync runs. After a removal the card shows what went, how many could not be removed, how many stayed, and when History updates later. A removal that throws shows its own failure line. Nothing is sent to the device. **Removed files** shows how many removed files sync skips, and **Download again** (one confirmation) forgets them, so the next sync downloads them again when the device still lists them. Other sensor files are never deleted. Each Storage row reads as one sentence with its size or status, and its buttons name what they act on. About shows the version, a short privacy note, the font licence, *Privacy policy* (the page of `opensensor.privacyPolicyUrl`, or the bundled draft while none is set, `PrivacyPolicy.kt`) and *Third-party notices*, a sheet of sections that open on a tap: `NOTICE`, the libraries this app ships with their licences (generated at build time, [build-and-release.md](build-and-release.md#third-party-notices)), the licence texts, the own notices of the MIT and BSD libraries and the two OFL texts (byte copies in `feature/settings` `files/notices/`, kept equal by `BundledNoticesTest`). Device settings stay in the Device section. | `SettingsController` over `SettingsRepository` (`:core:settings`) and `StorageControls` (Android `AppStorageControls`, iOS `IosArchive.storageControls`), old format cleanup in `LegacyFileCleanup` (`:core:history`), removed files in `PrunedFiles` (`:core:archive`) |
| **Metrics** (Detailed) | Shared on both apps (`:feature:files`). One archived file through the app's own reader: rows, row groups, schema/writer version, codec, footer size, UTC/uptime span, sequence range, valid rows of the headline metric, per-row-group spans from footer statistics, every column decoded (nulls/min/max/first/last/"footer agrees", only the first and last value formatted), key/value metadata. A geometry cell shows a point as `lon` and `lat` to five decimals, the H3 cell centre the file holds, and any other shape by its type. A status column with `classification:bitfields` in the file's board template shows in place of min and max what it had set in any row, in the template's words, and a set bit the template does not declare as its number (#350). A field longer than one bit shows its value, also a 0 the template names, and one that held only its `nodata` value shows as missing. After six lines it says how many more there are. A floating point value is read as bits only when it is a whole number. The template has these words in one language, so Arabic shows them as written. At Developer level a Rows card pages through the rows by row index, 20 at a time, decoding only the row groups that hold the page and formatting only its rows (#98), with the short template names in a status cell. A page that cannot be read shows "Rows could not be read" with a retry button instead of a spinner. The archive copy is never touched. | `FileInspector` over `ParquetFile` (`:core:parquet`) |
| **Debug** (Developer) | Active transport + endpoint + `payload_max`; Smart Sync decision trace and archive time accounting (real / same-boot estimate / unplaceable); live `status` JSON; last 200 raw frames (dir, type, len, first 16 bytes; `TOKEN` and `SET_CONFIG` redacted); **Device log** (`LOG_TAIL`, up to 65535 bytes, `DeviceSession.LOG_RING_BYTES`); **Raw command** (hex → decoded frames; refuses `REBOOT` and `SET_CONFIG`, which need the Device screen's confirmation). | `FrameRecorder`, `DeviceSession.rawCommand`, `DeviceFacade` diagnostics |

The Debug screen is one shared Compose screen in `:feature:debug` (`DebugScreen`, `DebugController`)
for both apps. A platform lends it a `DebugSource`. Android adapts the connection repository and its
long-lived session (`RepositoryDebugSource`). iOS takes a lease of the connection's `IosLink` for each
request (`IosDebugSource`) and keeps one frame recorder per sensor (`FrameRecorderRegistry`), so the
frame history covers Bluetooth and Wi-Fi syncs and debug requests alike. The denylist
(`RawCommandPolicy`, `REBOOT` and `SET_CONFIG`) and the redaction (`FrameRedaction`) live in
`:core:sync` and are checked twice, in `RawCommandSender` and again in `DeviceSession.rawCommand`.
Status and config JSON pass through `FrameRedaction.scrubSecrets` before they are shown. The shell
opens Debug only at the Developer level (`TabNavigator.openDebug`), and the screen pops itself when
the level drops. iOS opens it from Today at Developer too, and requests borrow authenticated LAN or Bluetooth. iOS feeds
the Smart Sync trace card from `IosSyncDiagnostics`, and reads the config on request.

## The transport chip

Today, History, Files, the file inspector, Device and Debug share one top bar, `ThingTopBar` in
`:ui:designsystem`, with one container colour on both phones. Its subtitle row starts with
`TransportChip`, **Bluetooth** or **Wi-Fi LAN**, from Detailed on Today, History, Files and Device and always
on Debug. Simple never names the pipe. On Android the single source is
`DeviceFacade.activeTransport` (re-evaluated on every session swap *and* connection state change,
de-duplicated). Never derive it per screen from the session object
([lesson](lessons-learned.md#ui--compose)). On iOS Files reads it from `IosDeviceFiles.chrome`, History from `DevicesBridge.transportFor`, Debug
from `IosDebugSource`, Device from `DeviceConfigBridge`, and Files and Debug show the shared
`ConnectionBanner` while the link is not ready, as Android does. The banner and
`ConnectionState.describe` live in `:ui:designsystem`, and the link words other pages share
(ready, connecting, disconnected, pairing, failed, link lost, pairing repair) live in `:ui:strings`. A sensor whose pairing broke shows the repair words on Files too
(`SensorLink` on iOS). Android adds a Bluetooth settings button. iOS has no public link to its
Bluetooth settings, so its banner shows the words only.

## Uses → affects

| Edit… | Affects… |
| --- | --- |
| `feature/shell/.../AppKey.kt` | `AppNavConfig` saved state, Android and iOS entry providers, `AppNavConfigTest` |
| `DetailLevel` / `AppSettings` | every `detailed`/`advancedMode` collector; Debug visibility; Files table icon |
| `ui/designsystem/.../PeacockExpressions.kt`, mood copy in shared `strings.xml` | Live and archived air moods, empty and guide states on both apps, Android notification portraits; the metric registry still owns labels, units and scales |
| `ui/designsystem/.../BrandTokens.kt` | Every screen, `BrandTokensTest` (website values and contrast) |
| `DeviceCapabilities` (`:core:history`) | Today hero, Device sensor card, the `capabilities.sensorIdentity` guard in `DeviceConfigController` |
| `BandColumnChart.kt`, `DayRing.kt`, `CalendarHeatmap.kt` | History and Files › Chart by file (share `Columns` + `HistoryColumn`) |
| `feature/files/.../FileGrouping.kt` | Files list headers on both apps and per-row local time (pure: `zone`/`locale` parameters, `FileGroupingTest`); the firmware's `day=`/`data_HHMM` naming in `../opensensor-space-firmware/docs/shared/telemetry-pipeline.md` is what it parses |
| `DeviceRoute` confirmation dialogs | the **only** call path to `rebootAndReconnect()`. Keep it that way ([sync-engine.md](sync-engine.md#smart-sync-and-state-changing-requests)) |
