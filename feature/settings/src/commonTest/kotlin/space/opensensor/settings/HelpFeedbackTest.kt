package space.opensensor.settings

import kotlin.test.Test
import kotlin.test.assertEquals

class HelpFeedbackTest {
    /** The owner has not given an address. Set it in HelpFeedback.kt and change this line with it. */
    @Test
    fun noAddressIsSetYet() = assertEquals("", SUPPORT_EMAIL)

    @Test
    fun theDraftHoldsOnlyTheVersionsAndTheModel() {
        assertEquals(
            "mailto:help@example.org?subject=opensensor.space%20feedback" +
                "&body=%0D%0A%0D%0AApp%201.2%0D%0ASystem%20Android%2014%0D%0APhone%20Acme%20One%2B",
            feedbackMailto("help@example.org", "1.2", PhoneDetails("Android 14", "Acme One+")),
        )
    }
}
