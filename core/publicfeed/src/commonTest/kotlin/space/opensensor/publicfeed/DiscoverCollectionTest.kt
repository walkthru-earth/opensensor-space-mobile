package space.opensensor.publicfeed

import kotlinx.datetime.LocalDate
import space.opensensor.family.air.AirFamily
import space.opensensor.family.air.WhoGuidelines
import space.opensensor.family.air.WhoStep
import space.opensensor.family.air.rangeOf
import space.opensensor.family.air.stepOf
import space.opensensor.family.air.who
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

private const val PARQUET = "application/vnd.apache.parquet"

class DiscoverCollectionTest {
    init {
        AirFamily.install()
    }

    private val root = "https://example.test/discover"

    private fun collection(assets: String, extra: String = "") = """
        {"type":"Collection","id":"discover-cells","updated":"2026-10-09T03:00:00Z",
         "extent":{"temporal":{"interval":[["2026-10-02T00:00:00Z","2026-10-08T23:59:59Z"]]}},
         "assets":{$assets}$extra}
    """.trimIndent()

    @Test
    fun theFixtureGivesItsDayGenerationCellsTitlesAndScales() {
        val c = DiscoverCollection.parse(fixtureBytes(OpenAqFixture.STAC_COLLECTION).decodeToString(), "$root/")
        assertEquals(LocalDate(2026, 10, 8), c.asOf)
        assertEquals(OpenAqFixture.STAC_UPDATED, c.generation)
        assertEquals(mapOf(5 to "$root/cells/h3_res=5/data.parquet"), c.cells)
        assertEquals("Soil moisture", c.title("soil_moisture"))
        assertNull(c.scale("soil_moisture"))
        assertEquals(WhoGuidelines.URL, c.scale("pm25")?.source)
        assertNull(c.title("co2"))
        assertNull(c.scale("co2"))
    }

    @Test
    fun theOlderKeyFormReadsTheSameCellsAsTheLiveOne() {
        val live = fixtureBytes(OpenAqFixture.STAC_COLLECTION).decodeToString()
        val older = live.replace("\"cells_r5\":", "\"h3_res=5\":")
        check(older != live) { "the fixture changed shape" }
        assertEquals(DiscoverCollection.parse(live, root).cells, DiscoverCollection.parse(older, root).cells)
    }

    @Test
    fun theLiveAssetLayoutListsEveryCellsResolutionAndNothingElse() {
        val cells = (1..9).joinToString(",") { """"cells_r$it":{"href":"./cells/h3_res=$it/data.parquet","type":"$PARQUET","roles":["data"]}""" }
        val others = """
            "annual":{"href":"./annual.parquet","type":"$PARQUET","roles":["data"]},
            "daily":{"href":"./daily.parquet","type":"$PARQUET","roles":["data"]},
            "hourly":{"href":"./hourly.parquet","type":"$PARQUET","roles":["data"]},
            "manifest":{"href":"./manifest.json","type":"application/json","roles":["metadata"]},
            "stations":{"href":"./stations.parquet","type":"$PARQUET","roles":["data","geoparquet"]}
        """.trimIndent()
        val c = DiscoverCollection.parse(collection("$others,$cells"), root)
        assertEquals((1..9).associateWith { "$root/cells/h3_res=$it/data.parquet" }, c.cells)
        assertEquals(5, c.resolutionNear(5))
        // Res 1, 8 and 9 are listed but the map draws 2 to 7 only.
        assertEquals(ViewportCover.MAX_RES, c.resolutionNear(9))
        assertEquals(ViewportCover.MIN_RES, c.resolutionNear(1))
    }

    @Test
    fun anyOtherKeyFallsBackToTheHrefSegmentOfAParquetAsset() {
        val c = DiscoverCollection.parse(
            collection(
                """
                "r4":{"href":"./cells/h3_res=4/data.parquet","type":"$PARQUET"},
                "r5":{"href":"./cells/h3_res=5/data.parquet?v=2#x","type":"$PARQUET"},
                "preview":{"href":"./cells/h3_res=6/preview.png","type":"image/png"},
                "untyped":{"href":"./cells/h3_res=7/data.parquet"},
                "daily":{"href":"./daily.parquet","type":"$PARQUET"},
                "nested":{"href":"./h3_res=3/cells/h3_res=3/data.parquet","type":"$PARQUET"}
                """.trimIndent(),
            ),
            root,
        )
        assertEquals(mapOf(4 to "$root/cells/h3_res=4/data.parquet", 5 to "$root/cells/h3_res=5/data.parquet?v=2#x"), c.cells)
    }

