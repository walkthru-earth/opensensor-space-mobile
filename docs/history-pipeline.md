# History pipeline, index → tiers → derived day → charts

**Scope:** everything between a verified file in the archive and a coloured column on screen: the file index, the metric registry, aggregation tiers, the derived daily Parquet, the friendly layer, chart binning.
**Code (pure, `:core:history` `commonMain`, JVM and iOS):** `Metrics.kt`, `FileTemplates.kt`, `Rollup.kt`, `Aggregation.kt` (`Resolution`, `Aggregator`, `Bucket`), `Columns.kt`, `HistoryModel.kt` (`HistoryRange`, `HistorySeries`, `HistoryColumn`), `HistoryWindow.kt`, `FileSummary.kt`, `ParquetIndexer.kt`, `DailyParquetBuilder.kt`, `HistoryOrchestrator.kt`, `RowChecks.kt`, `HistoryDeriver.kt` (`HistoryDeriver`, `HistoryRefresher`, `DeriveBackfill`), `DeriveSignature.kt`, `DerivedStore.kt` (`DerivedStore`, `DailyManifest`, `DailyDerivedBuilder`, `DerivedDayReader`), `DerivedDays.kt`, `DerivedFileSystem.kt`.
**Code (`:core:templates` `commonMain`, JVM and iOS):** `BoardDescriptors.kt`, `TemplateHrefs.kt`. History holds what they verify in `ServedTemplates` and names a footer link `TemplateLink`.
**Code (`:core:database`):** `RoomDerivedDays` and `RoomHistoryTiers`, the Room adapters of both phones.
**Code (`:family:air`):** `AirMood.kt` (with `NowReading`), `WhoGuidelines`, `EpaPm25Correction.kt`, `PmNowCast`, `QcRules`, `AirQc`, `SensirionQc`, `LiveQc`.
**Code (`:app`):** `data/history/HistoryModule.kt` (Hilt wiring of the shared deriver), `HistoryIndexer.kt`, `HistoryRepository.kt`, `ui/history/` (the Android host), `ui/files/FileChartCard.kt`.
**Code (shared screen):** `feature/history/`.
**Tests:** `AggregationTest`, `ColumnsTest`, `AirMoodTest`, `FileSummaryTest`, `ParquetIndexerTest`, `RealArchiveTest` (the real archive when the firmware repo is a sibling), `HistoryDeriverTest` (`commonTest`, on the JVM and the iOS simulator over each platform's real derived files); `HistoryIndexerTest`, `HistoryRepositoryTest`.
**Related:** [parquet.md](parquet.md) (the reader/writer underneath), [data-model.md](data-model.md) (the tables), [screens.md](screens.md) (what is drawn).

## Flow

```mermaid
flowchart LR
  F[("archive/*.parquet<br/>verified")] --> I["HistoryIndexer<br/>(ParquetIndexer)"]
  I --> AF[("archived_file<br/>index cols")]
  AF --> DV["HistoryDeriver.deriveStale()<br/>per UTC thing-day, signature-gated"]
  DV --> AG["Aggregator → metric_bucket<br/>15 min · 1 h · 1 day, one row per metric"]
  DV --> DD["DailyDerivedBuilder → derived/v1/…/day=….parquet + manifest"]
  AG --> HR["HistoryRepository.observe"]
  F --> HR
  HR --> CO["Columns.rebin / axisMax"]
  CO --> UI["BandColumnChart · DayRing · CalendarHeatmap · Today cards · FileChartCard"]
```

**When it runs:** index at sync time (same upsert as the row), then the shared start order below
(back-fill in batches of 100, never-indexed rows first, failures retried once per pass),
`clearEstimates()` at the start of every derive pass, and `deriveStale()` at process start
(`OpenSensorApplication`), in `DeriveWorker` for the days a post-sync pass deferred, and from the
Settings storage controls (`AppStorageControls`). After a sync the pass is
`historyDeriver.deriveAfterSync(startedMs)`, which `DeviceLinkOwner.collectionFinished` launches in
the owner scope after the manifest refresh, and which `SyncWorker` calls when files arrived. Opening Files/History only observes Room. A day costs
milliseconds.

### Pass order (`HistoryOrchestrator`, `:core:history`)

Both phones run the same order (#100). The shared `HistoryStartup.start` is called once per process,
from `OpenSensorApplication.onCreate` on Android and `IosArchive.startIndexRepair` on iOS
(`AppStartupTest`, `IosArchiveStartupTest`). It runs the storage janitor, then the feed block quota,
then `HistoryOrchestrator.run`. Beside it, it runs `TemplateRederive`, the one gate between served
templates (a template the cache loads at start or a board serves) and History work. Both phones use
it. It compares with the templates held when the gate is made, before any reader builds a day, so
a template the cache loads while the janitor runs still counts as a change. `HistoryStartup` derives the things it names
through `HistoryDeriver.deriveStale(things)`, the same call on both phones.

1. Changes settle for `TemplateRederive.SETTLE` (2 s) and coalesce into one check.
2. The check ends when no indexed file could resolve differently (`ArchiveIndex.anyIndexedNames`, one
   `EXISTS` query on the digest indices). A file could when its footer names the desc of a template
   added or removed, or names the dict of one and does not resolve by its own desc both before and
   after (`FileTemplates.pinned`). A fresh desc for a dict whose files resolve by their own desc reads
   nothing.
3. Otherwise every indexed file resolves over the templates before and after the change
   (`FileTemplates.at`). Only the things with a file whose resolved digest changed derive again
   (`deriveStale(things)`).
4. After a check that read the index, whether it derived or not, the next one waits 30 s, then twice
   as long each time up to 10 min, and back to 30 s after 10 quiet minutes (`TemplateRederive.Cooldown`,
   one per process). A board that keeps a known dict and rotates its desc costs a bounded number of
   reads and passes. Sync-driven derives never wait for it, and they read the live templates anyway.
5. A check whose index read or derive failed keeps the change pending and tries again once the
   cooldown ends, so a failing index retries at that pace and never loops.

No file is indexed again for a template.

`HistoryStartup` also runs `TemplateHrefs` beside the passes, on both phones (#260). A file whose
footer desc nothing resolves (not served, not cached, not bundled) names the bytes in its footer
`template.href`, so one anonymous, read only GET can recover them.

- `ArchiveIndexRepair` queues the `TemplateLink` (desc, dict, href) of each file it indexes that
  resolves no template, and never waits for it. Each time the switch turns on, and at start,
  `unresolvedTemplateLinks` sweeps files indexed earlier, one footer per desc, at most 16 links on
  the firmware template host. A link on any other host never counts toward the 16, and a sweep opens
  at most 64 footers in all (`MAX_FOOTER_OPENS`), so many unresolved descs with other hrefs cannot
  make it read without end.
- Nothing is sent while the Settings switch "Show public sensors" (`showPublicSensors`) is off, the
  one that gates the Discover feed and the basemap.
- Only an https href on the firmware template host is fetched, a commit pinned
  `raw.githubusercontent.com/walkthru-earth/opensensor-space-firmware/<commit>/docs/shared/templates/<board>/<dict>.json`
  (`TemplateLink.isFirmwareTemplate`). The firmware names the file by its dict (`kTemplateHref`,
  firmware `tools/pinned_uris.py`), and its bytes hash to the desc. Any other host, port, user, query or path is refused without a
  request. Both engines are built with redirects off (`OkHttpRangeEngine.newClient(followRedirects = false)`,
  `UrlSessionRangeEngine.create(followRedirects = false)`), and a 3xx answer fails.
- The body is capped at 256 KiB and the GET at 10 s. Binding is not timed, since it may wait while a
  board serves a template over BLE. A cache read that fails ends that link only. Each desc is tried at most once per
  app run, and a failure is remembered, at most 64 descs per run. Offline, a 404 or a timeout leaves
  the rows without metrics until a later run or a board serves the template. A cached `<desc>.json`
  that no longer hashes to its name or parses is deleted and fetched again.
- The bytes bind only when their SHA-256 is the footer desc and the template's dict is the footer
  dict. `BoardDescriptors.adopt` checks again, caches them as `<desc>.json`
  in `StorageRole.Templates` and adds them to `ServedTemplates`. `FileTemplates` and LIVE resolve
  them from there, and `TemplateRederive` derives the files' things again. A tampered body is dropped,
  and the log names only the desc and the reason, never the body or the href.

```mermaid
flowchart LR
  J["storage janitor<br/>+ feed block quota"] --> B["backfill<br/>ArchiveIndexRepair"]
  B --> D["derive pass<br/>platform derive"]
  W{"a record waits<br/>for its index"} --> B
  D --> W
```

- **Janitor first.** The startup sweep runs before the first back-fill, so an orphan final it adopts
  is indexed in the same start. A failed sweep is logged, and the feed block quota and the start go on.
- **Backfill, then derive.** `backfill` and `derivePass` share one lock, so a back-fill and a derive
  never overlap. A derive asked during a back-fill waits and then sees the indexed records. After each
  back-fill `run` derives once, and again whenever a record waits for its index.
- **Retry.** A back-fill that leaves a record waiting, because the index threw, runs again with the
  derive after 30 s, 1, 2, 4 and 8 min (`RETRY_DELAYS`), then waits for the next index change. The
  first index emission is the start pass, so a record still waiting is not retried twice. The
  index flow emits only when waiting changes, so without the retry it would wait for the next start.
- **Old time estimates.** `clearEstimates` takes the estimated span an older app wrote off the index. It runs
  inside a pass, first. A clock answer starts no derive, since it dates no file.
- **Every derive is a pass.** `HistoryDeriver.deriveStale` and `ensureDailyFiles` each run inside one
  `derivePass`, which is not reentrant. Both phones call the same deriver, Android through Hilt
  (`HistoryModule`) and iOS through `IosArchive`. The daily export calls `ensureDailyFiles` on both.
- **Held days.** A day a waiting record holds stays in History, see below.
- **Prune.** The old file cleanup writes its tombstone under the `DeviceCoordinator` writer lease,
  then its rebuild of the emptied things is a derive pass like any other.

## Index (`ParquetIndexer` → `archived_file`)

Derived from the **file**, never its name: rows, row groups, `file.purpose` from the `opensensor`
footer JSON, the boot from the footer, its first 16 hex digits being the row `boot_id`, then the UTC row count + span, that span as time since boot from the footer `clock`, sequence span, the valid rows of the headline metric (the template's primary column through its gate, null when no known template fits the file or the column cannot be read),
the footer `dictionary.sha256` and `template.sha256` as they are,
`indexedAt`/`indexError`. The repair hands the footer `template.sha256` of each file that indexes to
`BoardDescriptors.confirm`, which evicts a served template with the same 16 hex prefix and another
full digest (see `protocol-quickref.md`). The spans come from the footer statistics without decoding
(`fromStatistics`). A file without them decodes its event time and its `sequence`. Statistics with a negative null count or a
minimum above the maximum are no answer, the column is decoded instead. `purpose = codec-comparison-duplicate-rows`
(benchmark copies, read by `FooterOrigin` also from an older footer) is indexed but excluded from every history query (`withUtcBetween` filters on
`purpose`). A refused file keeps its row with `indexError`, and one of another footer version with
`ArchiveRecord.OTHER_FORMAT` ([below](#a-file-of-another-footer-version)). `ArchiveRecord.isIndexed` (indexed and no
error) is the one test of whether a row's index columns can be read, and `withUtcBetween` applies the
same test in SQL. `ArchiveRecord.awaitsIndex` (never indexed, or reopened) marks a row the back-fill
still has to read.

`Migration4To5` and `Migration8To9` reopen every row indexed without an error, and the one time iOS receipt import reads
every receipt as never indexed, since none of them holds the two footer digests as this app reads them. Until the back-fill
reaches it, such a row awaits its index.

### A file of another footer version

The app reads one footer version and has no code for an older one. A file whose footer states another version
(`OpenSensorFooter.formatOf`) is copied, checked and kept like any other. Its index row gets the constant
`ArchiveRecord.OTHER_FORMAT` as `indexError`, so it is in no chart, no day and no average, and `unindexed` never lists it again.
It does not stop the other files of its sensor. Nothing is removed by itself.

- **Files** lists it and opens it. The rows and columns are there, with a note that History shows at
  most averages an older app made from it.
- **History** counts such files in the archive card, apart from those that could not be indexed.
- **A day an older app derived from it** keeps its hours and averages while no readable file touches that day
  (`ThingDays.held`), also when the file itself is lost later (`HistoryDeriver.keepDaysOf`). A day with a readable
  file is built from the readable files alone.
- **The Day chart** of such a day has no points, since it reads the rows of the files. Week, Month and Year read the
  averages. `HistorySeries.averagesOnly` tells the two apart, so the chart says where the averages are and not that there
  are no readings.
- **A day that waits for a missing recording** stops waiting when it comes back in another format, as when the sensor
  lost it. It keeps its averages until a newer readable file of that day arrives, and is then built from the readable files.
- **Sync** compares size and CRC-32 only, so each file is copied once and not again at the next sync.
- **Import** refuses one of an older version with `OLD_NAME` and takes the others. One of a newer version is stored.
- **`PublishGate`** has no footer for it, so it clears nothing (`NoThingId`).
- **Sharing** it from Files asks about a possible track, also for a fixed sensor, since the app cannot read which one it is.

A file without a version of three numbers in its footer has no footer, as described below. When the app moves to another
footer version, a database step must reopen the indexed rows and those with `OTHER_FORMAT` that it can read then.

## File identity and cloud catch up (#273)

A file is the same file wherever it sits, on the card, in the phone archive or in the cloud, when its
Thing id, its File Item id and its SHA-256 match. `FileIdentity` (`:core:archive`) holds the three, and
`ArchiveRecord.identity` gives it for a record whose `sha256` is known. The File Item id is the UTC
date of its folder and the file name without `.parquet`, `2026-10-24_data_1300`, as `FileItems.build`
sets it. A bare name such as `data_1300.parquet` or `day.parquet` comes back every day, so the planner
matches every file by its full Hive path. `DataFileName` (`:core:model`) is the one reader of the slot
name `data_HHMM.parquet`, with `_02` to `_99` for a further file of the slot. A `data_` file with any
other name is ignored on the card, in the cloud and in the phone archive, and never deleted, renamed or
rewritten. The collection and the startup janitor count them in a log line. `CloudCatchUp` skips them as
`NOT_A_DATA_FILE`. `FileChecksum` (`:core:model`) is the
one parser and writer of the `file:checksum` multihash, `1220` then 64 hex characters, used by the
File Item writer, the Collection parser and the planner below.

`CatchUpPlanner` (`:core:sync`, pure) plans a restore or a catch up of one owned Thing from a remote
listing, each object's key, size and `file:checksum` when the reader has it. `CloudCatchUp` runs it
over the `ArchiveIndex` and the removed files of the archive's `DeviceCoordinator`, and downloads
nothing. No reader exists yet. Each entry gets one decision.

| Remote file | Decision |
| --- | --- |
| Same full Hive path as an archived file, with the same checksum | Skip, `SAME_FILE`. Listed in `CatchUpPlan.uploaded` for raw files |
| Same name, other checksum | Conflict, `OTHER_CHECKSUM`. The archived copy is never overwritten |
| Same name, no checksum on one side, same size | Skip, `SAME_NAME_UNPROVEN`. Never fetched again |
| Same name, no checksum on one side, other size | Conflict, `OTHER_SIZE` |
| Archived bytes under another name | Skip, `SAME_BYTES_OTHER_NAME` |
| Another compacted name on a day whose compacted file is archived | Conflict, `DAY_HAS_OTHER_FILE` |
| The listing holds it twice | One planned, the first that carries a checksum, the rest `REPEAT_IN_LISTING`. Two different files for one name are both a conflict |
| Removed by the user in Settings, the same name and size | Skip, `REMOVED_BY_USER` |
| Anything else in this Thing's dated files | Fetch |

Raw and compacted files never mix (bridge decision 13). `CloudPrefixes` names the raw prefix, the
board's Hive tree, and the compacted prefix of day roll ups in the same `thing=` and date folders.
Each UTC day reads one tree. The archive decides first. An archived board file makes it a raw day, and
an archived file of any other name a compacted day. Otherwise any raw file in the listing makes it a
raw day. A raw day skips its compacted files (`RAW_COVERS_DAY`) and a compacted day skips its raw files
(`COMPACTED_COVERS_DAY`), so a catch up never adds the second tree to a day. A later device download
can still add raw files to a restored compacted day. A day with no raw file fetches its one compacted
file. Several compacted files for one day in the listing are fetched once only when their checksums
are known and equal, else they are a conflict. On a day whose compacted file is archived, another
compacted name is a conflict (`DAY_HAS_OTHER_FILE`) unless it holds the same bytes.
Keys outside both prefixes, Items, Collections, ignored names and other Things are skipped.

A fetched file must pass the same size, CRC-32 and `PAR1` checks as a device download before it is
archived, and `RowKey` still drops repeated rows of one Thing and time. `CloudCatchUp.markUploaded`
sets `uploadedAtEpochMs` on each file of `CatchUpPlan.uploaded`, under the coordinator's thing gate
like every index write. The marker is not part of the day
signature, so marking rebuilds no day. `CloudCatchUpHistoryTest` proves on the JVM and iOS that a
skipped file adds no record and leaves the tier buckets and their row counts unchanged.

A Thing with at least one marked file counts as shared. `ArchiveIndex.observeUploadedThings` answers
those Things, and Discover reads it to decide whether a public cell may say "Includes your sensor"
([devices-and-discovery.md](devices-and-discovery.md#your-own-sensors-on-the-map-226)). The own pins
read `LatestReadings` from the 15 minute tiers, never a public value, and nothing subtracts an own
value from a public aggregate.

## Metric registry

**A new sensor is a template, not code.** Every metric is a `MetricSpec` built from one board
template datastream and the app profile (`Metrics.of(template, profile)`). A datastream counts when
its role is `physicalMeasurement` or `modelResult`. The spec's id and column are the datastream's
column name, with no mapping of older ids. The spec takes its gate from `opensensor:valid_when`,
its warm-up from `opensensor:settle_s`, its rollup from `opensensor:aggregate`, its unit and its
`opensensor:plausible_range` from the template. A missing aggregate rolls up as a mean. An unknown
one becomes `point` (the last value), so counters stay point. The profile (`AppProfile.derive`)
gives each spec its label by language, its decimals (column `opensensor:decimals`, then the registry,
then 0 for an integer column and 2 otherwise), its display unit (`UcumDisplay`) and its scale. The
scale is the column `opensensor:scale`, then the registry scale of its `opensensor:property`, else
none, never a column name. The primary is the Collection `opensensor:primary`, then the template's,
then the first `physicalMeasurement` column with a scale, then the first `physicalMeasurement`
column. It comes first, and History opens on it (`Metrics.defaultOf` over the metrics of the
template the Thing's newest file resolves) until the user picks another metric. An
`auxiliaryInformation` column is a metric too when it is numeric and its unit shows a symbol
(`Metrics.charts`), so the board temperature and battery chart while codes, flags and counts do not.
Auxiliary metrics sort after the measurements, and Simple never offers them. The union keeps the
order of its templates, the bundled ones as `index.json` lists them and then each served one as it joins, and each picker lists the Thing's own template order
first (`Metrics.pickerOrder`), then the rest.

**One quantity may come from several sensors of a board.** The Waveshare V2 measures PM2.5 with three.
A metric is the same quantity of the same sensor only when both `opensensor:property` and
`opensensor:procedure` match (`MetricSpec.sameSource`), so a corrected view hides only the column it corrects
and no two sensors merge. Where sensors of a board share a property, `SensorNames` (`:core:model`) names the
sensor in the label of every column of those sensors, spelled as the template title spells it. The names come
from the template, so a board with one sensor per quantity shows none and no code names a board.
`pickerOrder` and `MetricCatalog.observe` show each metric of the union as the Thing's own template names it.
They also judge it by the property, unit and health scale of that template, on Today, History, Stations and Files.
A metric its template gives no scale, or stores in another unit than the tiers hold, shows without a health
colour or word. Where the boards of the union disagree, the union itself has no scale. The tiers keep the
clean mean of a metric when any board judges it (`MetricSpec.keepsClean`).

**Derived metrics come from sensor families.** A `SensorFamily` (`:core:model`) reads a template
and returns `DerivedMetric`s, each a derived `Datastream` with a label in each language, a `RowFormula` over its
`derived.from` columns and an optional stored column it is a view of. `Metrics.families` lists them.
Each app installs its sensor families at launch with one call, `AppFamilies.launch` in
`:family:registry`. That call runs `Metrics.install`, which rebuilds `MetricCatalog.shared` and fails when
two families declare one metric id (`SensorFamily.derivedUnits`), or claim one corrected view, one
judged column or one check key on a bundled board.

A served or linked template never fails, and what it shows never depends on the boards seen before it.
A derived id means one quantity in one unit, a mean of its one family. Each file is computed as that
family derives it on the file's own template (`MetricSpec.inTemplate`). A stored column with a declared
id gets no metric, and neither does a derived metric that differs from its declaration. Of two corrected
views of one column, the view of the first family in the list stays. Of two row
checks with one key or one judged column, the first in the list of families runs. `Metrics.leftOut` names
what a board does not get. It is logged once per template and shown on the device card at Developer. A
column whose check did not run has no flags and no quality line, so it never reads as checked.

**Family code that throws costs only its own values.** Each call into a family goes through `familyCall`. A
formula that throws gives that row no value. A `derive`, `rowChecks` or `capabilitiesOf` that throws gives the
board nothing of that family. A row check that throws, or that does not give one flag per row, counts as not
run. The day file then has no flag column and no check id for it and the tiers have no companion of it, as for a sensor without
rules, and every average keeps all rows. The day is signed and stored as usual, so it is not built again until
the family raises its `derivedVersion` or the id of the check. `FamilyFaults` logs each fault once per process,
with ids of the app's own code and the kind of error, never its message.

Nothing is installed by default. A read before the launch
fails in tests and debug builds (`LaunchCheck`), and in a release build every column stays neutral. Today the one family is `AirFamily`
in `:family:air`, which derives `pm25_epa` when the template stores `pm25_cf1_ug_m3` and
`relative_humidity_percent`. A family also names its row checks (`rowChecks`) and the capabilities it adds to a Thing (`capabilitiesOf`). A
template without PM columns builds its metrics and the catalog (`Metrics.catalogOf`) with no air
metric. The named air specs (`AirMetrics.PM25` and the rest in `:family:air`) resolve from the
catalog on every read, never while it is built.

`MetricCatalog.of(thing)` gives one Thing's metrics from its template. `MetricCatalog.shared.union`
holds every metric of the bundled templates and of each template a board served, the cache loaded or
an href fetched, since each joins through `ServedTemplates.add`. The union only grows, so a metric
never leaves while a file of its template is indexed. Where two boards describe one column, the first
in that order keeps its unit and aggregate, and the plausible ranges join. Tiers, daily files, Files, Stations and the History picker read
the union (`FileTemplates.metrics`, a flow where they observe), so a served board's columns aggregate
with no app change. A spec whose column a file lacks yields **no values, never zeros**.

**Each file is read by its own template (`FileTemplates`).** A file carries one footer key of ours,
`opensensor`, whose value is compact JSON (stac-opensensor `PROFILE.md` "Parquet footer", version
`0.2` with any patch, in the style of GeoParquet `geo`). `OpenSensorFooter` trusts it only at version 0.2 with
any patch, since a minor bump breaks readers while the profile is 0.x, and only when every member
`footer.json` requires is present and not null (`OpenSensorFooter.REQUIRED`, which `FooterSchemaTest`
checks against the schema). It reads only `version`, `template.sha256`, `template.href`, `dictionary.sha256`,
`acquisition.sample_interval_ms`, `file.rotation_interval_s`, `file.counter`, `firmware.boot_id`, `thing.id`,
`thing.mobility`, `thing.placement`, `file.purpose`, `clock` and `sensors` and ignores every other value. The standard GeoParquet 2.0 `geo` key may sit beside it
and is ignored. Another major or minor version keeps the file out of History
([above](#a-file-of-another-footer-version)). A missing key, JSON that is not an object, a missing
required member (so an old `station` footer), a digest that is not 64 lowercase hex, an interval that
is not an integer, a mobility other than `fixed` or `moving`, or a Thing id or purpose that is not a
non-empty string means the file has no footer. A sample interval that is not positive reads as none. No unprefixed footer key is read (stac-opensensor decision 25). A file with only the old
unprefixed keys has no footer, so it keeps its rows and has no
metrics. A file with no `opensensor` key is not checked against its Thing. A rebuilt partial file carries no `opensensor` key either
(stac-opensensor question 30), so it reads the same way. Such files are wiped after the matched reflash (decision 14). The repair checks a file's
`thing.id` against its archive Thing, and the daily builder checks each source the same way.
Every row carries `boot_id`, the first 64 bits of the boot id as a signed INT64. `rowBootId` takes all 32 hex digits from
`firmware.boot_id` when they start with those of the first row, else the 16 digits of the row. The schema name is not read at all.
The template (`FileTemplates.SERVED`) is the one whose exact bytes hash to `template.sha256`, a
template a board served and the app verified (`ServedTemplates`) first, then the bundled one (the build
precomputes that digest for every bundled file). A template digest whose dict disagrees with the footer's is
not used, and a digest no template has resolves to nothing, so the file keeps its rows without metrics
until its template is known. Every trusted footer names `template.sha256`, so only a day file whose
`app_day` carries a dict and no desc resolves by `dictionary.sha256`, the newest served one first, then
the bundled one. LIVE joins a device by the same rule
(`TemplateIndex.resolve`, #259). History resolves a file's template from its stored footer digests at each derive, and the
result is part of the day signature, so a file indexed before its board served a template it needs
gains its metrics at the next derive, with no index pass. An app update that bundles a new desc for
the same dict leaves files of the older firmware without metrics until a board serves their template
or `TemplateHrefs` fetches it from the footer href (#260, see Pass order), and their rows stay. The
bundled bytes are the firmware's own, so a real footer resolves by its `template.sha256`. The catalog
refuses to load when an `index.json` desc is not the build digest of its file. A positive footer
interval wins. Otherwise
the template's default interval is used, and without both the interval is 0 and expected rows are 0.
A tier bucket fed by files at different intervals keeps the shortest.

The daily file never writes the `opensensor` key. It leaves out GEOMETRY and GEOGRAPHY columns,
writes no `geo` key and keeps `h3_cell_id`. A derived day has no single honest value for
`thing`, `firmware`, `file` and `acquisition.time_semantics`, which `footer.json` requires, and an
indexer that finds the key would take the day file for a broken raw file. How a derived file is
marked waits on stac-opensensor question 29 and spec change 27. Until then the day file writes one
app-private key, `app_day` (`AppDay`). It is not part of the footer contract and will be revisited
with question 29 and spec 27. The key does not start with `opensensor`, so a match on that prefix
never finds a day file. Its value is flat JSON with its own `app_day_version` (1) and only what the
app reads back. `interval_ms` is the shortest positive interval of its sources, and `dict` and
`desc` are the dictionary and template digests, each only when every source names the same one
(`DailyParquetBuilder.appDay`). History reads a day file through `FileTemplates.ofDay`, so it gives
the same template and expected rows as its sources. A day of mixed dictionaries carries no digest,
and History reads its rows from the raw files. A day whose sources have no footer writes no
`app_day` and also reads from the raw files. The daily file's own bookkeeping keys (`day`,
`derived_by`, `source_count` and the rest) are app-local too. A day file writes no thing or
purpose key, since the thing is in its path.
`FileTemplates.bind` gives a file only the specs its template stores in the same unit and rollup,
with that template's gate and settle time. A file that no known template fits, bundled or served, keeps
its rows and has no metrics.

The chart axis (`ChartAxes.of`) snaps to the metric's scale when it has one. Otherwise it spans the
data, held inside the plausible range, and with no data it is the plausible range.

**Corrected PM2.5 (#92).** `pm25_epa` is a view of the same rows, not a stored column. A derived spec
(`MetricSpec.derived`) passes every row and its `auxColumn` through `MetricSpec.valueOf(raw, aux)`,
whose `formula` for `pm25_epa` calls `EpaPm25Correction.correct(cf1, rh)` from `:family:air`. The `Aggregator` (Android and iOS
tiers), `FileSummary` and both `HistorySeriesReader` paths (raw rows and daily files) correct each
row before any mean, min or max. A row without a valid RH yields no corrected value, so a thing
without humidity has no `pm25_epa` buckets and every screen falls back to `pm25_ug_m3`, labelled raw.
Both PM2.5 specs carry the `opensensor:property` of the stored column, which gives the WHO scale, and a `basis` (`CORRECTED` or `RAW`)
for the label. Daily files keep the raw `pm25_cf1_ug_m3` and RH columns, so they need no change.
A change to what a day holds bumps `DeriveSignature.VERSION` in `:core:history`, the one derive
version of both phones. The `derived_day` signature and the daily manifest start from it. A change to the day file that its readers must know about bumps `DailyParquetBuilder.BUILDER`
and `DERIVED_VERSION` together, and both platforms check `BUILDER`, so cached days rebuild once. An
optional key or column, such as the #91 checks, bumps neither.

### Sensor warm-up and settling

Firmware nulls PM while the sensor warms up, and the template's `valid_when` gate drops those rows.
Nothing more is discarded. A metric's `settleSeconds` comes from the template's `opensensor:settle_s`
(`Metrics.kt`), and `MetricAgg.settling` counts the valid rows inside that time per bucket. Settling
is not a gate. No screen shows a named index such as "AQI".

## Tiers (`Aggregator` → `metric_bucket`)

`Resolution`: `MIN15` 900 s · `HOUR` 3600 s · `DAY` 86 400 s. `expectedRows` is the span over the
footer's sample interval, and 0 when no interval is known. Identity `(thing, metricId, resolution,
startEpochS)`; per row: `rows`, `validRows` (passed the gate), `estimatedRows`, `mean`, `min`, `max`
and `sampleIntervalMs`. The value follows the metric's aggregate (`Rollup.kt`), so a sum adds, a
mode keeps the most common value and a point keeps the last. `coverage = validRows / expected`. Rows without UTC are off the timeline. Built per UTC
thing-day, replaced atomically per day. **Duplicate rows** across files are skipped on one
shared key, `RowKey` in `:core:history`, the `boot_id` and the `sequence` inside one Thing. Time is never
part of it. A row without a `boot_id` or a `sequence` has no key and is never dropped, so boots without an id
never count as one boot. The tiers, the day chart and the daily file all use it, so their row counts agree.
Means over a span are weighted by valid rows, never averages of averages.

### Stored row checks (#91)

A family names one `RowCheck` per sensor model of a template through `SensorFamily.rowChecks`.
A check is a pure `commonMain` function of one thing-day of rows that returns a flag bitmask per row and
never changes a value. The air family picks the rules by the sensor's `opensensor:procedure`, never by the
board. `AirQc` holds the Plantower rules (`QcRules`) and `SensirionQc` those of the SEN63C and SPS30. The
rules, their reasons and sources are in [air-quality-checks.md](air-quality-checks.md). A flag speaks only
for the stored columns of its own sensor (`RowCheck.judged`). A sensor whose model has no check keeps every
row, has no flag column and shows no quality line. A flag of 0 means the rules that had their inputs found
nothing. It never means that a value passed. `RowChecks.INSTALLED` collects the checks of the families, and
`:core` names no check itself.

`RowCheck.key` keeps the sensors apart. The Plantower check has the empty key, so its names are those below
without a suffix. The others add the model, for example `~qc_sen63c`, `qc_flags_sen63c`, `qc_checks_sen63c`
and `qc_columns_sen63c`. `RowCheck.notes` names the bits that only tell something. A row with nothing but
notes stays in every average, Simple included. `DayPass` captures the check columns while it times the rows (`RowCheckPass`), runs each check
once over its rows in timeline order and stores the flags beside the values. The tiers keep every
row as measured. A slot with a flagged row also gets companions in the same tier table, so
Room needs no schema change.

| Tier id | `validRows` | `mean`, `min`, `max` |
| --- | --- | --- |
| `~qc` or `~qc_<key>` (`RowChecks.flagsId`) | rows of the slot with a flag or a note | the OR of their flags |
| `<metric>~clean` (`RowChecks.cleanId`) | valid rows no flag took out | the mean of those rows, 0 when none is left |

Only a `MetricSpec.cleanable` metric, one with a health scale and a mean rollup, of a judged column
gets a clean companion, and only where a flag took one of its values. A slot with no flagged row has neither. `CheckedTiers` joins a metric's buckets with
its companions for History and Discover on both phones. The flag bits of `QcFlags` never change
meaning, and a new check takes the next free bit.

## Derived daily Parquet (`DailyParquetBuilder`)

`derived/v1/<thing>/day=YYYY-MM-DD.parquet` + `.manifest.json` on both platforms, in the OS cache
directory under the derived quota (`docs/data-model.md`, Quotas and memory pressure), written by the shared
`ParquetWriter`. One shared `DayPass` opens each source once to time its rows and feed the tiers, and
closes it before the next. The daily file is then written one hourly row group at a time. A source is
opened again and decoded when its first hour is written and dropped after its last, so the builder holds
the columns of about one hour of sources, not the whole day (#98). On a JVM, a day at a 1 s cadence (96 files of 900 rows) peaks at
about 8 MB instead of 20 MB without row checks and at about 9 MB with the installed air check.
Reading the same day for its tiers with the check peaks at about 12.5 MB, with or without a failed file
(`DailyParquetMemoryTest`, 2026-12-24, a host run and no phone result), and the bytes are the same as when every column was held
(`HistoryGoldenTest`). A check needs the rows of the whole day in timeline order, so `RowCheckPass` keeps its
columns packed in blocks of two byte whole numbers, floats or doubles, whichever holds every value exactly.
The checks read them in place through `RowValues`. The keys that find duplicate rows are cleared before the
first hour is written. A source that cannot be reopened, or whose row count changed, fails the
daily file and is listed in `failedSources`. A source that fails after some of its rows were counted makes
the pass read the other sources again without it, so the tiers never hold a part of a file, and a copy of its
rows in another file counts. The first read is let go before the second one starts, so a failed file does not
raise the peak. Row keys use a 64-bit hash with exact comparison
of the identity fields on collisions. Primitive timeline arrays preserve source order on ties. Every UTC row of the day from the verified files is time-ordered and de-duplicated, with
**one row group per UTC hour**. Columns: union of sources + `source_file_index` (INT32 into the manifest's `sources`). When two sources store one
column in different number types, the day takes the type that holds both (`DailyParquetBuilder.wider`), INT64 for
INT32 with INT64 and DOUBLE for INT32, FLOAT and DOUBLE. Any other mix fails the daily file. UTC instants are
written as `TIMESTAMP(MICROS, UTC)`, whatever the source stored, so a day that mixes older NANOS files and current MICROS files still has one
`event_time_utc_us` column in microseconds (`UtcColumns`). Device columns keep their `field_id`. An
older source without ids takes the id of the same name from a newer source. An id two sources
disagree on, or one that two names share, is dropped. A day whose rows a `RowCheck` read
also has, per check, a nullable INT32 `qc_flags` column, null for a row the check did not read and 0 for one
where it found nothing, the `qc_checks` key with the check id and the `qc_columns` key that lists the columns
the flags speak for. Each name ends in `_<key>` for a check with a key. The raw columns are written as read.
`source_file_index` and the flag columns have no id. **No thing
string column** (deviation from the evaluation). It stays flat numeric so our reader reads it back,
and the thing is in the path. Metadata: the `app_day` key above, `derived_by`
(`DailyParquetBuilder.BUILDER`), `derived_version` (`DERIVED_VERSION`), `source_count`, `coverage_rows`, `complete`
(every known file in and the day ended > 30 min ago) and `day`. An old measurement, from before the lean columns, gave 188 B/row vs 512 B/row for device files. Validated by
PyArrow 27 + DuckDB 2.0.1 (`TIMESTAMPTZ`, range pruning, `time_bucket`).

Both phones commit through the shared `DailyDerivedBuilder` in `:core:history`, over the platform
`AtomicFiles` and `DerivedFileSystem`. The writer provides row and column metadata directly. Temporary output is flushed,
and the old cache manifest is invalidated before replacement. A matching manifest and an
opened file descriptor are acquired under the same short lock as replacement. A missing or
stale manifest sends chart reads to immutable raw files (`DerivedDayReader`). Both phones rebuild
at startup and after a sync, without a History screen visit.

Footer reuse. `DayPass` opens each source twice per derive, once to time it and once for the
hours it fills, and again only when another source failed, so a footer cache would save one parse per source. The repeats are on the read side. `HistorySeriesReader` opens a day's derived file again for
every metric switch and every re-emission of the same Day window, so it keeps a `FooterCache` of 32
derived footers and page indexes (`DERIVED_FOOTERS`, a few tens of KB each), keyed by `SourceId` (path,
size and modification time). A rebuilt day is a new file with a new identity. Raw files still go
through the blocking `ParquetFile` and parse their footer on each open (index, today's raw rows, file
summaries, whose results Android already caches by name and CRC-32).

Damaged raw files. A verified copy can still hold a damaged page, since the SD card can corrupt it
before the firmware computes its CRC. `HistorySeriesReader` reads each raw file on its own. Rows and
row keys are staged and committed only after the file decoded and closed, as the derived path does.
A file that fails to open, decode or close is skipped, and `HistorySeries.unreadableSources` counts
it, so the other files of the window still chart. Cancellation still propagates. The Archive card
shows the count as "could not read" when it is above zero.

Read window. `HistorySeriesReader.readWindow` clamps every requested window to the thing's archive
span plus one day on each side, and to the seconds whose nanoseconds still fit a Long. A window far
past the archive costs no lookups and never multiplies into a wrapped nanosecond. The Settings date
picker of the old format cleanup offers the same span plus one day (`StorageControls.archiveDays`).

### When a day is rebuilt

`derived_day.sourceSignature` = `DeriveSignature.of`, SHA-256 over `derive-v<VERSION>` + the day's sorted
`DeriveSignature.sourceLine`s, `name:crc32` and `t<template>`,
the full desc (or `dict:<dict>` for a bundled one without) that `FileTemplates.digestOf` resolves now,
`-` for none, then `q<check id>` when a row check reads the file, with several ids joined by `+`. A rule
change bumps `QcRules.VERSION` or `SensirionQc.VERSION`, so the check id changes and only the days with that
sensor rebuild, with no `DeriveSignature.VERSION` change. A sensor family signs its days the same way, with
`d<metric id>@<version>` from `SensorFamily.derivedVersion`, so a new family or a raised version rebuilds only
the days of the boards it fits. A stored column that a declared id takes the metric from adds `-<id>`.

**A day has limits** (`DayLimits`), since small files can stand for many rows or much text and any number can lie in one
day. A day may have 500,000 rows and 2,000 columns, and one hour of it 32 MiB while it is built. That counts the decoded
files, every column of the day for every row of the hour, its text again and the page of the largest column, and it is
checked before the hour is allocated. The smallest and largest texts kept for the footer may take 8 MiB. The largest days still built took 40 MB of heap in all on a JVM, a day of one row a second 9 MB
(`DailyParquetMemoryTest`, 2026-12-27). No phone or browser was measured.
The busiest of 75 real days measured on 2026-12-27 has 8,640 rows, the most columns are 81, and a board that samples once a
second, the shortest interval the firmware takes, writes 86,400 rows. The rows are counted from the index before a file is
opened. A day over a limit is recorded under its signature with `:too-large` behind it. It has no daily file, and no tiers
when it has too many rows, the other days go on, and it is tried again only when its files or their templates change. A day
built before the limit of rows is refused by the next pass, from the counts in the index and with no file opened, so the limit needs no
new `DeriveSignature.VERSION`. The other limits only stop a build, so a day file from before them stays until it is evicted. The names
of its files that could not be read stand before the mark. Only these are read again, and the day is built again once one reads.
Whether the rest of a day is over a limit takes one more read, which a day skips when its rows and columns show that it is far below.
History counts such days in the "On this phone" card, the chart of the day and the track leave out the rows of a UTC day with too
many, and the files stay in Files. A file over midnight still gives the track its rows of the other day. The phones have no way to delete one file. A real board stays far below the limits and the
phones cannot import, so any import on the phones first needs a way to delete the files it added.

**A file longer than 31 days** counts only for the day of its first and of its last row (`ThingDays.daysOf`). One wrong time
would stand for each day of centuries otherwise. A board writes no such file, since it starts a new one when its 15 minute
window or its clock epoch changes (`fits_batch` of the firmware logger), and the import refuses one. The log names the span once for
each such file, since rows between its two ends are not in History.

A rule change can make a year of days stale at once. `deriveStale()` rebuilds at most
`HistoryDeriver.BATCH_DAYS` days, 7, per History pass, oldest first. After each batch it applies the quota of
the day files and lets a waiting pass run, a sync for example. So the files pass the quota by a week of days
at most. A stopped rebuild keeps its finished days and goes on with the rest at the next start. The rebuild
still starts at app start and does not wait for a charger. Its time on a phone is not measured.

`deriveStale()` rebuilds exactly the days
whose set changed (late file, re-synced mismatch, deleted file, a template that starts or
stops resolving) and drops days with no sources. `HistoryStartup` derives a thing again when
`TemplateRederive` finds a template change that touched one of its files, and the derived day reader (`DerivedDayReader`) uses the deriver's
templates, so a reader never takes a day file built under another template. A day with no
source is kept while a row of that thing awaits its index and may place itself there
(`ThingDays.held`). A waiting row that kept a span holds the days of that span, one without a span
holds every day of its thing. A row with an index error holds nothing, except one of another format
(`ArchiveRecord.isOtherFormat`) or without its file (`isFileMissing`), which holds the days of its span. `HistoryDeriver`
uses this rule, so a derive pass that runs before the back-fill never deletes a day the back-fill is
about to fill again. `ThingDays.kept` is the one rule for what History shows on those days, so both
phones agree. A day that lost every source while a record holds it keeps what was derived for it,
in Room, until the record indexes again. Healthy log
line after a sync: `HistoryDeriver: derived 0 of N thing-days (nothing changed)` (debug level).

A recording that is missing on the phone is not a removed one. After a phone transfer that brought the
database without the files, the averages can be the last copy. So `HistoryDeriver.keepDaysOf` marks the days
of each row the janitor drops, in `derived_day.sourceSignature`, with the names they wait for. A pass that is
about to build a day whose recording is missing marks it too, also when the index pass was the first to find it
missing (`ArchiveRecord.FILE_MISSING`), as after an update whose start sweep failed. The derive pass and the daily export leave a
waiting day as it is, also when another recording of that day arrives or goes. Once every named recording is back
and indexed, the day is built again from all its files.

The start sweep also makes the next sync of that sensor take a whole listing, so the wait ends with that sync. It
fetches the file again, or the listing leaves the file out. Then `HistoryDeriver.releaseUnlisted` takes the name off the day.
A day that waits for nothing more is built from the files that are there once one of them was synced after
`builtAtEpochMs`, and until then it keeps its averages. Only a complete whole listing counts. An aborted listing
throws first, and an incremental one or a run for one file says nothing about other names. A file the sensor still names
but that cannot be downloaded keeps the day waiting. A missing recording without a time holds no day. A changed
signature alone never builds a kept day.

Known limit. When two recordings of a day are missing and only one comes back while the sensor lost the other,
the one that came back counts as new, so the day is built without the other and its average can get worse.

A removal in Settings marks nothing, so its days are rebuilt or dropped at once. It also drops a waiting day
that has no recording left (`HistoryDeriver.deriveAfterRemoval`). When the phone stops
on a full disk before that removal is recorded, the file counts as missing.

## Time since boot and settling

The footer `clock` gives the time since boot of a row (`FileClock`, see [time-reconciliation.md](time-reconciliation.md)).
A valid row is settled when that time is at least the `settle_s` of its column. That is 180 s for the
particle columns of a Plantower sensor, 30 s for those of a SEN63C or SPS30 and 24 s for the CO₂ of a SEN63C. The
Waveshare V2 carries all three sensors, so its columns settle at different times. A file without a clock counts no row as settling. One column name has a different
sensor, settle time and decimals per board, so every reader takes them from the template of the file.

The app dates no row on its own. `estimatedRows` stays 0, and `clearEstimates` empties the estimated spans an older
app left in the index.

## Friendly layer (`AirMood`, `NowReading`)

Six moods, one per step of the WHO 2021 Air Quality Guidelines PM2.5 scale (`:family:air`,
`WhoGuidelines.PM25`, 24-hour means). Edges **15 · 25 · 37.5 · 50 · 75 µg/m³**, inclusive from below
as WHO states them ("at or below 15 meets the guideline"): `FRESH` "Fresh air" (guideline) · `FAIR`
(IT-4) · `HAZY` "Getting hazy" (IT-3) · `POOR` (IT-2) · `SMOKY` (IT-1) · `THICK` "Thick smoke" (above
IT-1). The edges are never repeated in `:core` or the app. Each has a
title, one line of advice and a comparison, colour is never the only carrier. `NowReading.of(reading)`
puts the sensor state first. A `SensorState` reads the status column the PM2.5 gate names
(`valid_when` `equals`) through its `classification:classes`, and a state the gate rejects shows its
class words, never a number. The Now card shows the EPA NowCast
of the last 12 hours (`PmNowCast`, #93) when the archive has it, else the live 10 second sample. While the sensor
the Thing opens on is absent, another one stands in with its live sample (`airNow`). "Today so far" is the **local** day folded from the hourly tier with its coverage.
**No "AQI" anywhere** (a named index needs validated averaging rules). Live and archived mood
indicators use the shared static `AirQualityPeacock` portraits from `:ui:designsystem`, derived
from the original reference character. Fresh air is Happy, Fair is Calm, Getting hazy is
Concerned, Poor and Smoky are Masked, and Thick smoke uses a Feather shield over the beak.
Missing measurements use Confused alongside the translated explanation. In-app portraits are
at least 48 dp, decorative beside the translated mood or state label, and bundled for offline
rendering. The original full character stays the welcome artwork. These cues replace generic
faces and emoji without changing measurement validity, labels, advice, WHO colours or scales.

PM10 is banded on its own WHO scale (`WhoGuidelines.PM10`, 45 · 50 · 75 · 100 · 150 µg/m³) through
`MetricSpec.healthScale`; `moodOf`/`stepOf` read the scale, so a PM10 value maps to the same six moods
and colours. Colours are `WhoStep.color` (light to dark, colour-blind checked), mapped once in
`:ui:designsystem` `ColorContrast.kt`.

`AirMood` is the air-quality family's scale, not the app's model of "good". Other families
show neutral metric cards unless their dictionary names a published scale. See
[devices-and-discovery.md](devices-and-discovery.md).

## Charts (`Columns`, Compose `Canvas`, no chart library)

| Range | Source | Slot | Points |
| --- | --- | --- | --- |
| Day | current derived UTC-day files through a pruned scan, raw files on a cache miss, binned to minutes above `RAW_POINT_CAP` 3 000 | 1 elapsed h → **23/24/25 columns** + matching ring on daylight saving transitions | re-read keyed on `(name, crc32, timeline start)` list, not every Room write |
| Week | `MIN15` tier | 1 h | |
| Month | `HOUR` tier | 1 day | + calendar heatmap |
| Year | `HOUR` tier | 7 local days | + local-day calendar heatmap |

`HistoryWindow` defines the same half-open local-calendar bounds for labels, paging, repository
queries and coverage. Its zone is a kotlinx-datetime `TimeZone` (Android converts its `ZoneId` with
`toKotlinTimeZone()`), and `Columns.rebinLocalDays` / `rebinLocalWeeks` take the same type. The JVM
tests check both against `java.time`. The ranges are rolling 1/7/30/365 local days; a day can last 23 or 25
hours. `Today so far` uses the same local-day bounds. Hourly UTC tier buckets wholly inside the
window remain cheap; at a fractional-offset midnight, `HistoryRepository` reads just the two
partial boundary intervals from verified rows so the adjacent UTC bucket cannot pollute the mean.
The Month/Year calendar and columns split tier points at variable local-day/week boundaries;
the repeated hour at the end of summer time stays two columns. Both show the same clock time, since no label
shows a UTC offset.

`rebin` folds a series into fixed slots and `rebinHours/rebinLocalDays/rebinLocalWeeks` fold into
the selected calendar window, with means weighted by covered seconds. The y axis starts at zero;
its raw top is the 95th percentile of column means × 1.2 with a floor (`axisFloor`, 37.5 for PM2.5,
75 for PM10). For a metric with a scale `ChartAxes.of` snaps that top up to the next scale edge
(gridlines divide it, so 37.5 reads 0 · 7.5 · 15 …), which keeps the dashed, labelled WHO 24-hour
guideline line (PM2.5 15, PM10 45) in view and lets two days compare on one scale; above IT-1 the
top is a round number. Columns above are capped and labelled (one label per run). Following Mazama
Science's qualitative display advice and the South Coast AQMD accessible scale: bars coloured by
their own step on a neutral background (no shaded bands), neutral ink for metrics without a
scale, opacity = coverage, whisker = peak. A caption states the
averaging (hourly, daily or weekly means against a 24-hour guideline), and the touch readout names
the mood and WHO step in words, the step by its registry scale label (`MetricSpec.stepName`).

**Any other published scale.** History takes the step names, colours (`color_hint`), number of steps,
source and averaging period from `HealthScale`. Three facts in `:family:air` (`WhoCitation.kt`) decide the
rest, and six steps alone decide nothing. `hasMoods`, the WHO source with the edges of a bundled PM scale, gives moods and the
peacock. `hasWhoLine` adds that its guideline is the WHO one, and only then the dashed line carries the WHO 24 hour words. `citesWho`, the WHO source alone, tells Simple to leave the step names
out, so a WHO scale for another gas keeps its colours and fill in History and never names WHO there. Discover follows the same three facts in its list and legend.
Any other scale names its step at every level. The dashed line is the `guideline` the scale declares,
labelled "Guideline value, 8 hours" with its period. A scale without one has the line at its first edge, labelled
"Dry, upper limit, 8 hours" from its first step. The source shows in the archive info sheet from Detailed.
A step without a colour hint stays neutral. The info sheet
speaks of PM colours and the PM2.5 correction only when the listed metrics include them.

**Decimals.** One rule in `UnitFormatter` (`:core:units`), never a literal in a screen. One sample shows
the column's own decimals (`format`). An average of an hour, a day or a file shows the column's decimals
and at least one, and none from 100 up when the column declares 0 or 1 (`formatAverage`). So PM2.5 reads
22.0, CO₂ 612 and soil moisture 0.04. The step is judged on the unrounded value. Where rounding would
print a number on the other side of a scale bound, up to two more decimals show, so 15.04 never reads
15.0 beside a step above 15. A value closer still says its side of the bound, "> 15", and a
screen reader hears "above 15" (`spokenValues`). A stored `Float`
becomes the decimal number it stands for once (`Float.decimal`), before both judging and formatting, so a
mean of 0.1 stays in the step whose bound is 0.1. A peak, minimum or maximum is one sample, yet it takes the
average rule beside an average, so one card shows one precision. Discover shows the mean, lowest and highest of an area, and the
newest reading of an own sensor, by the same rule (`formatMean`). An axis label shows the decimals of the axis step. A converted unit keeps
the column's precision through the factor, 1.23 m is 4.04 ft and 21.5 °C is 70.7 °F, and hPa and Pa stop at
two decimals of inHg.

Time labels
in the phone's zone, buckets UTC-aligned. **Files › Chart by file** (`FileSummary`) is the same column style in file
order, the diagnostic a time axis cannot give.

## Shared screen (`:feature:history`, #18)

Android and iOS draw one History from `commonMain`. The module holds the screen, the
band column chart, the day ring, the calendar heatmap, the archive and Developer cards and its
strings (Compose resources with Arabic). Chart text is drawn with the Compose text measurer, in
a left to right direction, and values go through `UnitFormatter.formatAverage` from `:core:units`. Date labels
use one `expect` seam (`formatEpoch`, `DateTimeFormatter` on Android, `NSDateFormatter` on iOS, `Intl` in a browser).

`HistoryController` is a plain class (the SettingsController pattern) over four ports. The
`HistorySeriesReader`, the `HistoryTiers` and the `ArchiveIndex` from `:core:history` and
`:core:archive`, plus two flows, the thing History opens on and the thing generations its
chips offer. It owns thing, metric, range and paging, follows "now" across local midnight until
the user pages back, and opens on the last local day with readings.

Stored checks (#91). `HistorySeries` and each `HistoryPoint` carry `flaggedRows`, `flags` and
`cleanMean` for a cleanable metric, from the tier companions on Week, Month and Year and from the
flag column of the metric's own sensor in a derived day file on Day, for the columns its `qc_columns` key names. A Day read from raw files, today for example,
carries no flags. Detailed and Developer chart every row as measured and show one flag line with an
info icon that lists the reasons (`QcFlagLine` in `:ui:designsystem`). A note, the humidity one, has a line
of its own that tells what the maker recommends. No line ever says that a reading passed. Simple charts
`HistorySeries.withoutFlagged()`, so a flagged row never sets a WHO step, and shows no flag.

| | Android | iOS |
| --- | --- | --- |
| Host | `HistoryViewModel` (Hilt, assisted by address) | `HistoryHolder` ViewModel in `AppRoot` |
| Index | Room `archived_file` (`RoomArchiveIndex`) | Room `archived_file` (`RoomArchiveIndex` through `IosArchiveDatabase`), one instance shared with the sync runner (`IosArchive`) |
| Tiers | Room `metric_bucket` (`RoomHistoryTiers`) | Room `metric_bucket` (`RoomHistoryTiers` through `IosArchiveDatabase`) |
| Current thing | the known device's thing | the archived thing with the latest reading |
| Chips | the device's authenticated thing epochs | every archived thing, oldest latest reading first |
| Index repair | `HistoryStartup.start` from `OpenSensorApplication`. The engine indexes each file in the same upsert, so a record waits only after a migration reopens it | `HistoryStartup.start` from `IosArchive.startIndexRepair`. The engine adds records without index columns, so a back-fill follows each new file. On both phones changes during a pass are conflated, and passes repeat until no record is waiting |
| Header | the shared `HistoryTopBar`, a `ThingTopBar` with a back arrow to the Station page and the link chip from Detailed | the same `HistoryTopBar` and chip, opened from the History button on My devices or the Station page More card |

Repair writes only its own columns. It merges the index columns onto the latest
record with `ArchiveIndex.update`, so a fingerprint the engine fills during a pass survives.
On both phones that read and write is one Room transaction (`ArchivedFileDao.update`). The engine's own
fingerprint fill still writes back a whole record. When that snapshot lacks the index columns,
the record waits again and the next pass repairs it.

`commonTest` covers the presentation helpers, the y axis ticks (metric and imperial) and the
controller over a fake archive. It runs as the Android host test and on the iOS simulator.

## Uses → affects

| Edit… | Affects… |
| --- | --- |
| A bundled template or app profile, or `Metrics` | `metric_bucket.metricId` strings, picker chips and the default metric, `DailyDerivedBuilder` columns, the Today cards if PM2.5. Bump `DeriveSignature.VERSION` |
| `WhoGuidelines` edges (`:family:air`) | `AirMood`, `MetricSpec.healthScale`, chart axis snap and colours, Home/Today moods, calendar colours, Discover |
| `Aggregator` semantics | `DeriveSignature.VERSION`, `AggregationTest`, `HistoryDeriverTest` |
| `Columns.slotSeconds` / `axisMax` | every chart; `ColumnsTest` |
| `HistoryRepository.observe` | History and Today (local-day fold), `HistoryRepositoryTest` |
| `:feature:history` (`HistoryController`, charts, strings) | History on both apps, the Files chart by file on Android, `feature/history/src/commonTest` |
| `ParquetWriter` (in parquet.md) | daily file layout → re-run `tools/validate_parquet_samples.py` |
| `DataFileName`, `FileIdentity`, `FileChecksum` or `CatchUpPlanner` | File Item `file:checksum`, Collection parsing, `CatchUpPlannerTest`, `CloudCatchUpHistoryTest` |

## Incremental history and flow inputs

Android plans observe only name, size and CRC for the connected thing. History index updates
and another thing cannot rebuild a plan. Byte progress updates only the sampled overlay,
and the Files progress card collects its own flow. Charts collect thing rows while visible.
Scan summaries and index repair use aggregate queries instead of materializing every receipt.

The deriver groups one archive listing into UTC thing-days and moves decoding to
`Dispatchers.Default.limitedParallelism(2)`. Daily cache write failures keep valid tiers and
leave the day eligible for retry. Sources are chosen by real first UTC and name consistently
in tiers, daily output and raw chart fallback, including fractional chart windows, so duplicate
identities with conflicting payloads resolve the same way everywhere.

Both phones keep the tiers in Room (`metric_bucket`) and read them through `RoomHistoryTiers`. A
failed daily file keeps its tiers under the `:no-daily-file` signature, so the next pass retries it. A day with
a source that could not be read is kept the same way. Its rows are missing from the tiers, so its coverage is
lower, until a later pass reads the file.

The host benchmark and its fixed synthetic corpus are documented in
[`tools/history-benchmark`](../tools/history-benchmark/README.md). Its timing and allocation
results are host evidence. Real phone traces and cold-open latency require separate runs.
