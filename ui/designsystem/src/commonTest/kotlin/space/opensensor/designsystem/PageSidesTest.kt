package space.opensensor.designsystem

import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals

class PageSidesTest {
    @Test
    fun anUprightPhoneKeepsItsSidesAndAWiderWindowKeepsThePageInTheMiddle() {
        for (phone in listOf(280, 320, 412, 720)) assertEquals(ScreenPadding, pageSides(phone.dp), "$phone dp")
        for (tablet in listOf(800, 1000, 1280)) assertEquals(PageWidth - ScreenPadding * 2, tablet.dp - pageSides(tablet.dp) * 2, "$tablet dp")
    }

    /** Long empty rows are no better on a phone, so its page is limited too. */
    @Test
    fun aPhoneOnItsSideIsAWideWindow() {
        assertEquals(listOf(56.dp, 113.5.dp), listOf(800.dp, 915.dp).map(::pageSides))
    }
}
