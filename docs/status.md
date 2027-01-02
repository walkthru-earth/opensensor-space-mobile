# Status, what is verified and where

**Scope:** what is verified today, on which platform, at which commit, and which phone runs are still open. Host tests, the iOS simulator, the Android phone and the iPhone are kept apart.
**Code:** `./gradlew verify` (the gate), `.github/workflows/verify.yml`.
**Related:** measured board behaviour is in `../opensensor-space-firmware/docs/boards/*/bench-verified.md`. Anything not recorded here or there is unverified.

## Evidence

Each cell gives the date and commit of the newest recorded evidence for that feature, or "not run".
A phone cell needs a run of that feature on that phone. An install and launch alone counts only for
the install row. When the record names no build commit, the cell gives the commit that recorded the
run, marked "rec.".

The host and simulator cells are older records, not the state of `main`. The gate runs every host
and simulator test on each commit, so the
[verify run](https://github.com/walkthru-earth/opensensor-space-mobile/actions/workflows/verify.yml)
of a commit is the proof for that commit.

| Feature | Host tests | iOS simulator | OnePlus 7 Pro | iPhone 16 Pro |
| --- | --- | --- | --- | --- |
| BLE sync | 2026-10-29 `4af870c4` | 2026-10-29 `4af870c4` | 2026-12-31 `93cba9a7`, two files one by one, see note 22 | not run, see note 1 |
| LAN sync | 2026-10-29 `4af870c4` | 2026-10-29 `4af870c4` | 2026-10-10 `bed79491` | 2026-10-09 rec. `d763fdb6`, owner report |
| Sensor clock | 2026-10-29 `4af870c4` | 2026-10-29 `4af870c4` | 2026-10-09 `5d5db510` | not run |
| Auto-sync | 2026-10-18 `958148ea` | 2026-10-18 `958148ea` | 2026-10-10 `bed79491`, one-time background run only | not run |
| Pairing and stale bond | 2026-10-11 rec. `91919319` | 2026-10-11 rec. `91919319` | 2026-12-31 `93cba9a7`, a new pairing with a PIN, see note 22. Stale bond 2026-09-29 `06ab6ccd` | not run, see note 1 |
| Station page and live readings | 2026-10-27 `39388eab` | 2026-10-27 `39388eab` | 2026-12-31 `93cba9a7`, see note 22 | 2026-10-09 rec. `d763fdb6`, owner report |
| History | 2026-11-19 `1c7c08b0` | 2026-11-19 `1c7c08b0` | 2026-12-31 `93cba9a7`, by day, week and year, see notes 7, 12, 13, 16 to 19 and 22 | 2026-12-30 `9315453b`, two boards, see notes 14, 15 and 20 |
| Files | 2026-11-19 `1c7c08b0` | 2026-11-19 `1c7c08b0` | 2026-12-31 `93cba9a7`, see notes 16, 17 and 22 | 2026-12-27 `151db829`, see notes 14 and 15 |
| Export | 2026-11-19 `1c7c08b0` | 2026-11-19 `1c7c08b0` | 2026-12-27 `3774e862`, daily files of the demo sensor up to the share sheet, see notes 13 and 16 | 2026-12-27 `151db829`, share sheet of the daily files only, see note 15 |
| Discover | 2026-10-18 `958148ea` | 2026-10-18 `958148ea` | 2026-12-31 `93cba9a7`, see notes 11, 13, 17 and 22 | 2026-12-26 `6a1bdea3`, see note 14 |
| Setup wizard | 2026-11-09 `9503132c` | 2026-11-09 `9503132c` | 2026-12-31 `93cba9a7`, the whole setup of a real board, and 2027-01-02 `0a4ad9ba`, opening and leaving the page only, see notes 22 and 23 | 2026-12-30 `9315453b`, a closed page after a restart only, see note 20 |
| Location (res 8 cell) | 2026-11-09 `9503132c` | 2026-11-09 `9503132c` | 2026-12-31 `93cba9a7`, saved to a real board in the setup, see note 22 | not run |
| Thing publish (File Item, Collection) | 2026-11-10 `430c12f4` | 2026-11-10 `430c12f4` | not run | not run |
| No permission prompt at launch | not applicable | not run | 2026-10-08 rec. `15c7cd1a` | not run |
| Install and launch | not applicable | 2026-10-11 rec. `80c338f1` | 2026-12-31 `93cba9a7`, see notes 16 to 19 and 22 | 2026-12-31 `cbd68012`, signed with xtool on Linux, see notes 14, 15, 20 and 21 |

### What the phone cells cover

1. iPhone and iPad over Bluetooth. On 2026-10-08 at `e1a3c6de` the owner saw live readings over
   Bluetooth on the iPhone, with no file sync. On 2026-10-11 at `5604fb3e` Smart Sync over
   Bluetooth failed on the iPad Air M2 (iPadOS 27.0.1). The CoreS3 ended each link with a failed
   encryption and HCI 0x13 because a reflash had reset its bonds while the iPad kept the old key.
   Forgetting the sensor in iPadOS Settings and pairing again is the workaround.
2. OnePlus BLE sync and clock, 2026-10-09. Against CoreS3 firmware `01e6468`, the phone connected
   over Bluetooth, set the sensor clock with no manual action, and Smart Sync downloaded and checked
   the first fresh file. It then moved to Wi-Fi LAN and completed the six file manifest. The board
   had a working RTC, so no-RTC recovery and power cuts are not covered.
3. OnePlus LAN sync and Files, 2026-10-10. After CoreS3 firmware v6.11, automatic LAN sync copied
   three files. "Sync now in background" then copied one 90 row file over LAN, and its CRC-32
   matched the device. Files showed 38/38 checked. This is a short check, not overnight endurance.
4. Auto-sync. No phone has completed a 15 minute periodic cycle. The OnePlus cell is the one-time
   background run in note 3.
5. OnePlus pairing, 2026-09-29. After a Waveshare reflash left a stale bond, the owner entered the
   PIN, Android reported the bond, and the app verified INFO and showed live readings.
6. OnePlus Station page, 2026-10-27. My devices showed the day lines of two boards. Today showed
   the peacock hero, Today so far and the air cards. Battery state, the generic hero and Forget
   were not checked. The run came before Today became the Station page hub (#117).
7. OnePlus History. The last run, on 2026-09-30 at `dba3e693`, checked Day and Week of a Waveshare
   across a station reset. It came before History read template datastreams. Note 12 has a run of
   the current History with the demo sensor, and notes 19 and 20 have runs with real boards.
8. iPhone LAN and live readings, 2026-10-09. The owner saw Wi-Fi LAN and live data, and reported
   that Wi-Fi Smart Sync works after the `TIME_SET` fix. The report names no build commit, so the
   cells give `d763fdb6`, the commit that recorded it. No file count or rate was recorded.
9. OnePlus permissions, 2026-10-08. With Bluetooth and notification permissions revoked, launch
   opened on the sensor list with no permission dialog. Scan, Sync now and the deny paths were
   not checked.
10. Install rows. The OnePlus installed over its stored data on 2026-10-27, on 2026-12-27 (notes 16 and 18) and on 2026-12-30 (note 19). The iPhone installed
    and launched `bed79491` on 2026-10-10, and note 20 has its newest run. The iPad installed and launched `5604fb3e` on
    2026-10-11. The simulator row is the unsigned Debug build that drew Arabic Discover labels.
11. OnePlus Discover map, 2026-12-26, debug builds. Screen recordings of `e90974b5` show no black frame in 40
    cold starts, 20 tab switches and 20 returns from the background, half light and half dark, and in 10
    theme changes. The same map upgrade without the cover was black for 81 to 127 ms in each of 40 cold
    starts, and main before the upgrade (`5e16ee43`) for 10 to 25 ms. The median cold start of 20 was 1354,
    1358 and 1349 ms. Pan, zoom, tap, Near me, Arabic labels, landscape and the area map were
    checked at `3a523d94`. `c71acdef` had no black frame in 10 cold starts online, 30 with public sensors off, 10
    of them dark, and 10 with Wi-Fi and mobile data off, and the map showed each time. Pinch, the History
    track and Android 12 to 13 were not checked. The dot of Near me goes away on a theme
    change until the next tap, as it did before the upgrade. That was seen while a theme change still
    replaced the activity.
12. OnePlus screens, 2026-12-26 at `285f7f22`, debug build, Android 16. Before, at `a4eb33ba`, each of 10 theme and
    10 language changes in the app was black for 0.11 to 0.22 s. Now 10 and 10 from a fresh start show no black
    frame and replace no activity. A language list of French then English, or French then Arabic, still
    replaces the activity each time. 10 changes with each of these two lists showed no black frame. Why a replaced
    activity was black before and is not now is not known. On the same build, seen in English
    and Arabic, are the ranges of Settings and History with the **demo sensor**, and typed dates that stay
    through a language change. At `5efa72e3` the question before
    old files go names its dates the same way, asked of a staged file and cancelled, the coverage of a chart stands below
    its unit at 1.5 and 2.0, and Moving shows as chosen for the demo sensor. With `817f8e93` and the app on Automatic,
    a phone set to French, Arabic, English shows Arabic, right to left, with Arabic dates and an Arabic
    notification channel, at once and after a restart. French, English, Arabic shows English. Earlier builds of that day showed the Choose dates dialog at 360 dp and
    2.0 text, the My devices title at 1.0, 1.5 and 2.0, the file chart and the file details of the demo sensor,
    all of Settings at 1.0 and 2.0, a range that breaks between its dates and Last reading above its age. The
    phone has no email app, so Help and feedback showed its fallback line and no draft. Not checked are Android 12,
    where every new language replaces the activity, the question before upload (host test only), a real board's
    files, and an iPhone.
13. OnePlus run of the open checks, 2026-12-26, debug builds of `40de8d37` and of the fixes on top of it, Android 16.
    **Rotation** ([#389](https://github.com/walkthru-earth/opensensor-space-mobile/issues/389)). A first start of
    Discover in portrait and in landscape fits its region between the controls. Turning the running app both ways keeps
    the centre and the zoom, also after a pan by swipe, in split screen and at a simulated 320 by 568 dp. A turn in the
    first 1.8 s after launch fits again. **Large text**
    ([#154](https://github.com/walkthru-earth/opensensor-space-mobile/issues/154)). At font scale 2.0 in English and
    Arabic the Station page, History, Files, Settings and Discover were walked with the **demo sensor**, and a screen
    recording was read frame by frame. The run found, and the same day fixed, a place search with no places on
    Android, notices that took 20 s to open, text a few letters wide in the Files bar and in the title of an area, a
    file name and a day line far below the chosen size, particle counts that touch, and a demo sensor that lost the
    country of a saved area. After the fixes Accra is found in English and Arabic and the notices open in about 3 s.
    **Demo sensor.** Live readings, sync, Device settings with no Cloud upload card, History in light and dark, the map
    credits, a tapped area with its country, and Share daily files, where a second file of a synced day added its rows
    to that day. Not checked are pinch, a real board's files, Near me, TalkBack and an iPhone.
14. iPhone 16 Pro, 2026-12-26, iOS 27.3, Debug builds over the stored data. The builds were installed and opened in
    the order `0316c947` (Room 2), `6a1bdea3` (Room 3), a restart, `0316c947` and `6a1bdea3`. After each step the
    integrity check passed, version 8 and the row counts of all tables were the same (228 archived files, 3 derived
    days, 3,419 metric buckets), and the database and its 4.6 MB `-wal` file were the same byte for byte. The
    app log had no database error. Later that day the owner synced with `6a1bdea3`, which made 691 archived files,
    8 derived days and 13,423 metric buckets. The integrity check passed, and every row has its file on disk
    with the same size. A step back to Room 2 after a write is not checked. At `0316c947` the map and
    the screen followed a change of the system theme in both directions. At `6a1bdea3`, driven through iPhone
    Mirroring, Files and History (Day and Week) opened, a tap on a Discover cell showed its details, and
    Settings changed the theme to Light, Dark and System. The notices sheet listed every skiko entry and opened one.
    The Language row opened the page of the app in iPhone Settings, and the app came back in Arabic, right to left, with
    joined map labels, and in English after the default was chosen again. Clear History cache removed the 8 daily
    files, History still drew, and Share daily files built them again with the same total size. That export
    then **failed** with "Not enough free space on this phone for the export", and three tries showed no share sheet. The
    export now asks iOS for the space for important usage. The free space figures were not read at the
    time of the failure, so the cause is not proven (note 15). Rotation,
    the first fit of the map and VoiceOver were not checked.
15. The same iPhone, 2026-12-27, a Debug build of `151db829` with extra log lines for the free space, installed over
    the stored data and driven through iPhone Mirroring. iOS gave 1,330,604,976 bytes for opportunistic usage,
    10,459,756,000 for important usage and 7,127,040,000 plain, the same for the temporary, cache and support folders.
    The export used the important figure. Share daily files opened the share sheet at the first try with a zip of
    4.1 MB, and it was cancelled. The content of the zip was not checked. The check of `6a1bdea3` used the
    opportunistic figure, which would also have allowed this zip on that day. So the run shows that the export works,
    not why it failed on 2026-12-26. History of the whole phone opened with two sensors, but named them "Earlier" and
    "Current" instead of by their names. The peak labels in Week did not touch for either. The sensor that was
    unnamed on 2026-12-26 was in Bluetooth range, so its name from the Wi-Fi was not checked. The orientation command
    of `devicectl` left the phone upright, so rotation was not checked.
16. OnePlus update over real data, 2026-12-27, debug build of `3774e862` (code of `4374cd79`), Android 16, installed with
    `adb install -r` over a local release build of `827d3b86`, both signed with the debug key. Both builds use Room 3, so
    this is not the update from Room 2.
    **Data.** After the update the phone holds 1,225 Parquet files of 4 sensors, the number known from before, and still
    1,225 at the end. Settings shows the same 21.5 MB of sensor files, 2.2 MB of History cache and 4.4 MB of map cache as
    before the install, and My devices the same five sensors. The start works
    after the update and after two force stops (cold starts of 1376 and 1361 ms), with no crash entry.
    **Demo sensor**, not connected. The same 7 files, the same History day (26 December, average 21.6 µg/m³), a recording
    open in Metrics, and Share daily files up to the share sheet, which was cancelled.
    **Arabic**, chosen in the app. A minus sign stands before its number in the signal levels of My devices and of the
    Wi-Fi scan of the demo sensor, and in the `boot_id` cells and detail lines of a file.
    **Found and fixed.** In Arabic at Developer, a Bluetooth address such as `12:AB:…:34` was drawn as `AB:…:34:12` in My
    devices, and a UTC time in Metrics had its clock before its date. A local minified release build of `7ef9c1ff`,
    signed with the debug key and installed the same way on the same day, draws both in order.
    **Open.** A tap on the remembered demo sensor in My devices opens it but does not connect, with "FA:KE:00:00:00:01 is
    not a valid Bluetooth address" in the log. Its entry in the More menu of My devices connects.
    Not checked are a connection or sync with a real sensor and its files, History and Device settings, since opening one connects and
    may set its clock, a typed number below zero, since the demo sensor has no number field, a temperature below zero, and a
    coordinate south or west.
17. OnePlus night run, 2026-12-27, the minified release build of `7ef9c1ff` from note 16, in Metric. A release build has no
    demo mode, so the demo sensor is the remembered one with its stored files.
    **Screens.** Settings, My devices, the station page, History, Files, Metrics, Device settings and Discover in Arabic
    light at Developer, Arabic dark at Simple, English light at Simple and English dark at Detailed. No text was cut or
    out of order and nothing overlapped, except an age in My devices that broke between its number and its unit, and the
    guideline label in History drawn over a bar. Both are fixed after this build and seen on this phone (note 18).
    **Discover memory.** 266 to 289 MB (PSS) before, 276 to 342 MB over ten rounds of moving and zooming, 311 MB after the
    last one and 249 MB 30 seconds after leaving the map. 4 of 7,701 frames were janky, the 50th percentile was 10 ms
    and the 99th 15 ms.
    **Background.** With the screen off and auto-sync off, the app used 0.2 s of processor time in the first half hour
    and none that the system counted from 03:58 to 07:30. It kept the same process, with no crash and no job or alarm.
    The battery stayed at 100 percent on USB power, so this says nothing about drain.
    Not checked are real sensors, auto-sync in the background, and the chips in History, which show only
    for a sensor that has had more than one Thing ID, as after its stored settings were erased.
18. OnePlus check of the fixes after note 17, 2026-12-27, minified release builds signed with the debug key, installed
    over the old app with its data kept. Settings and the storage sizes were the same before and after, with no crash.
    **`d87597a5`.** Ages stay on one line and codes stay in order in English and Arabic, and the peak of a selected
    column is right in English. The guideline label could not be read. Its new outline
    ([#500](https://github.com/walkthru-earth/opensensor-space-mobile/pull/500)) had been looked at only in the iOS
    simulator. In Arabic the chart columns were missing from the accessibility tree.
    **`8eee49e3`**, the head of [#505](https://github.com/walkthru-earth/opensensor-space-mobile/pull/505), merged as
    `f855e044`, fixes both. The guideline label is clear in light and dark, in English and Arabic, also over a bar. In
    Arabic the chart columns (Day and Week), the hours of the day ring and the days of the calendar are in the
    accessibility tree at the right place, and the peak of a selected column reads in the right order.
    Not checked are TalkBack itself, charts with many bars, since the stored files of the demo sensor give one bar per
    chart, Wi-Fi names and codes in Device settings, which need a connection, and "Updated ... ago" on Discover, since
    the public data was from 8 October. No real sensor was connected and nothing was synced.
19. OnePlus run with two real boards, 2026-12-30, local release build of `ed546f61`, installed over the old version. The
    data was kept, with no crash.
    **Add sensor.** The page opened by itself for a sensor that was never added. It was closed with Back and stayed
    closed after two restarts.
    **Sync.** Both boards synced without a pairing request, 724 and 722 files. Four hours of History equal the public
    files.
    **New hardware id.** That morning, with a build of `dbe1d6ec` and Wi-Fi off, the ePaper connected over bonded
    Bluetooth after its hardware id had changed. That build did not have
    [#521](https://github.com/walkthru-earth/opensensor-space-mobile/pull/521) yet.
    Not checked are the build of `9315453b` on this phone, and the way from Wi-Fi to Bluetooth of #521 with a board
    whose hardware id just changed.
20. iPhone 16 Pro with two real boards, 2026-12-30, iOS 27.3, Debug build of `9315453b` (the same tree as `694753f3`),
    installed over the old build. The phone held 1,414 files before and after, the integrity check passed, and there is no crash
    report. The closed Add sensor page stayed closed after a restart. The ePaper connected in under 3 seconds with the
    right name. Collect from both boards brought 54 new files, and showed "Reading the file list" until the count was
    known. Four hours of History equal the public files.
    Not checked are a new pairing with a PIN, background sync, the share window and Arabic.
21. The same iPhone, 2026-12-31, the unsigned Release build of `bf6f4a2d` from GitHub's Mac, signed and installed from Linux with xtool
    2.0.0-beta.6 ([ios.md](ios.md#install-on-your-iphone-from-linux)). It stands beside the build from Xcode
    and shares no data with it. The owner trusted the developer in Settings and opened both apps. The phone's log shows the new app on
    screen for 22 seconds until it was swiped away, with no crash.
    Then the build made on Linux at `cbd68012` was installed over it. By owner report it opened, ran for about a minute with
    Discover, My devices and Settings, and came back from the background. No log covers that run.
    The free Apple account already had a certificate from Xcode and had to give it up for this. The app from Xcode still opened
    that day.
    Not checked are Bluetooth, sensors, sync, a restart of the phone and the end of the 7 days.
22. OnePlus 7 Pro with real boards, 2026-12-31, Android 16, local release and debug builds of `93cba9a7`, with an application id of their
    own, so the app started with no data. Detail level Developer. There was no crash.
    **Setup.** A SIM7670G board on firmware v0.1.0 showed "needs setup". The owner paired it with its PIN and went through
    the whole setup. After it the board had its time from the network, and a file it wrote while set to Fixed holds the chosen
    area. An earlier try ended after 30 seconds, before the PIN was typed, and the app did not say why. That is changed since
    ([#535](https://github.com/walkthru-earth/opensensor-space-mobile/pull/535)). Right after the setup Today said that
    the dust sensor of the board reported an error and showed no numbers.
    **Sync, Files and History.** An ePaper-3.97 over Bluetooth listed 847 files. Two of them were copied one by one and checked,
    and the page of one file opened. Each copy read the whole list twice, about 45 seconds. Today showed live
    readings. History opened by Day, Week and Year, with one bar in each from the 180 readings. The average of 12.3 and
    the peak of 14.4 agree with the public files.
    **Discover.** The map, the measures, the list of areas, the place search and a move to a found place. The choice between Day and
    7 days opened. Neither a picture nor a note shows the 7 day averages drawn. The data went to 8 October.
    **Device settings.** They were opened on Wi-Fi, also for a test of the SIM7670G with a small store in the same network
    on 2027-01-01. The steps of that test in the app are not recorded. Reconnect over Bluetooth did nothing there, which is fixed
    since ([#533](https://github.com/walkthru-earth/opensensor-space-mobile/pull/533)).
    Not checked are History by month, a moving sensor in the app, Auto-sync, sharing, the sync of all files of a board and an iPhone.
23. OnePlus 7 Pro, 2027-01-02, Android 16, a debug build of `0a4ad9ba` with an application id of its own and a demo sensor that had a
    cell. One real board near it was not set up and asked for setup.
    **Before.** In version `0.0.341` Back from Add sensor opened Add sensor again by itself.
    **After.** Two fast taps on Add your sensor opened one page, and one Back led to My devices, where nothing opened by itself. Two fast
    taps on Device settings opened it once. The demo sensor, set up and with no step marked as done, got no "Finish setup" after Device
    settings had read its page 1. After Android ended the app behind the page that had opened by itself, My devices came back first, and the
    page opened again only because the board still asked.
    Not checked are pairing a board that another phone had set up, an end of the app in the middle of a setup, a rotation and an iPhone.
24. OnePlus 7 Pro, 2027-01-02, Android 16, text at 100 percent, a debug build with an application id of its own, no Bluetooth permission and the
    demo sensor. It was the change that brought `FloatingActionSlot`, on `ea889392`.
    **Before.** In a build of an earlier day the keyboard hid the whole Description field of Device settings.
    **After.** The PIN field at the end of that page moved up and ended at 2063 px, where the keyboard began. On Files, Sync all stood alone over the list.
    Not checked are large text, Arabic, the keyboard in setup and on Debug, and an iPhone. Tests on a computer cover the first three for Android.

## Web app

Online at [app.opensensor.space](https://app.opensensor.space) since 2026-12-27, 00:02 UTC+2, first as version `0.0.1-1-71bc40f9`
([publish run](https://github.com/walkthru-earth/opensensor-space-mobile/actions/runs/52014626691)). That version was opened in headless Chrome on a Mac the
same night, with [size and times](web.md#size-and-time-to-the-first-map). The live version
is `0.0.3-1-a0febdc7`, published on 2026-12-29 at 20:49 UTC+2
([publish run](https://github.com/walkthru-earth/opensensor-space-mobile/actions/runs/52588209613)). [Going back](web.md#go-back) to the
first version and forward again was tried on the live site on 2026-12-27
([#463](https://github.com/walkthru-earth/opensensor-space-mobile/issues/463)). Safari and phones were not checked.

## USB cable, bench run on a Mac

2026-12-26, 00:42 to 01:23 UTC, `:core:usb` at `3ce9bbec` against CoreS3 OS-6b40 with firmware
`idf-cores3-parquet-v6.48`. The shared client ran on the JVM through a local bridge that opened the native USB
port with DTR and RTS on and HUPCL cleared, and that let only the four read only commands through. No app, phone
or browser serial port is part of this run. The files were compared with copies made by the firmware's own
`parquet_device.py` and `export_parquet.py`.

| Check | Result |
| --- | --- |
| Restart | None in 56 opens. One boot id, uptime 220,041 s before and 222,483 s after |
| List | 281 files in 0.42 s, no damaged line, the same names and sizes as the firmware tool |
| One small and one large file | 9,112 bytes in 0.15 s and 17,522 bytes in 0.23 s, the largest file on the card |
| Ten files in a row | 146,019 bytes in 1.9 s |
| Whole archive | 282 files, 4,003,785 bytes in 52.3 s, about 77 kB/s. Size, CRC-32 and `PAR1` good, every byte equal |
| Second run | 0 files read again, 0.5 s |
| Port closed after 1.5 MB, then again | 48 files kept, the next run read the other 233. No partial file left |
| Port closed for 8 s in a listing or a file | The next session first received the rest of the old answer, some of it with lost lines. The client skipped it |
| Cancel at four points of a file | The next file and the same file came whole, on the same session and on a new one |
| Reader stopped for 3 s and 12 s | No loss, since the computer buffered the whole answer |
| File still being written | Not listed and refused with `reason=open` until it closed at 01:15, then read whole |
| Log lines between the hex lines | 29, always on whole lines |
| Recording during the copies | Files of 90 rows, sequence 21,928 to 22,197 with no gap, `dropped=0` |

The same client built for the browser also copied all 282 files in Chrome in 52.2 s, with the bridge in place of
Web Serial.

### Web Serial in Chrome, test page only

2026-12-26, 11:16 to 11:20 UTC, the same client build, board and firmware, in Chrome 159 on the same Mac. A bench page
that is not in this repository opened the port through Web Serial. A person chose the port in Chrome's own picker.
This is not a run of the web app.

| Check | Result |
| --- | --- |
| First sync | 322 files, 4,572,460 bytes in 58.1 s. Size, CRC-32 and `PAR1` good for every file |
| Second sync | 0 new files |
| Page reloaded during a transfer, then a sync | All 322 files again in 57.3 s, since the page keeps files in memory only. The sync after it had 0 new files |
| Restart | None in 8 opens. Uptime 258,041 s before and 258,295 s after |
| Recording during the copies | Went on, the row number rose from 25,803 to 25,826, `dropped=0` |

Not covered by either run. A pulled cable, a file near 1 MiB, a line damaged by a slow reader in the middle of a
session, a board that restarts during a command, boards with a USB to UART bridge (Waveshare V2, CrowPanel), Windows,
Linux and other browsers. The files of the Chrome run were not compared byte by byte with the firmware tool's copies.

## Open phone runs

The steps for the owner are in
[#390](https://github.com/walkthru-earth/opensensor-space-mobile/issues/390). Open issues that need a phone run.

- [#59](https://github.com/walkthru-earth/opensensor-space-mobile/issues/59), sync stability for
  proto 3. The preparation, resume and large LIST repairs have host tests in `CollectionControllerTest`
  and `LinkSessionTest` and no phone run.
- [#84](https://github.com/walkthru-earth/opensensor-space-mobile/issues/84), the iOS Bluetooth
  queue split on hardware.
- [#98](https://github.com/walkthru-earth/opensensor-space-mobile/issues/98), memory of the file inspector
  and of a History rebuild on a 2 GB phone, and READ windows on a weak link.
- [#114](https://github.com/walkthru-earth/opensensor-space-mobile/issues/114), the screen reader walk.
- [#264](https://github.com/walkthru-earth/opensensor-space-mobile/issues/264), the phone's res 8
  cell sent to a board.
- [#300](https://github.com/walkthru-earth/opensensor-space-mobile/issues/300), Wi-Fi speed on an iPhone.
- [#389](https://github.com/walkthru-earth/opensensor-space-mobile/issues/389), the first fit of the
  Discover map in landscape and after a rotation, on an iPhone. Android ran on 2026-12-26 (note 13).
- [#228](https://github.com/walkthru-earth/opensensor-space-mobile/issues/228), the phone as a
  Thing, blocked.

Checks owed by the changes merged from 2026-12-22 to 2026-12-26. A line names the note when a part of it ran on a
phone. The rest is open.

- Update of a real install to database version 8 with the archive kept. A LAN token still stored as plain
  text is cleared and read again over paired Bluetooth. Then Clear History cache, and note how long History takes to
  rebuild ([#438](https://github.com/walkthru-earth/opensensor-space-mobile/pull/438)). On the iPhone History still
  drew after Clear History cache, with no time noted (note 14).
- Update of a real install from a build with Room 2 to one with Room 3, on an Android phone. The sensors,
  files, History, module records and removed files stay, and a sync still works
  ([#464](https://github.com/walkthru-earth/opensensor-space-mobile/issues/464)). The iPhone kept all rows and synced
  after it (note 14). The OnePlus run is told only in #464, and note 16 is an update from Room 3 to Room 3.
- A file with the lean columns, written by a real board, in Files, History and Today
  ([#423](https://github.com/walkthru-earth/opensensor-space-mobile/pull/423)).
- A sync over a weak Bluetooth link. Read the READ window lines of the logcat tag `SyncEngine`, and see that a sync
  that saved every file sends no second LIST
  ([#424](https://github.com/walkthru-earth/opensensor-space-mobile/pull/424),
  [#441](https://github.com/walkthru-earth/opensensor-space-mobile/pull/441)).
- Every PM reading and the battery voltage row on each board, the set bits of a status column in the file
  details, and the History scale of each metric. A native reader checks the Arabic of the GPS line (`gps_found` to
  `gps_none_hint`), of `msg_bluetooth_not_reached`, `msg_pairing_timed_out`, `setup_pin_ready` and `files_tap_refresh`, which
  are machine drafted, and the Arabic uptime units
  ([#426](https://github.com/walkthru-earth/opensensor-space-mobile/pull/426),
  [#431](https://github.com/walkthru-earth/opensensor-space-mobile/pull/431),
  [#432](https://github.com/walkthru-earth/opensensor-space-mobile/pull/432),
  [#437](https://github.com/walkthru-earth/opensensor-space-mobile/pull/437)).
- Discover with the live feed, with the switch off and with no network, on both phones
  ([#428](https://github.com/walkthru-earth/opensensor-space-mobile/pull/428),
  [#436](https://github.com/walkthru-earth/opensensor-space-mobile/pull/436)). The OnePlus showed the map in all three
  (note 11). On the iPhone a cell opened (note 14). The switch and no network are not recorded there.
- The daily export asks once, also when the app is killed while it asks
  ([#439](https://github.com/walkthru-earth/opensensor-space-mobile/pull/439)).
- A phone in 16 KB page mode, and Near me and Use phone location on a phone without a location service
  ([#440](https://github.com/walkthru-earth/opensensor-space-mobile/pull/440)). The minified release build ran on the
  OnePlus, signed with the debug key (notes 16 to 18).
- The share dialogs of [#429](https://github.com/walkthru-earth/opensensor-space-mobile/pull/429) by eye. Its
  upload and Moving steps are in the list below.

Not a phone check, but also unproven on 2026-12-29. No `v*` tag has run through `release.yml`
([build-and-release.md](build-and-release.md#releases)).

The two [nightly iOS workflows](build-and-release.md#nightly-ios-checks) have run on schedule. The
[device build](https://github.com/walkthru-earth/opensensor-space-mobile/actions/workflows/ios-device-release.yml) passed on 24, 26,
27 and 28 December 2026, the last time at `5b38fc2b`, and got no runner on 25 December. The
[Swift tests](https://github.com/walkthru-earth/opensensor-space-mobile/actions/workflows/ios-swift-tests.yml) passed on 24 to 27
December, the last time at `d87597a5`. On 28 December they got no runner in three attempts.

Other checks owed, with no open issue of their own.

- Large text on an iPhone, left over from the closed [#154](https://github.com/walkthru-earth/opensensor-space-mobile/issues/154).
  Android ran on 2026-12-26 (note 13).
- A board sidecar and Collection from firmware #145 against the phone's rebuild (#266).
- The Site page and card against a board with firmware #148 and one without, a refused link or
  deployment ID, Arabic text at the 64 byte cap, and the readback after Save (#272).
- A moving Thing as a track of cells (#263).
- A user opened link kept when an iOS Auto-sync step is cancelled (#302).
- Sensor clock, token and Wi-Fi sync. The clock after a power cut, the token after a sensor reset,
  Wi-Fi sync switched back on below Developer, no Local Network prompt outside the Scan tap, and
  Wi-Fi browsing after an iOS update.
- Templates. LIVE, History and Today so far for each board on firmware at the bundled template
  commit, and a CrowPanel file in History and Files.
- Station page. Forget during Collect all, the battery state on both boards, the iPhone day
  lines, and the notice line against boards on the battery stop and flash fallback firmware.
- History of each board after the template rebuild, and its default metric.
- The corrected PM2.5 default, the long read on a small MTU, and an export of selected records.
- The content of the iOS daily zip after a sync, and again after Clear History cache. The share sheet opened with a
  zip, which was not looked into (note 15).
- Removal of old format files on both phones, then History, then a sync of a board that still
  lists them.
- Auto-sync. A 15 minute periodic cycle, overnight on the OnePlus, with the OEM battery settings it
  needs.
- The upload state and the question before Moving ([PR #429](https://github.com/walkthru-earth/opensensor-space-mobile/pull/429)),
  not run on any phone. Host and simulator tests only (`DeviceUploadControllerTest`). One phone, one board
  with a GPS receiver and firmware that reports `thing.mobility` and the upload pages, paired over Bluetooth,
  with storage saved in Cloud upload.
  1. Turn upload off, set the sensor to Fixed and open Device settings. The upload switch can be tapped.
  2. Make a read fail while the app still shows the sensor as connected. Cut the board's power and at once
     tap Refresh settings, or carry the phone out of range. The Cloud upload card must say that the app could not
     check the sensor, and the switch must be disabled. If the app shows the link as lost first, the try does
     not count. Start again.
  3. Restore the power or the range and tap Try again on the card, or connect again when the link was lost.
     After a good read the message goes and the switch can be tapped. Write down which of the two it was.
  4. With upload off, tap Moving. It is sent with no question. Set it back to Fixed.
  5. Turn upload on and tap Moving. The app asks once. Cancel leaves Fixed. Tap Moving again and confirm. It
     is sent with no second question, and the Cloud upload card says what the files can show.
  6. Set it back to Fixed. Cut the board's power and at once tap Moving. Within about 15 seconds the app says that the
     change was not sent, or shows the link as lost. The choice can be tapped again after the board is back.
  Record the date, commit, phone, board and firmware commit, and the result of each step. Turn upload off
  and remove the test files at the end.
- A moving sensor at the place of Walkthru.Earth, with a board that has a GNSS receiver and a fix.
  Tap Moving. The notice shows, *Publish its trips* waits for the tick, and *Keep private* leaves
  Fixed. Turn upload on while it is set to Moving. The consent and then the notice show, and nothing is sent before the
  second yes. On a board without a receiver the tap turns upload off first. Look at the notice at the largest text size.
  A native reader checks its Arabic and the Arabic of the other texts about moving and refused files, which are machine drafted.
- The choice between the public network and the store for tests in Cloud upload. Tests on a computer only (`StoreChoiceTest`, `StorePickerTest`,
  `HostedPlaceControllerTest`). The gateway for tests is deployed since 2027-01-01, and no phone and no board has run this. Set the level to Developer, choose the store for
  tests, save a key of it and run a test upload. Then the list must be off with the reason, also after *Forget storage* and after the app was closed. Before a test or a file the other store can still be chosen.
  Once more with a board that sent files to a store of its owner. Save the store for tests, leave the screen and open it again with no restart of the board. The list must still be on. Do it while the board sends files too, and wait for a minute after the save.
  A native reader checks the Arabic.
- **Before the page for a place opens on the public network and before an app goes to a store.** The button is on `main` and in the rolling Android build
  by a decision of the owner of 2027-01-02, so no merge waits for this. Three things are still needed, this list, a lawyer who reads the privacy policy and the
  [store answers](store-compliance.md), and a native reader of the Arabic. Not run on any phone. Tests on a computer against a stand in for the desk only
  (`HostedPlaceControllerTest`, `PlaceBlockTest`, `EncryptedPlaceVaultTest`), and the Keychain store of the iPhone was only compiled.
  Set the level to Developer and choose the store for tests on the page Share with everybody, and the desk and the gateway for tests are open since 2027-01-01. A debug build asks the same desks as a release. Run the whole list once on an Android phone and
  once on an iPhone. The board is paired over Bluetooth, set to Fixed, with a location and no storage. Use a board whose files may
  all be public, as the older ones on its card go up too. After a file its ID belongs to the store for tests, until a factory reset.

  One board is enough for one phone in this order. Once the store has a file or a good test of a sensor, nobody gets a key for
  it again. So keep the board off Wi-Fi in steps 1 to 6 and never tap Test upload. Upload then turns on and nothing goes out.
  Tap Forget storage after each of them, and the same phone gets a new key with a new yes. The second phone needs another
  board. With the same one it can do steps 1 to 6 a day after the last key, as long as the store has no file of the sensor.
  The app offers the same page for one hour and then again a day after it was opened first. So do steps 1 to 5 within one hour.
  Step 6 needs no page. Do it first, as its part with the closed desk can be seen only before the page was opened once.
  1. **A page closed half way.** Open Cloud upload and tap Open the page. Close it without a yes and come back. The app says that
     there is no place yet. Open the page again, say yes and come back. It works.
  2. **A lost link while the browser is open.** Open the page, carry the phone out of Bluetooth range until the link is gone,
     and say yes there. Come back into range and then to the app. The place still shows. When the link is back within 10 seconds the app
     goes on with no tap, and otherwise it asks for Bluetooth and Go on works. Nobody has to say yes again.
  3. **A lost link while the yes waits.** When the app asks for Bluetooth after a yes, lose the link once more, connect and tap
     Go on. Upload turns on with no second yes.
  4. **No internet.** Turn it off before coming back. The app says that there is no answer yet. Turn it on again. The app goes on.
  5. **The app is closed.** After the yes, close the app from the list of apps. Open it and the card again and tap I said yes, go on.
     It works with no second yes, which shows that the phone kept the receipt. This counts most on the iPhone.
  6. **Nothing where nothing belongs.** With the sensor set to Moving, with a storage, with Show public sensors off and with
     the desk closed, the card has no button for a place. With the desk of the store for tests closed it says that there are no places now.
     On Moving, with a GPS receiver, *Public trips* can show there, and that is right. Set the sensor to Fixed with no storage again.
  7. **The whole way.** Put the board on Wi-Fi. Open the page. The four characters on it are the ones in the app. Say
     yes and come back. The app goes on with no tap and says that upload is on. A file arrives in the store for tests.
  8. **After the first file.** Open the card again. It shows the place and goes on with no old try. Then
     remove the sensor from the app and add it again. Turning upload off and on still works, as the sensor keeps its key.
     The phone deletes its receipt with the sensor. So on one board do this step after the list for public trips below, which needs that receipt.
  9. **The app is deleted.** This deletes all readings on the phone, so do it only on a phone where that is fine, and always after
     the others, as the new install has no old receipt. Forget storage, open the page, delete the app and install it again. Set the level to
     Developer, choose the store for tests and open the card. It offers the place as for a new sensor and does not ask whether the person said yes.
  10. **The words.** Look at each step above in English and Arabic at the largest text size, and with TalkBack or VoiceOver. A native
     reader checks the Arabic (`place_offer_title` to `place_on`) and the two parts about the service in
     [privacy-policy-ar.md](privacy-policy-ar.md), which are machine drafted.
  Record the date, commit, phone, board and firmware commit, and the result of each step. Turn upload off at the end.
- **Before a page for public trips opens on the public network and before an app goes to a store.** The same decision and the same three things as for a place,
  with this list. Not run on any phone. Tests on a computer against a stand in for the desk only (`TripsControllerTest`, `PlaceBlockTest`).
  The public network has no trips. Use a board with a GNSS receiver and firmware v0.3.0 or later, whose trips may all be public, choose the store for tests and pair over Bluetooth.
  The app offers the same page for one hour and then again a day after it was opened first. So a new try on the same board with a page needs that hour or the next day.
  1. **A board with no storage.** Open the page, say yes and come back. The card shows two times, upload is off and the sensor is still on Fixed.
  2. **Too early.** *Set to Moving now* is off until the second time. Close the app and open it after that. It works, and upload turns on with it.
  3. **The wait.** The card says until when the files wait, as no fault. A file of the trip arrives in the store on the day after the next one.
  4. **A board with its place from this phone.** Turn upload off first. The card says that the old place stays public. The card then says that upload is off, and *Turn upload on* turns it on.
  5. **Another phone.** It says that it did not set the sensor up and opens no page.
  6. **The clock.** Set the time of the phone wrong by five minutes. The card says so and the sensor does not change.
  7. **Back to Fixed.** The card says that trips on the card still go up.
  8. **A lost link.** Carry the phone out of Bluetooth range right after the tap on *Set to Moving now*. Come back. The card says what the sensor does, and the next tap does the rest.
  9. **A sensor that is on Moving already**, with no storage. After the yes the card says that upload is off. It turns on by a tap after the second time.
  10. **Only a fixed place.** After a yes and before the first file tap Forget storage, with the sensor on Fixed. Tap *Only a fixed place instead*. The card says what the key ends.
     *Back to public trips* leads back. Go there again, open the page, say yes and come back. Upload is on and the sensor is still on Fixed.
     Do it with no Wi-Fi on the sensor. Once a first file had to wait at the store, the place counts as used for four days, which the phone cannot see. Then the card says
     after the yes that there is no place yet, and the yes for trips stays. That is right.
     Then try the other order on a new sensor or after Forget storage. Say yes on the page for trips, close the app before it asks, take the fixed place, close its page with no yes and come
     back. Upload must stay off, and the card asks for the yes on that page.
  11. **The words** in English and Arabic at the largest text size. A native reader checks the Arabic (`place_ends_trips` to `trips_held`).
- Reconnect over Bluetooth on the Wi-Fi of the sensor, not run on any phone since the fix of 2027-01-01. One Android
  phone and one iPhone, each in the same Wi-Fi as the board and paired with it, Device settings open and the link shown
  as Wi-Fi.
  1. Tap Reconnect over Bluetooth. The link must change to Bluetooth and stay there for two minutes.
  2. Open another app, come back and look again. It must still be Bluetooth, or come back as Bluetooth.
  3. Type a storage with its key in Cloud upload and save it. The key must be taken.
  4. Start again on Wi-Fi, turn Bluetooth off on the phone and tap the button. The app must say that Bluetooth is off and
     stay on Wi-Fi.
  5. Start again on Wi-Fi, carry the phone out of Bluetooth range but not out of the Wi-Fi, and tap the button. After the
     failed try, up to two minutes on the iPhone, the app must say that Bluetooth was not reached and show Wi-Fi again.
  6. Start again on Wi-Fi, fill in a storage without the key and tap the button in the form. The bucket and the address must
     still be there on Bluetooth, and the key field must be empty.
  7. On Bluetooth, carry the phone out of Bluetooth range but not out of the Wi-Fi. On Android the app must show Wi-Fi again
     after three tries. On the iPhone leave the app there, come back, and the page must show Wi-Fi.
  Record the date, commit, phone, board and firmware commit, and the result of each step.
- The time limit of a pairing, not run on any phone since the change of 2027-01-01. One Android phone and a board with a fixed
  PIN that the phone does not know. Start Add sensor and type nothing. After 30 seconds the page must say that the time
  ran out. Then type a wrong PIN at once. The page must say that the pairing did not finish. On an iPhone write down what the page says
  after the same wait.
- On an iPhone, rotation on Discover and History, and the name of a sensor that is on the Wi-Fi, out of Bluetooth
  range and never connected over Bluetooth (note 15).
- The GPS line on Today and in the location form ([device-location.md](device-location.md#the-gps-line)), not run on any
  phone. Host and simulator tests only (`GpsSightTest`, `TodayGpsLineTest`, `FollowGpsTest`, `DeviceFacadeTest`,
  `IosDevicePlaceTest`). One Android phone and one iPhone, and one board with a GPS receiver and an antenna.
  1. Start the board indoors without the antenna and open Today. The line must say that the GPS is searching.
  2. Leave it for 15 minutes from the start of the board with Today open. The line must say that there is no position. The
     hint must show with the sensor set to Moving and not with Fixed. In Device settings it must show with both.
  3. Put the antenna up under open sky. Within a minute of the first position the line must say that it was found.
  4. Take the antenna off. The line must change to searching with the age of the last position.
  5. Open a board without a receiver. There must be no line.
  6. Sync for more than 3 minutes with a position found. The line must change to the last GPS position with its age.
  7. Carry a moving sensor into another area with Today open. Its pin on Discover must stay until Device settings is opened.
  Record the date, commit, phone, board and firmware commit, and the result of each step.
- The TalkBack and VoiceOver walk in English and Arabic from
  [cross-platform-guide.md](cross-platform-guide.md).

## Recent changes, host and simulator only

No phone run of these changes is recorded. Each entry tells the state on its own date, so a later entry or
the concern docs can replace what it says.

- 2027-01-02, each file by its own footer version. A File Item and a Thing Collection rebuilt on the phone, and the check of
  the board's sidecar, take the version of 0.2 and the placement (`thing.placement`, new in 0.2.1) from the footer, where
  they took version 0.2.0 only. Files of version 0.2.0 give the same documents as before (`OpenSensorFooterTest`,
  `FileItemsTest`, `ThingCollectionsTest`, `PublishGateTest`). The test fixtures are
  the ones of stac-opensensor `be05b51`. No board writes 0.2.1 yet. Host tests only, no phone and no board run.
- 2027-01-01, files that wait for a day that the store named (page 11 `wait_until`, new after firmware v0.2.0). The card says until
  when and that nothing is wrong, and reads page 11 again after that time (`UploadTargetTest`, `DeviceUploadControllerTest`,
  `StoreChoiceTest`, `WaitingFilesTest`). Host tests only, no phone and no board run.
- 2027-01-01, moving sensors at the place of Walkthru.Earth. A notice with a tick before the trips of a sensor become public
  (`DeviceUploadControllerTest`, `TripNoticeTest`), the reason on a sensor with no GNSS receiver, and the number of files
  a store does not accept, which a person can confirm for that store or have offered once more (page 11 `refused`, `UploadTargetTest`,
  `TakenFilesNoteTest`, `DeviceUploadControllerTest`, `SettingsRepositoryTest`). The change to Moving and each upload start of a
  moving sensor follow one rule (`TripRule`), and a target that cannot be read sends nothing. Host tests only, no phone and no board run.
- 2027-01-01, Reconnect over Bluetooth on the Wi-Fi of the sensor. On Android the button did nothing, as the connect kept
  the open Wi-Fi link, so a storage key or a Wi-Fi password could not be saved at home. That fault was seen on a phone and a
  board. The button now replaces the Wi-Fi link, a lost link comes back over Bluetooth, and a radio that is off or a board
  out of reach is said (`DeviceFacadeTest`). On the iPhone Bluetooth did open, but a failure was silent and a visit to
  another app went back to Wi-Fi (`IosBluetoothReconnectTest`, `CancellationChecks.swift`). Host tests and the iOS
  simulator only, no phone run of the fix.
- 2027-01-01, four small things after the phone test. A link lost over Bluetooth goes back to Wi-Fi after three failed tries,
  an open storage form keeps what was typed when the link changes, but for the keys, and Files asks for a connection only while
  there is none. A pairing that Bluetooth ended after its 30 seconds says so on Android, and Add sensor asks to have the PIN ready on
  both phones. iOS does not tell the app why a pairing ended, so an iPhone still says that the sensor was not reached
  (`DeviceFacadeTest`, `DeviceUploadControllerTest`, `BleDisconnectCausesTest`, `SetupLinkTest`, `FilesHintTest`, `SetupScreenTest`).
- 2026-12-29, stac-opensensor v0.2.0. The app reads and writes footers, Items and Collections of version 0.2 only.
  A file of another footer version stays in the archive and out of History, with a note in Files and History
  ([history pipeline](history-pipeline.md#a-file-of-another-footer-version)). The templates are a byte copy of
  firmware `cf2bf82` and the registry one of stac-opensensor `770f0886`. Host tests only, no phone and no board run.
- 2026-12-29, three faults seen after the first uploads of an ePaper-3.97 with an Android test build of `a29d884eb`.
  The note about files the store already has is a neutral note (`TakenFilesNoteTest`). An open Cloud upload card
  follows page 11 until the uploader rests, before it kept "Uploading" until a refresh
  (`DeviceUploadControllerTest`, `FollowUploadTest`). A sensor whose connection failed no longer counts as connected in
  My devices (`DeviceListMergeTest`). Host tests and the iOS simulator only, no phone and no board run of the fixes.
- 2026-12-25, maplibre-compose 0.22.0 on both phones
  ([#460](https://github.com/walkthru-earth/opensensor-space-mobile/issues/460)). The map engine is MapLibre Native
  in Rust, on OpenGL ES on Android and Metal on iOS. A pending fit gives way to a gesture that started since it began
  (`HandMoves`, tests in `MapFitTest`). Fits and insets are ordered engine commands, so the camera padding
  workaround of [#389](https://github.com/walkthru-earth/opensensor-space-mobile/issues/389) is gone. Its landscape
  and rotation check ran on Android (note 13) and stays open on an iPhone. The local release APK is 43,904,438 bytes, and the release of main
  before it 35,947,425. The map ran on the OnePlus 7 Pro on 2026-12-26 (note 11), no iPhone run.
- 2026-12-23, lean columns (firmware decision 0008). The app reads the one column set of all four boards, with
  `boot_id` on every row, the footer `clock`, `sensors` and `health`, and LIVE without `mono` and `pms`. Rows repeat
  only by Thing, `boot_id` and `sequence`. The estimated time of rows without UTC and the Waveshare batch estimate
  are gone. Older files stay in the archive, open in Metrics and have no History value. The templates are a byte
  copy of firmware `48fec03` and the registry one of stac-opensensor `a2d1d03`. The lean Parquet fixtures are
  made by the tests from the documented layout, not by a board. Host tests and the iOS simulator only, no phone
  and no board run.
- 2026-12-22, firmware #292 (SEN63C and SPS30 on the Waveshare V2). The bundled templates are a byte copy
  of firmware `0584f1a` and the registry one of stac-opensensor `732983f`. Values of one quantity from several
  sensors stay apart by property and procedure, each named by its sensor. Host tests and the iOS simulator
  only, no phone and no board run.
- 2026-12-22, predictable file names (firmware decision 0007). `DataFileName` is the one name form,
  `data_HHMM.parquet` with `_02` to `_99`. A `data_` file with another name is ignored on the card, in a
  cloud listing and in the phone archive, and never deleted. An archive from before therefore shows no
  history until the owner moves those files. File Items, footers and Collections follow the fixtures of
  the stac-opensensor commit in the fixture README. Page 11 `taken` shows a note. Host tests and the
  iOS simulator only. No board writes these names yet, so no phone and no board run.
- 2026-12-22, upload without a Thing Collection (gap 1 of firmware #261). The *Upload files* switch
  reads page 11 again and asks before it turns upload on while `collection` is not `ok`, missing or
  unknown. Upload that is already on shows the same reason in the card. Host tests cover each value
  and both choices, and iOS simulator tests render the question, the hint and the way to the missing
  field with a fake board (`CollectionGapTest`, `CollectionGapLayoutTest`). No phone or board run.
- 2026-12-18, part of #266. `ThingCollections.build` names the storage of the owner's upload target
  as the board's Collection builder does (firmware decision 0006, stac-opensensor dbcc4a41).
  `CollectionStorage.of` maps a committed `UploadTarget` to the `partition:glob` scheme and
  location and the `storage:schemes.upload` entry, `s3://` for AWS, generic and source.coop,
  `gs://` with no scheme for GCS and `az://` for Azure, and the Collection then lists the Storage
  extension after the Partition extension. A target missing a value the board needs gives no
  storage. The v0.1.0 `owner.json` `prefix` stays an `s3://` glob with no scheme. Nothing in the
  app calls the builder yet, so no screen changes.
- 2026-12-18, Android Auto-sync keeps its summary and derive at the deadline
  ([#59](https://github.com/walkthru-earth/opensensor-space-mobile/issues/59)). Collection gets seven
  of the worker's eight minutes. The last minute posts the summary and derives the days the saved files
  touch, also when the deadline or a runner failure cut the collection. A cut device reports the files
  it verified before the stop (`DeviceFacade.syncInBackground` `onCancelled`), and the worker adds them
  up per run (`RunTally`). A derive that the last minute cuts queues the charging backfill. Host tests in
  `SyncWorkerBudgetTest` and `DeviceFacadeTest`.
- 2026-12-18, `docs/transports.md` names the LAN framers that replaced `LanFrameSplitter` (#300).
- 2026-12-18, every shipped library in the app notices. The AboutLibraries Gradle plugin 15.3.0
  lists the resolved runtime libraries of the Android app and the iOS framework at build time, and
  *Third-party notices* shows that list, the licence texts and the own notices of the MIT and BSD
  libraries, among them MapLibre Native's notices for its binaries (BSD-2-Clause). `NOTICE` and the
  README list `@protomaps/basemaps` 5.7.2 for the map styles. `checkLibraryNotices` fails `verify`
  and `verifyIos` for a library without a licence or its notices. `FocusContrastTest` reads each
  colour from the named layer only. Review of #399 added the Rust standard library notice of the
  MapLibre AAR, Skia and the libraries Skiko links into the iOS app at the revisions Skia m156 pins,
  and the MPL-2.0 text for OkHttp's Public Suffix List. The check now compares the MapLibre and
  DataStore notices byte for byte with their resolved archives, the iOS list reads only
  `iosArm64CompileKlibraries`, and the section rows say whether they are expanded.
- 2026-12-18, third-party notices in the apps. Settings, About, *Third-party notices* shows `NOTICE`,
  the Apache License 2.0 and the OFL texts on both phones. `NOTICE` and the README table list the
  vendored Uber H3 v4.5.0 with its upstream `NOTICE`. The map info credits GeoNames with the licence
  link, a modified note and the as is notice, and the area picker credits Natural Earth.
  `make_countries.py` fetches the versioned 5.1.1 zip and checks its SHA-256 and `VERSION.txt`.
  The cell picker focus is `FloatingControl.focused(dark)`, a darker teal on the light basemap and a
  lighter one on the dark basemap, 3:1 on land, water and paper (`FocusContrastTest`).
  `ThemeLintTest` scans `ui/map` too.
- 2026-12-18, firmware #284 (upload target keys, upload on every board). CI checks out
  opensensor-space-firmware `109afb3`, whose templates and `os_notices.h` equal those of `dc55ab8`.
  A pasted CA header must end its line, with at most one space and one CR before the line feed, as
  the board's mbedtls reader needs. A generic endpoint change from LAN, serial or a link that may not
  carry keys makes the board drop its keys, page 8 `complete` 0 with `key_id_set` and `secret_set` 0.
  The Cloud upload card then says so and asks for both keys over paired Bluetooth, and a commit the
  board refuses with `ERROR` 12 naming a key the request did not carry reads the pages again and
  shows the same words (`DeviceUploadResult.KEYS_NEEDED`).
- 2026-12-17, firmware #144 `upload_stopped` notice. `StatusNotice.UPLOAD_STOPPED` reads STATUS `nt`
  bit 6, the lowest priority (bit 5, 0, 1, 3, 2, 4, 6). It is not a fault, every row is still on the
  card, so the Station page shows it as a quiet note with the board's words and a Cloud upload button
  that opens the device settings, where the Cloud upload card is. CI now checks out
  opensensor-space-firmware `dc55ab8`, whose templates are those of `8d418c7`, so
  `FirmwareNoticesTest` checks bit 6 too. No board raises the bit yet.
- 2026-12-17, firmware #277 (salted `device_id`, mDNS `thash`, factory reset). The bundled templates
  are byte copies of opensensor-space-firmware `8d418c7` `docs/shared/templates`, with new `dict`s for
  every board and a fourth board, Waveshare ESP32-S3-ePaper-3.97 SEN63C, shown with a derived profile.
  The old digests are retired. LAN discovery matches TXT `thash` against each known Thing id, and the
  app re-pins `dev` only over a bonded BLE link when the Thing id is unchanged and `fw` changed. No
  board has run this firmware with this app yet.
- 2026-12-17, STATUS notices. `DeviceStatus.noticeBits` reads STATUS `nt`, and `StatusNotices` returns
  the raised bits the app knows in the firmware priority, bit 5, 0, 1, 3, 2, 4. The Station page shows
  the top one at every level while the link is ready, with the board's words. `battery_low` and the
  other faults show as a warning, `flash_fallback` as a quiet note. Unknown bits are ignored, and
  firmware without `nt` shows none. A background run whose LAN browse misses a board uses its bond,
  and the next run browses again (`BackgroundSyncRunnerTest`).
- 2026-12-17, Cloud upload settings (firmware pages 8 to 12, contract only on firmware main, the
  board still answers page 8 with `ERROR` 1). `UploadTarget` and `UploadStatus` parse the pages with
  every value nullable, `UploadRules` mirrors the firmware key checks, `UploadRequests` builds the
  draft, part and commit requests within 511 bytes. The Device settings Cloud upload card sets the
  target, tests it, turns it on after consent and forgets it. The Bluetooth only guard covers every
  upload key on both phones. Host tests only. No board answers the pages yet, so no phone run.
- 2026-11-19, part of #350. The bundled templates are byte copies of opensensor-space-firmware
  a5545b4 `docs/shared/templates`, and CI checks out the firmware at that commit. The CoreS3
  dictionary is `f4f81218…`, which adds `lst` to LIVE, and its profile follows it. The templates
  carry column titles, decimals, groups and a primary column. LIVE `utc` is read through the
  template `live_keys` as the column `event_time_utc_us`, not as a header field. The registry is a
  byte copy of stac-opensensor main `204365f`.
- 2026-11-18, metrics from template hints and the registry. `AppProfile.derive` builds labels,
  decimals, display units, scales and the primary from the template hints, the Thing Collection and
  the bundled property and scale registries. Bundled profiles only overlay the family, hero and
  hidden columns. Scales come from the column or the registry, never a column name. LIVE shows for
  any template whose SHA-256 verifies, CrowPanel and served templates included. Every numeric column
  with a unit that shows a symbol charts in History and Files; auxiliary columns, such as the
  CoreS3 board temperature and battery, list after the measurements and only in Detailed and
  Developer, and each picker lists the Thing's own template order first, then the rest of the
  union. A served template joins the metric union (`MetricCatalog`), so its columns aggregate into
  tiers and show in Files and Stations with no app change. History opens on the Thing's own
  primary.
- 2026-11-18, #301. iOS Files offers Share daily files, as Android does. The zip holds
  `derived/v1/<thing>/day=….parquet` and manifests under the Android entry names. Evicted days are
  built again first, and the derived quota is paused until the zip is staged. `IosDailyFilesTest`
  covers the listing, a thing with no day file, a link, a day file gone before the zip and the
  evicted day manifests. A changed day loses its old file and manifest before it builds, so a day
  that fails to build is not exported, and the other days still are.
- 2026-11-17, `06a49bbe`. The bundled templates are byte copies of opensensor-space-firmware
  e2eb30b `docs/shared/templates`, which adds the CrowPanel e-paper template. CI checks out the
  firmware at that commit. CrowPanel has no reviewed app profile, so it renders with a profile
  derived from its template and has no LIVE view, hero or Today so far.
- 2026-11-10, `430c12f4`, part of #266. `ThingCollections.build` writes the Thing Collection in
  the canonical form of stac-opensensor v0.1.0. `PublishGate.boardFile` clears a board file only
  with the board's own sidecar after the phone's rebuild matches it. `PublishGate.phoneFile`
  publishes only this phone's own Thing and refuses every board file.
- 2026-11-09, `9503132c`, #272. The wizard runs Find, Name, Location, Site, Wi-Fi and Done.
  Location needs a confirmed res 8 cell from the area map. Site is optional and counts as saved
  only when pages 5 and 6 read back the same ([device-location.md](device-location.md#site)).
- 2026-11-04, `48360570`. The board kind publishes H3 resolution 8. The board writes the File Item
  and `FileItems` must rebuild the same Item. `FileItemSchemaTest` and `ProfileExampleTest` check
  it against the v0.1.0 profile. The JVM uses h3-java 4.5.1.
- 2026-10-29, `4af870c4`. The sensor clock, the Wi-Fi token and Sync over Wi-Fi run by themselves
  once per connection on both phones, through `SmartSyncPolicy`, `LanTokenPolicy` and
  `LanAutoEnable`. Their cards show only at Developer. `ios/tests/verify-native.sh` and a
  simulator build passed.
- 2026-10-27, `39388eab`. History reads a file by the template its board served before a bundled
  one. A dictionary with no reviewed profile has no LIVE view, no hero and no Today so far.
  `FirmwareTemplatesTest` fails when a local firmware checkout has other templates.
- 2026-10-26, `f92f2636`, #238. Today cards come from the template and the app profile. The
  profile hero picks the hero through `HeroRegistry`, and any other thing gets
  `GenericMetricHero`. Forget moved to the Today menu.
- 2026-10-26, `a60fba64`. History metrics come from the board template datastreams and the app
  profile. Rollups follow `opensensor:aggregate`.

## Evidence moved from other docs

The 2026-11-10 audit moved these dated records here from the concern docs. Each keeps its own
date and kind.

Phone observations.

- 2026-10-08, iPhone 16 Pro, Arabic map labels (#53). Up to maplibre-compose 0.19.0 the Apple
  build of `maplibre-native-ffi` compiled a bidi stub, so Arabic names drew unjoined and in the
  wrong order. The fix came on 2026-10-11 with maplibre-native-ffi #799. From
  `devices-and-discovery.md`.
- Undated, Android phone, LAN with the screen locked, before the Wi-Fi lock was added.
  Throughput fell from about 60 to about 12 files per minute, then TCP stalled for more than 5 s.
  The source gave no date, phone model or build. From `background-sync.md`.

Host and CI records, none of them a phone run.

- 2026-09-17, warm-up on the archive. DuckDB over 766 files and 14 boots of 10 minutes or more.
  After the firmware gate, minute 0 deviates from minutes 5 to 10 by 2.5 µg/m³ mean absolute,
  minute 3 by 1.7 and minute 7 by 0.6, inside one band. From `history-pipeline.md`.
- 2026-09-29, CI at `06ab6cc`. The
  [verify run](https://github.com/walkthru-earth/opensensor-space-mobile/actions/runs/36584773614)
  passed. The release run failed on the `apksigner` label format (`V2 Signer` in place of
  `Signer #1`) with a valid signature. From `build-and-release.md`.
- 2026-10-08, first hosted verify run. The
  [run for `27280bf`](https://github.com/walkthru-earth/opensensor-space-mobile/actions/runs/37741492239)
  passed with the Xcode 27 native validation job. Local validation that day used Xcode 27.0
  (27A266a), the iOS 26.5 simulator and the iOS 27 SDK. From `build-and-release.md`.
- 2026-10-08, rolling tag.
  [Release run 22](https://github.com/walkthru-earth/opensensor-space-mobile/actions/runs/37740192533/job/113192946568)
  for `cdd133c` passed verification, assembly and signer validation, then failed to push `latest`
  for lack of `workflows` permission. From `build-and-release.md`.
- 2026-10-08, R8 release APK size. Unminified universal APK 55,080,672 bytes, minified 6,596,149
  bytes with `mapping.txt`. With Discover the minified APK was 49,525,502 bytes, about 42.6 MB of
  it native libraries, started on the API 36 arm64 emulator only. From `build-and-release.md`.
- 2026-10-11, ABI filter (#61). With `arm64-v8a` and `armeabi-v7a` only, the minified release APK
  went from 51,731,831 to 35,130,751 bytes. From `build-and-release.md`.
- 2026-10-08, `RealArchiveTest` on an M-series Mac. All 767 archive files read in about 0.45 s on
  the JVM. Another record gave 766 files in 0.2 s with 67,272 rows. From `parquet.md`.

## Test devices

- OnePlus 7 Pro (GM1911), Android 16, over USB adb. `run-as` works with a debug build (2026-12-27). With a
  release build inspect through logcat and the app UI.
- iPhone 16 Pro, iOS 27.3 at the last recorded run.
- iPad Air 13-inch M2, iPadOS 27.0.1 at the last recorded run.

## How to record a run

Update the cells the run covers with its date and commit. Add a short note above when the cell
needs one. Put board and firmware observations in the board's `bench-verified.md`. Entries before
2026-10-26 are in git history (`git log -- docs/status.md`).
