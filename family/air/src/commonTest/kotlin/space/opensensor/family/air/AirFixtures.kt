package space.opensensor.family.air

import space.opensensor.data.history.DeviceCapabilities
import space.opensensor.data.protocol.DeviceInfo
import space.opensensor.data.protocol.LiveReading
import space.opensensor.data.protocol.LiveSample
import space.opensensor.publicfeed.DiscoverCollection
import space.opensensor.publicfeed.FeedProperty

/** INFO and LIVE readings over the bundled air boards, with the air family installed, for tests. */
internal object LiveFixtures {
    init {
        AirFamily.install()
    }

    val waveshareDict = "af5cb12e6541840adcf96908b8c48766f564d10306617aa93329a6cb86492b1c"
    val cores3Dict = "66a8ddb5c75809db24018273705fbe1a53899818fcebce878d7846e235c80fa6"
    val waveshare = DeviceInfo(proto = 3, schema = "waveshare-sim7670g-telemetry-v5", dict = waveshareDict)
    val cores3 = DeviceInfo(proto = 1, schema = "cores3-telemetry-v5", dict = cores3Dict)

    fun waveshare(json: String): LiveReading? = DeviceCapabilities.from(waveshare).reading(LiveSample.parse(json))

    fun cores3(json: String): LiveReading? = DeviceCapabilities.from(cores3).reading(LiveSample.parse(json))
}

/** Feed properties as a feed describes them, PM with the air family's scales, the rest neutral. */
internal object TestProperties {
    init {
        AirFamily.install()
    }

    private fun described(p: FeedProperty) = DiscoverCollection.BUNDLED.describe(listOf(p)).single()

    val PM25 = described(FeedProperty("pm25", "PM2.5", "µg/m³", "Air"))
    val CO2 = FeedProperty("co2", "CO2", "ppm", "Air")
}
