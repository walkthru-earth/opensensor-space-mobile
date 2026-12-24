package space.opensensor.today

import space.opensensor.data.history.DeviceCapabilities
import space.opensensor.data.protocol.DeviceInfo
import space.opensensor.data.protocol.LiveSample
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BoardPowerTest {
    init {
        installAir()
    }

    private val waveshare = DeviceInfo(proto = 3, schema = "waveshare-sim7670g-telemetry-v5", dict = "af5cb12e6541840adcf96908b8c48766f564d10306617aa93329a6cb86492b1c")
    private val cores3 = DeviceInfo(proto = 1, schema = "cores3-telemetry-v5", dict = "66a8ddb5c75809db24018273705fbe1a53899818fcebce878d7846e235c80fa6")

    private fun stateOf(info: DeviceInfo, json: String): BatteryState? {
        val capabilities = DeviceCapabilities.from(info)
        return BoardPower.of(capabilities.thing).stateOf(capabilities.reading(LiveSample.parse(json)))
    }

    @Test
    fun waveshareReadsBstateFromItsTemplateClasses() {
        val power = BoardPower.of(DeviceCapabilities.from(waveshare).thing)
        assertEquals("battery_percent", power.battery?.name)
        assertEquals("battery_health_state", power.state?.name)
        assertEquals(BatteryState.Kind.LOW, stateOf(waveshare, """{"bstate":3}""")?.kind)
        val external = stateOf(waveshare, """{"bstate":1}""")
        assertEquals(BatteryState.Kind.EXTERNAL_POWER, external?.kind)
        assertTrue(external!!.charging)
        assertFalse(stateOf(waveshare, """{"bstate":2}""")!!.charging)
    }

    /** A Waveshare gauge has no cap and can report more than a full battery. */
    @Test
    fun aGaugeAboveFullShowsAHundred() {
        assertEquals("100", batteryPercentText(119.6))
        assertEquals("88", batteryPercentText(87.5))
        assertEquals("0", batteryPercentText(-1.0))
    }

    @Test
    fun aNodataClassOrAMissingValueShowsNoState() {
        assertNull(stateOf(waveshare, """{"bstate":0}"""))
        assertNull(stateOf(waveshare, """{"pct":50}"""))
    }

    @Test
    fun coreS3ReadsItsChargingStatus() {
        val power = BoardPower.of(DeviceCapabilities.from(cores3).thing)
        assertEquals("charging_status", power.state?.name)
        assertTrue(power.millivolts != null)
    }

    @Test
    fun coreS3MapsChgToChargingAndDischarging() {
        val charging = stateOf(cores3, """{"chg":1}""")
        assertEquals(BatteryState.Kind.CHARGING, charging?.kind)
        assertTrue(charging!!.charging)
        val discharging = stateOf(cores3, """{"chg":0}""")
        assertEquals(BatteryState.Kind.DISCHARGING, discharging?.kind)
        assertFalse(discharging!!.charging)
        assertNull(stateOf(cores3, """{"chg":2}"""), "nodata shows no state")
    }

    @Test
    fun anUnknownClassNameKeepsTheTemplateWord() {
        val state = BatteryState("trickle")
        assertEquals(BatteryState.Kind.OTHER, state.kind)
        assertEquals("trickle", state.name)
    }
}
