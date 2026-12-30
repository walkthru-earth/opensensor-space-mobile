package space.opensensor.settings

import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import space.opensensor.designsystem.DocumentSection
import space.opensensor.uitest.awaitUntil
import space.opensensor.uitest.render
import space.opensensor.uitest.renderTests
import kotlin.test.Test
import kotlin.test.assertEquals

/** A sheet whose text does not arrive closes, and the app goes on. */
@OptIn(ExperimentalTestApi::class)
class ReadSectionsTest {
    @Test
    fun aTextThatDoesNotArriveClosesItsSheet() = renderTests {
        render {
            var closed = 0
            setContent {
                val sections = readSections(onFailed = { closed++ }) { throw IllegalStateException("no file") }
                Text(if (sections == null) "the app goes on" else "read")
            }
            awaitUntil { closed == 1 }
            assertEquals(1, onAllNodesWithText("the app goes on").fetchSemanticsNodes().size)
        }
    }

    @Test
    fun aTextThatArrivesIsShown() = renderTests {
        render {
            var closed = 0
            setContent { Text(readSections(onFailed = { closed++ }) { listOf(DocumentSection("Publisher", "x")) }?.single()?.heading ?: "reading") }
            awaitUntil { onAllNodesWithText("Publisher").fetchSemanticsNodes().size == 1 }
            assertEquals(0, closed)
        }
    }

    /** In a browser the headings of the notices arrive after the first composition, so the read starts again. */
    @Test
    fun aReadThatIsReplacedSaysNothing() = renderTests {
        render {
            var closed = 0
            var heading by mutableStateOf("")
            val started = CompletableDeferred<Unit>()
            val ended = CompletableDeferred<Unit>()
            setContent {
                val shown = heading
                val text = readSections(shown, onFailed = { closed++ }) {
                    if (shown.isEmpty()) {
                        started.complete(Unit)
                        // Compose reports a cancelled read of a file in a browser as a missing file.
                        try {
                            awaitCancellation()
                        } catch (_: CancellationException) {
                            ended.complete(Unit)
                            throw IllegalStateException("no file")
                        }
                    }
                    shown
                }
                Text(text ?: "reading")
            }
            awaitUntil { started.isCompleted }
            heading = "Libraries"
            awaitUntil { ended.isCompleted && onAllNodesWithText("Libraries").fetchSemanticsNodes().size == 1 }
            assertEquals(0, closed)
        }
    }
}
