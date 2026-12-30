package space.opensensor.data.history

import space.opensensor.data.protocol.DeviceInfo
import space.opensensor.data.protocol.LiveSample
import space.opensensor.family.air.AirFamily
import space.opensensor.family.air.showsAirCards
import space.opensensor.model.Basis
import space.opensensor.model.BoardTemplate
import space.opensensor.model.BundledCatalog
import space.opensensor.model.Capability
import space.opensensor.model.Datastream
import space.opensensor.model.Derivation
import space.opensensor.model.DerivedMetric
import space.opensensor.model.LaunchCheck
import space.opensensor.model.LocalizedText
import space.opensensor.model.ObservedProperty
import space.opensensor.model.Role
import space.opensensor.model.RowCheck
import space.opensensor.model.RowValues
import space.opensensor.model.SensorFamily
import space.opensensor.model.TemplateKey
import space.opensensor.model.Thing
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

    /** A family that derives [id] in [unit] times [factorOn] the board where [on] gives it a source column, a view of it when [view]. */
    private class Deriver(
        private val id: String,
        private val label: String = id,
        private val unit: String = "%",
        private val view: Boolean = true,
        private val factorOn: (BoardTemplate) -> Int = { 1 },
        private val on: (BoardTemplate) -> Datastream?,
    ) : SensorFamily {
        override val derivedUnits = mapOf(id to "%")

        override fun derive(template: BoardTemplate): List<DerivedMetric> {
            val source = on(template) ?: return emptyList()
            val ds = source.copy(name = id, liveKey = null, unit = unit, derived = Derivation(listOf(source.name), "test"))
            return listOf(DerivedMetric(ds, label = LocalizedText.of(label), formula = { v, _ -> v * factorOn(template) }, viewOf = source.name.takeIf { view }))
        }
    }

    /** A soil family with a compensated view of the stored moisture, named [id]. */
    private fun soilProvider(id: String = "soil_moisture_compensated") = Deriver(id) { it.datastream("soil_moisture_percent") }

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
        override fun rowChecks(template: BoardTemplate): List<RowCheck> = listOf(if (named == rules) Check(rules, column) else NamedCheck(rules, column, named))
    }

    private class NamedCheck(rules: String, column: String, override val key: String) : RowCheck by Check(rules, column)

    private class Check(override val id: String, column: String) : RowCheck {
        override val columns = listOf(column)
        override val judged = setOf(column)

        override fun flags(timeMs: LongArray, values: List<RowValues>) = IntArray(timeMs.size)
    }

    private fun board(id: String, vararg columns: Datastream) =
        probe.copy(key = TemplateKey(id.first().code.toString(16).repeat(32), desc = id.first().code.toString(16).repeat(32)), id = id, datastreams = columns.toList(), liveKeys = emptyMap())

    private fun column(name: String, property: String? = null, unit: String = "%") =
        Datastream(name, "float", Role.PHYSICAL_MEASUREMENT, unit = unit, property = property?.let { ObservedProperty(it) })

    /**
     * Three boards the app does not bundle. Soil and noise both store `level`, a second noise board names
     * its column and corrects it otherwise, and the last stores a column with a derived id. Whatever the order they arrive
     * in, each board shows its own derivation and name, and the stored column is no metric.
     */
    @Test
    fun `what a board shows does not depend on the boards seen before it`() {
        fun of(property: String) = { t: BoardTemplate -> t.datastreams.firstOrNull { it.property?.id == property } }
        val families = listOf(
            Deriver("soil_adjusted", "Soil adjusted", view = false, factorOn = { 2 }, on = of("urn:soil")),
            Deriver("noise_adjusted", "Noise adjusted", view = false, factorOn = { if (it.id == "loud") 50 else 100 }, on = of("urn:noise")),
        )
        val soil = board("soil", column("level", "urn:soil"))
        val noise = board("noise", column("level", "urn:noise"))
        val loud = board("loud", column("loudness", "urn:noise"))
        val stores = board("board", column("noise_adjusted"), column("other"))
        val seen = permutations(listOf(soil, noise, loud, stores)).map { order ->
            Metrics.installed = families
            val catalog = MetricCatalog(emptyList()).apply { order.forEach(::adopt) }
            order.associate { t ->
                val picker = Metrics.pickerOrder(catalog.union.value, t).associateBy { it.id }
                t.id to FileTemplate(t, 0).bind(catalog.union.value).filterNotNull().associate { bound ->
                    val tiered = Metrics.of(t).firstOrNull { it.id == bound.id }?.let { catalog.tiered(it, t) }
                    assertEquals(bound.valueOf(10.0, null), tiered?.valueOf(10.0, null))
                    bound.id to "${picker.getValue(bound.id).label} ${bound.column} ${bound.valueOf(10.0, null)}"
                }
            }
        }
        assertEquals(24, seen.size)
        assertEquals(
            mapOf(
                "soil" to mapOf("level" to "level level 10.0", "soil_adjusted" to "Soil adjusted level 20.0"),
                "noise" to mapOf("level" to "level level 10.0", "noise_adjusted" to "Noise adjusted level 1000.0"),
                "loud" to mapOf("loudness" to "loudness loudness 10.0", "noise_adjusted" to "Noise adjusted loudness 500.0"),
                "board" to mapOf("other" to "other other 10.0"),
            ),
            seen.distinct().single(),
        )
    }

    private fun <T> permutations(list: List<T>): List<List<T>> =
        if (list.isEmpty()) listOf(emptyList()) else list.flatMap { head -> permutations(list - head).map { listOf(head) + it } }

    @Test
    fun `a metric or check a board does not get is named`() {
        fun left(vararg families: SensorFamily) = Metrics.leftOut(probe, families.toList())
        assertEquals(Metrics.LeftOut(emptyList(), emptyList()), left(soilProvider(), checks("one", "soil_moisture_percent")))
        assertEquals(listOf("soil_temperature_c"), left(soilProvider("soil_temperature_c")).metrics)
        val otherUnit = Deriver("wet", unit = "1") { it.datastream("soil_moisture_percent") }
        assertEquals(listOf("wet"), left(otherUnit).metrics)
        assertTrue(Metrics.of(probe, families = listOf(otherUnit)).none { it.derived })

        // The check that did not run leaves its column without one, so nothing says its rows were judged.
        val both = listOf(checks("one", "soil_moisture_percent", named = "a"), checks("two", "soil_temperature_c", named = "a"))
        assertEquals(listOf("two"), left(*both.toTypedArray()).checks)
        assertEquals(null, Metrics.of(probe, families = both).single { it.id == "soil_temperature_c" }.check)
    }

    @Test
    fun `of two corrected views of one column a served board gets the first`() {
        val families = listOf(soilProvider("a"), soilProvider("b"), Deriver("c", view = false) { it.datastream("soil_moisture_percent") })
        assertEquals(listOf("a", "c"), Metrics.of(probe, families = families).filter { it.derived }.map { it.id })
        assertEquals(listOf("b"), Metrics.leftOut(probe, families).metrics)
        assertEquals(listOf("a@1", "c@1"), Metrics.derivedMarks(probe, families))
        // A board that lacks the first view gets the second, and its metric in the union gives the probe no values.
        val other = board("other", column("moisture", "urn:other"))
        val onOther = Deriver("b") { t -> t.datastream("soil_moisture_percent") ?: t.datastream("moisture") }
        try {
            Metrics.installed = listOf(soilProvider("a"), onOther)
            val union = Metrics.catalogOf(listOf(other, probe))
            assertEquals(setOf("a", "b"), union.filter { it.derived }.mapTo(HashSet()) { it.id })
            assertEquals(listOf("a"), FileTemplate(probe, 0).bind(union).filterNotNull().filter { it.derived }.map { it.id })
            assertEquals(listOf("b"), FileTemplate(other, 0).bind(union).filterNotNull().filter { it.derived }.map { it.id })
        } finally {
            Metrics.installed = emptyList()
        }
    }

    @Test
    fun `a family that throws on a board costs only its own part`() {
        val good = soilProvider()
        val throws = object : SensorFamily {
            override fun derive(template: BoardTemplate): List<DerivedMetric> = error("derive")
            override fun rowChecks(template: BoardTemplate): List<RowCheck> = error("checks")
            override fun capabilitiesOf(thing: Thing): Set<Capability> = error("capabilities")
        }
        val with = listOf(throws, good)
        assertEquals(Metrics.of(probe, families = listOf(good)).map { it.id }, Metrics.of(probe, families = with).map { it.id })
        assertEquals(Metrics.derivedMarks(probe, listOf(good)), Metrics.derivedMarks(probe, with))
        assertEquals(emptyList(), Metrics.checksOf(probe, with))
        assertEquals(Metrics.LeftOut(emptyList(), emptyList()), Metrics.leftOut(probe, with))
        Metrics.requireNoClash(listOf(probe), with)
        val thing = checkNotNull(BundledCatalog.thing("thing-a", BundledCatalog.templates.first().dict))
        assertEquals(DeviceCapabilities.capabilitiesOf(thing, 3, emptyList()), DeviceCapabilities.capabilitiesOf(thing, 3, with))
    }

    @Test
    fun `a stored column that loses its metric to a declared id changes the signature of its days`() {
        assertEquals(listOf("a@1"), Metrics.derivedMarks(probe, listOf(soilProvider("a"))))
        assertEquals(listOf("-soil_temperature_c"), Metrics.derivedMarks(probe, listOf(Deriver("soil_temperature_c") { null })))
        assertEquals(emptyList(), Metrics.derivedMarks(probe, listOf(Deriver("a") { null })))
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

        // One id from two families fails even when no bundled board has it.
        clash(Deriver("a") { null }, Deriver("a") { null })
    }

    @Test
    fun `a read before launch fails in tests and not in a release build`() {
        val before = LaunchCheck.strict
        try {
            Metrics.installed = null
            LaunchCheck.strict = true
            assertFailsWith<IllegalStateException> { Metrics.families }
            LaunchCheck.strict = false
            assertEquals(emptyList(), Metrics.families)
        } finally {
            LaunchCheck.strict = before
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
