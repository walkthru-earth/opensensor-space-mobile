package space.opensensor.designsystem

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import space.opensensor.uitest.PhonePage
import space.opensensor.uitest.SmallPhones
import kotlin.test.assertEquals

/** The line under a help that leads to another page. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class InfoLinkTest {
    @Test
    fun theLineClosesTheHelpAndThenOpensItsPage() {
        for (phone in SmallPhones) {
            val did = mutableListOf<String>()
            PhonePage(phone) {
                OpenSensorTheme {
                    InfoSheetContent(InfoContent("Help", "One", "Two"), closeLabel = "Close", onDismiss = { did += "close" }, link = InfoLink("Privacy, at the end of Settings") { did += "open" })
                }
            }.use { page ->
                page.settle()
                assertEquals(emptyList(), page.cutTexts())
                val line = page.nodes(merged = true).single { node -> node.config.contains(SemanticsActions.OnClick) && node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { "Privacy" in it.text } }
                page.tap(line.boundsInRoot.center)
                page.settle()
                assertEquals(listOf("close", "open"), did)
            }
        }
    }
}
