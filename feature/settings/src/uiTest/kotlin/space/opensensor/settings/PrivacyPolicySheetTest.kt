package space.opensensor.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithText
import space.opensensor.uitest.awaitUntil
import space.opensensor.uitest.render
import space.opensensor.uitest.renderTests
import kotlin.test.Test
import kotlin.test.assertEquals

/** The bundled policy calls itself a draft only while a detail is missing. */
@OptIn(ExperimentalTestApi::class)
class PrivacyPolicySheetTest {
    private val draft = "A draft, not published yet. Details that are not set yet are left out. Tap a heading to read it. The text is in English."
    private val plain = "Tap a heading to read it. The text is in English."
    private val copy = "The web page did not open, so this is the copy in the app. Tap a heading to read it. The text is in English."

    @Test
    fun theIntroSaysDraftOnlyWhileADetailIsMissing() = renderTests {
        for ((date, published, intro) in listOf(Triple("[date]", false, draft), Triple("1 March 2027", false, plain), Triple("1 March 2027", true, copy))) {
            render {
                setContent {
                    MaterialTheme {
                        PrivacyPolicySheet(published, onFailed = {}, onDismiss = {}) { "Set [the date].\n\n## Publisher\n\n- Effective date $date.\n- Publisher Acme.\n" }
                    }
                }
                awaitUntil { onAllNodesWithText("Publisher").fetchSemanticsNodes().isNotEmpty() }
                for (each in listOf(draft, plain, copy)) assertEquals(if (each == intro) 1 else 0, onAllNodesWithText(each).fetchSemanticsNodes().size, "$date $published, $each")
            }
        }
    }
}
