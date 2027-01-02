package space.opensensor.shell

import androidx.navigation3.runtime.NavKey
import kotlin.random.Random

/** The app's one bottom bar. [rememberFirstTab] says which tab a phone opens on. */
enum class TopTab(val root: AppKey) {
    DISCOVER(DiscoverKey),
    MY_DEVICES(ScanKey),
    SETTINGS(SettingsKey),
}

/**
 * Per-tab back stacks behind the one bottom bar, free of Compose so the rules stay testable
 * (`TabNavigatorTest`). Each tab keeps its own stack, so leaving My devices and coming back shows
 * the device that was open. Reselecting the active tab pops it to its root. Back pops the active
 * stack, then returns a tab root to [home], the tab the app opened on, and at the root of [home] it reports
 * `false` so the system closes the app.
 *
 * [stacks] holds one list per tab, each starting with that tab's root (Navigation 3's
 * `NavBackStack` in the shell, plain lists in tests). The selected tab lives outside so Compose can
 * save it, reached through [readTab] and [writeTab], as is [home] through [readHome]. [newOpening] gives each wizard its
 * [SetupKey.opening]. It is random, as a count would start again beside a key that was saved before.
 */
class TabNavigator(
    private val stacks: Map<TopTab, MutableList<NavKey>>,
    private val readTab: () -> TopTab,
    private val writeTab: (TopTab) -> Unit,
    private val newOpening: () -> Long = { Random.nextLong() },
    private val readHome: () -> TopTab = { TopTab.DISCOVER },
) {
    val tab: TopTab get() = readTab()

    /** The tab the app opened on, or came back to ([homeAfterReturn]). */
    private val home: TopTab get() = readHome()

    fun stack(tab: TopTab): MutableList<NavKey> = stacks.getValue(tab)

    /** The tabs whose entries are drawn, bottom first. [home] sits under every other tab, so Back lands on it. */
    val visibleTabs: List<TopTab> get() = listOf(home, tab).distinct()

    /** What the user sees now. */
    val top: NavKey get() = stack(tab).last()

    /** The page the app opened on shows, with nothing over it. */
    val onFirstPage: Boolean get() = tab == home && stack(home).size == 1

    /** The bar steps aside only for the full-screen inspectors and the setup wizard, which have their own back arrow. */
    val showsBottomBar: Boolean get() = top !is DebugKey && top !is FileMetricsKey && top !is SetupKey

    /** A bottom bar tap. The active tab pops to its root, another tab is shown as it was left. */
    fun select(target: TopTab) {
        if (target == tab) popToRoot(target) else writeTab(target)
    }

    /** Opens the My devices root, for "Add your sensor" and when a device screen closes its session. */
    fun toMyDevicesRoot() {
        popToRoot(TopTab.MY_DEVICES)
        writeTab(TopTab.MY_DEVICES)
    }

    /** A sensor's page [from] closes its session and returns to the My devices root. Only while it is on top, like [open]. */
    fun closeSensor(from: AppKey) {
        if (top == from) toMyDevicesRoot()
    }

    /**
     * The Add sensor wizard over the My devices root, from Discover, or from a new sensor tapped on My
     * devices ([pick]). Only while the page [from] is on top, so a second tap opens no second wizard.
     */
    fun openSetup(from: AppKey, resume: String? = null, pick: String? = null, pickName: String? = null, offer: Boolean = false) {
        if (top != from) return
        toMyDevicesRoot()
        push(SetupKey(resume, pick, pickName, offer, newOpening()))
    }

    /**
     * The wizard for a sensor that asks for setup (#272), by itself ([auto]) or from Finish setup.
     * It acts only while the My devices root is on top, so a request sent as that screen fades out
     * cannot replace a wizard already open. An [auto] open only offers the sensor on Find, so nothing
     * connects before the owner's tap. A tap on Finish setup resumes a [known] sensor at Location.
     */
    fun finishSetup(id: String, name: String?, known: Boolean, auto: Boolean = false) {
        if (tab != TopTab.MY_DEVICES || top != TopTab.MY_DEVICES.root) return
        if (known && !auto) openSetup(ScanKey, resume = id) else openSetup(ScanKey, pick = id, pickName = name, offer = true)
    }

    /** The wizard [from] ends at the page of the sensor [address], which takes its place, so Back never returns to it. */
    fun finishSetupAt(from: SetupKey, address: String) {
        if (top != from) return
        pop()
        push(TodayKey(address))
    }

    /**
     * The page [key] over the page [from] that asks for it. The Station page opens History, Files, Device
     * settings and Debug this way, so Back always returns to it. It acts only while [from] is on top. A page
     * still takes taps while the next one slides in, so a second tap, on the same row or another one, would
     * otherwise pile up a page that Back has to pass. Returns whether the page opened.
     */
    fun open(from: AppKey, key: AppKey): Boolean {
        if (top != from) return false
        push(key)
        return true
    }

    /**
     * The page of the sensor [address] over the My devices root, from a page of another tab, so there is one
     * place for it. Only while [from] is on top, like [open]. Returns whether the page opened.
     */
    fun openSensor(from: AppKey, address: String): Boolean {
        if (top != from) return false
        toMyDevicesRoot()
        push(TodayKey(address))
        return true
    }

    private fun push(key: AppKey) {
        stack(tab).add(key)
    }

    /**
     * The Debug inspector, reachable only at the Developer detail level on both platforms. A tap below
     * that level does nothing, and [open] ignores a second tap.
     */
    fun openDebug(from: AppKey, address: String, developer: Boolean) {
        if (developer) open(from, DebugKey(address))
    }

    /** A screen's own back arrow. Pops only while that screen is still on top, so a double tap cannot pop twice. */
    fun popIfTop(predicate: (NavKey) -> Boolean) {
        if (predicate(top)) pop()
    }

    /** System Back. Returns `false` at the root of [home], where the app closes. */
    fun pop(): Boolean {
        val stack = stack(tab)
        return when {
            stack.size > 1 -> {
                stack.removeAt(stack.lastIndex)
                true
            }
            tab != home -> {
                writeTab(home)
                true
            }
            else -> false
        }
    }

    private fun popToRoot(target: TopTab) {
        val stack = stack(target)
        while (stack.size > 1) stack.removeAt(stack.lastIndex)
    }
}
