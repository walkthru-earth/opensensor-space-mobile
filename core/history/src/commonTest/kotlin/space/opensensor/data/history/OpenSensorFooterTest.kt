package space.opensensor.data.history

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import space.opensensor.family.air.AirFamily
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class OpenSensorFooterTest {
    init {
        AirFamily.install()
    }

    private val dict = coreS3Template.dict
    private val desc = coreS3Template.key.desc!!

    private fun parse(json: String) = OpenSensorFooter.parse(json)

    @Test
    fun theFooterKeyIsOpensensor() {
        assertEquals("opensensor", OpenSensorFooter.KEY)
    }

    @Test
    fun aFullFooterGivesOnlyTheFieldsTheAppReads() {
        assertEquals(thingA, parse(opensensorFooterJson(dict, desc, 10_000, thing = "thing-a")))
    }

    /** The full footer [opensensorFooterJson] writes, as a JSON object to edit. */
    private fun full(): JsonObject = Json.parseToJsonElement(opensensorFooterJson(dict, desc, 10_000)).jsonObject

    /** [this] footer with [field] of object [obj] set to [value], or left out when [value] is null. */
    private fun JsonObject.with(obj: String, field: String, value: JsonElement?): String {
        val parent = getValue(obj).jsonObject
        val changed = JsonObject(if (value == null) parent - field else parent + (field to value))
        return JsonObject(this + (obj to changed)).toString()
    }

    /** [this] footer with top level member [key] set to [value], or left out when [value] is null. */
    private fun JsonObject.with(key: String, value: JsonElement?): String =
        JsonObject(if (value == null) this - key else this + (key to value)).toString()

    private val thingA = OpenSensorFooter(
        "0.2.0",
        10_000,
        dict,
        desc,
        templateHref = "https://example.invalid/templates/m5stack-cores3/$desc.json",
        thingId = "thing-a",
        mobility = OpenSensorFooter.Mobility.FIXED,
        purpose = "telemetry",
        rotationIntervalS = 900,
        bootId = "0123456789abcdef0123456789abcdef",
        fileCounter = 0,
        clock = FileClock(0, 0),
        sensors = listOf(FooterSensor("PMSA003", "")),
    )

    @Test
    fun aTemplateHrefOfTheWrongKindIsLeftOut() {
        fun href(value: String) = parse(full().with("template", "href", Json.parseToJsonElement(value)))
        assertEquals("https://example.invalid/t.json", href("\"https://example.invalid/t.json\"")?.templateHref)
        // REQUIRED checks presence and non null only. A href of the wrong kind leaves the field null and
        // keeps the rest of the footer.
        for (bad in listOf("\"\"", "7", "true", "{}", "[\"x\"]")) {
            assertEquals(bad, thingA.copy(templateHref = null), href(bad))
        }
        // Left out or JSON null, the required member is missing, so there is no footer.
        assertNull(href("null"))
        assertNull(parse(full().with("template", "href", null)))
    }

    @Test
    fun theRotationWindowIsTheSlot() {
        fun window(value: String) = parse(full().with("file", "rotation_interval_s", Json.parseToJsonElement(value)))
        assertEquals(900L, window("900")?.rotationIntervalS)
        // A window of another value or kind leaves the field null and keeps the rest of the footer.
        for (bad in listOf("600", "1800", "3600", "0", "\"900\"", "900.5", "true", "{}", "[900]")) {
            val footer = window(bad)
            assertEquals(bad, "thing-a", footer?.thingId)
            assertEquals(bad, null, footer?.rotationIntervalS)
        }
    }

    @Test
    fun theBootIdAndTheFileCounterAreReadOrLeftOut() {
        val boot = "0f3a9c2e5b7d41e8a6c3f0b2d9e4a713"
        assertEquals(boot, parse(full().with("firmware", "boot_id", JsonPrimitive(boot)))?.bootId)
        for (bad in listOf(JsonPrimitive(boot.uppercase()), JsonPrimitive("b1"), JsonPrimitive(7))) {
            val footer = parse(full().with("firmware", "boot_id", bad))
            assertEquals("thing-a", footer?.thingId)
            assertNull(footer?.bootId, "$bad")
        }
        fun counter(value: String) = parse(full().with("file", "counter", Json.parseToJsonElement(value)))
        for (n in listOf(0L, 12L)) assertEquals(n, counter("$n")?.fileCounter)
        for (bad in listOf("-1", "\"3\"", "1.5", "true", "[1]")) {
            assertEquals(bad, "thing-a", counter(bad)?.thingId)
            assertNull(counter(bad)?.fileCounter, bad)
        }
    }

    @Test
    fun theSpecExampleParses() {
        // stac-opensensor v0.2.0 (770f0886) footers/m5stack-cores3.json, compacted, without its long free text members.
        val example =
            """{"version":"0.2.0",""" +
                """"thing":{"id":"3f2b9c1e-6a7d-4e58-9b1c-2d4f6a8e0c13","device_id":"441bf6e26b40","board":"m5stack-cores3","deployment_id":"unknown","mobility":"fixed"},""" +
                """"firmware":{"version":"idf-cores3-parquet-v6.47","schema":"cores3-telemetry-v7","boot_id":"0f3a9c2e5b7d41e8a6c3f0b2d9e4a713"},""" +
                """"dictionary":{"sha256":"66a8ddb5c75809db24018273705fbe1a53899818fcebce878d7846e235c80fa6","version":"cores3-telemetry-v10","uri":"https://raw.githubusercontent.com/walkthru-earth/opensensor-space-firmware/b7ca67c2cd2f7f5dbec6a555b2b57a4c736af4df/firmware/esp-idf-cores3/bringup/telemetry_fields.inc"},""" +
                """"template":{"href":"https://raw.githubusercontent.com/walkthru-earth/opensensor-space-firmware/d0b1ae8b018d7f68b57044978b5bea94c6fcad3b/docs/shared/templates/m5stack-cores3/66a8ddb5c75809db24018273705fbe1a53899818fcebce878d7846e235c80fa6.json","sha256":"e5df3fbdd5296f2249354b94f70983085bff161a5d0881a1748a91183748c425"},""" +
                """"acquisition":{"sample_interval_ms":10000,"time_semantics":"event_time_utc_us estimates the start of the sample; the time since boot is event_time_utc_us - clock.anchor_utc_us + clock.anchor_mono_us, exact after the last clock correction of the file; the PMSA003 values are its newest checksum-valid frame, at most 5 s old; the clock uncertainty is unknown; a row from before the first time source is dated later from that anchor","config_id":"cores3-acquisition-v8","calibration_id":"unknown"},""" +
                """"clock":{"anchor_utc_us":1792818012912328,"anchor_mono_us":12500000},""" +
                """"sensors":[{"model":"PMSA003","prefix":"","firmware":"152"}],""" +
                """"health":{"heap_min_free_bytes":151552,"psram_free_bytes":7340032,"rows_dropped":0,"sample_deadlines_missed":0,"storage_errors":0,"queue_high_water":1,"sensor_checksum_errors":0,"sensor_length_errors":0,"sensor_error":0},""" +
                """"file":{"rotation_interval_s":900,"counter":0,"row_groups":1,"row_group_rows_max":90,"compression":"LZ4_RAW","purpose":"telemetry"}}"""
        val footer = OpenSensorFooter(
            "0.2.0",
            10_000,
            "66a8ddb5c75809db24018273705fbe1a53899818fcebce878d7846e235c80fa6",
            "e5df3fbdd5296f2249354b94f70983085bff161a5d0881a1748a91183748c425",
            templateHref = "https://raw.githubusercontent.com/walkthru-earth/opensensor-space-firmware/d0b1ae8b018d7f68b57044978b5bea94c6fcad3b/docs/shared/templates/m5stack-cores3/66a8ddb5c75809db24018273705fbe1a53899818fcebce878d7846e235c80fa6.json",
            thingId = "3f2b9c1e-6a7d-4e58-9b1c-2d4f6a8e0c13",
            mobility = OpenSensorFooter.Mobility.FIXED,
            purpose = "telemetry",
            rotationIntervalS = 900,
            bootId = "0f3a9c2e5b7d41e8a6c3f0b2d9e4a713",
            fileCounter = 0,
            clock = FileClock(1_792_818_012_912_328, 12_500_000),
            sensors = listOf(FooterSensor("PMSA003", "", firmware = "152")),
        )
        assertEquals(footer, parse(example))
        // The example names the template the app bundles.
        assertSame(coreS3Template, FileTemplates.BUNDLED.of(footer).template)
        // The href a CoreS3 board writes is one TemplateHrefs would fetch.
        assertTrue(TemplateLink.isFirmwareTemplate(assertNotNull(footer.templateHref)))
    }

    @Test
    fun theFooterNamesEachSensorWithThePrefixOfItsColumns() {
        val several = """[{"model":"PMS5003T","prefix":"","firmware":"145"},{"model":"SEN63C","prefix":"sen6x_","serial":"S-1"},{"model":"SPS30","prefix":"sps30_"}]"""
        val expected = listOf(FooterSensor("PMS5003T", "", firmware = "145"), FooterSensor("SEN63C", "sen6x_", serial = "S-1"), FooterSensor("SPS30", "sps30_"))
        assertEquals(expected, parse(opensensorFooterJson(dict, desc, 10_000, sensors = several))?.sensors)
    }

    @Test
    fun aSensorOfTheWrongKindIsLeftOutAndNoneMayHaveAnswered() {
        val mixed = """[7,{"model":"","prefix":""},{"model":"SPS30"},{"model":"X","prefix":"Bad"},{"model":"SPS30","prefix":"sps30_","firmware":9}]"""
        assertEquals(listOf(FooterSensor("SPS30", "sps30_")), parse(opensensorFooterJson(dict, desc, 10_000, sensors = mixed))?.sensors)
        assertEquals(emptyList<FooterSensor>(), assertNotNull(parse(opensensorFooterJson(dict, desc, 10_000, sensors = "[]"))).sensors)
        assertNull(parse(full().with("sensors", null)))
        assertNull(parse(full().with("sensors", JsonPrimitive("SPS30"))))
    }

    @Test
    fun theClockGivesTheTimeSinceBootOfARow() {
        val clock = assertNotNull(parse(opensensorFooterJson(dict, desc, 10_000, clock = 1_000_000_000L to 20_000_000L))?.clock)
        assertEquals(20_000_000L, clock.sinceBootUs(1_000_000_000_000L))
        assertEquals(179_999_999L, clock.sinceBootUs(1_159_999_999_000L))
        // A row from before the correction that moved the clock on.
        assertEquals(-1L, clock.sinceBootUs(979_999_999_000L))
        // A member of the wrong kind leaves the clock out and keeps the rest of the footer.
        for (bad in listOf("-1", "\"5\"", "1.5", "true", "[1]", Long.MAX_VALUE.toString())) {
            val footer = parse(full().with("clock", "anchor_mono_us", Json.parseToJsonElement(bad)))
            assertEquals(bad, "thing-a", footer?.thingId)
            assertNull(footer?.clock, bad)
        }
    }

    @Test
    fun mobilityIsFixedOrMoving() {
        assertEquals(OpenSensorFooter.Mobility.MOVING, parse(opensensorFooterJson(dict, desc, 10_000, mobility = "moving"))?.mobility)
        assertNull(parse(full().with("thing", "mobility", JsonPrimitive("drifting"))))
        assertNull(parse(full().with("thing", "mobility", JsonPrimitive(1))))
    }

    @Test
    fun everyMemberTheFooterSchemaRequiresIsRequired() {
        assertEquals(thingA, parse(full().toString()))
        assertNull(parse(full().with("version", null)))
        for ((obj, fields) in OpenSensorFooter.REQUIRED) {
            assertNull(parse(full().with(obj, null)), obj)
            assertNull(parse(full().with(obj, JsonNull)), obj)
            assertNull(parse(full().with(obj, JsonPrimitive("x"))), obj)
            for (field in fields) {
                assertNull(parse(full().with(obj, field, null)), "$obj.$field")
                assertNull(parse(full().with(obj, field, JsonNull)), "$obj.$field null")
            }
        }
        // The same members as stac-opensensor v0.2.0 json-schema/footer.json. FooterSchemaTest checks it there.
        assertEquals(
            mapOf(
                "thing" to listOf("id", "device_id", "board", "mobility"),
                "firmware" to listOf("version", "schema", "boot_id"),
                "dictionary" to listOf("sha256"),
                "template" to listOf("href", "sha256"),
                "acquisition" to listOf("sample_interval_ms", "time_semantics"),
                "clock" to listOf("anchor_utc_us", "anchor_mono_us"),
                "health" to listOf("heap_min_free_bytes", "psram_free_bytes", "rows_dropped", "sample_deadlines_missed", "storage_errors", "queue_high_water"),
                "file" to listOf("rotation_interval_s", "counter", "row_groups", "row_group_rows_max", "compression", "purpose"),
            ),
            OpenSensorFooter.REQUIRED,
        )
    }

    @Test
    fun aFooterWithoutAThingIsNotTrusted() {
        // An old footer that names a station and no thing, the shape firmware wrote before the Thing rename.
        val station = stationFooterJson(dict, desc)
        assertNull(parse(station))
        assertNull(OpenSensorFooter.of(mapOf(OpenSensorFooter.KEY to station)))
        assertNull(FileTemplates.BUNDLED.of(mapOf(OpenSensorFooter.KEY to station)).template)
    }

    @Test
    fun aGeoKeyBesideOpensensorIsIgnored() {
        val geo = """{"version":"2.0.0","primary_column":"geometry","columns":{"geometry":{"encoding":"WKB","geometry_types":["Point"],"bbox":[31.2,30.0,31.3,30.1]}}}"""
        assertEquals(thingA, OpenSensorFooter.of(mapOf("geo" to geo, OpenSensorFooter.KEY to full().toString())))
    }

    @Test
    fun aGeoKeyAloneIsNoFooter() {
        val geo = """{"version":"2.0.0","primary_column":"geometry","columns":{"geometry":{"encoding":"WKB","geometry_types":["Point"],"bbox":[31.2,30.0,31.3,30.1]}}}"""
        assertNull(OpenSensorFooter.of(mapOf("geo" to geo)))
        // Even a geo value shaped like a footer is not read, only the opensensor key is.
        assertNull(OpenSensorFooter.of(mapOf("geo" to opensensorFooterJson(dict, desc, 10_000))))
        assertNull(FileTemplates.BUNDLED.of(mapOf("geo" to opensensorFooterJson(dict, desc, 10_000))).template)
    }

    @Test
    fun anyPatchOfVersion02AndUnknownMembersAreRead() {
        for (version in listOf("0.2.0", "0.2.7", "0.2.12")) {
            assertEquals(version, thingA.copy(version = version), parse(full().with("version", JsonPrimitive(version))))
        }
        assertEquals(thingA, parse(full().with("extra", Json.parseToJsonElement("[1,2]"))))
        assertEquals(thingA, parse(full().with("file", "extra", JsonPrimitive("x"))))
    }

    @Test
    fun theAnswerWhereAFixedThingStandsIsReadOrLeftOut() {
        fun footer(version: String, mobility: String, placement: String?): OpenSensorFooter? {
            val base = Json.parseToJsonElement(full().with("version", JsonPrimitive(version))).jsonObject
            val placed = Json.parseToJsonElement(base.with("thing", "placement", placement?.let(Json::parseToJsonElement))).jsonObject
            return parse(placed.with("thing", "mobility", JsonPrimitive(mobility)))
        }
        val fixed = thingA.copy(version = "0.2.1")
        assertEquals(fixed.copy(placement = OpenSensorFooter.Placement.INDOOR), footer("0.2.1", "fixed", "\"indoor\""))
        assertEquals(fixed.copy(placement = OpenSensorFooter.Placement.OUTDOOR), footer("0.2.1", "fixed", "\"outdoor\""))
        assertEquals(OpenSensorFooter.Placement.INDOOR, footer("0.2.4", "fixed", "\"indoor\"")?.placement)
        // No answer, or one the app does not know, leaves the field null and keeps the rest of the footer.
        for (none in listOf(null, "null", "\"\"", "\"balcony\"", "\"Indoor\"", "7", "true", "{}", "[\"indoor\"]")) {
            assertEquals("$none", fixed, footer("0.2.1", "fixed", none))
        }
        // A moving Thing has no such answer, and version 0.2.0 has no such member.
        assertEquals(fixed.copy(mobility = OpenSensorFooter.Mobility.MOVING), footer("0.2.1", "moving", "\"indoor\""))
        assertEquals(thingA, footer("0.2.0", "fixed", "\"indoor\""))
    }

    @Test
    fun anotherMajorOrMinorVersionIsRefused() {
        // While the contract is 0.x a minor bump breaks readers, so only 0.2 with any patch is read.
        for (version in listOf("0.1.0", "0.1.7", "0.3.0", "0.20.0", "1.2.0", "10.2.0", "0.2", "0.2.0-rc.1", "v0.2.0", " 0.2.0", "")) {
            assertNull(parse(full().with("version", JsonPrimitive(version))), version)
        }
        assertNull(parse(full().with("version", JsonPrimitive(0.2))))
    }

    @Test
    fun theFormatOfAFooterIsReadFromItsVersionAlone() {
        fun format(version: String) = OpenSensorFooter.formatOf(mapOf(OpenSensorFooter.KEY to version))
        for (version in listOf("0.2.0", "0.2.12")) assertEquals(version, FooterFormat.CURRENT, format("{\"version\":\"$version\"}"))
        for (version in listOf("0.0.9", "0.1.0", "0.1.7")) assertEquals(version, FooterFormat.OLDER, format("{\"version\":\"$version\"}"))
        for (version in listOf("0.3.0", "0.20.0", "1.0.0", "1.1.0", "0.99999999999.0", "99999999999.0.0")) assertEquals(version, FooterFormat.NEWER, format("{\"version\":\"$version\"}"))
        // No footer of any format, so such a file is handled as before.
        for (footer in listOf("", "[]", "{}", "{\"version\":0.1}", "{\"version\":\"0.1\"}", "{\"version\":\"v0.1.0\"}", "{\"version\":\"\"}")) assertNull(format(footer), footer)
        assertNull(OpenSensorFooter.formatOf(emptyMap()))
    }

    @Test
    fun optionalMembersAndUnreadValuesAreIgnored() {
        // Members footer.json does not require may be left out.
        var footer = full()
        val optional = listOf(
            "thing" to "deployment_id",
            "dictionary" to "version",
            "dictionary" to "uri",
            "acquisition" to "config_id",
            "acquisition" to "config",
            "acquisition" to "calibration_id",
        )
        for ((obj, field) in optional) footer = Json.parseToJsonElement(footer.with(obj, field, null)).jsonObject
        assertEquals(thingA, parse(footer.toString()))
        // A required member the app does not read is only checked for presence, whatever its value.
        assertEquals(thingA, parse(full().with("firmware", "schema", Json.parseToJsonElement("""["v5"]"""))))
        // A non-positive interval is unknown, so the template default applies.
        assertEquals(thingA.copy(sampleIntervalMs = null), parse(full().with("acquisition", "sample_interval_ms", JsonPrimitive(0))))
    }

    @Test
    fun aBadFooterReadsAsNoFooter() {
        val bad = listOf(
            "",
            "not json",
            "{",
            "[]",
            "\"0.2.0\"",
            full().with("dictionary", "sha256", JsonPrimitive(dict.uppercase())),
            full().with("dictionary", "sha256", JsonPrimitive(dict.drop(1))),
            full().with("dictionary", "sha256", JsonPrimitive("1220$dict")),
            full().with("template", "sha256", JsonPrimitive("g".repeat(64))),
            full().with("dictionary", JsonPrimitive(dict)),
            full().with("acquisition", "sample_interval_ms", JsonPrimitive("10000")),
            full().with("acquisition", "sample_interval_ms", JsonPrimitive(10000.5)),
            full().with("acquisition", JsonPrimitive(10000)),
            full().with("thing", "id", JsonPrimitive(7)),
            full().with("thing", "id", JsonPrimitive("")),
            full().with("thing", JsonPrimitive("thing-a")),
            full().with("file", "purpose", JsonPrimitive(true)),
            full().with("file", "purpose", JsonPrimitive("")),
        )
        for (json in bad) assertNull(parse(json), json)
    }

    @Test
    fun aFileWithoutTheKeyOrWithOnlyTheOldKeysHasNoFooter() {
        assertNull(OpenSensorFooter.of(emptyMap()))
        val old = LegacyFooterKeys.footer(
            dict = dict,
            desc = desc,
            intervalMs = 10_000,
            thing = "thing-a",
            boot = "0f3a",
            schema = "cores3-telemetry-v3",
            purpose = "telemetry",
        )
        assertNull(OpenSensorFooter.of(old))
        val file = FileTemplates.BUNDLED.of(old)
        assertNull(file.template)
        assertNull(file.footer)
        assertEquals(0L, file.sampleIntervalMs)
    }

    @Test
    fun aRealFirmwareTemplateDigestResolvesWithoutADict() {
        // The template.sha256 firmware writes for the CoreS3 template, with no dictionary member.
        val real = "e5df3fbdd5296f2249354b94f70983085bff161a5d0881a1748a91183748c425"
        assertSame(coreS3Template, FileTemplates.BUNDLED.template(null, real))
        assertSame(coreS3Template, resolve(null, real))
    }

    @Test
    fun aDayFileIsReadOnlyFromItsAppPrivateKey() {
        val day = AppDay(10_000, dict, desc)
        assertEquals(day, AppDay.of(mapOf(AppDay.KEY to day.encode())))
        assertNull(AppDay.of(mapOf(OpenSensorFooter.KEY to day.encode())))
        assertNull(OpenSensorFooter.of(mapOf(AppDay.KEY to day.encode())))
        // The day value is not a footer, so even under the footer key it is not read as one.
        assertNull(OpenSensorFooter.of(mapOf(OpenSensorFooter.KEY to day.encode())))
        assertFalse(AppDay.KEY.startsWith(OpenSensorFooter.KEY))
        assertSame(coreS3Template, FileTemplates.BUNDLED.ofDay(mapOf(AppDay.KEY to day.encode())).template)
    }

    @Test
    fun appDayRoundTripsAndRefusesAnotherVersion() {
        for (day in listOf(AppDay(10_000, dict, desc), AppDay(sampleIntervalMs = 30_000), AppDay(dict = dict))) {
            assertEquals(day, AppDay.parse(day.encode()))
        }
        assertEquals("""{"app_day_version":1,"interval_ms":10000,"dict":"$dict","desc":"$desc"}""", AppDay(10_000, dict, desc).encode())
        assertNull(AppDay.parse("""{"app_day_version":2,"interval_ms":10000}"""))
        assertNull(AppDay.parse("""{"app_day_version":"1","interval_ms":10000}"""))
        assertNull(AppDay.parse("""{"interval_ms":10000}"""))
        assertNull(AppDay.parse("""{"app_day_version":1,"interval_ms":"10000"}"""))
        assertNull(AppDay.parse("""{"app_day_version":1,"interval_ms":0}"""))
        assertNull(AppDay.parse("""{"app_day_version":1,"dict":"ABC"}"""))
        assertNull(AppDay.parse("not json"))
    }

    private fun resolve(dict: String?, desc: String?) = FileTemplates.BUNDLED.template(dict, desc)

    private fun resolveFooter(dict: String, desc: String) = FileTemplates.BUNDLED.of(mapOf(OpenSensorFooter.KEY to opensensorFooterJson(dict, desc, 10_000))).template

    @Test
    fun theBundledTemplatesResolveByTemplateDigestAndByDictOnlyWithoutOne() {
        val waveshareDesc = waveshareTemplate.key.desc!!
        assertSame(coreS3Template, resolveFooter(dict, desc))
        assertSame(coreS3Template, resolve(dict = null, desc = desc))
        assertSame(coreS3Template, resolve(dict, desc))
        // An unknown template digest, such as a newer firmware desc, never falls back to the dict (#259).
        assertNull(resolve(dict, "ab".repeat(32)))
        assertNull(resolveFooter(dict, "ab".repeat(32)))
        // A template digest whose dict disagrees with the footer is not used.
        assertNull(resolve(dict, waveshareDesc))
        assertNull(resolveFooter(dict, waveshareDesc))
        assertNull(resolve("cd".repeat(32), null))
        assertNull(resolveFooter("cd".repeat(32), "ab".repeat(32)))
        assertNull(resolve(null, null))
    }
}
