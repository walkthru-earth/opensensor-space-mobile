# opensensor.space app privacy policy (draft)

Draft to host at a public URL and link from Google Play, the App Store and the app. Have counsel
review it before the first public release. Fill the placeholders in square brackets. The app leaves
out a paragraph that still holds one, and a section with nothing else. Keep it in
step with [store-compliance.md](store-compliance.md). Until a URL is configured, both apps show the
sections below under Settings, *About and help*, *Privacy policy*, from a byte copy that
`BundledPrivacyPolicyTest` keeps equal to this file. The app shows plain text, so use only
paragraphs, `-` lists and bold in the sections.

## Publisher

- Effective date [date].
- Publisher [legal name].

## Summary

The opensensor.space app copies readings from your own sensors to your phone. The phone uploads
none of them. It has no account, no ads and no tracking, and we run no analytics. On Android,
Google's barcode scanner library can send usage data to Google. The app never asks for your precise
location. A sensor can upload its files to storage you own, only after you turn that on.

## Readings and files

The app reads files from sensors you connect over Bluetooth or your local Wi-Fi network and stores
them on your phone. They leave your phone only when you share or save them with your phone's own
tools, or move the app to a new Android phone.

Each reading can carry the area the sensor was in. A sensor set to Fixed writes the area you chose. A
sensor set to Moving writes the area from its own GPS for each reading, with the time. **Its files are
then a dated track of areas of about 0.74 km², which can show where a person was and when.** This stays
true for every copy you share, save or upload. The app asks before you share or save such files,
and before files that do not say how the sensor was set.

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
  or sent. From your phone, the sensor gets only the area you choose, when you tap Save. A sensor set
  to Moving uses its own GPS, never the phone's location.
- **Camera.** On an iPhone the app asks for the camera when you tap Scan on the sensor sticker card. On
  Android the scan runs in Google Play services, and the app has no camera permission. The app keeps
  no picture.

The app remembers the last view of the public map. After Near me that view is the middle of a wide
area of about 36 km², not your location.

## Internet requests

Show public sensors in Settings is on when you install the app. While it is on, the app makes these
anonymous downloads.

- Public readings for Discover and the background of the app's maps, from data.source.coop. The app opens
  on Discover, so these start when you first open it.
- The map's lettering and symbols from protomaps.github.io.
- A sensor description from raw.githubusercontent.com, when a synced file names one the app does not
  have. The address names the sensor model, the published software version and the description's
  fingerprint.

These hosts are run by others and see your IP address. The requests also show which part of the map is
being loaded, such as the area around you after you tap Near me, or around your sensor. They carry no
account, no name and none of your readings. The hosts may keep logs under their own policies. The app
sends us no copy of these requests.

For readings and sensor descriptions, the app contacts no other host, even when one of these points to
another. The map is different. These hosts can send a request for a map piece on to another host. That host
then also sees your IP address and which map pieces were asked for.

Turn off Show public sensors and the app makes none of these
downloads. Links you tap open in your browser, under the rules of the site they lead to.

Your sensor makes its own requests once you put it on Wi-Fi. To set its clock it asks your router and any
time server set on it, and if they do not answer, time.cloudflare.com. That host sees your network's IP
address. Show public sensors does not control this.

## Google's scanner on Android

The sticker scan on Android uses the Google code scanner, part of ML Kit and Google Play services.
Images are processed on the phone. Google says the library collects device details, the app's name and
version, a device identifier, identifiers for the installation, performance figures, and event and
error records, for diagnostics and usage analytics, and sends them encrypted. Google Play services also downloads the
scanner itself. Show public sensors does not control this. You can type the sticker code instead of
scanning it. The iPhone app does not include this library.

## Uploads from your sensor

A sensor that supports it can upload its files to online storage you own. The sensor uploads, not
the phone. This is off until you turn it on for that sensor and confirm.

- **What is uploaded.** Every reading in its files, its area on a standard map grid, its public
  Thing ID, its device ID, the sensor serial number, and the owner title, provider, link and
  description. The area is an H3 resolution 8 cell of about 0.74 km². Where few people live, an area this
  small can point to a single home.
- **Moving sensors.** Files made while the sensor is set to Moving hold the area from its own GPS for each
  reading, with the time. They can show where a person was and when, also in files made before you
  turned the upload on.
- **Licence.** The files are labelled Creative Commons Attribution 4.0.
- **Who can see it.** That depends on your storage. Files in public storage cannot be taken back.
- **Storage keys.** The phone holds the keys you type in memory and sends them to your sensor over
  paired Bluetooth. It never stores them, logs them or reads them back. The sensor keeps them.
- **Stopping.** Turn the upload off, or choose Forget storage to delete the settings and keys from the
  sensor. Files already uploaded stay in your storage, where you manage them. Revoke the key at your
  storage provider too.

The provider you choose handles those files under its own terms. We do not receive them from the app.

## Backups and moving to a new phone

- **Android cloud backup** can hold the app's settings, with your sensor nicknames and the Bluetooth
  addresses of the sensors you named, and the last map view, only on phones that can encrypt the backup. It leaves out your files, your sensor records and tokens.
- **Moving to a new Android phone** with the system transfer also copies your files, sensor records and
  history. The token arrives encrypted with a key that stays on the old phone.
- **iPhone backup** can hold the app's settings, with your sensor nicknames, the last map view and the Bluetooth identifiers
  and sync times of your sensors. It leaves out your files, the sensor database and tokens.

## Retention and deletion

Forget removes a sensor's saved record, Wi-Fi token, Auto-sync setting and map pin from the app.
Readings already collected stay on your phone until you clear the app's storage or uninstall the app.
Settings can also remove old format files and clear the History and map caches. There is no account to
delete.

## Help and feedback

When Settings shows Help and feedback, it opens your own email app with a draft that holds the app
version, the system version and the phone model. It holds no logs, sensor identifiers, names, location
or readings. You see all of it and choose whether to send it. The app sends nothing itself. If you send
it, we receive your email address and what you wrote, and use them to answer you.

## Children

The app is not directed at children under 13.

## Changes

We will update this page and its effective date before the app behaves differently.

## Contact

For questions and legal requests, write to [privacy contact email].
