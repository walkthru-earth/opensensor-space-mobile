package space.opensensor.today

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import org.jetbrains.compose.resources.stringResource
import space.opensensor.data.protocol.DeviceInfo
import space.opensensor.data.protocol.LiveSample
import space.opensensor.family.air.AirFamily
import space.opensensor.model.BundledCatalog
import space.opensensor.settings.DetailLevel
import space.opensensor.today.resources.Res
import space.opensensor.today.resources.sensor_absent
import kotlin.test.Test

/** The other sensors card names each sensor and shows no reading as [NO_VALUE], never as zero. */
@OptIn(ExperimentalTestApi::class)
class OtherSensorsRenderTest {
    init {
        AirFamily.install()
    }

    private var absent = ""

    private fun ComposeUiTest.show(live: String) {
        val template = BundledCatalog.templates.single { it.id == "waveshare-sim7670g-telemetry-v7" }
        val state = TodayUiState(TodaySnapshot(info = DeviceInfo(proto = 3, schema = template.id, dict = template.dict), live = LiveSample.parse(live)), DetailLevel.DETAILED)
        setContent {
            absent = stringResource(Res.string.sensor_absent)
            MaterialTheme { OtherSensorsCard(state) }
        }
    }

    private fun ComposeUiTest.count(text: String, n: Int, substring: Boolean = false) {
        onAllNodesWithText(text, substring = substring, useUnmergedTree = true).assertCountEquals(n)
    }

    @Test
    fun validSensorsShowTheirOwnValues() = runComposeUiTest {
        show("""{"pms":4,"pm25":5.5,"sen":4,"m1":3.1,"m25":7.2,"m4":7.9,"m10":8.4,"co2":612,"sps":4,"s25":9.3}""")
        count("SEN63C", 1)
        count("SPS30", 1)
        count("7.2 µg/m³", 1)
        count("9.3 µg/m³", 1)
        count("5.5", 0, substring = true)
        count(absent, 0)
    }

    @Test
    fun anAbsentSensorSaysSoAndAWarmingOneHasNoValue() = runComposeUiTest {
        show("""{"pms":4,"pm25":5.5,"sen":0,"m25":0,"co2":0,"sps":1,"s25":0}""")
        count("SEN63C", 1)
        count(absent, 1)
        count("SEN63C PM2.5", 0, substring = true)
        count("SPS30 PM2.5", 1, substring = true)
        count(NO_VALUE, 1)
        count("0", 0)
        count("µg/m³", 0, substring = true)
    }
}
