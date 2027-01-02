package space.opensensor.web

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.getString
import space.opensensor.archive.ArchiveKey
import space.opensensor.data.local.database.DatabaseEra
import space.opensensor.data.local.database.DeleteResult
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

    private fun ComposeUiTest.show(mine: MyFiles, here: Here? = null, onHistory: () -> Unit = {}, deleting: Deleting = Deleting(scope) { DeleteResult.DONE }, left: DeleteResult? = null, keeping: Keeping = Keeping({ true }, { true }), drops: ((Boolean) -> Unit, (List<ImportSource>) -> Unit) -> (() -> Unit) = { _, _ -> {} }) =
        setContent { OpenSensorTheme { MyFilesScreen(mine, deleting, left, here, {}, onHistory, {}, keeping, drops) } }

    private val everyReason = ImportResult(
        listOf(ArchiveKey("t1", "year=2026/month=10/day=24/data_1300.parquet")),
        listOf(ArchiveKey("t1", "year=2026/month=10/day=24/data_1330.parquet")),
        NotAddedReason.entries.map { NotAdded("$it.parquet", null, it) },
    )

    private fun sensor(thing: String, board: String?, recordings: Int) = HereSensor(thing, board, (1..recordings).associate { ArchiveKey(thing, "$it.parquet") to "hash $it" })

    private val two = Here(listOf(sensor("aaaaaaaa-1", "Board A", 2), sensor("bbbbbbbb-2", null, 1)))

    /** Without a recording the page says how to get one. With the first one it is gone. */
    @Test
    fun anEmptyPageSaysHowTheFilesGetHere() = renderTests {
        for (language in listOf("en" to listOf("My devices", "Save zip to…", "only be reached with the phone app"), "ar" to listOf("أجهزتي", "حفظ ملف zip في…", "من تطبيق الموبايل بس"))) {
            inLanguage(language.first) {
                render {
                    var here by mutableStateOf<Here?>(null)
                    val deleting = Deleting(scope) { DeleteResult.DONE }
                    setContent { OpenSensorTheme { MyFilesScreen(MyFiles(scope, { _, _ -> everyReason }), deleting, null, here, {}, {}, {}, Keeping({ true }, { true })) { _, _ -> {} } } }
                    awaitContent()
                    assertFalse(language.second.first() in words(), "it waits until the files are read")
                    here = Here(emptyList())
                    awaitUntil { language.second.all { it in words() } }
                    here = two
                    awaitUntil { language.second.none { it in words() } }
                }
            }
        }
    }

    @Test
    fun aDeletionIsConfirmedFirstAndItsWordsStay() = renderTests {
        render {
            val asked = ArrayList<ToDelete>()
            val go = CompletableDeferred<Unit>()
            val deleting = Deleting(scope) { asked += it; go.await(); DeleteResult.TRACES_LEFT }
            var here by mutableStateOf(two)
            var left by mutableStateOf<DeleteResult?>(null)
            setContent { OpenSensorTheme { MyFilesScreen(MyFiles(scope, { _, _ -> everyReason }), deleting, left, here, {}, {}, {}, Keeping({ true }, { true })) { _, _ -> {} } } }
            awaitContent()
            onNodeWithContentDescription("Delete the files of Board A").performScrollTo().performClick()
            awaitUntil { "Delete the files of Board A from this browser?" in words() }
            onNodeWithText("Cancel").performClick()
            awaitUntil { "from this browser?" !in words() }
            assertEquals(emptyList(), asked)

            onNodeWithText("Delete all files").performScrollTo().performClick()
            awaitUntil { "Your settings, theme, language and the last place on the map stay" in words() }
            onNodeWithText("Cancel").performClick()
            awaitUntil { "from this browser?" !in words() }

            onNodeWithContentDescription("Delete the files of Board A").performScrollTo().performClick()
            awaitUntil { "from this browser?" in words() }
            onNode(hasText("Delete") and hasClickAction() and hasAnyAncestor(isDialog())).performClick()
            awaitUntil { "Deleting. This can take a while." in words() }
            onNodeWithText("Delete all files").assertIsNotEnabled()
            here = Here(emptyList())
            left = DeleteResult.TRACES_LEFT
            go.complete(Unit)
            awaitUntil { "some of its averages may still be found on this device" in words() }
            assertEquals(listOf<ToDelete>(two.sensors[0].toDelete), asked)
        }
    }

    @Test
    fun aQuestionClosesWhenItsFilesChangeAndDoesNotComeBack() = renderTests {
        val (a, b) = two.sensors
        val moreOfA = Here(listOf(sensor(a.thing, a.board, 3), b))
        val question = "from this browser?"
        val open = ArrayList<String>()
        for ((all, later) in listOf(true to moreOfA, true to Here(listOf(a)), false to moreOfA, false to Here(listOf(b)))) {
            render {
                val asked = ArrayList<ToDelete>()
                val deleting = Deleting(scope) { asked += it; DeleteResult.DONE }
                var here by mutableStateOf(two)
                setContent { OpenSensorTheme { MyFilesScreen(MyFiles(scope, { _, _ -> everyReason }), deleting, null, here, {}, {}, {}, Keeping({ true }, { true })) { _, _ -> {} } } }
                awaitContent()
                (if (all) onNodeWithText("Delete all files") else onNodeWithContentDescription("Delete the files of Board A")).performScrollTo().performClick()
                awaitUntil { question in words() }
                here = later
                awaitContent()
                if (question in words()) open += "all $all, ${later.sensors.map { it.recordings }}"
                here = two
                awaitContent()
                if (question in words()) open += "all $all, ${later.sensors.map { it.recordings }}, back"
                assertEquals(emptyList(), asked)
            }
        }
        assertEquals(emptyList(), open, "still asks")
    }

    @Test
    fun aQuestionAboutOneSensorStaysWhenOnlyAnotherOneChanges() = renderTests {
        render {
            val (a, b) = two.sensors
            val asked = ArrayList<ToDelete>()
            val deleting = Deleting(scope) { asked += it; DeleteResult.DONE }
            var here by mutableStateOf(two)
            setContent { OpenSensorTheme { MyFilesScreen(MyFiles(scope, { _, _ -> everyReason }), deleting, null, here, {}, {}, {}, Keeping({ true }, { true })) { _, _ -> {} } } }
            awaitContent()
            onNodeWithContentDescription("Delete the files of Board A").performScrollTo().performClick()
            awaitUntil { "Delete the files of Board A from this browser?" in words() }
            here = Here(listOf(a, sensor(b.thing, b.board, 2)))
            awaitContent()
            onNode(hasText("Delete") and hasClickAction() and hasAnyAncestor(isDialog())).performClick()
            awaitUntil { asked.isNotEmpty() }
            assertEquals(listOf<ToDelete>(a.toDelete), asked)
        }
    }

    @Test
    fun everyEndOfADeletionHasItsOwnWordsInBothLanguages() = renderTests {
        assertEquals(DeleteResult.entries.size, DeleteResult.entries.map { it.words.key }.toSet().size)
        for (language in listOf("en", "ar")) {
            inLanguage(language) {
                for (result in DeleteResult.entries) {
                    render {
                        val deleting = Deleting(scope) { result }
                        show(MyFiles(scope, { _, _ -> everyReason }), two, deleting = deleting, left = result.takeIf { it == DeleteResult.UNFINISHED || it == DeleteResult.TRACES_LEFT })
                        deleting.start(two.toDelete)
                        awaitUntil { deleting.state.value == DeleteState.Ended(result) }
                        awaitContent()
                        assertTrue(getString(result.words) in words(), "$language $result")
                    }
                }
            }
        }
    }

    /** Also what a deletion of an earlier visit left, and with no file here any more the button its words name. */
    @Test
    fun whatADeletionLeftIsSaidUntilItIsGone() = renderTests {
        for (left in listOf(DeleteResult.UNFINISHED, DeleteResult.TRACES_LEFT)) {
            for (here in listOf(two, Here(emptyList()))) {
                render {
                    show(MyFiles(scope, { _, _ -> everyReason }), here, left = left)
                    awaitContent()
                    assertTrue(getString(left.words) in words(), "$left")
                    onNodeWithText("Delete all files").performScrollTo().assertIsDisplayed()
                }
            }
        }
    }

    @Test
    fun anOpenThatTakesLongOffersAnotherTryAndNoDeletion() = renderTests {
        for ((door, offers) in listOf(ArchiveDoor.Opening to false, ArchiveDoor.StillOpening to true)) {
            render {
                var again = 0
                setContent { OpenSensorTheme { DoorScreen(door, null, { again++ }, Deleting(scope) { DeleteResult.DONE }, null) } }
                awaitContent()
                assertTrue("Opening your files" in words())
                assertEquals(offers, "Try again" in words(), "$door")
                assertFalse("Delete all files" in words(), "$door")
                if (offers) onNodeWithText("Try again").performClick()
                waitForIdle()
                assertEquals(if (offers) 1 else 0, again)
            }
        }
    }

    /** A door never says that nothing was deleted, since it cannot know. In History and Files it offers no deletion. */
    @Test
    fun aFailedDoorSaysThatADeletionIsNotFinished() = renderTests {
        val doors = ArchiveProblem.entries.map { ArchiveDoor.Failed(it) } + ArchiveDoor.Failed(ArchiveProblem.OTHER, DAMAGED) + ArchiveDoor.InUse
        val ended = Deleting(scope) { DeleteResult.UNFINISHED }.apply { start(two.toDelete) }
        for (door in doors) {
            for ((deleting, left) in listOf(ended to DeleteResult.UNFINISHED, ended to null, Deleting(scope) { DeleteResult.DONE } to DeleteResult.UNFINISHED, Deleting(scope) { DeleteResult.DONE } to null)) {
                render {
                    setContent { OpenSensorTheme { DoorScreen(door, {}, {}, deleting, left) } }
                    awaitContent()
                    assertEquals(left != null, UNFINISHED_AT_THE_DOOR in words(), "$door $left")
                    assertFalse("Nothing was deleted" in words(), "$door")
                    assertFalse("Delete all files" in words(), "$door")
                }
            }
        }
    }

    /** A later try finished it, so neither its words nor its offer stay, with new files or with none. */
    @Test
    fun aDeletionThatALaterTryFinishedIsNoLongerSaid() = renderTests {
        for (result in listOf(DeleteResult.UNFINISHED, DeleteResult.TRACES_LEFT)) {
            val said = getString(result.words)
            render {
                val deleting = Deleting(scope) { result }.apply { start(two.toDelete) }
                var here by mutableStateOf(Here(emptyList()))
                var left by mutableStateOf<DeleteResult?>(result)
                setContent { OpenSensorTheme { MyFilesScreen(MyFiles(scope, { _, _ -> everyReason }), deleting, left, here, {}, {}, {}, Keeping({ true }, { true })) { _, _ -> {} } } }
                awaitUntil { said in words() && "Delete all files" in words() }
                left = null
                awaitUntil { said !in words() }
                assertFalse("Delete all files" in words(), "$result")
                here = two
                awaitUntil { "Board A" in words() }
                assertFalse(said in words(), "$result")
            }
        }
    }

    @Test
    fun aDeletionClearsTheResultOfTheImport() = renderTests {
        render {
            val mine = MyFiles(scope, { _, _ -> everyReason })
            val deleting = Deleting(scope, mine::forget) { DeleteResult.DONE }
            show(mine, two, deleting = deleting)
            mine.add(listOf(NoBytes("a.zip")))
            awaitUntil { "1 recording added and checked" in words() }
            deleting.start(two.toDelete)
            awaitUntil { "The files are deleted." in words() }
            assertFalse("added and checked" in words())
        }
    }

    @Test
    fun anImportThatCouldNotBeginSaysWhatHelps() = renderTests {
        for ((unfinished, helps) in listOf(false to "Reload this page", true to "Make room on this device")) {
            render {
                val mine = MyFiles(scope, { _, _ -> throw ImportNotStarted(IllegalStateException(), unfinished) })
                show(mine)
                mine.add(listOf(NoBytes("a.zip")))
                awaitUntil { "Nothing was added" in words() && helps in words() }
            }
        }
    }

    @Test
    fun theBrowserIsAskedToKeepTheFilesOnlyByTheButton() = renderTests {
        render {
            var asked = 0
            val answer = CompletableDeferred<Unit>()
            show(MyFiles(scope, { _, _ -> everyReason }), two, keeping = Keeping({ false }, { (++asked == 2).also { if (!it) answer.await() } }))
            awaitContent()
            assertEquals(0, asked)
            assertTrue("may delete these files" in words())
            onNodeWithText("Ask the browser to keep them").performScrollTo().performClick()
            // Firefox waits for the person, and says no to a second question meanwhile.
            awaitUntil { asked == 1 }
            onNodeWithText("Ask the browser to keep them").assertIsNotEnabled().performClick()
            assertEquals(1, asked)
            answer.complete(Unit)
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

    /** Stopping takes effect at the next pause, and a stopped import may still store what it holds. */
    @Test
    fun noImportBeginsWhileAStoppedOneStillEnds() = renderTests {
        val go = CompletableDeferred<Unit>()
        var began = 0
        val mine = MyFiles(scope, { _, _ ->
            began++
            try {
                awaitCancellation()
            } finally {
                withContext(NonCancellable) { go.await() }
            }
        })
        val file = listOf(NoBytes("a.zip"))
        render {
            show(mine)
            mine.add(file)
            awaitUntil { began == 1 }
            mine.stop()
            mine.add(file)
            // Time for a second one to begin.
            withContext(Dispatchers.Default) { delay(300) }
            assertEquals(1, began)
            assertTrue(mine.state.value is AddState.Running)
            go.complete(Unit)
            awaitUntil { mine.state.value == AddState.Stopped }
            mine.add(file)
            awaitUntil { began == 2 }
            mine.stop()
        }
    }

    @Test
    fun aRefusedTryLeavesTheWordsAndTheButtonOfAnUnfinishedDeletion() = renderTests {
        for (refused in listOf(DeleteResult.BUSY, DeleteResult.FAILED, DeleteResult.IN_USE, DeleteResult.NOT_OPEN)) {
            render {
                val deleting = Deleting(scope) { refused }
                show(MyFiles(scope, { _, _ -> everyReason }), Here(emptyList()), deleting = deleting, left = DeleteResult.UNFINISHED)
                deleting.start(two.toDelete)
                awaitUntil { deleting.state.value == DeleteState.Ended(refused) }
                awaitContent()
                assertTrue(getString(refused.words) in words(), "$refused")
                assertTrue(getString(DeleteResult.UNFINISHED.words) in words(), "$refused")
                onNodeWithText("Delete all files").assertExists()
            }
        }
        assertEquals(listOf(DeleteResult.DONE, DeleteResult.UNFINISHED), DeleteState.Ended(DeleteResult.DONE).ends(DeleteResult.UNFINISHED))
        assertEquals(emptyList(), DeleteState.Running.ends(DeleteResult.UNFINISHED))
    }

    @Test
    fun filesAddedDuringADeletionAreNotSaidToBeDeleted() = renderTests {
        for ((result, end) in listOf(DeleteResult.DONE to DeleteState.Idle, DeleteResult.FAILED to DeleteState.Ended(DeleteResult.FAILED))) {
            val go = CompletableDeferred<Unit>()
            val deleting = Deleting(scope) { go.await(); result }
            render {
                show(MyFiles(scope, { _, _ -> everyReason }), two, deleting = deleting)
                deleting.start(two.toDelete)
                deleting.forget()
                assertEquals(DeleteState.Running, deleting.state.value)
                go.complete(Unit)
                awaitUntil { deleting.state.value == end }
                deleting.start(two.toDelete)
                awaitUntil { deleting.state.value == DeleteState.Ended(result) }
            }
        }
    }

    @Test
    fun onANarrowPageTheDeletionAndItsEndComeIntoView() = renderTests {
        render {
            val go = CompletableDeferred<Unit>()
            val deleting = Deleting(scope) { go.await(); DeleteResult.FAILED }
            val many = Here(List(12) { sensor("aaaaaaaa-$it", "Board $it", 2) })
            setContent {
                OpenSensorTheme {
                    Box(Modifier.size(360.dp, 500.dp)) { MyFilesScreen(MyFiles(scope, { _, _ -> everyReason }), deleting, null, many, {}, {}, {}, Keeping({ true }, { true })) { _, _ -> {} } }
                }
            }
            awaitContent()
            onNodeWithText("Delete all files").performScrollTo().performClick()
            awaitUntil { "from this browser?" in words() }
            onNode(hasText("Delete") and hasClickAction() and hasAnyAncestor(isDialog())).performClick()
            awaitUntil { "Deleting. This can take a while." in words() }
            waitForIdle()
            onNodeWithText("Deleting. This can take a while.").assertIsDisplayed()
            onNodeWithText("Delete all files").performScrollTo()
            go.complete(Unit)
            awaitUntil { "Nothing was deleted" in words() }
            waitForIdle()
            onNodeWithText("The browser could not start the deletion. Nothing was deleted.").assertIsDisplayed()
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
            show(mine, Here(listOf(sensor("t1", null, 1_200))), { opened++ }) { onOver, onDropped ->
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
            show(MyFiles(scope, { _, _ -> everyReason }), Here(emptyList()))
            awaitContent()
            assertFalse("History" in words())
        }
    }

    /** The person was asked about the first one, so a yes may not count for the second. */
    @Test
    fun theDialogClosesWhenTheDoorOffersAnotherDatabase() = renderTests {
        render {
            val asked = ArrayList<ToDelete>()
            val deleting = Deleting(scope) { asked += it; DeleteResult.FAILED }
            var damaged by mutableStateOf(DAMAGED)
            setContent { OpenSensorTheme { DoorScreen(ArchiveDoor.Failed(ArchiveProblem.OTHER, damaged), null, {}, deleting, null) } }
            awaitContent()
            onNodeWithText("Delete all files").performScrollTo().performClick()
            awaitUntil { "Delete all files from this browser?" in words() }
            damaged = DAMAGED.copy(made = 1)
            awaitContent()
            assertFalse("Delete all files from this browser?" in words())
            assertEquals(emptyList(), asked)
        }
    }

    @Test
    fun aDamagedDatabaseOffersToDeleteEverything() = renderTests {
        render {
            val asked = ArrayList<ToDelete>()
            val go = CompletableDeferred<Unit>()
            val deleting = Deleting(scope) { asked += it; go.await(); DeleteResult.UNFINISHED }
            setContent { OpenSensorTheme { DoorScreen(ArchiveDoor.Failed(ArchiveProblem.OTHER, DAMAGED), null, {}, deleting, DeleteResult.UNFINISHED) } }
            awaitContent()
            onNodeWithText("Delete all files").performScrollTo().performClick()
            awaitUntil { "Delete all files from this browser?" in words() }
            assertEquals(emptyList(), asked)
            onNode(hasText("Delete") and hasClickAction() and hasAnyAncestor(isDialog())).performClick()
            awaitUntil { "Deleting. This can take a while." in words() }
            onNodeWithText("Try again").assertIsNotEnabled()
            onNodeWithText("Delete all files").assertIsNotEnabled()
            go.complete(Unit)
            awaitUntil { UNFINISHED_AT_THE_DOOR in words() }
            assertEquals(listOf<ToDelete>(ToDelete.Damaged(DAMAGED)), asked)
        }
        for (door in ArchiveProblem.entries.map { ArchiveDoor.Failed(it) } + ArchiveDoor.InUse) {
            render {
                setContent { OpenSensorTheme { DoorScreen(door, null, {}, Deleting(scope) { DeleteResult.DONE }, null) } }
                awaitContent()
                assertFalse("Delete all files" in words(), "$door")
            }
        }
    }

    @Test
    fun eachDoorSaysWhatToDo() = renderTests {
        for (language in listOf("en", "ar")) {
            inLanguage(language) {
                render {
                    setContent { OpenSensorTheme { DoorScreen(ArchiveDoor.InUse, null, {}, Deleting(scope) { DeleteResult.DONE }, null) } }
                    awaitContent()
                    assertTrue(getString(Res.string.web_door_in_use) in words())
                    assertTrue(getString(Res.string.web_my_files) in words())
                    assertFalse(getString(Res.string.web_add_choose) in words())
                }
                for (problem in ArchiveProblem.entries) {
                    var again = 0
                    render {
                        setContent { OpenSensorTheme { DoorScreen(ArchiveDoor.Failed(problem), null, { again++ }, Deleting(scope) { DeleteResult.DONE }, null) } }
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

    private companion object {
        val DAMAGED = DatabaseEra(opened = 1, made = 0)
        const val UNFINISHED_AT_THE_DOOR = "A deletion is not finished."
    }
}
