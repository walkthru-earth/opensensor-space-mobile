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
import space.opensensor.data.history.Metrics
import kotlin.test.assertEquals

/** The notice that an upload stopped opens the page it talks about, once the sensor was read. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "en-rUS-w360dp-h640dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OpenAtUploadTest {
    init {
        Metrics.install(emptyList())
    }

    private var state by mutableStateOf(DeviceConfigUiState())
    private val list = LazyListState()
    private val opened = mutableListOf<DeviceConfigAction>()
    private val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup()

    /** A page like Device settings, two cards of its own and then one tall card for each section. */
    private fun show() {
        activity.get().showWithOwnFrames {
            OpenAtUpload(state, list) { opened += it }
            LazyColumn(Modifier.fillMaxSize(), state = list) {
                items(listOf("info", "autosync"), key = { it }) { Spacer(Modifier.height(400.dp)) }
                items(state.sections, key = { if (it == DeviceSection.Upload) UPLOAD_CARD_KEY else it.toString() }) { Spacer(Modifier.height(400.dp)) }
                // Nothing may follow the sections, as in Device settings.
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

    private fun read() {
        state = state.copy(upload = DeviceUploadState(supported = true))
        settle()
    }

    @Test
    fun thePageOpensOnceTheSensorWasRead() {
        show()
        assertEquals(emptyList(), opened, "nothing opens before the sensor was read")
        read()
        read()
        assertEquals(listOf<DeviceConfigAction>(DeviceConfigAction.OpenUploadPage(UploadPage.SHARE)), opened, "once")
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
        assertEquals(emptyList(), opened)
    }

    private suspend fun awaitCancelledScroll(): Nothing = kotlinx.coroutines.awaitCancellation()
}