    @Test
    fun anUnknownKeyABadResolutionOrAConflictingHrefIsDroppedAlone() {
        val bad = listOf(
            "cells", "cells_r", "cells_rx", "cells_r5a", "cells_r-1", "cells_r+5", "cells_r05", "cells_r16", "cells_r100",
            "h3_res=", "h3_res=x", "h3_res=16", "h3_res= 5", "CELLS_R5", "thumbnail",
        )
        for (key in bad) {
            val c = DiscoverCollection.parse(collection(""""$key":{"href":"./cells/r.parquet","type":"$PARQUET"},${assets(3)}"""), root)
            assertEquals(mapOf(3 to "$root/cells/h3_res=3/data.parquet"), c.cells, key)
        }
        val c = DiscoverCollection.parse(
            collection(
                """
                "cells_r5":{"href":"./cells/h3_res=6/data.parquet"},
                "h3_res=4":{"href":"./cells/h3_res=x/data.parquet"},
                "cells_r2":{"href":"./cells/h3_res=2/h3_res=2/data.parquet"},
                "r16":{"href":"./cells/h3_res=16/data.parquet","type":"$PARQUET"},
                "r0":{"href":"./cells/h3_res=0/data.parquet","type":"$PARQUET"},
                "cells_r15":{"href":"./cells/h3_res=15/data.parquet"},
                "cells_r7":{"href":"https://example.test/mirror/r7.parquet"}
                """.trimIndent(),
            ),
            root,
        )
        assertEquals(
            mapOf(0 to "$root/cells/h3_res=0/data.parquet", 15 to "$root/cells/h3_res=15/data.parquet", 7 to "https://example.test/mirror/r7.parquet"),
            c.cells,
        )
    }

    @Test
    fun aResolutionListedTwiceIsAmbiguousAndDropped() {
        val c = DiscoverCollection.parse(
            collection(
                """
                "cells_r5":{"href":"./cells/h3_res=5/data.parquet"},
                "h3_res=5":{"href":"./cells/h3_res=5/other.parquet"},
                "cells_r6":{"href":"./cells/h3_res=6/data.parquet"},
                "copy":{"href":"./copy/h3_res=6/data.parquet","type":"$PARQUET"},
                "cells_r4":{"href":"./cells/h3_res=4/data.parquet"},
                "h3_res=4":{"href":"../escape/h3_res=4/data.parquet"},
                "cells_r7":{"href":"./cells/h3_res=7/data.parquet"}
                """.trimIndent(),
            ),
            root,
        )
        // An unsafe second listing still makes its resolution ambiguous, so 4 is dropped too.
        assertEquals(mapOf(7 to "$root/cells/h3_res=7/data.parquet"), c.cells)
    }

    @Test
    fun describeTakesTheTitleAndScaleOfAListedColumn() {
        val c = DiscoverCollection.parse(fixtureBytes(OpenAqFixture.STAC_COLLECTION).decodeToString(), root)
        val (soil, co2) = c.describe(listOf(FeedProperty("soil_moisture", "soil_moisture", "m³/m³", "Soil"), FeedProperty("co2", "CO2", "ppm", "Air")))
        assertEquals("Soil moisture", soil.label)
        assertNull(soil.scale)
        // The Collection does not list CO2, so its label and property are the dictionary's and the bundled ones.
        assertEquals(FeedProperty("co2", "CO2", "ppm", "Air", property = DiscoverCollection.BUNDLED.property("co2")), co2)
    }

    private val pm25 = FeedProperty("pm25", "PM2.5", "µg/m³", "Air")

    /** A Collection whose `table:columns` are [columns], with [extra] top level members. */
    private fun withColumns(columns: String, extra: String = "") =
        DiscoverCollection.parse("""{"type":"Collection","id":"c",$extra"item_assets":{"data":{"table:columns":[$columns]}}}""", root)

