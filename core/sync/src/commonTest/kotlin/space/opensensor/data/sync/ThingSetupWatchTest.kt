package space.opensensor.data.sync

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import space.opensensor.data.protocol.Advertisement
import space.opensensor.data.protocol.DeviceConfig
import kotlin.test.Test
import kotlin.test.assertEquals

class ThingSetupWatchTest {
    private val cell = "8828308281fffff"

    private fun page(json: String) = DeviceConfig.parse(json)

    private val unset = page("""{"location":{"cell":"","resolution":8},"thing":{"mobility":"fixed"}}""")
    private val done = page("""{"location":{"cell":"$cell","resolution":8},"thing":{"mobility":"fixed","setup":0}}""")

    @Test
    fun `an advert with bit 6 needs setup`() {
        val needs = ThingSetupWatch.decide(listOf(SetupSighting("AA", Advertisement.FLAG_SETUP, 10)), emptyList())
        assertEquals(listOf("AA"), needs)
    }

    @Test
    fun `an advert without the flag and no page claims nothing`() {
        val needs = ThingSetupWatch.decide(listOf(SetupSighting("AA", 0, 10), SetupSighting("BB", null, 10)), emptyList())
        assertEquals(emptyList(), needs)
    }

    @Test
    fun `page 1 decides for an advert without the flag`() {
        val needs = ThingSetupWatch.decide(listOf(SetupSighting("AA", 0, 10)), listOf(ThingSetupWatch.Page("aa", unset, 5)))
        assertEquals(listOf("AA"), needs)
    }

    @Test
    fun `an advert older than the page read does not undo it`() {
        val sightings = listOf(SetupSighting("AA", Advertisement.FLAG_SETUP, 10))
        assertEquals(emptyList(), ThingSetupWatch.decide(sightings, listOf(ThingSetupWatch.Page("AA", done, 10))))
        assertEquals(emptyList(), ThingSetupWatch.decide(listOf(SetupSighting("AA", Advertisement.FLAG_SETUP, null)), listOf(ThingSetupWatch.Page("AA", done, 10))))
    }

    @Test
    fun `an advert newer than the page read counts`() {
        val needs = ThingSetupWatch.decide(listOf(SetupSighting("AA", Advertisement.FLAG_SETUP, 11)), listOf(ThingSetupWatch.Page("AA", done, 10)))
        assertEquals(listOf("AA"), needs)
    }

    @Test
    fun `an advert that says set up undoes an older page read`() {
        // Another phone finished the setup after this phone read page 1.
        val asking = page("""{"location":{"cell":"","resolution":8},"thing":{"mobility":"fixed","setup":1}}""")
        assertEquals(emptyList(), ThingSetupWatch.decide(listOf(SetupSighting("AA", 0, 11)), listOf(ThingSetupWatch.Page("AA", asking, 10))))
        assertEquals(1, ThingSetupWatch.decide(listOf(SetupSighting("AA", 0, 9)), listOf(ThingSetupWatch.Page("AA", asking, 10))).size)
        assertEquals(1, ThingSetupWatch.decide(listOf(SetupSighting("AA", null, 11)), listOf(ThingSetupWatch.Page("AA", asking, 10))).size)
    }

    @Test
    fun `a page read alone counts for a sensor not in the scan`() {
        val needs = ThingSetupWatch.decide(emptyList(), listOf(ThingSetupWatch.Page("CC", unset, 1), ThingSetupWatch.Page("DD", done, 1)))
        assertEquals(listOf("CC"), needs)
    }

    @Test
    fun `sighted sensors keep their order and come first`() {
        val sightings = listOf(SetupSighting("BB", Advertisement.FLAG_SETUP, 1), SetupSighting("AA", Advertisement.FLAG_SETUP, 1), SetupSighting("bb", Advertisement.FLAG_SETUP, 1))
        val needs = ThingSetupWatch.decide(sightings, listOf(ThingSetupWatch.Page("CC", unset, 1)))
        assertEquals(listOf("BB", "AA", "CC"), needs)
    }

    @Test
    fun `a page read that says done clears the need and the session end forgets it`() = runTest {
        val watch = ThingSetupWatch()
        val scan = MutableStateFlow(listOf(SetupSighting("AA", Advertisement.FLAG_SETUP, 5)))
        watch.pageRead("AA", done, 6)
        assertEquals(emptyList(), watch.needs(scan).first())
        watch.endSession(4)
        assertEquals(listOf("AA"), watch.needs(scan).first())
    }

    @Test
    fun `a sighting kept from the last session claims nothing until heard again`() = runTest {
        val watch = ThingSetupWatch()
        val scan = MutableStateFlow(listOf(SetupSighting("AA", Advertisement.FLAG_SETUP, 5)))
        watch.endSession(5)
        assertEquals(emptyList(), watch.needs(scan).first())
        scan.value = listOf(SetupSighting("AA", Advertisement.FLAG_SETUP, 6))
        assertEquals(listOf("AA"), watch.needs(scan).first())
    }

    @Test
    fun `a sighting with no heard time claims nothing after a session end`() = runTest {
        val watch = ThingSetupWatch()
        val scan = MutableStateFlow(listOf(SetupSighting("AA", Advertisement.FLAG_SETUP, null)))
        assertEquals(listOf("AA"), watch.needs(scan).first())
        watch.endSession(5)
        assertEquals(emptyList(), watch.needs(scan).first())
    }
}
