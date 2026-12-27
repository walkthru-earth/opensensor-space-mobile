package space.opensensor.web

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import org.jetbrains.compose.resources.getString
import space.opensensor.archive.ArchiveKey
import space.opensensor.designsystem.OpenSensorTheme
import space.opensensor.imports.ImportProgress
import space.opensensor.imports.ImportResult
import space.opensensor.imports.ImportSource
import space.opensensor.imports.NotAdded
import space.opensensor.imports.NotAddedReason
import space.opensensor.uitest.awaitContent
import space.opensensor.uitest.awaitUntil
import space.opensensor.uitest.inLanguage
import space.opensensor.uitest.render
import space.opensensor.uitest.renderTests
import space.opensensor.web.resources.Res
import space.opensensor.web.resources.web_add_choose
import space.opensensor.web.resources.web_door_in_use
import space.opensensor.web.resources.web_door_not_loaded
import space.opensensor.web.resources.web_my_files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The page and its messages in both languages. */
@OptIn(ExperimentalTestApi::class)
class MyFilesScreenTest {
    private val scope = CoroutineScope(Job() + Dispatchers.Main)

    @AfterTest
    fun stop() = scope.cancel()

    private fun ComposeUiTest.words(): String =
        onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true).fetchSemanticsNodes().joinToString("\n") { it.config[SemanticsProperties.Text].joinToString() }

    private fun ComposeUiTest.show(mine: MyFiles, here: Here? = null, onHistory: () -> Unit = {}, keeping: Keeping = Keeping({ true }, { true }), drops: ((Boolean) -> Unit, (List<ImportSource>) -> Unit) -> (() -> Unit) = { _, _ -> {} }) =
        setContent { OpenSensorTheme { MyFilesScreen(mine, here, {}, onHistory, {}, keeping, drops) } }

    private val everyReason = ImportResult(
        listOf(ArchiveKey("t1", "year=2026/month=10/day=24/data_1300.parquet")),
        listOf(ArchiveKey("t1", "year=2026/month=10/day=24/data_1330.parquet")),
        NotAddedReason.entries.map { NotAdded("$it.parquet", null, it) },
    )

    @Test
    fun theBrowserIsAskedToKeepTheFilesOnlyByTheButton() = renderTests {
        render {
            var asked = 0
            show(MyFiles(scope, { _, _ -> everyReason }), Here(2, 1), keeping = Keeping({ false }, { ++asked == 2 }))
            awaitContent()
            assertEquals(0, asked)
            assertTrue("may delete these files" in words())
            onNodeWithText("Ask the browser to keep them").performScrollTo().performClick()
            awaitUntil { "The browser did not agree. Keep the exported zip." in words() }
            onNodeWithText("Ask the browser to keep them").performScrollTo().performClick()
            awaitUntil { "The browser agreed to keep these files." in words() }
            assertFalse("Ask the browser" in words())
        }
    }

    @Test
    fun everyReasonHasItsOwnWordsInBothLanguages() = renderTests {
        assertEquals(NotAddedReason.entries.size, NotAddedReason.entries.map { it.words.key }.toSet().size)
        val shown = listOf("en", "ar").map { language ->
            lateinit var words: String
            inLanguage(language) {
                render {
                    val mine = MyFiles(scope, { _, _ -> everyReason })
                    show(mine)
                    mine.add(listOf(NoBytes("a.zip")))
                    awaitUntil { mine.state.value is AddState.Done }
                    awaitContent()
                    words = words()
                    for (reason in NotAddedReason.entries) assertTrue(getString(reason.words) in words, "$language $reason")
                }
            }
            words
        }
        assertTrue("Choose the zip as the phone app exported it, or unzip it and choose the single files." in shown[0])
        assertTrue("1 recording added and checked" in shown[0], shown[0])
        assertTrue("20 files were not added" in shown[0], shown[0])
    }

    @Test
    fun aRunningImportCanBeStoppedAndTheRestComesBack() = renderTests {
        render {
            val mine = MyFiles(scope, { _, onProgress ->
                onProgress(ImportProgress(ImportProgress.Step.ADDING, 3, 8))
                awaitCancellation()
            })
            show(mine)
            mine.add(listOf(NoBytes("a.zip")))
            awaitUntil { "Adding 3 of 8" in words() }
            assertFalse("Choose files" in words())
            onNodeWithText("Stop adding").performClick()
            awaitUntil { "Stopped. Files added before that are kept." in words() }
            assertTrue("Choose files" in words())
        }
    }

    @Test
    fun droppedFilesAreAddedAndHistoryIsOfferedOnceThereIsSomething() = renderTests {
        render {
            val got = ArrayList<String>()
            var opened = 0
            lateinit var over: (Boolean) -> Unit
            lateinit var drop: (List<ImportSource>) -> Unit
            val mine = MyFiles(scope, { files, _ -> everyReason.also { got += files.map { file -> file.name } } })
            show(mine, Here(1_200, 2), { opened++ }) { onOver, onDropped ->
                over = onOver
                drop = onDropped
                {}
            }
            awaitContent()
            over(true)
            awaitUntil { "Let go to add these files." in words() }
            over(false)
            drop(listOf(NoBytes("a.zip"), NoBytes("b.parquet")))
            awaitUntil { got == listOf("a.zip", "b.parquet") }
            onNodeWithText("History").performScrollTo().performClick()
            assertEquals(1, opened)
        }
        render {
            show(MyFiles(scope, { _, _ -> everyReason }), Here(0, 0))
            awaitContent()
            assertFalse("History" in words())
        }
    }

    @Test
    fun eachDoorSaysWhatToDo() = renderTests {
        for (language in listOf("en", "ar")) {
            inLanguage(language) {
                render {
                    setContent { OpenSensorTheme { DoorScreen(ArchiveDoor.InUse, null, {}) } }
                    awaitContent()
                    assertTrue(getString(Res.string.web_door_in_use) in words())
                    assertTrue(getString(Res.string.web_my_files) in words())
                    assertFalse(getString(Res.string.web_add_choose) in words())
                }
                for (problem in ArchiveProblem.entries) {
                    var again = 0
                    render {
                        setContent { OpenSensorTheme { DoorScreen(ArchiveDoor.Failed(problem), null, { again++ }) } }
                        awaitContent()
                        if (language == "ar") return@render
                        val reloads = problem == ArchiveProblem.NOT_LOADED || problem == ArchiveProblem.NEWER_VERSION
                        assertEquals(reloads, "\nReload" in words(), "$problem")
                        assertEquals(problem == ArchiveProblem.FULL, "space" in words(), "$problem")
                        assertEquals(problem == ArchiveProblem.NOT_LOADED, getString(Res.string.web_door_not_loaded) in words())
                        if (!reloads) {
                            onNodeWithText("Try again").performScrollTo().performClick()
                            assertEquals(1, again)
                        }
                    }
                }
            }
        }
    }
}
