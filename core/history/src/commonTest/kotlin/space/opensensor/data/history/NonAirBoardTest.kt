package space.opensensor.data.history

import space.opensensor.data.protocol.DeviceInfo
import space.opensensor.data.protocol.LiveSample
import space.opensensor.family.air.AirFamily
import space.opensensor.family.air.showsAirCards
import space.opensensor.model.Basis
import space.opensensor.model.BoardTemplate
import space.opensensor.model.Capability
import space.opensensor.model.Datastream
import space.opensensor.model.Derivation
import space.opensensor.model.DerivedMetric
import space.opensensor.model.LaunchCheck
import space.opensensor.model.LocalizedText
import space.opensensor.model.Role
import space.opensensor.model.RowCheck
import space.opensensor.model.RowFormula
import space.opensensor.model.SensorFamily
import space.opensensor.model.TemplateKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** A board with no PM columns builds metrics, a catalog and capabilities without any air metric. */
class NonAirBoardTest {
    init {
        Metrics.install(emptyList())
    }

    private val probe = BoardTemplate(
        key = TemplateKey("cd".repeat(32), desc = "ef".repeat(32)),
        id = "soil-probe-v1",
        schema = "soil-probe-v1",
        title = null,
        keywords = emptyList(),
        instruments = emptyList(),
        defaultSampleIntervalS = 60.0,
        protoMin = 1,
        primaryDatetime = UtcColumns.EVENT_NS,
        datastreams = listOf(
            Datastream(UtcColumns.EVENT_NS, "int64", Role("auxiliaryInformation")),
            Datastream("soil_temperature_c", "float", Role.PHYSICAL_MEASUREMENT, unit = "Cel", liveKey = "st"),
            Datastream("soil_moisture_percent", "float", Role.PHYSICAL_MEASUREMENT, unit = "%", liveKey = "sm"),
        ),
        liveKeys = mapOf("soil_temperature_c" to "st", "soil_moisture_percent" to "sm"),
        dictionaryHref = null,
    )

    @Test
    fun `a template without PM columns gets its own metrics and no derived one`() {
        val metrics = Metrics.of(probe)
        assertEquals(listOf("soil_temperature_c", "soil_moisture_percent"), metrics.map { it.id })
        assertTrue(metrics.none { it.derived || it.healthScale != null || it.basis != null })
    }

    /** A soil family provider with a temperature compensated view of the stored moisture, named [id]. */
    private fun soilProvider(id: String = "soil_moisture_compensated") = SensorFamily { template ->
        val moisture = template.datastream("soil_moisture_percent") ?: return@SensorFamily emptyList()
        val view = moisture.copy(name = id, liveKey = null, derived = Derivation(listOf("soil_moisture_percent", "soil_temperature_c"), "test-compensation"))
        listOf(DerivedMetric(view, label = LocalizedText.of("Soil moisture compensated"), formula = RowFormula { m, _ -> m }, viewOf = "soil_moisture_percent"))
    }

    @Test
    fun `a non air view is raw or corrected on its own property`() {
        val metrics = Metrics.of(probe, families = listOf(soilProvider()))
        val view = metrics.single { it.derived }
        val stored = metrics.single { it.id == "soil_moisture_percent" }
        assertEquals(Basis.CORRECTED, view.basis)
        assertEquals(Basis.RAW, stored.basis)
        assertEquals("soil_moisture_percent", view.property)
        assertEquals("soil_moisture_percent", stored.property)
    }

    /** A family with one row check, under [named] or the default key, that judges [column]. */
    private fun checks(rules: String, column: String, named: String = rules) = object : SensorFamily {
        override fun derive(template: BoardTemplate) = emptyList<DerivedMetric>()

        override fun rowChecks(template: BoardTemplate): List<RowCheck> = listOf(if (named == rules) Check(rules, column) else NamedCheck(rules, column, named))
    }

    private class NamedCheck(rules: String, column: String, override val key: String) : RowCheck by Check(rules, column)

    private class Check(override val id: String, column: String) : RowCheck {
        override val columns = listOf(column)
        override val judged = setOf(column)

        override fun flags(timeMs: LongArray, values: List<DoubleArray>) = IntArray(timeMs.size)
    }

    @Test
    fun `a board whose column has the id of a derived metric keeps the derived one`() {
        val metrics = Metrics.of(probe, families = listOf(soilProvider("soil_temperature_c")))
        assertEquals(listOf("soil_temperature_c", "soil_moisture_percent"), metrics.map { it.id })
        assertTrue(metrics.first().derived)
    }

