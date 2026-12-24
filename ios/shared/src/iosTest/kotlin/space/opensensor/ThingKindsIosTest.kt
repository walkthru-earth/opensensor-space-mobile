package space.opensensor

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.stringWithContentsOfFile
import platform.posix.getenv
import space.opensensor.data.history.MetricCatalog
import space.opensensor.data.history.Metrics
import space.opensensor.family.air.AirFamily
import space.opensensor.publicfeed.DiscoverCollection
import space.opensensor.thing.OpenSensorBoardKind
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame

class ThingKindsIosTest {
    // Starts from an empty catalog and no bundled scales, so only launchThingKinds can fill them.
    init {
        Metrics.install(emptyList())
        DiscoverCollection.installBundled(emptyList())
    }

    // iosThingKinds is a cached lazy, so a later test in this process would keep the empty catalog.
    @AfterTest
    fun restoreAirFamily() {
        AirFamily.install()
    }

    @Test
    fun theAppListsTheBoardKindOnce() {
        launchThingKinds()
        val kinds = iosThingKinds
        assertEquals(1, kinds.size)
        assertEquals(OpenSensorBoardKind, kinds[OpenSensorBoardKind.id])
        launchThingKinds()
        assertSame(kinds, iosThingKinds)
        assertNotNull(MetricCatalog.shared.byId(AirFamily.PM25_CORRECTED_ID))
        assertNotNull(DiscoverCollection.BUNDLED.scale("pm25"))
    }

    /** AppServices makes its properties in order, so the launch comes before every other call into Kotlin. */
    @OptIn(ExperimentalForeignApi::class)
    @Test
    fun appServicesLaunchesTheFamiliesFirst() {
        val path = "${requireNotNull(getenv("OPENSENSOR_IOS_DIR")?.toKString())}/App/AppDelegate.swift"
        val swift = requireNotNull(NSString.stringWithContentsOfFile(path, NSUTF8StringEncoding, null)) { "no file at $path" }
        val properties = swift.substringAfter("final class AppServices {").substringBefore("func ")
        assertEquals("ThingKindsIosKt.launchThingKinds(", Regex("""\w+Kt\.\w+\(""").find(properties)?.value)
    }
}
