package space.opensensor.device

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.flowOf
import org.jetbrains.compose.resources.stringResource
import space.opensensor.data.protocol.CollectionState
import space.opensensor.data.protocol.S3Flavor
import space.opensensor.data.protocol.S3Target
import space.opensensor.data.protocol.UploadKind
import space.opensensor.data.protocol.UploadState
import space.opensensor.data.protocol.UploadStatus
import space.opensensor.data.protocol.UploadTarget
import space.opensensor.model.ThingSite
import space.opensensor.settings.DetailLevel
import kotlin.test.Test
import kotlin.test.assertEquals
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
                Box(Modifier.size(320.dp, 480.dp)) {
                    DeviceConfigScreen(controller, LanAccess(granted = true, requestable = false), onBack = {}, onPlatformAction = {})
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
    fun aKnownReasonIsSaidOnceOnTheCard() = runComposeUiTest {
        showPage(source(CollectionState.NO_PROVIDER, on = true))
        scrollToCard()
        val words = "The sensor will not publish a summary yet. Add the Organisation in the Site card."
        waitUntil("the hint shows", WAIT_MS) { onAllNodesWithText(words).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(1, onAllNodesWithText(words).fetchSemanticsNodes().size)
        onNodeWithTag("publish-preview").assertDoesNotExist()
    }

    /** The Cloud upload card is the last item of the page, below the Site card. */
    private fun ComposeUiTest.scrollToCard() {
        val list = SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex)
        waitUntil("the two cards are listed", WAIT_MS) {
            onAllNodes(list).fetchSemanticsNodes().firstOrNull()?.config?.getOrNull(SemanticsProperties.CollectionInfo) != null
        }
        onNode(list).performSemanticsAction(SemanticsActions.ScrollToIndex) { it(1) }
        waitForIdle()
    }

    @Composable
    private fun DoubleText(content: @Composable () -> Unit) {
        val density = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) { MaterialTheme(content = content) }
    }

    private fun ComposeUiTest.assertNoTextIsCut() {
        val nodes = onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true).fetchSemanticsNodes()
        assertTrue(nodes.isNotEmpty())
        for (node in nodes) {
            val layouts = mutableListOf<TextLayoutResult>()
            node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
            val layout = layouts.firstOrNull() ?: continue
            val cut = layout.didOverflowHeight || (0 until layout.lineCount).any { layout.isLineEllipsized(it) }
            assertTrue(!cut, "'${layout.layoutInput.text}' is cut")
        }
    }
}
