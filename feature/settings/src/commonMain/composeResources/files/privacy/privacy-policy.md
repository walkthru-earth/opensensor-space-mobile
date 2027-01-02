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
- Publisher walkthru.earth.

## Summary

The opensensor.space app copies readings from your own sensors to your phone. The phone uploads
none of them. It has no account, no ads and no tracking, and we run no analytics. On Android,
Google's barcode scanner library can send usage data to Google. The app never asks for your precise
location. A sensor can upload its own files, only after you turn that on. They go to storage you own,
or to a place hosted by source.coop that Walkthru.Earth runs. Everything there is public under the licence CC BY 4.0.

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
  owner details you type. From the phone they go only to your sensor. If you turn on uploads, the
  sensor puts its area and the owner details in what it uploads. A nickname you give a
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

The app also asks a service of ours, place.opensensor.space, which runs at Cloudflare. For our place for tests
it asks place-dev.opensensor.space there instead. It does so only for two kinds of sensors. One is set to
Fixed, has a location, and has no storage yet or has lost the key of our place. The other is for our place for
tests alone. It has a GPS receiver, and it has no storage yet or has its place there. The app asks when you
open the Cloud upload card of that sensor, when you come back to the app from our page, and at the moments
named under Getting a place in the app and Public trips. We and Cloudflare then see your IP address. The
section Uploads from your sensor says what the app sends.

Turn off Show public sensors and the app makes none of these
downloads and does not ask our service. Links you tap open in your browser, under the rules of the site they lead to.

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

A sensor that supports it can upload its files to online storage. The sensor uploads, not
the phone. This is off until you turn it on for that sensor and confirm. There are two options.

- **Your own storage.** You choose the provider and have your own account there. The provider handles the files
  under its own terms. We do not receive them.
- **Our place, hosted by source.coop.** If you have no storage, you can ask us for a place. We are Walkthru.Earth,
  the publisher of this app. The files are hosted by source.coop, the site of Source Cooperative, a service of
  Radiant Earth. We run the place there. It is a shared place for all people, with a folder for each sensor. There is a
  second one for tests, under the same rules. Its files are public too and can be deleted at any time. The app remembers,
  encrypted on the phone, which of the two a sensor belongs to, and until its first file there the times of its last upload and
  test from before you set the place up, with a number that counts the changes of its storage settings. That stays until you remove the sensor from the app or the
  app sees that the sensor has a new Thing ID. An iPhone keeps that
  when you delete the app, and the app deletes it when it starts for the first time after you install it again. The
  sensor sends its files to a service of ours that runs at Cloudflare, which checks them and passes them on. The service and Cloudflare see the IP address of the network that the sensor uploads
  from. Our service does not write it to a log of its own. For up to 31 days, Cloudflare shows us statistics of the
  requests, which can hold that IP address, the time and the address of the file, with the Thing ID in it. What
  Cloudflare keeps for itself follows its own privacy policy. The rule for this
  place is that everything in it is public under the licence Creative Commons Attribution 4.0, also called CC BY 4.0.

What the sensor uploads is the same for both options, except for moving sensors.

- **Readings.** Every value the sensor recorded, with its time. This includes dated files that were on the sensor before you
  turned the upload on. Readings from inside can show when people are home and when nobody is there. Everyone who
  lives or works there must know and agree.
- **Area.** The area of the sensor on a standard map grid, an H3 resolution 8 cell of about 0.74 km². Where few
  people live, an area this small can point to a single home.
- **Moving sensors.** Files made while the sensor is set to Moving hold the area from its own GPS for each
  reading, with the time. They can show where a person was and when, also in files made before you turned the
  upload on. Together the areas show trips, and people can work out where someone lives and works and when
  nobody is home. Trips alone can also show who somebody is, without any name. The owner details, the serial
  number and the deployment ID below are uploaded beside them, so change them first if they name you. Files
  already made keep the serial number and the deployment ID they have. Everyone who carries the sensor or
  travels with it must know and agree. Our place at source.coop takes these files only after you asked us and we
  said yes, and only files made after that yes is active. The app offers our place for such files only on a
  sensor with its own GPS. You ask with our public form on GitHub or by email. The form is public and ties your
  GitHub name to the trips of the sensor. At our place for tests you can also say yes in the app. The app shows
  a notice first. Until you agree to it, the app starts no upload to our place from a sensor that is set to
  Moving, and does not set a sensor that has our place to Moving. The one exception is a sensor without its own
  GPS, which can be set to Moving once its upload is off.
