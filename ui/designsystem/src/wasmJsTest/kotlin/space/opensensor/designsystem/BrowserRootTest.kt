@file:OptIn(ExperimentalWasmJsInterop::class)

package space.opensensor.designsystem

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.FontResource
import org.jetbrains.compose.resources.InternalResourceApi
import org.jetbrains.compose.resources.ResourceItem
import space.opensensor.designsystem.resources.Res
import space.opensensor.designsystem.resources.cairo
import space.opensensor.designsystem.resources.quicksand
import space.opensensor.uitest.awaitContent
import space.opensensor.uitest.awaitUntil
import space.opensensor.uitest.inLanguage
import space.opensensor.uitest.render
import space.opensensor.uitest.renderTests
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

@OptIn(ExperimentalTestApi::class)
class BrowserRootTest {
    /** With no download from Google, a letter no face has is an empty box, the same box for every letter. */
    @Composable
    private fun Letters() = Column {
        for (letter in listOf("ج", "س")) Text(letter, Modifier.size(60.dp).testTag(letter), fontSize = 40.sp, fontFamily = MonoFamily)
    }

    private fun ComposeUiTest.pixels(tag: String) = onNodeWithTag(tag).captureToImage().pixels()

    private fun ImageBitmap.pixels(): IntArray = toPixelMap().buffer

    @Test
    fun arabicLettersComeFromCairoInAFaceWithoutThem() = renderTests {
        render {
            setContent { Letters() }
            waitForIdle()
            assertContentEquals(pixels("ج"), pixels("س"), "the test needs a face without Arabic letters")
        }
        render {
            setContent { BrowserRoot { Letters() } }
            awaitUntil { onAllNodesWithTag("ج").fetchSemanticsNodes().isNotEmpty() }
            assertFalse(pixels("ج").contentEquals(pixels("س")), "both letters are the same box")
        }
    }

    @Test
    fun textKeepsTheFaceItIsFirstDrawnIn() = renderTests {
        render {
            val widths = mutableListOf<Int>()
            setContent {
                BrowserRoot {
                    val measurer = rememberTextMeasurer(cacheSize = 0)
                    widths += measurer.measure("Discover", TextStyle(fontFamily = quicksandFontFamily(), fontSize = 100.sp)).size.width
                }
            }
            awaitUntil { widths.isNotEmpty() }
            awaitContent()
            assertEquals(1, widths.toSet().size, "$widths")
        }
    }

    /** Neither font has the marks [rangeText] puts around each end, and the browser gets no other font. One direction, since a mark also changes the order. */
    @Test
    fun theMarksOfARangeDrawNothing() = renderTests {
        for (language in listOf("en-US", "ar-EG")) {
            inLanguage(language) {
                render {
                    setContent {
                        BrowserRoot {
                            val family = if (preferredLanguage() == "ar") cairoFontFamily() else quicksandFontFamily()
                            Column {
                                for ((tag, text) in listOf("plain" to "5\u00A0Dec\u00A02026", "marked" to "\u20685\u00A0Dec\u00A02026\u2069")) {
                                    Text(text, Modifier.size(300.dp, 60.dp).testTag(tag), fontSize = 40.sp, fontFamily = family, style = TextStyle(textDirection = TextDirection.Ltr))
                                }
                            }
                        }
                    }
                    awaitUntil { onAllNodesWithTag("marked").fetchSemanticsNodes().isNotEmpty() }
                    awaitContent()
                    assertContentEquals(pixels("plain"), pixels("marked"), language)
                }
            }
        }
    }

