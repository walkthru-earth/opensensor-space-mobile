# Store compliance checklist (Google Play and App Store)

**Scope:** what the store forms ask and how this app answers. Permission timing, purpose
strings, privacy manifest, Data safety and privacy label answers, and the conservative decisions taken for
Discover and uploads before the first store submission.
**Code:** `app/src/main/AndroidManifest.xml`, `ui/permissions/`, `ios/App/Info.plist`,
`ios/App/PrivacyInfo.xcprivacy`, `PlatformNeedsTable` in `:core:thing`. **Related:** [screens.md](screens.md) (permission timing table),
[devices-and-discovery.md](devices-and-discovery.md) (network boundary, public feed, uploads).

Re-check the linked store pages before each submission. They change yearly.

## Current data posture

- Bluetooth LE and the local Wi-Fi (mDNS `_ossync._tcp`) reach only the user's own sensors.
- Readings and Parquet files stay on the phone. They leave only when the user shares or exports them
  through the system share sheet or document picker, or moves to a new Android phone with the system
  transfer. Android cloud backup carries only the settings and the last map view
  (`data_extraction_rules.xml`). iOS excludes the archive and the database from backups (`IosFiles.prepareRoot`,
  `openAppDatabase`), keeps LAN tokens on the device (`LanCredentials.swift`), and backs up settings and
  UserDefaults, which hold sensor peripheral ids and sync times.
- The name a person gives a sensor, in the Add sensor wizard or in Device settings, stays in the app settings (`SettingsKeys.NICKNAME_PREFIX`). It
  is not sent to the sensor, and leaves the phone only inside the settings backup above.
- The ids of sensors whose Add sensor wizard was closed can be of sensors of other people nearby. They stay in a file of
  their own (`DismissedSetupStore`) that is not in the backup of either phone. Android leaves it out of
  the cloud backup and of the transfer to a new phone (`data_extraction_rules.xml`, `BackupRulesTest`). iOS marks its folder as excluded from backup. The app
  sends the ids nowhere and logs none.
