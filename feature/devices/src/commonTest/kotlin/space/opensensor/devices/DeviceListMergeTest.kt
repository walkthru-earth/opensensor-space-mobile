package space.opensensor.devices

import space.opensensor.data.DeviceContinuityPolicy
import space.opensensor.data.DeviceMessage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DeviceListMergeTest {
    private val a = KnownSensor("A", "Kitchen", "st-a", lastSeenMs = 100, hasWifiAccess = true)
    private val b = KnownSensor("B", "Balcony", "st-b", lastSeenMs = 300, hasWifiAccess = false)
    private val c = KnownSensor("C", null, null, lastSeenMs = null, hasWifiAccess = false)

    @Test
    fun nearbySortsBySignalAndMatchesKnownById() {
        val list = DeviceListMerge.merge(
            nearby = listOf(NearbySensor("X", "New", -80), NearbySensor("A", null, -50, bonded = true)),
            known = listOf(a),
            wifi = emptyList(),
            active = emptyList(),
            archive = emptyMap(),
        )
        assertEquals(listOf("A", "X"), list.nearby.map { it.id })
        val rowA = list.nearby.first()
        assertTrue(rowA.known)
        assertTrue(rowA.bonded)
        assertEquals("Kitchen", rowA.name, "the known name fills a nameless advertisement")
        assertEquals("st-a", rowA.thing)
        assertFalse(list.nearby[1].known)
        assertTrue(list.known.isEmpty(), "a nearby known sensor is listed once")
        assertEquals(1, list.knownCount)
    }

    @Test
    fun knownNotNearbySortsByLastSeenWithUnknownLast() {
        val list = DeviceListMerge.merge(emptyList(), listOf(a, c, b), emptyList(), emptyList(), emptyMap())
        assertEquals(listOf("B", "A", "C"), list.known.map { it.id })
        assertTrue(list.known.all { it.known && !it.nearby })
        assertEquals(3, list.knownCount)
    }

    /** Sync for several sensors leaves out one that has an open link, so the count of its button does too. */
    @Test
    fun theSensorsToSyncLeaveOutTheOneWithAnOpenLink() {
        fun list(vararg links: ActiveLink) = DeviceListMerge.merge(emptyList(), listOf(a, b, c), emptyList(), links.toList(), emptyMap())
        assertEquals(3, list().syncCount)
        assertEquals(2, list(ActiveLink("a", "Kitchen", LinkPhase.CONNECTED)).syncCount)
        assertEquals(3, list(ActiveLink("A", "Kitchen", LinkPhase.FAILED)).syncCount)
        assertEquals(3, list(ActiveLink("X", "New", LinkPhase.CONNECTED)).syncCount)
        val wifi = ActiveLink("wifi:OS-1a2b", "OS-1a2b", LinkPhase.CONNECTED, thing = "st-a")
        assertEquals(2, list(wifi).syncCount, "a Wi-Fi session has its own id, so its thing says which sensor it is")
        assertEquals(3, list(wifi.copy(thing = null)).syncCount, "a sensor without a thing is not taken for it")
    }

    @Test
    fun wifiTagsKnownThingsAndListsTheRestOnTheirOwn() {
        val list = DeviceListMerge.merge(
            nearby = emptyList(),
            known = listOf(a, b),
            wifi = listOf(WifiSensor("aq-a", "st-a"), WifiSensor("aq-b", "st-b"), WifiSensor("aq-z", "st-z"), WifiSensor("aq-n", null)),
            active = emptyList(),
            archive = emptyMap(),
        )
        assertEquals(WifiTag.WITH_ACCESS, list.known.first { it.id == "A" }.wifi)
        assertEquals(WifiTag.NO_ACCESS, list.known.first { it.id == "B" }.wifi)
        assertEquals(listOf("aq-n", "aq-z"), list.wifiOnly.map { it.name })
    }

    @Test
    fun aKnownSensorSavedWithoutANameShowsItsWifiNameAndNeverPassesItOn() {
        val unnamed = KnownSensor("D", null, "st-d", lastSeenMs = null, hasWifiAccess = true)
        val wifi = listOf(WifiSensor("OS-1a2b", "st-d"), WifiSensor("OS-3c4d", "st-a"))
        val away = DeviceListMerge.merge(emptyList(), listOf(a, unnamed, c), wifi, emptyList(), emptyMap())
        val row = away.known.first { it.id == "D" }
        assertEquals("OS-1a2b", row.ownName)
        assertNull(row.name, "a name from the Wi-Fi goes to no action")
        val kitchen = away.known.first { it.id == "A" }
        assertEquals("Kitchen", kitchen.ownName, "a saved name wins")
        assertNull(kitchen.wifiName)
        assertNull(away.known.first { it.id == "C" }.ownName, "no thing, so no Wi-Fi name is its own")
        val near = DeviceListMerge.merge(listOf(NearbySensor("D", null, -60)), listOf(unnamed), wifi, emptyList(), emptyMap()).nearby.single()
        assertEquals("OS-1a2b", near.ownName)
        assertNull(near.name)
        val heard = DeviceListMerge.merge(listOf(NearbySensor("D", "OS-9f9f", -60)), listOf(unnamed), wifi, emptyList(), emptyMap()).nearby.single()
        assertEquals("OS-9f9f", heard.ownName, "the Bluetooth name wins")
    }

    @Test
    fun aNicknameIsShownAndTheSensorKeepsItsOwnNameForTheActions() {
        val called = mapOf("a" to "Bedroom", "b" to "Roof", "c" to "Garden")
        val list = DeviceListMerge.merge(
            nearby = listOf(NearbySensor("B", "OS-1a2b", -60)),
            known = listOf(a, b, c),
            wifi = emptyList(),
            active = listOf(ActiveLink("C", "OS-3c4d", LinkPhase.CONNECTED)),
            archive = emptyMap(),
            nicknames = called,
        )
        val away = list.known.first { it.id == "A" }
        assertEquals("Bedroom" to "Kitchen", away.nickname to away.name, "connect saves the name it gets, so it gets the one of the sensor")
        val near = list.nearby.single()
        assertEquals("Roof" to "OS-1a2b", near.nickname to near.ownName)
        val linked = list.active.single()
        assertEquals("Garden" to "OS-3c4d", linked.nickname to linked.name)
        assertNull(DeviceListMerge.merge(emptyList(), listOf(a), emptyList(), emptyList(), emptyMap()).known.single().nickname)
    }

    @Test
    fun aKnownSensorOffTheWifiHasNoTag() {
        val list = DeviceListMerge.merge(emptyList(), listOf(a), listOf(WifiSensor("aq-z", "st-z")), emptyList(), emptyMap())
        assertNull(list.known.single().wifi)
    }

    @Test
    fun archiveIsKeyedByThing() {
        val glance = ArchiveGlance(files = 4, lastSyncedMs = 1, lastDataUtcNs = 2)
        val list = DeviceListMerge.merge(listOf(NearbySensor("A", "Kitchen", -60)), listOf(a, c), emptyList(), emptyList(), mapOf("st-a" to glance))
        assertEquals(glance, list.nearby.single().archive)
        assertNull(list.known.single().archive, "no thing, no archive")
    }

    @Test
    fun activeLinksAreKeptOnceAndDoNotHideRows() {
        val link = ActiveLink("A", "Kitchen", LinkPhase.CONNECTED)
        val list = DeviceListMerge.merge(emptyList(), listOf(a), emptyList(), listOf(link, link), emptyMap())
        assertEquals(listOf(link), list.active)
        assertEquals(listOf("A"), list.known.map { it.id })
    }

    /** As after a pairing the owner cancelled. The sensor is in range, or only known, and has no link. */
    @Test
    fun aSensorWhoseConnectionFailedIsNotConnected() {
        val refused = DeviceMessage.IdentityRejected(DeviceContinuityPolicy.Reason.HARDWARE_CHANGED)
        val failed = listOf(ActiveLink("x", "New", LinkPhase.FAILED), ActiveLink("B", "Balcony", LinkPhase.FAILED, failure = refused))
        val open = LinkPhase.entries.filter { it != LinkPhase.FAILED }.map { ActiveLink(it.name, null, it) }
        val list = DeviceListMerge.merge(listOf(NearbySensor("X", "New", -80), NearbySensor("A", null, -50)), listOf(a, b, c), emptyList(), failed + open, emptyMap())
        assertEquals(open, list.active, "only a sensor with a link, or one that opens, counts as connected")
        assertEquals(listOf("A" to false, "X" to true), list.nearby.map { it.id to it.failed })
        assertEquals(listOf("B" to true, "C" to false), list.known.map { it.id to it.failed })
        assertEquals(listOf(null, null), list.nearby.map { it.failure })
        assertEquals(listOf(refused, null), list.known.map { it.failure }, "the row says why when that is known")
    }

    @Test
    fun emptyInputsGiveAnEmptyList() {
        assertTrue(DeviceListMerge.merge(emptyList(), emptyList(), emptyList(), emptyList(), emptyMap()).isEmpty)
    }

    @Test
    fun setupMarksNearbyAndKnownRowsCaseInsensitively() {
        val list = DeviceListMerge.merge(
            nearby = listOf(NearbySensor("X", "New", -80), NearbySensor("A", null, -50)),
            known = listOf(a, b),
            wifi = emptyList(),
            active = emptyList(),
            archive = emptyMap(),
            setup = setOf("x", "b"),
        )
        assertEquals(listOf("A" to false, "X" to true), list.nearby.map { it.id to it.needsSetup })
        assertEquals(listOf(true), list.known.map { it.needsSetup })
    }
}
