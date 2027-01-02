package space.opensensor.device

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import space.opensensor.data.ble.ConnectionState
import space.opensensor.data.ble.TransportKind
import space.opensensor.data.history.Metrics
import space.opensensor.data.protocol.DeviceInfo
import space.opensensor.designsystem.OpenSensorTheme
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The notice that an upload stopped opens Device settings at the card it talks about, once the sensor was read. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "en-rUS-w360dp-h640dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OpenAtUploadTest {
    init {
        Metrics.install(emptyList())
    }

    private var state by mutableStateOf(DeviceConfigUiState())
    private val list = LazyListState()
    private val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup()

    /** A page like Device settings, two cards of its own and then one tall card for each section. */
    private fun show() {
        activity.get().showWithOwnFrames {
            OpenAtUpload(state, list)
            LazyColumn(Modifier.fillMaxSize(), state = list) {
                items(listOf("info", "autosync"), key = { it }) { Spacer(Modifier.height(400.dp)) }
                items(state.sections, key = { if (it == DeviceSection.Upload) UPLOAD_CARD_KEY else it.toString() }) { Spacer(Modifier.height(400.dp)) }
                items(CARDS_AFTER_SECTIONS, key = { "after-$it" }) { Spacer(Modifier.height(400.dp)) }
            }
        }
        settle()
    }

    private fun settle() = settleFrames()

    @After
    fun close() {
        activity.pause().stop().destroy()
        settle()
    }

    private val atUpload get() = list.layoutInfo.visibleItemsInfo.any { it.key == UPLOAD_CARD_KEY }

    private fun read() {
        state = state.copy(upload = DeviceUploadState(supported = true))
        settle()
    }

    @Test
    fun thePageOpensAtTheCardOnceTheSensorWasRead() {
        show()
        assertFalse(atUpload)
        assertEquals(0, list.firstVisibleItemIndex, "it stays at the top while the card is not there")
        read()
        assertTrue(atUpload)
    }

    /** The real cards of Device settings, so a card that comes after Cloud upload one day is counted. */
    @Test
    fun theIndexIsTheOneOfTheCardInDeviceSettings() {
        state = DeviceConfigUiState(
            DeviceConfigSnapshot(address = "AA", connection = ConnectionState.Ready(247), transport = TransportKind.BLE, info = DeviceInfo(proto = 3, thing = "t")),
            upload = DeviceUploadState(supported = true),
        )
        activity.get().showWithOwnFrames {
            OpenSensorTheme {
                LazyColumn(Modifier.fillMaxSize(), state = list) { deviceSettingsItems(state, LanAccess(granted = true, requestable = false), null, canScan = false) {} }
            }
        }
        settle()
        val index = checkNotNull(cardIndex(list.layoutInfo.totalItemsCount, state.sections, DeviceSection.Upload))
        list.requestScrollToItem(index)
        settle()
        assertEquals(UPLOAD_CARD_KEY, list.layoutInfo.visibleItemsInfo.single { it.index == index }.key)
    }

    @Test
    fun aPersonWhoScrollsFirstIsLeftAlone() {
        show()
        val scope = CoroutineScope(Dispatchers.Main)
        scope.launch { list.scroll { awaitCancelledScroll() } }
        settle()
        scope.cancel()
        settle()
        read()
        assertFalse(atUpload)
    }

    private suspend fun awaitCancelledScroll(): Nothing = kotlinx.coroutines.awaitCancellation()
}
