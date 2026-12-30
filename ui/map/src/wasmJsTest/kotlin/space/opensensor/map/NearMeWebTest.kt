@file:OptIn(ExperimentalWasmJsInterop::class)

package space.opensensor.map

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import org.maplibre.compose.map.rememberMapState
import space.opensensor.uitest.awaitContent
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** "Near me" in a browser asks on a tap only, with high accuracy off, and never sees the exact position. */
@OptIn(ExperimentalTestApi::class)
class NearMeWebTest {
    private var shown by mutableStateOf(true)
    private var nearMe: NearMe? = null

    @BeforeTest
    fun replaceTheLocation() = fakeGeolocation()

    @AfterTest
    fun giveTheLocationBack() = realGeolocation()

    private suspend fun ComposeUiTest.show() {
        setContent {
            MaterialTheme {
                if (shown) NearMeButton(rememberNearMe().also { nearMe = it }, rememberMapState(), { _, _ -> null })
            }
        }
        awaitContent()
    }

    private suspend fun ComposeUiTest.tap() {
        onNodeWithContentDescription("Near me").performClick()
        awaitContent()
    }

    @Test
    fun theFirstTapAsksAndTheAnswerIsRounded() = runComposeUiTest {
        show()
        assertEquals("", calls(), "asked before a tap")
        tap()
        assertEquals("get high=false", calls())
        answerQuestion()
        awaitContent()
        assertEquals("get high=false, watch high=false", calls())
        // A house in Accra, on a computer that knows it to 20 m.
        answerWatch(5.603717, -0.186964, 20.0)
        awaitContent()
        val fix = assertNotNull(assertNotNull(nearMe?.location).lastLocation)
        assertEquals(5.6, fix.position.latitude)
        assertEquals(-0.19, fix.position.longitude)
        shown = false
        awaitContent()
        assertEquals("get high=false, watch high=false, clear", calls())
    }

    /** The phones offer the settings page here. A page has none to open, so the button says what happened. */
    @Test
    fun aRefusedTapIsAnnouncedAndTheNextTapAsksAgain() = runComposeUiTest {
        show()
        tap()
        refuseQuestion(PERMISSION_DENIED)
        awaitContent()
        onNodeWithContentDescription("Near me").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Location not found"))
        assertNull(nearMe?.location)
        tap()
        assertEquals("get high=false, get high=false", calls())
    }

    /** A browser may close its question without an answer. The next tap asks again, and a late answer to the first is dropped. */
    @Test
    fun aQuestionWithoutAnAnswerDoesNotBlockTheNextTap() = runComposeUiTest {
        show()
        tap()
        keepQuestion()
        tap()
        assertEquals("get high=false, get high=false", calls())
        refuseKeptQuestion()
        awaitContent()
        answerQuestion()
        awaitContent()
        assertEquals("get high=false, get high=false, watch high=false", calls())
    }

    /** Allowed, but the browser has no position within the second. The watch then waits for one. */
    @Test
    fun aSlowPositionIsNotARefusal() = runComposeUiTest {
        show()
        tap()
        refuseQuestion(TIMEOUT)
        awaitContent()
        assertEquals("get high=false, watch high=false", calls())
    }

    private companion object {
        const val PERMISSION_DENIED = 1
        const val TIMEOUT = 3
    }
}

private fun fakeGeolocation(): Unit = js(
    """{
    const fake = { calls: [], question: null, watcher: null };
    fake.getCurrentPosition = (ok, no, options) => { fake.calls.push('get high=' + options.enableHighAccuracy); fake.question = { ok, no }; };
    fake.watchPosition = (ok, no, options) => { fake.calls.push('watch high=' + options.enableHighAccuracy); fake.watcher = { ok, no }; return 7; };
    fake.clearWatch = (id) => { fake.calls.push(id === 7 ? 'clear' : 'clear other'); };
    Object.defineProperty(navigator, 'geolocation', { value: fake, configurable: true });
    }""",
)

private fun realGeolocation(): Unit = js("{ delete navigator.geolocation; }")

private fun calls(): String = js("navigator.geolocation.calls.join(', ')")

private fun answerQuestion(): Unit = js("navigator.geolocation.question.ok({ coords: { latitude: 5.603717, longitude: -0.186964, accuracy: 20 } })")

private fun refuseQuestion(reason: Int): Unit = js("navigator.geolocation.question.no({ code: reason, PERMISSION_DENIED: 1 })")

private fun keepQuestion(): Unit = js("{ navigator.geolocation.kept = navigator.geolocation.question; }")

private fun refuseKeptQuestion(): Unit = js("navigator.geolocation.kept.no({ code: 1, PERMISSION_DENIED: 1 })")

private fun answerWatch(lat: Double, lng: Double, accuracy: Double): Unit =
    js("navigator.geolocation.watcher.ok({ coords: { latitude: lat, longitude: lng, accuracy: accuracy } })")