- **Help and feedback** in Settings opens the person's own email app with a draft to
  `hi@walkthru.earth` holding the app version, system version and phone model. The person sees it and
  sends it from that app, or not. The app transmits nothing. Checked again on 2026-12-26 with the row
  shown, **owner or counsel to confirm**.
  - Play Data safety. Collection is data the app transmits off the device, so the draft adds none.
    Handing data to another app counts as sharing unless the person starts that transfer and expects
    it, which is the case here ([Data safety help](https://support.google.com/googleplay/android-developer/answer/10787469)).
    No answer in the form changes.
  - App Store label. We read a mail the person sends from their own mail app as not collected by the
    app. Apple's optional disclosure does not cover it for certain, since it asks for data entered in
    the app's interface with the person's name shown
    ([App privacy details](https://developer.apple.com/app-store/app-privacy-details/)). If that
    reading is not accepted, declare "Email Address" and "Customer Support", linked to the user, for
    App functionality, no tracking.
- **Write the mail** on the page *Give this sensor away* opens a second draft the same way, to `hi@walkthru.earth`. It asks
  for the deletion of public files and holds the Thing ID of that one sensor, which the privacy policy asks for. The
  person sees it and sends it, or not. The app transmits nothing, so the two readings above hold for it too.
- No account, no analytics or crash reporting of our own, no ads. The Android sticker scanner brings
  Google's ML Kit usage logging with it, see [Google code scanner](#google-code-scanner). The only location permission is
  approximate, asked from Discover Near me or the area map's Use phone location.
  Both move the map. The area map turns a temporary fix into a cell to centre on, which also becomes
  the drafted cell when none is chosen. Only the drafted cell is sent, to the owner's sensor, after Save.
  The original fix is never stored or sent. No background location is requested.
  See [device-location.md](device-location.md).
- The app asks a server of ours at Cloudflare, `place.opensensor.space` or for the store for tests `place-dev.opensensor.space`, and only to get a place for a sensor
  or, at the store for tests, from when on its trips may be public ([below](#the-button-for-a-place)). Discover reads anonymous public files with read-only GETs
  (the OpenAQ aggregates and the basemap on `data.source.coop`, map glyphs and sprites on
  `protomaps.github.io`), all under the "Show public sensors" switch. The switch is
  on by default, so the first open of Discover reads the aggregates and the basemap. No request
  leaves before the saved switch is read, and none while it is off. The app bundles no sample
  readings (`:app:checkNoCellsFeedShipped`).
- The readings of Discover follow a redirect only on the scheme, host and port first asked, and a
  board template follows none, so no other host learns of the phone from them. The basemap is
  different. MapLibre loads its map file, lettering and symbols itself and follows a redirect to another host on both
  phones. That host then sees the network address and which map pieces were asked for. The privacy policy
  and the in-app note say so.
- The phone uploads no readings or files. The board can upload its own files, set from the Cloud upload card
  of that device (`CloudUploadCard`, `DeviceUploadController`). There are two options (owner decision,
  2026-12-28). An owner with object storage uses their own. An owner without it can ask Walkthru.Earth for a
  place on source.coop, and what is there is public under CC BY 4.0. Upload is off by default and `up.on=1`
  goes out only after a confirmation that lists what is uploaded and states CC BY 4.0
  (`DeviceConfigDialog.UploadConsent`, `upload_on_consent`). For a hosted place it also says that source.coop
  hosts the files in a place Walkthru.Earth runs, that they are public and that indoor readings can show when people are home
  (`upload_on_consent_hosted`). A sensor set to Moving needs one more yes there, to a notice with a tick that says its files show trips to everyone
  (`DeviceConfigDialog.PublishTrips`, owner decision, 2027-01-01). *Test upload* and *Try again now* there ask first too, and nothing is sent when the app
  cannot read what the sensor holds (`DeviceUploadController.begin`). The change to Moving is not sent then either (`TripRule`). One small gap is left and named in
  [Cloud upload from the board](devices-and-discovery.md#cloud-upload-from-the-board). Write
  keys stay in memory on the phone and go only over bonded Bluetooth in pairing mode random or fixed
  (`uploadSecretsAllowed`, `DeviceSession.setConfig`). From an owner's own storage nothing reaches us. A
  hosted place is ours, so its files reach us and everyone else. The store answers for that are open, see
  [Proposal for hosted uploads](#proposal-for-hosted-uploads) and
  [Decisions for Discover and uploads](#decisions-for-discover-and-uploads).
- Under the same "Show public sensors" switch, the app may make an anonymous, read-only GET for a
  board template a synced file names and the phone lacks, from the firmware template host on
  `raw.githubusercontent.com`, and keeps it only when its SHA-256 matches the file footer. Each
  template is tried at most once per app run, so a later run may retry a failed GET or fetch a
  template whose cached copy is gone. The URL path names the board model, the firmware commit and
  the template dict, all public firmware values, so the host sees the sensor kind with the IP
  address. It sends no device identifier and no user data (`TemplateHrefs`,
  `docs/history-pipeline.md`).

## Google Play

| Item | Answer today | Evidence |
| --- | --- | --- |
| Target API | Targets 37. Play requires API 36 for new apps and updates from 2026-08-31 ([target SDK](https://developer.android.com/google/play/requirements/target-sdk)) | `build-logic` `OpenSensorConventions` |
| 16 KB memory pages | Supported. Play stops updates without it from 2027-02-01 ([page sizes](https://developer.android.com/guide/practices/page-sizes)). Not run on a phone in 16 KB mode yet | `tools/check_page_size.py` |
| Device filter | Play hides the app from devices without Bluetooth LE. Discover works without a sensor, but the app is made to read sensors, so that stays required. Location and a portrait screen, which a permission and the scanner's activity imply, are declared optional, and the camera is not asked for. Near me and Use phone location report no location on a device without the service | `AndroidManifest.xml`, `tools/check_required_features.py` |
| Runtime permissions | Asked in context from the action that needs them, never at launch (`PermissionTriggers`). In-app rationale only when `shouldShowRequestPermissionRationale` is true. Settings link on Android after a denial that an earlier rationale or request proves permanent (a dismissed first prompt stays quiet) and after a reported denial on iOS, for Bluetooth, Local Network, Near me location and the iOS sticker camera | `:ui:permissions` (`PermissionFlow`, `PermissionTriggers`, `PermissionFlowTest`), `app/.../ui/permissions/RuntimeAccess.kt`, `ios/App/BluetoothCompanion.swift`, `ios/App/LanPolicy.swift` |
| Location | Only `ACCESS_COARSE_LOCATION`, asked on the Near me or area map Use phone location tap, foreground only. `BLUETOOTH_SCAN` carries `neverForLocation`. No fine or background location, so no Play location declaration. The original fix never leaves the phone. A chosen H3 cell is deliberately sent to the owner's local sensor. Review store form answers for this device-to-device flow and the selected precision before submission | `ManifestPermissionsTest`, `ui/map/.../NearMe*.kt`, `ui/map/.../CellPicker.kt`, `PickerPrivacyTest` |
| Location in map requests | **Owner or counsel to confirm.** After Near me, and on the area map after Use phone location, the map loads tiles around the user, so `data.source.coop`, or a host it redirects to, sees that part of the map with the IP address. Near me opens at zoom 10.5, the area map at zoom 14, where one tile covers about 6 km² at the equator, 3 km² at latitude 45 and 1.5 km² at latitude 60. Our reading is that this is not "Approximate location", because the request names a map tile and not a position, the same request goes out when anyone pans there, and the host uses it to serve the tile. If that is not accepted, declare "Approximate location", or "Precise location" where the tile is below 3 km², as collected for App functionality, optional | `NearMe.kt` `NEAR_ME_ZOOM`, `CellPicker.kt` `PICK_ZOOM` |
| Prominent disclosure | Not required. It applies when an app collects personal or sensitive data in a way users would not expect. The user starts every share, and turns on a board upload only after a confirmation, which for a hosted place says that the files are public and who hosts them. *Test upload* at a hosted place has a confirmation of its own. The scanner's usage logging is disclosed in the privacy policy. Recheck this answer while the scanner ships | Play [User Data policy](https://support.google.com/googleplay/android-developer/answer/10144311) |
| Data safety form | "Yes", the app collects data, because the sticker scanner does. "No data collected" is not supported while it ships. Answers in [Google code scanner](#google-code-scanner). The readings on the phone are not collected, since data processed only on the device is exempt, and data the user sends with the share sheet is not sharing. The button for a place adds the purpose App functionality to Device or other IDs, see [The button for a place](#the-button-for-a-place). Files a board uploads to our place at source.coop need more answers, see [Proposal for hosted uploads](#proposal-for-hosted-uploads) | Play [Data safety help](https://support.google.com/googleplay/android-developer/answer/10787469), `app/build.gradle.kts` |
| Encryption in transit | "Yes" for the scanner data, which Google says ML Kit sends over HTTPS. The LAN stream to the user's own sensor is not encrypted and stays on the local network. We read that device-to-device flow as outside this question. If counsel decides that it is collection, the saved area cell is declared too and this answer becomes "No" | [ML Kit disclosure](https://developers.google.com/ml-kit/android-data-disclosure), `docs/transports.md` |
| Health apps declaration | Required for every app on Play, also one with no health feature. Under App content in Play Console. **Owner decision before submission.** The app shows sensor values against the WHO air quality steps with short general advice, asks for no health data and uses no health permission. Proposed answer, no health features. If the owner or counsel reads the WHO steps and advice as a health feature, pick the closest category in the form. The Health Content and Services policy then also asks for a "not a medical device" disclaimer in the store description and a reminder to consult a healthcare professional | Play [Health apps declaration](https://support.google.com/googleplay/android-developer/answer/14738291), [Health Content and Services](https://support.google.com/googleplay/android-developer/answer/16679511) |
| Privacy policy | A public URL in Play Console, and a link or the text in the app. Settings, *About and help*, *Privacy policy* shows the bundled draft until `opensensor.privacyPolicyUrl` is set, then opens that page. Building a Play bundle fails while it is blank | `PrivacyPolicy.kt`, `checkStorePrivacyPolicy` |
| Data deletion | No account. Answer that no deletion request is offered for the scanner data, which goes to Google and not to us. Hosted files change this answer, see [Proposal for hosted uploads](#proposal-for-hosted-uploads). Forget removes a sensor's enrollment and access credentials. Archived readings stay until app storage is cleared or the app is uninstalled. Settings removes old format files on request | `DeviceLinkOwner.forget`, `DevicesBridge.forgetNow`, `AppDelegate.forget` |
| Account deletion | Not applicable, no account | |
| Foreground service | `connectedDevice` for a transfer from the user's own sensor, `dataSync` when Android refuses it and for Auto-sync. Fill the Play Console foreground service declaration with this use and a short video of a sync with its notification. Android 15+ limits `dataSync` to 6 hours a day, far above one transfer. **Open before submission.** Play describes `dataSync` for user-initiated transfers and refuses a video of an automatic one ([foreground services](https://support.google.com/googleplay/android-developer/answer/13392821)). The Auto-sync worker runs on a schedule as `dataSync`, so declare it honestly, or move it to `connectedDevice`, which covers data transfer with an external device, after the phone check in [Before Auto-sync moves](#before-auto-sync-moves-to-connecteddevice) | Manifest comment, `SyncForegroundService` |
| `POST_NOTIFICATIONS` | Asked when the user starts a sync or turns on Auto-sync or wake when nearby. A denial only hides the progress notification | `TodayRoute`, `FilesRoute`, `DeviceRoute`, `ScanScreen` |
| `ACCESS_LOCAL_NETWORK` (API 37) | Asked from My devices Scan or a Wi-Fi action on the Device screen. A denial leaves Bluetooth available | `ScanScreen`, `DeviceRoute` |
| Companion device permissions | Normal permissions, effective only while an associated sensor is near, after the user approves the system dialog | Manifest comment |
| `RECEIVE_BOOT_COMPLETED`, `WAKE_LOCK` | Re-arm the Wi-Fi trigger after boot. Wi-Fi lock only during a LAN transfer | Manifest comment |
| Camera | Not declared. Barcode scan runs in Google Play services' own UI | Manifest `meta-data` |
| Languages | Store listing in English and Arabic. The app offers both in Settings and in the system per-app language picker (`android:localeConfig`). Arabic store text needs the same native review as the app copy | `res/xml/locales_config.xml`, `res/values-ar/` |

### Before Auto-sync moves to `connectedDevice`

`SyncWorker` asks for `dataSync` today. A change to `connectedDevice` touches the type in `SyncWorker`, the
type of WorkManager's `SystemForegroundService` in the manifest, and the fallback, so check it on phones with
Android 14 or later, and Android 16 for the job quota. Turn Auto-sync on, lock the phone and leave the app
closed, then run a scheduled sync and an early one from each trigger (sensor in range, Wi-Fi arrival, advertised
files), over Bluetooth and over Wi-Fi. Each time read in logcat whether Android accepted the foreground start or the
worker fell back to a plain job, and check that the transfer survives several minutes with the screen off, that
the notification and its Stop action work, and that the files verify. Repeat with Bluetooth denied, with local
network access denied (Android 17) and with both, because Android refuses `connectedDevice` with a `SecurityException` when no
matching permission is held, and the worker must still finish. Finish with a long first sync. Only then change
the declaration in Play Console and record its video.

### Google code scanner

`com.google.android.gms:play-services-code-scanner` (`DeviceRoute.kt`, `GmsBarcodeScanning.getClient`, no
auto zoom option set) reads the sensor sticker. The release runtime classpath brings `com.google.mlkit:common`,
`vision-common` and `barcode-scanning-common`, and the `com.google.android.datatransport` libraries with it. Google's
[ML Kit disclosure](https://developers.google.com/ml-kit/android-data-disclosure) (page dated 2025-05-14) names this
library and lists what ML Kit collects, for diagnostics and usage analytics. Play makes the app declare
what its libraries collect. Google does not say on that page whether the scanner is a bundled or a thin feature. We
read it as thin, because the scan runs in Google Play services, so the device identifier is declared too. That
is our interpretation. These answers map Google's list to the form by our reading, for the owner to confirm.

| Form item | Answer | From Google's list |
| --- | --- | --- |
| Device or other IDs | Collected, and for [the button for a place](#the-button-for-a-place) too | "Device identifier", which Google lists for thin features, and per-installation identifiers |
| App info and performance, Diagnostics | Collected | Latency, error codes, input and output size, API configuration, device model and OS, package name and version |
| App activity, App interactions | Collected | Event types such as initialization and detection |
| Purpose | Analytics | "Used for diagnostics and usage analytics" |
| Shared | No | Google says that ML Kit does not transfer the data to third parties |
| Processed ephemerally | No | Not stated by Google |
| Required or optional | Required | The app has no switch for it |
| Encrypted in transit | Yes | HTTPS |

Images are processed on the phone, and Google says it does not store the results or image data
([code scanner](https://developers.google.com/ml-kit/vision/barcode-scanning/code-scanner)), so no photo or sticker
value is declared. Removing or replacing the scanner is an owner decision. Without it, check whether "No data
collected" fits again.

## App Store

| Item | Answer today | Evidence |
| --- | --- | --- |
| Purpose strings | `NSBluetoothAlwaysUsageDescription` "Finds and connects to your opensensor devices nearby to copy their readings." `NSLocalNetworkUsageDescription` "Finds your opensensor devices on your Wi-Fi to sync faster." `NSBonjourServices` `_ossync._tcp` only. `NSLocationWhenInUseUsageDescription` "Centres the public map or sets an approximate sensor area when you ask. Only the selected area is sent to your sensor." with `NSLocationDefaultAccuracyReduced` true, asked only from the Discover Near me or area map Use phone location tap. `NSCameraUsageDescription` "Reads the barcode on your sensor sticker. No picture is kept.", asked only from the Scan tap on the sensor sticker card | `ios/App/Info.plist` |
| Purpose strings, Arabic | The same purpose strings in Arabic, in the `InfoPlist.xcstrings` string catalog, which Xcode compiles to `ar.lproj/InfoPlist.strings`. English stays identical to `Info.plist` (`TranslationsTest`) | `ios/App/InfoPlist.xcstrings` |
| Languages | App Store localizations English and Arabic. `CFBundleLocalizations` lists en and ar, `knownRegions` adds ar, so iOS offers Arabic in the app's Language setting | `ios/App/Info.plist`, `project.pbxproj` |
| Prompt timing | `CBCentralManager` is created at launch only when Bluetooth access is already allowed, so no prompt shows. Without access it is created on the first tap that needs Bluetooth, such as My devices Scan. `NWBrowser` starts from My devices Scan, from an automatic My devices scan when Bluetooth access was already held. The first real browse can trigger the Local Network prompt. Notifications are asked only from the tap that turns an Auto-sync switch on, and only while iOS has never asked. A denial keeps the switch on and only hides the summary. The camera is asked only from the Scan tap on the sensor sticker card in Device settings (`UserAction.SCAN_STICKER`, `AccessKind.CAMERA`), straight to the system prompt with no in-app rationale, as for Bluetooth, Local Network and location. A refusal leaves a note on the card, a later tap offers Settings, a restricted camera gets the note only, and typing the sticker always works. Launch shows no prompt | `BluetoothCompanion.swift`, `LanDiscovery.swift`, `AutoSyncSwitch.kt`, `StickerScan.kt`, `StickerScanner.swift`, `AppDelegate.swift` |
| Privacy manifest | `PrivacyInfo.xcprivacy` in the app bundle. Tracking false, no tracking domains. One collected data type, Device ID, for [the button for a place](#the-button-for-a-place). Required reason APIs, file timestamp `C617.1` (`stat`, `fstat`, `attributesOfItem` on files in the app container) system boot time `35F9.1` (`ProcessInfo.systemUptime` for elapsed transfer timing) UserDefaults `CA92.1` (`NSUserDefaults` holds the Discover map camera, chip choices, app settings, the Auto-sync switches with their last run times, and the retry count, read only by this app) and disk space `E174.1` (volume available capacity keys in `IosStorageBudget` and `IosExportSpace`, checked before writing archive and export files, never shown or sent). No keyboard APIs found in the binary. The unsigned archive imports no required reason API outside these four categories, embeds no framework or dynamic library, and links nothing on Apple's [SDK list](https://developer.apple.com/support/third-party-SDK-requirements/), so this one manifest covers the linked libraries too (checked 2026-12-24). The camera (VisionKit `DataScannerViewController`, AVFoundation authorization status) is not a required reason API, so the sticker scan adds no entry. No collected data type either, since frames stay inside VisionKit and only the parsed sticker text is kept on the phone and sent to the user's own sensor | [Apple required reason APIs](https://developer.apple.com/documentation/bundleresources/describing-use-of-required-reason-api) |
| Privacy policy | A public URL in App Store Connect and a link in the app. The same Settings entry and `opensensor.privacyPolicyUrl` as Android. A non-Debug Xcode archive fails while it is blank | `PrivacyPolicy.kt`, `checkStorePrivacyPolicy` |
| Privacy nutrition label | Device ID for App functionality, for [the button for a place](#the-button-for-a-place). "Data Not Collected" holds only without the button and the hosted option. With that option we propose another label, see [Proposal for hosted uploads](#proposal-for-hosted-uploads). The iOS sticker scan is Apple's VisionKit, with no Google library, and a board can upload to the owner's own storage without us. The answer also rests on two points to confirm, what our source.coop account can see (decision 2), and that a map tile request around the user is not "Coarse Location". We read it as not, for the reasons in the Google Play row Location in map requests. Otherwise declare "Coarse Location" for App functionality, not linked, no tracking | [App privacy details](https://developer.apple.com/app-store/app-privacy-details/) |
| Export compliance | `ITSAppUsesNonExemptEncryption` false. Only OS encryption (BLE pairing, Keychain, file protection) | `Info.plist` |
| Background modes | `processing` and `bluetooth-central`, used only while a sensor's Auto-sync switch is on. No `fetch`, `audio` or `location` mode. `BGTaskSchedulerPermittedIdentifiers` lists `space.opensensor.app.autosync` (the scheduled `BGProcessingTask`) and `space.opensensor.app.sync.*` (Collect all as a `BGContinuedProcessingTask` on iOS 26 and later) | `Info.plist`, `BackgroundSync.swift` |
| App Review note, background | "opensensor.space copies air quality files from the user's own sensor to this phone. The phone uploads no readings and no files. The sensor itself can upload its files to storage its owner sets up, or to our place at source.coop, which hosts them, where the files are public under CC BY 4.0. This is off by default and turned on only after a confirmation that says so. Background Processing is used only for sensors whose Auto-sync switch the user turned on in that sensor's settings. About every 15 minutes, when iOS allows, the app copies new files from those sensors over the home Wi-Fi, or over Bluetooth LE to a sensor this phone already paired with. It never scans for other devices. Bluetooth LE background (bluetooth-central) lets iOS reconnect to such a paired sensor when the phone comes near it, so files are copied then. Collect all on My devices keeps going after the user leaves the app on iOS 26 and later, as a continued processing task with system progress and a Cancel button. A sync the user starts on a sensor page uses only the short time iOS gives an app after it leaves the screen. When iOS ends that time the sync stops, keeps the bytes it copied and continues when the user returns. A notification summarises new files or failures. Turning every Auto-sync switch off stops all scheduled background work and Bluetooth reconnects." Attach a short screen recording of the switch, Collect all and the summary at submission | `Info.plist`, `BackgroundSync.swift` |
| App Review note, camera | "The camera is used only in a sensor's Sensor settings, when the user taps Scan on the sensor sticker card. It reads the barcode printed on the user's own Plantower sensor, so the user does not have to type it. No photo or video is stored or uploaded. Only the decoded sticker text is kept, and the user can always type it instead." Show the Scan tap and the system camera prompt in the review recording | `StickerScanner.swift`, `StickerScan.kt` |
| App Review note, place for a sensor | "Share with everybody, in the Cloud upload card of the Sensor settings of a sensor, can offer a place for its files. It asks for a public name first. It needs a sensor that is set to Fixed, has a location, and has no storage yet or has lost the key of our place, and it shows only while our service takes new sensors. The button Open the page opens place.opensensor.space, a page of ours, in the browser of the phone. There is no account and nothing to pay. The page says that everyone can read all files of the sensor under CC BY 4.0, also those already on it, that they can show when somebody is home, and how to ask for a removal. When the user comes back to the app, it sends the ID of the sensor and a random number to our service at Cloudflare, also without a yes, as the app cannot know that. Only after a yes on the page does it get a key for this one sensor. It sends the key to the sensor over paired Bluetooth and turns the upload on. The sensor uploads, not the phone. Stop sharing on the same page turns the upload off. Show public sensors in Settings, turned off, stops these requests. Files are removed by email to hi@walkthru.earth." The button needs a sensor, so attach a recording of the whole way with the page in the browser | [The button for a place](#the-button-for-a-place), `HostedPlaceController.kt`, `PlaceBlock.kt` |
| Account deletion (Guideline 5.1.1(v)) | Not applicable, no account | |
| Tracking (ATT) | No tracking, no IDFA | |

## Huawei AppGallery

**Not confirmed from Huawei's own pages, as of 2026-12-24.** They load only in a browser with scripts, so
every Huawei rule here and in the owner steps comes from search result text. The links are the pages to
read. The owner checks each rule there and in AppGallery Connect once the account exists. The limits for the
texts and pictures in [store-listing.md](store-listing.md#limits) are the exception. They were read on Huawei's own pages on 2026-12-29.

| Item | Answer today | Evidence |
| --- | --- | --- |
| Package | Takes an APK or an AAB. Use the APK of the `v*` release, since Huawei installs it with our own signature. An AAB needs Huawei's App Signing, which holds a copy of the key and cannot change it later. The package must be 64-bit, and it is | [APK](https://developer.huawei.com/consumer/en/doc/app/agc-help-releaseapkrpk-0000001106463276), [AAB](https://developer.huawei.com/consumer/en/doc/app/agc-help-releasebundle-0000001100316672), [App Signing](https://developer.huawei.com/consumer/en/doc/development/AppGallery-connect-Guides/agc-appsigning-newapp-0000001052418290) |
| Target API | No AppGallery minimum found. The app targets 37 | None |
| Google services | One feature needs them, the sticker scan. Without them the card says that the scan is unavailable and typing the sticker works. Bluetooth, Wi-Fi, location, the map and Auto-sync use Android and bundled code. Not run on a Huawei phone yet | `DeviceRoute.kt`, release manifest |
| Data collected by libraries | Must be in the privacy policy, so the scanner's ML Kit entry matters here too | [Google code scanner](#google-code-scanner) |

## Per kind gates (#227)

`PlatformNeedsTable` (`core/thing/.../PlatformNeeds.kt`) is the one table of what the store forms
read. `APP` is the shell without any kind, `OPENSENSOR_BOARD` the only kind today. Phone kinds are not
declared yet.

| Row | Android | iOS |
| --- | --- | --- |
| `APP` | `INTERNET` (Discover feed), `ACCESS_NETWORK_STATE` (Wi-Fi arrival for Auto-sync, `HttpEngine` requests of the map), `ACCESS_COARSE_LOCATION` (Near me) | `NSLocationWhenInUseUsageDescription`, `NSLocationDefaultAccuracyReduced`, file timestamp `C617.1`, disk space `E174.1`, boot time `35F9.1` (archive, storage budget and elapsed time serve every kind), UserDefaults `CA92.1` |
| `OPENSENSOR_BOARD` | Bluetooth scan and connect, `ACCESS_LOCAL_NETWORK`, foreground service with `connectedDevice` and `dataSync`, `POST_NOTIFICATIONS`, `WAKE_LOCK`, the four companion permissions, `RECEIVE_BOOT_COMPLETED`, `ACCESS_COARSE_LOCATION` (Use phone location) | Bluetooth, Local Network, camera and location usage strings, `NSLocationDefaultAccuracyReduced`, Bonjour `_ossync._tcp`, modes `processing` and `bluetooth-central`, both task ids, UserDefaults `CA92.1`. No entitlements |

- `ManifestPermissionsTest` (`:app` host test) reads the variant's merged manifest, so a permission a
  library or plugin module manifest brings in counts too. It checks the `uses-permission` set and every
  service's `foregroundServiceType` against `AppFamilies.KINDS`. The one extra name it
  allows, by exact name, is androidx.core's `space.opensensor.app.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`,
  a signature permission the app declares for its own not exported receivers.
- `IosBundleGateTest` (`:ios:shared`, iOS simulator in `verifyIos`) checks the gated Info.plist keys
  (every usage string plus `NSLocationDefaultAccuracyReduced` and `NSSupportsLiveActivities`),
  `NSBonjourServices`, `UIBackgroundModes`, `BGTaskSchedulerPermittedIdentifiers`, the privacy
  manifest API reasons and collected data types, and the keys of every `CODE_SIGN_ENTITLEMENTS` file
  against `AppFamilies.KINDS`. Tracking must stay off with no tracking domains. There is no
  entitlements file today, and a loose `.entitlements` file in `ios/App` fails the test.
- Both fail when a file has an entry no enabled kind declares, when a declared entry is missing, and
  when an enabled kind has no row.
- A new permission, service type, usage string, mode, entitlement or privacy entry lands in its kind's
  row in the same release as the feature, with its row in the store tables above and an updated
  review note.

## Decisions for Discover and uploads

Two kinds of upload must not be mixed up. The board's upload to the **owner's own storage** or to a **place
of Walkthru.Earth hosted by source.coop** is in the app today (decision 3). The **public opensensor feed**, which would show opted-in sensors to everyone on Discover, is not
built, and decision 9 and the publishing parts of decision 1 are the rules for when it ships. Owner decisions are recorded in
[devices-and-discovery.md](devices-and-discovery.md#owner-decisions-and-open-questions). Where a
question was still open, the safest choice is taken. These are product rules, not legal advice.
Have counsel read the privacy policy before the first public release.

1. **Published cells are H3 resolution 8** (owner decision, on average about 0.74 km²
   with an edge of about 530 m). Every published Thing, fixed or
   moving, carries res 8, and no publisher coarsens it. Play's Data safety guidance treats
   location finer than about 3 km² as precise, so a published res 8 cell is declared as precise
   location on Play once the public feed ships. Apple calls location precise from about three decimal
   places of latitude and longitude (about 100 m). A res 8 cell is coarser than that, so by our
   reading it stays "Coarse Location" on the App Store. Have counsel confirm both answers before
   the first public feed release. A file whose cells are not res 8 is not published. Each File Item
   states its own precision in its Anonymized Location fields (`anon:size`, `anon:warning`).
   `devices-and-discovery.md` privacy rule 2 says the same.
2. **Feed hosting is source.coop** (owner decision, Radiant Earth partnership on AWS Open Data).
   Requests carry no cookies, no query identifiers and load no third-party scripts. The hosts
   see the IP address and may keep logs. The app sends us no copy of a request. The feed sits under our own
   `walkthru-earth` account, so the owner must check what that account can see, such as access logs or
   download figures. Confirm in writing with Radiant Earth what source.coop and AWS log for public reads. Host the basemap the same way. If logs that reach us
   cannot be avoided, declare them. Play Data safety "Device or other IDs" and Apple "Device ID", both for
   App functionality, not linked to the user, no tracking. Never add a tracking domain to the
   privacy manifest.
3. **Uploads are opt-in per device and off by default**, with one confirmation (owner decision).
   The board uploads to the owner's own storage or to a place of Walkthru.Earth hosted by source.coop. The confirmation for
   own storage lists every
   reading, the resolution 8 cell, the Thing ID, the file footer with the device ID, the sensor
   serial number, the owner fields and that files of a moving sensor can show where a person was and when, states CC BY 4.0 and says that anyone can see files in a public bucket and that they cannot be taken
   back. The confirmation for a hosted place says instead of the moving part that files made while Moving are taken only after a yes of Walkthru.Earth, and in addition that source.coop hosts the files in a place that
   Walkthru.Earth runs, that they are public under CC BY 4.0 for anyone to use, that indoor readings can show when people are home, that the owner can ask for removal and
   that copies cannot be called back. Every save at a hosted place turns upload off, so
   this confirmation always comes first. For a sensor set to Moving a notice about its trips with a tick follows it. The switch or *Forget storage* in that device's settings stops it, and files already uploaded stay
   where they are. With the owner's own storage the board sends the files, not the app, and no copy reaches us, so we
   read it as outside what the app collects or shares. Have counsel confirm that. A hosted place is ours, so
   that reading does not cover it, see [Proposal for hosted uploads](#proposal-for-hosted-uploads). The public feed is not built. It
   publishes less (readings, the cell and the public name, never the Thing UUID or device ids), and
   "Stop sharing" stops publication from the next UTC day. The privacy policy keeps a contact for legal removal requests, since a device's series
   may still be personal data under laws such as the GDPR. When the public feed ships, update both store forms in
   the same release.
   - Play Data safety. Collected and shared, "Precise location" (the res 8 cell, rule 1) and
     "Other app activity or Other" (sensor readings), purpose App functionality, optional,
     encrypted in transit (HTTPS).
     Answer the deletion question as stated above, with the legal request contact.
   - App Store label. "Coarse Location" and "Other Data", not linked to the user, not used for
     tracking.
4. **Export compliance.** HTTPS through the platform stacks only. No custom cryptography.
   `ITSAppUsesNonExemptEncryption` stays false.
5. **Privacy policy.** [privacy-policy.md](privacy-policy.md) is the draft to host at a public URL
   and link in Play Console, App Store Connect and the app. The owner commits to it at publish time,
   not before. The publisher is walkthru.earth and the contact is `hi@walkthru.earth`
   (`SUPPORT_EMAIL`, `feature/settings`). Still open are the effective date and the host. Until `opensensor.privacyPolicyUrl` in `gradle.properties` holds the public https address,
   Settings, *About and help*, *Privacy policy* shows the bundled draft on both phones. `checkStorePrivacyPolicy`
   then fails `:app:bundleRelease`, a non-Debug Xcode archive and the APK of a `v*` GitHub release. The rolling
   release and plain Xcode builds do not run it.
6. **Children.** Target audience 13 and over in Play's target audience form, and no claims of
   being made for children, so the Families policy and COPPA rules for child-directed apps do not
   apply.
7. **Play foreground service declaration.** Types `connectedDevice` and `dataSync`, same use. Description to paste: "Copies air
   quality data files from the user's own Bluetooth or Wi-Fi sensor to the phone when the user
   starts a sync, or on the schedule the user turned on per device. The transfer must finish
   while the screen is off. A progress notification with a Stop action is shown." The screen
   recording for `connectedDevice` shows the in-app pairing and then Sync now with its notification,
   and is made at publish time. The schedule part has the open point of the Foreground service row.
8. **"Near me"** (owner decision). Android declares only `ACCESS_COARSE_LOCATION`, asked on the
   tap, never in the background. iOS uses When In Use with `NSLocationDefaultAccuracyReduced`.
   The fix only moves the map and may preselect the sharing cell, it is never stored or sent, so
   it is not collected. `ManifestPermissionsTest` expects `ACCESS_COARSE_LOCATION`
   and rejects fine and background location. The Android 17 location button (Jetpack
   `androidx.core.locationbutton`) is optional, not a targetSdk 37 rule, and it grants one time
   precise location, so the app keeps the standard coarse runtime prompt. The iOS privacy
   manifest needs no change, since the fix is not collected and location is not a required
   reason API.
9. **Public feed upload identity, not built.** No accounts or passkeys. A per-device P-256 key in the Android Keystore
   or iOS Keychain signs uploads. Platform signing for authentication keeps the export exemption.

## Proposal for hosted uploads

**A proposal, written on 2026-12-28. Nothing is submitted, and this is not legal advice.** The owner decided on
2026-12-28 that the answers for both store forms stay open until a lawyer has looked at them. The answers in the
tables above stay as they are until then.

A board that uploads to a place of Walkthru.Earth sends its files to us, and they are public. Neither Apple nor
Google says how to answer when a separate device sends the data and not the app. Their pages speak of data that
leaves the phone. The app does take part. It sends the area, the owner fields and the target to the board, and it
turns the upload on. So we propose the careful reading, which is to declare it.

**What the rules say**, all read on 2026-12-28.

| Source | Text | For us |
| --- | --- | --- |
| Apple, [App privacy details](https://developer.apple.com/app-store/app-privacy-details/), no date on the page | "Collect" is "transmitting data off the device in a way that allows you and/or your third-party partners to access it" for longer than the request needs | The area and the owner fields leave the phone and end at our place. Accessories are not named |
| The same page | "data collected on an ongoing basis after an initial request for permission must be disclosed" | The exception for optional data does not fit, since one confirmation starts an upload that goes on |
| Apple, [App Review Guidelines](https://developer.apple.com/app-store/review/guidelines/), last updated 2026-10-16, 5.1.1 (i) and (ii), 5.1.2 (i) | The policy must "describe how a user can revoke consent and/or request deletion of the user's data". Consent comes first, and personal data goes to a third party only with "explicit permission" | The confirmation, the switch, *Forget storage* and the policy text |
| Google, [Data safety](https://support.google.com/googleplay/android-developer/answer/10787469), newest entry of its change log 2023-12-05 | "Collect" means "transmitting data from your app off a user's device" | The same open question. Separate hardware is not named |
| The same page, for uploads to the user's own cloud storage | No declaration when the provider's terms apply and "your app never collects or accesses the data in question" | Fits the owner's own storage. Does not fit our place at source.coop |
| Google, [User Data policy](https://support.google.com/googleplay/android-developer/answer/10144311), no date on the page | Consent must be asked in the app, must "require affirmative user action" and must come before the data is collected | The confirmation does this. *Test upload* at a hosted place asks on its own |

**Proposed answers.** Google calls an area below 3 km² precise. Apple calls a location precise from three decimal
places, which is about 100 m, so a cell of 0.74 km² is coarse there (decision 1).

| Data in the hosted files | Play, Data safety | App Store, privacy label |
| --- | --- | --- |
| H3 cell. For a moving sensor a dated cell for each reading, which together show where a person was and when | Precise location | Coarse Location |
| Organisation and link, which can name a person | Name, and Other info for the link | Name |
| Site name, description and deployment ID | Other user-generated content | Other User Content |
| Thing ID, device ID and sensor serial number | Device or other IDs, which the scanner already declares | Device ID |
| Readings and technical figures | No type fits. Other user-generated content is the nearest | Other Data Types |

| Question | Proposed answer | Why |
| --- | --- | --- |
| Purpose | App functionality, on both | The owner asks for the upload |
| Play, optional or required | Optional for these uses. Device or other IDs stays required because of the scanner | Off by default, and the app works without it |
| Play, shared | Yes | Everyone can read the files. The exception for a clear confirmation may allow No, for counsel |
| Play, processed ephemerally | No | The files stay |
| Play, encrypted in transit | No, as the app works today | The board uploads over HTTPS. The area and the owner fields can go from the phone to the board over local Wi-Fi without encryption. Sending them over Bluetooth only would allow Yes |
| Play, deletion request | Yes, for the hosted files, with `hi@walkthru.earth` | Walkthru.Earth takes the files down within 30 days of the request (owner decision, 2026-12-28). Old versions can stay longer at Source Cooperative, which says it deletes them after 90 days. Copies of others stay |
| App Store, linked to the user | Yes | The name and the link stand beside the data |
| App Store, tracking | No | No advertising and no data broker |

Once a lawyer has looked at the answers and the owner agrees, these change in one step, both store forms, the tables above, `PrivacyInfo.xcprivacy`
(`NSPrivacyCollectedDataTypes` holds only Device ID today, for [the button](#the-button-for-a-place)) and its row in `PlatformNeedsTable`, which `IosBundleGateTest`
compares. Apple asks for the types [in the manifest too](https://developer.apple.com/documentation/bundleresources/describing-data-use-in-privacy-manifests).

**Decided by the owner on 2026-12-28**

- The address of the gateway is `https://upload.opensensor.space`.
- Walkthru.Earth removes hosted files within 30 days of a request. The policy says so.

**Decided by the owner on 2027-01-01**

- Everyone may publish a moving sensor at the hosted place, by choice, after the notice about its trips. The license is
  CC BY 4.0, as for all, and the notice says that any use is allowed. The app does not hide a home area and does not promise it.

**Still to decide**

1. The answers for both store forms, after a lawyer has looked at them. The lawyer also says whether an upload by the board is
   outside both forms.
2. Whether a hosted place may take raw rows at all. The rules for the public feed ask for hourly means, outdoor sensors
   only and at least three sensors in a cell ([Privacy rules](devices-and-discovery.md#privacy-rules)). A hosted place has none of this. It can
   show when people are at home.
3. Whether the dated cells of a moving sensor change an answer in the tables above, as they show the trips of a person. The
   types stay the same in our reading. For the lawyer too.

**Not confirmed**

- The gateway with a real sensor. It is deployed since 2026-12-28
  ([registry pull request 46](https://github.com/walkthru-earth/opensensor-registry/pull/46)), and no sensor has a place yet.
  The one for tests is deployed since 2027-01-01. Each hosted sensor has a folder of its own in one of two shared stores, the public network or the one for tests. The gateway can end one key and lets the files of one sensor be taken down
  alone. The board needs a firmware with `up.public_endpoint`
  ([firmware pull request 339](https://github.com/walkthru-earth/opensensor-space-firmware/pull/339)).
- What Cloudflare, which runs the gateway, keeps about a sensor that uploads. It sees the IP address of the sensor's
  network, and the policy says so. The gateway turns its own request log off (`observability` in
  `gateway/wrangler.toml`). The public pages of Cloudflare, read on 2027-01-01, answer a part of the rest. The
  [statistics of the domain](https://developers.cloudflare.com/waf/analytics/security-analytics/) hold a sample of the requests for up to 31 days on
  each plan below Enterprise, and we can filter it by IP address. So they can hold the IP address of that network together with
  the address of the file, which has the Thing ID in it, and the policy says that too. The account was not looked at. What Cloudflare keeps for itself
  follows its own privacy policy and was not checked.
- What stays at Source Cooperative after a removal. Its [infrastructure page](https://docs.source.coop/infrastructure), read
  on 2026-12-28, says that versioning is "Enabled on all buckets", "Non-current versions automatically deleted after 90
  days" and incomplete uploads "Cleaned up after 7 days". It does not say what happens to a deleted file or product, who can
  read an earlier version until then, or whether there are backups. The policy says only that.
- What stays on GitHub after a removal. The request, and the Thing ID in the git history of the registry and of
  `gateway/hosted.json`. The policy says so.
- What Source Cooperative and we can see about people who download the files, and whether it protects data as our policy does, which
  Apple asks for in 5.1.1 (i). Its terms and its privacy policy were not found.
- An upload from a real board to a hosted place.

### The button for a place

A tap opens a page in the browser. When the person comes back, the app itself sends the Thing UUID and a random receipt to
`place.opensensor.space`, or to `place-dev.opensensor.space` when the store for tests is chosen at the Developer level. It does so also without a yes, as the app cannot know that. Walkthru.Earth runs this service at Cloudflare.
Without a yes the service stores neither the UUID nor the receipt. It counts requests by IP address over 10 seconds, and the statistics of
Cloudflare can hold the IP address for up to 31 days. After a yes the service asks GitHub and Source Cooperative whether the UUID is public
already. With the key it stores one line for the sensor with its UUID, the version of the key, a check value of the yes, the time and the number of the notice.
Once the sensor uploads, the same line also holds how many files and how much data it sent, the name of its last new data file, and the results
of our checks. It has no name of a person and no network address. So these answers count as soon as an app with the button is in a store, also when
the answers above for the hosted files are still open. They are our reading, for the owner and the lawyer to confirm.

The button for public trips is for the store for tests alone, so only at the Developer level. It sends the same UUID and receipt there and nothing about where the
sensor was. The line then also holds from when on trips count, whether and when a first file had to wait, and the name, the day and the number of the last trip files. In our reading the
answers below stay the same.

| Question | Play, Data safety | App Store, privacy label |
| --- | --- | --- |
| Type | Device or other IDs, collected | Device ID |
| Purpose | App functionality, beside Analytics for the scanner | App Functionality |
| Required or optional | Optional for this use. The answer for the type stays Required because of the scanner | Not asked |
| Shared | No, in our reading. Cloudflare works for us as a service provider. **Open for the lawyer**, as after a yes our service also asks GitHub and Source Cooperative about the UUID | Not asked |
| Encrypted in transit | Yes, HTTPS | Not asked |
| Processed ephemerally | No, the line stays | Not asked |
| Linked to the user | Not asked | Yes, as the public files with the same UUID can hold a name |
| Tracking | Not asked | No |
| Deletion | By email to `hi@walkthru.earth`. The line can stay, so that the place stays ended | The same |

`PrivacyInfo.xcprivacy` names Device ID for this, with its row in `PlatformNeedsTable`.

**Notes for the reviewers.** Apple gets the row "App Review note, place for a sensor" of [App Store](#app-store). Its notes field takes
[4000 bytes](https://developer.apple.com/help/app-store-connect/reference/app-information/platform-version-information/), and the three
notes of that table fit together. Google asks how to reach [parts of an app](https://support.google.com/googleplay/android-developer/answer/9859455) that not everybody can open, under App content in Play Console.
Paste this there, with the link of the video. "Sharing needs a sensor. Open the sensor, then Sensor settings, Cloud upload, Share with everybody. A sensor set to Fixed with a location and no storage asks for a public name and then shows the button Open the page while our service takes new sensors. It opens a page of ours in the browser, which says what becomes public. After a yes there, go back to the app. It sets up the sensor over Bluetooth and turns the upload on. No account or payment. The video shows each step." Check both texts against the release, and send neither while the desk is closed, since
the reviewer would look for a button that is not there. How a reviewer without a sensor sees the app is still step 5 of [Owner steps](#owner-steps-in-order).

## Owner steps, in order

What only the owner can create or decide. No account is needed for the builds, which already come from a
`v*` tag ([build-and-release.md](build-and-release.md#releases)). Secret values never go in the repository,
an issue or a chat.

**First, for every store**

1. Decide who publishes, a person or an organisation. Apple and Google show that name. Both ask an
   organisation for a [D-U-N-S number](https://support.google.com/googleplay/android-developer/answer/13628312),
   which can take 30 days, so start here. The publisher is walkthru.earth, and `hi@walkthru.earth`
   is the contact email of each store listing. A personal Play account opened now needs a closed test with
   [12 testers for 14 days](https://support.google.com/googleplay/android-developer/answer/14151465) before production.
2. Let a lawyer look at the [Proposal for hosted uploads](#proposal-for-hosted-uploads) and decide it, then fill the open point of [privacy-policy.md](privacy-policy.md), the effective date, have it
   read by counsel, host it, and set `opensensor.privacyPolicyUrl`. Until then every `v*` tag fails.
3. Decide the Android signing key before the first upload to any store. We recommend the present release
   key everywhere, so an install from GitHub, Play or AppGallery can update from the others. Play signs a
   new app with its own key unless you [provide yours](https://support.google.com/googleplay/android-developer/answer/9842756),
   and that choice closes at open testing or production. Keep an offline backup of the key.
4. Decide on the sticker scanner. Keeping it means the ML Kit answers above and no scan on Huawei phones.
5. Decide how a reviewer without a sensor sees the app. The choices are a video, a loaned sensor, or a labelled demo in the
   release, which today's rule forbids.
6. Approve the listing text in English and Arabic, the screenshots and the icon. The text is a draft in
   [store-listing.md](store-listing.md), with drafts of the store icon and the feature graphic in [design/store](design/store). No screenshot is
   in the repository. The parts of the text that no phone run has shown are marked, and its command prints it without them.
7. Merge the version to ship, then push a `v1.2.0` style tag.

**Google Play**

1. Open the Play Console account and verify it. Then check that `space.opensensor.app` and the release
   certificate are registered. [Developer verification](https://developer.android.com/developer-verification)
   reaches all certified phones in 2027, so it covers the GitHub APK too.
2. Create the app and set the signing key of step 3. Then upload the `.aab` of the GitHub release by hand to
   internal testing, only after its whole release run is green and its checksum matches. The commands are in
   [build-and-release.md](build-and-release.md#upload-to-google-play).
3. Fill Data safety, Health apps, foreground service with its video, target audience and content rating from this page.

**Apple App Store**

1. Join the [Apple Developer Program](https://developer.apple.com/programs/enroll/), 99 USD a year.
2. Register the bundle ID `space.opensensor.app` and create the App Store Connect record.
3. Confirm the privacy label, export compliance and, for the EU, the
   [trader status](https://developer.apple.com/help/app-store-connect/manage-compliance-information/manage-european-union-digital-services-act-trader-requirements/).
4. Create an Apple Distribution certificate, an App Store provisioning profile and an App Store Connect
   API key. Then ask for the signing job, which does not exist yet.

**Huawei AppGallery**, rules [not confirmed yet](#huawei-appgallery) as of 2026-12-24, except the limits for texts and pictures

1. Open a HUAWEI Developer account and [verify it](https://developer.huawei.com/consumer/en/doc/help/identityverfication-0000001053292680).
   A person needs an identity document and a bank document, an organisation a business licence or a D-U-N-S number.
2. Decide whether to publish in mainland China. It asks for a copyright certificate, and may ask for an app filing.
3. Create the app and upload the `.apk` of the GitHub release by hand, after the same
   [checks](build-and-release.md#upload-to-google-play). Run it on a Huawei phone first.

**Secret names**

| Name | For | State |
| --- | --- | --- |
| `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`, `RELEASE_CERT_SHA256` | Signs the APK and the AAB | In use |
| `IOS_DISTRIBUTION_P12_BASE64`, `IOS_DISTRIBUTION_P12_PASSWORD`, `IOS_PROVISIONING_PROFILE_BASE64`, `APPLE_TEAM_ID` | Will sign the archive, in the `ios-release` environment | Proposed, nothing reads them |
| `APP_STORE_CONNECT_KEY_ID`, `APP_STORE_CONNECT_ISSUER_ID`, `APP_STORE_CONNECT_KEY_P8_BASE64` | Will upload to TestFlight, in the same environment | Proposed, nothing reads them |

Play and AppGallery need no secret while uploads are by hand.

## Gate before each submission

- [ ] The release run of the tag is green to the end, `publish` included, and the file to upload passed the [checksum and attestation check](build-and-release.md#check-a-downloaded-release).
- [ ] `ManifestPermissionsTest`, `IosBundleGateTest` and `PermissionFlowTest` (`:ui:permissions`, Android host and iOS simulator) pass, and any change to `PlatformNeedsTable` is reviewed against this page.
- [ ] Fresh install on a phone shows no permission prompt at launch (Android and iPhone), recorded in `docs/status.md`.
- [ ] Xcode Organizer privacy report of the archive matches `PrivacyInfo.xcprivacy`.
- [ ] Data safety form and App privacy answers match this page.
- [ ] At publish time, the privacy policy URL is live, set in `opensensor.privacyPolicyUrl`, has no placeholder left and matches what the release does.
- [ ] The publisher name walkthru.earth matches the registered company name and the Google and Apple developer accounts.
- [ ] Health apps declaration is filled in Play Console, with the owner's answer.
- [ ] ML Kit disclosure page is read again and the Data safety answers match it.
- [ ] At publish time, the Play foreground service declaration has its video.

## Private thing provisioning

This is a local sensor configuration action, not a developer-server upload. The owner taps a
cell on the area map and taps Save before the cell leaves the phone, and it goes only to the
owner's sensor. The resolution is fixed at 8, with no resolution menu
([device-location.md](device-location.md)). The location purpose string and trigger table include
both map centering and device setup. No phone coordinates, background tracking or remote reverse
geocoding is involved. Recheck store disclosures before submission. Public upload policy is a
separate flow with its own consent.
