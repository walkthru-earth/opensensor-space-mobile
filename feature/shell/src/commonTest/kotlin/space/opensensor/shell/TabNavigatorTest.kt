package space.opensensor.shell

import androidx.navigation3.runtime.NavKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class TabNavigatorTest {
    private var tab = TopTab.DISCOVER
    private val stacks: Map<TopTab, MutableList<NavKey>> = TopTab.entries.associateWith { mutableListOf(it.root) }
    private var opening = 0L
    private val nav = TabNavigator(stacks, readTab = { tab }, writeTab = { tab = it }, newOpening = { opening })

    private fun stack(t: TopTab) = stacks.getValue(t).toList()

    /** Opens [pages] one from the other, as taps do. */
    private fun show(vararg pages: AppKey) = pages.forEach { nav.open(nav.top as AppKey, it) }

    @Test
    fun `starts on Discover with only the map drawn`() {
        assertEquals(TopTab.DISCOVER, nav.tab)
        assertEquals(listOf(TopTab.DISCOVER), nav.visibleTabs)
        assertEquals(DiscoverKey, nav.top)
        assertTrue(nav.showsBottomBar)
    }

    @Test
    fun `back at the Discover root lets the app close`() {
        assertFalse(nav.pop())
        assertEquals(TopTab.DISCOVER, nav.tab)
    }

    @Test
    fun `other tabs draw over Discover so Back from their root lands on the map`() {
        nav.select(TopTab.SETTINGS)
        assertEquals(listOf(TopTab.DISCOVER, TopTab.SETTINGS), nav.visibleTabs)
        assertTrue(nav.pop())
        assertEquals(TopTab.DISCOVER, nav.tab)
        assertEquals(listOf(SettingsKey), stack(TopTab.SETTINGS))
    }

    @Test
    fun `with own sensors first Back ends on them and the map is a page over them`() {
        tab = TopTab.MY_DEVICES
        val own = TabNavigator(stacks, readTab = { tab }, writeTab = { tab = it }, readHome = { TopTab.MY_DEVICES })
        assertEquals(listOf(TopTab.MY_DEVICES), own.visibleTabs)
        own.select(TopTab.DISCOVER)
        assertEquals(listOf(TopTab.MY_DEVICES, TopTab.DISCOVER), own.visibleTabs)
        assertTrue(own.pop())
        assertEquals(TopTab.MY_DEVICES, own.tab)
        assertFalse(own.pop(), "at the root of the own sensors the app closes")
    }

    @Test
    fun `each tab keeps its own stack across tab switches`() {
        nav.select(TopTab.MY_DEVICES)
        show(TodayKey("A"))
        show(FilesKey("A"))
        nav.select(TopTab.DISCOVER)
        nav.select(TopTab.SETTINGS)
        nav.select(TopTab.MY_DEVICES)
        assertEquals(listOf(ScanKey, TodayKey("A"), FilesKey("A")), stack(TopTab.MY_DEVICES))
        assertEquals(FilesKey("A"), nav.top)
    }

    @Test
    fun `reselecting the active tab pops it to its root`() {
        nav.select(TopTab.MY_DEVICES)
        show(TodayKey("A"))
        show(DebugKey("A"))
        nav.select(TopTab.MY_DEVICES)
        assertEquals(listOf(ScanKey), stack(TopTab.MY_DEVICES))
        assertEquals(TopTab.MY_DEVICES, nav.tab)
    }

    @Test
    fun `back pops within the tab before leaving it`() {
        nav.select(TopTab.MY_DEVICES)
        show(TodayKey("A"))
        assertTrue(nav.pop())
        assertEquals(TopTab.MY_DEVICES, nav.tab)
        assertEquals(ScanKey, nav.top)
        assertTrue(nav.pop())
        assertEquals(TopTab.DISCOVER, nav.tab)
        assertFalse(nav.pop())
    }

    @Test
    fun `every page the Station page opens is a push so Back returns to the Station page`() {
        nav.select(TopTab.MY_DEVICES)
        show(TodayKey("A"))
        for (page in listOf(HistoryKey("A"), FilesKey("A"), DeviceKey("A"))) {
            show(page)
            assertEquals(listOf(ScanKey, TodayKey("A"), page), stack(TopTab.MY_DEVICES))
            assertTrue(nav.showsBottomBar)
            nav.popIfTop { it == page }
            assertEquals(TodayKey("A"), nav.top)
        }
    }

    @Test
    fun `a second tap on a page already on top does not stack it twice`() {
        nav.select(TopTab.MY_DEVICES)
        show(TodayKey("A"))
        nav.open(TodayKey("A"), HistoryKey("A"))
        nav.open(TodayKey("A"), HistoryKey("A"))
        assertEquals(listOf(ScanKey, TodayKey("A"), HistoryKey("A")), stack(TopTab.MY_DEVICES))
        assertTrue(nav.pop())
        assertEquals(TodayKey("A"), nav.top)
    }

    @Test
    fun `two fast taps on two rows or buttons open one page`() {
        nav.select(TopTab.MY_DEVICES)
        assertTrue(nav.open(ScanKey, TodayKey("A")))
        assertFalse(nav.open(ScanKey, TodayKey("B")), "the second row opens nothing, so its sensor is not connected")
        assertEquals(listOf(ScanKey, TodayKey("A")), stack(TopTab.MY_DEVICES))
        nav.open(TodayKey("A"), HistoryKey("A"))
        nav.open(TodayKey("A"), DeviceKey("A"))
        nav.openDebug(TodayKey("A"), "A", developer = true)
        assertEquals(listOf(ScanKey, TodayKey("A"), HistoryKey("A")), stack(TopTab.MY_DEVICES))
    }

    @Test
    fun `a second tap opens no second wizard and a late one never replaces an open page`() {
        nav.select(TopTab.MY_DEVICES)
        nav.openSetup(pick = "A")
        nav.openSetup(pick = "B")
        nav.openSetup(resume = "C")
        assertEquals(listOf(ScanKey, SetupKey(pick = "A")), stack(TopTab.MY_DEVICES))
        nav.pop()
        assertEquals(ScanKey, nav.top)
    }

    @Test
    fun `each opening of the wizard is a page of its own`() {
        val real = TabNavigator(stacks, readTab = { tab }, writeTab = { tab = it })
        real.select(TopTab.MY_DEVICES)
        real.openSetup(pick = "A")
        val first = real.top
        real.pop()
        real.openSetup(pick = "A")
        assertNotEquals(first, real.top)
        real.popIfTop { it == first }
        assertTrue(real.top is SetupKey, "the arrow of the page before closes nothing")
    }

    @Test
    fun `the page of the sensor takes the place of the wizard so Back never returns to it`() {
        nav.select(TopTab.MY_DEVICES)
        nav.openSetup(pick = "A")
        nav.finishSetupAt(SetupKey(pick = "A"), "A")
        nav.finishSetupAt(SetupKey(pick = "A"), "A")
        nav.popIfTop { it == SetupKey(pick = "A") }
        assertEquals(listOf(ScanKey, TodayKey("A")), stack(TopTab.MY_DEVICES))
        nav.pop()
        assertEquals(ScanKey, nav.top)
    }

    @Test
    fun `finish setup on the page of a sensor comes back to that one page`() {
        nav.select(TopTab.MY_DEVICES)
        show(TodayKey("A"))
        nav.finishSetup(TodayKey("A"))
        nav.finishSetup(TodayKey("A"))
        val wizard = SetupKey(resume = "A")
        assertEquals(listOf(ScanKey, TodayKey("A"), wizard), stack(TopTab.MY_DEVICES))
        nav.finishSetupAt(wizard, "A")
        assertEquals(listOf(ScanKey, TodayKey("A")), stack(TopTab.MY_DEVICES))
        nav.finishSetup(TodayKey("A"))
        nav.popIfTop { it == wizard }
        assertEquals(TodayKey("A"), nav.top)
    }

    @Test
    fun `an own sensor tapped on the map opens its one page in My devices`() {
        nav.select(TopTab.MY_DEVICES)
        show(TodayKey("B"), HistoryKey("B"))
        tab = TopTab.DISCOVER
        assertTrue(nav.openSensor(DiscoverKey, "A"))
        assertFalse(nav.openSensor(DiscoverKey, "B"), "a second tap opens no second sensor")
        assertEquals(TopTab.MY_DEVICES, nav.tab)
        assertEquals(listOf(ScanKey, TodayKey("A")), stack(TopTab.MY_DEVICES))
        assertEquals(listOf<Any>(DiscoverKey), stack(TopTab.DISCOVER))
    }

    @Test
    fun `the line about privacy opens settings and back returns to the map`() {
        nav.select(TopTab.MY_DEVICES)
        nav.openSettings(ScanKey)
        assertEquals(TopTab.SETTINGS, nav.tab)
        nav.select(TopTab.MY_DEVICES)
        show(TodayKey("A"))
        nav.openSettings(ScanKey)
        assertEquals(TopTab.MY_DEVICES, nav.tab, "a late tap leaves no page that was opened meanwhile")
    }

    @Test
    fun `only the page on top closes its sensor`() {
        nav.select(TopTab.MY_DEVICES)
        show(TodayKey("A"), DeviceKey("A"))
        nav.closeSensor(TodayKey("A"))
        assertEquals(DeviceKey("A"), nav.top)
        nav.select(TopTab.SETTINGS)
        nav.closeSensor(DeviceKey("A"))
        assertEquals(TopTab.SETTINGS, nav.tab, "a page behind another tab takes nobody away from it")
        nav.select(TopTab.MY_DEVICES)
        nav.closeSensor(DeviceKey("A"))
        assertEquals(listOf(ScanKey), stack(TopTab.MY_DEVICES))
    }

    @Test
    fun `the bar hides only on the full screen inspectors and the wizard`() {
        nav.select(TopTab.MY_DEVICES)
        show(TodayKey("A"))
        assertTrue(nav.showsBottomBar)
        show(DebugKey("A"))
        assertFalse(nav.showsBottomBar)
        nav.popIfTop { it is DebugKey }
        show(FilesKey("A"))
        show(FileMetricsKey("s", "f"))
        assertFalse(nav.showsBottomBar)
        nav.pop()
        assertTrue(nav.showsBottomBar)
    }

    @Test
    fun `a new sensor tapped on My devices opens the wizard and not Today`() {
        nav.select(TopTab.MY_DEVICES)
        nav.openSetup(pick = "A", pickName = "OS-1")
        assertEquals(listOf(ScanKey, SetupKey(pick = "A", pickName = "OS-1")), stack(TopTab.MY_DEVICES))
        assertTrue(stack(TopTab.MY_DEVICES).none { it is TodayKey })
    }

    @Test
    fun `a tap on Finish setup resumes the sensor full screen`() {
        nav.select(TopTab.MY_DEVICES)
        nav.openSetup(resume = "A")
        assertEquals(listOf(ScanKey, SetupKey(resume = "A")), stack(TopTab.MY_DEVICES))
        assertFalse(nav.showsBottomBar)
        nav.pop()
        assertTrue(nav.showsBottomBar)
    }

    @Test
    fun `the wizard opens only while the My devices root is on top`() {
        nav.openSetup(pick = "A")
        assertEquals(TopTab.DISCOVER, nav.tab)
        nav.select(TopTab.MY_DEVICES)
        show(TodayKey("C"))
        nav.openSetup(pick = "A")
        assertEquals(listOf(ScanKey, TodayKey("C")), stack(TopTab.MY_DEVICES))
    }

    @Test
    fun `add your sensor opens the list of sensors and no page over it`() {
        nav.select(TopTab.MY_DEVICES)
        show(TodayKey("A"))
        nav.select(TopTab.DISCOVER)
        nav.addSensor(DiscoverKey)
        assertEquals(TopTab.MY_DEVICES, nav.tab)
        assertEquals(listOf<Any>(ScanKey), stack(TopTab.MY_DEVICES))
        assertTrue(nav.showsBottomBar)
        // A late second tap closes no page that was opened meanwhile.
        nav.openSetup(pick = "A")
        nav.addSensor(DiscoverKey)
        assertEquals(SetupKey(pick = "A"), nav.top)
    }

    @Test
    fun `debug opens only at the developer level and never twice`() {
        nav.select(TopTab.MY_DEVICES)
        show(TodayKey("A"))
        nav.openDebug(TodayKey("A"), "A", developer = false)
        assertEquals(listOf(ScanKey, TodayKey("A")), stack(TopTab.MY_DEVICES))
        nav.openDebug(TodayKey("A"), "A", developer = true)
        nav.openDebug(TodayKey("A"), "A", developer = true)
        assertEquals(listOf(ScanKey, TodayKey("A"), DebugKey("A")), stack(TopTab.MY_DEVICES))
    }

    @Test
    fun `a screen's back arrow pops only while it is on top`() {
        nav.select(TopTab.MY_DEVICES)
        show(TodayKey("A"))
        show(DebugKey("A"))
        nav.popIfTop { it is DebugKey }
        nav.popIfTop { it is DebugKey }
        assertEquals(listOf(ScanKey, TodayKey("A")), stack(TopTab.MY_DEVICES))
    }

    @Test
    fun `a closed session and Add your sensor both return to the My devices root`() {
        nav.select(TopTab.MY_DEVICES)
        show(TodayKey("A"))
        show(DebugKey("A"))
        nav.toMyDevicesRoot()
        assertEquals(listOf(ScanKey), stack(TopTab.MY_DEVICES))

        show(TodayKey("B"))
        nav.select(TopTab.DISCOVER)
        nav.toMyDevicesRoot()
        assertEquals(TopTab.MY_DEVICES, nav.tab)
        assertEquals(listOf(ScanKey), stack(TopTab.MY_DEVICES))
    }

    @Test
    fun `opening Settings from a device keeps the device for the way back`() {
        nav.select(TopTab.MY_DEVICES)
        show(TodayKey("A"))
        nav.select(TopTab.SETTINGS)
        assertEquals(SettingsKey, nav.top)
        nav.select(TopTab.MY_DEVICES)
        assertEquals(TodayKey("A"), nav.top)
    }
}
