package space.opensensor.files

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import space.opensensor.data.history.parquet.ParquetType
import space.opensensor.model.BundledCatalog
import space.opensensor.uitest.awaitContent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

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
        awaitContent()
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
        awaitContent()
        onNodeWithContentDescription("flags, nulls 1, no flags set").assertExists()
        onNodeWithContentDescription("count, nulls 1, min 0, max 2097664").assertExists()
    }

    @Test
    fun aLongListEndsWithHowManyMoreThereAre() = runComposeUiTest {
        var bits by mutableStateOf(List(7) { SetBit.Undeclared(it) })
        setContent { MaterialTheme { ColumnRow(column(bits), developer = false) } }
        awaitContent()
        val shown = (0 until 6).joinToString(", ") { "bit $it" }
        onNodeWithContentDescription("flags, nulls 1, $shown, 1 more item").assertExists()
        bits = List(5_000) { SetBit.Undeclared(it) }
        onNodeWithContentDescription("flags, nulls 1, $shown, 4994 more items").assertExists()
        bits = List(6) { SetBit.Undeclared(it) }
        onNodeWithContentDescription("flags, nulls 1, $shown").assertExists()
    }

    @Test
    fun anEnglishDescriptionReadsLeftToRightInsideArabic() = runComposeUiTest {
        val english = "The probe cable is unplugged."
        val arabic = "البت 9"
        setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) { StatusLines(listOf(english, arabic)) }
            }
        }
        awaitContent()
        fun direction(text: String): ResolvedTextDirection {
            val layouts = ArrayList<TextLayoutResult>()
            onNodeWithText(text).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            return layouts.single().getParagraphDirection(0)
        }
        assertEquals(ResolvedTextDirection.Ltr, direction(english))
        assertEquals(ResolvedTextDirection.Rtl, direction(arabic))
    }

    /** The marks keep a point south of the equator whole in Arabic. A screen reader does not get them. */
    @Test
    fun aPointIsDrawnWholeInsideArabic() = runComposeUiTest {
        val nairobi = "lon 36.82000 lat -1.28600"
        val santiago = "lon -70.66000 lat -33.45000"
        val point = ColumnSummary("geometry", ParquetType.BYTE_ARRAY, null, 2, 0, NO_VALUE, NO_VALUE, nairobi, santiago, null, null, null)
        var details = ""
        var row = ""
        setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    details = columnDetails(point)
                    row = rowLine(3, listOf("-5.200", nairobi, "7"))
                    ColumnRow(point, developer = true)
                }
            }
        }
        awaitContent()
        for (whole in listOf(nairobi, santiago)) assertTrue("\u2068$whole\u2069" in details, details)
        assertEquals("#3  \u2068-5.200\u2069 · \u2068$nairobi\u2069 · 7", row)
        onNodeWithText(details.replace("\u2068", "").replace("\u2069", ""), useUnmergedTree = true).assertExists()
    }
}
