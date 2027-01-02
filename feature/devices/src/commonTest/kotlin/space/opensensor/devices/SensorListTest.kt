package space.opensensor.devices

import kotlin.test.Test
import kotlin.test.assertEquals

/** My devices has one row for each sensor, and it stands still while the page is open. */
class SensorListTest {
    private fun near(id: String, rssi: Int, flags: Int? = null) = NearbySensor(id, name = id, rssi = rssi, advertFlags = flags)

    private fun known(id: String, seen: Long) = KnownSensor(id, name = id, thing = null, lastSeenMs = seen, hasWifiAccess = false)

    private fun list(
        nearby: List<NearbySensor> = emptyList(),
        known: List<KnownSensor> = emptyList(),
        active: List<ActiveLink> = emptyList(),
        setup: Set<String> = emptySet(),
    ) = DeviceListMerge.merge(nearby, known, wifi = emptyList(), active = active, archive = emptyMap(), setup = setup)

    private fun List<ListedSensor>.ids() = map { it.id }

    @Test
    fun aSensorHasOneRowAlsoWhenItIsConnectedAndNear() {
        val link = ActiveLink("b", "b", LinkPhase.CONNECTED)
        val both = list(nearby = listOf(near("B", -40)), known = listOf(known("a", 2), known("B", 1)), active = listOf(link))
        assertEquals(listOf("B", "a"), both.added().ids(), "the saved id, so the row stays the same one")
        assertEquals(-40, both.added().first().row.rssi)
        assertEquals(LinkPhase.CONNECTED, both.added().first().link?.phase)
        assertEquals(emptyList(), both.notAdded())
    }

    /** On the iPhone a Wi-Fi session has an id of its own, and both links can be open at once. */
    @Test
    fun aSensorOnWifiHasOneRowInThePlaceOfTheSavedOne() {
        val saved = listOf(known("a", 2), known("b", 1)).map { it.copy(thing = "st-" + it.id) }
        val wifi = ActiveLink("wifi:OS-1a2b", "OS-1a2b", LinkPhase.CONNECTED, thing = "st-b")
        val own = StandingOrder()
        assertEquals(listOf("a", "b"), own.arrange(list(known = saved).added()).ids())
        val rows = own.arrange(list(known = saved, active = listOf(wifi)).added())
        assertEquals(listOf("a", "b"), rows.ids())
        assertEquals(wifi, rows.last().link)

        val bluetooth = ActiveLink("b", "b", LinkPhase.CONNECTED)
        assertEquals(listOf("b", "a"), list(known = saved, active = listOf(bluetooth, wifi)).added().ids())
        assertEquals(bluetooth, list(known = saved, active = listOf(bluetooth, wifi)).added().first().link)
        val syncing = wifi.copy(collecting = true)
        assertEquals(syncing, list(known = saved, active = listOf(bluetooth, syncing)).added().first().link)
        assertEquals(3, list(known = saved, active = listOf(wifi.copy(thing = null))).added().size, "nothing says whose it is")
    }

    @Test
    fun aLinkToASensorInNoListHasARowToo() {
        val row = list(active = listOf(ActiveLink("x", "x", LinkPhase.CONNECTING))).added().single()
        assertEquals("x" to "x", row.id to row.link?.id)
        assertEquals(false, row.row.known)
    }

    @Test
    fun aNewSensorThatPairsStaysInItsPlace() {
        val seen = list(nearby = listOf(near("n", -50), near("m", -60)), active = listOf(ActiveLink("M", "m", LinkPhase.PAIRING)))
        assertEquals(emptyList(), seen.added())
        assertEquals(listOf("n", "m"), seen.notAdded().ids())
        assertEquals(LinkPhase.PAIRING, seen.notAdded().last().link?.phase)
    }

    @Test
    fun rowsStandStillWhenSignalsAndLinksChangeAndNewOnesJoinAtTheEnd() {
        val own = StandingOrder()
        val saved = listOf(known("a", 3), known("b", 2), known("c", 1))
        assertEquals(listOf("a", "b", "c"), own.arrange(list(known = saved).added()).ids())
        val later = list(nearby = listOf(near("c", -40)), known = saved + known("d", 9), active = listOf(ActiveLink("b", "b", LinkPhase.CONNECTED)))
        assertEquals(listOf("a", "b", "c", "d"), own.arrange(later.added()).ids())

        val strangers = StandingOrder()
        fun near(vararg rows: NearbySensor) = strangers.arrange(list(nearby = rows.toList()).notAdded()).ids()
        assertEquals(listOf("x", "y"), near(near("y", -70), near("x", -60)))
        assertEquals(listOf("x", "y", "z"), near(near("z", -30), near("y", -40), near("x", -90)))
        // A new search starts with an empty list and hears them in another order.
        assertEquals(listOf("y"), near(near("y", -40)))
        assertEquals(listOf("x", "y", "z"), near(near("z", -30), near("y", -40), near("x", -90)))
    }

    @Test
    fun aRowSaysSetUpAlreadyOnlyWhenTheSensorDoes() {
        fun row(flags: Int?, setup: Set<String> = emptySet()) = list(nearby = listOf(near("n", -50, flags)), setup = setup).nearby.single()
        assertEquals(true, row(flags = 0).setUp)
        assertEquals(false, row(flags = null).setUp, "an advert without flags says nothing")
        assertEquals(false, row(flags = 64, setup = setOf("n")).setUp)
        assertEquals(false, row(flags = 0, setup = setOf("n")).setUp, "its page 1 is newer")
    }
}
