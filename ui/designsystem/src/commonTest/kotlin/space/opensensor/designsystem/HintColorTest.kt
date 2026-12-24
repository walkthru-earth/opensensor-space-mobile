package space.opensensor.designsystem

import androidx.compose.ui.graphics.Color
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class HintColorTest {
    @Test
    fun onlySixHexDigitsAreAColour() {
        assertEquals(Color(0xFFC8A165), hintColor("C8A165"))
        assertEquals(Color(0xFFC8A165), hintColor("#c8a165"))
        for (text in listOf(null, "", "teal", "FFF", "GGGGGG", "-12345", "FFC8A165")) assertNull(hintColor(text), "$text")
    }
}
