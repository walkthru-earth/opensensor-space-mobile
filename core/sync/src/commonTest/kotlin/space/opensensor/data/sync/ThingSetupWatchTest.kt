package space.opensensor.data.sync

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import space.opensensor.data.protocol.Advertisement
import space.opensensor.data.protocol.DeviceConfig
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ThingSetupWatchTest {
    private val cell = "8828308281fffff"

    private fun page(json: String) = DeviceConfig.parse(json)

    private val unset = page("""{"location":{"cell":"","resolution":8},"thing":{"mobility":"fixed"}}""")
    private val done = page("""{"location":{"cell":"$cell","resolution":8},"thing":{"mobility":"fixed","setup":0}}""")

    @Test
    fun `an advert with bit 6 needs setup`() {
        val needs = ThingSetupWatch.decide(listOf(SetupSighting("AA", Advertisement.FLAG_SETUP, 10)), emptyList(), emptySet())
        assertEquals(listOf(SetupNeed("AA", opened = false)), needs)
    }

    @Test
    fun `an advert without the flag and no page claims nothing`() {
        val needs = ThingSetupWatch.decide(listOf(SetupSighting("AA", 0, 10), SetupSighting("BB", null, 10)), emptyList(), emptySet())
        assertEquals(emptyList(), needs)
    }

    @Test
    fun `page 1 decides for an advert without the flag`() {
        val needs = ThingSetupWatch.decide(listOf(SetupSighting("AA", 0, 10)), listOf(ThingSetupWatch.Page("aa", unset, 5)), emptySet())
        assertEquals(listOf(SetupNeed("AA", opened = false)), needs)
    }

    @Test
    fun `an advert older than the page read does not undo it`() {
        val sightings = listOf(SetupSighting("AA", Advertisement.FLAG_SETUP, 10))
        assertEquals(emptyList(), ThingSetupWatch.decide(sightings, listOf(ThingSetupWatch.Page("AA", done, 10)), emptySet()))
        assertEquals(emptyList(), ThingSetupWatch.decide(listOf(SetupSighting("AA", Advertisement.FLAG_SETUP, null)), listOf(ThingSetupWatch.Page("AA", done, 10)), emptySet()))
    }

    @Test
    fun `an advert newer than the page read counts`() {
        val needs = ThingSetupWatch.decide(listOf(SetupSighting("AA", Advertisement.FLAG_SETUP, 11)), listOf(ThingSetupWatch.Page("AA", done, 10)), emptySet())
        assertEquals(listOf(SetupNeed("AA", opened = false)), needs)
    }

    @Test
    fun `an advert that says set up undoes an older page read`() {
        // Another phone finished the setup after this phone read page 1.
        val asking = page("""{"location":{"cell":"","resolution":8},"thing":{"mobility":"fixed","setup":1}}""")
        assertEquals(emptyList(), ThingSetupWatch.decide(listOf(SetupSighting("AA", 0, 11)), listOf(ThingSetupWatch.Page("AA", asking, 10)), emptySet()))
        assertEquals(1, ThingSetupWatch.decide(listOf(SetupSighting("AA", 0, 9)), listOf(ThingSetupWatch.Page("AA", asking, 10)), emptySet()).size)
        assertEquals(1, ThingSetupWatch.decide(listOf(SetupSighting("AA", null, 11)), listOf(ThingSetupWatch.Page("AA", asking, 10)), emptySet()).size)
    }

    @Test
    fun `a page read alone counts for a sensor not in the scan`() {
        val needs = ThingSetupWatch.decide(emptyList(), listOf(ThingSetupWatch.Page("CC", unset, 1), ThingSetupWatch.Page("DD", done, 1)), emptySet())
        assertEquals(listOf(SetupNeed("CC", opened = false)), needs)
    }

    @Test
    fun `sighted sensors keep their order and come first`() {
        val sightings = listOf(SetupSighting("BB", Advertisement.FLAG_SETUP, 1), SetupSighting("AA", Advertisement.FLAG_SETUP, 1), SetupSighting("bb", Advertisement.FLAG_SETUP, 1))
        val needs = ThingSetupWatch.decide(sightings, listOf(ThingSetupWatch.Page("CC", unset, 1)), setOf("aa"))
        assertEquals(listOf(SetupNeed("BB", false), SetupNeed("AA", true), SetupNeed("CC", false)), needs)
    }

    @Test
    fun `opened spends the automatic open until the session ends`() = runTest {
        val watch = ThingSetupWatch()
        val scan = MutableStateFlow(listOf(SetupSighting("AA:BB", Advertisement.FLAG_SETUP, 5)))
        assertEquals(listOf(SetupNeed("AA:BB", false)), watch.needs(scan).first())
        watch.opened("aa:bb")
        assertEquals(listOf(SetupNeed("AA:BB", true)), watch.needs(scan).first())
        watch.endSession(4)
        assertEquals(listOf(SetupNeed("AA:BB", false)), watch.needs(scan).first())
    }

    @Test
    fun `a page read that says done clears the need and the session end forgets it`() = runTest {
        val watch = ThingSetupWatch()
        val scan = MutableStateFlow(listOf(SetupSighting("AA", Advertisement.FLAG_SETUP, 5)))
        watch.pageRead("AA", done, 6)
        assertEquals(emptyList(), watch.needs(scan).first())
        watch.endSession(4)
        assertEquals(listOf(SetupNeed("AA", false)), watch.needs(scan).first())
    }

    @Test
    fun `a sighting kept from the last session claims nothing until heard again`() = runTest {
        val watch = ThingSetupWatch()
        val scan = MutableStateFlow(listOf(SetupSighting("AA", Advertisement.FLAG_SETUP, 5)))
        watch.endSession(5)
        assertEquals(emptyList(), watch.needs(scan).first())
        scan.value = listOf(SetupSighting("AA", Advertisement.FLAG_SETUP, 6))
        assertEquals(listOf(SetupNeed("AA", false)), watch.needs(scan).first())
    }

    @Test
    fun `a sighting with no heard time claims nothing after a session end`() = runTest {
        val watch = ThingSetupWatch()
        val scan = MutableStateFlow(listOf(SetupSighting("AA", Advertisement.FLAG_SETUP, null)))
        assertEquals(listOf(SetupNeed("AA", false)), watch.needs(scan).first())
        watch.endSession(5)
        assertEquals(emptyList(), watch.needs(scan).first())
    }

    @Test
    fun `the wizard opens by itself once per session across all sensors`() = runTest {
        val watch = ThingSetupWatch()
        val scan = MutableStateFlow(listOf(SetupSighting("AA", Advertisement.FLAG_SETUP, 5), SetupSighting("BB", Advertisement.FLAG_SETUP, 5)))
        assertTrue(watch.claimAutoOpen("aa"))
        assertFalse(watch.claimAutoOpen("BB"), "a second sensor does not open again")
        assertFalse(watch.claimAutoOpen("AA"))
        assertEquals(listOf(SetupNeed("AA", true), SetupNeed("BB", false)), watch.needs(scan).first())

        // A tap on a resume entry spends that sensor only and leaves the automatic open alone.
        val tapped = ThingSetupWatch()
        tapped.opened("AA")
        assertTrue(tapped.claimAutoOpen("BB"))

        watch.endSession(4)
        assertTrue(watch.claimAutoOpen("BB"), "the next session opens again")
    }

    @Test
    fun `a wizard that shows spends the automatic open of its session`() = runTest {
        val watch = ThingSetupWatch()
        watch.shown()
        assertFalse(watch.claimAutoOpen("AA"), "going back from Add sensor opens no second one")
        watch.endSession(4)
        assertTrue(watch.claimAutoOpen("AA"))
    }

    private val asking = MutableStateFlow(listOf(SetupSighting("AA", Advertisement.FLAG_SETUP, 5), SetupSighting("BB", Advertisement.FLAG_SETUP, 5)))

    @Test
    fun `a dismissed sensor stays dismissed after the session ends and still needs setup`() = runTest {
        val watch = ThingSetupWatch(DismissedSetups(flowOf(emptySet()), backgroundScope) { _, _ -> })
        watch.offerClosed("aa")
        watch.endSession(4)
        val needs = watch.needs(asking).first { list -> list.any { !it.dismissed } }
        assertEquals(listOf(SetupNeed("AA", opened = false, dismissed = true), SetupNeed("BB", opened = false)), needs)
        watch.added("AA")
        assertEquals(listOf(false, false), watch.needs(asking).first { list -> list.none { it.dismissed } }.map { it.dismissed })
    }

    @Test
    fun `every sensor counts as dismissed until the stored list was read`() = runTest {
        val stored = MutableSharedFlow<Set<String>>(replay = 1)
        val watch = ThingSetupWatch(DismissedSetups(stored, backgroundScope) { _, _ -> })
        val seen = mutableListOf<List<Boolean>>()
        backgroundScope.launch { watch.needs(asking).collect { list -> seen += list.map { it.dismissed } } }
        runCurrent()
        assertEquals(listOf(true, true), seen.last())
        stored.emit(setOf("aa"))
        runCurrent()
        assertEquals(listOf(true, false), seen.last())
        assertTrue(seen.none { !it[0] }, "a dismissed sensor never reads as new")
    }

    @Test
    fun `a sheet closed before the stored list was read adds to it`() = runTest {
        val stored = MutableSharedFlow<Set<String>>(replay = 1)
        val dismissed = DismissedSetups(stored, backgroundScope) { _, _ -> }
        dismissed.set("BB", true)
        assertNull(dismissed.ids.first())
        stored.emit(setOf("aa"))
        assertEquals(setOf("aa", "bb"), dismissed.ids.first { it != null })
    }

    @Test
    fun `the newest choice for a sensor is the one saved last`() = runTest {
        val saved = mutableListOf<Pair<String, Boolean>>()
        val gate = CompletableDeferred<Unit>()
        val dismissed = DismissedSetups(flowOf(emptySet()), backgroundScope) { id, on ->
            gate.await()
            saved += id to on
        }
        dismissed.set("AA", true)
        runCurrent()
        dismissed.set("aa", false)
        gate.complete(Unit)
        runCurrent()
        assertEquals("aa" to false, saved.last())
    }

    @Test
    fun `a phone that cannot save keeps the choice until the app ends`() = runTest {
        val dismissed = DismissedSetups(flowOf(emptySet()), backgroundScope) { _, _ -> error("no space left") }
        dismissed.set("AA", true)
        runCurrent()
        assertEquals(setOf("aa"), dismissed.ids.first { it != null })
    }
}
