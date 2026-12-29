package space.opensensor.data.history

// Test-only. Shared as a source directory by the :core:history tests and the :app unit tests. Never part
// of a release build.

/**
 * A full stac-opensensor v0.2.0 `opensensor` footer value, shaped member for member like the footer
 * firmware decision 0008 documents, naming [dict], [desc], [intervalMs], [thing],
 * [mobility], [purpose] and [boot]. Every member `footer.json` requires is written, so the reader trusts
 * it. Firmware always names both digests, so a null [dict] or [desc] is [UNKNOWN_DIGEST], which no
 * template carries. The template href is [templateHref], else a placeholder link under [board]. The
 * firmware version is a placeholder, so no test pins a release string. Every member the app does not
 * read is there so the reader is shown to ignore it.
 *
 * [clock] is the anchor as UTC and time since boot, both in microseconds. The default puts every row long
 * after its boot. With [lean] off the `clock`, `sensors` and `health` members of decision 0008 are left out, the
 * footer of an older file.
 */
fun opensensorFooterJson(
    dict: String?,
    desc: String?,
    intervalMs: Long,
    board: String = "m5stack-cores3",
    schema: String = "cores3-telemetry-v5",
    thing: String = "thing-a",
    mobility: String = "fixed",
    purpose: String = "telemetry",
    boot: String = "0123456789abcdef0123456789abcdef",
    templateHref: String? = null,
    clock: Pair<Long, Long> = 0L to 0L,
    sensors: String = ONE_SENSOR,
    lean: Boolean = true,
    version: String = "0.2.0",
): String {
    val dictionary = dict ?: UNKNOWN_DIGEST
    val template = desc ?: UNKNOWN_DIGEST
    val href = templateHref ?: "https://example.invalid/templates/$board/$template.json"
    return """{"version":"$version","thing":{"id":"$thing","device_id":"0123456789ab","board":"$board","deployment_id":"unknown","mobility":"$mobility"},""" +
        """"firmware":{"version":"test-firmware","schema":"$schema","boot_id":"$boot"},""" +
        """"dictionary":{"sha256":"$dictionary","version":"$schema","uri":"https://example.invalid/dictionaries/$schema.inc"},""" +
        """"template":{"href":"$href","sha256":"$template"},""" +
        """"acquisition":{"sample_interval_ms":$intervalMs,"time_semantics":"sample instant, UTC","config_id":"default","config":"{}","calibration_id":"unknown"},""" +
        (if (lean) leanMembers(clock, sensors) else "") +
        """"file":{"rotation_interval_s":900,"counter":0,"row_groups":4,"row_group_rows_max":90,"compression":"LZ4_RAW","purpose":"$purpose"}}"""
}

/** The `clock`, `sensors` and `health` members of decision 0008, with a comma after the last. */
internal fun leanMembers(clock: Pair<Long, Long>, sensors: String = ONE_SENSOR): String =
    """"clock":{"anchor_utc_us":${clock.first},"anchor_mono_us":${clock.second}},"sensors":$sensors,"health":$HEALTH,"""

private const val ONE_SENSOR = """[{"model":"PMSA003","prefix":""}]"""

private const val HEALTH =
    """{"heap_min_free_bytes":180000,"psram_free_bytes":7000000,"rows_dropped":0,"sample_deadlines_missed":0,"storage_errors":0,"queue_high_water":1}"""

/** The digest a fixture gets for a dict or template it does not name. */
const val UNKNOWN_DIGEST = "0000000000000000000000000000000000000000000000000000000000000000"

/**
 * An `opensensor` footer in the shape firmware wrote before the Thing rename, naming a `station` and
 * no `thing`. The app must not trust it.
 */
fun stationFooterJson(dict: String, desc: String): String =
    """{"version":"0.2.0","station":{"id":"thing-a","mobility":"fixed"},"dictionary":{"sha256":"$dict"},""" +
        """"template":{"sha256":"$desc"},"acquisition":{"sample_interval_ms":10000},"file":{"purpose":"telemetry"}}"""
