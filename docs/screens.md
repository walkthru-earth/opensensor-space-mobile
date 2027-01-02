# Screens, what the user sees, and which data path feeds it

**Scope:** navigation graph, every destination's behaviour, detail levels, the transport chip.
**Code:** `feature/shell` (`AppKey.kt`, `TabNavigator.kt`, `AppShell.kt`), `app/src/main/java/space/opensensor/ui/Navigation.kt` (Android entries), `ios/shared/src/iosMain/kotlin/space/opensensor/AppRoot.kt` (iOS entries), `feature/<screen>/` (shared screens, cards and controllers), `app/.../ui/<screen>/` (Android hosts, `*Route.kt` or `*Screen.kt` with a `*ViewModel.kt`), `core/settings` (`SettingsRepository`, which Android reads through `AppSettings`).
**Related:** [history-pipeline.md](history-pipeline.md) (what History/Today read), [transports.md](transports.md) (what the Device screen writes), [background-sync.md](background-sync.md) (Auto-sync card, background runs).

## Navigation (Navigation 3 keys)

```mermaid
flowchart LR
  subgraph Bar["One bottom bar (app root)"]
    Discover["DiscoverKey<br/>Discover (start with no sensor)"]
    Scan["ScanKey<br/>My devices"]
    Settings["SettingsKey<br/>Settings"]
  end
  Scan --> Today["TodayKey(address)"]
  Today <--> History["HistoryKey"]
  Today <--> Files["FilesKey"]
  Today <--> Device["DeviceKey"]
  Today -. Developer .-> Debug["DebugKey"]
  Files -. Detailed .-> Metrics["FileMetricsKey(thing, name)"]
  Discover -. Add your sensor .-> Scan
  Discover -. Your sensors .-> Today
  Scan -. tap on a new sensor, or Finish setup .-> Setup["SetupKey(resume, pick)<br/>Add sensor wizard"]
  Setup --> Today
```

**One bottom bar.** Both apps host the shared `AppShell`
(`:feature:shell`, [ADR 0001](adr/0001-shared-navigation.md)), one `Scaffold` whose bottom bar
(`BrandBottomBar`) holds Discover, My devices and Settings, around one `NavDisplay`. Android passes
its screens in from `MainNavigation`, iOS from `AppRoot`. No screen draws its own bottom bar.

**The first page.** A phone with a sensor opens on My devices, one without on Discover (owner decision 2027-01-02, in
place of the one of 2026-10-08, when Discover was always first). `rememberFirstTab` in `:feature:shell` reads the saved
sensors at the start. When they cannot be read, or not within 2 seconds, the app opens on Discover. The page is kept
while the app is in use, so a sensor added or forgotten moves nothing under the hand. Android can keep the pages for
days, so an app that comes back to the map asks once more, and opens My devices when there is a sensor now
(`homeAfterReturn`). Any other page stays as it was left. Nothing is asked of the person at launch. My
devices then searches only with what is allowed already, over Bluetooth, and on the iPhone over the local network only
after an earlier tap on Scan. The web app opens on Discover, or on the page its link names.

- Each tab has its own Navigation 3 back stack, decorated separately, so an open device keeps its
  ViewModels while another tab is shown. The rules live in `TabNavigator` (plain class in
  `commonMain`, covered by `TabNavigatorTest` on the host and the iOS simulator). Every key is an
  `AppKey` saved through `AppNavConfig`.
- Reselecting the active tab pops it to its root.
- Back (Android predictive back, the iOS start edge swipe) pops the active tab's stack. At the
  root of another tab it returns to the tab the app opened on. At the root of that one the Android app
  closes. On Discover the full property list of a cell returns to the cell first, and an open
  cell sheet returns to peek, through a `NavigationBackHandler`
  in the shared `DiscoverScreen` that wins over the shell's.
- A sensor opens on its Station page (`TodayScreen`), the hub of that sensor. The gear in its
  header opens **Sensor settings**, which these documents call Device settings. The number, or the History row under today so far,
  opens the History of today. The rows at the end open Files at every level and Debug at Developer. They have no heading, and while the sensor is away a line says that History and Files open without it. Each opens over the page that asks for it (`TabNavigator.open`), so Back always returns
  to the Station page, and the back arrow of the Station page returns to My devices. The bottom
  bar stays visible with My devices selected.
- A page opens another one only while it is itself on top. It still takes taps while the next page slides in, so
  a second tap, also on another row, opens nothing and connects nothing, and no page lies in the stack twice.
- The bottom bar is hidden only on Debug, Metrics and the Add sensor wizard, full-screen pages
  with their own back arrow.
- A tap on an own sensor in the sheet of Discover opens its page over the My devices root (`openSensor`), so
  there is one page of a sensor and Back goes to My devices, then to the map.
