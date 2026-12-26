package space.opensensor.web

import space.opensensor.shell.TopTab
import kotlin.test.Test
import kotlin.test.assertEquals

class WebRouteTest {
    @Test
    fun eachTabOfThePageHasAnAddressThatLeadsBackToIt() {
        for (tab in listOf(TopTab.DISCOVER, TopTab.SETTINGS)) assertEquals(tab, WebRoute.tabOf(WebRoute.hashOf(tab)))
    }

    @Test
    fun anEmptyOrUnknownAddressIsDiscover() {
        for (hash in listOf("", "#", "#devices", "#settings/x")) assertEquals(TopTab.DISCOVER, WebRoute.tabOf(hash), hash)
    }
}
