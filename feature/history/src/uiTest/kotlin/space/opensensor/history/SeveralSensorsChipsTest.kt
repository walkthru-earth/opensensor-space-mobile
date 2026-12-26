package space.opensensor.history

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
import space.opensensor.archive.ArchiveRecord
import space.opensensor.data.history.FileTemplates
import space.opensensor.data.history.MetricCatalog
import space.opensensor.family.air.AirFamily
import space.opensensor.model.BundledCatalog
import space.opensensor.settings.DetailLevel
import space.opensensor.uitest.awaitContent
import space.opensensor.uitest.render
import space.opensensor.uitest.renderTests
import kotlin.test.Test
import kotlin.test.assertEquals

/** The History of the whole phone on iOS, whose chips are every sensor of the archive ([archiveThings]). */
@OptIn(ExperimentalTestApi::class)
class SeveralSensorsChipsTest {
    init {
        AirFamily.install()
    }

    private val board = BundledCatalog.templates.first { " with " in it.title.orEmpty() }

    private fun record(thing: String, end: Long, desc: String? = board.key.desc) = ArchiveRecord(
        thing, "a.parquet", 1, 1, "s", 1, "d", indexedAtEpochMs = 1, purpose = "telemetry", utcRows = 1, firstUtcNs = end, lastUtcNs = end,
        dictionarySha256 = board.dict, templateSha256 = desc,
    )

    private suspend fun chips(level: DetailLevel, vararg records: ArchiveRecord): List<String> {
        val all = records.toList()
        val things = archiveThings(all)
        val state = HistoryUiState(metric = MetricCatalog.shared.union.value.first(), thing = things.last(), things = things, boards = boardNames(all, FileTemplates.BUNDLED))
        var said = emptyList<String>()
        render {
            setContent { MaterialTheme { ThingChips(state, level, onSelect = {}) } }
            awaitContent()
            said = onAllNodes(hasClickAction()).fetchSemanticsNodes().map { node -> node.config[SemanticsProperties.Text].joinToString() }
        }
        return said
    }

    @Test
    fun differentSensorsAreNamedByTheirBoard() = renderTests {
        val name = checkNotNull(boardName(board.title))
        assertEquals(listOf("Sensor · aaaaaaaa", name), chips(DetailLevel.SIMPLE, record("aaaaaaaa1111", 1, desc = "0".repeat(64)).copy(dictionarySha256 = "0".repeat(64)), record("bbbbbbbb2222", 2)))
    }

    @Test
    fun twoOfOneBoardAreToldApartByTheirId() = renderTests {
        val name = checkNotNull(boardName(board.title))
        for (level in listOf(DetailLevel.SIMPLE, DetailLevel.DEVELOPER)) {
            assertEquals(listOf("$name · aaaaaaaa", "$name · bbbbbbbb"), chips(level, record("aaaaaaaa1111", 1), record("bbbbbbbb2222", 2)))
        }
    }

    @Test
    fun theNameOfABoardLeavesItsSensorsOut() {
        assertEquals("M5Stack CoreS3", boardName("M5Stack CoreS3 with Plantower PMSA003, Bosch Sensortec BMI270"))
        assertEquals("A board", boardName("A board"))
        assertEquals(null, boardName(null))
    }
}