- There is one way to add a sensor. "Add your sensor" on the first card of Discover opens My devices, which searches at
  once when it may, and says to tap Scan when a search ended and nothing is near. Without the permission or with Bluetooth off it
  shows one sentence and one button (`NearbyGuide`). The help behind the "i" says three things, to switch the sensor on, where the
  code is and what to do without a screen, and one line leads to the whole privacy text, which stands in Settings only. A tap on a sensor
  that this phone does not have opens the wizard, which connects to exactly that sensor. Its first page shows the name, the connecting
  and the help for the code, and after a failure the reason and Try again. Closing it lands on My devices and ends a connection that
  still pairs, as the tapped sensor can be the wrong one. The wizard never searches
  and never opens by itself. A device screen that loses its session returns to My devices too. Settings is reached only from the bottom bar.
  After pairing the wizard waits for page 1. A sensor that says there that it is set up, with another phone or an
  older app for example, shows none of it, its Station page takes the place of the wizard. Any other first shows what it measures,
  the hero card of its Station page (`NowCard`), and says what is left before it also saves that. *Go on* walks its `SetupPlan`
  ([sync-engine.md](sync-engine.md#thing-setup)), and *Do it later* opens the Station page, which says *Not saving yet* with a
  button *Finish setup* that goes on at the first step not done.
  Only the place, Wi-Fi and what the board requires have a page (`SetupController.shows`), each with its place in the row, as in *1 of 2*.
  The name has its field on the last page, which saves it on the phone with *Open sensor*, the arrow or system back. When the sensor still asks for setup then, the page says *Not saving
  yet* and points to *Finish setup*. Site, Pairing,
  Paired phones and an optional step of the board, such as the altitude, are cards of Sensor settings only, and the board is told that
  they are done. `DeviceSection.of` gives each step a card there also when the template names it in `firmware.setup` alone.
  A required board step is a `GenericFieldsForm` of its declared keys titled with its template `label` in the app language, or
  "Sensor settings" without one, and its action keys always confirm first. A required step
  this app cannot draw says to update the app and offers Leave. Location has no Skip on a fixed
  Thing. Mobility has no page of its own when Location is planned, the Location page shows the
  Fixed or Moving choice, or at Simple on a board with no receiver the line *I carry this sensor with me*. Its area is picked on the full screen area map, the same one Device
  settings opens ([device-location.md](device-location.md)), and Moving needs no cell
  ([device-location.md](device-location.md#mobility-and-gnss)). Next waits until the sensor confirms
  a saved H3 cell or Moving. Only the area map's Save sends an area, so while the drafted area or
  country is not what the sensor stores (`DeviceLocationState.unsaved`), Next and Retry stay off and
  the page asks to save a location. One pure rule, `mayAdvance` in `SetupGate.kt`, decides this for
  Next and Retry before they send, and `mayMoveOn` asks it again once their bit is kept, without the
  form's own sending flag. It holds the page that draws the area map by its id, so a plan that drops
  the Location step while it shows does not open the way. Next, Retry and Skip stay off while a form
  sends. Next on a board step saves the changed values and moves on once the sensor confirms
  them. Next and Skip then set the step's bit in `thing.setup_ack` and move on only once the sensor
  reads it back. The Wi-Fi page looks for networks by itself, Next waits there until the sensor is on a network, and Skip
  reads *Go on without Wi-Fi* until then (`waitsForWifi`). When the sensor does not read a bit back, the page says the sensor did not confirm the
  step and Retry sends only the bit again. A setup left before the sensor has what it needs resumes at the
  first step not done. What is left after that, such as Wi-Fi, is in Device settings. When Android ended the app during a setup, the wizard takes up the
  sensor it had paired (`SetupStart`). When it had shown a step, it goes on at the first one not done, also when the sensor has what it needs
  by then, or on the last page when none is left. A name typed there and not saved is in the field again. Each opening of the wizard is a page of its own (`SetupKey.opening`), so one opened
  again while the last one fades out is not that closed one.
  After pairing, the close arrow and system back both ask
  "Leave setup?" first. It says to tap Finish setup on My devices while the sensor still asks for setup, and that the other
  steps are in Device settings once it does not. Old firmware fails on the first page with the update message.
- My devices has one row for each sensor. Those of this phone come first, then the ones nearby that are not added, then sensors that are
  only on the Wi-Fi. `StandingOrder` keeps each row where it first stood while the page is open, new ones join at the end. The row of a
  sensor of this phone has one line for its state (`StatusLine`), which says the running sync, the link, "near now" or when it was last
  seen, and keeps its height through all of these. Only a sentence that asks for something, such as a failure or a code to type, takes
  more lines. A new sensor below the screen is named in a button beside Scan, "1 new sensor", and a tap scrolls to it. A sensor that is not added says *new* when it asks for setup and *set up
  already* when its advert says that it does not, and nothing when its advert has no flags.
- A sensor that asks for setup opens nothing by itself (#272). Its row keeps a compact "Finish setup" chip (added), which resumes at the
  first step not done, or the tag *new* (not added). The shared `ThingSetupWatch` in `:core:sync` applies `ThingSetupPolicy` to
  the advert flags of the foreground Bluetooth scan (bit 6) and to the last page 1 the phone read from that sensor. Only the board says
  that it needs setup. Steps of its template that no phone marked as done never ask, as a sensor set up before with an older app or
  another phone has none. Leaving the foreground ends the session (Android `MainActivity.onStop`, iOS `sceneDidEnterBackground`). The
  watch only reads, so it sends nothing to the sensor.
- Each thing action has one home. Today holds Sync, its Stop, Reconnect in the
  header while the sensor is away, Forget in the header menu, and Debug at Developer. Files holds the archive list and Sync for all missing files. Device holds the sensor
  settings, Wi-Fi access, paired phones, Disconnect and **Sync by itself**, which code and docs call Auto-sync. Every thing page reads one
  `ThingStatus` (connection, reconnecting, sync running, held in background). Today alone also sets that the file list is read. A page held by a
  background worker or Collect all says so and waits, it never offers Reconnect.

Today, History, Files, Device and Debug are keyed by the device's **Bluetooth address**, on both pipes, and
Metrics by the thing and the file name. The address keys the enrolled Room row and controller, including reconnect after a worker closes its
session. Archive/history use thing epochs; a full
`info.dev` check guards continuity. Returning to Devices retains other controllers and their work.

Each Navigation 3 entry owns its ViewModel and saveable UI state. Popping a detail page or
replacing a sibling tab clears that screen's jobs; the process-owned controller and any
WorkManager collection continue. Room and repository flows update visible screens without
manual reload. A screen refreshes device state after reconnect, when its request key changes,
or when the user requests it. Compose recomposition only renders the latest state.

### When the saved sensors cannot open

`AppShell` takes the app's `DatabaseGate`. While the database cannot open, `DatabaseProblemScreen` covers the app
with one message for a full phone, a file from a newer app, a browser that keeps no data, a web app that did not load fully or anything else, what the person can do, and that
nothing was deleted. Try again opens it again, and so does one quiet try each time the app returns to the screen.
There is no button that resets or deletes. See the public map opens Discover and Settings opens Settings, both of
which work without the user's own sensors, so the network switch is always in reach. Settings leaves out only the
old format files and the removed files (`SettingsController.savedSensorsOpen`). Every other page shows the message
until the database opens (`DatabaseProblemTest`). A save that fails for space, or a busy
database, never shows this message ([data-model.md](data-model.md)). A choice in
Settings that cannot be saved shows its stored value again, with the one line `setting_not_saved`. On Android so
do Auto-sync and wake when nearby. iOS has no wake switch, and its Auto-sync is kept in UserDefaults, outside the
database, with no such line. The name in Add sensor shows the same line and stays on its page. A cache that
could not be cleared says so under its row, with the size that is there.

## Detail levels (`DetailLevel`, DataStore)

| Level | Shows | Notes |
| --- | --- | --- |
| **Simple** (default) | The reading now (hero card), today so far, sync state in words with one primary action, History and Files one tap away. Device settings as state in words and their actions | Designed first. No identifiers, hex, byte offsets, CRC, MTU, RSSI numbers, schema or firmware build strings, log tails or diagnostics |
| **Detailed** | + every metric with data in History and WHO step names, other particle sizes, particle counts, other measured columns, other sensors that measure the same quantity, board temperature and battery, storage counters, device card (firmware, protocol), **Finalize buffered rows**, the Files chart (Android) and **Metrics** inspector (rows, time span, columns), transfer rate, the sensor, pairing and paired phones cards | `AppSettings.detailed` |
| **Developer** | + identifiers and internals everywhere (thing, device and boot IDs, schema, dictionary, max_read, payload, endpoint, MAC, dBm, file names, partial counts, CF=1 raw values, the clock card, the Sync over Wi-Fi card with token replacement, codec, heap, uptime, footer, row groups, metadata) and the **Debug** destination | `AppSettings.advancedMode` |

Only presentation changes. Every level reads the same data, and nothing the Simple experience
needs may depend on Developer. A new field states its level in code (`level.detailed`,
`level.developer`). In ViewModel state, `advancedMode` always means Developer and `detailed`
means Detailed or Developer. Files reads `detailLevel` directly.

Both apps use the shared detail-level setting and the same thing pages, so technical values stay behind
Detailed and Developer on both.

### What each level shows

| Screen | Simple | Detailed adds | Developer adds |
| --- | --- | --- | --- |
| Devices (Scan) | One card for each own sensor, connected or not, with its bird, name, mood, the average of the last 15 minutes this phone has and its age, and one line that is always there for how it is, its link, near now or when it was last seen, with the Wi-Fi tag (`OwnSensorCard`), signal bars for a new sensor, peacock guide, or one small line below own cards while the app looks, when nothing is nearby (`NearbyGuide`, which tells a missing Bluetooth permission and a radio that is off apart, each with its button, from a search that found nothing, and is one quiet line when only sensors of this phone are near), connect and privacy notes behind the top bar info button | Signal bars, the paired tag and the line of its last day (mood, average, day, coverage, files, synced ago) on each own card | MAC address, RSSI dBm, thing prefix |
| Connection banner | Connected, Connecting, Setting up the link, pairing repair message | Failure reason | Service discovery, MTU, LAN authentication steps, reconnect reason and attempt count |
| Today | Hero by the family of the Thing (the peacock expression, number, mood pill, advice and snapshot note in its info sheet on air boards, the first primary reading, unit and scale step name on other things), today so far, temperature and humidity on ambient boards, Sync, the sensor's notice line. The sensor clock is set automatically and not shown | Readings since midnight, placed and unplaced counts, Finalize, PM10 and PM1, particles, every other measured column no card shows (CO2, PM4), board and battery with its state, storage (problem counters only when not zero) with Finalize, device card | Thing in the top bar, sample number, CF=1 raw, raw counts, mV and USB mV, codec, partials, uptime, heap, dropped, errors and missed always, anchor generation, last sample instant on the read only Clock card, metrics left out and checks not run, schema, IDs, dictionary, max_read, payload |
| Device | Device name and link in words and wake when nearby (Android), Sync by itself in one line, Wi-Fi state, scan and join. The pairing card only when it needs attention (default PIN, pending restart). Wi-Fi sync stays on and its token renews by itself | Firmware and protocol, sensor sticker card, pairing mode and Restart, paired phones and Clear, Bluetooth reachability line, network name, passphrase state, IP address, phone installation record (Android). Cloud upload host fields and uploaded count | Display flag, RSSI, MAC, access point security and channel. Cloud upload error detail, plain HTTP and CA. The Sync over Wi-Fi card with its switch, server line, mDNS host, port, clients, discovered address, discovery errors, token held, Get token and Replace token. The Wi-Fi token line on Auto-sync and the no-token tag on My devices. IDs, endpoint, settings read age |
| Files | Local time per file, friendly size, state, Sync, peacock when all files are here, file count | Refresh, Sync for one file, Chart by file (Android), Metrics inspector, transfer rate, current file progress | LIST failure reason, file names, UTC folder subtitles, partial and microSD counts, FILE frame mismatch, resumed offsets, recovered windows |
| Metrics (Detailed only) | n/a | Size, rows, columns, UTC first and last, valid particle rows, column min and max | Footer, codec, schema, writer, statistics, index source, decode time, uptime span, sequence, boot, row groups, column types and footer agreement, key value metadata |
| History | Chart, range, chips of the primary metrics, archive summary, mood in words, Current and Earlier thing chips when a sensor has more than one identity, in the History of the whole phone on iOS and in the browser the own name of each sensor, else its board, with Earlier on an identity a saved sensor had before and the start of the Thing ID where names are the same, with the selected chip in view | Chips of every metric with data, WHO wording and step names, flagged rows with their reasons, scale sources | Thing ID on chips, UTC span of the archive, Developer source card |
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
| Devices | How to connect, the pairing code, the privacy note. Sync all |
| Today | Right now (NowCast or live, its averaging line, mood cues), Sync, Clock at Developer (automatic UTC) |
| Device | Sync by itself and wake when nearby, Wi-Fi (passphrase storage), Sync over Wi-Fi at Developer (token, local network), pairing modes, paired phones, sensor sticker |
| Files | Chart by file legend (Android, from Detailed) |
| History | Valid readings, coverage, earlier things |
| Settings | What a detail level changes, Sync never rewrites files |

### Theme

`ThemeChoice` in `:core:settings`, one value for both apps, a missing or unknown name follows the
phone. The hosts pass it to `OpenSensorTheme`, which provides `LocalDarkTheme`. Screens, maps and
tints read that and never `isSystemInDarkTheme`. Outside Compose, Android tells the system
(`UiModeManager.setApplicationNightMode`), which keeps it for the app, so the splash screen, window
background, system bars and resources match from the next start. iOS sets the window's
`overrideUserInterfaceStyle` before it first shows, which covers the status bar, keyboard and system
sheets. The iOS launch screen follows the phone, and so may the first Android start after a restore,
before the app has told the system. Neither shows stored data. These need a phone check.

### Languages

English and Arabic. `Languages.shipped` in `:ui:strings` is the one list, and `TranslationsTest`
holds it to the `values-*` catalogues. **Language** in Settings shows **Automatic** (follows the
phone, the default) or the chosen language under its own name. Who keeps the choice depends on the
phone, and there is always one copy of it.

| Phone | Who keeps it | How it changes |
| --- | --- | --- |
| Android 13 and later | The system per-app language (`LocaleManager`) | The list in Settings or the system's App languages page (`res/xml/locales_config.xml`). Both read and write the same value, and the open screen changes at once. A list that puts a language the app lacks before one it has, such as French then English, recreates the activity |
| Android 12 | The `language` setting of the app | The list in Settings. The activity is recreated. An update to Android 13 hands the value to the system once |
| iOS | The per-app language of iOS | The row opens the app's page in the Settings app (`UIPrefersShowingLanguageSettings` shows Language there with one preferred language too, [WWDC24 session 10185](https://developer.apple.com/videos/play/wwdc2024/10185/)). iOS restarts the app, and the row says so |

In a browser the page follows the browser's own language, so `SettingsScreen` gets no `LanguageControl` and shows no Language row. [web.md](web.md) describes the web app.

The choice covers every shared screen, direction, dates, country names, Android notifications and
messages. It does not cover what the system draws. On both platforms permission prompts and other
system dialogs follow their own rule, on Android the phone's language (the Google code scanner and
the Companion Device dialog too), on iOS the per-app language. On Android 12 the launcher and
system settings follow the phone. A notification already posted keeps its words. Units on Automatic
follow the phone's region, never the app language. Lists and dialogs for a choice never ask for a
restart on Android. Arabic lays every screen out right to left. Rows, cards,
the bottom bar and sheets mirror because layouts use start and end. Back and paging arrows mirror
through `autoMirror`. Canvas charts keep time running left to right in both directions. Digits
are Latin (0 to 9) in every language on both phones, dates, times and notifications included. A number
goes into an Android string as `%1$s`, never `%1$d`, a date from an iOS formatter goes through
`latinDigits` in `:core:units`, and `LatinDigitsLintTest` fails on a new mix. A number field reads Latin,
Arabic-Indic and Persian digits, its change handler passes the text through `latinDigits`. The old files dates have
their own fields (`DateRangeEntry`), Material's read one set only. A passphrase, a name and a key stay as typed. A unit on the
screen goes through `drawnUnit` in `:ui:designsystem`, which keeps `°C` from drawing as `C°` in Arabic. A
number that can be below zero goes through `drawnNumbers`, or `-5` draws as `5-`. `BigValue` does it for
its value, `StatLine` draws what it is given. `drawnValue` keeps a point, an address, a UTC time or a name with a minus sign whole. A text that is a code as a whole, such as a file name, is set with `mono()`, which runs left to right. A screen reader, an export and a log get the plain text. Both points need a phone check. How to add a language is in
[cross-platform-guide.md](cross-platform-guide.md#languages-and-right-to-left). The Arabic copy is
machine drafted and waits for a native speaker's review.

### Arabic words

Simple Egyptian in the whole app, the privacy texts and every yes included, which only the owner changes. One word for each
thing. `ArabicWordsTest` in `:ui:strings` fails when a replaced word comes back in a catalogue, a permission reason of the iPhone
or the page before the web app. `ui/strings/owner-arabic.txt` lists the few texts that keep one.

| Thing | Arabic | Not |
| --- | --- | --- |
| Sensor | حساس، حساسات | مستشعر |
| Phone | الموبايل | هاتف |
| Sync, Sync by itself | مزامنة، المزامنة التلقائية | جمع، المزامنة الذكية |
| Upload, Cloud upload | رفع، الرفع السحابي | الرفع إلى السحابة |
| Public | عام، منشور لأي حد | |
| Place, area, location | مكان، منطقة، الموقع | |
| Trips | مشاوير | تنقلات |
| Pairing | إقران، مقترن | الاقتران |
| Code on the screen, PIN, password, token | كود، رمز PIN، كلمة المرور، رمز الوصول | باسورد |
| Scan a barcode | قراءة الباركود | مسح الرمز الشريطي |
| Delete, remove the sensor, forget storage | مسح، إزالة الحساس، نسيان التخزين | حذف |
| Memory card | الكارت | البطاقة |
| Firmware | برنامج الحساس | البرنامج الثابت |
| Average, highest, lowest | المتوسط، أعلى قراءة، أقل | أدنى |
| Health guideline | الحد الإرشادي | الإرشاد |
| On, off, stopped | شغّال، مقفول، واقف | مفعّل، متوقف |
| Turn on, turn off, close, stop | تشغيل، قفل، قفل، إيقاف | تفعيل، إغلاق |
| Try again | محاولة تانية, in a sentence ممكن المحاولة تاني | حاول مجددًا |
| Could not | the thing and ما, as in الإعدادات ما اتحفظتش | تعذّر |
| By way of | عن طريق | عبر |

- A button is a noun (حفظ، مسح، فتح الصفحة), so it speaks to nobody as a man or a woman. A sentence speaks about the thing, or says
  لازم or ممكن with a noun. Only a step that gets stiff that way takes a short order (اضغط، شغّل).
- What goes on right now is جاري and a noun. A count has all six forms, without حساسان or حساسًا.
- A label inside a sentence stands in « » and says the words of that label.
- Names of phone settings are written as the phone writes them, الأجهزة المجاورة and البلوتوث on Android. The iPhone writes
  Bluetooth, so a path through its settings does too.

## Permission timing

There is no permission wall. The app opens on My devices or on Discover without a question and asks only from
the tap that needs a permission. The shared `:ui:permissions` module holds the policy for both apps. `PermissionTriggers`
is the one table from user action to permission, `PermissionFlow` decides ask, explain or settings,
and `RuntimeAccess` runs it. `PermissionFlowTest` (commonTest, Android host and iOS simulator)
covers the table, both decision paths and the iOS status mapping. The Android launchers stay in
`app/.../ui/permissions/RuntimeAccess.kt`, the iOS ones in `ios/App` and the Near me actuals in `:ui:map`.

An in-app rationale appears only when Android reports one is due. Android offers the app's
system settings page after a denial with no rationale due, but only when a rationale was due
before that prompt or the permission was already asked in this session. Closing a first-ever
prompt with Back or a tap outside is quiet, since Android 11 and later do not count it. The page
opens through `rememberOpenAppSettings` of each phone (the app details intent on Android,
`UIApplication.openSettingsURLString` on iOS). iOS shows each prompt once and never
explains first. A fresh "no" is quiet. The next tap, or the Bluetooth and Local Network messages
on the iOS screen, offer Settings. Restricted access gets no link, since the user cannot change it.
iOS has no Local Network status API (TN3179), so it stays unknown until the browser reports
`PolicyDenied`. Store answers live in [store-compliance.md](store-compliance.md).

| Permission | Android trigger | iOS trigger | Without it |
| --- | --- | --- | --- |
| Bluetooth (`BLUETOOTH_SCAN` neverForLocation, `BLUETOOTH_CONNECT`; iOS Core Bluetooth) | Scan, Sync all, Reconnect, Reconnect over Bluetooth. Turning the adapter on uses the system dialog from the same tap. Opening a sensor never asks, it opens on its archive and connects only over a ready link (#147). Once held, Devices scans while visible | My devices Scan or Sync all tap, and Reconnect on a sensor page or in Device settings. With existing access it also scans on tab entry. First access creates `CBCentralManager` | Archive views (History, Files) still open. A sensor opens without a link until Reconnect |
| Local network (`ACCESS_LOCAL_NETWORK`, API 37+; iOS Local Network) | My devices Scan tap, and Allow local network or the Sync over Wi-Fi switch on the Developer card. Setup, the token and background runs never ask. Discovery runs only once held | My devices Scan or an automatic scan with existing Bluetooth access starts `NWBrowser`; Allow local network on the Developer Sync over Wi-Fi card also starts a browse | Bluetooth sync works. The token fetch still runs |
| Notifications (`POST_NOTIFICATIONS`, API 33+) | Sync, file sync, Sync all sensors, Sync by itself on, Set up wake when nearby. Asked once per screen | Auto-sync on, only while iOS has never asked | The sync runs, its notification is hidden |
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
  sides by `pageSides()`, 16 dp on an upright phone. On a tablet, in a wide browser and on a phone on its side it keeps
  the cards in the middle, at most 720 dp wide with that padding (`PageWidth`). Only Debug uses the whole width, for its raw lines. They space their cards by `CardGap` (12 dp). File names,
  endpoints and logs use the theme's `mono()` style. `ThemeLintTest` in `:ui:strings` fails on a
  raw card radius, `RoundedCornerShape`, `FontFamily`, `sp` size or `Color(0x` literal in a
  screen, and on a screen list without the two tokens, with a short allowlist for map swatches,
  map labels and a sensor declared colour. History follows the rule with no allowed entry, its
  chart is a `BrandCard`. The components live in `:ui:designsystem` for both apps. Every
  control uses a curved card, never a circle or full pill. `PillButton` (Signal blue with ink
  text and a trailing arrow, the one primary action) and `OutlinePillButton` use
  `FloatingControl.Shape`. Chips, `MoodPill`, small buttons and segmented rows (`SegmentedChoice`) use
  `FloatingControl.SmallShape`, tags and the transport chip use
  `FloatingControl.BadgeShape`. Selected chips, the active segment, the selected Wi-Fi network
  and the bottom bar indicator use `FloatingControl.chipColors`, `segmentedColors` and
  `FloatingControl.Selected`, Signal blue with ink text (6.5 to 1 contrast). The bottom bar is
  `BrandBottomBar`, one component for Android and iOS, its selected icon on a curved card, not a pill. Circles stay only for
  round things (status dots, the mascot, ring charts, radio buttons and switches).
  `SignalBars` completes the set.
  Icons are `AppIcons`, the Material vectors the apps use, vendored node for node so neither app
  ships `material-icons-extended`.
- **Floating controls.** Anything over the map or a list uses `FloatingSurface`,
  `FloatingIconButton` or `FloatingTextButton` (the Scan and Sync actions) and the
  `FloatingControl` shapes and tint (curved cards, Signal blue only for the selection or the one
  primary action, `primary = true`). Chips over a map take `FloatingControl.chipColors(overContent = true)`.
  A search over a map is `PlaceSearchField`, compact until tapped.
  The action of a page with a list stands in `FloatingActionSlot`, the `bottomBar` of its Scaffold.
  The rules are in `docs/cross-platform-guide.md`, "Floating controls".
- **Keyboard.** The Android window draws to its edges, so the system does not move a page for the
  keyboard. The Scaffold of a page with a text field takes `Modifier.imePadding()`, and the page then
  ends above the keyboard. Discover moves its own search instead.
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
  wing gesture extend above a smaller white backplate. The daily average and Sync cards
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
The system controls notification icon sizing. There is no air-quality alert.

## Route and screen split

A screen is a shared stateless `XScreen(state, onAction)` with its cards and its `XController` in
`feature/<screen>/`. On Android a stateful host in `app/.../ui/<screen>/` wraps it (ViewModel,
one-off events through `CollectEvents` while STARTED, launchers, permissions, confirmation
dialogs), and on iOS `AppRoot` does. Device, Today, Files, Discover and Setup have a `*Route.kt`.
The other Android hosts are `DebugScreen.kt`, `HistoryScreen.kt`, `SettingsScreen.kt` and
`ScanScreen.kt`. The Android host of the shared Auto-sync card, which adds
wake when nearby, is in `ui/device/cards/`. Previews in
`ui/device/ScreenPreviews.kt` render light and dark at Simple and Developer from fake state.
The board answers a join with the Wi-Fi state from before it, so `WifiFollower` of the shared `DeviceConfigController`
always reads again after one, and goes on reading on the Wi-Fi page of setup until the sensor is connected, except while
the sheet for the password is open. After a failed join the board tries again each 30 s by itself, and the page keeps
*Could not join* until the sensor is connected or the person tries again. The reads that
follow an upload live in its `DeviceUploadController`. Capability questions (sensor sticker,
LIVE, configurable) come from `DeviceCapabilities.from(info)` in
`:core:history` `commonMain`, never from schema strings in the UI. The 1 Hz clock is read only
by leaf texts (`TickingText`, `FreshnessLabel`), and the hero uses `rememberIsFresh`, which
flips once when a reading goes stale.

## Destinations

| Screen | Behaviour | Data path |
| --- | --- | --- |
| **Discover** | Public H3 map. Simple speaks in moods (mood legend, mood strip of areas, mood cell sheet). Detailed and Developer show the steps of the scale, WHO for PM2.5 and PM10. The scale is the published one, or the one the app ships when the Collection does not list the column. A property without a scale is drawn neutral at every level, with no mood ([Scales in the feed](devices-and-discovery.md#scales-in-the-feed)). PM2.5 is labelled PM2.5 raw, because the feed's pre-aggregated means carry no humidity to correct with. The one feed is OpenAQ, read only with Show public sensors on. The data credit at the bottom says "OpenAQ, data to 8 Oct", or "OpenAQ, data to 8 Oct, cached 2 h ago" when it shows the kept index offline. The sheet starts with "Your sensors", and a tap opens the sensor. It has no 1h window, and a failed read with nothing kept shows Retry. With the switch off the sheet says so and offers a button that turns it on. The info of the credit and the legend lists each source with its date. Own pins are local only, and each "Your sensors" row shows the newest local reading with Live while linked, else its age. Simple reads that value from the rows that passed the stored checks (#91). Detailed and Developer show it as measured, with one flag line and an info icon when its quarter had flagged rows. A cell sheet says "Includes your sensor" only for a feed that folds in shared sensors once that sensor has uploaded. A moving sensor's pin says how old its place is, as in "12 min ago" (#263, `device-location.md`). See `devices-and-discovery.md` | `DiscoverController` over `OpenAqAggregatesFeed`, following `showPublicSensors` from settings on both apps. `observeOwnStatus` over the history tiers, the links and `ArchiveIndex.observeUploadedThings` |
| **Devices** (Home) | Scans for service UUID `255f595e-0001-…`, lists each board by the name the person gave it, else by its advertised name (`OS-xxxx` today), remembers known devices. Each own sensor is one card, and it keeps its place while the page is open when the sensor connects, comes near or goes (`StandingOrder`). A link over Wi-Fi belongs to the card of the sensor it reaches (`ActiveLink.thing`), also while a new search on the iPhone has found no name yet. One line of the card says its link and the progress of a sync, and is always there, so a card keeps its height. A sensor whose connection failed has no link, so its card says that it could not connect, or why when its identity was refused. The number of a card is the newest 15 minutes in the **phone archive** (`LatestReadings`, as on the map), never a live value, always with its age. When that is older than 3 hours the bird sleeps, and the number, its word and its dot are in the quiet colour. Until the archive has answered the card keeps their room empty, so it does not grow then. From Detailed each own card also shows what the **phone archive** holds (files, last sync, last UTC day with valid readings of the thing's main metric as average + coverage by the average decimals rule ([history-pipeline.md](history-pipeline.md)) in the owner's units, from `LatestDays`, with a mood when that metric has a WHO scale and the step name of any other scale, PM2.5 corrected when that day has corrected buckets, else PM2.5 raw), no link needed. ≥ 2 known devices → **Sync all N devices** (one worker pass, LAN if discovered + token else bond, up to two concurrent devices, missing files only; each already-owned device is skipped). One shared screen for both apps (`:feature:devices`, `MyDevicesScreen` over `DevicesController`). Below the own sensors stand the new ones nearby and the ones on the Wi-Fi. Opening a sensor never asks for Bluetooth. It opens on the phone archive and connects only when Bluetooth is allowed and on, or over Wi-Fi when it has a link, and Reconnect in the thing header asks (#147). The Scan button floats at the end below the list, and the list stops above it, so no row is ever under it, at rest or scrolled, at any font size (#146). Existing access allows discovery while My devices is visible; Scan starts both searches and asks for missing Bluetooth and Local Network access from that tap. Either radio can still show results when the other is unavailable. A Wi-Fi result without a saved token first needs Bluetooth enrollment. Android collects in its worker. iOS collects one sensor at a time while the app is open. iOS cards show the same number and day line from its archive tiers. The link line on iOS shows connecting, connected and reconnecting (a dropped link under a run, or a paused Wi-Fi run). A lost bond shows as a failed connection on the card, and a pairing the owner cancelled shows no message there. iOS also shows the Auto-sync mark. iOS has no pairing phase. | Ports `KnownDeviceStore`, `DeviceRadio`, `CollectAllPort`. Android `ScanViewModel` over `BleScanner`, `KnownDeviceDao`, `metric_bucket` DAY tier, `AutoSyncScheduler.collectAll`. iOS `DevicesBridge` over `CompanionState`, saved known records, `LanCredentials.list`, the Room index and `LatestDays.observe` over the archive tiers |
| **Today** | The Station page of one sensor, live values, today so far and sync. See [Today page](#today-page) | Port `TodaySource`. Android `TodayViewModel` over `DeviceFacade`, `live`/`status` pushes, `DeviceCapabilities.reading(live)` + `NowReading.of(reading, nowCast, liveFlags)`, `HistoryRepository` for Today so far and the NowCast. iOS `CompanionTodaySource` over `CompanionState`, `IosArchive` and `BluetoothCompanion.command` |
| **History** | Day, Week, Month or Year of one logger from the phone archive. See [History page](#history-page) | `HistoryController` → `HistoryWindow` → `HistorySeriesReader.observe` → rows (Day) or tiers (Week/Month/Year); `Columns.rebinHours/rebinLocalDays/rebinLocalWeeks`. See [history-pipeline.md](history-pipeline.md#shared-screen-featurehistory-18) |
| **Files › Chart by file** | Android only, from Detailed. See [Files page](#files-page) | `HistoryRepository.fileSummaries` → `FileSummary`, chips from `fileChartMetrics` |
| **Files** | The files of a sensor or of the phone archive, by local day. See [Files page](#files-page) | `FilesController` (`:feature:files`), `SyncPlanner`, repository `sync` state |
| **Export** (from Files) | **Save or share** on Files. See [Export](#export) | `FilesController` over `ArchiveExport` (`:core:archive`), `ExportPresenter` per platform |
| **Device** | Auto-sync, the cards the board template declares and Cloud upload. See [Device settings page](#device-settings-page) and [Cloud upload card](#cloud-upload-card) | `DeviceSession.getConfig/setConfig/wifiScan/reboot/getToken` via repository |
| **Settings** (tab) | Display (language, theme, units, detail level), Data (the public network switch, storage), Permissions, and About and help. See [Settings page](#settings-page) | `SettingsController` over `SettingsRepository` (`:core:settings`), `SettingsCopy` for the lines a browser words its own way and `StorageControls` (Android `AppStorageControls`, iOS `IosArchive.storageControls`), old format cleanup in `LegacyFileCleanup` (`:core:history`), removed files in `PrunedFiles` (`:core:archive`) |
| **Metrics** (Detailed) | Shared on both apps (`:feature:files`). One archived file through the app's own reader: rows, row groups, schema/writer version, codec, footer size, UTC/uptime span, sequence range, valid rows of the headline metric, per-row-group spans from footer statistics, every column decoded (nulls/min/max/first/last/"footer agrees", only the first and last value formatted), key/value metadata. A geometry cell shows a point as `lon` and `lat` to five decimals, the H3 cell centre the file holds, and any other shape by its type. A status column with `classification:bitfields` in the file's board template shows in place of min and max what it had set in any row, in the template's words, and a set bit the template does not declare as its number (#350). A field longer than one bit shows its value, also a 0 the template names, and one that held only its `nodata` value shows as missing. After six lines it says how many more there are. A floating point value is read as bits only when it is a whole number. The template has these words in one language, so Arabic shows them as written. At Developer level a Rows card pages through the rows by row index, 20 at a time, decoding only the row groups that hold the page and formatting only its rows (#98), with the short template names in a status cell. A page that cannot be read shows "Rows could not be read" with a retry button instead of a spinner. The archive copy is never touched. | `FileInspector` over `ParquetFile` (`:core:parquet`) |
| **Debug** (Developer) | Active transport + endpoint + `payload_max`; Smart Sync decision trace and archive time accounting (real / same-boot estimate / unplaceable); live `status` JSON; last 200 raw frames (dir, type, len, first 16 bytes; `TOKEN` and `SET_CONFIG` redacted); **Device log** (`LOG_TAIL`, up to 65535 bytes, `DeviceSession.LOG_RING_BYTES`); **Raw command** (hex → decoded frames; refuses `REBOOT` and `SET_CONFIG`, which need the Device screen's confirmation). | `FrameRecorder`, `DeviceSession.rawCommand`, `DeviceFacade` diagnostics |

Today, History, Files, Export, Device and Settings have their own sections below.

### Today page

The Station page of one sensor, shared by both apps.

**What it reads**

- LIVE is read through the thing of the board's dictionary, its verified template (bundled, served or
  fetched) and the profile derived from it. A column the template does not declare has no card.
- A null key, or a declared key missing from a sample, shows "n/a". An overflow sample clears every
  value and the hero waits for the next one.
- The particle cards also need the sample to carry the status column that gates PM2.5, or PM2.5 itself,
  even as null, on a board whose template names no status. A status that is not valid hides every PM
  value of its sensor. Without a status each value stands on its own.
- A sensor that is away shows the last reading this phone has, and not a card that waits (`KeptReadingCard`). See the hero below.
- Before INFO arrives over an open link the live card waits quietly. INFO with a dictionary that no verified template
  matches shows "This app version cannot read live values from this sensor yet". Sync still works.
- The capabilities of the Thing pick the `FamilyPresenter`, which draws the hero and names the family's
  cards (`HeroRegistry`). The air one is for a Thing whose LIVE shows PM2.5. Any other Thing gets
  `GenericPresenter` ([Adding a device family](devices-and-discovery.md#adding-a-device-family)).
- CoreS3 shows board temperature (`imu_t`, never shown as air temperature), Waveshare ambient
  temperature (`t`) and humidity.

**Cards, in order (`todayCards`)**

1. Hero.
2. Today so far.
3. Temperature and humidity, on boards that measure ambient air.
4. Sync.
5. Clock, read only, at Developer only. No other level shows a clock state.
6. From Detailed, PM10 and PM1, particle counts, other measured columns, **Other sensors**, board,
   storage and device. **Finalize buffered rows** is a button in the storage card, needs a link and asks
   first. The columns card shows only when a measured column is on no other card, and on an air thing
   only once a LIVE sample is there. The device card needs INFO. At Developer it names the metrics a
   family could not give this board and the row checks that did not run (`Metrics.leftOut`).
7. **The rows at the end**, with Files at every level and Debug at Developer. History stands in the card of today so far.

**Hero (`MetricHeroCard`, `NowReading`)**

- Without a live sample the hero is the newest 15 minutes of the archive on this phone, the same reading as the own pin of
  Discover (`LatestReadings`), with its age. It is told as the past: the peacock sleeps, and there is no advice, only the name of the
  mood. With nothing linked or trying to link it says "Not connected" and how new readings come, in place of the banner. After a link that failed the banner gives the reason and the card adds nothing. A reading with a time more than 15 minutes ahead of the phone has no age, as a clock was wrong. A phone that has none says so. After a link
  closed, the newer of the last live sample and the archive shows (`TodayUiState.showsKept`). Today so far reads the
  archive of the saved Thing then too (`KeptThing`), and the board and storage cards leave until the sensor was read once.
- Only a fresh reading has a line of advice. An old one keeps its number, its age and the name of its mood.
- On an air board it shows the EPA NowCast of the last 12 whole UTC hours of the phone archive
  (`pm25NowCast`, corrected PM2.5 first, then raw) once two of the three latest hours are there. Until
  then it shows the live value, corrected from the live CF=1 value and RH when RH is valid, else the raw
  atmospheric one. The label says "PM2.5 corrected" or "PM2.5 raw".
- One averaging line shows at every level. It says "NowCast of the last 12 hours" from Detailed, "Based
  on the last 12 hours" at Simple, and "Live reading" before a NowCast.
- The portrait, mood, comparison and advice show at every level. Detailed adds the live value under a
  NowCast and the raw value under a corrected live one. Developer adds the sample number.
- When the `LiveQc` checks flag the live value, Detailed and Developer show "Flagged as suspect" with
  its reasons and keep the mood. Simple shows no mood while the hero is that live value, only "This
  reading looks off, so it is not rated." The value itself is never changed.
- A reading older than 30 seconds turns grey and says it is the last reading. The sensor state (warming
  up, stale, error) is in words.
- The portrait sits above the number at a font scale of 1.3 or more, or under 300 dp wide (`heroStacked`).
  The quieter text keeps 4.5 to 1 contrast (`heroQuiet`).
- A thing that is not air gets `GenericMetricHero`, so a soil board shows soil.

**Several sensors for one quantity**

- The headline is the sensor of the declared primary, else the first in template order, named in its label.
- While the headline sensor is absent and another particle sensor is there (`LiveReading.airNow`), the
  hero and the measurement cards show that one under its own name. The NowCast of the absent sensor is
  not used, and nothing is stored or merged under the plain columns.
- When no particle sensor is there, the particle cards go and the temperature card takes the place of
  the hero.
- **Other sensors** (`OtherSensorsCard`) lists each other sensor with its own state and values. An absent
  one says "Not detected" with no values. One that is warming up, stale or failing shows n/a.
  While another sensor stands in for the headline, the card also lists the columns of that sensor that no
  other card shows, such as CO2.

**Other cards**

- **Today so far** is the weighted average of the local day with its coverage, from the hourly tier. It
  takes corrected PM2.5, then raw, then the raw PM2.5 of another sensor. A thing that is not air averages
  its first primary column. The card names the metric it averages. Without a set clock it says that no timed readings are there yet and that the
  phone sets the clock. The average is the largest text. Below it, small, stands how much of the day so far has readings. Detailed adds the readings since midnight.
  A tap on the hero or on this card opens the History of today, and its **History** row does the same for a screen reader and a keyboard.
- **Smart Sync** checks clock quality, synchronizes UTC by itself, downloads and verifies missing files.
  Its card is called **Sync**, and one line says how the files stand (`syncMood`): "12 new files" or "All files are on this phone" when the last file list says so (`ManifestState.newFiles`),
  else when the last file came. "All files are on this phone" shows for 15 minutes after a whole list with nothing left, or after a run over
  the whole sensor that left no file out (`allFilesHere`). Later the line says when the last file came, as the sensor goes on writing.
  iOS reads no list for Today, so there only such a run says it. Files that a person added by hand do not count as a sync.
  When the sensor is away it says when the last file came and that new ones come when it is connected. The
  button shows only when it can start something, quiet while nothing is known to be missing.
  When readings cannot be placed in time, Simple says "Some readings have no time yet" and Detailed gives
  their count. When all have a place, Detailed gives the count of those placed by an estimate, if any.
  The bar uses the byte total of the run, over Bluetooth and Wi-Fi on both phones, and moves without one
  only until the total is known. Stop shows for a run started here, not for one held in the background.
  Android reads the file list after each connect, and the list holds the link. Until it ends or fails the card says
  "Reading the file list…" with a moving bar, and Sync and Finalize are off. A running sync shows the same
  words and bar until its total is known, with Stop, and then its count. This is one rule in common code
  (`readsFileList`), which the sync card of Files and the card of a connected sensor on My devices use too. A list with
  no files ends as caught up. iOS reads no list for Today. A sync tapped there while Files reads its list starts
  at once and waits for it, at most 20 seconds
  (`IosLinkProvider`). Then that try ends as a timeout.
- The board card shows the battery percent, at most 100 % because a Waveshare gauge can report more, and
  its state from the template classes (Waveshare `bstate`, CoreS3 `chg`) in words. History and the Files
  chart keep the stored percent. Millivolts are Developer only there. A battery voltage the template calls
  measured is in the columns card from Detailed until the board card shows it at Developer. An auxiliary
  one on a board without a state of charge is in the columns card at Developer.
- The storage card shows `status.open` when the board sends it, and row groups at Developer. Dropped, error
  and missed counts show from Detailed when above zero, and always at Developer.

**Notice line**

At every level while the link is ready, a line under the connection banner shows the raised STATUS `nt`
bit of highest priority (`StatusNotices.top`, bit 5, 0, 1, 3, 2, 4, 6), the same one the board screen
shows. Faults are a warning strip. `flash_fallback` and `upload_stopped` are a quiet note, since rows are
still saved, and `upload_stopped` has a **Cloud upload** button that opens the page this upload belongs to, *Share with
everybody* or the own storage (`DeviceKey.atUpload`, `OpenAtUpload`), unless the person scrolls first. `setup_needed` reads
*Not saving yet* and has a **Finish setup** button that opens the wizard over the page (`TabNavigator.finishSetup`).
Firmware without `nt` shows none.

**GPS line**

At every level while the link is ready, a line above the cards says whether the GPS of a board with a receiver has a
position and how old it is, never where ([device-location.md](device-location.md#the-gps-line)). A moving sensor that found
none for 15 minutes also gets the hint about the antenna and the sky.

**Header and link**

- The back arrow returns to My devices and keeps the connection. **Disconnect** is in the header of
  Device settings and closes only this sensor.
- **Forget** is in the header menu, needs no link and asks first. The question says that only this phone forgets the sensor, and that an upload that is on goes on. Android keeps the system bond. iOS
  removes the app record and the Keychain Wi-Fi access and says the bond is removed in iOS Settings. Both
  keep the files on the phone.
- iOS reads INFO, STATUS and LIVE over an authenticated LAN session when there is one, prefers it for Sync,
  UTC and Finalize, and uses Bluetooth otherwise. Reading or replacing the Wi-Fi token needs Bluetooth.
- On iOS the freshness labels and sync times are the instants the messages and the run arrived, kept by
  `CompanionState`, so looking again never moves them.
- A sensor page left open reconnects when the app is back on screen, unless Collect all holds the link.
  Disconnect or leaving the page ends that.

### History page

Day, Week, Month or Year of one logger from the phone archive, in whole local days (1, 7, 30 or 365). It
needs no link.

- **Day** is a ring plus one column per hour, 23 or 25 when the clock changes. Each ring hour grows outward
  by its step inside a 3 to 1 border, so the step never rests on colour alone. A screen reader steps
  through the hours after the summary. At a font scale of 1.3 or more the value moves below the ring.
- **Week** has hourly columns.
- **Month and Year** add a calendar of local days over daily or weekly columns. A day fills from the bottom
  by its step inside a 3 to 1 border. A tap opens that day. Month rows are 48 dp tall. The Year strip is
  smaller. A month label that would overlap the one before is left out.
- Columns are rolled up by each metric's template aggregate, a mean unless the template says sum, mode,
  minimum, maximum or point. They take their own step colour, neutral ink without a scale, fade with low
  coverage, and are hollow and dashed on estimated time.
- With a scale the y axis starts at zero and ends at the 95th percentile with a floor, snapped up to an
  edge of that scale. Taller spikes are capped and labelled. Without a scale it follows the range of the
  values, keeps a zero baseline and shows negative ones.
- PM2.5 and PM10 have a dashed WHO 24 h guideline line (15 and 45), which Simple labels without the word
  WHO. A metric on another published scale takes steps, colours, names, line and period from that scale.
- The readout names the mood at every level. It names a WHO step only from Detailed. A step of another
  scale is named at every level. Values show the decimals of the column, at least one for an average.
- A tap or a sideways drag reads a column, and a vertical swipe scrolls the page.
- Paging back stops at the first archived day, and **Today** returns to the current span. An open span
  follows the clock across local midnight.
- Metric chips come from the board template and show only metrics with valid archived buckets. The page
  opens on the primary metric, corrected PM2.5 when the thing has it, else on the first one with a health
  scale, else on the first.
- Simple offers the primary metrics, corrected PM2.5 in place of raw. Without a primary metric it offers
  the measured ones and hides the auxiliary ones, unless only those exist. Detailed and Developer offer
  every metric with data, the auxiliary ones last.
- Rows the stored checks flagged stay in the chart from Detailed, with one line and an info icon. Simple
  leaves them out of the values, the step and the coverage, and shows no flag. A day read from its raw
  files, today for example, carries no flags.
- A metric is named and judged by the board's own template. Without a scale there, or in another unit than
  the tiers hold, it shows no health colour or word ([metric registry](history-pipeline.md#metric-registry)).
- A day whose recording is missing on the phone keeps its averages. It waits until the recording is back or
  the sensor no longer lists it ([When a day is rebuilt](history-pipeline.md#when-a-day-is-rebuilt)).
- The page says it is loading until the metric it opens on is there.
- A day says how much of it has readings once, below its ring. Week, Month and Year say it in the head of the chart and in the figures below.
- The **highest reading** of the span says when it was. A tap on a day or week selects its column, and on a month or year
  it opens its day.
- A day without readings has a button with the day of the latest ones, which opens it.
- Back, and the back arrow, return from a day to the month or year it was opened from (`HistoryController.back`). A range that the person picks is a new start.
- A chip for each sensor with readings on this phone shows when there is more than one (`withOtherSensors`). On the page of a
  sensor its own come first, and another sensor is shown only after a tap on its chip. A long name takes at most 80 % of the row,
  so the next chip stays in sight. With one sensor the header names it. A tap on a chip keeps the span on the screen, so the same
  day of two sensors can be compared. Only the sensor the page opens on brings its latest day.
- Earlier authenticated things of the sensor can be chosen when there is more than one.
- Day and Week add a **Track** card when the rows reported a fix or name more than one cell. It is a still
  map of the thing's own H3 cells by location source and a strip of the span with the stretches without a
  fix outlined ([device-location.md](device-location.md#mobility-and-gnss)).
- On iOS the History button on My devices opens the whole phone archive. The Station page opens the
  history of that sensor, with the chips of the others.

### Files page

- The list is grouped by local calendar day. The `day=` folder and the `HHMM` of a name are UTC, so
  `FileGrouping` converts the start of each file. A second file of the slot shows its number, "13:00, file
  2". After the days comes **Time not known**, the files of rows sampled before the clock was set (the
  `unsynced` folder), then benchmarks and older names. Developer adds the file names and the UTC folder.
- The header names the sensor. The archive of the whole phone names the sensor on each day instead, when it holds
  files of more than one (`sensorLabels`, the same words as the chips of History).
- With a sensor both phones show its listing, the sync controls and the link banner. Without one the page
  shows the phone archive, or a short guide when that is empty. The Files row of Today opens the files
  of that sensor. On iOS the Files button on My devices lists the whole phone archive.
- A file is not synced, partial, syncing, synced (verified), removed from phone, mismatch or an invalid name.
  A `data_` file without a slot name is not shown and not synced.
- **Sync** shows on a ready link while files are missing, at Simple always when nothing runs, as there is no Refresh, and downloads them with progress per file and
  overall. The progress card goes after a run without failures, as the page then says that all files are on this phone. **Stop** takes its place during a run. Until the total is known the card shows no count.
- A file the user removed in Settings is not downloaded again and counts as done.
- A new `LIST` runs by hand from Detailed, after connecting and after a sync, on Android only when a listed file is still missing
  ([sync-engine.md](sync-engine.md#ui-progress-and-terminal-state)). The last listing stays on screen meanwhile
  and after a failure. The red card with **Try again** shows only when there is no listing yet. The words
  are plain, and the technical reason shows at Developer only.
- Rows have no tap of their own. Each action is a 48 dp button that names the file. **Share** shows when the
  file is synced, and **Metrics** too from Detailed. **Sync** shows from Detailed for a file that is not synced,
  partial or a mismatch, while the link is ready and no sync runs.
- Share and Metrics resolve the exact file by thing and name. A file without a known owner is refused, never
  taken from another sensor.
- Byte counts read KB, MB and GB in steps of 1024 (`byteSize` in `:core:units`), rounded before the unit is
  chosen.
- Sync by itself is only in Device settings, and so is Disconnect.

**Chart by file** is on Android only and from Detailed only. It is off until its switch is turned on. It has one
column per synced file in file order, not time, so a file of three rows is as visible as a full one. Files
without a UTC time say so, and label jumps show where the logger was off. It opens on the latest page of 96 files
and on PM2.5 corrected, or on raw with no corrected chip when no read file has a humidity reading. A tap shows the
name, rows, valid rows, span, mean, minimum and maximum. An older file whose column meant another quantity shows no reading (`FileSummary.agg`).

### Export

**Save or share** is above the list at every level while the phone has files. It asks where the zip of the raw archive goes, and
that zip is the one that the web app opens. From Detailed a row can share its one file, and the menu can share all files
loose or a zip of the derived daily files. At Simple there is no menu and no share icon on a row. Exports only read the archive.

- **What goes in.** Exactly the verified records the page lists, the connected thing's alone when it is known
  and every thing's on the phone archive page. A final without an index record is never exported.
- **Question first.** Sharing or saving asks first unless every file says the sensor was fixed, because the
  files of a moving sensor hold a dated track of areas. The question stays open through a rotation.
- **Daily files.** Each phone first brings them up to date (`HistoryDeriver.ensureDailyFiles`, on iOS through
  `IosArchive.dailyFiles`). It builds a day whose sources changed or that was evicted, and drops a day with no
  source left. A day that waits for a missing recording stays as it is. A day an older app built stays out until it is built again (`DerivedStore.shareable`). The zip
  holds `derived/v1/<thing>/` for those same things, under the same names on both phones, and a manifest
  only beside its own Parquet file. It can be shared, not saved.
- **Missing files.** A listed file that is gone by the time the zip is written is left out, and the snackbar
  says how many were. The zip fails when no Parquet file is left. Any other read error fails the export.
- **Android** shares through the chooser and saves through `CreateDocument`. The save streams straight into the
  target (`ExportPresenter.saveStreaming`), so it needs no cache copy, and a failed write deletes the half
  document.
- **iOS** shares through `UIActivityViewController` and saves through `UIDocumentPickerViewController`, which
  takes a finished file, so its save is staged.
- **Browser.** `rememberExportPresenter` gives null there, so the menu and the rows offer no export.
- **Staging.** Every share and the iOS save copy into a run directory of their own (Android `cacheDir/export`,
  iOS `tmp/opensensor-export`). A run that is staging or shown holds a lease in `ExportRuns` and is never
  swept, so a later export never removes a file an earlier one still offers. iOS removes a run once the sheet
  closes. An Android share has no close signal, so its run goes one hour after the chooser opened, at the next
  export or the next start. A staged zip that would not fit in the free space says so before anything is
  written. iOS refuses it only when both its space for important usage, since the person asked for the
  zip, and the plain free space are too small (`IosVolumeSpace`). When iOS gives no figure the write itself finds a full phone. Loose copies and the streamed save have no such check.

### Give away page

`GiveAwayPage` and `GiveAwayController` in `:feature:device`. The page covers Device settings while it is open, on both
phones. It has no route of its own, so one controller reads the sensor and not two.

- **Hard to start by mistake.** The card opens the page, the button at its end opens one question with the name of the
  sensor, and only the yes sends something. It works only over Bluetooth, so with a sensor that is paired with this phone,
  and while no sync or other request runs.
- **The order** is upload with its storage and keys (`up.forget`), the name and the other site fields, the place with Fixed
  and the setup steps, Wi-Fi off with its name and passphrase, and the paired phones last, as this phone needs its own
  pairing for the rest. Before the phones go all the others are read once more. Each part is written, then read back.
- **What it says.** A part is *Cleared* only when the sensor took the request and then read back empty. A page that the
  firmware does not show is *The sensor does not say*, which is no proof that it holds nothing. A page that the sensor
  showed before and now refuses, as a board does while it starts, stops the page and is not taken for empty.
- **After a lost link** it reads the sensor again and goes on with what is left, and until then it lists what is still on
  the sensor. The yes is for one Thing ID, is held in memory, and ends when the page closes, after 10 minutes with no progress, and
  when the phones are asked for. Another sensor is never cleared with it.
- **Leaving the page ends the run.** A request on its way gets its answer. One that waits for a free link or for its next
  try is not sent, and nothing starts later by itself.
- **The phones** go with a new token for Sync over Wi-Fi. The app reads the count of paired phones, and with no answer it
  says that the sensor was asked and did not confirm it. No read shows the new token, so the page does not speak of it.
- **What stays** is on the page too. That is the public data, the files on the card, the recordings on this phone, the other settings, a
  fixed PIN and the ID. The files on the card can go up and become public when the next owner turns upload on, and the page says so. Only the factory reset over USB gives a new ID. *Write the mail* opens a draft to `PLACE_EMAIL` with
  the Thing ID in it, which the person sends.
- At the end *Take it off this phone* does what Forget does. Forget alone is for this phone only.

### Device settings page

After the name, the Android page has a device card from Detailed on, which at Simple would only repeat the top bar, and the
Auto-sync card, and the iOS page the Auto-sync switch
of a known sensor. Both then draw the same cards from `:feature:device`.

**The name card (`SensorNameCard`)** comes first on both phones, at every level and without a link. It changes the
name that the wizard asks for, which lives in the settings of the phone (`SettingsRepository.nicknames`). **Save name**
shows only after a change, and an empty field brings back the name of the sensor. Leaving the page saves a name that was typed
too (`SensorNameController.leave`), but not after *Give away* took the sensor off the phone.

- My devices, the Station page, Device settings, History, Files and Discover show that name. My devices and the
  Station page add the name of the sensor (`OS-xxxx`) in small type, so the label on the box can still be found.
- It is only shown. A row still connects with the name of the sensor, because that name is saved with the
  sensor. No frame, upload, export or log has the given name, and notifications use the name of the sensor.

**Which cards show (`DeviceSection.of`)**

- The board template's `firmware.settings` names the cards and their order. A template without it adds none.
- `location`, `mobility` and `site` share one card. `name` names no card of its own, see the name card below.
- `wifi` shows at every level. `pairing` shows from Detailed, and at Simple while the sensor uses the default
  PIN in fixed mode or waits for a restart. `bonds` (paired phones) is from Detailed. `lan` (Sync over Wi-Fi)
  is Developer only.
- `sensor` adds the sticker card from Detailed, on a board with sensor identity.
- Any other section is a `GenericFieldsForm` of its page 7 keys with *Save on device*, titled with its
  template `label` in the app language, or **More settings**. A section with no key the app may show is
  left out.
- Cloud upload comes last, at every level, when the board answers page 8 or that read failed. With a stored
  target the Location and site card shows even when no template declares it, unless the firmware has no site keys.
- **Give this sensor away** is the last card, at every level. It only opens [its page](#give-away-page).
- A sensor on protocol 1 gets one note and none of these cards.

**Rules for every card**

- Every write is a validated `SET_CONFIG`. A refused key names the card it is set from
  (`ConfigFields.groupOf`).
- A value that cannot be saved says why under its field and is read out (`FormChecks`, `SiteRules`).
- Restart, replacing the token, clearing paired phones, pairing mode `none`, a template action, turning upload
  on, forgetting the storage, clearing the sensor for its next owner, and choosing Moving while upload is on or its state is unclear each ask first. When the target cannot be read Moving is not sent.
- Disruptive buttons are off while a sync or another request runs (`canDisrupt`). A run in the background marks
  the controls busy, and interactive requests wait for it.
- While the sensor is away the first card says what a connection is needed for, with **Reconnect**
  (`ConnectFirstCard`). While it connects, or when that failed or other work holds it, the strip with the state of the link
  stands on top on both phones (`saysMoreThanAway`), and **Disconnect** is in the header whenever Reconnect is not offered.
  The name card and Sync by itself work without one. It and Reconnect over Bluetooth ask for
  Bluetooth from the tap. Reconnect over Bluetooth leaves an open Wi-Fi link, stays on Bluetooth and says it
  when Bluetooth cannot be reached (`docs/transports.md`). A storage form that is open
  keeps the provider and the typed values, such as the bucket and the address, when the link to the same sensor changes
  (`DeviceUploadController.reset`). The keys are never kept and are typed again. After a Save that had left for the board
  the form stays closed, also when that Save had ended as not confirmed.

**Cards**

- **Sync by itself** (Auto-sync in code and in the other docs) is a switch per sensor. On Android it also has the line about waking when nearby at every level,
  with *Set up wake when nearby* (one system dialog, a Bluetooth session is dropped for it and restored) and
  *Turn off*. The Bluetooth line is from Detailed and the Wi-Fi token line at Developer.
- **Location and site** has Fixed or Moving where the firmware reports it, at Simple only on a board that has a receiver or is set to Moving and else the line *I carry this sensor with me*, the area, and the country, filled
  offline when empty and editable from Detailed. On firmware with site keys it adds the owner name,
  organisation, link, description and deployment ID with **Save site**, under **About this place**. These optional fields
  are folded while all are empty. They stand open as soon as one holds something, a storage is set up or on its way, or the
  owner is sent to one of them (`siteStaysOpen`), so what becomes public is in sight before a yes to upload. Without them it is **Location**
  ([device-location.md](device-location.md)).
- **Wi-Fi** has the radio switch, the state in words and *Find networks*. A tap on a network opens a sheet above
  the keyboard with the hidden passphrase and *Save and connect* (`WifiJoinSheet`). *Another network* at the end of
  the list asks for the name too, for a network that hides its name. Detailed adds the network name, the IP address and whether a passphrase is stored. Developer adds
  RSSI, MAC, and the security and channel of each network. While the sensor joins, the page reads the state
  every 3 seconds for up to a minute, so there is no Check again button.
- **Bluetooth pairing** has Random code, Fixed PIN and No code, with their descriptions in the info sheet. The
  PIN is typed masked with *Show PIN* and is dropped when Fixed PIN or the page is left. **Restart device** is
  here. Developer adds the display flag.
- **Paired phones** has *Clear paired phones*.
- **Sync over Wi-Fi** has the server switch and address lines, whether a token is held, *Get Wi-Fi token*
  (Bluetooth only), *Replace token* and *Allow local network* (Android API 37 and later, and iOS). The phone
  fetches a token by itself at every level when it holds none, and below Developer it switches the server
  back on, once per Bluetooth connection ([transports.md](transports.md#automatic-wi-fi-sync-and-token)).
- **Sensor sticker** saves the sticker of a Plantower PMS5003T, the only model that can be chosen, by typing or
  scanning, and shows the batch. The board accepts it before the phone records it. Android scans with Google
  Code Scanner, which may download a Google Play services module first, and keeps an installation history.
  iOS scans with VisionKit where the phone supports it (A12 and later), asks for the camera on that tap, and
  keeps no history.

**Typed secrets.** While the PIN or the Wi-Fi passphrase field is on screen it is kept out of captures. Android
uses `FLAG_SECURE`. iOS covers the page before the app switcher snapshot and forces the mask while the screen is
recorded or mirrored. iOS cannot block a still screenshot, so one hides a revealed PIN or passphrase again.

**Old firmware.** The card of a sensor whose firmware is too old, and the same message in setup, have *How to
update* (`FirmwareGuideLink`). It opens the newest firmware release in the browser, whose text says how to update
a board and keep its settings.

### Share with everybody

The **Cloud upload** card of the settings says whether upload is on and has two buttons, *Share with everybody* and *I have my own
storage* (`UploadEntryCard`). Each opens a page over the settings, with the same controller, so a key on its way is never lost
(`UploadPageScreen`, `DeviceConfigUiState.uploadPage`). A sensor with a storage of its owner has that button alone. One that shares has *See how it goes*. For a sensor set to Moving
the card also says what its files show.

*Share with everybody* (`ShareCard`, `ShareView`) has one thing at a time.

1. **The name.** *Which name may people see?* It is the Organisation of the site, and the page says that a made up one is best as it stays public for good. The board
   has to confirm it before the page in the browser is offered. A name that is there already shows, with everything else of the site that becomes public.
2. **The way to a place**, with the steps and words of `PlaceBlock` and `TripsBlock` below.
3. **The end.** *Waiting for the first data*, and *Your sensor is public* once this phone saw that a file went up. *Sharing is on* when it cannot tell. Then the last
   upload, *See the public list* and *Stop sharing*. A stopped upload shows its last problem and *Try again now* here too. *Sharing is off* says that what is public stays public. It says that the list is made once a day and that the sensor has a neutral name there at first. It promises no map.

While no place is given the page says why, that sharing is not open yet, with the link on how to ask for a key by hand, that there is no answer, that *Show public sensors* is off, or what the sensor needs.
The storage of the owner stays one tap away. *Details of the upload* has the whole card below for a sensor that shares.

### Cloud upload card

This is the page behind *I have my own storage* and *Details of the upload* (`CloudUploadCard`).

- **Status.** Page 11 in words, with the state, until when files wait for a day that the store named (`wait_until`, in place of *Up to date* and never a warning), files waiting, last upload, last problem, next try, a neutral note when the store already has files with these names, which may be the same files, and a warning with the number of files the store does not accept (page 11 `refused`, absent on firmware v0.1.0), which *Got it* turns into a note until the number grows, with *Offer them once more*. For a sensor with a yes for [public trips](devices-and-discovery.md#public-trips-with-nothing-typed) that is a note with no number from the start. While the card is on the screen it
  follows page 11 until the uploader rests ([devices-and-discovery.md](devices-and-discovery.md)). A SAS warns 14 days before its end. The count of
  uploaded files is from Detailed, and the error code and HTTP status at Developer.
- **Upload files.** Turning it on reads the target and page 11 again. A target it cannot read turns nothing on. When `collection` is not `ok` it asks **Upload without a
  summary?** first (`CollectionGapDialog`). Then it always asks for the CC BY 4.0 consent, which for a place of
  Walkthru.Earth also says that the files are public, who hosts them, that indoor readings can show when people are home and that files made while Moving are taken only after a yes of Walkthru.Earth. For a sensor set to Moving the notice about its trips follows, and nothing is sent before its tick (`TripNoticeDialog`). Turning it off is sent
  as it is, needs no read and also works while a test runs. The switch shows on while the sensor did not say, so a tap turns
  upload off. After a turn on the target is read back, and when it is not the one agreed to upload goes off again and the card
  says so. When it cannot be read, upload stays on at the owner's own storage and the card says that it is not confirmed. At
  any other place it goes off again. Turning on needs a stored target.
- **Upload without a summary?** names what is missing, and says so when the value is missing or unknown. Its main
  action opens the missing owner detail, or the storage form when the fix is there. *Upload anyway* goes on to the
  consent, so the owner is never blocked. Upload that is already on is never turned off. The card shows the same
  reason, and a site save reads page 11 again.
- **Storage.** *Set up storage* or *Change storage* starts with a provider (`UploadPreset`), which fills the store
  values and links its guide. Values are checked as typed (`UploadRules`) and never trimmed.
- **Hosted by source.coop via Walkthru.Earth** (`UploadPreset.HOSTED`) is for an owner without a store who got a key by hand. The list leaves it out
  only below Developer and while the desk offers its page for this sensor (`DeviceConfigUiState.offeredPresets`), as nobody needs to type a key then. The app fills in every value,
  so the form shows them and takes the secret access key only. At the Developer level a list above them chooses between the public network and the
  store for tests (`StorePicker`), and it is off with the reason for a sensor that already sent a file to one of them. Each level sees a note while it is the store for tests, also while the form is open for another provider, and below Developer one on how to leave it. For a sensor that another phone set up for the store it does not
  belong to, the card says so and turning on, *Test upload* and the retry are off. The question before upload
  has the note on the store for tests too. That question and the ones before a test and a retry end with the sentence that the sensor then belongs to that store. [The two stores](devices-and-discovery.md#the-two-stores). It is not offered while the Thing UUID is not known. It
  stays in the list, but off and with the reason, while page 9 has no `public_endpoint` (the sensor needs an update) while the app could not read the mobility, and while the sensor is set to Moving with no GNSS receiver (`HostedRefusal`). A stored
  target reads as this preset only when it holds exactly these values, never overwrite, the CA and the page of the owner
  aside. Every save at a place of Walkthru.Earth turns upload off, also a change of values there, so the owner
  confirms the public place before files go there. The card then says that upload is off (`SAVED_OFF`). While a test runs or waits on the sensor such a save sends nothing, keeps the typed key and says why. *Cancel* ends a save that has not left yet. A change to Moving shows the notice about its trips first, on or off
  (`DeviceConfigDialog.PublishTrips`), or on a sensor with no GNSS receiver a question that turns upload off (`DeviceConfigDialog.MovingWithoutGps`).
  While the sensor is set to Moving the card says what its files show and to ask first, or that it needs a GPS. Without one
  turning on and *Try again now* are off, and turning off always works.
- **A place with nothing typed** (`PlaceBlock`). For a sensor set to Fixed with a location and no
  store, while the desk of Walkthru.Earth is open, *Share with everybody* has *Open the page* once there is a name. At the Developer level the list of the two stores shows there too, also while the desk is closed. After that it
  shows one sentence for each step and each problem, with the button that goes on from there, and a screen reader says each new one. It shows the last
  four characters of the Thing UUID to compare with the page, and never the link, the receipt or the key. It stays
  while a storage form is open on the other page, and the tap that goes on closes that form, as no key goes out beside one. It also stays when the link is lost. Coming back to the app goes on by itself. At the end it
  says that upload is on, that files already on the sensor go up too, and that *Stop sharing* turns it off. [The steps and the
  rules](devices-and-discovery.md#a-place-with-nothing-typed).
- **Public trips with nothing typed** (`TripsBlock`). For a sensor with a GNSS receiver, at the store for tests. It works as the block above, with
  words of its own. It shows from when on trips count and when the sensor may be carried, and *Set to Moving now* waits for that time. *Not now* leaves it. With a yes that has a time
  and a board that needs a key, *Only a fixed place instead* shows the block above with what its key ends, and *Back to public trips* leads back.
  After that it says whether upload is on, with *Turn upload on* when it is not, and how to stop. [The steps and the rules](devices-and-discovery.md#public-trips-with-nothing-typed).
- **Public address** (`up.public_endpoint`) is where people read the files when that is not the endpoint. The form shows
  it only when page 9 has it, for other S3 at every level, for the other S3 presets from Detailed or once it is set. The
  card shows a stored one.
- **Keys.** They are masked with no Show button, enabled only on Bluetooth with pairing random or fixed, and dropped
  when the request leaves, on Cancel and when the card goes. A stored key shows only as stored, with *Replace* and
  *Keep stored*. A new kind or S3 flavour starts fresh and asks for every key again.
- **What each level edits.** The host name and link are from Detailed. The original data link is from Detailed, and
  at every level once the board asked for it. Style and never overwrite are at Developer, and at every level for
  other S3. Plain HTTP on the local network and the CA certificate are Developer only, for other S3 too. A problem in
  a hidden field still blocks Save and is named.
- **Test upload** reads page 11 every 2 seconds for up to 150 seconds, then shows the result of each step. At a
  place of Walkthru.Earth it asks first, as its two files are public, and also when the app cannot tell whose place it is. It offers
  *Turn off never overwrite* when the store refuses the header, but not at the gateway of Walkthru.Earth, which needs it.
- **Answers of the gateway.** `MovingThing`, `LicenseNotAllowed`, `PublicEndpointWrong`, `InvalidItem`, `InvalidCollection`,
  `InvalidAccessKeyId`, `SignatureDoesNotMatch` and `DateInFuture` have words of their own (`errorText`), only when the stored target is that gateway. `ObjectNotAccepted` with HTTP status 400 has words of its own at every store.
- *Try again now* shows only when the uploader stopped. At a place of Walkthru.Earth it asks for the consent first, as it
  sends the files that wait. *Forget storage* asks first.
- **After a failed read** *Test upload*, *Try again now* and turning upload on wait until a read works. Turning it off needs
  no read, and waits only while the app reads or changes something at that moment. When the first read of a link failed the card has *Turn upload off* for it. Every start also reads
  the target again on the tap ([the rule](devices-and-discovery.md#cloud-upload-from-the-board)).
- **What the sensor will publish** is read only and shows while the form is closed. It lists the facts of the Thing
  Collection the board will write from the saved site and target, with *Show the summary file* and *Copy the summary
  file*. When the board will refuse, it says why instead, unless the card already does.
  After the first upload of a Fixed sensor to a storage of its owner it also says how the sensor comes on the public list of
  the network, and that somebody checks each sensor before it is added. It promises no map, since the page of the registry is a table
  and Discover reads OpenAQ only. *Open the form* opens the form of the registry in the browser, and it shows the address of the Collection, which
  *Copy the address* copies (`registryAddress`, `CollectionStorage.address`). The app sends nothing for it, and it cannot tell
  whether the address opens without a key, so the words ask the person to try it. A moving sensor does not get the proposal.

### Settings page

The page has four groups. **Display** holds Language, Theme, Units and Detail level. **Data** holds
Show public sensors and Storage. **Permissions** is one row, and **About and help** ends the page.

- **Theme** is System (the default, follows the phone), Light or Dark ([Theme](#theme)). **Language** is
  in [Languages](#languages).
- **Detail level** and **Units**. Units are Automatic (default, the phone's measurement system), Metric or Imperial.
  They apply at once to My devices, Today, History, Discover and the Android chart by file. Metrics keeps the units of
  the file. `:core:units` holds every conversion, and a converted value keeps the precision of its column. A template
  names units by UCUM code and `UcumDisplay` shows the symbol. µg/m³, ppm, %, mV and unknown units keep their value.
  Bands, moods, colours, chart geometry and stored data stay SI.
- **Show public sensors** is the one switch for the requests the app itself makes to the internet, for Discover, for
  board templates and for [a place with nothing typed](devices-and-discovery.md#a-place-with-nothing-typed). While it is
  off the storage form still lists the place of Walkthru.Earth, for a person who has a key. The form asks the internet
  for nothing.
- A choice above that cannot be saved shows its stored value again, with one line under it.
- There is no clock setting. The phone sets the sensor's UTC by itself.
- **Storage** shows sensor files, History cache, map cache and temporary files in MB, with Clear on the two caches.
  A cache that could not be cleared says so under its row. From a font scale of 1.5 each text stands above its button.
- **Old format files** finds device files in the old layout for the dates the person chose (`OldFilesChoice`). That is a
  UTC range within the days the phone archive spans plus one on each side, or every date through its own **All dates**
  button. Without a choice **Find** asks for the dates first, and Apply takes only a whole valid range. It shows the
  count and MB, and removes the files from the phone after one confirmation that names the dates. Files it could not
  read are shown as a count and kept. It may run while a sync runs. Afterwards it says what went, what stayed, what
  failed, how many files a sync may download again because a full phone could not record their removal, and when
  History updates later. Nothing is sent to the device.
- **Removed files** shows how many removed files sync skips, when there are some. **Download again** asks once and
  forgets them, so the next sync downloads those the device still lists. Settings deletes no other sensor file.
- Old format files and Removed files are left out while the
  [saved sensors cannot open](#when-the-saved-sensors-cannot-open).
- **Permissions** shows Bluetooth, Location, Notifications and Local network, each with its state,
  and **Open settings** for the app's page in the phone's settings (`rememberPermissionStates`,
  `:ui:permissions`). Opening Settings asks for nothing. It reads again on every return.
  - iOS tells Allowed, Not allowed, Not asked yet and Restricted apart. It has no Local Network
    status API (TN3179), so no line for it.
  - Android tells only Allowed or Not allowed, also for a permission never asked. Android 12 has no
    notification permission, and Local network is a permission from API 37. Neither has a line before.
  - **Open settings** shows only when a listed permission can be changed there. Restricted gets no
    link, and neither does a page where nothing was asked yet, since it may have no switch.
  - A browser shows no Permissions group. It keeps them beside the address, where no page can lead.
- **Help and feedback** (About and help) opens the person's email app with a draft of the app version,
  system version and phone model, and nothing else. The address stays on screen when no email app
  opens. The address is `SUPPORT_EMAIL` in `HelpFeedback.kt`, the public contact that the privacy policy also
  names. An empty address hides the row. In a browser the draft names the browser and the system
  instead (`browserDetails`), and the address shows after each tap, because a page cannot tell whether
  an email app opened.
- **About** has the version, a short privacy note, the font licence, *Privacy policy* and *Third-party notices*. The
  policy is the page of `opensensor.privacyPolicyUrl`, or the bundled text while none is set, which says that it is
  a draft while a detail is missing. The notices are
  `NOTICE`, the libraries with their licences ([build-and-release.md](build-and-release.md#third-party-notices)), the
  licence texts, and byte copies of the MIT, BSD and OFL notices kept equal by `BundledNoticesTest`.

### Debug page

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
`:ui:designsystem`, with one container colour on both phones. Its subtitle row wraps at a large font and starts with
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
