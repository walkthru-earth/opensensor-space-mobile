package space.opensensor.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import space.opensensor.uitest.awaitContent
import space.opensensor.uitest.inLanguage
import space.opensensor.uitest.render
import space.opensensor.uitest.renderTests
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The dates of the old files cleanup come before a removal, so every date is only the answer to its
 * own button. Apply gives a whole valid range or is off, on every way through the dialog.
 */
@OptIn(ExperimentalTestApi::class)
class OldFilesDatesTest {
    private val set = OldFilesRange(20_446, 20_450)

    /** The dialog with what it gave, and a rotation that keeps only the saved state. */
    private class Dialog(val test: ComposeUiTest, val given: MutableList<OldFilesChoice>, val left: () -> Int, private val registry: (SaveableStateRegistry?) -> Unit, private val current: () -> SaveableStateRegistry) {
        suspend fun type() = tap(hasContentDescription("text input", substring = true))

        suspend fun calendar() = tap(hasText("Show calendar"))

        suspend fun start(typed: String) = write(0, typed)

        suspend fun end(typed: String) = write(1, typed)

        fun apply() = test.onNode(hasText("Apply"))

        fun fields(): List<String> = test.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().map { it.config[SemanticsProperties.EditableText].text }

        suspend fun tap(what: SemanticsMatcher) {
            test.onNode(what).performClick()
            test.awaitContent()
        }

        suspend fun rotate() {
            val saved = test.runOnIdle { current().performSave() }
            registry(null)
            test.awaitContent()
            registry(SaveableStateRegistry(saved) { true })
            test.awaitContent()
        }

        private suspend fun write(field: Int, typed: String) {
            test.onAllNodes(hasSetTextAction())[field].performTextReplacement(typed)
            test.awaitContent()
        }
    }

    private suspend fun dialog(range: OldFilesRange?, days: LongRange? = 20_400L..20_500L, steps: suspend Dialog.() -> Unit) = inLanguage("en-US") { dialogHere(range, days, steps) }

    private suspend fun dialogHere(range: OldFilesRange?, days: LongRange?, steps: suspend Dialog.() -> Unit) = render {
        var registry by mutableStateOf<SaveableStateRegistry?>(SaveableStateRegistry(null) { true })
        val given = mutableListOf<OldFilesChoice>()
        var left = 0
        setContent {
            registry?.let {
                CompositionLocalProvider(LocalSaveableStateRegistry provides it) {
                    MaterialTheme { OldFilesDates(range, days, onDismiss = { left++ }, onChoose = { choice -> given += choice }) }
                }
            }
        }
        awaitContent()
        Dialog(this, given, { left }, { registry = it }, { registry!! }).steps()
    }

    /** Apply is off and gives nothing, or gives exactly [range]. */
    private suspend fun Dialog.applyGives(range: OldFilesRange?, way: String) {
        given.clear()
        if (range == null) apply().assertIsNotEnabled() else apply().assertIsEnabled()
        tap(hasText("Apply"))
        assertEquals(listOfNotNull(range?.let { OldFilesChoice.Days(it) }), given.toList<OldFilesChoice>(), way)
    }

    /** What stands in the two fields when the person leaves them. None is a range. */
    private val unread = listOf("1224" to null, null to "1228", "" to null, null to "", "" to "", "1224" to "12", "02302025" to null, "12282025" to "12242025", "01012020" to null)

    @Test
    fun anUnreadDateNeverAppliesAndNeverBecomesEveryDate() = renderTests {
        for (before in listOf(set, null)) {
            for ((start, end) in unread) {
                for (rotated in listOf(false, true)) {
                    val way = "$before, typed $start and $end, rotated $rotated"
                    dialog(before) {
                        type()
                        start?.let { start(it) }
                        end?.let { end(it) }
                        val typed = fields()
                        if (rotated) rotate()
                        assertEquals(typed, fields(), way)
                        applyGives(null, "$way, typing")
                        calendar()
                        if (rotated) rotate()
                        applyGives(before, "$way, calendar")
                        type()
                        applyGives(before, "$way, typing again")
                        calendar()
                        applyGives(before, "$way, calendar again")
                    }
                }
            }
        }
    }

