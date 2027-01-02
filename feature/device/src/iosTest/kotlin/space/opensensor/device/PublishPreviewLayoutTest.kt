package space.opensensor.device

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import space.opensensor.data.history.OpenSensorFooter
import space.opensensor.data.protocol.CollectionState
import space.opensensor.data.protocol.S3Flavor
import space.opensensor.data.protocol.S3Style
import space.opensensor.data.protocol.S3Target
import space.opensensor.data.protocol.UploadKind
import space.opensensor.data.protocol.UploadTarget
import space.opensensor.model.ThingSite
import space.opensensor.stac.CollectionPreview
import space.opensensor.stac.ThingOwner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The publish preview of the Cloud upload card (#266) reads its facts in order, one element each, and
 * keeps every text whole inside the card at 200 percent font on a 320 dp phone, the summary file
 * included. A refusal reads its reason. Rendered headless on the iOS simulator.
 */
@OptIn(ExperimentalTestApi::class)
class PublishPreviewLayoutTest {
    private val target = UploadTarget(
        kind = UploadKind.S3,
        s3 = S3Target(flavor = S3Flavor.AWS, region = "eu-central-1", bucket = "osu-school-air-quality-archive", style = S3Style.VIRTUAL),
        endpoint = "",
        prefix = "dev/roof",
        hostName = "Walkthru.Earth",
        hostUrl = "https://walkthru.earth",
        sourceUrl = "https://opensensor.space/things/osu-school-roof",
    )
    private val site = ThingSite(title = "Osu school roof air", provider = "Osu school", url = "https://example.org/osu", description = "Air on the roof.")

    private val ready = CollectionPreview.of(assertNotNull(ThingOwner.of(site, target)), "3f2b9c1e-6a7d-4e58-9b1c-2d4f6a8e0c13", OpenSensorFooter.Mobility.FIXED)

    private val hasAnyText = SemanticsMatcher.keyIsDefined(SemanticsProperties.Text)

    private fun ComposeUiTest.show(preview: CollectionPreview, fontScale: Float = 2f) {
        setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = fontScale)) {
                // The card is a LazyColumn item on the device screen, so its height is unbounded there. The
                // scroll gives it the same here, where the simulator window would cut the double size text.
                MaterialTheme { Box(Modifier.width(320.dp).verticalScroll(rememberScrollState()).testTag("card")) { PublishPreviewPanel(preview) } }
            }
        }
    }

    @Test
    fun theFactsReadInOrderAsOneElementEach() = runComposeUiTest {
        show(ready, fontScale = 1f)
        val merged = onAllNodes(hasAnyText).fetchSemanticsNodes().map { it.config[SemanticsProperties.Text].joinToString(", ") { t -> t.text } }
        val labels = listOf("Site name", "Published by", "Hosted by", "Copy of", "Files go to", "License")
        val at = labels.map { label -> merged.indexOfFirst { it.startsWith(label) } }
        assertTrue(at.all { it >= 0 }, "missing a fact in $merged")
        assertEquals(at.sorted(), at, "facts out of order in $merged")
        assertTrue(merged.any { it == "Site name, Osu school roof air" }, "the title fact is not one element in $merged")
    }

    @Test
    fun everyTextStaysWholeAtDoubleTextWithTheFileOpen() = runComposeUiTest {
        show(ready)
        onNodeWithText("Show the summary file").performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
        onNodeWithTag("publish-json").assertExists()
        onNode(hasText("Copy the summary file")).assertExists()
        assertEveryTextFits(minTexts = 12)
    }

    @Test
    fun aNewSavedSiteGivesTheCardANewPreview() = runComposeUiTest {
        var state by mutableStateOf(
            DeviceConfigUiState(
                site = DeviceSiteState(supported = true, stored = site, draft = site),
                upload = DeviceUploadState(supported = true, stored = target.copy(complete = true)),
            ),
        )
        var shown: CollectionPreview? = null
        setContent { shown = rememberPublishPreview(state) }
        waitForIdle()
        assertEquals("Osu school roof air", (shown as? CollectionPreview.Ready)?.title)

        state = state.copy(site = state.site.copy(stored = site.copy(title = "Osu school yard air")))
        waitForIdle()
        assertEquals("Osu school yard air", (shown as? CollectionPreview.Ready)?.title, "the card kept the old site")
    }

    @Test
    fun aRefusalReadsItsReason() = runComposeUiTest {
        show(CollectionPreview.Refused(CollectionState.NO_PROVIDER))
        onNodeWithText("The sensor will not publish a summary yet. Add the Organisation under About this place.").assertExists()
        assertEveryTextFits(minTexts = 2)
    }

    private fun ComposeUiTest.assertEveryTextFits(minTexts: Int) {
        val card = onNodeWithTag("card").getUnclippedBoundsInRoot()
        val nodes = onAllNodes(hasAnyText, useUnmergedTree = true)
        val count = nodes.fetchSemanticsNodes().size
        assertTrue(count >= minTexts, "only $count texts on the card")
        for (i in 0 until count) {
            val node = nodes[i]
            val config = node.fetchSemanticsNode().config
            val text = config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString { it.text }
            val bounds = node.getUnclippedBoundsInRoot()
            assertTrue(bounds.left >= card.left && bounds.right <= card.right, "'$text' runs past the card, $bounds in $card")
            val layouts = mutableListOf<TextLayoutResult>()
            if (SemanticsActions.GetTextLayoutResult in config) {
                assertTrue(config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts) == true, "'$text' gave no layout")
            }
            layouts.firstOrNull()?.let {
                val ellipsized = (0 until it.lineCount).any { line -> it.isLineEllipsized(line) }
                assertTrue(!it.didOverflowHeight && !ellipsized, "'$text' is cut")
            }
        }
    }
}
