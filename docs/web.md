# Web app

`:web` shows Discover and Settings in a browser, from the same shared modules as the phone apps. A browser pairs no
sensor and keeps no files, so there is no My devices tab and no Developer level. It is not published yet.

## What the host does

| Part | Code |
| --- | --- |
| Page, host rule, icon | `web/src/wasmJsMain/resources/index.html` |
| Language, browser check, loading and error text | `start.js` and `start.css` beside it |
| Entry | `Main.kt`. It installs the air family, sets the map up (`configureWebMap`), opens the settings and makes the two controllers |
| Screen | `WebApp.kt`, the shared `AppShell` with two tabs inside `BrowserRoot` |
| Addresses, title, Back and Forward | `WebRoute.kt` |
| Map view, reading and window kept for the next visit | `WebDiscoverPrefs.kt`, in `localStorage` |

- **Start.** `start.js` checks for WebAssembly garbage collection and WebGL2 before it loads anything large. Without
  them it says so in English or Arabic. A file that does not load, or an error before the first screen, shows
  Try again. The app takes the loading page away once the first screen has its words, after 5 seconds at most.
- **Addresses.** `#discover` and `#settings`, so a plain server needs no rule for them and any folder works. A tab is
  one entry of the browser's history. An unknown address is Discover.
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
```

The files are in `web/build/dist/wasmJs/productionExecutable`. Any static server can serve them, at its root or in a
folder, with no header of its own except `application/wasm` for `.wasm`. `OPENSENSOR_VERSION_NAME` sets the version
under About and help and in the address of `opensensor.js`, so a browser takes the script of a new build. The `.wasm` files
carry a hash of their content in their name.

`checkWebBundle` is part of `verifyWeb`. It fails on the demo sensor, on a file of public readings, on a missing file and
on a source map, and writes the sizes to `web/build/reports/checkWebBundle.txt`.

## Known limits

- Compose for the web is Beta. Text editing in Arabic and phone keyboards have open bugs there.
- A reload reads the map ranges and the readings again, 1.4 MB for a first view on 2026-12-26. They are read with
  `cache: 'no-store'`, see [devices-and-discovery.md](devices-and-discovery.md). The app's own files come from the browser's cache.
- On a wide screen Settings is one column of 720 dp in the middle. The bottom bar spans the window.
- A policy inside the page cannot stop another site from framing it. That takes a header.
