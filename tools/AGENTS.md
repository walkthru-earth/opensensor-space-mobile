# Tools

Host scripts and two Gradle modules. None of them ships in an app. See
`../docs/build-and-release.md` for the hooks, CI and release steps that call them.

| Path | What it does |
| --- | --- |
| `setup-hooks.sh` | Installs the pre-commit and pre-push hooks of `.pre-commit-config.yaml`, once per clone |
| `hooks/ktlint.sh` | The pre-commit ktlint run on the staged Kotlin files, with a pinned binary |
| `hooks/verify.sh` | The pre-push gate. Runs `./gradlew verify` unless `docs_only_push.py` says that the push needs none |
| `docs_only_push.py` | Decides whether every file changed since `origin/main` is one the `paths` of `verify.yml` skip. Every doubt runs the gate. The hooks job of `verify.yml` runs its `--self-test`, which also fails when a test reads a skipped document |
| `setup-signing.sh` | Creates the release keystore under `secrets/` and sets the GitHub Actions signing secrets. It never prints a password |
| `check_apk_abis.py` | Fails when an APK or AAB ships native code for an ABI the app does not support. `verify.yml` and `release.yml` run it |
| `check_page_size.py` | Fails when a 64-bit native library of an APK or AAB cannot load with 16 KB memory pages, or an AAB has no `BundleConfig.pb`. `verify.yml` runs it with `--self-test` and on the debug APK, `release.yml` on the release APK and AAB |
| `check_required_features.py` | Fails when an APK requires a device feature outside its list, declared or implied, since Play hides the app from devices without it. Reads `aapt2 dump badging`. `verify.yml` runs it with `--self-test` and on the debug APK, `release.yml` on the release APK |
| `check_manifest_constructors.py` | Fails when a class that the manifest of an APK names, a component or a library registrar in `<meta-data>`, is missing or lost its constructor without arguments to R8. Reads `aapt2` and `dexdump`. `verify.yml` runs its `--self-test`, `release.yml` runs it on the release APK |
| `check_no_demo.py` | Fails when a release APK or AAB, its R8 mapping or an iOS Release `.app` carries the debug demo sensor of `:core:demo`. `release.yml` runs it on the release APK and AAB. `verify.yml` runs it with `--expect-present` on the debug APK and the Debug simulator app. `ios-device-release.yml` runs it on the device Release app |
| `check_no_cells_feed.py` | Fails when a built APK, AAB or iOS `.app` bundles a cells file of the public feed. `verify.yml` runs it on the debug APK and the Debug simulator app, `ios-device-release.yml` on the device Release app, `release.yml` on the release APK and AAB |
| `check_live_key_drift.py` | Fails when the firmware has a LIVE dictionary digest the app fixtures do not know. `live-key-drift.yml` runs it |
| `check_discover_collection.py` | Fails when the live Discover Collection lists no cells file the app can draw. `live-key-drift.yml` runs it |
| `boot_simulator.py` | Boots an iOS simulator with a time limit and one retry on a fresh device. `ios-swift-tests.yml` runs it, and the hooks job of `verify.yml` runs its `--self-test` |
| `retry_unstarted_ios.py` | Decides whether a failed run only lacked a macOS runner. `retry-ios-runner.yml` runs it, and the hooks job of `verify.yml` runs its `--self-test` on the recorded runs in `fixtures/ios_retry.json` |
| `make_parquet_fixtures.py` | Builds the Parquet reader fixtures of `:core:parquet` with PyArrow as the oracle |
| `make_encoding_fixtures.py` | Builds the `DELTA_BINARY_PACKED` and `BYTE_STREAM_SPLIT` fixtures |
| `make_geoparquet_fixtures.py` | Builds the GeoParquet fixtures with PyArrow and DuckDB as oracles |
| `validate_parquet_samples.py` | Reads the files the Kotlin `ParquetWriter` tests write with PyArrow and DuckDB |
| `discover-fixture/make_hourly_fixture.py` | Writes the hourly cells fixture of the `:core:publicfeed` tests. Its numbers are made up, no app ships it |
| `discover-fixture/make_openaq_fixture.py` | Writes the OpenAQ aggregates fixture of the `:core:publicfeed` tests |
| `discover-fixture/make_basemap_style.mjs` | Writes the light and dark basemap styles of `:ui:map` |
| `places/make_places.py` | Writes the bundled offline place list of the map search from GeoNames cities15000 |
| `places/make_countries.py` | Writes the bundled offline country boundaries of the area map from Natural Earth 10m (public domain), about 1.36 MB, with DuckDB spatial |
| `store-graphics/make_store_graphics.py` | Draws the drafts of the store icon and the feature graphic in `docs/design/store/` from the peacock, the fonts and the colours of the app |
| `ci/requirements.txt` | The pinned `pre-commit` that the hooks job of `verify.yml` installs |
| `ios-linux/` | Builds the unsigned iPhone Release app on Linux with xtool and your own copy of Xcode ([ios.md](../docs/ios.md#build-on-linux)). `build.sh` is the command, and the Kotlin build phase of the Xcode project runs `embed.sh` on Linux. No CI job runs it |
| `web_site.py` | Lays the production files of `:web` out for a static server, each build in a folder of its own, and keeps the build before with `--previous` ([web.md](../docs/web.md)). `:web:webSite` runs it |
| `web_publish.py` | The decisions of `web-publish.yml`. Refuses a commit that is not ready, fetches the build that is online and checks the live address ([web.md](../docs/web.md), Publish) |
| `check_web_bundle.py` | Fails when that site holds the demo sensor, public readings, a source map or a file its list does not name, misses or changed one, or holds a path of the computer that built it. `--publish` also asks for a version, and refuses such a path in the name of a private function too. Runs the two checks above and prints the sizes. `:web:checkWebBundle` in `verifyWeb` runs it |
| `web_smoke.mjs` | Opens that site in headless Chrome without internet and fails when a screen has no words or a missing file is not said, or when the file worker of the archive loses or half writes a file. `:web:smokeWebSite` in `verifyWeb` runs it with the Node of the build |
| `ble-web-test/` | A bench page that shows if Chrome can pair with a board and read one file (#469). It only reads, and it is no part of the site. `:web:testBleBench` in `verifyWeb` tests it against a fake board. Its README has the steps for a real one |
| `web-test/` | The Karma settings, which also serve the Compose resources, the fixture reader and the HTTP range server that every module's browser tests share (`WebConventions.kt` in `build-logic`) |
| `ui-test/` | The helpers of the rendered Compose tests that run on the iOS simulator and in the browser (`ComposeWebConventionPlugin` in `build-logic`). `ui-test/android/` has `PhonePage`, a page on a small phone with large text, Arabic and a keyboard, for Robolectric tests, and `OwnFrames`, the frame clock below it, for a test with a window of its own |
| `pins/` | `:tools:pins`, tests that the version pins outside the version catalog agree (ktlint, pre-commit, the firmware commit, the vendored H3 and `h3-js`) and that the privacy policy names the hosts the code calls |
| `history-benchmark/` | `:tools:history-benchmark`, a kotlinx-benchmark of the History derive on a synthetic day. Its README has the commands, and its results do not qualify phone latency |

## Rules

- The `make_*_fixtures.py` builders and `validate_parquet_samples.py` run from the firmware
  checkout so its pixi environment supplies PyArrow and DuckDB. The `discover-fixture/` Python
  scripts, `places/make_places.py`, `places/make_countries.py` and `store-graphics/make_store_graphics.py` run with `uv run` from this repo. The header of each script
  gives the exact command.
- A generated fixture is committed with the script that wrote it. Regenerate it with the script,
  never by hand.
- Only `setup-signing.sh` touches `secrets/`. No other script reads it or `local.properties`.
- The Swift host checks are `../ios/tests/verify-native.sh`, see `../ios/AGENTS.md`.
