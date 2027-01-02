package space.opensensor.today

import android.os.Looper
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsActions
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
import space.opensensor.data.history.TodaySoFar
import space.opensensor.designsystem.OpenSensorTheme
import space.opensensor.family.air.AirMetrics
import space.opensensor.settings.DetailLevel
import java.time.Duration
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The average is the largest text of the card, and the share of the day is small and says what it is. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TodaySoFarCardTest {
    init {
        installAir()
    }

    private fun check(average: String, share: String) {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        activity.get().setContent { OpenSensorTheme { TodaySoFarCard(TodaySoFar(12f, 900, 0.62f, AirMetrics.PM25), clockMissing = false, level = DetailLevel.SIMPLE) } }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        val view = activity.get().findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ComposeView
        val texts = mutableListOf<TextLayoutResult>()
        (view.getChildAt(0) as RootForTest).semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)
            .forEach { it.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(texts) }
        view.disposeComposition()
        activity.pause().stop().destroy()
        shadowOf(Looper.getMainLooper()).idle()
        fun size(words: String) = texts.single { words in it.layoutInput.text.text }.also { assertFalse(it.didOverflowHeight, words) }.layoutInput.style.fontSize.value
        assertTrue(size(average) > size(share), "${texts.map { it.layoutInput.text.text }}")
        assertTrue(texts.all { it.layoutInput.style.fontSize.value <= size(average) })
    }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h800dp-xxhdpi")
    fun inEnglish() = check("Average", "62 % of the day so far has readings")

    @Test
    @Config(fontScale = 2f, qualifiers = "ar-rEG-w320dp-h1600dp-xxhdpi")
    fun inArabicOnASmallScreenWithTheLargestText() = check("المتوسط", "62 % من اليوم لحد دلوقتي فيه قراءات")
}
