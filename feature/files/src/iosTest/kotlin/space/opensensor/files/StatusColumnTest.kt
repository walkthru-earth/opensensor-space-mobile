package space.opensensor.files

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import space.opensensor.data.history.parquet.ParquetType
import space.opensensor.model.BundledCatalog
import kotlin.test.Test

/** A status column on the file details names what was set, on a narrow phone, and is read as one line (#350). */
@OptIn(ExperimentalTestApi::class)
class StatusColumnTest {
    private val fields = BundledCatalog.templates.flatMap { it.datastreams }.first { it.bitfields.isNotEmpty() }.bitfields

    private fun column(bits: List<SetBit>?) =
        ColumnSummary("flags", ParquetType.INT32, null, 4, 1, "0", "2097664", "0", "2097152", null, null, bits)

    @Test
    fun theSetBitsReplaceTheRangeOfNumbers() = runComposeUiTest {
        setContent {
            MaterialTheme {
                Column(Modifier.width(320.dp)) { ColumnRow(column(setBits((1L shl 21) or (1L shl 9), fields)), developer = false) }
            }
        }
        onNodeWithContentDescription("flags, nulls 1, Fan speed out of range, bit 9").assertExists()
        onAllNodesWithText("2097664", substring = true).assertCountEquals(0)
    }

    @Test
    fun nothingSetSaysSoAndAnyOtherColumnKeepsItsRange() = runComposeUiTest {
        setContent {
            MaterialTheme {
                Column(Modifier.width(320.dp)) {
                    ColumnRow(column(emptyList()), developer = false)
                    ColumnRow(column(null).copy(name = "count"), developer = false)
                }
            }
        }
        onNodeWithContentDescription("flags, nulls 1, no flags set").assertExists()
        onNodeWithContentDescription("count, nulls 1, min 0, max 2097664").assertExists()
    }
}
