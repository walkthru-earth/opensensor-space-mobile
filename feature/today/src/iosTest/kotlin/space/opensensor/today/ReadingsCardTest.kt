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
import space.opensensor.designsystem.notAvailableText
import space.opensensor.family.air.AirFamily
import space.opensensor.model.BundledCatalog
import space.opensensor.settings.DetailLevel
import space.opensensor.today.resources.Res
import space.opensensor.today.resources.pms_warming_title
import space.opensensor.today.resources.readings_absent
import kotlin.test.Test

/** The other particle sizes. Without a status gate each column stands alone, with one the status decides for all. */
@OptIn(ExperimentalTestApi::class)
class ReadingsCardTest {
    init {
        AirFamily.install()
    }

    private var missing = ""
    private var allMissing = ""
    private var warming = ""

    private fun ComposeUiTest.show(state: TodayUiState) = setContent {
        missing = notAvailableText()
        allMissing = stringResource(Res.string.readings_absent)
        warming = stringResource(Res.string.pms_warming_title)
        MaterialTheme { ReadingsCard(state.reading, receivedAtEpochMs = null, level = DetailLevel.DETAILED) }
    }

    private fun ComposeUiTest.count(text: String, n: Int) = onAllNodesWithText(text, useUnmergedTree = true).assertCountEquals(n)

    @Test
    fun aFinitePm10ShowsWithoutAPm25() = runComposeUiTest {
        show(KitchenFixture.state("""{"p1":null,"p":null,"p10":18.5}"""))
        count("18.5", 1)
        count(missing, 1)
        count(allMissing, 0)
    }

    @Test
    fun aMissingPm10StaysMissingBesideAPm25() = runComposeUiTest {
        show(KitchenFixture.state("""{"p1":4.5,"p":12.5,"p10":null}"""))
        count("4.5", 1)
        count(missing, 1)
        count(allMissing, 0)
    }

    @Test
    fun noParticleValueAtAllSaysSo() = runComposeUiTest {
        show(KitchenFixture.state("""{"p1":null,"p":null,"p10":null}"""))
        count(missing, 2)
        count(allMissing, 1)
    }

    @Test
    fun aStatusGateStillHidesEverySizeWhileWarming() = runComposeUiTest {
        val template = BundledCatalog.templates.single { it.id == "crowpanel-epaper-telemetry-v2" }
        val live = LiveSample.parse("""{"st":1,"pm1":4.5,"pm25":12.5,"pm10":18.5}""")
        show(TodayUiState(TodaySnapshot(info = DeviceInfo(proto = 3, schema = template.id, dict = template.dict), live = live), DetailLevel.DETAILED))
        count(missing, 2)
        count(warming, 1)
        count("18.5", 0)
    }
}
