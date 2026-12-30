package space.opensensor.today

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import org.jetbrains.compose.resources.stringResource
import space.opensensor.data.DeviceMessage
import space.opensensor.data.SyncProgress
import space.opensensor.data.ble.ConnectionState
import space.opensensor.settings.DetailLevel
import space.opensensor.strings.resources.sync_listing
import space.opensensor.today.resources.Res
import space.opensensor.today.resources.sync_button
import space.opensensor.today.resources.sync_button_running
import space.opensensor.today.resources.sync_stop
import space.opensensor.units.UnitFormatter
import kotlin.test.Test
import space.opensensor.strings.resources.Res as SharedRes

/** Sync now waits for the file list after a connect, and the card says so. */
@OptIn(ExperimentalTestApi::class)
class SmartSyncListingTest {
    init {
        installAir()
    }

    private class Source(snapshot: TodaySnapshot) : TodaySource {
        override val snapshot = MutableStateFlow(snapshot)
        override val notices = emptyFlow<DeviceMessage>()
        override fun sync() = Unit
        override fun flush() = Unit
        override fun stopSync() = Unit
        override fun reconnect() = Unit
        override fun disconnect() = Unit
    }

    private val source = Source(TodaySnapshot(connection = ConnectionState.Ready(247), listing = true))
    private var listing = ""
    private var syncNow = ""
    private var syncing = ""
    private var stop = ""

    private fun ComposeUiTest.show() {
        var controller: TodayController? = null
        setContent {
            listing = stringResource(SharedRes.string.sync_listing)
            syncNow = stringResource(Res.string.sync_button)
            syncing = stringResource(Res.string.sync_button_running)
            stop = stringResource(Res.string.sync_stop)
            MaterialTheme {
                val scope = rememberCoroutineScope()
                val c = controller ?: TodayController(scope, source, MutableStateFlow(DetailLevel.SIMPLE)).also { controller = it }
                TodayScreen(c, UnitFormatter.Metric, onAction = {})
            }
        }
    }

    private fun ComposeUiTest.movingBars(n: Int) =
        onAllNodes(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate), useUnmergedTree = true).assertCountEquals(n)

    @Test
    fun theButtonIsOffWhileTheListIsReadAndARunningSyncWins() = runComposeUiTest {
        mainClock.autoAdvance = false
        show()
        mainClock.advanceTimeBy(500)
        onAllNodesWithText(listing).assertCountEquals(1)
        movingBars(1)
        onNodeWithText(syncNow).assertIsNotEnabled()

        source.snapshot.value = source.snapshot.value.copy(listing = false)
        mainClock.advanceTimeBy(500)
        onAllNodesWithText(listing).assertCountEquals(0)
        movingBars(0)
        onNodeWithText(syncNow).assertIsEnabled()

        source.snapshot.value = source.snapshot.value.copy(listing = true, sync = SyncProgress(running = true, filesTotal = 53))
        mainClock.advanceTimeBy(500)
        onAllNodesWithText(listing).assertCountEquals(0)
        onNodeWithText(syncing).assertIsNotEnabled()
    }

    @Test
    fun aRunningSyncShowsNoCountUntilTheListIsRead() = runComposeUiTest {
        mainClock.autoAdvance = false
        source.snapshot.value = source.snapshot.value.copy(listing = false, sync = SyncProgress(running = true))
        show()
        mainClock.advanceTimeBy(500)
        onAllNodesWithText(listing).assertCountEquals(1)
        onAllNodesWithText("Syncing 0 of 0 files…").assertCountEquals(0)
        movingBars(1)
        onNodeWithText(syncing).assertIsNotEnabled()
        onNodeWithText(stop).assertIsEnabled()

        source.snapshot.value = source.snapshot.value.copy(sync = SyncProgress(running = true, filesTotal = 53, bytesTotal = 1_000))
        mainClock.advanceTimeBy(500)
        onAllNodesWithText(listing).assertCountEquals(0)
        onNodeWithText("Syncing 0 of 53 files…").assertExists()
        movingBars(0)
        onNodeWithText(stop).assertIsEnabled()
    }
}
