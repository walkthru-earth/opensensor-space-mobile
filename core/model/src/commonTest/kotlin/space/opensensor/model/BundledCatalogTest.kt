package space.opensensor.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class BundledCatalogTest {
    private val indexFile = "templates/index.json"

    // The current digests, opensensor-space-firmware docs/shared/templates (#86). A desc move keeps them.
    private val cores3Dict = "66a8ddb5c75809db24018273705fbe1a53899818fcebce878d7846e235c80fa6"
    private val waveshareDict = "af5cb12e6541840adcf96908b8c48766f564d10306617aa93329a6cb86492b1c"

    // CrowPanel and ePaper-3.97 are bundled with no reviewed profile, so they render with a derived one.
    private val crowpanelDict = "4d346d345f8035bdf6e51f88e28e182223ef916e125bb33f7febc8e03907ed12"
    private val epaper397Dict = "158c62c61074d1d1cd48622792f693b94f24255b8c3ae8d52e5ac0f9ad923c63"
    private val unknownDict = "a".repeat(64)
    private val cores3File = "templates/m5stack-cores3/$cores3Dict.json"
    private val waveshareFile = "templates/waveshare-esp32-s3-sim7670g/$waveshareDict.json"

    @Test
    fun bundlesOnlyTheCurrentDigestOfEachBoard() {
        assertEquals(setOf(cores3Dict, waveshareDict, crowpanelDict, epaper397Dict), BundledCatalog.templates.map { it.dict }.toSet())
        assertEquals(4, BundledCatalog.templates.size)
        assertEquals(setOf(cores3Dict, waveshareDict), BundledCatalog.profiles.map { it.dict }.toSet())
        // A bundled profile is only an overlay. Labels, units, decimals, scales and primary come from the template.
        BundledCatalog.profiles.forEach {
            assertTrue(it.labels.isEmpty() && it.displayUnit.isEmpty() && it.decimals.isEmpty() && it.scales.isEmpty(), it.dict)
            assertNull(it.primary, it.dict)
        }
    }

    @Test
    fun everyBundledProfileDictHasABundledTemplateThatJoinsIt() {
        // A profile keyed on a dict no bundled template has leaves its board with no LIVE view (#182).
        BundledCatalog.profiles.forEach { profile ->
            assertNotNull(BundledCatalog.template(profile.dict), "no bundled template for profile ${profile.dict}")
            val joined = assertNotNull(BundledCatalog.thing("s1", profile.dict), profile.dict).profile
            assertEquals(profile.hero, joined.hero, profile.dict)
            assertEquals(profile.hidden, joined.hidden, profile.dict)
        }
        val unreviewed = BundledCatalog.templates.filter { BundledCatalog.profile(it.dict) == null }
        assertEquals(setOf(crowpanelDict, epaper397Dict), unreviewed.map { it.dict }.toSet())
    }

    @Test
    fun everyBundledProfileNamesOnlyColumnsOfItsTemplate() {
        BundledCatalog.profiles.forEach { profile ->
            val template = assertNotNull(BundledCatalog.template(profile.dict), profile.dict)
            profile.hidden.forEach { assertNotNull(template.datastream(it), "${template.id} has no column $it") }
        }
    }

    /** Firmware decision 0008. A name means one thing on every board, so one reader reads all of them. */
    @Test
    fun aColumnNameHasOneTypeOneFieldIdAndOneUnitOnEveryBoard() {
        val byName = BundledCatalog.templates.flatMap { it.datastreams }.groupBy { it.name }
        byName.forEach { (name, columns) ->
            assertEquals(1, columns.map { Triple(it.type, it.fieldId, it.unit) }.toSet().size, name)
        }
        val ids = byName.values.map { assertNotNull(it.first().fieldId, it.first().name) }
        assertEquals(ids.size, ids.toSet().size, "two names share a field id")
        BundledCatalog.templates.forEach { t ->
            assertTrue(t.datastreams.map { it.name }.containsAll(listOf("event_time_utc_us", "boot_id", "sequence", "sensor_status", "pm25_ug_m3")), t.id)
        }
    }

    @Test
    fun lookupWorksWithAndWithoutADesc() {
        val bundled = assertNotNull(BundledCatalog.template(cores3Dict))
        assertSame(bundled, BundledCatalog.template(cores3Dict, desc = bundled.key.desc))
        // A desc no bundled template has never falls back to the dict.
        assertNull(BundledCatalog.template(cores3Dict, desc = DESC_B))
        val served = BoardTemplate.parse(BundledFiles.files.getValue(cores3File), desc = DESC_A)
        assertSame(served, BundledCatalog.resolve(cores3Dict, DESC_A, served = listOf(served)))
        assertSame(bundled, BundledCatalog.resolve(cores3Dict, bundled.key.desc, served = listOf(served)))
        // Without a desc the newest served template of the dict comes first.
        assertSame(served, BundledCatalog.resolve(cores3Dict, null, served = listOf(served)))
        assertNull(BundledCatalog.template(unknownDict))
        assertNull(BundledCatalog.profile(unknownDict))
    }

    @Test
    fun theBundledJoinReadsTheRegistry() {
        val thing = assertNotNull(BundledCatalog.thing("s1", waveshareDict))
        assertEquals("air-mood", thing.profile.hero)
        assertEquals("pm25_ug_m3", thing.primary?.name)
        val pm25 = thing.datastream("pm25_ug_m3")!!
        assertEquals("PM2.5 mass concentration · PMS5003T", pm25.label("en"))
        assertEquals("تركيز كتلة الجسيمات PM2.5 · PMS5003T", pm25.label("ar"))
        assertEquals("µg/m³", pm25.displayUnit)
        assertEquals("who-2021-pm25", pm25.scale?.id)
        assertEquals(PlausibleRange(0.0, 1000.0), pm25.datastream.plausibleRange)
        assertNull(BundledCatalog.thing("s1", unknownDict))
    }

    @Test
    fun theCrowPanelDerivesItsProfileFromTheRegistry() {
        val thing = assertNotNull(BundledCatalog.thing("s1", crowpanelDict))
        assertNull(thing.profile.hero)
        assertEquals("pm25_ug_m3", thing.primary?.name)
        val pm25 = thing.datastream("pm25_ug_m3")!!
        assertEquals("PM2.5 mass concentration", pm25.label("en"))
        assertEquals("µg/m³", pm25.displayUnit)
        assertEquals(1, pm25.decimals)
        assertEquals("who-2021-pm25", pm25.scale?.id)
        assertEquals("who-2021-pm10", thing.datastream("pm10_ug_m3")!!.scale?.id)
        listOf("pm1_ug_m3", "pm4_ug_m3", "co2_ppm").forEach { assertNull(thing.datastream(it)!!.scale, it) }
        assertEquals("ppm", thing.datastream("co2_ppm")!!.displayUnit)
        assertEquals(0, thing.datastream("co2_ppm")!!.decimals)
        assertEquals("°C", thing.datastream("ambient_temperature_c")!!.displayUnit)
    }

    @Test
    fun anUnknownDigestOfAKnownBoardReadsTheSameRegistry() {
        val json = BundledFiles.files.getValue(waveshareFile).replace(waveshareDict, unknownDict)
        val served = BoardTemplate.parse(json, desc = DESC_B)
        val thing = assertNotNull(BundledCatalog.thing("s1", unknownDict, desc = DESC_B, served = listOf(served)))
        assertNull(thing.profile.hero)
        assertEquals("PM2.5 mass concentration · PMS5003T", thing.datastream("pm25_ug_m3")!!.label("en"))
        assertEquals("µg/m³", thing.datastream("pm25_ug_m3")!!.displayUnit)
        assertEquals("°C", thing.datastream("ambient_temperature_c")!!.displayUnit)
        // Nothing is hidden, so LIVE carries every key the template maps.
        assertEquals(served.liveKeys.values.toSet(), thing.live.keys)
    }

    @Test
    fun theLiveUtcKeyIsNeverAMeasurement() {
        // `event_time_utc_us` (LIVE `utc`) is the time axis, never the primary nor a measurement a
        // screen shows as a value.
        for (dict in listOf(waveshareDict, cores3Dict)) {
            val template = assertNotNull(BundledCatalog.template(dict))
            val thing = assertNotNull(BundledCatalog.thing("s1", dict))
            assertEquals("utc", template.liveKeys["event_time_utc_us"])
            assertEquals("event_time_utc_us", template.primaryDatetime)
            assertTrue(thing.primary?.name != template.primaryDatetime, dict)
            assertTrue(template.datastream("event_time_utc_us")!!.role != Role.PHYSICAL_MEASUREMENT, dict)
        }
    }

    @Test
    fun theCores3LiveViewHasNoAmbientColumns() {
        val live = assertNotNull(BundledCatalog.live(cores3Dict))
        assertFalse("t" in live.keys)
        assertFalse("rh" in live.keys)
        assertTrue("imu_t" in live.keys)
        assertEquals("imu_t", live.temperature?.liveKey)
        assertNull(live.humidity)
    }

    @Test
    fun theWaveshareLiveViewReadsAmbientTemperatureAndHumidity() {
        val live = assertNotNull(BundledCatalog.live(waveshareDict))
        assertEquals("t", live.temperature?.liveKey)
        assertEquals("rh", live.humidity?.liveKey)
        assertTrue("bstate" in live.keys)
        assertNull(BundledCatalog.live(unknownDict))
    }

    @Test
    fun propertyIsOptionalOnEveryColumn() {
        // Every published column names a property today. A template that drops one still joins, labelled by its title.
        val json = BundledFiles.files.getValue(cores3File).replace("\"opensensor:property\":\"urn:walkthru-earth:property:battery_state_of_charge\",", "")
        val thing = Thing.join("s1", BoardTemplate.parse(json), BundledCatalog.profile(cores3Dict))
        val battery = thing.datastream("battery_percent")!!
        assertNull(battery.datastream.property)
        assertEquals("Battery charge", battery.label("en"))
        assertEquals("%", battery.displayUnit)
    }

    @Test
    fun anAirTemperatureWinsOverABoardTemperatureThatComesFirst() {
        // A board that lists imu_temperature_c (auxiliaryInformation) before ambient_temperature_c.
        val cores3 = assertNotNull(BundledCatalog.template(cores3Dict))
        val ambient = assertNotNull(BundledCatalog.template(waveshareDict)?.datastream("ambient_temperature_c"))
        val template = cores3.copy(datastreams = cores3.datastreams + ambient, liveKeys = cores3.liveKeys + (ambient.name to "t"))
        val live = LiveColumns.of(template, AppProfile.derive(template))
        assertEquals("t", live.temperature?.liveKey)
    }

    @Test
    fun theFirmwareTemplateCarriesCodeClassesATitleAndKeywords() {
        // opensensor-space-firmware#85 generates classification:classes on code columns, a title and keywords.
        val template = assertNotNull(BundledCatalog.template(waveshareDict))
        assertTrue(template.title!!.startsWith("Waveshare"))
        assertTrue("PM2.5" in template.keywords)
        val state = template.datastream("battery_health_state")!!
        assertTrue(state.classOf(0)!!.nodata)
        assertTrue(template.datastream("sensor_status")!!.classes.isNotEmpty())
    }

    @Test
    fun bundledTemplatesCarryTheDescOfTheIndex() {
        val index = ModelJson.parseTemplateIndex(BundledFiles.files.getValue("templates/index.json")).associate { it.dict to it.desc }
        assertEquals(index.getValue(cores3Dict), BundledCatalog.template(cores3Dict)?.key?.desc)
        assertEquals(index.getValue(waveshareDict), BundledCatalog.template(waveshareDict)?.key?.desc)
        assertEquals(listOf("waveshare-epaper-397-telemetry-v2", "crowpanel-epaper-telemetry-v2", "cores3-telemetry-v7", "waveshare-sim7670g-telemetry-v8"), BundledCatalog.templates.map { it.schema })
    }

    @Test
    fun theIndexMustListEveryTemplateWithItsDictAndSchema() {
        val files = BundledFiles.files
        val stray = files + ("templates/m5stack-cores3/$unknownDict.json" to files.getValue(cores3File))
        assertFailsWith<IllegalArgumentException> { BundledCatalog.templatesOf(stray) }
        val missing = files - cores3File
        assertFailsWith<IllegalArgumentException> { BundledCatalog.templatesOf(missing) }
        assertEquals(BundledCatalog.templates, BundledCatalog.templatesOf(files))
    }

    @Test
    fun theIndexDictMustMatchTheTemplateDict() {
        val index = BundledFiles.files.getValue(indexFile)
        val moved = index.replace("\"$cores3Dict\": {", "\"$unknownDict\": {")
        assertTrue(moved != index)
        val error = assertFailsWith<IllegalArgumentException> { BundledCatalog.templatesOf(BundledFiles.files + (indexFile to moved)) }
        assertTrue("dict" in error.message.orEmpty(), error.message)
    }

    @Test
    fun theIndexSchemaMustMatchTheTemplateSchema() {
        val index = BundledFiles.files.getValue(indexFile)
        val renamed = index.replace("\"schema\": \"cores3-telemetry-v7\"", "\"schema\": \"cores3-telemetry-v99\"")
        assertTrue(renamed != index)
        val error = assertFailsWith<IllegalArgumentException> { BundledCatalog.templatesOf(BundledFiles.files + (indexFile to renamed)) }
        assertTrue("schema" in error.message.orEmpty(), error.message)
    }

    @Test
    fun theIndexDescMustBeTheDigestOfTheTemplateBytes() {
        val digests = BundledFiles.sha256 + (cores3File to unknownDict)
        val error = assertFailsWith<IllegalArgumentException> { BundledCatalog.templatesOf(BundledFiles.files, digests) }
        assertTrue("desc" in error.message.orEmpty(), error.message)
    }

    @Test
    fun aRealFirmwareDescResolvesWithoutADict() {
        // The desc firmware writes in template.sha256 for the CoreS3 template.
        val desc = "8fe6cad169ea26034dbb8daec7ca669b9f3c24d6fd679d50b786ffbdf7a95a13"
        val template = assertNotNull(BundledCatalog.templateByDesc(desc))
        assertEquals(cores3Dict, template.dict)
        assertEquals(desc, template.key.desc)
    }

    @Test
    fun twoProfilesForOneDictAreRefused() {
        val profile = assertNotNull(BundledCatalog.profile(cores3Dict))
        assertEquals(mapOf(cores3Dict to profile), BundledCatalog.byDict(listOf(profile)))
        assertFailsWith<IllegalArgumentException> { BundledCatalog.byDict(listOf(profile, profile.copy())) }
    }
}
