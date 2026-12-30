package space.opensensor.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import space.opensensor.designsystem.MinTouchTarget
import space.opensensor.settings.SettingsRepository
import space.opensensor.uitest.awaitContent
import space.opensensor.uitest.awaitUntil
import space.opensensor.uitest.render
import space.opensensor.uitest.renderTests
import space.opensensor.units.UnitSystem
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Settings rows read as one sentence with their state for TalkBack and VoiceOver (#99): a Storage row
 * is its name and its size, the old format files row its name and its status, and each button says
 * what it acts on. Rendered on the iOS simulator and in a browser.
 */
@OptIn(ExperimentalTestApi::class)
class SettingsRowSemanticsTest {
    private class MemoryStore : DataStore<Preferences> {
        val state = MutableStateFlow(emptyPreferences())
        override val data: Flow<Preferences> = state
        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            transform(state.value).also { state.value = it }
    }

    private class Storage : StorageControls {
        override suspend fun usage() = StorageUsage(sensorFilesBytes = 40 * MB, historyCacheBytes = 3 * MB, mapCacheBytes = 0, temporaryBytes = 0)

        override suspend fun clearHistoryCache() = Unit

        override suspend fun clearMapCache() = Unit

        override suspend fun archiveDays(): OldFilesRange? = null

        override suspend fun findOldFiles(dates: OldFilesChoice) = OldFilesPlan(files = 3, bytes = 15 * MB, things = 1, dates = dates, handle = "plan")

        override suspend fun removeOldFiles(plan: OldFilesPlan) = OldFilesResult(plan.files, plan.bytes, kept = 0)

        override suspend fun removedFiles(): Int = 2

        override suspend fun downloadRemovedAgain() = Unit
    }

    private val scope = CoroutineScope(Job() + Dispatchers.Unconfined)
    private val controller = SettingsController(scope, SettingsRepository(MemoryStore()), Storage())

    @AfterTest
    fun tearDown() = scope.cancel()

    /** Nodes whose merged text is exactly [lines], one per line in order. */
    private fun readsAs(vararg lines: String) = SemanticsMatcher("reads as ${lines.toList()}") { node ->
        node.config.getOrElseNullable(SemanticsProperties.Text) { null }?.map { it.text } == lines.toList()
    }

    @Test
    fun noticesThatDoNotOpenSaySo() = runComposeUiTest {
        var library: () -> String = { error("no file") }
        setContent { MaterialTheme { SettingsScreen(controller, appVersion = "1.0", automaticUnits = UnitSystem.METRIC, libraryList = { library() }) } }
        awaitContent()
        val open = hasClickAction() and hasText("Third-party notices")
        onNode(open).performSemanticsAction(SemanticsActions.OnClick)
        awaitUntil { onAllNodes(hasText("Could not open the text")).fetchSemanticsNodes().size == 1 }
        library = { "{}" }
        onNode(open).performSemanticsAction(SemanticsActions.OnClick)
        awaitContent()
        onAllNodes(hasText("Could not open the text")).assertCountEquals(0)
    }

    @Test
    fun theOldFilesRowReadsAsOneSentenceWithItsStatus() = runComposeUiTest {
        setContent { MaterialTheme { SettingsScreen(controller, appVersion = "1.0", automaticUnits = UnitSystem.METRIC, libraryList = { "{}" }) } }
        awaitContent()
        onAllNodes(readsAs("Old format files")).assertCountEquals(1)
        // The buttons name what they act on. The dates button starts with the dates it shows, so voice
        // control finds it by its visible words.
        onAllNodes(hasClickAction() and SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Choose dates"))).assertCountEquals(1)
        controller.setOldFilesDates(OldFilesChoice.EveryDate)
        awaitContent()
        onNodeWithContentDescription("Find old format files").performSemanticsAction(SemanticsActions.OnClick)
        awaitContent()
        onAllNodes(readsAs("Old format files", "3 files, 15.0 MB")).assertCountEquals(1)
        onAllNodesWithContentDescription("Remove old format files").assertCountEquals(1)
        onAllNodes(hasClickAction() and SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("All dates, Choose dates"))).assertCountEquals(1)
        // The info button keeps its own focus stop beside the merged text.
        onAllNodesWithContentDescription("More about Old format files").assertCountEquals(1)
    }

    /** Find with no chosen dates asks for them, and the question before the removal names what was counted. */
    @Test
    fun theRemovalQuestionNamesTheDatesThatGo() = renderTests {
        for ((choice, words) in listOf(OldFilesChoice.EveryDate to "All dates", OldFilesChoice.Days(OldFilesRange(20_446, 20_450)) to "\u20682025-12-24\u2069 to \u20682025-12-28\u2069")) {
            render {
                setContent { MaterialTheme { SettingsScreen(controller, appVersion = "1.0", automaticUnits = UnitSystem.METRIC, libraryList = { "{}" }) } }
                awaitContent()
                controller.setOldFilesDates(choice)
                awaitContent()
                onNodeWithContentDescription("Find old format files").performSemanticsAction(SemanticsActions.OnClick)
                awaitContent()
                onNodeWithContentDescription("Remove old format files").performSemanticsAction(SemanticsActions.OnClick)
                awaitContent()
                onAllNodes(hasText(words) and hasAnyAncestor(isDialog())).assertCountEquals(1)
            }
        }
    }

    @Test
    fun findWithoutChosenDatesAsksForThem() = runComposeUiTest {
        setContent { MaterialTheme { SettingsScreen(controller, appVersion = "1.0", automaticUnits = UnitSystem.METRIC, libraryList = { "{}" }) } }
        awaitContent()
        onNodeWithContentDescription("Find old format files").performSemanticsAction(SemanticsActions.OnClick)
        awaitContent()
        onAllNodes(hasText("All dates") and hasAnyAncestor(isDialog())).assertCountEquals(1)
        assertEquals(OldFilesState.Idle, controller.oldFiles.value)
    }

    @Test
    fun storageRowsReadTheirNameWithTheirSize() = runComposeUiTest {
        setContent { MaterialTheme { SettingsScreen(controller, appVersion = "1.0", automaticUnits = UnitSystem.METRIC, libraryList = { "{}" }) } }
        awaitContent()
        onAllNodes(readsAs("Sensor files", "40.0 MB")).assertCountEquals(1)
        onAllNodes(readsAs("History cache", "3.0 MB")).assertCountEquals(1)
        onAllNodes(readsAs("Removed files", "2 files")).assertCountEquals(1)
        onAllNodesWithContentDescription("Clear History cache").assertCountEquals(1)
        onAllNodesWithContentDescription("Download again, Removed files").assertCountEquals(1)
    }

    @Test
    fun withoutTheSavedSensorsOnlyTheRowsThatNeedThemGo() = runComposeUiTest {
        val closed = SettingsController(scope, SettingsRepository(MemoryStore()), Storage(), flowOf(false))
        setContent { MaterialTheme { SettingsScreen(closed, appVersion = "1.0", automaticUnits = UnitSystem.METRIC, libraryList = { "{}" }) } }
        awaitContent()
        onAllNodes(readsAs("Sensor files", "40.0 MB")).assertCountEquals(1)
        onAllNodesWithContentDescription("Clear History cache").assertCountEquals(1)
        onAllNodes(isToggleable()).assertCountEquals(1)
        onAllNodesWithContentDescription("Find old format files").assertCountEquals(0)
        onAllNodesWithContentDescription("Download again, Removed files").assertCountEquals(0)
    }

    @Test
    fun eachMergedRowIsAtLeastATouchTargetTall() = runComposeUiTest {
        setContent { MaterialTheme { SettingsScreen(controller, appVersion = "1.0", automaticUnits = UnitSystem.METRIC, libraryList = { "{}" }) } }
        awaitContent()
        val rows = listOf(
            readsAs("Sensor files", "40.0 MB"),
            readsAs("History cache", "3.0 MB"),
            readsAs("Removed files", "2 files"),
            readsAs("Old format files"),
        )
        val minPx = with(density) { MinTouchTarget.toPx() }
        for (row in rows) {
            val node = onAllNodes(row).fetchSemanticsNodes().single()
            assertTrue(node.size.height >= minPx - 0.5f, "${node.config} is ${node.size.height} px, less than $minPx px")
        }
    }

    /** With no address configured the entry shows the bundled text and opens no link. */
    @Test
    fun privacyPolicyShowsTheBundledTextWithoutAnAddress() = runComposeUiTest {
        val opened = mutableListOf<String>()
        setContent { PolicyScreen(PrivacyPolicy.Bundled, opened) }
        awaitContent()
        onNode(hasText("Privacy policy") and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
        awaitUntil { onAllNodes(hasText(ownSection)).fetchSemanticsNodes().isNotEmpty() }
        onAllNodes(hasText(otherSection)).assertCountEquals(0)
        assertEquals(emptyList(), opened)
    }

    @Test
    fun privacyPolicyOpensTheConfiguredAddress() = runComposeUiTest {
        val opened = mutableListOf<String>()
        setContent { PolicyScreen(PrivacyPolicy.Published("https://host.example/privacy"), opened) }
        awaitContent()
        onNode(hasText("Privacy policy") and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(listOf("https://host.example/privacy"), opened)
        onAllNodes(hasText(ownSection)).assertCountEquals(0)
    }

    /** A phone without a browser still shows the policy, and does not call it a draft. */
    @Test
    fun privacyPolicyShowsTheBundledTextWhenNoAppOpensTheAddress() = runComposeUiTest {
        setContent { PolicyScreen(PrivacyPolicy.Published("https://host.example/privacy"), mutableListOf(), opens = false) }
        awaitContent()
        onNode(hasText("Privacy policy") and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
        awaitUntil { onAllNodes(hasText(ownSection)).fetchSemanticsNodes().isNotEmpty() }
        onAllNodes(hasText(otherSection)).assertCountEquals(0)
        onAllNodes(hasText("The web page did not open", substring = true)).assertCountEquals(1)
        onAllNodes(hasText("A draft", substring = true)).assertCountEquals(0)
    }

    @Composable
    private fun PolicyScreen(policy: PrivacyPolicy, opened: MutableList<String>, opens: Boolean = true) {
        val uri = object : UriHandler {
            override fun openUri(uri: String) {
                require(opens) { "no app opens it" }
                opened += uri
            }
        }
        CompositionLocalProvider(LocalUriHandler provides uri) {
            MaterialTheme {
                SettingsScreen(controller, appVersion = "1.0", automaticUnits = UnitSystem.METRIC, libraryList = { "{}" }, privacyPolicy = policy)
            }
        }
    }

    /** A heading that only the policy of this platform has, and one that only the other has. */
    private val sections = listOf("Uploads from your sensor", "What else stays in your browser").let { if (settingsCopy.policyFile.endsWith("-web.md")) it.reversed() else it }
    private val ownSection = sections.first()
    private val otherSection = sections.last()

    private companion object {
        const val MB = 1_048_576L
    }
}
