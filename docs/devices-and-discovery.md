# Devices and discovery

**Scope:** how the app supports any sensor family (air quality is one of many), and how a new user
sees public sensor data near them on first open through a privacy-preserving H3 map.
**Code:** `core/model/`, `core/thing/`, `core/publicfeed/`, `ui/map/`, `feature/discover/`, `tools/discover-fixture/`. **Related:**
[cross-platform-guide.md](cross-platform-guide.md),
`../opensensor-space-firmware/docs/shared/table-and-observation-model.md`.

## Product direction

opensensor.space is a home for many kinds of open hardware: air, weather, water, soil, noise,
energy. The app must treat a new sensor family as data (a board template and an app profile), not as
new screens. And the app must be useful before someone owns a device. Like the first run of
Google Home, Eufy or Apple Weather, opening the app shows something real right away. Here that
means readings from public sensors nearby, shown as hexagon cells, never as exact points.

## Part 1. Sensor and hardware agnostic

### Model

The model follows the observation model of the firmware (`table-and-observation-model.md`,
SensorThings concepts) and the stac-opensensor v0.2 profile, so the phone, the firmware and a
host agree on names. The types live in `:core:model` unless the table says otherwise.

| Type | Meaning |
| --- | --- |
| `BoardTemplate` | What one board measures, parsed from the template the firmware publishes. Keyed by `TemplateKey` (`dict` and an optional `desc`) and resolved by `TemplateIndex`, a template a board served first, then a bundled one |
| `Datastream` | One column of a template, or one phone-derived stream. It names its `ObservedProperty`, its `Sensor` (procedure and board), unit, aggregate, role, validity gate and settle time |
| `AppProfile` | How the app shows one `dict` (primary column, labels, decimals, units, scales), always derived from the template, the Collection and the registries |
| `Thing` | `Thing.join` of a template, a profile and the Thing Collection. A Thing has a persistent UUID, and the MAC address is separate |
| `Capability` | An open id of what a connected Thing can do (`LIVE`, `CONFIG`, `SENSOR_IDENTITY`). `DeviceCapabilities` in `:core:history` builds the set from `INFO` and the resolved Thing |
| `ThingKind` (`:core:thing`) | One kind of Thing. It says how its Things are recognized (`Evidence`), where their data comes from (`DataSource`) and whether it may ever be published (`PublishPolicy`). `OpenSensorBoardKind` is the one kind, and `AppFamilies` lists the kinds once for both apps |
| `Scale`, `HealthScale` | An optional interpretation of a value. A `Scale` is parsed from a Collection's `opensensor:scales`. A `HealthScale` is built from the `Scale` a column gets (`HealthScale.of`). `WhoGuidelines` in `:family:air` holds the WHO 2021 ones, with the step names of the registry scale |
| `SensorFamily` | What a sensor family brings. Derived metrics, row checks, capabilities and Discover columns. `FamilyUi` in `:feature:today` adds its hero |

Rules.

1. **The template comes from the device.** The firmware's published board template is the
   source of property identity, unit, procedure and time semantics. The app bundles a copy of
   the known templates, takes one a board serves over `GET_DESCRIPTOR`, and can fetch one from a
   file's footer href (`TemplateHrefs`). Each is used only when its SHA-256 is the expected desc.
   The app never invents a unit or a band. The
   Settings **Units** choice only relabels a known SI unit for display (`:core:units`, for example
   °C as °F). The feed, the percentile scale and every statistic stay on the template's unit.
2. **Unknown is fine.** A Thing keeps every datastream of its template whatever its role, and a
   datastream without a title shows the registry label of its property, else its column name. A
   file whose template nothing resolves keeps its rows and shows no metrics. Nothing is coerced
   or given a default.
3. **Scales are optional and scientific.** A scale names its source (for example WHO 2021).
   PM2.5 and PM10 use the WHO 2021 Air Quality Guidelines (`:family:air`,
   `WhoGuidelines`), six fixed steps from "meets the guideline" through interim targets 4 to 1
   to "above all targets", 24-hour means, in one colour-blind checked palette. A fixed step
   means a colour says the same thing in every place, viewport and window. Properties without
   a published scale (CO₂, temperature, humidity) use a neutral sequential colour ramp stretched
   over the cells in view, and say so. Colour never carries a step alone, its name is shown
   beside the value. Brand colours are never used to judge a value, and WHO colours are used
   only to judge values.
4. **Capabilities, not schema strings.** A screen reads `DeviceCapabilities` (`configurable`,
   `sensorIdentity` and the `Capability` set). Only `ThingKind.recognize` and
   `DeviceCapabilities` read adverts, `INFO` or the protocol version. No screen checks a schema
   or dictionary string.
5. **A new board is a template.** A verified template is enough for sync, history, LIVE, the hero and
   the metrics card. A new source of Things is one `ThingKind`, and a new science one `SensorFamily`.
   None needs a change to the sync engine or the design system.
6. **Keep wire names.** Opcodes, UUIDs and archive
   paths stay. New shared types use generic names (`Reading`, `GenericMetricHero`), never `Air*`.

### Adding a device family

1. The firmware repository documents the family's wire and measurement contract in
   `../opensensor-space-firmware/docs/shared/` (or its own contract repo).
