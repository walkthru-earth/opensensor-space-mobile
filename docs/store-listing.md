# Store texts (draft)

> **Draft. Nothing here is published, and nothing may be yet.** It waits for three people, the owner, a
> lawyer, and a person who reads Arabic as a first language. The open points are in
> [What the owner decides](#what-the-owner-decides).

**Scope:** the words for Google Play, the App Store and Huawei AppGallery in English and Arabic, their
length limits, and the screenshots to make later.
**Related:** [store-compliance.md](store-compliance.md) (forms and permissions),
[privacy-policy.md](privacy-policy.md) (what the texts must agree with), [status.md](status.md) (phone evidence).

The texts say what the app on `main` does at `dec2306c`, 2026-12-29. Open pull requests are left out, also
[#507](https://github.com/walkthru-earth/opensensor-space-mobile/pull/507), the hosted upload. Read the texts
again when one of them is merged.

## Limits

Read on the pages of each store on 2026-12-29.

| Text | Google Play | App Store | Huawei AppGallery |
| --- | --- | --- | --- |
| Name | 30 ([page][g-text]) | 2 to 30 ([page][a-info]) | 30, 15 in Chinese ([rule 1.1][h-rules]) |
| Subtitle or short text | 80, short description ([page][g-text]) | 30, subtitle ([page][a-info]) | 80, brief introduction, at most 25 advised ([page][h-apk]) |
| Promotional text | No such field on the page | 170, may stay empty ([page][a-version]) | No such field on the page |
| Long text | 4,000 ([page][g-text]) | 4,000, plain text ([page][a-version]) | 8,000 ([page][h-apk]) |
| Keywords | No field. Up to five tags from a list in the console ([page][g-category]) | 100, see below | No field on the pages read |
| What is new | 500 ([page][g-new]) | 4,000, not offered for the first version ([page][a-version]) | 500 ([page][h-apk]) |

- **Apple gives two limits for the keywords.** The [field reference][a-version] says 100 bytes, and the
  [product page guide][a-page] says 100 characters. An Arabic letter takes two bytes, so the Arabic list is kept
  under both. Each keyword needs more than two characters.
- All other limits are in characters. The count is of Unicode characters, with spaces, line breaks and Arabic
  vowel marks.
- One text serves more than one store where it can. The limit next to it is then the smallest one.

[g-text]: https://support.google.com/googleplay/android-developer/answer/9859152?hl=en
[g-new]: https://support.google.com/googleplay/android-developer/answer/9859348?hl=en
[g-category]: https://support.google.com/googleplay/android-developer/answer/9859673?hl=en
[g-pictures]: https://support.google.com/googleplay/android-developer/answer/9866151?hl=en
[g-rules]: https://support.google.com/googleplay/android-developer/answer/9898842?hl=en
[g-health]: https://support.google.com/googleplay/android-developer/answer/16679511?hl=en
[a-info]: https://developer.apple.com/help/app-store-connect/reference/app-information/app-information/
[a-version]: https://developer.apple.com/help/app-store-connect/reference/app-information/platform-version-information/
[a-page]: https://developer.apple.com/app-store/product-page/
[a-pictures]: https://developer.apple.com/help/app-store-connect/reference/app-information/screenshot-specifications/
[a-category]: https://developer.apple.com/app-store/categories/
[a-rules]: https://developer.apple.com/app-store/review/guidelines/#accurate-metadata
[h-apk]: https://developer.huawei.com/consumer/en/doc/app/agc-help-releaseapkrpk-0000001106463276
[h-rules]: https://developer.huawei.com/consumer/en/doc/app/50104-01
[h-pictures]: https://developer.huawei.com/consumer/en/doc/app/agc-help-app-material-requirement-0000001146534651
[h-category]: https://developer.huawei.com/consumer/en/doc/50103

## Texts

The Arabic follows the English sentence by sentence, in the formal Arabic and with the words of the app on
`main`. It was drafted by a machine.

### Name, all three stores

**`name.en`** 16 of 30 characters

```text
opensensor.space
```

**`name.ar`** 16 of 30 characters

```text
opensensor.space
```

### Subtitle, App Store

**`subtitle.en`** 29 of 30 characters

```text
Sensor readings on your phone
```

**`subtitle.ar`** 25 of 30 characters

```text
قراءات المستشعر على هاتفك
```

### Short description, Google Play

**`short.en`** 75 of 80 characters

```text
Collect readings from your own sensor. See public air readings without one.
```

**`short.ar`** 64 of 80 characters

```text
اجمع القراءات من مستشعرك. وشاهد قراءات الهواء العامة دون مستشعر.
```

### Brief introduction, Huawei AppGallery

Both keep to the 25 characters that Huawei advises.

**`brief.en`** 25 of 80 characters

```text
Sensor data on your phone
```

**`brief.ar`** 25 of 80 characters

```text
بيانات المستشعر على هاتفك
```

### Promotional text, App Store

**`promo.en`** 120 of 170 characters

```text
See public air readings on a map, without a sensor. With your own sensor, set it up and keep its readings on your phone.
```

**`promo.ar`** 92 of 170 characters

```text
شاهد قراءات الهواء العامة على خريطة، دون مستشعر. ومع مستشعرك، أعدّه واحفظ قراءاته على هاتفك.
```

### Long text, all three stores

**`long.en`** 2,757 of 4,000 characters

```text
opensensor.space copies the readings of your own sensor to your phone, and shows them in plain words and charts. It also has a map of public air readings.

What you need
A sensor is needed for setup and sync. It must run a recent version of the opensensor.space firmware and have Bluetooth. Public readings work without a sensor.

Public map
The app opens on a map of public air readings. The map shows averages for areas, never exact points. Tap an area to see its values. You can look at the averages of the latest day of data or of 7 days. The map names the day its data runs to. Some places have no public data yet. New map data needs internet.

Set up your sensor
Add your sensor over Bluetooth. Your phone may ask for a pairing code. The app then leads you through the steps your sensor asks for, such as its name, its area and its Wi-Fi. You pick the area on a map, and each area is about 0.74 km². A moving sensor with its own GPS can use that instead.

Copy its readings
The app copies the files of your sensor over Bluetooth or your own Wi-Fi. It checks every file, and a file counts as synced only after it passes. The app deletes no files on the sensor. Auto-sync is off until you turn it on for a sensor. The app then copies new files in the background when your phone allows it.

See the readings
See live readings while a sensor is connected. What you see depends on what the sensor measures, such as particles, temperature and humidity. History shows charts for a day, a week, a month or a year. Readings saved on your phone open without internet and without the sensor nearby. The levels Simple, Detailed and Developer set how much the app shows.

Share your files
Share or save all files as one zip, or share daily files. The files are in the open Parquet format. The app asks first when the files may show where a moving sensor was.

Your data
The app has no account and no ads. It does not upload your readings. They leave your phone only when you share or save them, or, on some phones, when you move the app to a new phone. A sensor that supports it can upload its own files to online storage you own. This is off until you turn it on for that sensor and confirm. The files hold every reading, the area, IDs and serial number of the sensor, and the owner details you typed. Files made by a moving sensor can show where a person was and when. All these files are labelled CC BY 4.0. Files in public storage cannot be taken back. The app asks for approximate location only when you tap to use it, and never for your exact location. You can turn off public sensors in Settings, and the map then uses no internet.

Language and help
The app is in English and Arabic. It is published by Walkthru.Earth. For help, write to hi@walkthru.earth.
```

**`long.ar`** 2,496 of 4,000 characters

```text
ينسخ opensensor.space قراءات مستشعرك إلى هاتفك، ويعرضها بكلمات بسيطة ورسوم بيانية. وفيه أيضًا خريطة لقراءات الهواء العامة.

ما تحتاج إليه
يلزم مستشعر للإعداد والمزامنة. يجب أن يعمل بإصدار حديث من البرنامج الثابت من opensensor.space وأن يكون فيه Bluetooth. تعمل القراءات العامة دون مستشعر.

الخريطة العامة
يفتح التطبيق على خريطة لقراءات الهواء العامة. تظهر على الخريطة متوسطات للمناطق، ولا تظهر نقاط دقيقة أبدًا. اضغط على منطقة لترى قيمها. يمكنك عرض متوسطات آخر يوم من البيانات أو متوسطات 7 أيام. يظهر على الخريطة اليوم الذي تصل إليه بياناتها. بعض الأماكن ليس لها بيانات عامة بعد. تحتاج بيانات الخريطة الجديدة إلى الإنترنت.

إعداد مستشعرك
أضف مستشعرك عبر Bluetooth. قد يطلب هاتفك رمز الإقران. ثم يرشدك التطبيق في الخطوات التي يطلبها مستشعرك، مثل اسمه ومنطقته وشبكة Wi-Fi الخاصة به. تختار المنطقة على خريطة، ومساحة كل منطقة نحو 0.74 كم². يمكن لمستشعر متنقل له GPS خاص به أن يستخدمه بدلًا من ذلك.

نسخ قراءاته
ينسخ التطبيق ملفات مستشعرك عبر Bluetooth أو شبكة Wi-Fi لديك. ويفحص كل ملف، ولا يُعدّ الملف متزامنًا إلا بعد اجتياز الفحص. لا يحذف التطبيق أي ملفات من المستشعر. تبقى المزامنة التلقائية متوقفة حتى تشغّلها لمستشعر. وعندها ينسخ التطبيق الملفات الجديدة في الخلفية عندما يسمح هاتفك بذلك.

عرض القراءات
شاهد القراءات المباشرة أثناء اتصال المستشعر. يعتمد ما تراه على ما يقيسه المستشعر، مثل الجسيمات ودرجة الحرارة والرطوبة. يعرض السجل رسومًا بيانية ليوم أو أسبوع أو شهر أو سنة. تُفتح القراءات المحفوظة على هاتفك دون إنترنت ودون أن يكون المستشعر قريبًا. تحدد المستويات «بسيط» و«مفصّل» و«للمطوّرين» مقدار ما يعرضه التطبيق.

مشاركة ملفاتك
شارك كل الملفات أو احفظها كملف zip واحد، أو شارك الملفات اليومية. الملفات بتنسيق Parquet المفتوح. يسألك التطبيق أولًا عندما قد تُظهر الملفات أين كان مستشعر متنقل.

بياناتك
لا حساب في التطبيق ولا إعلانات. وهو لا يرفع قراءاتك. لا تغادر القراءات هاتفك إلا عندما تشاركها أو تحفظها، أو، في بعض الهواتف، عندما تنقل التطبيق إلى هاتف جديد. يستطيع المستشعر الذي يدعم ذلك رفع ملفاته إلى تخزين على الإنترنت تملكه. يبقى هذا متوقفًا حتى تشغّله لذلك المستشعر وتؤكد. في الملفات كل قراءة، ومنطقة المستشعر ومعرّفاته ورقمه التسلسلي، وبيانات المالك التي كتبتها. يمكن أن تُظهر الملفات التي سجّلها مستشعر متنقل أين كان شخص ما ومتى. كل هذه الملفات تحمل وسم الرخصة CC BY 4.0. لا يمكن استرجاع الملفات من تخزين عام. يطلب التطبيق الموقع التقريبي فقط عندما تضغط لاستخدامه، ولا يطلب موقعك الدقيق أبدًا. يمكنك إيقاف المستشعرات العامة في الإعدادات، وعندها لا تستخدم الخريطة الإنترنت.

اللغة والمساعدة
التطبيق بالإنجليزية والعربية. تنشره Walkthru.Earth. للمساعدة، راسلنا على hi@walkthru.earth.
```

### Keywords, App Store

**`keywords.en`** 82 of 100 characters, 82 of 100 bytes

```text
air quality,sensor,PM2.5,PM10,particles,humidity,temperature,open data,map,history
```

**`keywords.ar`** 49 of 100 characters, 86 of 100 bytes

```text
جودة الهواء,مستشعر,جسيمات,رطوبة,حرارة,خريطة,PM2.5
```

Google Play and AppGallery get no keyword list. Both forbid lists of search words inside the other texts
([Google][g-rules], [Huawei rule 1.14][h-rules]).

### What is new

For Google Play and AppGallery. The App Store asks for it from the second version on.

**`new.en`** 264 of 500 characters

```text
This is the first version.
See public air readings on a map, without a sensor.
Add your own sensor over Bluetooth and set it up.
Copy its files over Bluetooth or your own Wi-Fi.
See live readings and history, and share your files.
The app is in English and Arabic.
```

**`new.ar`** 225 of 500 characters

```text
هذا هو الإصدار الأول.
شاهد قراءات الهواء العامة على خريطة، دون مستشعر.
أضف مستشعرك عبر Bluetooth وأعدّه.
انسخ ملفاته عبر Bluetooth أو شبكة Wi-Fi لديك.
شاهد القراءات المباشرة والسجل، وشارك ملفاتك.
التطبيق بالإنجليزية والعربية.
```

### Medical notice, only if the lawyer asks for it

Not part of the long text. Google asks for this notice from health and medical apps ([page][g-health]), and the proposed
answer in [store-compliance.md](store-compliance.md#google-play) is that this app has no health feature. The limit
here is the room left in the long text of 4,000 characters, after one empty line.

**`disclaimer.en`** 176 of 1,241 characters

```text
This app is not a medical device and does not diagnose, treat, cure, or prevent any medical condition. Ask a healthcare professional for medical advice, diagnosis or treatment.
```

**`disclaimer.ar`** 160 of 1,241 characters

```text
هذا التطبيق ليس جهازًا طبيًا، ولا يشخّص أي حالة طبية ولا يعالجها ولا يشفيها ولا يقي منها. اسأل متخصصًا في الرعاية الصحية عن المشورة الطبية أو التشخيص أو العلاج.
```

## Category

A proposal. The main job of the app is to set up a sensor and copy its files.

| Store | Proposed | Why | Other choice |
| --- | --- | --- | --- |
| Google Play | Tools | Setup and sync of a device | Weather, which [Google][g-category] describes as weather reports |
| App Store | Utilities | [Apple][a-category] names measurement as an example | Weather as the second category |
| Huawei AppGallery | Tools, then Tools | From the [list][h-category]. The console may show a newer one | Lifestyle, then Weather & calendars |

Health and medical categories are left out, since the texts make no health claim.

## Screenshots to make later

None exists yet. Make each one in English and in Arabic, from the release that is sent.

| # | Screen | What it shows | Needs a sensor |
| --- | --- | --- | --- |
| 1 | Discover | The map with areas and the day the data runs to | No |
| 2 | Discover, a tapped area | The averages of one area | No |
| 3 | Station page | The reading now and Today so far | Yes |
| 4 | History, Week | The chart of one measurement | Yes |
| 5 | Add sensor, Location | The area map with one area picked, in a public place | Yes |
| 6 | Files | The list with every file synced | Yes |
| 7 | Device settings | Auto-sync and Wi-Fi in words | Yes |
| 8 | Settings, dark theme | Detail level, units and the public sensors switch | No |

| Store | Number | Size in pixels, upright | Also needed |
| --- | --- | --- | --- |
| [Google Play][g-pictures] | 2 to 8 for phones. At least 4 of 1080 x 1920 to be recommended | Each side 320 to 3,840, the long side at most 2.3 times the short one | Icon 512 x 512, feature graphic 1024 x 500 |
| [App Store][a-pictures] | 1 to 10 per size, with no transparency | iPhone 1206 x 2622 or 1179 x 2556 | iPad 13 inch, 2064 x 2752 or 2048 x 2732, since the app runs on iPad |
| [Huawei AppGallery][h-pictures] | 3 to 8 for an APK, at least 3 different ones ([rule 1.9][h-rules]) | 450 x 800, with each side 320 to 3,840 | Icon 216 x 216 or 512 x 512 |

- Show no Wi-Fi name, PIN, serial number, device ID, exact place or home area of a real person.
- Apple and Huawei allow no name or picture of another phone system in the pictures ([Apple 2.3.10][a-rules],
  [Huawei 1.16][h-rules]). Take each set on a phone of its own store.
- Only debug builds have the demo sensor. A picture of it must show what the released app shows.

## Where each claim comes from

| Part of the long text | Source |
| --- | --- |
| Plain words, charts, public map, what you need | [README](../README.md) (sync protocol 3 or later), [screens.md](screens.md) |
| Averages for areas and never points, latest day or 7 days, the day of the data, places with no data | [devices-and-discovery.md](devices-and-discovery.md) (`DailyCellFold`), `discover_real_info`, `discover_data_to`, `discover_no_areas` in `feature/discover` |
| Pairing code, setup steps, area of 0.74 km², moving sensor with GPS | [screens.md](screens.md), [device-location.md](device-location.md), `location_info`, `location_mobility_info` in `feature/device` |
| Copy over Bluetooth or Wi-Fi, checks, no delete on the sensor | [sync-engine.md](sync-engine.md), [AGENTS.md](../AGENTS.md), Contract and archive |
| Auto-sync off at first, in the background when the phone allows | `KnownDevice.autoSync`, [background-sync.md](background-sync.md) |
| Live readings, History ranges, saved readings, detail levels | [screens.md](screens.md), `station_more_info` in `feature/today` |
| Zip, daily files, the question before a track is shared | [screens.md](screens.md#export) |
| No account, no ads, no upload by the phone, location, the switch | [privacy-policy.md](privacy-policy.md) |
| Moving to a new phone, on some phones | [privacy-policy.md](privacy-policy.md). Only the transfer between Android phones copies the files and the sensor records (`data_extraction_rules.xml`). An iPhone leaves both out of its backup (`IosFiles.kt`, `IosAppDatabase.kt`) |
| Upload by the sensor, off at first, what the files hold, CC BY 4.0 | [privacy-policy.md](privacy-policy.md), `upload_explain`, `upload_on_consent` in `feature/device` |

**Built is not the same as checked on a phone.** The texts name all of these, and [status.md](status.md) has no phone run
of them yet.

- The setup wizard with a real sensor.
- Saving an area to a real sensor. The one run used the demo sensor.
- A moving sensor with its own GPS.
- A full Auto-sync cycle.
- Pairing and a file sync over Bluetooth on an iPhone. The one recorded try of a sync, on an iPad, failed after a reflash
  of the board had reset the pairing (note 1).
- The upload by a real sensor.
- The zip of all files. The recorded exports are daily files, up to the share sheet.

The app has also not run on a Huawei phone yet ([store-compliance.md](store-compliance.md#huawei-appgallery)).

## What the owner decides

1. **Publisher.** The texts say Walkthru.Earth, and other documents write walkthru.earth. The name in each store account must match
   the registered company.
2. **Name.** `opensensor.space` is the name in the app. Huawei allows no special characters in a name and does not
   name the full stop in its examples ([rule 1.4][h-rules]). Whether the name is free in each store was not checked.
3. **One word for the sensor.** The app on `main` says only المستشعر. The word الحساس comes with the new texts of #507. If الحساس wins,
   change these texts and the app together.
4. **Formal or Egyptian Arabic.** The app on `main` is formal, so this draft is too. The plan is Egyptian Arabic, and #507 brings the first
   Egyptian texts. The store text and the app should change in the same release.
5. **Two more word pairs in the app.** Pairing is both الإقران and الاقتران, and Bluetooth is both Bluetooth and بلوتوث. This draft
   takes the more frequent one of each, الإقران and Bluetooth.
6. **Category**, from the table above.
7. **Medical notice.** With the lawyer. The app shows air values beside the limits of the World Health Organization with
   short advice. The texts do not mention that, but screenshots 1 to 4 can show the mood, the advice or the guideline line,
   and pictures are part of the store page. The lawyer looks at those four too.
8. **Source of the public readings.** The texts say public readings and name no source. The app credits OpenAQ on the map. Each data provider
   keeps its own licence, as the app says in `discover_real_info`. Decide with the lawyer if the store text needs the credit too.
9. **Age of the public readings.** On 2026-12-27 a phone still showed data to 8 October ([status.md](status.md), note 18). The
   texts promise no fresh data. Decide if the feed must be newer before a release.
10. **Technical names.** Bluetooth, Wi-Fi, GPS, Parquet and CC BY stay, since the texts cannot say what the app needs without them.
11. **Where to get a sensor.** The texts say that one is needed and not where to find it. A link needs a page first.
12. **Upload paragraph.** Keep it, or leave it out until the first real upload is done.
13. **Pictures.** A real sensor or the demo sensor, and which phones and iPad.
14. **Addresses for the forms.** The App Store needs a support page with contact details, and each store needs the address of the
    privacy policy. The policy is in English only.
15. **What must run on a phone first.** The proposal is that the App Store text waits for a file sync over Bluetooth on an iPhone,
    and that all texts wait for the setup wizard with a real sensor and one full Auto-sync cycle. If a text must go out earlier, take
    copying over Bluetooth out of the App Store text, and leave the Auto-sync sentences out of all texts.
16. **Google's scanner on Android.** The sticker scan uses a Google library that can send usage data to Google
    ([privacy-policy.md](privacy-policy.md#googles-scanner-on-android)). The texts do not mention it. Decide with the lawyer if the
    Google Play text should. That text then differs from the other two, since the iPhone app has no such library and the scan needs Google services.

## Check the counts

Run this after every change. It reads the texts from this file, compares each count with the number written next to it
and with the limit, and checks that the Arabic has as many lines and sentences as the English.

```sh
python3 - docs/store-listing.md <<'PY'
import re, sys
doc = open(sys.argv[1], encoding="utf-8").read()
number = lambda s: int(s.replace(",", ""))
entry = r"^\*\*`(\w+)\.(en|ar)`\*\* ([\d,]+) of ([\d,]+) characters(?:, (\d+) of (\d+) bytes)?\n\n```text\n(.*?)\n```$"
texts, bad = {}, 0
for name, lang, said, limit, said_b, limit_b, text in re.findall(entry, doc, re.M | re.S):
    ok = len(text) == number(said) <= number(limit)
    if said_b:
        ok = ok and len(text.encode()) == int(said_b) <= int(limit_b)
    texts.setdefault(name, {})[lang] = [len(re.findall(r"[.!?؟](?=\s|$)", line)) for line in text.split("\n")]
    bad += not ok
    print("ok " if ok else "BAD", f"{name}.{lang}", len(text), "of", limit, f"({len(text.encode())} bytes)")
for name, both in texts.items():
    if both["en"] != both["ar"]:
        bad += 1
        print("BAD", name, "lines or sentences differ", both)
print(len(texts), "texts in two languages,", bad, "problems")
sys.exit(bad > 0 or len(texts) != 9)
PY
```
