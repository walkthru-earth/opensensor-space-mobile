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

    val waveshareDict = "b872d333e2f680b18069dcb0c308d5595f62bf7146a4c7739317551f6ed0e5d8"
    val cores3Dict = "336d7e6c887e32ec5f6c8daf707883a3da584868dae01a9ce310f8745fe50309"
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
