# Private device location

**Scope:** how the owner sets a Thing's H3 area, mobility and site, what the phone keeps and what
it sends.
**Code:** `feature/device` (`DeviceLocationForm`, `DeviceSiteForm`, `DeviceConfigController`),
`ui/map` (`CellPicker`, `PlaceSearchField`, `CountryIndex`), `core/protocol` (`DeviceConfig.kt`, `ConfigField.kt`),
`core/model` (`H3Cell`, `ThingSite`, `SiteRules`), `core/sync` (`ThingSetupPolicy`, `ThingPlaces`),
`core/history` (`CellTrackReader`).
**Related:** [protocol-quickref.md](protocol-quickref.md#private-device-location),
[devices-and-discovery.md](devices-and-discovery.md), [screens.md](screens.md),
[store-compliance.md](store-compliance.md).

Device settings and the setup wizard set the Thing's H3 area over the existing authenticated BLE
or LAN session, in the same shared screen on Android and iOS. It needs firmware that answers
`GET_CONFIG` page 1. Without that page the card says unsupported.

1. Open Choose area. A full screen map shows the H3 resolution 8 cells around its middle, each
   about 0.74 km². Below zoom 12 the cells are too small to tap and the map asks to zoom in. It
   opens on the saved cell, or on the phone's time zone region.
2. Move the map by hand, by place search, or with the location button. It has words, *Use phone
   location*, under the map while no area is chosen, and is the small button on the map after that.
   Place search reads the bundled GeoNames list on the phone, so typing never leaves it. In this flow only the location
   button asks for foreground approximate OS access and a one-shot fix. While it waits, the same
   button stops it, and it gives up after 25 seconds. Denial or timeout shows a failed fix note.
   A picked place only moves the map. The fix moves the map too, and when no cell is chosen yet
   its cell becomes the drafted cell. A later fix never replaces a drafted cell.
3. Tap the cell where the sensor stands. It fills in the brand blue. A screen reader has a
   "Choose the area in the middle" action instead of aiming at a cell.
4. The country fills itself when it is empty (see Country below). Detailed shows the field to
   enter or change the assigned ISO alpha-2 code, such as EG. A code that is not two letters
   A to Z says so under the field and keeps Save off. Simple shows the country after the area.
5. Tap *Save this area*, the one large button under the map. Until then the map and the card that
   opened it say *Chosen, not saved yet*, and with no cell drafted or stored Save is off. Readback must
   match before the app says saved. Clear and *Save on device* removes the cell, and until that save the
   map says that the sensor still has it. This flow does not enable uploads.

With the network switch in Settings off the map is a plain paper grid with no basemap, and the
cells and search still work. With it on the basemap tiles come from the public Protomaps
build and the map info credits OpenStreetMap, Protomaps and GeoNames. There is no offline basemap
download.

The picker emits only a resolution 8 cell id (`CellPickerGrid.pickable`), from the `h3` property of
the tapped outline. The camera centre becomes a cell as soon as it rests and is not kept. The
platform adapter converts the temporary fix with the official H3 binding before it returns a cell,
and that cell moves the camera (`CellFocus`). `DeviceConfigController.locate` drafts it only when
no cell is drafted, and only Save sends it. `DeviceConfigController.acceptLocationCell`
drops anything that is not a resolution 8 cell id. UI and controller state and wire requests contain
only the cell, the resolution and the declared country. The exact fix is never written to app
storage, logged, sent to firmware or reverse-geocoded through a remote service. There are no
background updates. `DeviceConfigController.locate` runs the fix with a 25 second timeout, so a
recomposition or a rotation does not stop it, and the picker only draws `PhoneFixState`. Stop or
leaving the picker cancels it (`stopLocating`), and nothing is kept from a stopped fix.
After a read or save the phone keeps the readback cell of a fixed Thing in `thing_place`, so
Discover can show the user's own pin there. It keeps the cell only, never the published centre.
A moving Thing keeps its last `location.gnss_cell` there with `moving` set, or an empty cell
before its first fix, and never its configured cell. Forget deletes the cell of every Thing the
sensor named.
Android retains only ACCESS_COARSE_LOCATION. iOS retains When In Use and reduced
accuracy by default. A small chosen cell cannot improve an approximate OS fix.

Every Thing, fixed or moving, uses H3 resolution 8, about 0.74 km² with an edge of about
530 m. Actual cell area varies. There is no resolution menu. The card shows whether a cell is
set, and Detailed adds the cell index. The picker shows the area size (`LocationArea`), and
Detailed adds the resolution number there.
`ConfigFields` accepts only `location.resolution=8`, and `ConfigPatch.Builder.location(cell, country)`
takes only an empty or resolution 8 cell and always sends 8. Firmware refuses any other resolution
(firmware #139). A finer cell read from older firmware becomes its resolution 8 parent. A coarser
one cannot be refined, so the app asks for a new pick before Save. Firmware applies the maximum again
before saving and derives the published center from the retained cell. Exact GPS, cell-center
coordinates and administrative country are different things. See the firmware-owned
[time/location contract](../../opensensor-space-firmware/docs/shared/time-and-location.md).

### Country

The country is the owner's declared code. The phone suggests it offline and never asks a remote
service. `CountryIndex` (`ui/map`) reads the bundled Natural Earth 10m Admin 0 countries,
`files/places/countries.parquet` (public domain, 244 rows with 238 codes in 1,362,312 bytes,
written by `tools/places/make_countries.py`). A cell gets a country only when its centre and its
corners on land all fall in one country. A cell in the sea, on a border or in an area with no two
letter code gets none. The bundled borders are simplified and can sit up to about 500 m from the
Natural Earth line, so a cell near a border can still get the neighbour. The suggestion only fills
an empty country, and the owner can edit it before Save.

- The controller looks the country up for a drafted cell when the country is empty, or when it
  was found for an earlier cell (`DeviceLocationDraft.countryFound`). A country the owner typed or
  the board stored is never replaced or cleared.
- Typing a country stops a lookup that is still running. Clear removes a found country with its
  cell.
- Save waits for a running lookup, so the cell never goes out with the country of an earlier cell.
  The draft is locked while it waits, and closing the picker does not stop the lookup. A new link
  resets the form, stops the lookup and drops the waiting Save, so nothing is sent.
- A confirmed Save makes the country the board's. A cell picked after that keeps it.
- Every page 1 readback, after Save, a mobility tap or a setup bit, lands on the current form, so
  a country found while it was sent stays. A write or read that a new link outran leaves the new
  form alone. Site and board writes follow the same rule.
- A drafted area or country the board does not store yet is unsaved
  (`DeviceLocationState.unsaved`). The setup Location page keeps Next and Retry off until it is
  saved, and an area drafted while a setup bit is sent keeps the page (`mayAdvance`, `mayMoveOn`). An edit is
  never sent without Save and never dropped by Next.
- The country is never used as NTP residency proof.

## Mobility and GNSS

When page 1 reports `thing.mobility`, the location card of Device settings and of the setup
Location page shows a Fixed or Moving choice with an info icon (`DeviceLocationState.mobilityOffered`). Firmware that does not
report the key never sees the choice, because it refuses a request with an unknown key. A board without a GNSS receiver is asked
from Detailed on, and at Simple only while it is set to Moving, so that it can go back to Fixed. Somebody who carries such a board
needs Moving, as its rows would else carry the area of the home, and as Moving they carry none. So the setup page has the line
*I carry this sensor with me* at Simple (`carriedOffered`), which is also the way on without an area. A tap sends
`thing.mobility` alone through the existing `SET_CONFIG` path (`DeviceConfigAction.SetMobility`),
and the card says saved only when page 1 reads back the same value. Nothing else sends it.
A tap on Moving first reads the upload pages again (`DeviceUploadController.readNow`, 15 s at most, a read that
already runs ends first). Then one rule decides (`TripRule`), the same one that holds before upload starts on a moving sensor.

| The target read at the tap | What happens |
| --- | --- |
| could not be read | nothing is sent and nothing is asked, and the card says so (`DeviceLocationResult.UPLOAD_UNREAD`) |
| another place, page 8 says `up.on` is 0 and page 11 says `off`, or no target | sent at once |
| another place, upload on, or page 11 unread or unclear | the question about the dated track (`DeviceConfigDialog.MovingWhileUploading`) |
| a place of Walkthru.Earth, on or off, or a place the app cannot recognise | the notice about the trips with its tick (`DeviceConfigDialog.PublishTrips`) |
| the gateway, and the sensor has no GNSS receiver | `DeviceConfigDialog.MovingWithoutGps`. Its files would carry no location, so a yes turns upload off first |
| the board says it has no upload pages (`ERROR` 1 `page`) | the notice, because a board with upload answers the same while it starts, or when it had no memory for the upload settings |

A yes counts for the target of its question only. The app reads the target again after it, and another target asks
anew. An answer read earlier never skips a question. Another phone can still move the target between the last read and the
request, and the board cannot refuse that. *Keep private* is the main button of the notice and sends
nothing, and *Publish its trips* needs the tick. At the gateway the notice also says to ask Walkthru.Earth first and to set the
sensor to Moving only when the yes is active there, because a file whose quarter hour starts before that is refused. It also says
that older sensor software stops all uploads at such a file, and what to do then. The Cloud upload
card says so for as long as a moving sensor uploads or may upload. The board stores only `up.on`, not which consent text the
owner read, so this note also covers an upload turned on under an older text. On Files, sharing or
saving asks first unless the footer of every file says `fixed` (`FilesController.mayLeave`). A daily export
asks once, after its zip is staged, and is judged only by the source files its manifests name. A source that
is gone, a manifest that is missing or does not read, or a day built again meanwhile asks too. A no removes
the staged zip.

- Fixed is the default. The Thing stands in its chosen cell and every row writes source 1.
- Moving hides the cell and Choose area. Each row takes the cell of the board's own GNSS fix, or
  no location at all. The phone never supplies a cell for a moving Thing (`location.phone_cell`,
  #264, is not used). A board with no receiver (page 1 omits `location.gnss_cell`) says so on
  the card, because its rows carry no location.
- Setup may finish once the board stores a cell or reports Moving
  (`DeviceLocationState.located`). There is no Skip.
- On a board with a receiver and a fresh fix, the picker offers Use sensor GPS, and with no
  drafted cell it opens on the `location.gnss_cell`. The tap only drafts that cell and centres it, and Save stays the owner's
  explicit step.
- When the draft replaces a stored cell, the picker notes that new rows use the new cell, earlier
  files keep the old one, and a new file starts. A change of mobility splits the file too.

### The GPS line

For a board with a receiver Today and the location form of Device settings and setup show one line (`GpsLine`): *GPS position
found* with its age, *GPS searching*, or *GPS has no position* after 15 minutes without one. It says whether there is a
position and how old it is, never where. The last state also has a hint, antenna up, open sky and up to 15 minutes for
the first position. Today leaves the hint out for a Fixed sensor, which stands at the area its owner chose.

- The source is `location.gnss_cell` of page 1, as the board sends no state and no age. `GpsSight` keeps only whether it
  held a cell and when this phone last read one, in memory. The age is the time since that read, so it can be up to 15 s
  too small, and a position found while no phone was connected is not known.
- No read happens during a sync. A position last read more than 3 minutes ago is shown as *Last GPS position* with its
  age, as the receiver can have lost it since (`GpsSight.hasPosition`).
- The 15 minutes count from the last position this phone saw, else from the start of the board (`up_s` of STATUS). A
  restart begins them again.
- `GpsFollower` reads page 1 again while the line is on the screen, every 30 s while the receiver searches and every
  60 s with a position. It waits while a command or a sync uses the link, and reads a board without a receiver once for
  each link. These reads save no area, so an open page never moves a pin on Discover, and they never open the setup
  wizard. The pin moves with the read of Device settings, as before.
- Page 1 does not tell a receiver that gives no answer (a loose cable, no power) from one that has no position. Both read as
  searching and then as no position. The smallest addition to the firmware for later is two keys on page 1, about 40 bytes:
  `location.gnss_state` (0 unknown, 1 no answer, 2 off, 3 searching, 4 position) and `location.gnss_age_s`, the seconds
  since the last position, left out when there was none. The reader task of the firmware knows these states today and only
  logs them. The wire contract belongs to the firmware repository, so it decides the names.

Discover shows a moving own Thing from its rows, never from a guess (#263). `CellTrackReader`
(`core/history`) reads the last 24 hours of the Thing's verified files on the phone, one
`h3_cell_id` and `location_source` per row, into a `CellTrack`. A row with a null cell, a null or 0
source, or a value that is no H3 cell is a row with no fix and never borrows a neighbour's cell.
Only GNSS (2) and phone (3) fixes place a moving Thing. Rows from its fixed hours carry the
configured cell (1), which is never where it is now. Those fixes are outlined with an ink fill and
line in their own map source with no Thing UUID, and the pin stands at the newer of the stored GNSS
cell and the last such fix. With neither it shows no pin. The 24 hour window is read again when a
file is synced and every quarter hour, so old cells leave the map with no new file. A moving pin
says under it how old its place is, as in "12 min ago", from the time of that fix or of the stored
cell. The words are map text in the basemap's font, so the offline paper map shows the pin without
them. In Arabic they take the Arabic glyphs of that font from the same glyph host as the basemap
labels, so they add no new endpoint. The point source carries only its index and those words.

History shows the same rows as a Track card for the Day and Week on screen (`HistoryTrack`). It
draws once a row reported a GNSS or phone fix, or the rows name more than one cell, so a fixed
Thing in its one configured cell shows none. The map fills each distinct cell with the colour of
its newest source, a muted ink for a picked area (1), teal for sensor GPS (2) and ochre for phone
(3), never the brand blue or purple, and outlines the newest fix thickly. The map stays still
inside the list, so it fits the cells again each time a sync widens them. Across the antimeridian
it opens on the newest cell instead, again whenever that cell changes. A strip below runs left to
right through the span on the card's own colour inside a thin frame, each stretch in its source
colour and rows with no location outlined, never filled in. Each source colour reaches 3:1 on that
card colour in light and dark. A legend names only the sources present. Month
and Year show no track, since they would read every row of up to a year of files. The cells come
from the Thing's own verified files on this phone, are drawn only on screen, and are never stored,
logged or sent.

## Site

The owner site describes where and by whom a Thing is deployed (firmware #148, mobile #272). It
holds five optional values. Device settings show them under the area as one "Location and site"
card, and the setup wizard asks for them on its Site page when the board template declares the
`site` step. The info text says
plainly that these values are public when the owner shares the sensor's data, and asks a home
owner not to type a home address.

| Field | Key | Cap (UTF-8 bytes) | Rule |
| --- | --- | --- | --- |
| Name | `owner.title` | 64 | text |
| Organisation | `owner.provider` | 64 | text |
| Link | `owner.url` | 96 | `https://`, then an ASCII letter or digit, no `@` before the first `/`, `?` or `#`, only the RFC 3986 characters |
| Description | `owner.description` | 160 | text |
| Deployment ID | `thing.deployment_id` | 32 | `a` to `z`, `0` to `9` and inner `-`, never `unknown` |

Text refuses C0 controls, DEL, C1 controls and invalid UTF-8, and keeps quotes, backslashes and
other Unicode. A link also refuses spaces, quotes, backslashes and non-ASCII. These are the
firmware `check_owner_value` rules, mirrored in `SiteRules` (`core/model`). The phone checks
each value before it sends anything and shows the reason under the field. Empty always passes,
because it clears the key.

- Read. GET_CONFIG page 5 answers `{"owner":{"title","provider","url"},"thing":{"deployment_id"}}`
  and page 6 `{"owner":{"description"}}`. `DeviceSession.getSite` reads both and merges them
  (`siteOf`). Page 5 `ERROR` 1, or a page 5 without `owner` from firmware that ignores the page
  byte, means the board has no site keys. The fields then stay hidden and the card keeps its
  "Location" title. They are never shown empty. Once page 5 answered, a page 6 error or a page 6
  without `owner` is a failed read, not an empty description. A read that fails, such as one
  that meets the page 0 read of a Refresh still holding the link, is tried three times in all,
  each new try after the link is free. The area read (page 1) does the same. If the site read
  still fails, the card and the setup Site page say so and offer Try again, which reads pages 5
  and 6 only. Skip stays on in the wizard.
- Write. Only the Save site button in Device settings, or Next on the setup Site page, sends.
  Typing sends nothing. Save sends only the values that differ from the board's last answer.
  An emptied value goes as `key=` and clears it, a value that stays empty is not sent. The site
  keys go in a `SET_CONFIG` of their own, and `ConfigPatch.Builder.build` refuses a patch that
  mixes them with any other key, so a site refusal can never cost a location or name write.
  Pages 5 and 6 are read back after the write, and the app says saved only when they match.
- A refused or unconfirmed write says so under the fields, and the draft stays for another Save
  or Next. After a failed site write, the next site save that succeeds reads pages 0 and 1 again
  too. In the wizard Next moves on only when the save is confirmed, and Skip is off while it runs
  (`SetupController.next` with `DeviceConfigController.saveSiteAndWait` as its save).
- The board never logs owner values, and only `deployment_id` reaches the Parquet files, so a
  change splits the current file. Owner values are not secrets. The Debug frame list redacts
  every `SET_CONFIG`, and a CONFIG reply shows them as the board sent them.

## Code boundaries

- `core/protocol` owns the typed page model, page selector and cell-only patch.
  `location.gnss_cell` is the board's own GPS cell offer, sent from Waveshare `v2.18` (firmware #147).
  `LocationConfig.gnssCell` keeps it only when it is a resolution 8 cell. It is null both when the key
  is absent (no receiver) and when it is empty (no fresh fix). `gnssCellText` keeps that difference.
  `thing.mobility` (`fixed` or `moving`) has a `ConfigFields` row and
  `ConfigPatch.Builder.thingMobility`, sent only by the Fixed or Moving tap. `thing.setup` reads as
  `ThingConfig.needsSetup`. `thing.setup_ack` and `thing.setup_v` parse into `ThingConfig` and read
  through `SetupAck` (protocol quickref). `Request.GetConfigPage` asks for page 5 or 6, `OwnerConfig` and
  `ThingConfig.deploymentId` parse them, and `ConfigPatch.Builder.site` checks each site value.
  `ConfigFields.SITE_KEYS` are the site keys and `ConfigGroup.SITE` names their card.
- `core/model` `ThingSite`, `SiteField` and `SiteRules` hold the site values, their caps and the
  firmware character rules.
- `core/model` `H3Cell` checks a cell index and its hex form in pure Kotlin. `core/publicfeed`
  `H3Grid.gridDisk` lists a cell and its rings on the platform binding.
- `core/sync` `ThingSetupPolicy.needsSetup` is the one rule for a Thing that still needs setup, and
  `SetupPlan` keeps location required on a fixed Thing whatever the template says.
  `ThingSetupWatch` applies it to the foreground scan and to each page 1 read, and My devices marks
  the row of that sensor from it. It reads only the cell, never a fix. See
  [sync-engine.md](sync-engine.md#thing-setup).
- `core/sync` reuses the existing serialized request and config-chunk parser.
- `ui/map` `CellPicker` draws the cells, takes the tap and emits only the cell id. `CellPickerGrid`
  holds its grid maths apart from Compose. `PlaceSearchField` searches the bundled GeoNames
  cities15000 list (`PlaceSearch`), written by `tools/places/make_places.py`. `LocalMapNetwork`
  carries the Settings network switch from each app root. `BaseMap(movable = false)` is a map that
  takes no pan or zoom and fits its area again when the area changes (`MapFit`). A fit its insets leave no room for is tried again when the map size changes, larger or smaller, or its insets change, unless the person moved a movable map since. `MapCredits` with `basemapInfo()` credits the basemap on any map.
- `core/history` `CellTrackReader.observeWindow` reads one fixed window of a Thing's rows again on
  each new file, for the History track. `feature/history` `HistoryTrack` builds its cells, strip
  and legend, `HistoryTrackMap` its outlines and fit, and `HistoryTrackCard` draws it.
- `feature/discover` `OwnPin.placedEpochMs` dates a moving pin's place, and `ownGeoJsonWithAges`
  adds its age to the point source.
- `feature/device` owns shared draft/readback behavior and permission-triggered UI.
  `DeviceLocationForm` is the card of Device settings and of the setup Location page, and opens the
  picker full screen. `DeviceSiteForm` is the site part of that card and the setup Site page.
  `DeviceConfigController` keeps the site draft (`DeviceSiteState`) beside the location draft.
- Its Android and iOS source sets own the temporary OS fix, cancellation and H3
  conversion. Android `DeviceFacade` and the iOS bridge keep their command guards.

Cross-platform host and simulator gates verify parsing, old firmware behavior,
coarsening, late-fix suppression and readback decisions. A phone run beside a
real thing is still required to qualify permission timing, OS fix quality and
radio behavior. No phone evidence is claimed by these host checks.
