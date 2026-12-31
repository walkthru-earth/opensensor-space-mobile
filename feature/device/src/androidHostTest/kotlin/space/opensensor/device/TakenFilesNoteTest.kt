package space.opensensor.device

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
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
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

/** Files the store has already are normal after a change of the storage, so the card says it as a note. Files the store refuses are a warning. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TakenFilesNoteTest {
    private fun root(view: View): RootForTest? =
        view as? RootForTest ?: (view as? ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { root(group.getChildAt(it)) } }

    private fun stands(words: String, status: UploadStatus, color: (ColorScheme) -> Color) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        lateinit var colors: ColorScheme
        val upload = DeviceUploadState(supported = true, status = status)
        activity.setContent {
            OpenSensorTheme {
                colors = MaterialTheme.colorScheme
                CloudUploadCard(DeviceConfigUiState(DeviceConfigSnapshot(connection = ConnectionState.Ready(247)), upload = upload), onAction = {})
            }
        }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        val note = checkNotNull(root(activity.window.decorView)).semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)
            .single { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { words in it.text } }
        val layouts = mutableListOf<TextLayoutResult>()
        note.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        // An activity left open can stop the recompositions of the next test in this JVM.
        controller.pause().stop().destroy()
        shadowOf(Looper.getMainLooper()).idle()
        assertNotEquals(colors.onErrorContainer, colors.onSurfaceVariant)
        assertEquals(color(colors), layouts.single().layoutInput.style.color, words)
        assertNull(note.config.getOrNull(SemanticsProperties.Error))
        assertNull(note.config.getOrNull(SemanticsProperties.LiveRegion))
        assertNull(note.config.getOrNull(SemanticsProperties.ContentDescription))
    }

    private fun standsAsANote(words: String) = stands(words, UploadStatus(state = UploadState.IDLE, taken = 3)) { it.onSurfaceVariant }

    private fun standsAsAWarning(words: String) = stands(words, UploadStatus(state = UploadState.IDLE, refused = 3)) { it.onErrorContainer }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h2000dp-xxhdpi")
    fun inEnglish() = standsAsANote("3 files were not uploaded")

    @Test
    @Config(qualifiers = "ar-rEG-w411dp-h2000dp-xxhdpi")
    fun inArabic() = standsAsANote("ملفات الحساس لسه على الكارت")

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h2000dp-xxhdpi")
    fun refusedInEnglish() = standsAsAWarning("The storage did not accept 3 files")

    @Test
    @Config(qualifiers = "ar-rEG-w411dp-h2000dp-xxhdpi")
    fun refusedInArabic() = standsAsAWarning("التخزين ما قبلش")
}
