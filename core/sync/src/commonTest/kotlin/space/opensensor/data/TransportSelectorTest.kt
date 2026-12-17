package space.opensensor.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TransportSelectorTest {
    @Test
    fun noStoredTokenMeansBluetooth() {
        assertNull(TransportSelector.lanPort(hasLanToken = false, advertisedPort = 47390, knownPort = 47390))
    }

    @Test
    fun advertisedPortWinsOverTheStoredOne() {
        assertEquals(47391, TransportSelector.lanPort(true, advertisedPort = 47391, knownPort = 47390))
    }

    @Test
    fun outOfRangeAdvertisedPortFallsBackToTheStoredOne() {
        assertEquals(47390, TransportSelector.lanPort(true, advertisedPort = 0, knownPort = 47390))
        assertEquals(47390, TransportSelector.lanPort(true, advertisedPort = 70_000, knownPort = 47390))
        assertNull(TransportSelector.lanPort(true, advertisedPort = 0, knownPort = null))
    }
}
