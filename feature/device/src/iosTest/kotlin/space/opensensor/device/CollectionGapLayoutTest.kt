package space.opensensor.device

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.flowOf
import org.jetbrains.compose.resources.stringResource
import space.opensensor.data.protocol.CollectionState
import space.opensensor.data.protocol.S3Flavor
import space.opensensor.data.protocol.S3Target
import space.opensensor.data.protocol.UploadError
import space.opensensor.data.protocol.UploadKind
import space.opensensor.data.protocol.UploadState
import space.opensensor.data.protocol.UploadStatus
import space.opensensor.data.protocol.UploadTarget
import space.opensensor.model.SiteField
import space.opensensor.model.ThingSite
import space.opensensor.settings.DetailLevel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val FILL = "Fill in the owner details"
private const val STORAGE = "Change storage"
private const val ANYWAY = "Upload anyway"
private const val WAIT_MS = 30_000L

/**
 * The question before upload turns on without a Collection, its hint while upload is on, and the way
 * from both to the missing field. Rendered headless on the iOS simulator.
 */
@OptIn(ExperimentalTestApi::class)
class CollectionGapLayoutTest {
    private class PhoneWindow(override val containerSize: IntSize) : WindowInfo {
        override val isWindowFocused = true
    }

    private fun source(collection: CollectionState?, on: Boolean) = UploadSource().apply {
        target = UploadTarget(
            on = on,
            kind = UploadKind.S3,
            complete = true,
            gen = 1,
            s3 = S3Target(flavor = S3Flavor.AWS, region = "eu-central-1", bucket = "things", keyIdSet = true, secretSet = true),
            endpoint = "",
            prefix = "dev",
        )
        status = UploadStatus(state = if (on) UploadState.IDLE else UploadState.OFF, collection = collection)
        site = ThingSite(title = "Osu roof air")
    }

