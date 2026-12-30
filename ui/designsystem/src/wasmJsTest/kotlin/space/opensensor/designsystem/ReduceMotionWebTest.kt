@file:OptIn(ExperimentalWasmJsInterop::class)

package space.opensensor.designsystem

import androidx.compose.material3.Typography
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** Reduce motion comes from `prefers-reduced-motion` through the theme. ReduceMotionIosTest is its twin on an iPhone. */
@OptIn(ExperimentalTestApi::class)
class ReduceMotionWebTest {
    @BeforeTest
    fun replaceTheQuery() = fakeMatchMedia()

    @AfterTest
    fun giveTheQueryBack() = realMatchMedia()

    @Test
    fun theThemeFollowsTheBrowserWhileThePageIsOpen() = runComposeUiTest {
        var shown by mutableStateOf(true)
        var observed: Boolean? = null
        setContent { if (shown) OpenSensorTheme(typography = Typography()) { observed = LocalReduceMotion.current } }
        waitForIdle()
        assertEquals("(prefers-reduced-motion: reduce)", askedQuery())
        assertEquals(false, observed)
        setReduce(true)
        waitForIdle()
        assertEquals(true, observed)
        setReduce(false)
        waitForIdle()
        assertEquals(false, observed)
        assertEquals(1, listeners())
        shown = false
        waitForIdle()
        assertEquals(0, listeners(), "a screen that is gone still listens")
    }
}

private fun fakeMatchMedia(): Unit = js(
    """{
    const fake = { matches: false, query: '', listeners: new Set(), real: window.matchMedia };
    fake.addEventListener = (type, listener) => { if (type === 'change') fake.listeners.add(listener); };
    fake.removeEventListener = (type, listener) => { fake.listeners.delete(listener); };
    window.fakeMotion = fake;
    window.matchMedia = (query) => { fake.query = query; return fake; };
    }""",
)

private fun realMatchMedia(): Unit = js("{ window.matchMedia = window.fakeMotion.real; delete window.fakeMotion; }")

private fun setReduce(reduce: Boolean): Unit = js("{ window.fakeMotion.matches = reduce; window.fakeMotion.listeners.forEach((listener) => listener({})); }")

private fun askedQuery(): String = js("window.fakeMotion.query")

private fun listeners(): Int = js("window.fakeMotion.listeners.size")
