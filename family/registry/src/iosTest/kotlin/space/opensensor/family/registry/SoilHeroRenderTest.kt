package space.opensensor.family.registry

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import space.opensensor.data.history.DeviceCapabilities
import space.opensensor.today.TodaySnapshot
import space.opensensor.today.TodayUiState
import kotlin.test.AfterTest
import kotlin.test.Test

@OptIn(ExperimentalTestApi::class)
class SoilHeroRenderTest {
    @AfterTest
    fun restore() {
        AppFamilies.launch()
    }

    @Test
    fun theSecondFamilyDrawsItsOwnHero() = runComposeUiTest {
        AppFamilies.launch(AppFamilies.FAMILIES + SoilUi)
        val state = TodayUiState(TodaySnapshot(info = SoilBoard.info, live = SoilBoard.live), capabilities = DeviceCapabilities.from(SoilBoard.info, served = listOf(SoilBoard.template)))
        setContent { MaterialTheme { state.presenter.Hero(state, Modifier) } }
        onAllNodesWithText("Soil hero 0.31").assertCountEquals(1)
    }
}