- **Identifiers.** The Thing ID and the device ID of the sensor, its model and software version, technical
  figures such as free memory and errors, and the serial number and deployment ID if you entered them.
- **Owner details.** The site name, description, organisation and link, if you entered them. If you type your own name, it
  is uploaded too.

What is different.

- **Who can see it.** In your own storage that depends on how you set it up. In our place at source.coop anyone
  can see all of it, without an account. Anyone may copy, share and change it, also for business, if they give credit.
- **Licence.** The sensor labels its files CC BY 4.0 in both options.
- **Test upload.** When you tap Test upload, the sensor writes two small files with its Thing ID, software version and
  the time. This also works while the upload is off. In our place at source.coop these files are public,
  so the app asks you first.
- **Asking for a place.** You ask with our public form on GitHub or by email. Anyone can read the form. It shows your GitHub
  name, the Thing ID, the model of your sensor, whether it stands indoors or outdoors, and what you write about its
  use. The files carry the same Thing ID, so the form ties your GitHub name to them, and for a moving sensor to its
  trips. Ask by email if you do not want that. The list of hosted sensors, by Thing ID, is public on GitHub in both
  cases. Do not write an email address, a street address or a key in the form.
- **Getting a place in the app.** For a sensor set to Fixed you can get a place without the form. When you
  open a page of the Cloud upload card, the app asks our service at place.opensensor.space, or for the place for tests
  at place-dev.opensensor.space, whether new sensors can come in, and sends nothing about you or the sensor.
  While the card stays open, the app asks our server once more, when the page can be opened again, if it gives
  places. This request has no ID and no number in it. When you tap the button, a page of ours opens in your
  browser. Its address holds the last four characters of the Thing ID and a check value made from it and a
  random number. When you come back to the app, it sends the Thing ID and the random number to our service,
  also when you did not say yes, as the app cannot know that. Only after a yes does it get the key of the
  place and turn the upload on. It holds the key in memory and sends it to your sensor over paired Bluetooth.
  It keeps the random number encrypted on the phone, also after the first file went up, as only that number
  shows later that this phone got the place. With the number it also keeps when the last visit to each of our
  two pages for the sensor began, and how many visits there were. That count starts again at zero with the
  first file. It deletes the number when you remove the sensor from the app or when it sees that the sensor
  has a new Thing ID. An iPhone keeps it when you delete the app, and the app deletes it when it starts for
  the first time after you install it again.
- **Public trips.** At our place for tests you can say yes to public trips in the app. The button opens a page
  of ours in your browser, with an address as above. When you come back to the app, it sends the Thing ID and
  the random number to our service, also when you did not say yes. After a yes our service says from when on
  trips may be public. The app asks for that time again when you tap a button there, and, while the Cloud upload
  card is open, when our place has refused files or gives an error. For a new sensor the same yes brings the
  key, and the upload starts only when you tap for it. The app keeps the time and how far you got encrypted on
  the phone, until you remove the sensor from the app, the key of a fixed place ends your yes, or the app sees
  that the sensor has a new Thing ID. An iPhone keeps that when you delete the app, and the app deletes it when
  it starts for the first time after you install it again.
