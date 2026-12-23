# opensensor.space app privacy policy (draft)

Draft to host at a public URL and link from Google Play, the App Store and the app. Have counsel
review it before the first public release. Fill the placeholders in square brackets. Keep it in
step with [store-compliance.md](store-compliance.md). Until a URL is configured, both apps show the
sections below under Settings, About, *Privacy policy*, from a byte copy that
`BundledPrivacyPolicyTest` keeps equal to this file. The app shows plain text, so use only
paragraphs, `-` lists and bold in the sections.

## Publisher

Effective date [date]. Publisher [legal name], contact [privacy contact email].

## Summary

The opensensor.space app copies readings from your own sensors to your phone. The phone uploads
none of them. It has no account, no ads and no tracking, and we run no analytics. On Android,
Google's barcode scanner library can send usage data to Google. The app never asks for your precise
location. A sensor can upload its files to storage you own, only after you turn that on.

## Readings and files

The app reads files from sensors you connect over Bluetooth or your local Wi-Fi network and stores
them on your phone. They leave your phone only when you share or save them with your phone's own
tools, or move the app to a new Android phone.

## What the app sends to your sensor

- **Wi-Fi names and passphrases.** The app sends a passphrase only to your sensor, over the
  encrypted Bluetooth link, and does not store it.
- **Wi-Fi sync token.** The sensor gives the phone a token for syncing over Wi-Fi. The phone stores
  it encrypted and sends it only to that sensor.
- **Settings you save.** These include the area of the sensor, its country, and the place and
  owner details you type. They go only to your sensor. A nickname you give a
  sensor stays in the app's settings and is not sent to it.
- **Local Wi-Fi is not encrypted by the app.** When the app reaches your sensor over your Wi-Fi, the
  token, files and settings travel on your local network without encryption. Passphrases and storage
  keys never travel that way.

## Permissions

Each permission is asked only when you use the feature.

- **Bluetooth and local network** find and reach your sensors.
- **Notifications** show sync progress.
- **Approximate location** is asked when you tap Near me on the public map or the location button
  on a sensor's area map, and is used only while the app is open. It moves the map. On the area map it
  can also suggest the area it falls in when none is chosen. The location itself is never stored
  or sent. Your sensor gets only the area you choose, when you tap Save.
- **Camera.** On an iPhone the app asks for the camera when you tap Scan on the sensor sticker card. On
  Android the scan runs in Google Play services, and the app has no camera permission. The app keeps
  no picture.

The app remembers the last view of the public map. After Near me that view is the middle of a wide
area of about 36 km², not your location.

## Internet requests

Show public sensors in Settings is on when you install the app. While it is on, the app makes these
anonymous downloads.

- Public readings, when you open Discover, and the background of the app's maps, from
  data.source.coop.
- The map's lettering and symbols from protomaps.github.io.
- A sensor description from raw.githubusercontent.com, when a synced file names one the app does not
  have. The address names the sensor model, the published software version and the description's
  fingerprint.

Like any internet request, these reach the hosts with your IP address, and they show which part of
the map is being loaded. They carry no account, no name and none of your readings. We do not
receive the hosts' access logs. Turn off Show public sensors and the app makes none of these
downloads. Links you tap open in your browser, under the rules of the site they lead to.

## Google's scanner on Android

The sticker scan on Android uses the Google code scanner, part of ML Kit and Google Play services.
Images are processed on the phone. Google says the library collects device details, the app's name and
version, identifiers for the installation, performance figures, and event and error records, for
diagnostics and usage analytics, and sends them encrypted. Google Play services also downloads the
scanner itself. Show public sensors does not control this. You can type the sticker code instead of
scanning it. The iPhone app does not include this library.

## Uploads from your sensor

A sensor that supports it can upload its files to online storage you own. The sensor uploads, not
the phone. This is off until you turn it on for that sensor and confirm.

- **What is uploaded.** Every reading in its files, its area on a standard map grid, its public
  Thing ID, its device ID, the sensor serial number, and the owner title, provider, link and
  description. The area is an H3 resolution 8 cell of about 0.74 km². Where few people live, an area this
  small can point to a single home.
- **Licence.** The files are labelled Creative Commons Attribution 4.0.
- **Who can see it.** That depends on your storage. Files in public storage cannot be taken back.
- **Storage keys.** The phone holds the keys you type in memory and sends them to your sensor over
  paired Bluetooth. It never stores them, logs them or reads them back. The sensor keeps them.
- **Stopping.** Turn the upload off, or choose Forget storage to delete the settings and keys from the
  sensor. Files already uploaded stay in your storage, where you manage them. Revoke the key at your
  storage provider too.

The provider you choose handles those files under its own terms. We do not receive them from the app.

## Backups and moving to a new phone

- **Android cloud backup** can hold the app's settings, with your sensor nicknames, and the last map
  view, only on phones that can encrypt the backup. It leaves out your files, your sensor records and tokens.
- **Moving to a new Android phone** with the system transfer also copies your files, sensor records and
  history. The token arrives encrypted with a key that stays on the old phone.
- **iPhone backup** can hold the app's settings, with your sensor nicknames, the last map view and the Bluetooth identifiers
  and sync times of your sensors. It leaves out your files, the sensor database and tokens.

## Retention and deletion

Forget removes a sensor's saved record, Wi-Fi token, Auto-sync setting and map pin from the app.
Readings already collected stay on your phone until you clear the app's storage or uninstall the app.
Settings can also remove old format files and clear the History and map caches. There is no account to
delete. For a legal request, write to the contact below.

## Children

The app is not directed at children under 13.

## Changes

We will update this page and its effective date before the app behaves differently.

## Contact

[privacy contact email]
