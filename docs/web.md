# Web app

`:web` shows Discover and Settings in a browser, from the same shared modules as the phone apps. A browser pairs no
sensor and keeps no files, so there is no My devices tab and no Developer level. It is not published yet.

## What the host does

| Part | Code |
| --- | --- |
| Page, host rule, icon | `web/src/wasmJsMain/resources/index.html` |
| Language, browser check, loading and error text | `start.js` and `start.css` beside it |
| Unknown address | `404.html` beside it |
| Entry | `Main.kt`. It installs the air family, sets the map up (`configureWebMap`), opens the settings and makes the two controllers |
| Screen | `WebApp.kt`, the shared `AppShell` with two tabs inside `BrowserRoot` |
| Addresses, title, Back and Forward | `WebRoute.kt` |
| Pinch zoom of the page | `PageZoom.kt` |
| Map view, reading and window kept for the next visit | `WebDiscoverPrefs.kt`, in `localStorage` |

- **Start.** `start.js` checks for WebAssembly garbage collection and WebGL2 before it loads anything large. Without
  them it says so in English or Arabic. A file that does not load, or an error before the first screen, shows
  Try again. After 20 seconds the page says that it is still loading and offers the same. It goes away once the
  first screen is drawn and `start.js` holds the strings of every screen and the fonts in memory. A picture holds it for 5
  seconds at most. `index.html` has words and a link of its
  own for the case that `start.js` is missing.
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
- **Addresses.** `#discover` and `#settings`, so a plain server needs no rule for them and any folder works. A tab is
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
builds/<version>-<hash>/         start.js, start.css, icon.png, opensensor.js, its chunks, the .wasm files
builds/<version>-<hash>/composeResources/
```

`tools/web_site.py` makes it from the files of `wasmJsBrowserDistribution`. The hash covers the name and content of
every file in the folder, so a folder never changes and files of two builds cannot mix. Generated code reads the strings
by their place in the file, so a string file of another build would show wrong words. Only `index.html` can be old in
a browser's cache, and it then opens the build before, which `--previous` keeps.

| To publish | |
| --- | --- |
| Build | `OPENSENSOR_VERSION_NAME=1.2.3 ./gradlew :web:checkWebBundle`, which also asks for a version and refuses a path of the computer that built it |
| Lay out with the build that is online | `python3 tools/web_site.py web/build/dist/wasmJs/productionExecutable <new site> --previous <site online now>` |
| Check | `python3 tools/check_web_bundle.py <new site> --publish` |
| Upload | All of the new site at once. The version is under Settings, About and help |

`--previous` refuses a version that is already online with other files. A page left open over two deployments keeps
its words. It can miss another file it has not loaded yet, and then offers Reload.

`smokeWebSite` opens the site in a folder of a local server, in headless Chrome and without internet
(`tools/web_smoke.mjs`). It fails when a screen has no words, when a file is asked for outside the folder of its
build, and when a missing string file, font, map engine or `start.js` is not said. It also follows `404.html`.
A run ends after 5 minutes at most, and stops its Chrome and removes its profile however it ends.

`checkWebBundle` and `smokeWebSite` are part of `verifyWeb`. `checkWebBundle` fails on the demo sensor, on a missing
or changed file, on a source map and on any file whose name is not in the list of `check_web_bundle.py`, which keeps
readings out in any format. It writes the sizes to `web/build/reports/checkWebBundle.txt`. CI runs it with a
version. Without one, a local build keeps the paths of the checkout in the names of private functions, so checkouts
can share the build cache (`WebConventions.kt`).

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
