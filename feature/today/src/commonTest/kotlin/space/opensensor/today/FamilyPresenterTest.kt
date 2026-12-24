package space.opensensor.today

import space.opensensor.data.protocol.DeviceInfo
import space.opensensor.data.protocol.LiveSample
import space.opensensor.family.air.AirFamily
import space.opensensor.model.BundledCatalog
import space.opensensor.model.Capability
import space.opensensor.model.LaunchCheck
import space.opensensor.settings.DetailLevel
import space.opensensor.today.TodayCard.BOARD
import space.opensensor.today.TodayCard.CLOCK
import space.opensensor.today.TodayCard.DEVICE_INFO
import space.opensensor.today.TodayCard.ENVIRONMENT
import space.opensensor.today.TodayCard.METRICS
import space.opensensor.today.TodayCard.NOW
import space.opensensor.today.TodayCard.PARTICLES
import space.opensensor.today.TodayCard.READINGS
import space.opensensor.today.TodayCard.SENSORS
import space.opensensor.today.TodayCard.SMART_SYNC
import space.opensensor.today.TodayCard.STORAGE
import space.opensensor.today.TodayCard.TODAY_SO_FAR
import space.opensensor.units.UnitFormatter
import space.opensensor.units.UnitSystem
import space.opensensor.units.formatFixed
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class FamilyPresenterTest {
    init {
        installAir()
    }

    private val soilSample = LiveSample.parse("""{"sm":0.31,"st":18.5,"pct":80}""")

    private fun state(info: DeviceInfo?, live: LiveSample?, level: DetailLevel) = TodayUiState(TodaySnapshot(info = info, live = live), level)

    private fun soil(level: DetailLevel) = TodayUiState(TodaySnapshot(info = SoilFixture.info, live = soilSample), level, SoilFixture.capabilities())

    @Test
    fun theCapabilityPicksTheFamilyAndNoFamilyIsGeneric() {
        assertSame(GenericPresenter, HeroRegistry.presenterFor(emptySet()))
        assertSame(AirPresenter, HeroRegistry.presenterFor(setOf(AirFamily.PARTICLES)))
    }

    @Test
    fun aThingOfTwoFamiliesGetsTheHeroOfTheFirst() {
        val second = Capability("second")
        val both = setOf(second, AirFamily.PARTICLES)
        val other = FamilyUi(AirFamily, second, GenericPresenter)
        try {
            HeroRegistry.install(listOf(AirUi, other))
            assertSame(AirPresenter, HeroRegistry.presenterFor(both))
            HeroRegistry.install(listOf(other, AirUi))
            assertSame(GenericPresenter, HeroRegistry.presenterFor(both))
        } finally {
            installAir()
        }
    }

    @Test
    fun aHeroBeforeLaunchFailsInTestsAndIsGenericInARelease() {
        try {
            HeroRegistry.installed = null
            assertFailsWith<IllegalStateException> { state(null, null, DetailLevel.SIMPLE) }
            LaunchCheck.strict = false
            assertSame(GenericPresenter, state(null, null, DetailLevel.SIMPLE).presenter)
        } finally {
            LaunchCheck.strict = true
            installAir()
        }
    }

    /** Pinned on the code that still had a bundled profile per board, so every board keeps its screen. */
    @Test
    fun everyBundledBoardKeepsItsAirScreen() {
        val measuring = LiveSample.parse("""{"st":4,"sen":4,"sps":4,"lst":3}""")
        val boards = mapOf(
            "cores3-telemetry-v7" to listOf(NOW, TODAY_SO_FAR, SMART_SYNC, READINGS, PARTICLES),
            "waveshare-sim7670g-telemetry-v8" to listOf(NOW, TODAY_SO_FAR, ENVIRONMENT, SMART_SYNC, READINGS, PARTICLES, SENSORS),
            "crowpanel-epaper-telemetry-v2" to listOf(NOW, TODAY_SO_FAR, ENVIRONMENT, SMART_SYNC, READINGS, METRICS),
            "waveshare-epaper-397-telemetry-v2" to listOf(NOW, TODAY_SO_FAR, ENVIRONMENT, SMART_SYNC, READINGS, METRICS),
        )
        assertEquals(boards.keys, BundledCatalog.templates.map { it.id }.toSet())
        for (template in BundledCatalog.templates) {
            val info = DeviceInfo(proto = 3, schema = template.id, dict = template.dict)
            assertSame(AirPresenter, state(info, null, DetailLevel.SIMPLE).presenter, template.id)
            assertEquals(boards.getValue(template.id) + listOf(BOARD, STORAGE, DEVICE_INFO), state(info, measuring, DetailLevel.DETAILED).cards, template.id)
        }
    }

    @Test
    fun aSoilBoardShowsSoilCards() {
        val simple = soil(DetailLevel.SIMPLE)
        assertSame(GenericPresenter, simple.presenter)
        assertEquals(LiveSupport.READY, simple.liveSupport)
        assertEquals(listOf(NOW, TODAY_SO_FAR, SMART_SYNC), simple.cards)
        assertEquals(listOf(NOW, TODAY_SO_FAR, SMART_SYNC, METRICS, BOARD, STORAGE, DEVICE_INFO), soil(DetailLevel.DETAILED).cards)
        assertEquals(listOf(NOW, TODAY_SO_FAR, SMART_SYNC, CLOCK, METRICS, BOARD, STORAGE, DEVICE_INFO), soil(DetailLevel.DEVELOPER).cards)
    }

    @Test
    fun aServedBoardShowsLive() = SoilFixture.served {
        // A verified template is enough for LIVE, with labels, decimals and units from the template.
        val state = state(SoilFixture.info, soilSample, DetailLevel.DETAILED)
        assertEquals(LiveSupport.READY, state.liveSupport)
        assertEquals(SoilFixture.MOISTURE, state.capabilities.thing?.primary?.name)
        assertEquals(0.31, state.reading?.value(SoilFixture.MOISTURE))
        assertTrue(METRICS in state.cards)
    }

    @Test
    fun theSoilHeroIsMoistureAndTheMetricsCardTheRest() {
        val thing = SoilFixture.capabilities().thing!!
        assertEquals(SoilFixture.MOISTURE, heroColumn(thing)?.name)
        // The battery goes to the board card, never to the metrics list.
        assertEquals(listOf(SoilFixture.TEMPERATURE), otherReadings(thing).map { it.name })
    }

    @Test
    fun theSoilBoardCardShowsItsBatteryButNoTemperature() {
        val state = soil(DetailLevel.DETAILED)
        assertEquals("battery_percent", state.power.battery?.name)
        // Soil temperature is a measurement, so the metrics card shows it, not the board card.
        assertFalse(state.presenter.boardTemperature(state))
    }

    @Test
    fun soilReadingsFormatAtTheirDecimals() {
        val thing = SoilFixture.capabilities().thing!!
        val moisture = heroColumn(thing)!!
        val reading = SoilFixture.capabilities().reading(soilSample)
        val units = UnitFormatter(UnitSystem.METRIC)
        assertEquals(0.31, reading?.value(moisture.name))
        assertEquals(null, formatReading(null, moisture, units))
        assertEquals(formatFixed(0.31, 2), formatReading(0.31, moisture, units), "a float without a decimals hint shows two")
    }
}