    @Test
    fun aWholeTypedRangeAppliesFromBothModesAndAfterARotation() = renderTests {
        dialog(null) {
            val typed = OldFilesRange(20_447, 20_449)
            type()
            start("12252025")
            applyGives(null, "one date")
            end("12272025")
            applyGives(typed, "typing")
            rotate()
            applyGives(typed, "rotated")
            calendar()
            applyGives(typed, "calendar")
            rotate()
            applyGives(typed, "calendar rotated")
            type()
            assertEquals(listOf("12/25/2025", "12/27/2025"), fields())
            start("1")
            applyGives(null, "typing over it")
            calendar()
            applyGives(typed, "the last whole range stays")
        }
    }

    /** Digits in the order of the old language are not read in the order of the new one. The whole range stays. */
    @Test
    fun aNewLanguageKeepsTheRangeAndItsOrder() = renderTests {
        dialog(null) {
            type()
            start("12032025")
            end("12042025")
            val typed = OldFilesRange(epochDayOf(2025, 12, 3)!!, epochDayOf(2025, 12, 4)!!)
            applyGives(typed, "month first")
            inLanguage("en-GB") {
                rotate()
                assertEquals(listOf("03/12/2025", "04/12/2025"), fields())
                applyGives(typed, "day first")
            }
        }
    }

    /** One tap in the calendar is a start without an end, also over a range set before. */
    @Test
    fun aStartDatePickedInTheCalendarIsNoRangeYet() = renderTests {
        for (before in listOf(null, set)) {
            dialog(before, days = 20_440L..20_452L) {
                tap(hasText("December 25, 2025", substring = true) and hasClickAction())
                applyGives(null, "$before, start only")
                rotate()
                applyGives(null, "$before, start only, rotated")
                type()
                assertEquals(listOf("12/25/2025", ""), fields())
                applyGives(null, "$before, start only, typing")
                calendar()
                tap(hasText("December 26, 2025", substring = true) and hasClickAction())
                applyGives(OldFilesRange(20_447, 20_448), "$before, both")
            }
        }
    }

    @Test
    fun aRangeOutsideTheOfferedDaysIsNotApplied() = renderTests {
        dialog(OldFilesRange(10_000, 10_010)) {
            applyGives(null, "calendar")
            type()
            applyGives(null, "typing")
        }
    }

    @Test
    fun onlyItsOwnButtonGivesEveryDateAndCancelGivesNothing() = renderTests {
        for (typing in listOf(false, true)) {
            dialog(set) {
                if (typing) {
                    type()
                    start("1224")
                }
                tap(hasText("Cancel"))
                assertEquals(1, left())
                assertEquals(emptyList(), given)
                tap(hasText("All dates"))
                assertEquals(listOf<OldFilesChoice>(OldFilesChoice.EveryDate), given)
            }
        }
    }

    @Test
    fun theWrongFieldIsMarkedAndSaysWhy() = renderTests {
        dialog(null) {
            fun errors() = test.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().map { it.config.getOrNull(SemanticsProperties.Error) }
            type()
            assertEquals(listOf<String?>(null, null), errors())
            start("02302025")
            assertEquals(listOf("Type the date as MM/DD/YYYY", null), errors())
            test.onAllNodes(hasContentDescription("Start date, Type the date as MM/DD/YYYY"), useUnmergedTree = true).assertCountEquals(1)
            start("12282025")
            end("12242025")
            assertEquals(listOf(null, "The end date is before the start date"), errors())
            end("01012020")
            assertEquals(listOf(null, "This date is outside the saved files"), errors())
            end("12302025")
            assertEquals(listOf<String?>(null, null), errors())
            assertNull(given.firstOrNull())
        }
    }
}
