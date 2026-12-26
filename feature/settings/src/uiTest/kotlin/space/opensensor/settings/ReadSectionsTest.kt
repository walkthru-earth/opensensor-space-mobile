package space.opensensor.settings

import androidx.compose.material3.Text
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithText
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
}
