package space.opensensor.designsystem

import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals

class PageSidesTest {
    @Test
    fun aPhoneKeepsItsSidesAndATabletKeepsThePageInTheMiddle() {
        for (phone in listOf(280, 320, 412, 720)) assertEquals(ScreenPadding, pageSides(phone.dp), "$phone dp")
        for (tablet in listOf(800, 1000, 1280)) assertEquals(PageWidth - ScreenPadding * 2, tablet.dp - pageSides(tablet.dp) * 2, "$tablet dp")
    }
}
