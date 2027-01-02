package space.opensensor.files

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import space.opensensor.settings.DetailLevel
import space.opensensor.uitest.awaitContent
import kotlin.test.Test

/** A list of several sensors has the same day once for each of them, so each day says whose it is. */
@OptIn(ExperimentalTestApi::class)
class WhoseFilesTest {
    private val two = listOf(keptFile, keptFile.copy(thing = "t2", name = keptFile.name.replace("t1", "t2")))

    private fun days(sensor: String?, sensors: Map<String, String>, count: Int, title: Int) = runComposeUiTest {
        setContent {
            val controller = archiveOf(rememberCoroutineScope(), two)
            MaterialTheme { FilesScreen(controller, DetailLevel.SIMPLE, onOpenFileMetrics = { _, _ -> }, sensor = sensor, sensors = sensors) }
        }
        awaitContent()
        onAllNodesWithText("Bedroom").assertCountEquals(count + title)
        onAllNodesWithText("Roof").assertCountEquals(count)
    }

    @Test fun eachDayOfSeveralSensorsNamesItsSensor() = days(null, mapOf("t1" to "Bedroom", "t2" to "Roof"), count = 1, title = 0)

    @Test fun thePageOfOneSensorNamesItOnce() = days("Bedroom", emptyMap(), count = 0, title = 1)
}
