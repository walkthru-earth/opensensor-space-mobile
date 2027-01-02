package space.opensensor.ui.history

import org.junit.Assert.assertEquals
import org.junit.Test
import space.opensensor.data.local.database.KnownDevice
import space.opensensor.history.SensorName

/** What the History chips of Android call each sensor. */
class SensorChipNamesTest {
    private fun device(address: String, name: String?, thing: String?) = KnownDevice(address, name, thing, null, null, 1, 1)

    @Test
    fun theGivenNameWinsAndAnEarlierIdentityOfTheSensorSaysSo() {
        val devices = listOf(device("AA:01", "OS-0001", "st-new"), device("AA:02", "OS-0002", "st-2"), device("AA:03", null, null))
        val names = sensorNames(devices, "AA:01", listOf("st-old", "st-new"), mapOf("aa:01" to "Bedroom"))
        assertEquals(
            mapOf("st-old" to SensorName("Bedroom", earlier = true), "st-new" to SensorName("Bedroom"), "st-2" to SensorName("OS-0002")),
            names,
        )
    }
}