    @Test
    fun aColumnTheCollectionDoesNotListTakesTheBundledPropertyAndScale() {
        val live = DiscoverCollection.parse(fixtureBytes(OpenAqFixture.LIVE_COLLECTION).decodeToString(), root)
        // Listing another column, or only the count of this one, says nothing about its mean.
        val others = withColumns("""{"name":"soil__mean"},{"name":"pm25__n"}""")
        for (c in listOf(live, others)) {
            val shown = c.describe(listOf(pm25)).single()
            assertEquals(DiscoverCollection.BUNDLED.scale("pm25"), shown.scale)
            assertEquals(DiscoverCollection.BUNDLED.property("pm25"), shown.property)
            assertEquals("PM2.5", shown.label)
            // A metric the bundled Collection gives no scale, and one it does not know, stay neutral.
            val (co2, radon) = c.describe(listOf(FeedProperty("co2", "CO2", "ppm", "Air"), FeedProperty("radon", "Radon", "Bq/m³", "Air")))
            assertNull(co2.scale)
            assertEquals(FeedProperty("radon", "Radon", "Bq/m³", "Air"), radon)
        }
    }

    @Test
    fun aListedColumnIsThePublishersWordEvenWithoutAScale() {
        // No scale, an explicit null and a scale nobody has all stay without one.
        for (scale in listOf("", ""","opensensor:scale":null""", ""","opensensor:scale":"nobody-has-it"""")) {
            val shown = withColumns("""{"name":"pm25__mean"$scale}""").describe(listOf(pm25)).single()
            assertNull(shown.scale, scale)
            assertNull(shown.property, scale)
        }
        val broken = withColumns(
            """{"name":"pm25__mean","opensensor:scale":"own"}""",
            extra = """"opensensor:scales":{"own":{"source":"https://example.test/s","steps":[{"upper":"high"}]}},""",
        )
        assertNull(broken.describe(listOf(pm25)).single().scale)
        val own = withColumns(
            """{"name":"pm25__mean","opensensor:property":"urn:example:own","opensensor:scale":"own"}""",
            extra = """"opensensor:scales":{"own":{"source":"https://example.test/s","steps":[{"upper":5,"label":{"en":"a"}},{"upper":null,"label":{"en":"b"}}]}},""",
        ).describe(listOf(pm25)).single()
        assertEquals("https://example.test/s", own.scale?.source)
        assertEquals("urn:example:own", own.property)
    }

    @Test
    fun aBundledScaleNeedsTheUnitOfItsEdges() {
        val live = DiscoverCollection.parse(fixtureBytes(OpenAqFixture.LIVE_COLLECTION).decodeToString(), root)
        for (c in listOf(live, DiscoverCollection.BUNDLED)) {
            // The registry writes the UCUM code, the feed its symbol. Both name one unit.
            for (unit in listOf("µg/m³", "ug/m3")) assertNotNull(c.describe(listOf(pm25.copy(unit = unit))).single().scale, unit)
            for (unit in listOf("mg/m³", "ppm", "particles/cm³", "")) assertNull(c.describe(listOf(pm25.copy(unit = unit))).single().scale, unit)
        }
    }

    @Test
    fun hrefsResolveAgainstTheRootAndUnsafeOnesAreSkipped() {
        val c = DiscoverCollection.parse(
            collection(
                """
                "h3_res=4":{"href":"./cells/h3_res=4/data.parquet"},
                "h3_res=5":{"href":"cells/h3_res=5/data.parquet"},
                "h3_res=6":{"href":"https://example.test/mirror/r6.parquet"},
                "h3_res=7":{"href":"../other/r7.parquet"},
                "h3_res=8":{"href":"/abs/r8.parquet"},
                "h3_res=9":{"href":"file:///etc/r9.parquet"},
                "thumbnail":{"href":"thumb.png"},
                "h3_res=x":{"href":"cells/x.parquet"}
                """.trimIndent(),
            ),
            "$root///",
        )
        assertEquals(
            mapOf(
                4 to "$root/cells/h3_res=4/data.parquet",
                5 to "$root/cells/h3_res=5/data.parquet",
                6 to "https://example.test/mirror/r6.parquet",
            ),
            c.cells,
        )
    }

    @Test
    fun anAbsoluteHrefMustBeHttpsOnTheRootHostAndAnyOtherIsDroppedAlone() {
        val c = DiscoverCollection.parse(
            collection(
                """
                "h3_res=2":{"href":"http://example.test/discover/r2.parquet"},
                "h3_res=3":{"href":"https://evil.test/r3.parquet"},
                "h3_res=4":{"href":"https://127.0.0.1/r4.parquet"},
                "h3_res=5":{"href":"https://example.test@evil.test/r5.parquet"},
                "h3_res=6":{"href":"https://example.test.evil.test/r6.parquet"},
                "h3_res=7":{"href":"https://EXAMPLE.test/discover/r7.parquet"},
                "h3_res=8":{"href":"./cells/h3_res=8/data.parquet"},
                "h3_res=9":{"href":"javascript:alert(1)"}
                """.trimIndent(),
            ),
            root,
        )
        assertEquals(
            mapOf(7 to "https://EXAMPLE.test/discover/r7.parquet", 8 to "$root/cells/h3_res=8/data.parquet"),
            c.cells,
        )
        // A root that is not https accepts no absolute href, only relative ones.
        val cleartext = DiscoverCollection.parse(
            collection(
                """"h3_res=4":{"href":"https://u@evil.test/x"},"h3_res=5":{"href":"http://example.test/r5.parquet"},"h3_res=6":{"href":"cells/r6.parquet"}""",
            ),
            "http://example.test",
        )
        assertEquals(mapOf(6 to "http://example.test/cells/r6.parquet"), cleartext.cells)
    }

    @Test
    fun noIntervalEndMeansNoDay() {
        val c = DiscoverCollection.parse("""{"type":"Collection","id":"d","extent":{"temporal":{"interval":[["2026-10-02T00:00:00Z",null]]}}}""", root)
        assertNull(c.asOf)
        assertNull(c.generation)
        assertEquals(emptyMap(), c.cells)
    }

    @Test
    fun anythingButACollectionIsRefused() {
        assertFailsWith<IllegalArgumentException> { DiscoverCollection.parse("""{"type":"Feature","id":"d"}""", root) }
        assertFailsWith<IllegalArgumentException> { DiscoverCollection.parse("""{"type":"Collection","id":"d","assets":{"h3_res=5":{}}}""", root) }
        assertFailsWith<IllegalArgumentException> { DiscoverCollection.parse("not json", root) }
    }

    private fun assets(vararg res: Int) = res.joinToString(",") { """"h3_res=$it":{"href":"cells/h3_res=$it/data.parquet"}""" }

    @Test
    fun aZoomReadsTheNearestListedResolutionAndEightBreaksTies() {
        val all = DiscoverCollection.parse(collection(assets(3, 5, 7)), root)
        assertEquals(5, all.resolutionNear(5))
        assertEquals(7, all.resolutionNear(7))
        assertEquals(3, all.resolutionNear(2))

        val gap = DiscoverCollection.parse(collection(assets(3, 7)), root)
        // 5 is as near 3 as 7, so the one nearer the default resolution 8 wins the tie.
        assertEquals(7, gap.resolutionNear(5))
        assertEquals(7, gap.resolutionNear(6))
        assertEquals(3, gap.resolutionNear(4))

        // A resolution the map cannot draw is never chosen.
        val far = DiscoverCollection.parse(collection(assets(1, 6, 9)), root)
        assertEquals(6, far.resolutionNear(5))
        assertEquals(6, far.resolutionNear(2))
        assertNull(DiscoverCollection.parse(collection(assets(9)), root).resolutionNear(5))
        assertNull(DiscoverCollection.parse(collection(""), root).resolutionNear(5))
    }

    /** The fixture with [scale] as the soil property's scale. */
    private fun withSoilScale(scale: String, before: String = ""): DiscoverCollection {
        val fixture = fixtureBytes(OpenAqFixture.STAC_COLLECTION).decodeToString()
        val json = fixture.replace("\"opensensor:scales\": {", "\"opensensor:scales\":{$before\"soil-bad\":$scale,")
            .replace("\"name\": \"soil_moisture__mean\"", "\"name\":\"soil_moisture__mean\",\"opensensor:scale\":\"soil-bad\"")
        check(json.contains("\"soil-bad\":{") && json.contains("\"opensensor:scale\":\"soil-bad\"")) { "the fixture changed shape" }
        return DiscoverCollection.parse(json, root)
    }

    private fun soilScale(uppers: List<String>, guideline: String = "null") =
        """{"source":"https://example.test/soil","unit":"m³/m³","guideline":$guideline,"steps":[""" +
            uppers.joinToString(",") { """{"upper":$it,"label":{"en":"s$it"}}""" } + "]}"

    @Test
    fun aScaleThatDoesNotParseIsDroppedAloneAndItsPropertyGoesNeutral() {
        val c = withSoilScale("""{"source":"https://example.test/soil","steps":[{"upper":"high"}]}""")
        assertNull(c.scale("soil_moisture"))
        assertEquals("Soil moisture", c.title("soil_moisture"))
        assertEquals(WhoGuidelines.URL, c.scale("pm25")?.source)
        assertEquals(mapOf(5 to "$root/cells/h3_res=5/data.parquet"), c.cells)
    }

    @Test
    fun aScaleTooLongOrTooLargeIsDroppedAloneAndItsPropertyGoesNeutral() {
        val twelve = (1..StepScale.MAX_STEPS - 1).map { "$it" } + "null"
        assertEquals(StepScale.MAX_STEPS, withSoilScale(soilScale(twelve)).scale("soil_moisture")?.steps?.size)
        val thousands = (1..5000).map { "$it" } + "null"
        val huge = listOf("1", "1e300", "null")
        val hugeGuideline = soilScale(listOf("1", "2", "null"), guideline = "1e12")
        for (bad in listOf(soilScale(thousands), soilScale(huge), hugeGuideline, soilScale(emptyList()))) {
            val c = withSoilScale(bad)
            assertNull(c.scale("soil_moisture"), bad.take(80))
            assertEquals(WhoGuidelines.URL, c.scale("pm25")?.source)
        }
    }

    /** The fixture with [fillers] valid scales listed before the soil property's own. */
    private fun withScalesBeforeSoil(fillers: Int): DiscoverCollection {
        val fill = (1..fillers).joinToString("") { "\"fill-$it\":${soilScale(listOf("1", "null"))}," }
        return withSoilScale(soilScale(listOf("1", "null")), before = fill)
    }

    @Test
    fun onlyTheFirstSixtyFourScalesAreReadAndManyStayFast() {
        assertEquals(2, withScalesBeforeSoil(DiscoverCollection.MAX_SCALES - 1).scale("soil_moisture")?.steps?.size)
        assertNull(withScalesBeforeSoil(DiscoverCollection.MAX_SCALES).scale("soil_moisture"))
        // Checked once each from one parsed tree, 5,000 scales parse at once. One full parse per
        // scale took minutes.
        val took = measureTime { assertNull(withScalesBeforeSoil(5000).scale("soil_moisture")) }
        assertTrue(took < 5.seconds, "5,000 scales took $took")
    }

    @Test
    fun theBundledScalesMatchTheWhoGuidelinesStepForStep() {
        for ((id, who) in listOf("pm25" to WhoGuidelines.PM25, "pm10" to WhoGuidelines.PM10)) {
            val steps = StepScale.of(id, DiscoverCollection.BUNDLED.scale(id)!!)!!
            assertEquals(who, steps.who, id)
            assertEquals(who.edges, steps.edges, id)
            assertEquals(who.guideline, steps.guideline, id)
            assertEquals(WhoStep.entries.map { it.color }, steps.colors, id)
            for (step in WhoStep.entries) {
                assertEquals(step.darkFill, steps.darkFill(step.ordinal), "$id $step")
                assertEquals(who.rangeOf(step), steps.rangeOf(step.ordinal), "$id $step")
                // Every value in the step lands on the same index.
                val (low, high) = who.rangeOf(step)
                val probe = high ?: (low!! + 1.0)
                assertEquals(who.stepOf(probe)?.ordinal, steps.stepOf(probe), "$id $probe")
            }
        }
        assertNull(DiscoverCollection.BUNDLED.scale("co2"))
        assertNull(DiscoverCollection.BUNDLED.title("pm25"))
    }

    @Test
    fun aColumnTiedToAPropertyCarriesItIntoTheDescribedFeed() {
        val collection = DiscoverCollection.parse(
            """{"type":"Collection","id":"c","item_assets":{"data":{"table:columns":[
              {"name":"soil__mean","opensensor:property":"urn:example:soil"},{"name":"lux__mean"}]}}}""",
            "https://example.org/",
        )
        assertEquals("urn:example:soil", collection.property("soil"))
        assertNull(collection.property("lux"))
        val described = collection.describe(
            listOf(FeedProperty("soil", "Soil", "%", "Soil"), FeedProperty("lux", "Light", "lx", "Weather")),
        )
        assertEquals(listOf("urn:example:soil", null), described.map { it.property })
        assertNotNull(DiscoverCollection.BUNDLED.property("pm25"))
    }
}
