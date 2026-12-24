package space.opensensor.debug

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class RawCommandFieldTest {
    @Test
    fun hexTypedWithArabicOrPersianDigitsIsLatin() = runComposeUiTest {
        var controller: DebugController? = null
        setContent {
            val scope = rememberCoroutineScope()
            val shown = controller ?: DebugController(scope, FakeSource()).also { controller = it }
            MaterialTheme { DebugScreen(shown, address = "AA", developer = true, onBack = {}) }
        }
        onNode(hasScrollToNodeAction()).performScrollToNode(hasSetTextAction())
        onNode(hasSetTextAction()).performTextClearance()
        onNode(hasSetTextAction()).performTextInput("٠١ ۰۲ 0a")
        assertEquals("01 02 0a", onNode(hasSetTextAction()).fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text)
    }
}
