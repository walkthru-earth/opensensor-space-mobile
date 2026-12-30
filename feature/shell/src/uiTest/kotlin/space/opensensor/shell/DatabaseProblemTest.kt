package space.opensensor.shell

import androidx.compose.material3.Text
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlinx.coroutines.Dispatchers
import org.jetbrains.compose.resources.getString
import space.opensensor.designsystem.OpenSensorTheme
import space.opensensor.storage.DatabaseGate
import space.opensensor.storage.DatabaseProblem
import space.opensensor.uitest.awaitContent
import space.opensensor.uitest.render
import space.opensensor.uitest.renderTests
import kotlin.test.Test
import kotlin.test.assertEquals

/** The one message while the database cannot open, and the way out of it. */
@OptIn(ExperimentalTestApi::class)
class DatabaseProblemTest {
    private var broken = true
    private var tries = 0

    private fun gate(problem: DatabaseProblem) = DatabaseGate(open = { tries++; if (broken) error("cannot open") }, problemOf = { problem }, context = Dispatchers.Unconfined)

    private suspend fun ComposeUiTest.show(problem: DatabaseProblem) {
        val gate = gate(problem)
        setContent {
            OpenSensorTheme {
                AppShell(
                    database = gate,
                    entries = {
                        entry<DiscoverKey> { Text("the map") }
                        entry<ScanKey> { Text("the sensors") }
                        entry<SettingsKey> { Text("the settings") }
                    },
                )
            }
        }
        awaitContent()
    }

    @Test
    fun eachProblemSaysWhatToDoUnderAHeading() = renderTests {
        for ((problem, title) in listOf(
            DatabaseProblem.STORAGE_FULL to getString(databaseCopy.fullTitle),
            DatabaseProblem.NEWER_VERSION to "Update the app",
            DatabaseProblem.STORAGE_REFUSED to "This browser keeps no data",
            DatabaseProblem.NOT_LOADED to "The app did not load fully",
            DatabaseProblem.OTHER to getString(databaseCopy.otherTitle),
        )) {
            render {
                show(problem)
                onNodeWithText(title).assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
                onNodeWithText("Nothing was deleted.", substring = true).assertExists()
                onNodeWithText("the map").assertDoesNotExist()
            }
        }
    }

    @Test
    fun tryAgainReallyTriesAgain() = runComposeUiTest {
        show(DatabaseProblem.OTHER)
        val before = tries
        onNodeWithText("Try again").performScrollTo().performClick()
        awaitContent()
        assertEquals(before + 1, tries)
        onNodeWithText("It still did not open.").assertExists()
        broken = false
        onNodeWithText("Try again").performScrollTo().performClick()
        awaitContent()
        onNodeWithText("the map").assertExists()
        onNodeWithText("Try again").assertDoesNotExist()
    }

    @Test
    fun thePublicMapWorksAndTheSensorsPageShowsTheMessage() = runComposeUiTest {
        show(DatabaseProblem.OTHER)
        onNodeWithText("See the public map").performScrollTo().performClick()
        awaitContent()
        onNodeWithText("the map").assertExists()
        onNodeWithText("My devices").performClick()
        awaitContent()
        onNodeWithText("the sensors").assertDoesNotExist()
        onNodeWithText(getString(databaseCopy.otherTitle)).assertExists()
        broken = false
        onNodeWithText("Try again").performScrollTo().performClick()
        awaitContent()
        onNodeWithText("the sensors").assertExists()
    }

    @Test
    fun settingsOpensFromTheMessageAndFromTheBar() = runComposeUiTest {
        show(DatabaseProblem.OTHER)
        onNodeWithText("Settings").performScrollTo().performClick()
        awaitContent()
        onNodeWithText("the settings").assertExists()
        // The map never showed, so nothing was fetched on the way.
        onNodeWithText("the map").assertDoesNotExist()
        onNodeWithText("My devices").performClick()
        awaitContent()
        onNodeWithText(getString(databaseCopy.otherTitle)).assertExists()
        onNodeWithText("Settings").performClick()
        awaitContent()
        onNodeWithText("the settings").assertExists()
    }
}
