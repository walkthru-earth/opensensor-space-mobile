package space.opensensor.family.registry

import space.opensensor.data.history.DeviceCapabilities
import space.opensensor.data.history.MetricCatalog
import space.opensensor.data.history.Metrics
import space.opensensor.data.protocol.DeviceInfo
import space.opensensor.family.air.AirFamily
import space.opensensor.model.BoardTemplate
import space.opensensor.model.BundledCatalog
import space.opensensor.model.Capability
import space.opensensor.model.DerivedMetric
import space.opensensor.model.DiscoverColumn
import space.opensensor.model.SensorFamily
import space.opensensor.publicfeed.DiscoverCollection
import space.opensensor.settings.DetailLevel
import space.opensensor.thing.OpenSensorBoardKind
import space.opensensor.today.AirPresenter
import space.opensensor.today.AirUi
import space.opensensor.today.FamilyUi
import space.opensensor.today.GenericPresenter
import space.opensensor.today.TodaySnapshot
import space.opensensor.today.TodayUiState
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame

class AppFamiliesTest {
    @AfterTest
    fun restore() {
        AppFamilies.launch()
    }

    private fun soil() =
        TodayUiState(TodaySnapshot(info = SoilBoard.info, live = SoilBoard.live), DetailLevel.DETAILED, DeviceCapabilities.from(SoilBoard.info, served = listOf(SoilBoard.template)))

    @Test
    fun theAppShipsTheAirFamilyAndTheBoardKind() {
        val kinds = AppFamilies.launch()
        assertEquals(listOf(OpenSensorBoardKind), kinds.kinds)
        assertNotNull(MetricCatalog.shared.byId(AirFamily.PM25_CORRECTED_ID))
        assertNotNull(DiscoverCollection.BUNDLED.scale("pm25"))
        assertSame(GenericPresenter, soil().presenter)
    }

    @Test
    fun aSecondFamilyAddsAMetricADiscoverColumnAndAHero() {
        AppFamilies.launch(AppFamilies.FAMILIES + SoilUi)
        val wetness = Metrics.of(SoilBoard.template).single { it.id == SoilFamily.WETNESS }
        assertEquals(62.0, wetness.formula?.valueOf(0.31, null))
        assertEquals(listOf("Soil wetness", "رطوبة التربة"), listOf(wetness.label("en"), wetness.label("ar")))
        assertEquals("https://example.org/property/soil_moisture", DiscoverCollection.BUNDLED.property("soil_moisture"))
        assertSame(SoilPresenter, soil().presenter)

        // The air family is untouched.
        assertNotNull(MetricCatalog.shared.byId(AirFamily.PM25_CORRECTED_ID))
        assertNotNull(DiscoverCollection.BUNDLED.scale("pm25"))
        for (template in BundledCatalog.templates) {
            assertNull(Metrics.of(template).firstOrNull { it.id == SoilFamily.WETNESS }, template.id)
            val board = TodayUiState(TodaySnapshot(info = DeviceInfo(proto = 3, schema = template.id, dict = template.dict)))
            assertSame(AirPresenter, board.presenter, template.id)
        }
    }

    /** The core survives a family that throws, so a mistake on a bundled board has to show here. */
    @Test
    fun noShippedFamilyThrowsOnABundledBoard() {
        for (ui in AppFamilies.FAMILIES) {
            for (template in BundledCatalog.templates) {
                ui.family.derive(template)
                ui.family.rowChecks(template)
                ui.family.capabilitiesOf(assertNotNull(BundledCatalog.thing("thing-a", template.dict)))
            }
        }
    }

    /** A family that only repeats what [derived] and [columns] take from another one. */
    private fun copycat(derived: SensorFamily? = null, columns: List<DiscoverColumn> = emptyList(), capability: String = "copycat") = FamilyUi(
        object : SensorFamily {
            override val derivedUnits = derived?.derivedUnits.orEmpty()
            override fun derive(template: BoardTemplate): List<DerivedMetric> = derived?.derive(template).orEmpty()
            override val discoverColumns = columns
        },
        Capability(capability),
        GenericPresenter,
    )

    @Test
    fun twoFamiliesThatClaimOneMetricFailAtLaunch() {
        val error = assertFailsWith<IllegalArgumentException> { AppFamilies.launch(listOf(AirUi, copycat(derived = AirFamily))) }
        assertEquals("two families claim the metric ${AirFamily.PM25_CORRECTED_ID}", error.message)
    }

    @Test
    fun twoFamiliesThatClaimOneDiscoverColumnFailAtLaunch() {
        assertFailsWith<IllegalArgumentException> { AppFamilies.launch(listOf(AirUi, copycat(columns = listOf(DiscoverColumn("pm25", "other"))))) }
    }

    @Test
    fun twoFamiliesThatClaimOneHeroFailAtLaunch() {
        assertFailsWith<IllegalArgumentException> { AppFamilies.launch(listOf(AirUi, copycat(capability = AirFamily.PARTICLES.id))) }
    }
}
