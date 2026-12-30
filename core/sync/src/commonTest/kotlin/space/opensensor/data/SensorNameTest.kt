package space.opensensor.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The name a board gives itself, its prefix and the last four digits of its hardware id. */
class SensorNameTest {
    private val old = "0123456789ab"
    private val new = "aabbccddeeff"

    private fun repinned(saved: String?, held: String?) = SensorName.afterReflash(saved, held, previousDevice = old, device = new)

    @Test
    fun aNameIsOfADeviceOnlyInTheFormOfTheContract() {
        assertTrue(SensorName.isOf("OS-eeff", new))
        assertTrue(SensorName.isOf("OS-EEFF", new), "upper and lower case are the same")
        assertTrue(SensorName.isOf("OS-eeff", new.uppercase()))
        assertFalse(SensorName.isOf("OS-89ab", new))
        assertFalse(SensorName.isOf("eeff", new), "no prefix")
        assertFalse(SensorName.isOf("Kitchen eeff", new), "a space is in no prefix")
        assertFalse(SensorName.isOf("Balcony-eeff", new), "longer than a board makes it")
        assertFalse(SensorName.isOf(null, new))
        assertFalse(SensorName.isOf("OS-eeff", null))
        assertFalse(SensorName.isOf("OS-d", "d"), "not a hardware id")
    }

    @Test
    fun aSavedNameOfTheNewIdStaysWhateverTheLinkHolds() {
        assertEquals("OS-eeff", repinned("OS-eeff", "OS-89ab"))
        assertEquals("OS-EEFF", repinned("OS-EEFF", "OS-eeff"))
    }

    @Test
    fun theNameOfTheLinkReplacesAnOldOneOnlyWhenItIsOfTheNewId() {
        assertEquals("XY-eeff", repinned("OS-89ab", "XY-eeff"))
        // Older than the last id this phone saw.
        assertEquals("OS-eeff", repinned("OS-1234", "OS-eeff"))
        assertEquals("OS-1234", repinned("OS-1234", "OS-89ab"))
    }

    @Test
    fun anOldNameGetsTheDigitsOfTheNewIdWithoutAScan() {
        assertEquals("OS-eeff", repinned("OS-89ab", "OS-89ab"))
        assertEquals("OS-eeff", repinned("OS-89AB", null))
    }

    @Test
    fun aNameOfAnotherFormNeverChanges() {
        assertEquals("Kitchen", repinned("Kitchen", "OS-eeff"))
        assertEquals("My room 89ab", repinned("My room 89ab", "OS-eeff"))
    }

    @Test
    fun theLinkFillsAMissingName() {
        assertEquals("OS-eeff", repinned(null, "OS-eeff"))
        assertEquals("Kitchen", repinned(null, "Kitchen"))
        assertNull(repinned(null, null))
    }

    @Test
    fun anOldNameDoesNotReplaceTheNameOfTheBoardOnALaterConnection() {
        assertEquals("OS-eeff", SensorName.onConnect("OS-eeff", "OS-89ab", new))
        assertEquals("OS-eeff", SensorName.onConnect("OS-89ab", "OS-eeff", new), "a wrong saved name is repaired")
        assertEquals("Porch", SensorName.onConnect("Kitchen", "Porch", new))
        assertEquals("Porch", SensorName.onConnect("OS-eeff", "Porch", new))
        assertEquals("OS-eeff", SensorName.onConnect("OS-eeff", null, new))
        assertEquals("OS-eeff", SensorName.onConnect("OS-eeff", " ", new))
        assertEquals("OS-89ab", SensorName.onConnect(null, "OS-89ab", new))
    }
}
