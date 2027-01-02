# Web app

`:web` shows Discover, My files and Settings in a browser, from the same shared modules as the phone apps. A browser pairs no
sensor, so there is no My devices tab and no Developer level. [My files](#my-files) opens what the phone app exported. It is online at
[app.opensensor.space](https://app.opensensor.space) since 2026-12-27, 00:02 UTC+2, see [Publish](#publish).

## What the host does

| Part | Code |
| --- | --- |
| Page, host rule, icon | `web/src/wasmJsMain/resources/index.html` |
| Language, browser check, loading and error text | `start.js` and `start.css` beside it |
| Unknown address | `404.html` beside it |
| Entry | `Main.kt`. It installs the air family, sets the map up (`configureWebMap`), opens the settings and makes the two controllers |
| Screen | `WebApp.kt`, the shared `AppShell` with three tabs inside `BrowserRoot` |
| My files | `MyFilesScreen.kt` with `MyFiles.kt` (adding) and `Deleting.kt`. `WebArchive.kt` wires the archive, the database, History and Files, `BrowserFile.kt` reads a chosen or dropped file |
| Addresses, title, Back and Forward | `WebRoute.kt` |
| Pinch zoom of the page | `PageZoom.kt` |
| Map view, reading and window kept for the next visit | `WebDiscoverPrefs.kt`, in `localStorage` |

- **Start.** `start.js` checks for WebAssembly garbage collection and WebGL2 before it loads anything large. Without
  them it says so in English or Arabic. A file that does not load, or an error before the first screen, shows
  Try again. After 20 seconds the page says that it is still loading and offers the same. It goes away once the
  first screen is drawn and `start.js` holds the strings of every screen and the fonts in memory. A picture holds it for 5
  seconds at most. `index.html` has words and a link of its
  own for the case that `start.js` is missing.
- **A file that fails during the start.** `start.js` asks for it again after 1 second and once more after 3. This holds for the
  strings, the fonts, `opensensor.js`, the `.wasm` files of the app, Skia and the map engine, `map-worker.js`, the pictures and the look of the map. No answer, a
  connection that breaks halfway, a `.wasm` file that does not compile and an answer of 408, 429 or 500 and above count as failed. A 404 is final, since a page of an
  old build gets it after a deploy. A `.wasm` file is only loaded and compiled again and a script that failed has not run, so nothing starts twice. After the third try
  the page says that it did not load and shows Try again, and so it does at once for a file that is gone after a deploy. Without the map engine or
  `map-worker.js` only the map is missing. The engine opens only after that script has arrived whole once, because a worker without its
  script leaves the map empty and says nothing. The workers then read it from the browser's cache. A worker that asks for it again after the cached copy is gone or older
  than 10 minutes has one try, and if that breaks, the map stays empty without a message. The 20 seconds above run on meanwhile. `index.html`, `start.js`, `start.css` and the text shaper of the map have one try.
- **Strings.** Each screen asks for its strings when it first opens, and Compose shows an empty text for a file that does
  not arrive and reports nothing. So `start.js` loads all of them, 97 KB in both languages, before the app opens and
  answers the app from memory. A deploy or a lost connection cannot take them away. `checkWebBundle` fails when a build
  has a string file that `start.js` does not name.
- **Fonts.** One missing font does not stop the page as long as the other has the letters of the language. Cairo has them
  all, Quicksand has no Arabic. Every file has its own address in the folder of its build, so a font is the right one or
  missing, never another one.
- **Other files.** The privacy policy, the notices, the place list and the map styles load when they are needed. When
  one does not arrive the sheet closes and Settings says so under its button. A line above the app, which covers none of
  it, offers Reload and Close.
- **Map engine.** When it does not open, or takes over 20 seconds, the Discover sheet says so and offers Reload
  (`MapOpening.kt` in `:ui:map`). The phones show the message without the button, since a restart is theirs.
- **Addresses.** `#discover`, `#files` and `#settings`, so a plain server needs no rule for them and any folder works. A tab is
  one entry of the browser's history. An unknown address after the `#` is Discover. For an unknown path `404.html` looks for the
  app in the folders above and links to it. `/settings` and `/discover` open their tab.
- **Links.** Open in a new tab without a way back to this page (`NewTab.kt`).
- **Settings.** Kept in `localStorage`. Where the browser refuses it, a line above the bottom bar says so and
  public sensors start off, since an earlier choice cannot be read. The language follows the browser.
- **Hosts.** The page may contact its own origin, `data.source.coop` and `protomaps.github.io`. The browser enforces it
  through the Content Security Policy in `index.html`, and `PolicyHostsTest` compares it with the
  [privacy policy](privacy-policy-web.md) and the code. `fontFallbackUrl` is null, so Compose asks Google for no font.
- **Privacy policy and notices.** The app shows its own policy from a byte copy and its own library list. Gradle knows no
  npm package and no C code inside a klib, so `config/aboutlibraries-web/` names those. `WebNoticesTest` compares it with `yarn.lock`.

## My files

A person chooses or drops the zip or the recordings that the phone app exported. `ArchiveImporter` ([sync-engine.md](sync-engine.md)) checks each
file, and the page says for each reason which files were left out. History and Files are the shared screens over the whole archive. Nothing
leaves the browser, and there is no export. While the browser holds no recording the page lists the three steps that bring one from the
phone app, in the words of its buttons (`theWebPageNamesTheButtonsOfThePhoneApp`), and says that a sensor is reached with the phone app only.

- **Opening.** `WebArchive` opens nothing before a page that needs the recordings is shown, so Discover and Settings keep no other tab
  out. While another tab has them the page says so and goes on by itself once that one closes. It asks every second.
- **Start.** After the files and the database open, `finish` ends a deletion that was cut short, and only then a list shows. Then
  `HistoryStartup` runs as on the phones, the janitor first. `clearTraces` follows when the list is there and the janitor has ended, and
  waits for an import.
- **Which sensor.** History opens on the sensor of the last import, else on the one with the newest reading. Its chips and the list for
  deleting name a sensor by its board, and by the start of its id where two have the same one.
- **Averages.** The day files lie in memory, 16 MiB at most, and are built again after a reload. The hourly averages are in the database.
- **Deleting.** One sensor or everything, after a dialog. The question holds the recordings the list showed (`ToDelete`), by name and SHA-256.
  It closes when they are other ones, and `WebArchiveDeleter` compares them again under the lock and answers `CHANGED`. Files
  and rows go only while the page kept that lock all the time since, and the end of a deletion that was cut short checks the same.
  `DeleteResult.words` has a text for each answer. An import that could not
  begin, because the files are not open or an older deletion cannot be finished, says that nothing was added.
- **A damaged database.** Only SQLite's codes 11 and 26 and a failed check of the pages count (`DatabaseGate.isDamaged`). The page then
  offers to delete everything, which makes a new database. The offer names the database it was made for (`DatabaseEra` in `ArchiveDoor.Failed.damaged`), and a tap on it deletes only that one,
  whatever the page shows by then. After a sleep another tab may have made a new archive, and a deletion makes a new database, so the offer
  goes and the page reads the files again. A busy database, or one that takes long, proves nothing. The page then asks again and offers
  nothing (`DatabaseGate.look`). A check that ends after the page stopped waiting is heard at the next look, once. Every other failure can pass, so it offers no deletion.
- **An open that takes long.** The browser may still download SQLite, so the open goes on. After a minute (`ArchiveDoor.StillOpening`) the
  page offers Try again, which ends the worker of the database and starts a new one. It offers no deletion.
- **What a deletion left.** `WebArchive.left` holds `UNFINISHED` or `TRACES_LEFT`, of this visit or found at the start. It alone
  decides whether that is still said, since a later try can finish the deletion. My files says it, and a
  door that does not open says that a deletion is not finished. The end of a later deletion takes nothing of it back. The storage is asked
  again after each deletion of one sensor, and when this page gave the files back meanwhile. No door says that nothing was deleted, since it cannot know.
- **Keeping.** The page says that the browser may delete the files, and asks it not to only when the person taps the button.

## Browser storage

Recordings are kept in the browser's Origin Private File System (OPFS), which only this site can read. `OpfsArchiveStore` in `:core:archive` is the `ArchiveStore` of the web, so `SyncEngine` and `ArchiveCollector` run over it
unchanged. `StorageJanitor` runs at the start and records a file that has no record. It does not see the partials, so the worker sweeps them when it opens, by the same limit.

| Part | Does |
| --- | --- |
| `OpfsFiles` (`:core:storage`) | Starts the worker, sends it one message for each call and turns every failure into a `WebStorageException` |
| `core/storage/worker/opfs-worker.js` | The file calls, in a dedicated worker. It decides nothing about a recording |
| `OpfsArchiveStore` (`:core:archive`) | The paths of `ArchiveLayout`, the resume rule and the missing file error |
| `WebStorageBudget`, `askToKeepStorage` (`:core:storage`) | The free space the browser estimates, and the call for persistent storage |

- **Why a plain script.** Safari writes to OPFS from a page only since version 26, and from a worker since 15.2. Opening,
  moving and listing files is asynchronous in a worker too, so running Kotlin there would remove no wait and would add
  a second program to load. `ArchiveStore.reader` and `PartialWriter.writeAt` suspend for the same reason. No
  `SharedArrayBuffer` is used, so the page needs no header.
- **Where the script lies.** In the folder of its build, copied by `web/build.gradle.kts`, so it always belongs to the Kotlin
  code that talks to it and the policy `worker-src 'self'` covers it. `check_web_bundle.py` fails when it is missing.
- **What is stored.** Everything lies in the folder `opensensor/`, `archive/` and `archive-partial/` as on the phones. A file
  is written and flushed as a partial, read back, checked for size, CRC-32 and `PAR1`, and then moved. `move()` is one step in
  the browser's file index and would replace a file, so the worker looks first. It owns the folder and does one
  thing at a time. `move()` is not in the specification yet, but Chrome, Firefox and Safari have it.

| Case | Result |
| --- | --- |
| A tab closed, crashed or reloaded during a write | A partial, never a file in `archive/`. It resumes or starts again |
| The same between the move and the record | A whole file without a record, until `StorageJanitor` runs when My files is opened next. A page that has My files open already does not find it before a reload. No list shows such a file, so a question cannot name it, and a deletion of its sensor or of all files takes it along |
| A tab that sleeps between the check and the move | `CLOSED`. Only the worker that read the partial for the check may move it, since another tab may have changed it meanwhile. The partial stays, and the next sync checks it again |
| A partial that nothing touched for 30 days | Removed with its note when the storage opens, also when it never got one. A note without a partial goes at any age |
| A second tab | `IN_USE`. The worker holds the Web Lock `opensensor`. It is taken with the first call that needs a file, so Discover and Settings work in every tab. After the first tab ends the next call succeeds, without a reload |
| A page the browser freezes or keeps for the Back button | `CLOSED` for open calls and for every call until the page wakes. The lock is given back, and the next call after that opens again |
| A page the browser discards | As a closed tab |
| A full storage | `FULL`. The files already there stay |
| Files the browser cleared | A read says that the file is missing, as on a phone. New files can be written |
| No storage, as in a private window of Firefox | `REFUSED` |
| A deletion that was cut short | It is finished, the one of everything at the next open and the one of a sensor by `finish` ([Deleting](#deleting)) |
| Any other fault while it opens | `FAILED`, and the next call tries again. A private window of WebKit says so too, since its error is the one of a passing fault |
| Another page takes the lock by force | `CLOSED`. The worker ends itself and writes no more |
| The script does not load | `NOT_LOADED`. A page open for days gets it once deploys removed the folder of its build, until a reload |
| A worker that says nothing for 30 seconds | `CLOSED` |

Only `FULL` is out of space (`StorageException.outOfSpace`), so no other case reads as "no space".

The page gives the lock back when it closes or sleeps, not when it is idle. The database follows the same lock
([data-model.md](data-model.md#room-schema-opensensordb), `WebDatabase`), so another tab can never use
one of them alone. Never rename the lock `opensensor`. During an update two builds are open at once, and with two names
both would write.

A browser may delete all of it when space runs low. [Safari deletes it](https://webkit.org/blog/10218/full-third-party-cookie-blocking-and-more/)
after 7 days of use without a visit, as it does everything a script stored, unless the site is on the Home Screen. `askToKeepStorage` asks the browser not to.
Call it from a button, since Firefox asks the person.

### Deleting

`WebArchiveDeleter` in `:core:database` deletes one sensor or everything. It exists only for the browser. The phones have no way to
remove a whole sensor, and `ArchiveStore` has no call that removes a file.

- **The page gets its store and its index from the deleter.** Both refuse a new file or record outside `whileWriting`, so an
  import that forgets it adds nothing. While something is written there a deletion answers `BUSY`. It waits for a pass of History,
  which could write averages back. The lifelong part of `HistoryStartup` does not go into `whileWriting`, only its janitor.
- **One sensor.** The files go first, then its rows in every table in one transaction, then `VACUUM` writes the database anew, since
  SQLite leaves deleted rows readable in the free part of its pages. The "removed" marks go too, so the same file can be added again.
- **Traces.** `VACUUM` needs about as much room, and as much memory, as the rows that stay. A phone may end the page for that memory. So
  the deletion ends before it, the name goes from the note, and only the `VACUUM` stays noted with the number of tries. Until it worked
  the answer is `TRACES_LEFT`. The files and rows are gone from the app, but the name of the sensor and some of its averages can still be
  read in the file of the database by somebody who searches the computer for them. That stops no import. `finish` never runs `VACUUM`.
  The page calls `clearTraces` after its list is shown, which tries until three tries are noted. A full storage does not count as one.
  After that only the next deletion of a sensor or of everything clears them.
- **No room at all.** Removing the rows needs a little room too, less than the files usually free. Without that the answer is `UNFINISHED` and imports,
  which would find no room either, wait until there is some. Other sensors, and everything, can still be deleted.
- **Everything.** The worker of the database ends, and the one of the archive, which holds the lock, removes both folders. The page
  goes on without a reload. Room keeps its one connection for ever and that one makes no file, so another Room makes the new one.
- **What stays after everything.** The app's settings, with language and theme (`opensensor.settings` and `opensensor.theme` in
  `localStorage`), and the last map position with the chosen reading and window (`opensensor.discover`). The file `opensensor-deletions`
  stays too, without a name in it. So do the parts of the app and of the map that the browser cached. Only clearing the site's data in
  the browser removes these.
- **Not sure.** `FAILED` means that nothing changed and nothing goes later. `NOT_OPEN` means that this call changed nothing, but files that do
  not open cannot say whether an earlier deletion is noted. When a write or flush of the note fails, the worker takes the
  note back, flushes and reads it again. If that fails too the answer is `UNFINISHED`, since the next page may find the note.
- **Cut short.** A deletion is noted first and struck out last, in the file `opensensor-deletions` beside the folders. It has two slots with
  a checksum, so a note that is written halfway names no other sensor. That file is made
  at the first open and never changes its size, because Chrome makes no new file when the storage is full, not even an empty one,
  and that is when a person deletes. The worker finishes a deletion of everything before it answers its next open. `finish` does it for
  a sensor, and `whileWriting` calls it. The page calls it once the files are open and before it shows a list.

### Speed

Measured on 2026-12-26 on a busy Mac with the unoptimized test build in headless Chrome 159. The time to store has the CRC-32, the SHA-256, the
flushes and the reading back in it.

| | |
| --- | --- |
| Store 300 files of 15 KB | 5.3 s |
| Store one file of 1 MiB | 55 ms |
| Read those 300 files | 0.38 s |
| Read the file of 1 MiB | 6 ms |
| List 301 files | 48 ms |

The worker alone was also run by hand in Firefox 162 and in the WebKit 27.2 build of Playwright on a Mac, with the lock, a
worker killed during a write, a full storage and a private window. Safari itself and any iPhone were not tested.

## Build and check

```bash
./gradlew :web:wasmJsBrowserDevelopmentRun   # with a local server
./gradlew :web:checkWebBundle                # the production files and their check
./gradlew :web:smokeWebSite                  # opens them in headless Chrome
```

The site is in `web/build/site`. Any static server can serve it, at its root or in a folder, with no header of its
own except `application/wasm` for `.wasm`.

```text
index.html                       names the one build it opens
404.html                         for a host that answers an unknown address with it, as GitHub Pages does
builds/<version>-<hash>/         start.js, start.css, icon.png, opfs-worker.js, map-worker.js, opensensor.js, its chunks, the .wasm files
builds/<version>-<hash>/composeResources/
builds/<version>-<hash>/files.sha256         the checksum of every file of the folder
```

`tools/web_site.py` makes it from the files of `wasmJsBrowserDistribution`. The hash is that of `files.sha256` and so covers the name and content of
every file in the folder, so a folder never changes and files of two builds cannot mix. Generated code reads the strings
by their place in the file, so a string file of another build would show wrong words. Only `index.html` can be old in
a browser's cache, and it then opens the build before, which `--previous` keeps.

With `OPENSENSOR_VERSION_NAME=1.2.3` the build is one to publish. `checkWebBundle` then also asks for a version. With `OPENSENSOR_WEB_PREVIOUS=<site online now>` the site keeps the build of that one too.
The version is under Settings, About and help.

`--previous` refuses a version that is already online with other files. A page left open over two deployments keeps
its words. It can miss another file it has not loaded yet, and then offers Reload.

`smokeWebSite` opens the site in a folder of a local server, in headless Chrome and without internet
(`tools/web_smoke.mjs`). It fails when a screen has no words, when a file is asked for outside the folder of its
build, and when a missing string file, font, map engine or `start.js` is not said. Its server also breaks every file of the start once, twice and always. It also follows `404.html`, and drives
the file worker of the site through a reload, two tabs, a full storage and a Chrome killed during its writes.
A run ends after 8 minutes at most, and stops its Chrome and removes its profile however it ends.

`checkWebBundle` and `smokeWebSite` are part of `verifyWeb`. `checkWebBundle` fails on the demo sensor, on a missing
or changed file, on a source map, on a path of the computer that built it and on any file whose name is not in the list of `check_web_bundle.py`, which keeps
readings out in any format. It writes the sizes to `web/build/reports/checkWebBundle.txt`. CI runs it with a
version. Without one, a wasm file keeps the paths of the checkout in the names of private functions, so checkouts
can share the build cache (`WebConventions.kt`), and only those names, in its import section, may hold one.

## Publish

`.github/workflows/web-publish.yml` puts the site on GitHub Pages at `app.opensensor.space`. It starts by hand only. Whether
a merge to `main` publishes by itself is a later decision of the owner (#463).

```bash
gh workflow run web-publish.yml --ref main
```

| Job | What it does |
| --- | --- |
| `site` | Refuses with `tools/web_publish.py gate`, fetches the build that is online, runs `checkWebBundle` and `smokeWebSite` on the site with both builds and uploads that folder |
| `deploy` | Hands the artifact to Pages. It runs no code of this repository and is the only job that may write to Pages |
| `live` | Asks the public address for the page that `site` checked, every file of its build and an unknown address, for up to 11 minutes, since Pages lets a copy live for 10 |

- **When it refuses.** On another branch than `main`. When the newest `verify.yml` run of this very commit on `main` has no green
  `verifyWeb`, also while it still runs. A change of documents starts no such run, so start it with
  `gh workflow run verify.yml --ref main`. And while
  [privacy-policy-web.md](privacy-policy-web.md) calls itself a draft or speaks of approval above its first section, has no effective
  date or one that is still to come, or differs from the copy that ships. A date counts from 10:00 UTC of the day before, when it begins in
  the first time zone.
- **Version.** `0.0.<run>-<attempt>-<commit>`. Each run and each attempt has its own, so a commit published twice makes two folders.
- **The build before.** It comes from the live site, which has no expiry date as an artifact has. Each file must match `files.sha256`, and
  that list must match the name of its folder. This finds a damaged or incomplete copy. It does not prove who made the
  files, since the list comes from the same site.
  A build that is too large or too slow is refused as well. `checkWebBundle` compares it with its checksums and scans it for the demo sensor and
  public readings. The other rules count for the new build only, so a new rule does not stop a publish.
- **Without a build before.** The input `previous_build` is `keep` by default, and the run refuses when it cannot fetch the build whole.
  `leave out` asks for none, for the first publish, for a broken site and for a build that may not stay. A page that is still open on the
  old build then finds none of its files. It keeps its words, and offers Reload when it needs a file it has not loaded yet.
- **One at a time.** A second run waits. A third takes the place of the one that waits.

### Publish an update

The [policy](privacy-policy-web.md) is approved and has its effective date. When it changes, copy the file to
`feature/settings/src/wasmJsMain/composeResources/files/privacy/privacy-policy-web.md`.

1. Wait until `verifyWeb` is green for the newest commit on `main`.
2. Run `gh workflow run web-publish.yml --ref main`. It needs no input and keeps the build before.

A publish took 5 min 39 s on 2026-12-27, from the start of the run to the end of `live`. The site answered all the while.

### Go back

1. Open the last good run of `web-publish` in Actions and rerun its job `deploy`, or use
   `gh run rerun --job <id of that job>`. That deploys the files that run checked, and `live` runs again after it. It works for 14 days, as long
   as the settings of this repository let an artifact live. The bad build is then gone, so a page still open on it can miss a file and offers Reload.
2. To keep the files of the bad build for open pages, or up to 30 days after the run, choose Re-run all jobs on that run instead. It builds the
   old commit again under a new version, which takes longer. It keeps the inputs of that run. With `keep` it refuses when the build that is online
   cannot be fetched, and with `leave out` it drops it. Then take way 1 or 3.
3. Otherwise revert the change on `main`, wait for `verifyWeb` and publish. Choose `leave out` when the build that is online cannot be fetched.

Then check what is online with the version the `site` job of that run printed.

```bash
python3 tools/web_publish.py live 0.0.12-1-1a2b3c4d
```

The job also compares `index.html` with the one `site` checked. By hand that takes `--page` and its SHA-256.

Way 1 also goes forward again, with the job `deploy` of the newer run. Both ways were done on the live site on 2026-12-27, between
`0.0.2-1-d1095087` and `0.0.1-1-71bc40f9`.

| | Command | Page changed | `live` green |
| --- | --- | --- | --- |
| Back | 22:24:52 UTC+2 | 22:25:09 | 22:26:07 |
| Forward | 22:28:41 UTC+2 | 22:29:16 | 22:30:01 |

What a visitor sees, tried in headless Chrome on a Mac:

- **The site stays up.** The address was asked every 15 seconds or a little more and answered each time with one of the two versions.
- **A page that is open** stays on its version, goes on working with what it has loaded, and offers Reload when it needs another file.
  After going back, the files of the newer build answer 404 until it is online again.
- **A new tab** can open the version from before for up to 10 minutes, since the browser keeps `index.html` that long. A reload gets
  the one that is online. After a publish or going forward the version from before still works, since its files are kept.
- **After going back** a browser that still holds `index.html` of the newer build finds only the files it has in its cache. This case
  was not tried.

## Size and time to the first map

Measured on the live site on 2026-12-27, 00:07 to 00:43 UTC+2, version `0.0.1-1-71bc40f9`, in headless Chrome 159 on a Mac with a window of
1000 by 900. Cold is a new browser profile. Warm is a second visit right after it. The first screen is when the loading page goes, the first map
when the coast and borders are drawn.

| | Own files | From the two other hosts |
| --- | --- | --- |
| Cold | 8.8 MB | 1.7 to 1.9 MB |
| Warm | up to 0.15 MB | 1.2 to 1.5 MB |

The line from this Mac to GitHub Pages changed a lot from minute to minute, so each cold visit has its own speed, taken from its first two
`.wasm` files. Cloudflare answered with 2 to 3.9 MB/s before and after.

| Speed of GitHub Pages in that visit | First screen, cold | First map, cold |
| --- | --- | --- |
| 3.4 MB/s | 3.6 s | 8.6 s |
| 1.9 MB/s | 6.3 s | 10.3 s |
| 0.8 MB/s | 9.8 s | 12.4 s |
| 0.05 MB/s, two visits, with Chrome also held to 5 Mbit/s | 121 and 114 s | 164 and 133 s |
| 0.02 MB/s | 345 s | not within 400 s |

The five warm visits after a whole cold one showed the first screen after 0.8 to 4.0 s and the first map after 2.7 to 7.2 s, the slowest with
Chrome held to 5 Mbit/s. GitHub Pages lets the
browser keep a file for 10 minutes. After that it asks again whether the file changed. That case was not measured, and neither was a phone.

## Known limits

- Two fingers enlarge the page on Settings and its sheets. On Discover they zoom the map, so its sheet grows only with the
  browser's own zoom, Ctrl or Cmd and plus, or the zoom in the menu of a phone browser. Compose draws on a canvas, so the
  text size of the browser and its text only zoom change nothing.
- A sheet is no entry of the history. Back leaves the tab, and Forward finds the sheet still open. Escape and the sheet's own
  buttons close it.
- Compose for the web is Beta. Text editing in Arabic and phone keyboards have open bugs there.
- A reload reads the map ranges and the readings again, 1.4 MB for a first view on 2026-12-26. They are read with
  `cache: 'no-store'`, see [devices-and-discovery.md](devices-and-discovery.md). The app's own files come from the browser's cache.
- On a wide screen Settings is one column of 720 dp in the middle. The bottom bar spans the window.
- A policy inside the page cannot stop another site from framing it. That takes a header.