    /** A font that cannot load holds the page only until the other one is here, not for the whole wait. */
    @OptIn(InternalResourceApi::class)
    @Test
    fun aMissingFontDoesNotHoldThePage() = renderTests {
        fun missing(name: String) = FontResource("font:$name", setOf(ResourceItem(emptySet(), "composeResources/none/font/$name.ttf", -1, -1)))
        for ((quicksand, cairo) in listOf(missing("a") to Res.font.cairo, Res.font.quicksand to missing("b"), missing("c") to missing("d"))) {
            render {
                val shown = mutableListOf<Int>()
                val start = TimeSource.Monotonic.markNow()
                setContent {
                    BrowserRoot(quicksand, cairo) {
                        val measurer = rememberTextMeasurer(cacheSize = 0)
                        shown += measurer.measure("Discover", TextStyle(fontFamily = quicksandFontFamily(), fontSize = 100.sp)).size.width
                    }
                }
                // Not awaitUntil, which waits for every file and would hide how long the page was held.
                while (shown.isEmpty() && start.elapsedNow() < 5.seconds) {
                    withContext(Dispatchers.Default) { delay(20) }
                    waitForIdle()
                }
                assertTrue(shown.isNotEmpty(), "nothing shown after ${start.elapsedNow()}")
                assertEquals(1, shown.toSet().size, "the text changed its face, $shown")
            }
        }
    }

    /** By then the much larger app files are here, so a font still missing is stuck and not slow. */
    @OptIn(InternalResourceApi::class)
    @Test
    fun aFontThatNeverAnswersHoldsThePageOnlyShortly() = renderTests {
        neverAnswerFor("stuck.ttf")
        try {
            render {
                var shown = false
                setContent {
                    BrowserRoot(FontResource("font:stuck", setOf(ResourceItem(emptySet(), "composeResources/none/font/stuck.ttf", -1, -1))), Res.font.cairo) { shown = true }
                }
                assertTrue(soon { shown }, "nothing shown")
            }
        } finally {
            answerAgain()
        }
    }

    private suspend fun ComposeUiTest.soon(condition: () -> Boolean): Boolean {
        val start = TimeSource.Monotonic.markNow()
        while (!condition()) {
            if (start.elapsedNow() > 8.seconds) return false
            withContext(Dispatchers.Default) { delay(20) }
            waitForIdle()
        }
        return true
    }

    /** An Arabic place name in an English screen that opened before Cairo was there. */
    @OptIn(InternalResourceApi::class)
    @Test
    fun aLateCairoStillGivesItsLetters() = renderTests {
        neverAnswerFor("late.ttf")
        try {
            render {
                var kept = 0
                setContent {
                    BrowserRoot(Res.font.quicksand, FontResource("font:late", setOf(ResourceItem(emptySet(), "composeResources/none/font/late.ttf", -1, -1)))) {
                        remember { kept++ }
                        Letters()
                    }
                }
                // Not awaitUntil, which waits for every file.
                assertTrue(soon { onAllNodesWithTag("ج").fetchSemanticsNodes().isNotEmpty() }, "nothing shown")
                assertContentEquals(pixels("ج"), pixels("س"), "the test needs a page without Arabic letters")
                answerWith("space.opensensor.designsystem.resources/font/cairo.ttf")
                assertTrue(soon { !pixels("ج").contentEquals(pixels("س")) }, "both letters are still the same box")
                assertEquals(1, kept, "the screen keeps its state")
            }
        } finally {
            answerAgain()
        }
    }

    @Test
    fun arabicRunsRightToLeft() = renderTests {
        for ((language, expected) in listOf("ar-EG" to LayoutDirection.Rtl, "en-US" to LayoutDirection.Ltr, "fr" to LayoutDirection.Ltr)) {
            inLanguage(language) {
                render {
                    var direction: LayoutDirection? = null
                    setContent { BrowserRoot { direction = LocalLayoutDirection.current } }
                    awaitUntil { direction != null }
                    assertEquals(expected, direction, language)
                }
            }
        }
    }
}

internal fun neverAnswerFor(file: String): Unit = js(
    """{
    window.realFetch = window.fetch;
    window.unanswered = [];
    window.fetch = (url, options) => String(url).endsWith(file)
        ? new Promise((resolve) => { window.unanswered.push(resolve); })
        : window.realFetch.call(window, url, options);
    }""",
)

private fun answerWith(file: String): Unit = js("{ for (const resolve of window.unanswered) resolve(window.realFetch.call(window, 'composeResources/' + file)); }")

internal fun answerAgain(): Unit = js("{ window.fetch = window.realFetch; delete window.realFetch; }")
