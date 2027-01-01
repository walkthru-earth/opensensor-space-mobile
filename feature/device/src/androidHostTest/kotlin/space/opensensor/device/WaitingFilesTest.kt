package space.opensensor.device

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import space.opensensor.data.ble.ConnectionState
import space.opensensor.data.protocol.UploadState
import space.opensensor.data.protocol.UploadStatus
import space.opensensor.designsystem.OpenSensorTheme
import java.time.Duration
import java.util.TimeZone
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Files that the store takes only later are normal, so the card says until when and never "Up to date", a problem or a warning. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WaitingFilesTest {
    private val zone = TimeZone.getDefault()

    /** The card takes the clock of the computer, so the time is two days from now. */
    private val until = System.currentTimeMillis() / 1000 + 2 * 86_400

    @Before
    fun inCairo() = TimeZone.setDefault(TimeZone.getTimeZone("Africa/Cairo"))

    @After
    fun back() = TimeZone.setDefault(zone)

    private fun root(view: View): RootForTest? =
        view as? RootForTest ?: (view as? ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { root(group.getChildAt(it)) } }

    /** Every text of the card. */
    private fun texts(status: UploadStatus): List<String> {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        activity.setContent {
            OpenSensorTheme {
                CloudUploadCard(DeviceConfigUiState(DeviceConfigSnapshot(connection = ConnectionState.Ready(247)), upload = DeviceUploadState(supported = true, status = status)), onAction = {})
            }
        }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        val nodes = checkNotNull(root(activity.window.decorView)).semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)
        assertTrue(nodes.all { it.config.getOrNull(SemanticsProperties.Error) == null })
        val texts = nodes.flatMap { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } }
        // An activity left open can stop the recompositions of the next test in this JVM.
        controller.pause().stop().destroy()
        shadowOf(Looper.getMainLooper()).idle()
        return texts
    }

    private fun waitsInWords(start: String, end: String, upToDate: String, uploading: String, problem: String) {
        val words = start + formatEpoch(until, kotlinx.datetime.TimeZone.of("Africa/Cairo"), "EEE d MMM HH:mm") + end
        val waiting = UploadStatus(state = UploadState.IDLE, queued = 4, http = 429, waitUntil = until)
        val atRest = texts(waiting)
        assertEquals(1, atRest.count { it == words }, "$atRest")
        assertFalse(upToDate in atRest)
        assertFalse(problem in atRest)
        val older = texts(waiting.copy(state = UploadState.UPLOADING))
        assertEquals(1, older.count { it == words }, "$older")
        assertTrue(uploading in older, "older files still go up")
        for (none in listOf(null, until - 3 * 86_400, until + 30 * 86_400)) {
            val without = texts(waiting.copy(waitUntil = none))
            assertTrue(upToDate in without, "a firmware without the time, or a time that makes no sense")
            assertFalse(without.any { start in it })
        }
    }

    /** 2027-01-04 22:14 UTC is the next day in Cairo. */
    private fun cairo() = formatEpoch(1_799_100_840L, kotlinx.datetime.TimeZone.currentSystemDefault(), "EEE d MMM HH:mm")

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h2000dp-xxhdpi")
    fun theTimeIsOfThePhone() = assertEquals("Tue 5 Jan 00:14", cairo())

    @Test
    @Config(qualifiers = "ar-rEG-w411dp-h2000dp-xxhdpi")
    fun theTimeIsOfThePhoneInArabic() = assertEquals("الثلاثاء 5 يناير 00:14", cairo())

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h2000dp-xxhdpi")
    fun inEnglish() = waitsInWords("Newer files wait until ", ", nothing is wrong", "Up to date", "Uploading", "Last problem")

    @Test
    @Config(qualifiers = "ar-rEG-w411dp-h2000dp-xxhdpi")
    fun inArabic() = waitsInWords("الملفات الأحدث مستنية لحد ", "، ومفيش أي مشكلة", "مفيش جديد للرفع", "الرفع شغّال", "آخر مشكلة")
}