- **What our service keeps of that.** Without a yes, it stores neither the Thing ID nor the random number. After
  a yes and its key, it stores one line for the sensor, with the Thing ID, the version of its key, a check value
  of your yes, the time, and the number of the notice that was on the page. Once the sensor uploads, the same
  line also holds how many files and how much data it sent, the name of its last new data file, and the results
  of our checks. After a yes to public trips the line also holds from when on its files wait and its trips may
  be public, the number of that notice, whether and when a first file had to wait, the name of the last public
  file of a trip, and the last day with such a file and how many came on it. This is also so for a sensor that
  had its place before and gets no new key. That line has no name of a person and no network address. It can
  stay after we took the files down, so that the place stays ended. When you say yes and no key and no time
  follows, the service keeps only a check value of that yes, the number of the notice and the time, with no ID.
  It deletes them with the next yes of anybody, once an hour has passed. A backup can hold them for up to 30
  days more.
- **Who else sees something of that.** After a yes, our service asks GitHub and Source Cooperative whether the Thing ID
  is public already. The service runs at Cloudflare. Our service and Cloudflare see your IP address, also without a yes. The service
  counts requests by IP address over 10 seconds, so that nobody sends too many, and writes no log of its own. When our
  page opens, Cloudflare checks that a person is there and not a program. For up to 31 days, Cloudflare shows us
  statistics of the requests and of this check, which can hold your IP address, the time, the page or address that was
  asked for and the browser. What Cloudflare keeps for itself follows its own privacy policy.
- **Storage keys.** The phone holds the keys you type in memory and sends them to your sensor over
  paired Bluetooth. It never stores them, logs them or reads them back. The sensor keeps them.

How to stop and how to remove files.

- **Stopping.** Turn the upload off, or choose Forget storage to delete the settings and keys from the
  sensor. Files already uploaded stay where they are. End the key too, at your own provider or by asking us. If you
  cannot reach the sensor, ending the key also stops it.
- **Removing files from your own storage.** You do this yourself, with your provider. Files in public storage may have been copied by
  others.
- **Removing files from our place at source.coop.** Write to hi@walkthru.earth with the Thing ID, or ask in your request on
  GitHub, which is public. We then take down the files of that sensor alone, and can end its key alone. We take the files
  down within 30 days of your request. That is not the end of every copy, since old versions can stay longer. Source
  Cooperative keeps versions of files, and says that it deletes versions that are no longer current after 90 days. It does
  not say more about a file that was taken down.
- **What stays after that.** Your request on GitHub stays public. The Thing ID in the list of hosted sensors, and the entry of
  the sensor in our registry if it has one, stay in the public history of the list and the registry, also after we take them
  out.
- **Copies cannot be called back.** Anyone who copied the files under CC BY 4.0 may keep, use and share them, also after we take
  the files down.
- **Keep your own copy.** We may stop an upload, take files down or close the place. The files also stay on the
  sensor's card.

## Backups and moving to a new phone

- **Android cloud backup** can hold the app's settings, with your sensor nicknames and the Bluetooth
  addresses of the sensors you named or confirmed a warning for, and the last map view, only on phones that can encrypt the backup. It leaves out your files, your sensor records and tokens.
- **Moving to a new Android phone** with the system transfer also copies your files, sensor records and
  history. The token arrives encrypted with a key that stays on the old phone.
- **iPhone backup** can hold the app's settings, with your sensor nicknames, the last map view and the Bluetooth identifiers
  and sync times of your sensors. It leaves out your files, the sensor database and tokens.

## Retention and deletion

Forget removes a sensor's saved record, Wi-Fi token, Sync by itself setting and map pin from the app, and what the app
remembers of our two places for it.
Readings already collected stay on your phone until you clear the app's storage or uninstall the app.
Settings can also remove old format files and clear the History and map caches. There is no account to
delete. Files that a sensor uploaded to our place at source.coop stay public until they are taken down. The
section Uploads from your sensor says how to ask for that.

## Help and feedback

Help and feedback in Settings opens your own email app with a draft that holds the app
version, the system version and the phone model. It holds no logs, sensor identifiers, names, location
or readings. You see all of it and choose whether to send it. The app sends nothing itself. If you send
it, we receive your email address and what you wrote, and use them to answer you.

## Children

The app is not directed at children under 13.

## Changes

We will update this page and its effective date before the app behaves differently.

## Contact

For questions and legal requests, write to hi@walkthru.earth.
