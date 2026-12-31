# Parquet, the app's own reader and writer

**Scope:** `:core:parquet`: what the reader accepts and refuses, the writer, GeoParquet 2.0, codecs, storage seams, fixtures and the oracles that prove them.
**Code:** `core/parquet/src/commonMain/…/data/history/parquet/` (JVM, iOS and browser): `ParquetFile.kt` (`ParquetFile`), `ParquetReader.kt` (`ParquetReader`, `ScanRequest`, `FooterCache`), `ColumnDecoder.kt` (the one-pass chunk decoder), `ValueDecoders.kt` (DELTA_BINARY_PACKED and BYTE_STREAM_SPLIT), `PrimitiveColumn.kt` (`PrimitiveColumn`, `ColumnBatch`), `PageIndex.kt`, `RangeSource.kt` (`RangeSource`, `ByteView`, `SourceId`, `RangePolicy`, `MemoryRangeSource`), `RangePlanner.kt` (`RangePlanner`, `CoalescingRangeSource`), `ByteReader.kt`, `Bytes.kt`, `ParquetFooterParser.kt`, `ParquetMetadata.kt`, `ColumnValues.kt`, `ParquetWriter.kt` (`ParquetSink`), `ThriftCompact.kt` / `ThriftCompactWriter.kt`, `Lz4Block.kt`, `ParquetCodecs.kt` (SPI, Snappy, `expect` gzip), `Zstd.kt`, `PortableGzip.kt`, `Geometry.kt` (WKB), `GeoParquetMetadata.kt`, `LocalFile.kt`. `src/jvmMain`: `LocalFileReader` (positional `FileChannel` reads), `LocalRangeSource` (the same reads), gzip via `java.util.zip`, `ParquetWriter(OutputStream, …)`. `src/iosMain`: `LocalFileReader` (POSIX `pread`), `LocalRangeSource` (the same reads), gzip via the system zlib. `src/wasmJsMain`: `LocalFile`, `LocalFileReader` and `LocalRangeSource` over `MemoryFiles` of `:core:storage`, gzip via `PortableGzip`.
**Fixtures:** `core/parquet/src/test/resources/parquet/{device,v3,expected.json}` and `…/geoparquet/{pyarrow,duckdb,expected.json}`, `…/parquet/discover/` (page index), `…/parquet/encodings/` (DELTA and BYTE_STREAM_SPLIT) (published as `:core:parquet` test fixtures, see [Fixtures and oracles](#fixtures-and-oracles)).
**Tools:** `tools/make_parquet_fixtures.py`, `tools/make_geoparquet_fixtures.py`, `tools/make_encoding_fixtures.py`, `tools/validate_parquet_samples.py`, run as `cd ../opensensor-space-firmware && pixi run python ../opensensor-space-mobile/tools/<script>`.
**Related:** [history-pipeline.md](history-pipeline.md) (who reads/writes), [sync-engine.md](sync-engine.md) (PAR1/CRC verification is in `:core:protocol`, not here).

## Why an own reader

Kotlin DataFrame cannot read Parquet on Android (`dataframe-arrow` needs Arrow's native Dataset
JNI, no Android build) and boxes values; DuckDB for Android is an experimental self-build (Swift is
official). Settled, do not re-research (evaluation §1). No Parquet library exists for Kotlin/Native
either, so the same reader serves iOS. Only the requested column chunks are read, one positional range read per chunk. Pages decode in one pass straight into
their final slot of an `IntArray`/`LongArray`/`FloatArray`/`DoubleArray`/binary column with a validity
mask (`PrimitiveColumn`, or `ColumnValues` through `ParquetFile`), no per-row objects and no
intermediate per-page arrays. Thrift field and list headers are packed value classes, so parsing a
footer or page header allocates no header objects. Every column of the device/v3 fixtures decodes
to the same values as PyArrow, on the JVM and on the iOS simulator. `RealArchiveTest` reads every real
archive file when the firmware repo is a sibling.

## Portability and storage

The module is Kotlin Multiplatform (`opensensor.kmp.library`). Common code never imports `java.*`.
Bytes reach the decoder through two narrow seams, a blocking `ByteReader` and a suspending `RangeSource`.

| Type | What it is | Implementations |
| --- | --- | --- |
| `ByteReader` | `size`, `read(offset, length)` and `view(offset, length)`, absolute and thread-safe, for `ParquetFile`. `AutoCloseable`, a read after `close()` throws. The local readers never map. Each holds one descriptor and closes it when `close()` returns, so nothing waits for a collector | `ByteArrayReader`, `LocalFileReader` (JVM `FileChannel.read(dst, position)`, iOS `pread` on a reference counted descriptor, browser the bytes in memory) |
| `RangeSource` | suspending `id()`, `readTail(n)`, `readRanges(ranges)` returning one `ByteView` per range, and `close()`, for `ParquetReader` | `MemoryRangeSource`, `LocalRangeSource` (JVM `FileChannel`, iOS `pread`, browser memory), `CoalescingRangeSource` (wraps another), `HttpRangeSource` in `:core:net` |
| `ByteView` | a read-only window over a `ByteArray`. The decoder slices views and never copies them | made by every source |
| `SourceId` | uri, size and version (ETag over HTTP, size and modification time for a file), one immutable version of a file | the `FooterCache` key |
| `LocalFile` | `expect class`, `java.io.File` on the JVM (a typealias), a path on iOS, a path in `MemoryFiles` in the browser | `ParquetFile.open(LocalFile)` opens it with `LocalFileReader` |
| `ParquetSink` | where `ParquetWriter` writes, `write(bytes)` and `flush()` | `OutputStreamSink` on the JVM, any sink on iOS and in the browser |

- `ParquetFile.open(file)`, `ParquetFile.open(reader, source)` and `ParquetFile.wrap(bytes)` read the
  footer at once and each column chunk on demand, as `[first page, first page + total_compressed_size)`.
  A writer whose chunk size undercounts gets one wider read up to the footer.
- `ParquetReader.open(source, footerCache, policy)` makes one tail read of `RangePolicy.tailPrefetchBytes`
  (64 KiB `LOCAL`, 128 KiB `CELLULAR`, 256 KiB `WIFI`), which holds the footer and the page index, and
  one more read only when the footer is longer. A file under `wholeFileBelowBytes` is read whole the
  first time a scan needs bytes outside the tail. The `FooterCache` (LRU, 256 entries by default, keyed
  by `SourceId`) keeps parsed footers and page indexes, so reopening a file parses nothing. The Discover
  feed and the History Day view's derived day files (32 entries, [history pipeline](history-pipeline.md))
  use one.
- `scan(ScanRequest(columns, rowGroups, filterColumn, filterRanges))` prunes row groups by footer
  statistics, then pages by the `ColumnIndex` min and max of the INT32 or INT64 filter column, mapped
  to byte ranges through each column's `OffsetIndex`. Only the surviving pages are fetched and decoded,
  then rows are filtered exactly. `readColumns(columns)` reads everything. The `ColumnBatch` reports
  `rowGroupsRead`/`rowGroupsTotal` and `pagesRead`/`pagesTotal`. When a source throws
  `SourceChangedException` (the object was replaced between reads) the reader drops the cached footer,
  reopens and runs the scan again, once.
- `RangePlanner` sorts the wanted ranges and merges those within `coalesceGapBytes`, up to
  `maxRequestBytes`. `CoalescingRangeSource` runs the merged requests at most `parallelism` at a time and
  hands back views into the fetched buffers. Presets are `RangePolicy.LOCAL`, `CELLULAR` and `WIFI`.
- `:core:net` gives `HttpRangeSource`, a `RangeSource` over one URL through an `HttpRangeEngine` (OkHttp,
  `okhttp` in `gradle/libs.versions.toml`, on Android and the JVM, `NSURLSession` on iOS, `fetch` in the browser). The tail is a suffix range, later ranges carry
  `If-Range` with a strong ETag, and a 200 for a changed object raises `SourceChangedException`. It
  sends `Accept-Encoding: identity`, skips the local HTTP cache and logs nothing.
  `OpenAqAggregatesFeed` builds one per feed file.
- `CachedRangeSource` (`:core:net`, #94) serves a `RangeSource` through aligned 64 KiB blocks kept in a
  `BlockCache` on disk. A cached block is read with no request. Missing blocks are fetched in runs of
  consecutive blocks, one range per run. The key is the URL and a generation, the manifest's `as_of`
  and `generation` in the feed. A small meta file keeps the size and ETag, so a second open makes no
  request at all. Within one key nothing is revalidated, so a writer that replaces a file must change
  the generation. When upstream reports another object, every block of the key is dropped and the
  read throws `SourceChangedException`, so the reader starts again on the new object. An object
  without a strong ETag bypasses the cache. `BlockCache` evicts the least recently used file before
  each write so it stays under its quota, and writes nothing while the quota is 0 or unknown. It adds
  no request and no endpoint of its own.
- `ParquetFileMetadata.longStatistics(column)` returns the footer min, max and null count of an INT32
  or INT64 column per row group without reading a page. `ParquetReader.scan` uses it before page pruning
  and keeps the row groups whose `[min, max]` meets any inclusive `LongRange` (the H3 descendant ranges
  of the Discover feed). A chunk without statistics is kept, an all-null one dropped.
- `ColumnValues.longValues()` and `doubleValues()` hand out primitive arrays without boxing, the stored
  array when the type already matches.
- GZIP is an `expect` function, `java.util.zip` on the JVM, `inflateInit2` from `platform.zlib` on
  iOS and the Kotlin `PortableGzip` in the browser, whose own decompression is only asynchronous (all read
  concatenated members). LZ4_RAW, SNAPPY and ZSTD have Kotlin decoders in `commonMain`, so every platform
  reads the same codecs with no native library.
- kotlinx-io is not used. Its API is still alpha and has no random access, so the module keeps its own
  `ByteReader` and the platform file APIs at the edges.

## What is accepted

```mermaid
flowchart LR
  F[PAR1 … footer … PAR1] --> T[Thrift compact footer<br/>any number of row groups]
  T --> P{page}
  P --> V1[Data Page V1]
  P --> V2[Data Page V2]
  P --> DP[Dictionary page + RLE_DICTIONARY]
  P --> DE[DELTA_BINARY_PACKED on INT32 · INT64]
  P --> BS[BYTE_STREAM_SPLIT on INT32 · INT64 · FLOAT · DOUBLE]
  V1 & V2 & DP & DE & BS --> E[PLAIN · RLE def levels max 1]
  E --> C[codec: UNCOMPRESSED · LZ4_RAW · SNAPPY · GZIP · ZSTD]
  C --> TY[INT32 · INT64 · FLOAT · DOUBLE · BYTE_ARRAY]
  TY --> L[logical: TIMESTAMP · GEOMETRY · GEOGRAPHY]
```

Refused with a typed `ParquetFormatException` naming the feature: repetition levels / nested
schemas, DELTA_LENGTH_BYTE_ARRAY / DELTA_BYTE_ARRAY and other encodings, BROTLI / LZO, BOOLEAN / INT96 / FIXED_LEN_BYTE_ARRAY.
Footer statistics are read (`min_value`/`max_value`, exact flags, `null_count`), including the v6
firmware's per-row-group statistics (the index takes spans from them without decoding).

DELTA_BINARY_PACKED is read lazily, one miniblock at a time, and every delta is summed in 64 bits.
PyArrow wraps INT32 deltas at 32 bits, DuckDB takes them in 64 bits and packs 33 bit miniblocks when
a value jumps across the INT32 range. The reader accepts both and returns the same INT32 values.
PyArrow refuses the DuckDB form, so a writer for PyArrow readers should wrap at 32 bits. Bit widths
of miniblocks past the last value are not checked, as the spec allows. BYTE_STREAM_SPLIT works for 4
and 8 byte values. A malformed header, a width over 64 or a truncated miniblock is a
`ParquetFormatException`.

### Corrupt files

A corrupt or hostile file raises `ParquetFormatException` and nothing else. The footer, page index
and page header parsers check every field before it is used.

- Each known Thrift field id must carry its `parquet.thrift` wire type (`ThriftCompactReader.expect`,
  `readI32(header)` and the other typed reads). A list must hold the element type of its field, an
  empty list may carry any.
- A list or MAP size is never negative and never larger than the bytes left in the footer or page
  index, so a size field cannot make the reader allocate or loop past the buffer.
- Row counts, value counts, page sizes, offsets, `num_children` and `type_length` are never negative.
  A `ColumnIndex` null count is never negative, and its `null_pages` is a bool list. The V2 data page
  counts `num_nulls`, `definition_levels_byte_length` and `repetition_levels_byte_length` are never
  negative.
- A bounds check that refuses a read throws `ParquetBoundsException`, an `IndexOutOfBoundsException`
  the readers wrap in `ParquetFormatException`. Any other index, arithmetic or allocation error is a
  missing guard.
- What a file decodes to has limits of its own (`ParquetLimits`), 16 Mi rows and 64 MiB of BYTE_ARRAY values for one column
  and 64 MiB for one page. A dictionary value is copied for each row that uses it, so the declared sizes
  say nothing about the values. `ParquetFile.wrap` also takes a `DecodeBudget`, which every read of that file
  draws on before it allocates or decompresses. A budget never grows, a negative size ends it. The import of chosen files uses one ([sync-engine](sync-engine.md#files-a-person-chooses)).
- The row counts of the row groups must add up to `FileMetaData.num_rows`, summed with `checkedAdd`.
- The sizes a footer states only hint at the first buffer of a BYTE_ARRAY column. Each is capped at 16 MiB before they are
  added, so their sum cannot overflow (`ColumnChunks.sink`).
- Byte arithmetic goes through `checkedAdd` and `checkedToInt` (`Bytes.kt`). A column chunk whose
  `total_compressed_size` would run past the column data, or wrap, ends at the data end instead
  (`chunkEnd`). A page index pointer whose end would wrap is ignored.

`FooterHardeningTest` builds one footer, index or page per guard that is valid except for one field.
`ParquetMutationFuzzTest` flips bytes, bits and runs of every fixture family with a fixed seed, about
12k cases on the JVM in a few seconds, and reads each mutant through `ParquetFile` and a
`ParquetReader` scan. It fails on any throwable other than `ParquetFormatException`, and on a
`ParquetFormatException` that wraps a raw index, arithmetic or allocation error. The fuzz is a
backstop for crashes nobody thought of. The unit tests prove each guard.

## Codecs (`ParquetCodecs` SPI)

| Codec | Where | Notes |
| --- | --- | --- |
| UNCOMPRESSED, **LZ4_RAW** | `builtIn`, own ~60-line block decoder + compressor (`Lz4Block`) | the firmware's codec |
| **SNAPPY** | `builtIn`, own decoder | PyArrow / DuckDB / GDAL default |
| **GZIP** | `builtIn`, `java.util.zip` (JVM), system zlib (iOS), own decoder (`PortableGzip`, browser) | `InflateOracleTest` holds the own decoder to zlib |
| **ZSTD** | `builtIn`, own decoder (`Zstd`), reading only | RFC 8878. Device, derived and feed files do not use it |
| BROTLI, LZO, framed LZ4 | none, refused by name | no file needs them |

`PageDecompressor.decompress(src, srcOffset, srcLength, dst, dstOffset, dstLength)`
(`ParquetCodecs.kt`) reads only the compressed page `src[srcOffset, srcOffset + srcLength)`, a window
of the bytes the reader fetched that may hold other pages, and never changes or keeps `src`. It writes
exactly `dstLength` bytes into `dst[dstOffset, dstOffset + dstLength)` and returns the count. Any other
count is a `ParquetFormatException`.

`Zstd` takes every limit from numbers the reader has already checked. The page buffer is the window, so the
declared window sizes no allocation. A block takes and gives at most 128 KiB or its window, whichever is
smaller, and literals that do not fit the page are refused before they are stored. Working memory is the
literals of one block, at most 128 KiB, and small tables. Dictionaries are refused, and a content checksum
is verified when the frame carries one. `ZstdTest` covers each block type, table mode and refusal on both
platforms. `ZstdOracleTest` (`jvmTest`) compares valid, mutated and hostile frames with libzstd through
`zstd-jni`, which only the JVM tests link. It fails on a mutant that
decodes here but is refused by libzstd or gives other bytes there.

## Writer (`ParquetWriter`), the mirror of the reader

PLAIN, RLE definition levels, LZ4_RAW, per-chunk `min_value`/`max_value` + exact flags +
`null_count` + `nan_count`, TYPE_ORDER column orders, `TIMESTAMP(MICROS|NANOS, UTC)`, schema `field_id`, `sorting_columns`,
row-group `file_offset`/`ordinal`, key/value metadata, `BYTE_ARRAY`/`DOUBLE`,
`GEOMETRY`/`GEOGRAPHY` logical types with `geospatial_statistics` (bbox + WKB type codes) and the
`geo` key. Used by `DailyDerivedBuilder` ([history-pipeline.md](history-pipeline.md#derived-daily-parquet-dailyparquetbuilder)).
A derived day file may add, per sensor model with a check, a nullable INT32 `qc_flags` column and the
`qc_checks` and `qc_columns` keys of the stored row checks (#91). The names end in `_sen63c` or `_sps30` for those sensors. Raw columns are never rewritten, so an export of a day file holds the
values as measured with their flags beside them.
Output is accepted by PyArrow 27 and DuckDB 2.0.1 (`tools/validate_parquet_samples.py`: every
statistic matches the values, `TIMESTAMPTZ` read, range pruning, `time_bucket`).

## Device file layouts (`UtcColumns`)

All four boards write the lean columns of firmware decision 0008. `event_time_utc_us` is
`TIMESTAMP(MICROS, isAdjustedToUTC=true)`, `boot_id` is an INT64 on every row, `sequence` and the flags are INT32, the
PM values and `battery_percent` are FLOAT, and the status columns are UINT8. The footer holds what is the same for
the whole file, the `clock` anchor, the `sensors` with their column prefix and the `health` counters
(`OpenSensorFooter`). Metrics lists each sensor with its model, firmware, serial and prefix. The app checks that
`health` is there and shows none of its counters. Older files on the phone carry `event_time_utc_ns` as `TIMESTAMP(NANOS, UTC)`, and the first
CoreS3 files left it unannotated. The name only finds the column. The scale comes from the logical type unit,
an unannotated INT64 under an old `*_ns` name reads as nanoseconds, and any other unannotated or non
INT64 column under a UTC name is refused. One rule covers every unit (`UtcColumns.fitsNs`). A value
whose nanoseconds would not fit a Long, before 1677 or past 2262, reads as null instead of wrapping,
in a MICROS column as much as in a NANOS one. The reader exposes `LeafColumn.timestampUtcUnit` and `LeafColumn.fieldId`.

Every leaf of a current device file has the `field_id` its column has in `registry/columns.json` of
stac-opensensor, one list for all boards. A name has one id, one type and one unit on every board
(`BundledCatalogTest`). Older files have other ids or none, so the app finds columns by name. A newer schema
string is never a reason to refuse a file.

An older layout still opens, exports and shows in Metrics, and has no History value. Its footer lacks the
`clock`, `sensors` and `health` members, so `OpenSensorFooter` does not trust it and no template is looked up,
not even one a board served before. Only its thing and purpose still count (`FooterOrigin`), so a benchmark copy
or a file of another thing stays out of History. A file that is no longer listed by the device is not data loss. The app never uploads a file to the device
and never asks the firmware to delete or rewrite one.

### Removing old files from the phone

Settings › Storage › Old format files removes old layout files from the phone archive only, with
the owner's approval. `UtcColumns.isLegacyLayout` decides from the footer. A file is old when it has
`event_time_utc_ns` as an INT64 that is `TIMESTAMP(NANOS, UTC)` or unannotated, no
`event_time_utc_us`, and no leaf with a field id. A file without any event time column, a current
MICROS file and a file whose footer does not parse are always kept. Purpose plays no part.

`LegacyFileCleanup` (`:core:history`, both phones) runs a dry run first (`plan`), which reads every
footer and changes nothing. A file whose footer cannot be read is counted as skipped and kept, and
Settings shows that count, so it never reads as none found. The first unreadable footer's exception
class is logged once per run. A UTC day range is inclusive and matches a file whose UTC
span overlaps it. A file the timeline cannot place is included only when no range is set.
A `data_` file without a slot name is ignored here too (`DataFileName.isIgnored`), so this never
removes one.

`remove` may run while a sync runs. Each file is handled under its writer lease of the archive's one
`DeviceCoordinator` (`:core:sync`), so a sync of the same file waits, and a sync that waited finds
the tombstone under the lease and skips the file. It checks the file is still old, then takes the
coordinator's thing gate, the one sync, `ArchiveIndexRepair` and the startup janitor take for
every archive write. Readers never take it. Under the gate it reads the live record again
and keeps the file when the record is gone or its size or CRC-32 changed. Then it writes a
`PrunedFile` record, removes the index record and deletes the final file, only below the Durable
archive root. A failed delete puts the index record back, drops the `PrunedFile` and counts as
failed. When the restore throws too, the file stays without a record and the startup janitor adopts
it again. A crash between the steps leaves a final file without a record, which the janitor adopts
again under the same gate and drops its `PrunedFile`, so
a held file is never marked removed. On a full disk the file can go before its mark. When the phone stops
right after that delete, the janitor drops the record of the missing file at the next start, and the next
whole LIST downloads the file again when the sensor still has it. Cancellation is honoured between files only. Each file's steps, from the record check to the re-adopt check, run under
`NonCancellable`. The derived days of the removed files are rebuilt after, also when the caller was
cancelled (`HistoryDeriver.deriveAfterRemoval` on both phones, which also visits a thing whose files all
went, so its stale day files are removed). A rebuild that
throws is logged and reported as `rebuildFailed`, the files stay removed. The report counts
removed, kept (no longer old, changed, gone already or unreadable), failed and `mayReturn`, the files that
went on a full disk without a mark. Logs carry counts and
exception class names only. Nothing is sent to a device.

`PrunedFiles` (`:core:archive`, Room `pruned_file` on both phones) keeps the thing, name, size and CRC-32 of each removed file. The FILE frame carries no CRC,
so `SyncPlanner` matches on thing, name and size. A listed file with such a record and no phone
copy plans as `REMOVED`. It is not downloaded and counts as done, so the device card can still read
as all synced. A phone copy always wins over the record. A whole LIST that no longer names the file
drops the record, so a later file under the same name and size, after a card reset, downloads.
Files shows the file as removed from this phone. Settings › Storage › Removed files ›
Download again empties the records after a confirm, and the next sync downloads those files again when the device still lists them.

### Iceberg v3 tables (not in the app yet)

The app has no Iceberg catalog or commit code. When device files are registered, the table is
created as Apache Iceberg format v3. The device files need no change for this.
`TIMESTAMP(MICROS, UTC)` is Iceberg `timestamptz` in every format version, and each leaf's
`field_id` is used as the Iceberg field id. `timestamptz_ns` is not used, Spark, Athena and
Redshift cannot read it. Row lineage (`_row_id`, `_last_updated_sequence_number`) is left to the
committing library, the device never writes it. The commit uses iceberg-go 0.7.0 or later
(`AddFiles`) or iceberg-rust 0.9.0 or later with `DataFile` entries built from the footer
metrics. PyIceberg 0.12 cannot write v3. Files from before CoreS3 v6.12 and Waveshare v2.6 store
UTC as bare INT64 or `TIMESTAMP(NANOS, UTC)` without field ids. A name mapping cannot change a
column's type, so these files stay out of the table or are rewritten on a host. Phone derived days
(`DailyParquetBuilder.BUILDER`) are a local cache and are not committed either.

## GeoParquet 2.0

**Read any GeoParquet 2.0 rc.1 file, write our own** by extending the reader, not importing an
engine (evaluation §7). 2.0 dropped the nested GeoArrow encodings: a geometry column is a flat
`BYTE_ARRAY` of **WKB** with the Parquet-native `GEOMETRY`/`GEOGRAPHY` logical type (union fields
17/18), CRS on the type (`absent` = OGC:CRS84, PROJJSON, `EPSG:4326`, `srid:0`),
`geospatial_statistics` per chunk, `geo` key optional for reading. Own WKB decoder (`Geometry`):
7 OGC types, XY/Z/M/ZM, both byte orders, EWKB flags, depth ≤ 32; **no PROJ**. Firmware and device
files are unchanged; import UI and map are separate decisions (D4/D5).

## Fixtures and oracles

| Set | Files | Made by | Oracle |
| --- | --- | --- | --- |
| `parquet/device/` | 11 real `AQ-6b40` files. Nine are v1 (73 col) and v2 (77 col), UNCOMPRESSED and LZ4, dated and unsynced, 1–90 rows. Two are the board's first **firmware-v6** files (`v3-board-2rg-105rows` 2026-09-17 09:42–09:59Z, 90+15 rows, SHA-256 `1a06e93b…f3cf`; `v3-board-2rg-180rows`, full 1800 s window, 2×90, SHA-256 `a8ceaebe…`) | copied by `make_parquet_fixtures.py`; board files fetched over serial by the firmware-side session | `expected.json` from PyArrow: footer facts, per-row-group statistics decoded from raw bytes, per-column null count / first / last / min / max / sum |
| `parquet/v3/` | 12 firmware writer fixtures (up to 8 row groups, statistics, `TIMESTAMP(NANOS, UTC)`) | the firmware's own fixture writers, compiled by the script | same `expected.json` |
| `geoparquet/pyarrow/` + `duckdb/` | 20 files: PyArrow 25 `{none,snappy,gzip,zstd} × {plain,dict} × {page v1,v2}` + native-only + multipage; DuckDB 1.5.5 `GEOPARQUET_VERSION 'V1'` and `'V2'` | `make_geoparquet_fixtures.py` (PyArrow + DuckDB) | `expected.json`; decoded cell-for-cell |
| `parquet/discover/` | `cells-24h-res7-pageindex.parquet`, one file of the hourly cells layout (190 rows, one row group sorted by `h3_index`, 16-row pages, page index) | `tools/discover-fixture/make_hourly_fixture.py` (PyArrow 25.0.1) | per-page `h3_index` bounds and null counts from PyArrow in `PageIndexTest` |
| `parquet/encodings/` | 7 files of one seeded 500 row table (2 row groups, 256 byte pages, page index): PyArrow `{none,lz4_raw} × {page v1,v2}` with DELTA_BINARY_PACKED on integers and BYTE_STREAM_SPLIT on floats and two integer columns, a one row PyArrow file, DuckDB `PARQUET_VERSION V2` uncompressed and SNAPPY | `make_encoding_fixtures.py` (PyArrow + DuckDB) | `expected.json`, footer encodings, null counts and an FNV-1a 64 digest of every value's bits, checked by `EncodingFixtureTest` with full reads and pruned scans |
| `RealArchiveTest` (`:core:history`) | sweeps every real archive file when `../opensensor-space-firmware` is a sibling and skips otherwise | none | footer statistics vs decoded rows |

The fixtures live once in `core/parquet/src/test/resources`. The build publishes that directory as
this module's test fixtures. A multiplatform module cannot apply `java-test-fixtures`, so
`core/parquet/build.gradle.kts` declares the same variant by hand (a resources jar with the
`<group>:parquet-test-fixtures` capability). `:core:history` (indexing, aggregation) and
`:core:protocol` (CRC-32 and `PAR1` equivalence on real device files) keep declaring
`testFixtures(project(":core:parquet"))` in `jvmTest`. `:core:history` runs its fixture tests from
`commonTest` through its own `fixtureBytes`, which reads that classpath on the JVM and the checkout
directory on the simulator (`SIMCTL_CHILD_PARQUET_FIXTURES`), like `:core:parquet`. `:app` still adds the directory to its
unit-test resources. Never copy the files into another module.

The oracle tests (`ParquetFileTest`, `GeoParquetFileTest`, `ParquetWriterTest`, `ByteReaderTest`,
`GzipTest`, `PortableGzipTest`, `ZstdTest`, `PageIndexTest`, `EncodingFixtureTest`, `ValueDecodersTest`) and the range tests (`RangePlannerTest`, `LocalRangeSourceTest`,
`TruncatedFooterFuzzTest`, truncated and corrupted files through both readers, `FooterHardeningTest`,
`ParquetMutationFuzzTest`) live in `commonTest` and run on the JVM (`verify`), on the iOS simulator (`verifyIos`) and in Chrome (`verifyWeb`).
The JVM loads fixtures from the classpath. The simulator test binary reads them straight from the
checkout through `PARQUET_FIXTURES`, which the build passes as `SIMCTL_CHILD_PARQUET_FIXTURES`. Karma
serves them to the browser (`webTestFixtures`). All read every fixture. `JvmParquetFileTest` (no mapping, descriptors given back, threads,
`OutputStream`) and `IosParquetFileTest` cover the platform edges. `AllocationTest` in
`:core:publicfeed` `jvmTest` holds the one-pass decoder to at most 70 percent of its recorded
baselines, for the whole hourly cells fixture, a Berlin viewport and every column through `ParquetFile`.

Regenerate fixtures when the firmware writer changes; commit the result. Writer samples land in
`core/parquet/build/parquet-samples/` and derived days in `core/history/build/parquet-samples/` after
the JVM tests (or a phone's `derived/` copy) for
`validate_parquet_samples.py`.

## Uses → affects

| Edit… | Affects… |
| --- | --- |
| `ColumnDecoder` (used by `ParquetFile` and `ParquetReader`) | `ParquetIndexer`, `Aggregator`, `HistoryRepository` day rows, Metrics screen, `RealArchiveTest` |
| `ParquetWriter` | daily derived files → re-run PyArrow/DuckDB oracle; `ParquetWriterTest` |
| `ParquetCodecs` SPI | `ParquetCodecs.builtIn` on both phones, fixtures per codec, `ZstdTest` and `ZstdOracleTest` for `Zstd` |
| `ParquetReader`, `RangeSource`, `RangePlanner`, `PageIndex`, `longStatistics` | `ParquetFeedReader` (Discover), `:core:net`; `PageIndexTest`, `RangePlannerTest`, `TruncatedFooterFuzzTest`, `ParquetMutationFuzzTest`, `AllocationTest` |
| `ByteReader` | `ParquetFile` callers; `ByteReaderTest` |
| `ThriftCompact*` | every footer read/write, the fixtures are the regression net, `FooterHardeningTest` |
| `Geometry` / `GeoParquetMetadata` | `GeoParquetFileTest`; a future import UI / map (D4/D5) |