2. Mirror the firmware's published board templates (opensensor-space-firmware `docs/shared/templates`, one
   `<board>/<dict>.json` per board plus `index.json` and `README.md`) into
   `core/model/bundled/templates/`, byte for byte, with
   `rsync -a --delete ../opensensor-space-firmware/docs/shared/templates/ core/model/bundled/templates/` from the
   repo root. Set the firmware checkout `ref` in `.github/workflows/verify.yml` and `release.yml` to the commit
   copied, so CI checks the copy against it with `FirmwareTemplatesTest`. The bundle is at `cf2bf82` and holds
   four boards, M5Stack CoreS3, Waveshare ESP32-S3 SIM7670G, ELECROW CrowPanel e-paper SEN63C
   (`elecrow-crowpanel-epaper-42`) and Waveshare ESP32-S3-ePaper-3.97 SEN63C (`waveshare-esp32-s3-epaper-397`). Labels, decimals, scales and the primary come from the
   template hints and the registry. `BundledCatalog` reads the
   templates through `index.json`, which gives each its `desc`. `BundledTemplateBytesTest` checks each
   file's SHA-256 against its `index.json` desc and pins the full SHA-256 of every copied json file,
   so update its `pinned` map with the copy. The template
   links point at fixed firmware commits. The app trusts only the digests, and follows a link only
   through `TemplateHrefs`, for a file whose desc nothing on the phone resolves.
   A copy replaces the older descs, since `FirmwareTemplatesTest` needs the bundle to equal the
   firmware folder. An archive file written under an older desc shows its metrics only through a
   fetched copy, which needs the network once, or after the board is reflashed. The app is
   unreleased, so this is accepted.
   A new `opensensor:property` belongs in stac-opensensor `registry/properties.json` first. Copy
   `registry/properties.json` and `registry/scales.json` byte for byte into
   `core/model/bundled/registry/` and update the `pinned` map of `BundledRegistryBytesTest`. Until
   then the column's own display hints label and round it
   ([your-first-board.md](your-first-board.md#display-hints)).
   A board whose firmware serves its template over `GET_DESCRIPTOR` works without a bundled one,
   the app fetches and caches it on connect (`BoardDescriptors`). It then renders with a profile
   derived from that template, with LIVE, labels, decimals and scales from its hints and the
   registry. A synced file whose footer `template.sha256` differs from the cached
   template's full digest evicts it, and the next connect fetches it again.
3. If it uses a new transport, follow "Adding a transport" in the cross-platform guide.
4. Only for a family with its own science or hero, write the family. Without
   one, `GenericMetricHero` shows the first `primary` reading and a metrics card lists the rest.
   The air family shows the same metrics card, with every measured LIVE column no other card shows,
   such as CO2 and PM4. The CF=1 values and raw counts (`{raw_count}`) show at Developer only. A code
   column shows the `title` of its class, else its `name`.
   A PM board needs no status column. When `opensensor:valid_when` compares a status with `equals`,
   that status decides. With a `finite` gate or none, a finite PM2.5 is a reading and a null one is missing.

A family is these parts.

- A module `:family:<name>`, one `include` line in `settings.gradle.kts` and a `build.gradle.kts` with
  the plugin `opensensor.kmp.compose-feature` and a dependency on `:feature:today`. Its object implements
  `SensorFamily`. It finds its columns by `opensensor:property`, declares the id and unit of each metric
  it derives (`derivedUnits`), derives them with a label in English and Arabic, adds a capability to its Things and lists its `discoverColumns`, each with a scale
  of the bundled registry or none.
- In the same module, a `FamilyPresenter` with its hero, which may delegate to `GenericPresenter` for the
  cards, and one `FamilyUi` that ties the family, the capability and the presenter. The air family is in
  two places. `:family:air` has the plugin `opensensor.kmp.library`, since shared UI modules and core
  tests use its science, and so `AirUi` and `AirPresenter` are in `:feature:today`.
- A raised `derivedVersion` with each later change of what it derives. The days of its boards then rebuild,
  and those of a new family do so on their own.
- One line in `AppFamilies.FAMILIES` and one dependency in `family/registry/build.gradle.kts`. Both apps
  read that list and need no edit.

Two families that declare one metric id, Discover column or hero capability, or that judge one column of
a bundled board, fail at launch and in `AppFamiliesTest`. No other board fails, and the device card at
Developer names what it does not get (`Metrics.leftOut`). A Thing that fits two families gets the hero of the first.
After a reflash that changes what a column means, History judges the days from before by the newest template.
The file chart on Android shows no reading for such an older file (`FileSummary.agg`).

`SoilFamily` in the tests of `:family:registry` is a whole second family in one file. Some things are not
part of the contract. A new kind of card needs a `TodayCard` entry and its case in `TodayScreen`. The moods on
Stations, History and Discover belong to the air family alone. Today so far averages the primary column
of any other Thing.

## Part 2. Discover public sensors near you

Discover reads one public feed, the OpenAQ aggregates. It never shows a made up reading and the app
bundles none. The opensensor publisher feed, the public device list and device page, per-device
sharing and the Offline map download are not built. The rules marked not built below are the
constraints for when they land. Phone evidence is in
[status.md](status.md).

### Decisions at a glance

| # | Decision | Section |
| --- | --- | --- |
| 1 | Map first. No sign-in, no onboarding wall, no permission prompt at launch | First screen |
| 2 | One non-modal bottom sheet with a peek and an expanded height. It never stacks a second sheet | First screen |
| 3 | Not built. Our own public values are hourly means, published at least one hour late. The time slider never offers "now" | Privacy rules |
| 4 | Not built. The crowd rule of three applies to every published number, not only the device list, with a differencing guard on parents | Privacy rules |
| 5 | Not built. Only outdoor devices can be published. No accounts, no passkeys. Each shared device gets its own anonymous key made on the phone, and its public ID and generated name come from that key, never free text | Privacy rules |
| 6 | The phone reads the same Parquet files as the website `/indices` explorer, one plain file per H3 resolution, through the repo's own portable Parquet reader. No JSON side feed | Public feed |
| 7 | `maplibre-compose` is the renderer, pinned as `maplibreCompose` in `gradle/libs.versions.toml` | Map technology |
| 8 | H3 runs on the phone (files carry no geometry). Viewport cover of at most 1,024 cells, one GeoJSON source, redrawn after 400 ms of camera rest | Map technology |
| 9 | An online Protomaps PMTiles basemap, an optional "Offline map" download in the app Settings (not built, nothing bundled), and "© OpenStreetMap" always reachable | Map technology |
| 10 | A "Near me" button asks for approximate location only when tapped. Precise location is never requested | Centring |
| 11 | Not built. Shared data is published under CC BY 4.0 and cannot be withdrawn. "Stop sharing" takes effect from the next UTC day | Privacy rules |
| 12 | Hosting is source.coop (Radiant Earth partnership, AWS Open Data). The phone never holds source.coop write credentials | Public feed |

### First screen at the Simple level

Zero taps shows the map, the metric chips, the time slider, the legend, the feed
label, and the sheet at peek height. Nothing else. Every explanation sits behind
an info button.

- **Top bar.** The place search of `:ui:map` (`PlaceSearchField`), a compact search button that
  opens into a field over the chips and folds again after a pick. The map has no button to add a sensor. The first-run card has one, and after that
  card is gone My devices in the bottom bar is the way. The chips sit on the floating surface with
  `FloatingControl.chipColors(overContent = true)`, blue only when chosen.
- **Metric chips.** One row. The chips are built from the properties the visible cells actually
  report, ranked by how many visible cells report them, so the row adapts to any sensor family.
  At most three property chips show, then a "More" chip opens the sheet with every
  property grouped by the category the feed dictionary gives it. The OpenAQ dictionary has Air and
  Weather, both named in English and Arabic (`shownCategory`), and any other category shows the
  feed's own word. Choosing one from "More" moves it into the row. The last choice is remembered. A
  property is named in the app's language on chips, legends, the sheet and what screen readers
  say (`DiscoverLabels.kt`). A `__mean` column the Collection ties to an `opensensor:property`
  takes that registry entry's short label, else its label, in English and Arabic. Only PM2.5 keeps
  the app's "PM2.5 raw". Discover holds no property name of its own. Any other property shows
  the column title of the discover Collection, else the feed's own label.
- **Time slider.** A 48 dp pill on the left edge of the map, not in the chip row. At rest it
  shows only the chosen window. A touch grows it into one snap stop per window the feed on
  screen offers. OpenAQ is a daily feed, so it has two stops, "Day" (its latest day) and 7d. An
  hourly feed would add 1h at the top and call the day stop 24h. A saved 1h choice shows the day on
  screen while the saved window stays. The pill has a tinted thumb that follows a vertical drag (a haptic tick at each stop).
  Each stop is a 48 dp target. Tap a stop to pick it, which folds the pill. It stays open until a
  window is picked, the end of a drag picks the nearest stop, and tapping the chosen stop folds it
  with no change. Screen readers get one button named Time window, its state is the full window
  name, a double tap opens or folds it, and its actions pick the others. The chip row holds metrics only.
- **Legend (Detailed and Developer, #189).** Bottom left, just above the sheet, a floating card with the
  label and unit. The legend follows the scale of the property, the published one or the one the app
  ships when the Collection does not list the column ([Scales in the feed](#scales-in-the-feed)). A step scale shows one discrete, equal swatch per step (not a gradient), in the
  scale's `color_hint` colours, with its edges under the borders and the guideline border marked
  with an ink tick. Steps without colours take an even viridis ramp. The PM2.5 and PM10 scales
  are the WHO 2021 Air Quality Guidelines (PM2.5 15, 25, 37.5, 50, 75, PM10 45, 50, 75, 100, 150,
  µg/m³, never converted). A WHO scale, one citing the WHO guidelines with six steps and an open last step, keeps the
  "WHO" mark and a caption naming the averaging, "WHO 24-hour guideline" in the day window
  and "Compared with the WHO 24-hour guideline" in the 1 hour and 7 day windows (owner decision,
  WHO colours in every window). Its info button explains the steps and cites "WHO global air
  quality guidelines, 2021". Any other step scale is titled "Published scale", marks its
  guideline "Guideline" and names its steps from the scale's own labels in the app's language.
  A property without a scale keeps the neutral viridis ramp stretched from the
  5th to the 95th percentile of the cells in view, as the website does, shows those two values
  and says "No health scale published". Practice followed, Mazama Science "Qualitative display
  of air quality data", the South Coast AQMD accessible AQI scale, and the EPA Fire and Smoke
  map (`CellScale` and `StepScale` in `:core:publicfeed`).
- **Legend size.** Both legends are at most 270 dp wide. In a window with room they take all the width but the one
  48 dp column of zoom and Near me beside them, and the attribution sits on its own line below,
  so it never narrows them.
- **Legend (Simple).** For a WHO scale the floating card shows the six mood
  words with their colours, titled with the property, and no numbers. Its info sheet explains
  the moods without naming the guideline body and points to Detailed in Settings. A property
  without a health scale keeps the gradient legend. The card is one accessibility node that
  reads the title and the six words.
- **In view at Simple.** The spread chart becomes a mood strip, one block per mood
  as wide as its number of areas, no axis, with its mood word under it. Tapping a block filters the map and the list to that
  mood, tapping it again or tapping the map lets go, and changing the property clears it too.
  A property without a health scale shows no chart at Simple. List rows name the mood word.
  The strip is one accessibility node, and its touch targets are 48 dp when tappable.
- **Cell sheet at Simple.** Peacock and mood word beside the day mean, or "n/a"
  when that window has no value, one plain line, then a mood strip with one block per window of the
  feed and a visible caption under each block. OpenAQ has two, 7 days and the latest day. Selecting a
  cell reads the other windows for that one cell from the same feed the map uses
  (`DiscoverUiState.selectedWindows`). Until the day row is read the sheet says "Loading",
  with no mood and no value. A failed window read is tried again after 1 s and 2 s. If it still
  fails it stays unread (`DiscoverUiState.failedWindows`), the sheet says "Not available right now"
  with a Retry button, and the next pan or Retry reads it again. A failure never reads as "Not
  measured". Loading and that line are polite live regions. Then sensors,
  freshness and the other measurements as plain value rows, all from the day row. A property
  without a health scale shows only its number. The mood
  words live only in `:ui:designsystem`.
- **Data of a day that is over.** More than 2 days after its day (`TOLD_AS_NOW_DAYS`, decided on 2027-01-02) a public
  reading is no longer told as the air of now. Each sheet starts with the age. At Simple an area then says "On 8 Oct it was getting
  hazy" under "76 days ago", with no line of advice, and the other sheets start with "Data to 8 Oct, 76 days ago". "Latest day" and
  "7 days" become the days themselves, "8 Oct" and "7 days to 8 Oct", on the charts, under the mood blocks and in what the time pill
  says to a screen reader. An area that stopped earlier than the feed goes by its own day. The colours of the map, the legend and the
  names of the moods in lists stay, as they name a colour and not a day. The OpenAQ data lags by about 72 hours, so it is
  told in the past also while the feed runs well. That is meant so, as air of 3 days ago is not the air of now.
- **Cell styles.** Filled with the scale colour, the fixed step colour of the cell mean
  (`StepScale.colorOf`) for a property with a step scale, the percentile ramp for the rest. A stale cell is
  drawn at 40 percent opacity. In a daily feed that is a cell whose newest day is older than the day
  before the feed's own date (`CellFreshness.isStaleDaily`), so a feed that lags is not stale as a
  whole. An hourly feed would use 3 hours (`STALE_AFTER_MS`). A cell that does not measure the chosen
  metric is outline only, no fill. Selected cell has a thick ink outline. Staleness is judged on
  the chosen metric's own date, so a newer reading of another metric never hides it.
- **Source and date.** One line names the feed and the day its data runs to, the data credit at the
  bottom right (**Attribution** below), as in "OpenAQ, data to 8 Oct". On a start with no network
  that still has a kept index, Discover shows the cells read before and the credit says "OpenAQ,
  data to 8 Oct, cached 2 h ago" with the data day first, then the age of that read. A date of
  another year shows its year, and the map's spoken name carries the date too. Its info button explains the
  map, the feed and the sources. There is no feed to choose. An earlier card under the chips said the
  same a second time. The time slider is hidden while Show public sensors is off.
- **Public sensors off, failed and empty.** The feed follows the Show public sensors switch
  (`DiscoverController.onPublicSensors`, fed by `followPhone`). Off clears the rows, the selection
  and the window reads, cancels a read in flight and makes no request. The sheet says "Public
  sensors are off, so the map uses no internet" with a "Turn on public sensors" button that saves the
  switch on (`turnOnPublicSensors`). A failed read shows "Could not load public sensors" with Retry
  (`retry`). Both come ahead of the first-run card. Readings load for the area in view, so when the map engine did not
  open (`mapEngineFailed`) the sheet says "Could not load the map" ahead of everything else, in the browser
  with Reload. A feed that answers with nothing published, or a
  view with no cells, says "No public data in this area yet", with the countries the data covers under
  it, as in "Data covers Ghana, Egypt". The countries come from the feed's cells of the last 7
  days that the view's own read left in memory (`PublicFeed.heldCells`) and the country outlines
  bundled with the app (`DiscoverUiState.covered`), at most three by name. This makes no request. The
  line is left out when that table is no longer in memory. Under it "Show where data is" moves the map to the
  nearest area that has data in the chosen window, known from the same table with no request
  (`DiscoverUiState.dataAt`). It keeps the zoom, at most a city close, as the area is known at that zoom. None of
  these states shows a value.
- **One switch for every map.** `rememberMapStyle` reads the switch from `LocalMapNetwork` itself, so
  Discover, the area picker of setup and Device settings, and the History track share one rule and no
  screen passes its own value. Each app root follows the saved switch while it is open and provides it,
  false until it is read. Off gives the paper style in the same composition, so no tile is asked for.
- **Zoom.** A compact floating pair of Zoom in and Zoom out buttons bottom right, above Near me,
  each a 48 dp target with its own spoken name, so the map never needs a pinch. One step per tap.
  The map holds pinch and the buttons to the same zoom 1 to 16. With Reduce Motion on, zoom, place search and Near me move the camera
  without an animation.
- **Short windows and large text.** `MapOverlay` measures every control over the map and places each
  where nothing else is, so none covers another at any text size, in portrait or on its side. When
  height runs out, in this order, the zoom pair lies beside
  Near me, the legend folds to its title and colours, and the time pill moves down beside the
  attribution. The folded legend is one button that opens its info sheet with the whole legend on top, and
  screen readers hear the whole legend either way. On its side a phone has one row on top and one
  below. While the time pill is open and needs the place of the legend or a top control, that steps aside.
- **Split screens.** A window too short even for that drops whole controls, always in this order. First
  the chips move into the first row. Then the legend and the zoom pair, a
  pinch still zooms. Then the first row with the search and the chips. Last the time
  pill and Near me, only where the attribution cannot be read in full beside them. The attribution
  always stays and is never cut. What is dropped takes no touch, key or focus and is hidden from
  screen readers. If it held the keyboard focus, the first of the search, Near me and the
  attribution that still shows takes it.
  `MapOverlayLayoutTest` sweeps windows from 280 by 180 to 900 by 1000 dp, at 100 to 310 percent
  text, in English and Arabic, with the search closed and open.
- **Open search.** An open search wins over every control but the attribution. The sheet sinks to make
  room for the field and one match, and what the field or its matches would cover steps aside until
  the search closes. In the shortest windows only the field and the attribution are left, side by
  side. Both stay above the software keyboard, and the last match scrolls clear of it, while the map
  and the sheet stay where they are. "© OpenStreetMap" folds early for the search only where the two
  have no room below or beside each other, and the info button still opens it in full. The keyboard's
  search key picks the first match. Back and Escape close the search before they do anything else.
- **Attribution.** "© OpenStreetMap" bottom right under the map controls, visible at launch. It collapses to an info
  button after the first pan or after 5 seconds, as the OSMF guidelines allow. It
  also credits the data, which stays while the map is on screen and opens
  https://docs.openaq.org/resources/licenses. Beside "© OpenStreetMap", and where there is no room for more, it
  says "Data OpenAQ". Alone it also names the day, as in "OpenAQ, data to 8 Oct" (`dataCredits`). With the network switch off the paper map shows no
  attribution.
- **First run.** The peek area holds one card instead of the summary. An 80 dp peacock, one line and
  two actions "Add your sensor" and "Explore".
  Either action dismisses it for good. In a view with no data "Show where data is" takes the place of "Explore". The
  card shows only where a sensor can be added. The web app opens on the areas in view. The line says what the map has, "Loading", "No public data
  in this area yet" with the countries covered, or "Public sensors, shown as areas". It says "Public
  sensors near you, shown as areas" only when an area in view is within 50 km of where Near me moved
  the map (`DiscoverUiState.nearYou`). The card carries no numbers. The mascot stays away from
  charts and numbers at Detailed and Developer. At Simple the cell sheet places it beside the
  mood word and its one value, the only exception.

Sheet heights.

| Height | Nothing selected | Cell selected |
| --- | --- | --- |
| Peek (`peekHeight`, 200 dp, less in a short window) | The spread chart of the chosen metric first, so it stays in sight while the map is explored, then "12 sensor areas in view" and the freshness, or the first-run card | The spread chart with this cell marked, then the headline value, sensor count and freshness |
| Expanded | The cells in view by value, filtered by the chart's touched or pinned bar, then "Your sensors" | A range row per other metric the cell reports |

The peek is 200 dp (`PEEK_HEIGHT`) unless that leaves the map less than 240 dp plus 20 dp per 100
percent of text size. A phone on its side then shows only the sheet's handle, which still opens it.
In a shorter window the handle too gives way to the attribution, and to an open search.

Tapping a cell expands the sheet. Tapping the map outside a cell returns to peek.
The sheet header is a 48 dp button with a chevron, named Show more or Show less, so one tap opens
the sheet or returns it to peek without a drag. Back from the full property list of a cell
returns to that cell. Otherwise Back clears the selection and returns the sheet to peek before it
leaves the screen. Both apps draw the same Compose `BottomSheetScaffold` standard sheet.

Sheet charts. The feed carries one window of statistics per cell (n, mean, min,
max), no hourly history, so the sheet draws no time series. Charts are Canvas in common Compose,
identical on Android and iOS, and every one carries a spoken summary of its values.

- **Chart and map cross filter.** Touch and slide across the spread chart to read each bar (its
  range, how many areas it holds and the step). While a bar is touched, areas outside it fade
  on the map and the list keeps only its areas. A tap pins the bar, a second tap or a tap on the
  map outside any area lets go. While a bar is pinned a visible Clear filter button lets go too.
  Screen readers get one action per bar that pins it, and Clear filter first while one is pinned.
  The other way, tapping an area marks it on the chart, and panning
  redraws the chart for the areas in view. The map filters with a style expression on each
  cell's mean (`v` in the GeoJSON), so nothing is rebuilt while a finger moves.
- **Spread chart.** A histogram of the chosen metric's cell means in view. For a step scale whose
  first edge is above zero the value axis starts at zero and ends on the smallest edge at or above
  the 95th percentile in view, at least the guideline (`StepAxis.high`), so the guideline is
  always in view and charts compare across cells. Bin borders fall on every edge in view
  (`StepAxis.bins`), so each bar holds one step and takes its step colour with a faint ink
  edge. The guideline, when the scale has one, is a dashed ink line labelled "WHO 15" (or 45)
  for a WHO scale and "Guideline" with its value otherwise. Past the last edge the
  95th percentile is the top. Values past the top count in the end bar, an ink arrow marks the
  axis end and "Some areas go past the chart, up to N" says how far. The axis track stays
  neutral, no colour bands sit behind the data. Other metrics keep thin grey bars on an axis
  drawn as the map's viridis scale, clamped at the 5th and 95th percentile like the cells. End
  values sit under the axis. With a cell selected its bin turns ink (outlined in ink for step
  bars), an ink rule and a ringed dot in the cell colour mark its mean, and a band below the
  axis spans its min to max. The step axis track and range row tracks are hollow outlines and the
  band is solid ink, so every mark reaches 3 to 1 on the sheet in light and dark (`chartColors`).
  Range row labels wrap to two lines, and edge labels shrink to share the width instead of
  overlapping. "Higher than N% of areas in view" follows when three or more areas
  report the metric. With nothing selected the same chart, unmarked, sits above the list of
  cells.
- **Step names.** Colour never carries a step alone. The cell headline, each row of the
  cell list and each range row with a step scale name the step in text, the scale's own label in
  the app's language. Discover reads that label from the property's scale
  ([Scales in the feed](#scales-in-the-feed)), then the bundled registry. History and My devices read it from the metric's
  `HealthScale`, WHO or not, with any number of steps. The app keeps no copy of it.
- **Range rows.** One row per other metric the cell reports, in dictionary order, grouped by
  category past five rows. Label and unit, a track for that metric's axis (zero to an edge
  with a dashed guideline tick for a step scale, the extent in view for the rest), the cell's min to max
  band, the mean as a ringed dot in the colour the map would give it, and the mean as text.
  Tapping a row makes it the chosen metric (chips, map and hero follow) without closing the
  sheet. A missing min or max leaves the band out, never draws zero.
- Marks are ink and grey from the theme (onSurface), text is never in a data colour, and the only
  hues are the scale (published steps or viridis), so light and dark both read. Marker moves animate
  for 350 ms.

**Navigation.** A phone opens here while it has no sensor, and the web app always. The bottom bar, the Station page and Back are in
[screens.md](screens.md#navigation-navigation-3-keys).

### Centring the map and Near me

The map never asks for location at launch. It opens on the first of these that exists.

1. The last viewed area (saved camera). Nothing is saved while the first fit is still pending
   (`CameraRest.fitPending`), so a rotation or the next launch fits the region instead. The fit counts
   as done once its view is seen, or once the person panned first. That view is known at once, so a
   rotation within the 400 ms before it is saved comes back to it.
2. A region from the phone's IANA time zone, using a bundled zone to bounding box table
   (`TimeZoneRegions`). This
   lands on the right country or metro for most people, and on a continent overview otherwise,
   like Google Maps zooming out to an overview.

Search uses the bundled GeoNames cities15000 list, every place of 15,000 people or more, with its
ASCII names (`PlaceSearch` in `:ui:map`, written by `tools/places/make_places.py`). Only the 53
curated large and Ghana cities of `CURATED_ARABIC` in that script have Arabic names, shown in Arabic
and found by them. Every other place shows its GeoNames name in both languages. The untagged
alternate names of cities15000 mix old and district names (Casablanca would read أنفا), so wider
Arabic names wait for the tagged `ar` names of alternateNamesV2. It ignores case, accents, Arabic
hamza forms and the article. Search is local, so typing never
leaves the phone. The same search sits on the area map of setup and Device settings.

**"Near me".** A map button that asks for approximate location only
at the moment it is tapped, because a time-zone guess fails for large zones and store rules
allow it cleanly. Precise location is never requested on either platform.

- Android. Declare only `ACCESS_COARSE_LOCATION` (about 3 km², similar to a resolution 7 cell).
  Foreground only, so no Play location declaration or background disclosure is needed. The Android 17 location button (Jetpack
  `androidx.core.locationbutton`) is optional and grants one time precise location, so the
  standard coarse runtime prompt stays.
- iOS. When In Use with `NSLocationDefaultAccuracyReduced` set to true, so the prompt offers
  approximate location by default. Search stays the alternative when the user declines (App
  Review 5.1.1).
- Use. The fix only moves the camera. It is never stored, never sent and never published, so it
  is not "collected" under either store's privacy rules.
- Code. A tonal my-location button sits bottom right above the
  attribution. One shared implementation in `ui/map` `NearMe.kt` uses maplibre-compose
  location (`rememberDefaultLocationProvider`, `rememberLocationState` with
  `LocationAccuracy.Low`, `LocationPuckLayer` for the puck, drawn by the engine plugin that
  `MapCache.configure` registers). Only the prompt is per platform
  (`NearMe.android.kt` asks for `ACCESS_COARSE_LOCATION` alone, `NearMe.ios.kt` calls
  `requestWhenInUseAuthorization`). In a browser the shared provider asks `navigator.geolocation` on the tap, with high
  accuracy off, and rounds the answer to 0.01 degrees (`NearMe.web.kt`), since a browser may still give an exact one.
  No provider exists before the tap. After a grant the camera
  moves to the centre of the resolution 6 cell holding the first fix (`nearMeTarget`), at zoom
  10.5, and the puck follows the fix while the map is open. A fix that does not arrive within
  15 seconds leaves the map where it is. A "Location not found" note shows beside the button
  until the next tap, and screen readers hear it as the button's state in a polite live region. `DiscoverPrefs` saves only the
  camera, and the camera never holds the fix, so the saved view is at most a coarse cell centre.

- Decline. The map stays where it is and search remains. Asking again happens only on the next
  tap, never on launch.
- The same approximate fix moves the area map of setup and Device settings (**Use phone
  location**). The owner still taps the cell, and the fix itself is not kept.

`AGENTS.md` records this boundary.

### Your own sensors on the map (#226)

Each of the user's own Things shows as a pin at the centre of its saved H3 cell, a paper dot
ringed in ink. The pins are their own clustered GeoJSON source above the public cells and below the
Near me puck. Pins closer than 44 dp merge into an ink badge with its count, up to zoom 14. A badge
tap zooms two steps on it. A pin tap falls through to the public cell under it. Neither takes the
brand blue, which marks selection only. Each point carries only its index in the list, never a
Thing UUID or name, and the public source never carries an own Thing. A test holds both
(`ownThingsNeverReachThePublicSource`).

The cell comes from `thing_place` on the phone ([data model](data-model.md)), written when Device
settings reads or saves the location. A Thing with no well-formed cell has no pin. A moving Thing
stands at the newer of its last GNSS cell and the last GNSS or phone fix in its own rows, never
the configured cell of its fixed hours. The cells of those fixes in the last 24 hours are outlined
with an ink fill and line in a track source of their own, under the pins
and with no Thing UUID (#263, [device location](device-location.md#mobility-and-gnss)). A row with
no location is no fix, so a moving Thing with no fix has no pin and never a guessed one. A
forgotten sensor loses its pin, because Forget deletes its cells and the host joins the places with
the Things the phone still knows. A Thing with no stored place shows once its location is next read. The source is rebuilt
off the main thread, and only when a Thing, its cell or its last update changes. No request leaves
the phone for it and nothing is published.

The list alternative for TalkBack and VoiceOver is the sheet. Above the areas in view, the first
run card, a failed load, the public sensors off message or the unavailable message it lists "Your sensors" by name. A tap on a
row opens the page of that sensor over My devices and connects it as a tap there does, without asking for a permission.
The map button at the end of the row moves the map to that pin. Only a selected area and the property list take its place
(`everyBodyBesideTheMapPinsListsTheOwnThings`). The cluster badge shows
the count only.

Each row of "Your sensors" carries the Thing's newest local reading under its name, the main metric
with its label, value and unit as the profile formats it (`LatestReadings`, from the 15 minute
tiers of its last two days, or of the newest older day the day tier finds with a reading when those
two have none). Beside it the row says Live, an ink dot and bold ink word, while the
phone holds a link to that Thing over Bluetooth or LAN. Otherwise it says how old the reading is,
"just now", "12 min ago", "3 h ago" or "2 d ago", ticking once a minute. A Thing with no reading
says neither. Both phones join the readings, the links and the uploads in one shared flow
(`observeOwnStatus`). Android reads the links from `DeviceConnectionManager` and iOS from
`CompanionState.linkedThings()`. All of it comes from the phone's own history and link state, so
it works offline and sends nothing.

Own data never touches a public cell. The controller keeps it apart from the rows, the selection
and the GeoJSON (`ownStatusNeverChangesThePublicCells`), and no code adds an own value to a public
mean or takes one from it. A cell sheet says "Includes your sensor" only when the feed on screen
folds in shared sensors (`PublicFeed.foldsSharedSensors`), an own Thing has uploaded at least one
file (`ArchiveIndex.observeUploadedThings`) and that Thing's cell lies inside the public cell. The
check reads the cell ids only. OpenAQ folds in no shared sensor, so the line stays
hidden today (`includesYourSensorShowsOnlyOnceTheSensorSharesIntoAFeedThatFoldsIt`).

The info button of the credit and of the legend lists each source on screen with
its date. "Your sensors, from this phone" with the day of the newest own reading, shown once an own
pin exists. "Public sensors, OpenAQ" with the day its data runs to, and its cached age when it came
from the kept index.

### Privacy rules

Snapping a home to a hexagon does not make its data anonymous. Temperature, humidity, CO2 and
particle series reveal occupancy, cooking and even how many people are home. The rules below
treat each public series as personal data until it is aggregated. Rules 3 to 9 bind the
opensensor publisher and per-device sharing, which are not built. The phone uploads nothing. The board uploads
to the owner's own storage or to a place of Walkthru.Earth hosted by source.coop
([Cloud upload from the board](#cloud-upload-from-the-board)). A hosted place is public and does not follow rules 3 to 9. It
holds every row at its full rate, indoor ones too, with the Thing ID, the device ID and the owner fields. The
feed on screen is OpenAQ, public licensed stations with one or more per cell
(`crowd_rule = none` in its metadata).

1. **No points, only cells.** Public data carries an H3 cell, never coordinates. The owner picks
   the cell on the map when opting in, optionally starting from an approximate "Near me" fix.
   Coordinates never leave the phone. No jitter is added to
   cells, since snapping already coarsens the place and noise only helps for points.
2. **Precision.** Every published Thing, fixed or moving, carries
   H3 resolution 8. The board writes its cells at 8
   and no publisher coarsens them, so a File Item's `grid:code` and the `h3_cell_id` rows of the
   Parquet file beside it name the same cell. A res 8 cell averages about 0.74 km², with an edge
   of about 530 m. That is an area, not an address, but it is not anonymous on its own. Where few
   people live, one cell can hold a single home. The Item says this about itself. Its Anonymized
   Location fields declare the cell size (`anon:size`, 0.01 degrees, twice the res 8 edge) and
   that the geometry is a cell, not the device position (`anon:warning`). A file whose cells are
   not res 8 is not published (`FileItemResult.WrongResolution`), whatever the device was set to.
   Play treats location finer than about 3 km² as precise, so the store forms declare a
   published cell as precise location on Play
   ([store-compliance.md](store-compliance.md#decisions-for-discover-and-uploads)).
3. **Crowd rule for every number.** A cell's aggregate and its device list are published only
   when it holds at least three publishing devices. With fewer, the devices count only toward
   the parent. A parent is published only when the devices it holds outside its published
   children number zero or at least three, so a sibling cannot be subtracted from the parent
   to recover one device.
4. **Time.** Public values are hourly means, published at least one hour after the hour ends.
   No live or minute values ever leave the owner's phone through this feature.
5. **Rounding.** Values are rounded to the instrument's real precision from the dictionary (for
   example PM to 1 µg/m³, temperature to 0.5 °C, humidity to 1 percent).
6. **Outdoor only.** A device must be marked outdoor to publish. The indoor or outdoor choice
   defaults to indoor. Indoor devices never appear in public data (Netatmo and
   Sensor.Community do the same).
7. **Device identity, not user identity.** No accounts, no sign-in
   and no passkey at app start. Passkeys need a relying party server and are an account in
   store terms, which brings sign-in screens and in-app account deletion for no gain here.
   Instead, turning sharing on makes a fresh P-256 key pair for that device in the Android
   Keystore or the iOS Keychain (Secure Enclave where available). The private key never leaves
   the phone and signs each upload. The public ID is a truncated SHA-256 of the public key, and
   the public name is derived from the same hash as two words and a number (for example "Blue
   Heron 41"), so there is no free text and nothing to moderate. Turning sharing on again later
   makes a new key, ID and name. Nothing is derived from the thing UUID, MAC address, serial
   or the owner. The thing UUID, MAC, BLE name, Wi-Fi and LAN token never leave the phone.
   If the firmware later uploads by itself, the key moves to the board through an
   `opensensor-space-firmware` contract change.
8. **Opt in per device, with an open licence.** Reading the feed is anonymous and read-only.
   Uploading is off for every device by default and is turned on only in that device's settings
   ("Share this sensor publicly"), never globally, in onboarding or in pairing. One
   confirmation shows the cell picker, the generated name, what is shared (hourly outdoor
   readings and the area), what never is (exact location, IDs, Wi-Fi, PIN, token), and that
   published data is released under CC BY 4.0 and cannot be taken back.
9. **Stop sharing.** Stored with that device's settings. It takes
   effect from the next UTC day, so the current day's hours still publish and nothing after
   it does. Data already published stays public under its licence. Sharing can be turned on
   again at any time with a new identity (rule 7).

The publisher enforces every rule before a file is written. The phone never receives a
suppressed cell or a lone device, so a modified client cannot reveal one.

Differential privacy noise is not needed for this design. Count suppression, the differencing
guard and hourly coarsening are the practical baseline, and noise would make small cells
misleading. Revisit if public values ever become finer than hourly.

### Network boundary

Beyond BLE and LAN the app makes only anonymous, read-only GET requests, to the public feed
and the basemap. The one exception is [a place with nothing typed](#a-place-with-nothing-typed), whose two requests go to the desk of Walkthru.Earth, the second with the Thing UUID when the person comes back from the page of the desk. Under the same switch it may also GET a
synced file's board template from its footer `template.href`, only an https link on the firmware
template host with no redirect, and only when nothing on the phone resolves that template. The
bytes are kept only when their SHA-256 is the footer desc (`TemplateHrefs`, see
`history-pipeline.md`). No cookies, accounts or analytics, and no identifier but that one. A Settings switch, "Show
public sensors", turns them all off. It is on by default,
so a first open reads the feed and the basemap. When a damaged settings file had to be replaced, it
stays off until the person turns it on (`createSettingsDataStore`). No request leaves before the saved switch is read.
When it is off, Discover shows no public reading, says "Public sensors are off, so the map uses no
internet" and offers a button that turns the switch on. When the network fails, Discover shows the last kept
index and its cells from the block cache, labelled cached with its age, and with nothing kept it
shows the failed load with Retry. Own pins, their readings and Live read only the phone. Both apps
pass the phone's sources as `DiscoverPorts` to one `followPhone` in `:feature:discover`. Pairing
and sync never need the network. `AGENTS.md` records this boundary.

### Public feed

Discover reads one feed, `OpenAqAggregatesFeed` (the OpenAQ aggregates on source.coop, below),
through the `PublicFeed` port and the repository's own Parquet reader. It carries H3 cells and no
geometry, and mirrors the website's `/indices` explorer layout, one plain Parquet file per H3
resolution. No build bundles a cells file. `:app:checkNoCellsFeedShipped` checks the release assets
in `verify`, and `tools/check_no_cells_feed.py` scans the built apps in CI.

The opensensor feed is not built. No publisher, ingest endpoint, device list file or per-device
series file exists. When it lands it is static files on
source.coop with no server for reading, written by a publisher outside this repo that applies
the privacy rules above. Uploads are
signed and go hourly to an ingest endpoint the publisher owns, which checks each signature against
the device's registered public key and keeps raw rows private until the hourly run aggregates them.

**Stations of the network, only the reader.** `PublicStations` in `:core:publicfeed` reads one file,
`stations.json`, which the [registry](https://github.com/walkthru-earth/opensensor-registry) is to write once a day beside its
`catalog.json` in the public store. No screen uses it and no app builds one, so nothing is requested. The file is not there yet.

```json
{"version": 1, "generated": "2027-01-02T09:39:00Z", "license": "CC-BY-4.0", "stations": [
  {"id": "00000000-0000-4000-8000-000000000001", "name": "Roof", "entry": true, "cell": "8828308281fffff", "placement": "outdoor",
   "seen": "2027-01-02T09:30:00Z", "column": "pm25_ug_m3", "value": 13.7, "from": "2027-01-02T09:15:00Z", "to": "2027-01-02T09:30:00Z"}]}
```

It lists single stations with their newest file, unlike the OpenAQ areas and privacy rules 3 to 6, because every row of such a station is
public already by the yes of its owner to a public place under CC BY 4.0.

| Field | What the registry writes | What the app does otherwise |
| --- | --- | --- |
| `version` | `1` | Uses no other version and keeps its last good copy. An app that is out never learns a new one, so a new form needs a new file name, or both files for a while |
| `generated` | When the file was made | More than a day after the clock of the phone, the whole file is not used |
| `license` | Exactly `CC-BY-4.0` | The whole file is not used |
| `stations` | Only stations set to Fixed with a known cell. **An empty list is valid and empties the map**, so a run that could not read the store writes no file | A file with lines of which none is right is not used |
| `id` | The Thing UUID, once in the file | The first line with it counts. Without a right one the line is left out |
| `entry` | `true` or `false`, whether a maintainer accepted the station. Not the path or null that `index.json` has under this word | Missing is false. A path or null leaves the line out |
| `name` | The accepted name, on one line | Counts only with `entry` true, and is cut at 200. Without a name to see the app uses a neutral one |
| `cell` | The 15 hex digits of the resolution 8 cell, without the `H3-` of `grid_code` in `index.json`. There is no other place in the file | The line is left out |
| `placement` | `indoor` or `outdoor`, as the owner said, or null when that is not known. Null for every station until boards can say it | Missing, null or any other word is not known. It never costs the line |
| `seen` | The end of the last file | Missing, or more than 1 hour after `generated`, the line is left out |
| `column` | The `opensensor:primary` of the Collection, such as `pm25_ug_m3`. Its unit is the one of that column there. PM2.5 is what the sensor reports, with no correction | Without it there is no value |
| `value` | The mean of `column` over the newest file, a number, only of rows that its `opensensor:valid_when` allows | Without it there is no value. Any other type leaves the line out |
| `from`, `to` | Start and end of that file | Without both, or with `to` more than 1 hour after `generated`, there is no value |

- Times are ISO 8601 in UTC with `Z`. `column`, `value`, `from` and `to` are left out together when the newest file did not pass the checks.
  The values are as old as the daily run, so a screen always says their time.
- The phone reads at most 1 MB, about 4,400 stations, at most once an hour and with `If-None-Match`. The last good copy answers without
  internet and for a file that cannot be used. A 404 means that there is no list, and the copy on the phone goes too. A 403 does not.

### Cloud upload from the board

The board, not the phone, uploads its own files (firmware
decision record 0006 and the upload target section of `ble-sync-protocol.md`). An owner with object storage uses
their own. An owner without it can ask Walkthru.Earth for a place on source.coop, and what is there is public under
CC BY 4.0 (owner decision, 2026-12-28). The phone only sets
the target, from the **Cloud upload** card of that device's settings, shown when page 8 answers. The card leads to two pages,
*Share with everybody* and the storage of the owner ([screens.md](screens.md#share-with-everybody)).
It is off by default. `up.on=1` is sent only after a confirmation that lists what the board
uploads (every row, the H3 res 8 cell, the Thing ID, the footer with the device ID, the
sensor serial and the owner fields), says that files of a moving sensor hold a dated track of areas,
states CC BY 4.0 and says that anyone can see files in a public bucket and that they cannot be taken back. For a place of Walkthru.Earth it says that source.coop hosts the files and Walkthru.Earth runs the place, that anyone
may use them, that indoor readings can show when people are home, that everyone who lives or works there must know and agree, that files made while Moving are taken only after a yes of Walkthru.Earth, and that copies
cannot be called back (`upload_on_consent_hosted`).

**A moving sensor at a place of Walkthru.Earth** needs a second yes (owner decision, 2027-01-01). The notice says what the
trips show, that the site name, organisation, link and description of the sensor become public next to them (the board writes
them into its Collection as title, description and producer) and so do the sensor serial number and the deployment ID, which stand in the footer of each file for good, that they can be changed first, that trips can show who somebody is without a name, that the trips cannot be taken back, that CC BY 4.0 allows any use and that everyone who travels with the sensor must agree.
It promises no hiding of a home area. It shows on the tap on Moving, and after the consent of each turn on and *Try again now* of a
sensor that page 1, read again at that tap, says is Moving. A target the app cannot recognise counts the same. When page 1 or the target cannot be read nothing is sent ([the rule for Moving](device-location.md#mobility-and-gnss)).
On *Try again now* upload is on already, so the main button is *Leave it as it is* and a line says how to turn upload off. Another phone can still
set the sensor to Moving between that read and the request. The app does not know whether Walkthru.Earth said yes, so it only
says to ask first. A test upload holds no location and shows no such notice.

**The app sends nothing that starts an upload or a test at a place of Walkthru.Earth before the owner said yes to that
place.** Two rules in `DeviceUploadController` hold this for every path of the app. They say nothing about a board that was
turned on by a command line or another app.

- **One gate.** Turning upload on, *Test upload* and *Try again now* all go through `begin`. It reads the target again, as
  another phone or the command line may have moved it, and asks with the words for that target
  (`DeviceConfigDialog.UploadConsent`). A yes counts for that target only, so the confirm reads once more and asks again when
  the target is another one. Before the request goes, `gen` of page 8 must still be the one it read, and a lost answer for it
  is asked for once more. A read that fails sends nothing. The owner's own storage is asked about only for turning on. A
  target with a kind, address, bucket or host value that the app cannot read could be such a place, so it asks too and says
  so (`placeKnown`).
- **A commit there always turns upload off.** A commit leaves `up.on` as it was, so one that names such a place carries
  `up.on=0` in the same request, whatever the last read said, also for a change of values at the same place. The board keeps
  no word on what its owner agreed to, so the owner confirms again. *Turn off never overwrite* commits every value again, so
  it reads first and sends nothing when the target is another one. The board runs a test that waits for a running upload at
  the target it holds when the test starts. So such a save reads page 11 first, and sends nothing while a test runs or waits,
  or when page 11 does not say (`TEST_WAITS`, `TEST_UNKNOWN`).

**The gap.** The board has no request that says "only for this target". A commit of another phone or a command line can land
between the last read and the request, about one round trip. A test then writes its two small files at the new place, and a
retry sends the files that wait if upload is on there. A test that another phone starts between the read of page 11 and the
commit can run at the new place too. Only the firmware can close this.

A turn on is checked after it. The app reads the target back, in up to three tries.

- **Another target.** The app turns upload off, whoever owns the storage, and says so (`OFF_AGAIN`). Files can go up until
  then. When the turn off fails as well, the card says that upload may be on (`MAY_BE_ON`), its switch still turns it off,
  and the next good read tries again.
- **No answer, at the owner's own storage.** Upload stays on, as another target is unlikely and a sync can hold the link for
  longer than the tries. The card says that it is not confirmed (`ON_NOT_CONFIRMED`), and the next good read checks it.
- **No answer, at a place of Walkthru.Earth or one the app cannot recognise.** As for another target.

The check stays open for 5 minutes at most, over a dropped link too, for the same sensor and only in memory, so not after the
screen or the app is gone. A start and *Turn off never overwrite* settle it with the target they read. When that is another
one, a start turns upload off and does nothing else, and *Turn off never overwrite* sends nothing. A save whose read back was
lost while the check is open leaves it open, so the next good read turns upload off and the owner turns it on again.

`UploadPreset.atWalkthru` knows such a place by an endpoint or host link under `opensensor.space`, `walkthru.earth` or
`walkthru-earth.workers.dev`, by the bucket `walkthru-earth` read at source.coop, by the source.coop account, by a host link in
that account or by the host name Walkthru.Earth of older targets. The host name Source Cooperative alone says nothing, since an
owner with an account of their own there may give it. So values typed by hand count too. *Forget storage* sends `up.forget=1` after its own confirmation and tells the owner to
revoke the key at the provider.

The board uploads its files even when it cannot publish the Thing Collection beside them, and then
people who find the files see no license, no units and dead links. Page 11 `collection` says why.
Before the confirmation the switch reads page 11 again (`DeviceUploadController.begin`).
For any value but `ok`, a missing one, one this app does not know and a failed read included, the app
names what is missing and offers to fill in the owner details or to upload anyway (`CollectionGap`).
It never blocks the owner from their own data. Upload anyway still goes through the confirmation
above. Upload that is already on stays on, and the card shows the same reason
(`DeviceUploadState.gapWhileOn`). The app drops an old `collection` answer when the read after a check
or a save fails, and then says it could not find out. A new link closes both questions.
Once the board asked for the original data link, the open storage form keeps that field at every level.
Page 11 `err` `io` means a file the board could not read or too little memory to start the upload. The
card words it as both, and says the sensor tries again by itself while `state` is `backoff`. It does not
say that the sensor keeps recording, as page 11 does not tell.
Page 11 `taken` counts names the store already holds. The board reads only that a name is taken and compares
no size, checksum or ETag, so the files there can be the same or others. A change of the target starts a new
record on the board, which then offers its whole card again, and each file the store has counts in `taken`. The
board leaves those files as they are and keeps its own on the card. Above 0 the card says how many files that
is, that nothing was written over them, when that is normal and that the files are still on the card. Nothing
tells the app that a file differs, so this is a neutral note (`InfoNote`) and there is no warning for that.
Page 11 `refused` counts files the store never accepts because of what is in them or their date. The store says so with HTTP
status 400 and the code `ObjectNotAccepted`, both exactly ("Refused files" in the
[profile](https://github.com/walkthru-earth/stac-opensensor)). The board goes on with the next file, keeps the refused one and does
not offer it to that store again by itself. Above 0 the card warns with the number. *Got it* turns the
warning into a note, and it warns again when the number grows above the confirmed one. The phone keeps that number for each sensor
(`RefusedConfirmations`), and a lower number from the board replaces it. *Offer them once more* sends `up.retry`, through the
same questions as *Try again now*. The number then falls to 0 and grows with each file that is refused again. Firmware v0.1.0 sends no `refused` and stops at
such a file, and then the card shows the last problem in words.

Page 11 `wait_until` is there while files wait for a day that the store named, with no error (HTTP 429 with the code `ObjectTooEarly`,
"Files that come too early" in the firmware contract). At `idle` the card then says until when the newer files wait, in the time zone of the
phone, and that nothing is wrong, in place of *Up to date*. At `uploading` older files still go, so it is a note below. It is never a warning. The app reads
the key only with these two states, no `err` and a `queued` that is not 0, so it hides no problem. A time more than 5 minutes over or more
than 4 days away on the clock of the phone is not shown, as the board never waits that long. The card then goes on reading. Firmware up to v0.2.0 never sends it, and the card stays as it was.
The store took nothing then, so such a wait ties the sensor to no store (`StoreKeeper`).

**Following an upload.** The board pushes nothing about its uploader, so an open Cloud upload card reads page 11
again (`DeviceUploadController.follow`). It does so only while the card is on the screen and the state still moves by
itself (`DeviceUploadState.moves`), which is `uploading`, `backoff` and the three `wait_` states. `state` decides and not
`queued`, which can be 0 while the board still works. At `idle`, `stopped`, `no_target` and `off` nothing is read,
but at `idle` with a `wait_until` the card is read once more after that time, and sooner when a save brought another status. The
board can show the old state for a moment after a turn on or a retry. The app then reads until 3 answers still show
the old state, or until 10 tries when the board gives no answer. The first read comes after 5 seconds, the pause doubles up to 30 seconds, and in `backoff` it reaches to the next
try. A read waits while a sync, a command, a save or a test uses the link (`DeviceConfigSource.peekUploadStatus`). It
takes no command slot on Android, shows nothing as busy, and a read that fails says nothing. An answer that a tap, a
new link or another read overtook is dropped.

**Keys.** The owner types the access key, secret, `sck_` key or SAS into the card.

- The card keeps it in memory only and hands it to `DeviceUploadController` on Save, which sends it
  to the board and drops it when the plan ends. It is never stored, synced, logged, copied or read back, and the
  field has no reveal, so a key is always masked.
- A Save the phone stops on a field problem or a missing pairing keeps the typed keys, so the owner fixes
  that field only. Another kind, flavour or endpoint asks for every key again, as a key belongs to one
  provider.
- While a key field shows, Android blocks captures with `FLAG_SECURE`. iOS covers the app switcher
  snapshot and keeps the mask on while the screen is recorded or mirrored. It cannot block a still
  screenshot, which then shows the masked field.
- A request carrying a key goes only over a bonded Bluetooth link in pairing mode random or fixed.
  `DeviceSession.setConfig` refuses it on any other pipe (`SecretNeedsBluetoothException`). Every other
  `up.` key may go over LAN.

**One plan, one link.** The board binds a draft to the link that opened it. So a plan holds one link from
its first request to its commit or discard (`DeviceConfigSource.onUploadLink`), the Bluetooth link alone when
it carries a key. Before each request the plan checks that a new request would still take that link
(`boundUploadLink`). When the link closed, or another one opened that a new request would take first, the
plan sends nothing on any other link, discards its draft on the held link as best effort, shows *not
confirmed* and reads the pages again.

**A request with no answer** on a link still held may be a lost reply, or a board that dropped the draft
when the phone turned its response notifications off and on (firmware `ble-sync-protocol.md`, Upload target
rules, #403). The phone cannot tell them apart and handles both alike.

- Each plan reads `gen` of page 8 before its first request and again after the lost answer. When the commit
  had left and `gen` moved, a commit landed and nothing goes again. The card says saved only when the target
  it reads back holds every value the plan sent that the pages show, the CA by `ca_sha256`
  (`UploadTarget.holds`). A moved `gen` with another target shows *not confirmed*.
- Otherwise the plan discards what may be left of its draft and sends every request again from the first,
  keys included, once and on the same link, a plan with a key only while that link is still bonded Bluetooth
  in pairing mode random or fixed. A commit that changes nothing keeps `gen`, so this may store the same
  values twice, which is harmless.
- When page 8 cannot be read, the link changed, or the resend gets no answer either, the card shows *not
  confirmed*.
- One low risk stays. The keys are never read back. When another client commits the same visible fields over
  LAN or serial within the seconds of the lost answer, its draft keeps the stored keys, and the card can say
  saved while the board holds the earlier ones.

**Dropped keys.** When a commit from a link that may not carry keys changes the endpoint of a generic S3
target, the board erases its key id and secret (firmware #284). Page 8 then reads `complete` 0 with
`key_id_set` and `secret_set` 0, so the card says the keys were dropped, offers no *Keep stored* and Save asks
for both. Until then the board refuses a commit that keeps the keys with `ERROR` 12 `up.s3.key_id`. When that
comes for a key the request did not carry, the card reads the pages again and shows the same words
(`DeviceUploadResult.KEYS_NEEDED`), per key. The endpoint counts as changed when its text differs at all,
scheme, case, port or path, as on the board, so the form asks for the keys before such a Save. `up.on` always
goes alone, never in the request that drops the keys.

**CA.** A pasted CA is one or two PEM `CERTIFICATE` blocks. `UploadRules.caPem` and
`UploadRules.pemBodyBytes` apply the board's own whitespace and line end rules (firmware #285), so the phone
refuses what the board would.

Each preset links to its section of the firmware's `upload-providers.md`, which shows how to make a key
scoped to one Thing prefix. The preset *Hosted by source.coop via Walkthru.Earth* links to `docs/hosting.md` of
walkthru-earth/opensensor-registry instead. All hosted Things share a store on source.coop, each with its own
`thing=<uuid>/` folder, and upload through a gateway that Walkthru.Earth runs. There are two of them, see
[the two stores](#the-two-stores). The preset fills in the values that
`boardSettings` in that repository's `scripts/lib/hosting.mjs` lists (`UploadPreset.hostedDraft`). The address of the
gateway, the folder in the store and the address of the desk stand in `HostedPlace`, once for each store. The
host is Source Cooperative with the page of the product there, since it holds the files. The
source URL is the page of the owner, or the row of the Thing in the registry. The store for tests has no such rows, so there it is the page about it.

- **Needs `up.public_endpoint`.** The gateway only takes uploads. People read at source.coop, and the Collection must name
  that address. Firmware that does not know the key has no `public_endpoint` on page 9, and then the preset is off and says
  that the sensor needs an update. The app never sends the key to such a board (`UploadProblem.NEEDS_UPDATE`).
- **Moving sensors.** The gateway takes files made while the sensor was set to Moving only after Walkthru.Earth said yes for that
  Thing, and only files from that time on. A sensor with no GNSS receiver would send files without a location, so the preset is off
  for it while it is set to Moving, and Save is too for the same address typed by hand. The order matters. Ask first, and set the sensor to Moving only when the yes is active at the gateway. It
  compares the start of the quarter hour in the file name with the time of the yes, so a file that began before is refused. Firmware
  that knows `ObjectNotAccepted` steps over a refused file and does not offer it again by itself. Firmware v0.1.0 stops at it and offers it again first, also
  after a change back to Fixed. This follows from the contract and the firmware source and was not tested on a board. A gateway
  that does not know such a yes refuses every one of these files with `MovingThing`, and the card says that in words.
- **Keys.** The access key ID is the Thing UUID and is not secret. The app sends it with the secret, which the owner types.
  A key opens the folder of one Thing only. So a change to or from this preset always asks for the key again, also at the
  same endpoint (`DeviceUploadState.storedForForm`).
- **Never overwrite** stays on. The gateway takes no data file without that header.

#### The two stores

| | Public network | For tests |
| --- | --- | --- |
| In the code | `HostedPlace.PRODUCTION` | `HostedPlace.DEVELOPMENT` |
| Product at source.coop | [`opensensor-space`](https://source.coop/walkthru-earth/opensensor-space) | [`opensensor-space-dev`](https://source.coop/walkthru-earth/opensensor-space-dev) |
| Folder | `dev/` | `dev/` |
| Takes the uploads | `upload.opensensor.space` | `upload-dev.opensensor.space` |
| Page for a place | `place.opensensor.space` | `place-dev.opensensor.space` |

The values are those of the table "The places" in `docs/desk.md` of walkthru-earth/opensensor-registry, and `PlacesPinTest` compares them
with a copy of it. Never mix the two columns. When the registry changes one, change the copy and `HostedPlace` together. The folder of the public network
becomes `things/` later, and that needs a release of the app.

- **One choice.** At the Developer level the form and [the button](#a-place-with-nothing-typed) have a list with both stores, in every build.
  The public network is preselected, and everything else follows from the choice. Other levels are not asked. Each level sees a note while the
  store for tests is the one, that its files are public too and can go at any time.
- **Never both.** A sensor ID is never in both stores, as
  [`docs/environments.md`](https://github.com/walkthru-earth/opensensor-registry/blob/main/docs/environments.md) says. So the list opens only after the target and page 11 were
  read, and a sensor that sent a file to a store stays there (`StoreChoice.used`). The list is off then and the card says why. Only a
  [factory reset](https://github.com/walkthru-earth/opensensor-space-firmware/blob/main/docs/shared/security-hardening.md#factory-reset) over
  the USB port helps, which gives a new ID. Values of the other store typed by hand are not saved either, and nothing switches by itself. Before its
  first file a sensor can still change, on purpose. The card says that Save moves it, and Save reads page 11 once more.
- **What the phone remembers.** The store that a sensor belongs to, in the encrypted store beside the receipts (`PlaceReceipts.used`). It is
  written when page 11 shows a file or a good test, which writes files too, that surely went to that store. Removing the sensor from the app deletes it, and so does a new UUID of the board.
- **What counts as sent** (`StoreKeeper.watch`). The way out is a factory reset, so in doubt nothing counts and a file can go unseen.

  | On page 11 | It counts | It does not count |
  | --- | --- | --- |
  | `last_ok` | When it is later than it was once `state` said `off` after the commit | What was there at the first look or before the commit. A file that was on its way at the commit, which the board ends first and shows only then. On a phone that saw no `off` after the commit, the first later file |
  | `test` | A good one with a later time, as no commit for a store goes out while a test runs | One that was there at the first look, and a failed one |
  | `taken` above 0 | While upload is on and `state` is not `off`, after the `off` above. It stays after a restart of the board, when `last_ok` is empty | Right after a turn on, when page 11 still has the number of the target before |

  The phone keeps `last_ok` and the time of the last good test from that `off` in the same place (`PlaceReceipts.mark`), so this also holds after the screen or the app was closed. It keeps
  `gen` of page 8 with them, which rises with each commit. After a commit of another phone they say nothing, as a file can have gone to the other store meanwhile.
  Page 11 has no `gen`, and another phone can set up the other store while a card is open here. So right before the app ties a sensor to a store it reads `gen` once more, after page 11
  (`DeviceConfigSource.peekUploadGen`). When it is another one, or cannot be read, nothing counts. A commit of its own in between is allowed for.
- **Said before.** The questions before a test, a turn on and a retry say that the sensor then belongs to that store and that only a factory reset changes it.
- **A target of the other store.** Another phone, which does not know where a sensor belongs, can still set it up for the other store. This phone then starts no
  upload, no test and no retry there, and the card says so and how to go back (`DeviceConfigUiState.storedAtOtherStore`). Turning upload off always works.
- **Leaving the store for tests below Developer.** There is no list there. *Forget storage* and a new setup give the public network, as long as no file went up, and the card says it.
- **What nobody checks.** Another phone does not know what this one saw, and neither does this one after the app was installed anew. The page and the state of a desk do not know it either. Only the request for
  the key does, once both desks look at both sides, and its 403 never says why. So after a 403 the card says that the sensor may have a place already, here or in the other store.
- **Not reached.** When the board says `dns` at the store for tests, the card names that store and says that the files stay on the sensor. While its desk is closed or gives no answer, the button says so
  (`PlaceStep.TESTS_CLOSED`). For the public network it stays silent.

#### A place with nothing typed

On in the code (`OFFERS_HOSTED_PLACE`), and a person sees it only while the desk is open. With the constant off the app asks nothing
of this and shows nothing of it. `PolicyHostsTest` ties the constant to the sentences of the privacy policy.
The words and buttons of each state are in `PlaceBlock`, see [the card](screens.md#cloud-upload-card).

A person with a sensor set to Fixed and no store of their own gets a place at the store of Walkthru.Earth from the app alone.
The server side is the desk of walkthru-earth/opensensor-registry, and the part "What the app does" of its
[`docs/desk.md`](https://github.com/walkthru-earth/opensensor-registry/blob/main/docs/desk.md) is the contract. The typed key stays for people who have one, also while "Show public sensors" is off, as the form asks the internet for nothing.

| Step | What the app does | Where |
| --- | --- | --- |
| 1 | It makes a receipt, 32 secure random bytes, and keeps it in the encrypted store of the phone before anything else | `PlaceReceipts`, `PlaceVault` |
| 2 | It opens the page of the desk in the browser. The link has a SHA-256 over the UUID and the receipt, and the last four characters of the UUID, which the app shows too | `HostedPlace.page` |
| 3 | When the person comes back, or by a tap, it asks the desk for the key with the UUID and the receipt. It cannot know whether there was a yes, so it asks without one too. The answer says for which place the key is, and only one for a fixed place goes on | `PlaceDesk.key`, `PlaceKey.of` |
| 4 | It turns upload off, sends the place with the key over paired Bluetooth, reads it back and turns upload on | `DeviceUploadController.givePlace` |
| 5 | It marks the try as done when page 11 shows the first file after step 4, and keeps the receipt. It deletes the receipt when the person removes the sensor from the app or the board has a new UUID | `HostedPlaceController`, `PlaceReceipts.forget` |

- **When it shows.** Page 1 says Fixed and has a cell, page 9 has `public_endpoint`, and the board has no target, or this phone has
  an unfinished try there. A store of the owner that lost its keys is still theirs, so it gets no button. The card asks
  `GET /v1/state` once when it opens for such a sensor, with nothing in the request, and only while "Show public sensors" is on.
  While the desk is closed, or gives no answer, the page *Share with everybody* says so and offers no button (`HostedPlaceState.shut`). Somebody who started goes on whatever the desk says
  about itself, so then it is not asked.
- **The name first.** A sensor with no Organisation comes on no list, so the page asks for that name before it offers the page of the desk, and only
  the name goes to the board then (`DeviceConfigController.savePublicName`). Somebody who is further on the way is not asked.
- **Public or not yet.** The app says *Your sensor is public* only once this phone saw that a file or a good test went to that store (`StoreChoice.used`). The
  link leads to the public list, which is made once a day, and shows only when page 11 says `collection` `ok` at the public network.
- **The yes.** The desk gives the key only after a yes on its page, whose notice says what the question of the app says. So the
  key counts as the yes, for exactly the target that was just set. When the board reads back as another one, upload stays
  off and the normal question comes.
- **A key only for a board that can take it.** The desk gives it once. So the app asks for it only while the link is paired
  Bluetooth, and waits up to 10 seconds for a link that comes back after the browser.
- **A key for one sensor only.** The app looks at the Thing UUID of the link again right before each request that sets the place, and stops when
  it is another one. A new UUID on a link that stays ready also counts as a new sensor, so everything is read again.
- **The receipt stays.** Only it shows later that this phone got the place, which a fixed sensor that [starts to move](#public-trips-with-nothing-typed) needs.
- **The same receipt for each new try.** The app can be killed at any moment. With another receipt the desk gives no key
  for a day, so a store that cannot be read makes no new one.
- **What is where.** The key is in memory from the answer until the board has it. The receipt is in the encrypted store and in
  the request of step 3. On an iPhone it stays when the app is deleted, as iOS keeps the Keychain, and the first start of a new install
  takes it away (`VaultOfThisInstall`). Neither is in a state of a screen, a message or an exception, and no class prints one. An
  error of the network or the store is dropped where it happens, since its text can hold one.
- **When the page comes back.** Each new key ends the one before, so the app offers the page only when the board needs a key (`PlaceVisits`, by
  "When the app offers the page again" in the contract). A visit begins when the phone could open the page. The same link may open again for an
  hour, and the next visit is offered 24 hours after the last one began, or at once when the clock of the phone was set back. The app asks the desk
  for its state first. From the third visit on that brought no file the card also names hi@walkthru.earth. The times and the count lie with the receipt.
  A card that stays open offers the page by itself when the next visit is due, and asks the desk once then, or once the link is back when Bluetooth was lost at that moment.
  Until then it keeps what the desk said, and asks anew only for another store. A card that opens always asks anew.
- **Which store.** The one chosen on the card, in every build ([the two stores](#the-two-stores)). Each has a receipt of its own, so a try
  at the store for tests goes on there after the app was killed. The choice waits while a key may be on its way.

| What breaks | What the app does |
| --- | --- |
| No network, or no answer | It asks again after 5, 15, 45, 120 and 300 seconds, and then by a tap |
| Too many requests from this network | The same, with a minute at least between two |
| The page was closed half way | The desk says `refused`. The same page can be opened again for an hour, and then a day after it was opened first |
| The answer got lost after the key was made | The same. The next yes gives a new key and the old one ends |
| The key ended before the first file | The card says so, and from when on the page can bring the next key. That is a day after the visit that brought the old one |
| The key ended after the first file | The card offers nothing and names hi@walkthru.earth |
| Bluetooth was lost before the board had the key | The key stays in memory and goes by a tap once the link is back. When the app is gone too, the page gives a new one, under the same rule |
| The places of the day are given | The card says so and has no button, and that new ones come after midnight UTC. The page says it to somebody who started, and the same receipt works on the next day |
| The storage was forgotten after the first file | The receipt says that a file was sent, also after a restart of the board, when page 11 does not say it any more. The desk has no second key then, so the card shows no button and names hi@walkthru.earth |
| The sensor has a place or is public already | The desk says `refused` and never why, so the sentence covers this too, for both stores |
| The key came by a yes on the page for trips | No board gets it and upload stays off. The same page can be opened again for an hour, and then a day after it was opened first. A yes there brings the next key |
| The app was killed | The next time the card opens it goes on with the same receipt |

#### Public trips with nothing typed

On in the code (`OFFERS_TRIPS`). With the constant off the app asks nothing about trips and shows nothing of it. `PolicyHostsTest` ties it to the
sentences of the privacy policy. It is for the store for tests alone, as only that desk has a
page for trips (`HostedPlace.takesTrips`), and that store can be chosen only at the Developer level.

The contract is "A sensor that moves" in [`docs/desk.md`](https://github.com/walkthru-earth/opensensor-registry/blob/main/docs/desk.md)
of walkthru-earth/opensensor-registry. `TripsController` follows it, and `TripsBlock` has the words. One way runs at a time, this one or the one for a fixed sensor.

| | A sensor with no place | A sensor with its place from this phone |
| --- | --- | --- |
| Receipt | A new one, or the one that is there | The one that is there. Without it the card says that another phone did it |
| Key | By the same yes. Upload stays off | None. The board keeps its key |
| Turn upload on | With the tap that sets the sensor to Moving. When it did not come on, or was on and off again since, by a tap of its own | Only by a tap that says so. Else upload stays as the person left it |

- **When it shows.** The desk says `open` for `moving`, page 1 has a GNSS receiver, page 9 has `public_endpoint`, and the board has no
  target or the one of this store. The firmware has to wait for the day that the store names, which INFO tells by the image of the board
  (`TripsFirmware`). For an older one the card asks for an update first.
- **The yes.** The page has a notice of its own. The app writes no second one and opens no second question, as that yes is for exactly the
  target that the board holds. The app reads it again right before it sets Moving.
- **The time.** `POST /v1/moving` says from when on trips count, and the same again each time. The app keeps it with the receipt to show it.
  Each tap on *Set to Moving now* asks again, as the answer of the desk counts more.
- **The clock.** The phone has to be within 2 minutes of the header `date` of that answer, and then it sets the clock of the board. A file has the time
  of the board in its name.
- **The note of the phone** (`TripsNote`) has the time, whether the page is open, whether the sensor was on Moving with a yes, and whether the key came by this
  way with its upload still to be turned on. It is written before each of these steps goes on, so the app can end at any moment. What the board says counts more.
- **The words follow the switch.** Moving with upload off says that no trip goes up and has *Turn upload on*. That is also what a sensor shows that was on
  Moving before the yes. When the link ends with that tap nobody knows whether the board took it, so the card names the link alone until the board is read again. When the time is still ahead, as after a second yes, the card says from when on trips count.
- **Never by itself.** The button waits until 15 minutes after that time, as a Fixed sensor writes the place where it stood into its file of 15 minutes. Only a tap sets the sensor to Moving.
- **The desk says no**, to the key or to the time. It never says why, so the card does what [the page for a fixed place](#a-place-with-nothing-typed) does (`PlaceVisits`).
  The same page opens again for an hour, and the next visit comes a day after the last one began. The page for trips has a day of its own, and both pages
  have one count for the sentence with hi@walkthru.earth. While a time is known and the board has its key there is no page.
  When the desk is full or closed on that day, a person who opened the page before still gets *I said yes, go on*, as the desk can have a time that the phone never kept.
- **Not now** ends it quietly. Nothing of trips shows after the hour until the next visit is due. One whose yes ended hears that alone, with the time of the next page.
- **Only a fixed place instead.** A person with a yes that has a time can still want the sensor Fixed from now on, with no trips. While the board needs a key, is set to Fixed and no file
  went up, the card has that button, and it shows the way to [a fixed place](#a-place-with-nothing-typed) in place of this one. That card says before its page opens that the key ends
  the yes. The note stays until the desk gave that key, and *Back to public trips* leads back until then. On Moving the card for trips comes back by itself.
  *Not now* does the same for a person who opened the page again after a time was known, as that yes can still count (`TripsNote.known`).
  After *Not now* with no time ever heard the card of the fixed place says what its key ends too, as there can be a yes that the app never picked up.
  A board that has its key needs no page for that, only the switch.
- **For which place a key is.** The desk gives a key for the last yes, on whichever page that was, and says which with `for` (`PlaceKey.of`).

  | `for` | On the way to a fixed place | On the way to trips |
  | --- | --- | --- |
  | `fixed` | The board gets it. The yes for trips has ended, so its note goes | The board gets it too, with upload off. No yes for trips runs, so its page opens again, for an hour and then a day after it was opened first. A yes there brings the time and needs no other key |
  | `trips` | No board gets it and upload stays off, as trips that wait on the card would become public. The note stays, and the card asks for the yes on the page of the fixed place, which brings the next key | The board gets it, and the app asks for the time |
  | Not there, or another word | At the store for tests the app asks for the time. A no is as `fixed`, a time as `trips`, and with no answer the key waits in memory and the app asks again. The public network has no page for trips, so it goes on at once | As `trips` |
- **An error of the gateway** (`server` on page 11) means that the key is still good and a maintainer may hold the sensor, so the card says that it waits, and no page shows.
- **A key that has ended** shows as that and not as a yes. Before the first file the page for trips brings the next one, by the same rule. Upload is then off again
  until the tap. After a file no page comes back and the card names hi@walkthru.earth. A phone with no receipt says that another one set the sensor up.
- **Files that the store refused.** With a yes the card says so as a plain note with no number and no warning, as files made while Moving before its time are among them. When their number on page 11 goes up the app asks the desk once, on Moving and on Fixed, and a no means that the yes has ended. An error of the gateway makes one such question too, as a hold refuses no file.
- **To stop.** The card says that turning upload off stops it, and that Fixed alone does not, as trips on the card still go up. The app cannot end a yes.
- **Nothing in a log** says that a sensor moves or from when on.

A person who opened the page for a fixed place and did not go on keeps seeing that way, as the same receipt serves both. The one for trips shows once that place is set up, or while the sensor is on Moving.

### Reading the feed on the phone

1. The camera rests for 400 ms. Resolution is `round(zoom * 0.8)`, clamped to 2 to 7, as on the
   website, then the nearest one the feed lists. Deeper zoom keeps showing resolution 7.
2. The viewport is covered with H3 cells at that resolution, coarsening until the cover is at
   most 1,024 cells, then turned into merged INT64 descendant ranges (pure bit arithmetic on the
   index, in `commonMain`).
3. The first view at a resolution reads that resolution's cells file whole, since it has one row group
   and no page index. `OpenAqAggregatesFeed` keeps the daily rows of the 7 days ending at the feed's
   date in memory, every property at once, for at most 4 resolutions and 4 MB.
4. A pan, the other window and a cell tap filter those rows, with no further request until the feed
   publishes a new generation.

Each file read goes through `CachedRangeSource` and the disk `BlockCache` (#94), so a second open of
a view reads cached blocks with no request. Android `DiscoverViewModel` and iOS `AppRoot` each build one
feed per process, over `OkHttpRangeEngine` and `UrlSessionRangeEngine`. The engines send
`Accept-Encoding: identity`, so byte offsets stay true, check `If-Range` against the ETag, so a replaced
file is read again from its new footer, and follow a redirect only on the scheme, host and port first
asked. The browser engine, `FetchRangeEngine`, follows none, because `fetch` does not show where one leads. The reader itself is in [parquet.md](parquet.md).

A feed file must use SNAPPY or LZ4_RAW, not ZSTD. `:core:parquet` reads ZSTD, but app builds already
installed without that decoder refuse it and would show no data. Its columns are flat, in the encodings
[parquet.md](parquet.md) lists as accepted, with min and max statistics.

**Hourly layout, not built.** The opensensor publisher will write one plain file per window, hour and
resolution 2 to 7.

```
cells/window={1h|24h|7d}/date=YYYY-MM-DD/hour=HH/h3_res={r}/data.parquet
```

Columns are `h3_index` (INT64, sorted), `devices` (INT32), `updated` (TIMESTAMP UTC) and flat metric
columns `<property>__n` (INT32) and `__mean`, `__min`, `__max` (DOUBLE), null when the cell does not
measure it. Property IDs, units and families come from the `dictionary` key of the file's key value
metadata. No geometry, no nested columns. `ParquetFeedReader` reads this schema, and prunes row groups by
statistics and pages by the page index. Only the tests have such a file, written with made up numbers by
`tools/discover-fixture/make_hourly_fixture.py` to `core/publicfeed/src/commonTest/fixtures/hourly-cells`.

### The OpenAQ aggregates

The feed is the OpenAQ aggregates collection on source.coop. Its root is
`OpenAqAggregatesFeed.DEFAULT_ROOT`.

- **Discover Collection (#189).** `collection.json` at the root is a STAC Collection read with
  `ThingCollection` from `:core:model` (`DiscoverCollection`). H3 only. One cells asset per
  resolution. Its key names the resolution, `cells_r<n>` as the live feed writes it or `h3_res=<n>`.
  An asset with any other key is a cells asset only when it is Parquet and its href has one
  `h3_res=<n>` path segment, so `annual`, `daily`, `hourly`, `stations` and `manifest` are ignored.
  `<n>` is plain decimal, 0 to 15. A key with another `<n>`, an href segment that names another
  resolution than the key, and every asset of a resolution listed twice are dropped alone. Both key
  forms are read until stac-opensensor#6 fixes one. The href is relative (no `..`, no absolute
  path, no scheme) or an https URL on the same host as the feed root. Any other asset, such as
  cleartext, another host or a local address, is dropped alone and the rest of the Collection
  stands. The weekly `live-key-drift` workflow checks the live Collection with the same rules
  (`tools/check_discover_collection.py`) and fails when the map would have no cells at resolution
  2 to 7. The zoom picks the resolution. A zoom whose resolution has no asset reads the
  nearest listed one, and between two equally near the one nearer 8, so a Collection that lists
  only some resolutions never shows an empty map. `item_assets.data.table:columns` name `<id>__n`,
  `__mean`, `__min` and `__max` per property. The `__mean` column's `title` names the property
  for an id the app does not know, and its `opensensor:scale` is a key of the Collection's
  `opensensor:scales`, the legend's step scale. A listed column without one gets the neutral ramp, and so does one whose
  scale does not parse or breaks a bound (more than 12 steps, or an edge or guideline that is not
  finite or is beyond 1e9), which is dropped alone while the rest of the Collection stands. Only the
  first 64 entries of `opensensor:scales` are read, later ones are dropped the same way. The
  end of `extent.temporal.interval` is `as_of`, `updated` is the generation. `latest()` answers
  `FeedPartition(as_of, 0, updated)`. A resolution without an asset answers an empty table with
  no request, so the controller asks the feed for the nearest listed resolution first.
- `manifest.json` is the fallback when the Collection answers 404 or 403. Any other failure
  throws. It carries `as_of` (`YYYY-MM-DD`, the newest complete PM2.5 day) and `generation`,
  plus fields the phone ignores. `latest()` answers `FeedPartition(as_of, 0, generation)`. A
  manifest feed has no Collection, so it gets the PM2.5 and PM10 WHO scales the app ships
  (`DiscoverCollection.BUNDLED` names the registry's `who-2021-pm25` and `who-2021-pm10`, the same
  edges and colours as `WhoGuidelines`, held by tests, with the registry's step names). Either answer is kept for 5 minutes. Each body that
  parses is also kept, in memory and in the `BlockCache` under an `index-` name for the root, with
  the time it was read. When a later read fails, `snapshot()` answers that kept index with
  `cachedAtEpochMs` set, for 30 seconds before the network is tried again, so a cold offline start
  still finds its partition and the cell blocks read before. With nothing kept the failure
  propagates. A broken body never replaces a kept one.
- `cells/h3_res=<1..9>/data.parquet`, one file per resolution holding every day since 2023,
  written by DuckDB. One row group, SNAPPY, dictionary encoded, min and max statistics, no page
  index, every column optional. Columns `h3_index` INT64, `date` INT32 with the DATE converted
  type (days since 1970-01-01, the thing local day), `devices` INT32 (things, 1 or more, no
  crowd rule, key `crowd_rule = none, public licensed things`), then `<id>__n` INT32 and
  `<id>__mean`, `__min`, `__max` DOUBLE, null when not measured. Rows sort by `h3_index` then
  `date`. Key value metadata `feed = openaq-aggregates`, `window = 1d`, `h3_res`, `generation`
  and `dictionary` (`pm25`, `pm10`, `pm1`, `no2`, `temperature`, `humidity`, `um003`). Only
  complete days (18 or more hours) are present, and data lags OpenAQ by about 72 hours.
- `ParquetFeedReader` reads this daily schema when `updated` is absent and `date` is present.
  Each row keeps its `CellRow.date`, its `updatedEpochMs` is the UTC midnight after that date,
  and an optional day range drops other days before a row is built. A file with
  `updated` is read with the hourly schema.
- `DailyCellFold` turns the daily rows of the 7 days ending at `as_of` into one cell each. 24
  hours takes, per property, the newest day in range that has a mean, as it is. 7 days takes the
  mean of the daily means, the min of the mins, the max of the maxes and the largest daily `n`,
  skipping days without the property. `devices` is the largest daily count among the days used,
  `updated` the end of the newest day used. A property last measured on an older day keeps the end
  of its own newest day in `CellRow.updatedByProperty`, and the sheet freshness and stale styling
  read the shown property's date (`CellRow.updatedEpochMs(property)`). A cell with nothing in range
  is dropped. Null stays null.
- The feed offers the day and 7 days only. Last hour answers an empty table without a request.
  Errors propagate, the screen decides what to show.
- `DiscoverController` holds this feed and asks `snapshot()` on every load (the
  manifest is cached for 5 minutes), keeps the last partition when a later ask fails, and carries
  the snapshot's `cachedAtEpochMs` into the state for the cached label. A cell's
  other windows are read day first, so a failing window never delays the headline. A pan
  rereads a failed window without flipping the sheet back to loading. A pan that picks up a new
  partition reads every window of the selected cell again, and a window read of an older partition
  never lands. A new `generation` under the same `as_of` is a new partition. Tests use a 13 row fixture from
  `tools/discover-fixture/make_openaq_fixture.py` served by a fake HTTP engine, and a STAC fixture
  from the same script with PM2.5 on the WHO scale and a soil property with a title and no scale. The live URL is
  not in the gate.

#### Scales in the feed

`DiscoverCollection.describe` decides the scale of each property in this order.

1. The published Collection lists the property's `__mean` column. Its word stands, for the scale and for
   `opensensor:property`. A column listed without a scale has none and gets the neutral ramp.
2. The Collection does not list it. The label is the title or the dictionary's, and the property and scale come
   from the Collection the app ships (`DiscoverCollection.BUNDLED`). Its scale is used only when the feed's unit is
   the unit of the scale's edges.
3. Neither has a scale. The property keeps the neutral ramp. The app ships scales for PM2.5 and PM10 only.

On 2026-12-24 the live `collection.json` (`as_of` 2026-10-08) lists the cells assets but has no `item_assets` and no
`opensensor:scales`. So PM2.5 and PM10 show the WHO steps and moods by rule 2, in the day and the 7 day view, and
the other metrics are neutral.

**What we do not copy from the website.** The EOX Sentinel-2 cloudless basemap, whose licence
restricts commercial use, and the deck.gl globe view. Some current website datasets also still
store H3 as strings with a geometry column in one large row group. The phone does not read them, since
`ParquetFeedReader` needs an INT64 `h3_index`, and numbers (INT32, INT64, FLOAT or DOUBLE) in every other column it
reads. It refuses any other type from the schema, before the scan.

### Map technology

- **Renderer.** `org.maplibre.compose:maplibre-compose`, pinned as `maplibreCompose` in
  `gradle/libs.versions.toml`. It renders through `maplibre-native-ffi`, MapLibre Native's Rust
  engine, instead of the platform SDKs. The Android runtime holds Vulkan and OpenGL ES, and
  `mapRenderOptions` (`ui/map` `MapEngine.android.kt`) asks for OpenGL ES, since the engine does not
  fall back when a phone's Vulkan driver fails. iOS draws with Metal and
  needs no CocoaPods or SPM, only `-liconv -lobjc` and the system frameworks (CoreFoundation,
  CoreGraphics, CoreText, Foundation, IOSurface, Metal, Network, QuartzCore, UIKit), which fits our
  direct Xcode framework setup. Its tile cache uses the SQLite that Room bundles into the same
  framework, so the Xcode project names no `-lsqlite3` and a missing symbol fails the link. Android and
  iOS are Beta and minor releases may break, so pin the exact version and upgrade deliberately.
- **Gestures.** `BaseMap` turns rotation, tilt and the spring past a zoom or pan limit off. A layer that
  covers the map takes `onClick(secondTapGestures = true)`, so a double tap on a cell still zooms. A fit
  that is still pending gives way to a gesture that began since, which the engine names once at its
  start (`HandMoves`).
- **Opening on Android.** From API 34 the library cuts a hole in the window before the engine's first
  frame is ready, and an empty hole is black. `FirstFrameCover` draws the background colour of the map's own
  style over it until the next frame after the first, or until two drawn frames of the app after `Idle`,
  which the engine sends together with a frame. A style that failed has no cover, and touches pass
  through. The Metal layer of iOS is clear while empty, so iOS has no cover (`mapOpensBlack`).
- **Fallback.** If a future pin breaks it, wrap MapLibre Native directly behind the same
  composable (`BaseMap` in `:ui:map`).
- **Cells.** One GeoJSON source built from the loaded rows, with a data-driven fill expression
  on the chosen value. No composable per cell. Each update replaces the whole dataset, so build
  it off the main thread and only after the 400 ms rest. The cover budget keeps it near 1,024
  polygons. Hit testing uses the layer
  `onClick`.
- **H3 on the phone.** Required, because the files carry no geometry. Behind one interface in
  `:core:publicfeed` (`H3Grid`), `com.uber:h3` (`h3` in the catalog) on Android and the JVM and
  the vendored H3 C library through cinterop on iOS and `h3-js` in the browser, for `polygonToCells`, `cellToBoundary` and
  `latLngToCell`. Descendant ranges need no library. `H3GridVectorsTest` checks every platform against vectors from Python `h3`.
- **Basemap online.** The Protomaps OpenStreetMap PMTiles build on source.coop, read through
  `pmtiles://` (the URL is in `ui/map` `files/basemap/light.json` and `dark.json`). The light
  and dark styles are written by `tools/discover-fixture/make_basemap_style.mjs` from
  `@protomaps/basemaps`, with glyphs and sprites from `protomaps.github.io`.
- **Right-to-left labels (#53).** The engine shapes Arabic names and runs them right to left on both
  phones, and Android and iOS load the same `light` and `dark`
  styles. Arabic labels on an iPhone need a dated check in `docs/status.md`.
- **Basemap offline.** Nothing is bundled. Without network, or with "Show public sensors" off, the cells draw on the plain
  paper style (`MapStyles`). Settings sizes and clears the tile cache (`MapCache.kt`
  in `src/phoneMain`), one file in the cache directory that each phone app names at start. A browser has no such cache. There the basemap is read as ranges with
  `cache: 'no-store'` (`WebMap.kt`), because Chrome holds back parallel ranges of one address while it fills its own.
- **Ornaments.** The app draws its own attribution. No rotation or tilt, flat Web Mercator, no
  globe.

### Store compliance

The store forms, the privacy policy, the privacy manifest and what changes once per-device publishing
exists are in [store-compliance.md](store-compliance.md#decisions-for-discover-and-uploads). Two rules
bind the map itself. "© OpenStreetMap" is visible at launch and links to openstreetmap.org/copyright,
with the Protomaps and GeoNames (CC BY 4.0) credits in the map info. If free text names are ever allowed on
shared sensors, the app must first add filtering, reporting, blocking and a contact address.

### Code layout

| Module | Owns |
| --- | --- |
| `:core:model` | `BoardTemplate`, `TemplateKey`, `TemplateIndex`, `Datastream`, `ObservedProperty`, `Sensor`, `AppProfile`, `ThingCollection`, `Scale`, `ValidityGate`, `Aggregate`, `Role` and the `Thing` join, parsed from stac-opensensor v0.2.0 JSON (#183). A template column's display hints (titles and descriptions per language, decimals, `DisplayGroup`, scale, `BitField`s), the template's `opensensor:primary` and `opensensor:scales`, and the `SetupManifest` of its `firmware` block (`setup` and `settings`, each entry with an optional `label` and `label_i18n`, and typed `config_keys`) parse too. The setup wizard walks `setup` and Device settings draw `settings`, while `AppProfile.derive` turns the titles, decimals, scales and primary of the template and the registries into what every screen shows, and Files names the set bits of a `BitField` column. No screen shows a column's description or `DisplayGroup` yet. `BundledCatalog` and `LiveColumns` read the bundled templates in `core/model/bundled/` (#184), and `BundledCatalog.properties` and `.scales` the stac-opensensor property and scale registries copied byte for byte to `bundled/registry/`. `Capability` ids and the `SensorFamily` contract live here too. `LiveReading`, `DeviceCapabilities` (a `Capability` set), the batch estimate and `Metrics` in `:core:history` use them |
| `:core:publicfeed` | `PublicFeed` and `FeedReader` ports, `ParquetFeedReader` (common, one `ParquetReader.scan` filtered on `h3_index` with page pruning, `CellsTable` reports pages read of total), the `H3Grid` interface (`com.uber:h3` on Android and JVM, the vendored H3 C library through cinterop on iOS, `h3-js` in the browser), `H3Index` bit arithmetic and descendant ranges, `ViewportCover`, `DiscoverCollection` (the discover STAC Collection, which gives a column its label, `opensensor:property` and scale, see [Scales in the feed](#scales-in-the-feed)), `CellScale` (`StepScale` from the property's published scale, else `PercentileScale`), `StepAxis`, `PropertyRanking`, `CellGeoJson`, `TimeZoneRegions`, `OpenAqAggregatesFeed` over `:core:net`, the daily schema in `ParquetFeedReader` and `DailyCellFold`. Its reads go through the `:core:net` block cache (#94) |
| `:core:stac` | The File Item and the Thing Collection of a board, as pure functions with no upload, network or Room. See [Items and Collections](#items-and-collections) |
| `:core:thing` | The `ThingKind` contract (`KindId`, `Evidence`, `Recognition`, `DataSource`, `PublishPolicy`), `OpenSensorBoardKind` (recognized by its GATT service, `_ossync._tcp` or its `INFO`, capabilities from `DeviceCapabilities`, `PullSync` with `OptInCcBy` at res 8) and the `ThingKinds` registry, built from `AppFamilies.KINDS` in `:family:registry` (#222). `PublishGate` issues a `PublishTicket` only for a Recording kind with `OptInCcBy` and an opted in Thing (`UploadConsent`, none by default) (#224). For a `PullSync` board file it rebuilds the Item at the policy's `publishedRes` only to check the board's sidecar and clears the sidecar as written. A file that gets no Item gives `NoItem` first, whatever the sidecar holds. A sidecar that lists a stac-opensensor schema or profile URL of another version than the footer of its own file gives `UnknownProfileVersion`. Any other difference gives `SidecarDiffers`. For a `PhoneLog` file of this phone's own install it clears the Item the phone built, and it refuses a board file there (#266). Each file asks consent again. No upload. `PlatformNeedsTable` lists what the app shell and each kind ask of the Android manifest and the iOS bundle, which `ManifestPermissionsTest` and `IosBundleGateTest` hold the files to (#227). `:core:thing:testkit` holds `ThingKindContract` |
| `:core:archive`, `:core:sync` | File identity (#273). `FileIdentity` keys a file by its Thing, File Item id and SHA-256 (`file:checksum`). `CatchUpPlanner` plans a restore or catch up of an owned Thing from a remote listing. It matches a file by its full Hive path, since `data_1300` comes back every day. It skips a file already archived with the same path and checksum, surfaces the same name with other bytes as a conflict and never plans a second copy. Each UTC day reads raw or compacted files, never both, and an archived day keeps the tree it has. `ArchiveIndex.markUploaded` sets the uploaded marker from an upload status listing. No network code. See [history-pipeline.md](history-pipeline.md#file-identity-and-cloud-catch-up-273) |
| `:core:templates` | `BoardDescriptors` caches the template a board serves over `GET_DESCRIPTOR`, and `TemplateHrefs` fetches the one a file footer links to. Each binds only when its SHA-256 is the expected desc and adds it to History's `ServedTemplates` |
| `:core:net` | `HttpRangeSource` and the `HttpRangeEngine` port, `OkHttpRangeEngine` (OkHttp, `okhttp` in `gradle/libs.versions.toml`, Android and JVM), `UrlSessionRangeEngine` (`NSURLSession`, iOS), `FetchRangeEngine` (`fetch`, browser). Used by `OpenAqAggregatesFeed` and `TemplateHrefs` in both apps |
| `:core:parquet` | The portable reader, with `RangeSource`, `ParquetReader` (footer cache, coalesced reads, one-pass decoding), row group pruning by INT64 statistics and page pruning by the column and offset indexes |
| `:ui:map` | The shared map of both apps, CMP `commonMain`. `BaseMap` and `rememberBaseMapState` with the zoom limits, no rotation or tilt, the camera rest callback (`CameraRest`), a one time fit, tried again when the map size or the insets change if the insets left no room for it and nobody moved the map since, and a content slot for the caller's sources and layers. `MapStyles` and `rememberMapStyle` give the bundled basemap styles (Compose resources) or a paper style when `LocalMapNetwork` is off. `ZoomControls`, `MapCache` (the tile cache Settings sizes and clears), `CellOutlines` (plain H3 cell outlines as GeoJSON) Near me (`rememberNearMe`, `NearMeButton`, `NearMeLayer`, `nearMeTarget`), the offline place search (`PlaceSearch`, `PlaceSearchField`) and the resolution 8 area picker of setup and Device settings (`CellPicker`, `CellPickerGrid`). Its own string catalogue holds the zoom, Near me, search and picker labels and the map credits. Depends on `:core:publicfeed`, `:ui:designsystem` and `:ui:permissions` only, so any feature can use it. `:feature:discover`, `:feature:device` and `:feature:history` use it. Targets Android, iOS and the browser, not the JVM |
| `:feature:discover` | CMP `commonMain` map screen (`DiscoverScreen`) on `:ui:map`, `DiscoverController` state holder, the public cell layers and legend, the own Things layer (`OwnThingGeoJson`, `knownOwnThings`), `DiscoverStrings` read from its Compose resources, one copy for both apps. Targets Android (`com.android.kotlin.multiplatform.library`), iOS and the browser, not the JVM |
| `tools/discover-fixture/` | `make_hourly_fixture.py` writes the hourly test fixture (Python `h3`, PyArrow, SNAPPY, one row group per file sorted by `h3_index`, 16-row pages with page indexes, about 270 KB for 18 files, made-up cells around Berlin, Cairo, Lisbon, Nairobi, New York, Jakarta and Accra). `make_basemap_style.mjs` writes the light and dark styles from `@protomaps/basemaps`. `make_openaq_fixture.py` writes the OpenAQ and STAC test fixtures. The feed fixtures are committed under `core/publicfeed/src/commonTest/fixtures/`, the styles under `ui/map/src/commonMain/composeResources/files/basemap/` |

`:feature:discover` is shared Compose, so Android and iOS show the same screens. Platform code
provides only the saved state (`DiscoverPrefs`, DataStore on Android, NSUserDefaults on iOS), the
H3 binding, the HTTP engine and the cache directory.

### Items and Collections

The board writes both. The phone rebuilds them to check and to preview, and uploads neither. The shapes
belong to the stac-opensensor v0.2 profile. An Item lists the schema and profile of the version its own file states in
its footer, 0.2 with any patch, and a Collection those of its newest file. From version 0.2.1 on a footer may say where a
fixed Thing stands (`thing.placement`, `indoor` or `outdoor`), which both carry as `opensensor:placement`. It is left out
without an answer, for a moving Thing and in version 0.2.0.

**File Item.** The board writes one sidecar `.json` beside each `.parquet`. `FileItems.build` rebuilds it from
one verified device file, its `opensensor` footer and its `BoardTemplate`, and the result must equal the
board's as JSON values (#190). `PublishGate` in `:core:thing` is its only caller.

- Only a telemetry file with a slot name (`DataFileName`), a Thing UUID, a mobility, a UTC time and a sequence
  on every row and at least one H3 cell gets an Item. Every cell must be res 8, and the phone never coarsens.
  Any other file gives a `FileItemResult.NoItem` reason, checked in the order of the profile's
  `scripts/canonical.mjs`, so a file with two faults gets the reference's reason.
- The Item `id` is the UTC date and the file name, `2026-10-24_data_1300`. `opensensor:boot_id`,
  `opensensor:sequence_range` and `opensensor:file_counter` carry what the name does not say.
- The geometry is the union of the sorted cells (`H3Grid.cellsToMultiPolygon`). A fixed Thing also gets
  `grid:code`. The data href is relative, so an Item stays valid in any bucket or mirror.
- Tests check it against the profile's schemas and examples, copied from the one commit that
  `core/stac/src/commonTest/fixtures/stac-opensensor/README.md` names.

**Thing Collection.** `ThingCollections.build` builds what the board writes (firmware
`os_stac_collection.cpp`) from the board template, the newest footer (`CollectionFooter.of`), the owner
config and the upload ledger (`CollectionLedger`).

- `ThingOwner.of(site, target)` maps the site keys and the committed `UploadTarget` as the board does. The
  owner is producer and licensor, and host too when `up.host_name` is empty. Otherwise the host is a second
  provider, and `up.source_url` is the mirror source.
- `ThingCollections.refusal` gives the page 11 `collection` reason the board reports (`no_provider`,
  `no_host_url`, `no_source_url`), by the board's own rule for a mirror (firmware #287). `build` is null for
  each of them and for any other input the profile refuses.
- `CollectionStorage.of` names where the files are, by the kind of target. A target missing a value the board
  needs, or of a kind the app does not know, gives no storage.
- `FirmwareCollectionCasesTest` and `FirmwareCollectionStorageTest` compare it with the firmware's
  `tools/fixtures/stac/collection_cases.json`, at the commit pinned in `verify.yml` and weekly at firmware
  main (`live-key-drift`, #266).

**The preview.** The app builds a Collection only for the "What the sensor will publish" panel of the Cloud
upload card (`CollectionPreview.of`, `PublishPreview.kt` in `:feature:device`). It reads the saved site, the
committed target, the `INFO` Thing id and the page 1 mobility, and makes no network or file access. It leaves
out the members that the template, the footer or the ledger decide (`CollectionPreview.LEFT_OUT`). It hides on
a board without site keys, and while a target or site save failed or got no readback, since the board may
then hold values the card does not show. The target holds only whether a key is set, so no key can reach it.

### Owner decisions and open questions

Decided by the owner.

1. "Near me" ships, approximate location only, asked on tap.
2. No accounts or passkeys. A per-device anonymous key, with the ID and name derived from it.
3. Published data is CC BY 4.0 and permanent. "Stop sharing" applies from the next UTC day.
4. Hosting is source.coop. Logging terms to confirm with Radiant Earth.
5. No bundled basemap. An optional "Offline map" download in the app Settings.
6. H3 runs on the phone as native code by default (`com.uber:h3` on Android, the C library on
   iOS). It is needed anyway for the viewport cover, Near me and the cell picker. The
   publisher still does all aggregation and privacy work, so the phone only does geometry.

Still open.

1. Who builds and runs the hourly publisher and the upload ingest, and in which repository.
   This is the job that turns raw uploads into the public cell files and enforces the crowd
   rule. The read only map works without it, on the OpenAQ aggregates.

### Sources

UX and platform
- Material bottom sheets, https://github.com/material-components/material-components-android/blob/master/docs/components/BottomSheet.md and https://developer.android.com/develop/ui/compose/components/bottom-sheets-partial
- Apple HIG sheets, https://developer.apple.com/design/human-interface-guidelines/sheets

Privacy and location
- H3 resolution table, https://h3geo.org/docs/core-library/restable
- Sensor.Community privacy policy, https://devices.sensor.community/privacy-policy
- Location masking among PurpleAir owners (2026), https://ggis.illinois.edu/news/2026-05-26/study-examines-how-location-privacy-concerns-shape-crowdsourced-socio-environmental
- Occupancy from temperature and humidity, https://content.iospress.com/articles/journal-of-computer-security/jcs181133
- Occupancy from CO2, https://bayen.berkeley.edu/sites/default/files/occupancy_detection.pdf
- Smart meter privacy, https://rts.cs.umass.edu/papers/pdf/buildsys10.pdf
- Geo-indistinguishability, https://arxiv.org/abs/1212.1984
- Android location permissions, https://developer.android.com/develop/sensors-and-location/location/permissions
- Play location policy, https://support.google.com/googleplay/android-developer/answer/9799150
- NSLocationDefaultAccuracyReduced, https://developer.apple.com/documentation/bundleresources/information-property-list/nslocationdefaultaccuracyreduced

Map technology
- maplibre-compose releases, https://github.com/maplibre/maplibre-compose/releases
- maplibre-compose version catalogue, https://raw.githubusercontent.com/maplibre/maplibre-compose/main/gradle/libs.versions.toml
- maplibre-compose docs, https://maplibre.org/maplibre-compose/getting-started/ , https://maplibre.org/maplibre-compose/controls/ , https://maplibre.org/maplibre-compose/interaction/
- MapLibre Native FFI releases, https://github.com/maplibre/maplibre-native-ffi/releases
- PMTiles on Android, https://maplibre.org/maplibre-native/android/examples/data/PMTiles/
- MapLibre Native iOS changelog, https://raw.githubusercontent.com/maplibre/maplibre-native/main/platform/ios/CHANGELOG.md
- FFI data updates, https://maplibre.org/maplibre-native-ffi/guides/update-data/
- Protomaps flavours, https://docs.protomaps.com/basemaps/flavors , downloads https://docs.protomaps.com/basemaps/downloads , MapLibre use https://docs.protomaps.com/basemaps/maplibre
- Large GeoJSON guidance, https://docs.mapbox.com/help/troubleshooting/working-with-large-geojson-data/

Feed and libraries
- Website `/indices` explorer, `../../website/walkthru-earth.github.io/docs/indices.md` and `docs/parquet-producer-guidance.md` (local)
- Apache Parquet page index, https://parquet.apache.org/docs/file-format/pageindex/
- Zstandard format, RFC 8878, https://www.rfc-editor.org/rfc/rfc8878
- H3 Java, https://github.com/uber/h3-java
- EOX cloudless licence, https://cloudless.eox.at/documentation/license
- source.coop range and ETag behaviour, https://data.source.coop/protomaps/openstreetmap/v4.pmtiles

Store compliance
- OSMF attribution guidelines, https://osmfoundation.org/wiki/Licence/Attribution_Guidelines
- App Review Guidelines (1.2, 5.1.1, 5.1.5, 5.2.2), https://developer.apple.com/app-store/review/guidelines/
- App privacy details, https://developer.apple.com/app-store/app-privacy-details/
- Required reason APIs, https://developer.apple.com/documentation/bundleresources/describing-use-of-required-reason-api
- Play Data safety, https://support.google.com/googleplay/android-developer/answer/10787469
- Play privacy policy requirement, https://support.google.com/googleplay/android-developer/answer/10144311
- Play user-generated content, https://support.google.com/googleplay/android-developer/answer/9876937