    @Test
    fun `where two families claim one metric of a board the first keeps it`() {
        assertEquals(1, Metrics.of(probe, families = listOf(soilProvider(), soilProvider())).count { it.derived })
        val views = Metrics.of(probe, families = listOf(soilProvider("a"), soilProvider("b"))).filter { it.derived }
        assertEquals(listOf("a"), views.map { it.id }, "one corrected view of a column")
    }

    @Test
    fun `families that clash on a bundled board fail at launch`() {
        fun clash(vararg families: SensorFamily) = assertFailsWith<IllegalArgumentException> { Metrics.requireNoClash(listOf(probe), families.toList()) }
        clash(soilProvider(), soilProvider())
        clash(soilProvider("a"), soilProvider("b"))
        clash(soilProvider("soil_temperature_c"))
        clash(checks("one", "soil_moisture_percent"), checks("two", "soil_moisture_percent"))
        clash(checks("one", "soil_moisture_percent", named = "a"), checks("two", "soil_temperature_c", named = "a"))
        Metrics.requireNoClash(listOf(probe), listOf(soilProvider(), checks("one", "soil_moisture_percent"), checks("two", "soil_temperature_c")))

        // One id from two families on two boards.
        val other = probe.copy(key = TemplateKey("ab".repeat(32), desc = "ef".repeat(32)), id = "other-probe")
        fun only(id: String) = SensorFamily { t -> if (t.id == id) soilProvider().derive(t) else emptyList() }
        assertFailsWith<IllegalArgumentException> { Metrics.requireNoClash(listOf(probe, other), listOf(only(probe.id), only(other.id))) }
    }

    @Test
    fun `a read before launch fails in tests and not in a release build`() {
        try {
            Metrics.installed = null
            assertFailsWith<IllegalStateException> { Metrics.families }
            LaunchCheck.strict = false
            assertEquals(emptyList(), Metrics.families)
        } finally {
            LaunchCheck.strict = true
            AirFamily.install()
        }
    }

    @Test
    fun `where two families check one column or share a key the first keeps it`() {
        fun keyOf(column: String, vararg families: SensorFamily) = Metrics.of(probe, families = families.toList()).single { it.id == column }.check?.key
        val first = checks("one", "soil_moisture_percent", named = "a")
        assertEquals("a", keyOf("soil_moisture_percent", first, checks("two", "soil_moisture_percent", named = "b")))
        assertEquals(null, keyOf("soil_temperature_c", first, checks("two", "soil_temperature_c", named = "a")))
        assertEquals("b", keyOf("soil_temperature_c", first, checks("two", "soil_temperature_c", named = "b")))
        // Checks that name no key never share one.
        assertEquals("two", keyOf("soil_temperature_c", checks("one", "soil_moisture_percent"), checks("two", "soil_temperature_c")))
    }

    @Test
    fun `installed providers build the catalog`() {
        try {
            Metrics.install(emptyList())
            assertTrue(MetricCatalog.shared.union.value.none { it.derived })
            assertEquals(null, MetricCatalog.shared.byId(AirFamily.PM25_CORRECTED_ID))
            AirFamily.install()
            assertNotNull(MetricCatalog.shared.byId(AirFamily.PM25_CORRECTED_ID))
        } finally {
            AirFamily.install()
        }
    }

    @Test
    fun `the catalog builds from a template without PM columns`() {
        val catalog = Metrics.catalogOf(listOf(probe))
        assertEquals(listOf("soil_temperature_c", "soil_moisture_percent"), catalog.map { it.id })
        assertEquals("soil_temperature_c", Metrics.defaultOf(catalog)?.id)
    }

    @Test
    fun `a served non air board reads LIVE without the particles capability`() {
        val caps = DeviceCapabilities.from(info, served = listOf(probe))
        assertNotNull(caps.thing)
        assertEquals(setOf(Capability.LIVE, Capability.CONFIG), caps.capabilities)
        val sample = LiveSample.parse("""{"st":14.5,"sm":31.0}""")
        assertFalse(caps.showsAirCards(sample))
        assertFalse(AirFamily.PARTICLES in caps.capabilities)
        assertEquals(14.5, caps.reading(sample)?.value("soil_temperature_c")!!, 0.0)
        assertEquals("soil_temperature_c", caps.temperature?.name)
    }

    @Test
    fun `a served board on protocol 1 still reads LIVE but cannot be configured`() {
        val caps = DeviceCapabilities.from(info.copy(proto = 1), served = listOf(probe))
        assertNotNull(caps.thing)
        assertEquals(setOf(Capability.LIVE), caps.capabilities)
        assertEquals(31.0, caps.reading(LiveSample.parse("""{"st":14.5,"sm":31.0}"""))?.value("soil_moisture_percent")!!, 0.0)
    }

    private val info get() = DeviceInfo(proto = 3, dict = probe.dict, desc = probe.key.desc?.take(TemplateKey.DESC_PREFIX_HEX))
}