    /** The whole Device page of [source] on a small phone, as iOS hosts it. */
    private fun ComposeUiTest.showPage(source: UploadSource) {
        setContent {
            val scope = rememberCoroutineScope()
            val controller = remember { DeviceConfigController(scope, source, flowOf(DetailLevel.SIMPLE)) }
            MaterialTheme {
                // The window of the test is a wide one, where the cards stand in the middle with room beside them.
                CompositionLocalProvider(LocalWindowInfo provides PhoneWindow(with(LocalDensity.current) { IntSize(320.dp.roundToPx(), 480.dp.roundToPx()) })) {
                    Box(Modifier.size(320.dp, 480.dp)) {
                        DeviceConfigScreen(controller, LanAccess(granted = true, requestable = false), onBack = {}, onPlatformAction = {})
                    }
                }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.tap(label: String) {
        waitUntil("$label shows", WAIT_MS) { onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        onNode(hasText(label) and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
    }

    @Test
    fun eachReasonReadsWithBothChoicesAsButtonsAtDoubleText() {
        for (gap in CollectionGap.entries) {
            runComposeUiTest {
                val taps = mutableListOf<String>()
                var words = ""
                setContent {
                    words = stringResource(gap.words)
                    DoubleText { CollectionGapDialog(gap, onFix = { taps += "fix" }, onUploadAnyway = { taps += "anyway" }, onDismiss = { taps += "cancel" }) }
                }
                waitUntil("the words load", WAIT_MS) { words.isNotEmpty() && onAllNodesWithText(words).fetchSemanticsNodes().isNotEmpty() }
                assertTrue(onNodeWithText("Upload without a summary?").fetchSemanticsNode().config.contains(SemanticsProperties.Heading))
                val main = if (gap.siteField != null) FILL else STORAGE
                for (label in listOf(main, ANYWAY, "Cancel")) {
                    val button = onNode(hasText(label) and hasClickAction())
                    assertEquals(Role.Button, button.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Role), "$gap $label")
                    button.performSemanticsAction(SemanticsActions.OnClick)
                }
                assertEquals(listOf("fix", "anyway", "cancel"), taps, "$gap")
                assertNoTextIsCut()
            }
        }
    }

    @Test
    fun filesTheStoreAlreadyNamesAreWarnedAboutOnlyWhenThereAreAny() {
        for ((taken, words) in listOf(null to null, 0L to null, 1L to "1 file was not uploaded", 3L to "3 files were not uploaded")) {
            runComposeUiTest {
                val source = source(CollectionState.OK, on = true)
                source.status = source.status.copy(taken = taken)
                showPage(source)
                scrollToCard()
                waitUntil("the status shows", WAIT_MS) { onAllNodesWithText("Up to date", substring = true).fetchSemanticsNodes().isNotEmpty() }
                val warnings = onAllNodesWithText("not uploaded, because the store already has", substring = true)
                if (words == null) {
                    waitForIdle()
                    assertEquals(0, warnings.fetchSemanticsNodes().size, "$taken")
                } else {
                    waitUntil("$taken shows", WAIT_MS) { warnings.fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithText(words, substring = true).fetchSemanticsNode()
                    // The sensor only sees the name, so the words claim no difference and no loss.
                    assertEquals(0, onAllNodesWithText("already has another file", substring = true).fetchSemanticsNodes().size, "$taken")
                    assertEquals(0, onAllNodesWithText("already has other files", substring = true).fetchSemanticsNodes().size, "$taken")
                    onNodeWithText("This is normal when you changed the storage", substring = true).fetchSemanticsNode()
                    onNodeWithText("still on the card", substring = true).fetchSemanticsNode()
                }
            }
        }
    }

    @Test
    fun theHintReadsWholeAtDoubleTextForEachReason() {
        for (gap in CollectionGap.entries) {
            runComposeUiTest {
                var fixes = 0
                var words = ""
                setContent {
                    words = stringResource(gap.words)
                    DoubleText {
                        Box(Modifier.width(320.dp).verticalScroll(rememberScrollState())) { CollectionGapNote(gap, canFix = true) { fixes++ } }
                    }
                }
                waitUntil("the hint shows", WAIT_MS) { words.isNotEmpty() && onAllNodesWithText(words).fetchSemanticsNodes().isNotEmpty() }
                onNodeWithText("without a summary people", substring = true).assertDoesNotExist()
                if (gap.siteField != null) tap(FILL) else onNodeWithText(STORAGE).assertDoesNotExist()
                assertEquals(if (gap.siteField != null) 1 else 0, fixes, "$gap")
                assertNoTextIsCut()
            }
        }
    }

    @Test
    fun theHintLeadsToTheOrganisationFieldOfTheSiteCard() = runComposeUiTest {
        showPage(source(CollectionState.NO_PROVIDER, on = true))
        scrollToCard()
        tap(FILL)
        waitUntil("the Organisation field has the focus", WAIT_MS) { onAllNodes(isFocused() and hasText("Organisation")).fetchSemanticsNodes().isNotEmpty() }
        onNode(isFocused() and hasText("Organisation")).assertIsDisplayed()
    }

    @Test
    fun theStorageReasonOpensItsFieldAtSimple() = runComposeUiTest {
        showPage(source(CollectionState.NO_SOURCE_URL, on = true))
        scrollToCard()
        tap(STORAGE)
        waitUntil("the original data link has the focus", WAIT_MS) { onAllNodes(isFocused() and hasText("Original data link")).fetchSemanticsNodes().isNotEmpty() }
        onNode(isFocused() and hasText("Original data link")).assertIsDisplayed()
    }

    @Test
    fun theOriginalDataLinkStaysAtSimpleWhenTheSaveAndItsReadsFail() = runComposeUiTest {
        val source = source(CollectionState.NO_SOURCE_URL, on = true)
        source.afterWrite = {
            source.statusFails = true
            source.readsBeforeFailure = 0
        }
        showPage(source)
        scrollToCard()
        tap(STORAGE)
        val field = hasText("Original data link") and hasSetTextAction()
        waitUntil("the field shows", WAIT_MS) { onAllNodes(field).fetchSemanticsNodes().isNotEmpty() }
        onNode(field).performTextInput("https://example.org/data")
        tap("Save")
        waitUntil("the commit went out", WAIT_MS) { source.sent.any { "up.commit" in it } }
        waitForIdle()
        onNode(field and hasText("https://example.org/data")).assertExists()
    }

    /** As after a rotation, the page follows a pointer set before its list has any item. */
    @Test
    fun theWayToTheSiteCardWaitsForTheFirstLayout() = runComposeUiTest {
        var shown by mutableStateOf(false)
        var reached = false
        val list = LazyListState()
        val source = source(CollectionState.NO_PROVIDER, on = true)
        val upload = DeviceUploadState(supported = true, stored = source.target, status = source.status)
        val state = DeviceConfigUiState(snapshot = source.snapshot.value, upload = upload, pointer = DeviceConfigPointer.Site(SiteField.PROVIDER))
        assertTrue(DeviceSection.Location in state.sections)
        val index = 20 + state.sections.indexOf(DeviceSection.Location)
        setContent {
            FollowPointer(state, list) { if (it == DeviceConfigAction.PointerReached) reached = true }
            if (shown) {
                LazyColumn(Modifier.size(320.dp, 200.dp), state = list) {
                    items(20 + state.sections.size) { Box(Modifier.size(320.dp, 100.dp)) }
                }
            }
        }
        waitForIdle()
        assertFalse(reached, "the list has no items yet")
        shown = true
        waitUntil("the card is reached", WAIT_MS) { reached }
        waitForIdle()
        assertTrue(list.layoutInfo.visibleItemsInfo.any { it.index == index })
    }

    @Test
    fun aKnownReasonIsSaidOnceOnTheCard() = runComposeUiTest {
        showPage(source(CollectionState.NO_PROVIDER, on = true))
        scrollToCard()
        val words = "The sensor will not publish a summary yet. Add the Organisation under About this place."
        waitUntil("the hint shows", WAIT_MS) { onAllNodesWithText(words).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(1, onAllNodesWithText(words).fetchSemanticsNodes().size)
        onNodeWithTag("publish-preview").assertDoesNotExist()
    }

    /** Page 11 `io` is a file the board could not read or no memory to start. It does not say whether the board records. */
    @Test
    fun aFileOrMemoryProblemSaysTheSensorTriesAgainWhileItBacksOff() {
        val note = "The sensor tries again by itself."
        for (state in listOf(UploadState.BACKOFF, UploadState.STOPPED)) {
            runComposeUiTest {
                val source = source(CollectionState.OK, on = true)
                source.status = source.status.copy(state = state, err = UploadError.IO, retrySeconds = 3600)
                showPage(source)
                scrollToCard()
                waitUntil("the error shows", WAIT_MS) { onAllNodesWithText("The sensor has a file or memory problem", substring = true).fetchSemanticsNodes().isNotEmpty() }
                waitForIdle()
                assertEquals(if (state == UploadState.BACKOFF) 1 else 0, onAllNodesWithText(note, substring = true).fetchSemanticsNodes().size, "$state")
                assertNoTextIsCut { it == note || it == "The sensor has a file or memory problem" }
            }
        }
    }

    /** The Cloud upload card is the last item of the page, below the Site card. Its button opens the page with the storage. */
    private fun ComposeUiTest.scrollToCard() {
        val list = SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex)
        waitUntil("the two cards are listed", WAIT_MS) {
            onAllNodes(list).fetchSemanticsNodes().firstOrNull()?.config?.getOrNull(SemanticsProperties.CollectionInfo) != null
        }
        onNode(list).performSemanticsAction(SemanticsActions.ScrollToIndex) { it(1) }
        waitForIdle()
        tap("My own storage")
    }

    @Composable
    private fun DoubleText(content: @Composable () -> Unit) {
        val density = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) { MaterialTheme(content = content) }
    }

    private fun ComposeUiTest.assertNoTextIsCut(only: (String) -> Boolean = { true }) {
        val nodes = onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true).fetchSemanticsNodes()
        var checked = 0
        for (node in nodes) {
            val layouts = mutableListOf<TextLayoutResult>()
            node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
            val layout = layouts.firstOrNull()?.takeIf { only(it.layoutInput.text.text) } ?: continue
            checked++
            val cut = layout.didOverflowHeight || (0 until layout.lineCount).any { layout.isLineEllipsized(it) }
            assertTrue(!cut, "'${layout.layoutInput.text}' is cut")
        }
        assertTrue(checked > 0)
    }
}
