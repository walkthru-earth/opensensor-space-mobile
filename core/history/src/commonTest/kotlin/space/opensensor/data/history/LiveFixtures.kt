package space.opensensor.data.history

import space.opensensor.data.protocol.DeviceInfo
import space.opensensor.data.protocol.LiveReading
import space.opensensor.data.protocol.LiveSample
import space.opensensor.family.air.AirFamily

/** INFO and LIVE readings over the bundled air boards, with the air family installed, for tests. */
internal object LiveFixtures {
    init {
        AirFamily.install()
    }

    val waveshareDict = "af5cb12e6541840adcf96908b8c48766f564d10306617aa93329a6cb86492b1c"
    val cores3Dict = "66a8ddb5c75809db24018273705fbe1a53899818fcebce878d7846e235c80fa6"
    val waveshare = DeviceInfo(proto = 3, schema = "waveshare-sim7670g-telemetry-v8", dict = waveshareDict)
    val cores3 = DeviceInfo(proto = 1, schema = "cores3-telemetry-v7", dict = cores3Dict)

    fun waveshare(json: String): LiveReading? = DeviceCapabilities.from(waveshare).reading(LiveSample.parse(json))

    fun cores3(json: String): LiveReading? = DeviceCapabilities.from(cores3).reading(LiveSample.parse(json))

    fun waveshare(values: Map<String, Double?>): LiveReading? = DeviceCapabilities.from(waveshare).reading(LiveSample(values = values))
}
