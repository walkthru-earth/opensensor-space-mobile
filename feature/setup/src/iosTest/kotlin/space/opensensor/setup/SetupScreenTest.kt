package space.opensensor.setup

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventDispatcherOwner
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import space.opensensor.data.DeviceMessage
import space.opensensor.data.ble.ConfigSnapshot
import space.opensensor.data.ble.ConnectionState
import space.opensensor.data.history.Metrics
import space.opensensor.data.protocol.ConfigPatch
import space.opensensor.data.protocol.DeviceConfig
import space.opensensor.data.protocol.DeviceInfo
import space.opensensor.data.protocol.LocationConfig
import space.opensensor.data.protocol.SetupAck
import space.opensensor.data.protocol.ThingConfig
import space.opensensor.device.DeviceConfigController
import space.opensensor.device.DeviceConfigNotice
import space.opensensor.device.DeviceConfigSnapshot
import space.opensensor.device.DeviceConfigSource
import space.opensensor.model.SetupManifest
import space.opensensor.model.StepId
import space.opensensor.settings.DetailLevel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A ready proto 3 board whose page 1 answers with [location] and [mobility]. A page 1 write answers
 * [written], null when the board did not confirm it. With [asks] the board says it needs setup, whatever
 * else its page holds. Nothing else is called.
 */
private class LocationSource(var location: LocationConfig, var mobility: String? = null, val asks: Boolean = false) : DeviceConfigSource {
    var written: DeviceConfig? = null
    var writes = 0

    /** The page 1 write answers after a short wait, like a radio write. */
    var slow = false
    override val snapshot = MutableStateFlow(
        DeviceConfigSnapshot(
            address = "AA",
            connection = ConnectionState.Ready(247),
            info = DeviceInfo(
                proto = 3,
                schema = "waveshare-sim7670g-telemetry-v5",
                dict = "50a53393e940be182ded0b1119de6ac6d9521e7d28dfd244a24666ccf2a616c7",
            ),
        ),
    )
    override val notices = MutableSharedFlow<DeviceConfigNotice>()
    override suspend fun readLocation(): DeviceConfig = DeviceConfig(location = location, thing = ThingConfig(mobility = mobility, setup = if (asks) 1 else null).takeIf { asks || mobility != null })
    override suspend fun writeLocation(patch: ConfigPatch): DeviceConfig? {
        if (slow) delay(50)
        writes++
        return written
    }
    override fun refreshConfig() = Unit
    override fun applyConfig(patch: ConfigPatch, change: DeviceMessage.ConfigChange) = Unit
    override fun reboot() = Unit
    override fun scanWifi() = Unit
    override fun clearWifiScan() = Unit
    override fun fetchToken() = Unit
    override fun rotateToken() = Unit
    override fun clearBonds() = Unit
    override suspend fun applySensorConfig(patch: ConfigPatch): ConfigSnapshot = error("not used")
    override suspend fun recordSensor(serial: String, vendor: String, model: String, batch: String, source: String) = Unit
    override fun reconnect() = Unit
    override fun reconnectOverBluetooth() = Unit
}

/** System back and the plan from page 1, through the real screen and its Navigation Event handler. */
@OptIn(ExperimentalTestApi::class)
class SetupScreenTest {
    init {
        Metrics.install(emptyList())
    }

    private val dispatcher = NavigationEventDispatcher()
    private val back = DirectNavigationEventInput().also { dispatcher.addInput(it) }
    private val owner = object : NavigationEventDispatcherOwner {
        override val navigationEventDispatcher = dispatcher
    }

    private class Run {
        var controller: SetupController? = null
        var config: DeviceConfigController? = null
        var closes = 0
        val opened = ArrayList<String>()
        val offersClosed = ArrayList<String>()
    }

    private fun ComposeUiTest.show(
        port: FakePort,
        source: LocationSource? = null,
        pick: SetupCandidate? = null,
        manifest: SetupManifest = SetupManifest.NONE,
        offer: Boolean = false,
    ): Run {
        val run = Run()
        setContent {
            CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides owner) {
                MaterialTheme { Screen(run, port, source, pick, manifest, offer) }
            }
        }
        waitForIdle()
        return run
    }

    @Composable
    private fun Screen(run: Run, port: FakePort, source: LocationSource?, pick: SetupCandidate?, manifest: SetupManifest, offer: Boolean) {
        val scope = rememberCoroutineScope()
        val c = run.controller ?: SetupController(scope, port, pick = pick, offer = offer, offerClosed = { run.offersClosed += it }).also { run.controller = it }
        val config = source?.let { s ->
            run.config ?: DeviceConfigController(
                scope,
                s,
                MutableStateFlow(DetailLevel.SIMPLE),
                templates = MutableStateFlow(emptyList()),
                manifestOf = { _, _ -> manifest },
            ).also { run.config = it }
        }
        SetupScreen(
            controller = c,
            config = config,
            bluetooth = null,
            onConfigAction = {},
            onClose = { run.closes++ },
            onOpenSensor = { run.opened += it },
        )
    }

    private fun ComposeUiTest.pair(port: FakePort, c: SetupController) {
        c.find()
        c.choose(port.nearby.value.first())
        // The link is collected on the composition's scope, so let it subscribe first.
        waitForIdle()
        port.ready("AA")
        waitForIdle()
    }

    @Test
    fun systemBackAfterPairingAsksBeforeLeavingWhileThePlanLoads() = runComposeUiTest {
        val port = FakePort()
        val run = show(port)
        val c = run.controller!!
        pair(port, c)
        assertEquals(SetupPage.Loading, c.state.value.page, "no page 1 yet, so no plan")
        back.backCompleted()
        waitForIdle()
        assertTrue(c.state.value.askClose)
        assertFalse(c.state.value.closed)
        assertEquals(0, run.closes)
    }

    @Test
    fun systemBackOnTheFirstStepAsksBeforeLeaving() = runComposeUiTest {
        val port = FakePort()
        val run = show(port, LocationSource(LocationConfig(cell = "", resolution = 8, country = "")))
        val c = run.controller!!
        pair(port, c)
        // Page 1 was read before pairing ended, and the plan still reaches the wizard.
        assertEquals(SetupPage.Step(StepId.LOCATION), c.state.value.page)
        back.backCompleted()
        waitForIdle()
        assertTrue(c.state.value.askClose)
        assertEquals(SetupPage.Step(StepId.LOCATION), c.state.value.page)
        assertEquals(0, run.closes)
    }

    @Test
    fun aSensorThatIsSetUpAlreadyOpensItsOwnPage() = runComposeUiTest {
        // Set up with another phone, so the board holds a cell and no step of this template is marked as done.
        val port = FakePort()
        val source = LocationSource(LocationConfig(cell = Plans.CELL, resolution = 8, country = ""), mobility = "fixed")
        val run = show(port, source, manifest = Plans.BOARD)
        val c = run.controller!!
        pair(port, c)
        assertEquals(SetupPage.Loading, c.state.value.page, "no step showed")
        assertEquals(listOf("AA"), run.opened)
        assertTrue(c.state.value.closed)
    }

    @Test
    fun theNamePageShowsTheSavedNameAsItIsNow() = runComposeUiTest {
        val port = FakePort()
        val manifest = Plans.manifest(Plans.step("name"))
        val run = show(port, LocationSource(LocationConfig(cell = Plans.CELL, resolution = 8, country = ""), asks = true), manifest = manifest)
        val c = run.controller!!
        pair(port, c)
        assertEquals(SetupPage.Step(StepId.NAME), c.state.value.page)
        // The field shows its hint once it has the focus.
        onNode(hasSetTextAction()).performClick()
        waitForIdle()
        onNodeWithText("OS-1", useUnmergedTree = true).assertExists()
        port.savedNames.value = mapOf("AA" to "Office")
        waitForIdle()
        onNodeWithText("Office", useUnmergedTree = true).assertExists()
    }

    @Test
    fun aSensorPickedOnMyDevicesShowsOnFindWhileItPairs() = runComposeUiTest {
        val port = FakePort()
        port.nearby.value = emptyList()
        show(port, pick = SetupCandidate("CC", "Balcony", added = false))
        onNode(hasText("Balcony") and hasClickAction()).assertExists()
        onNode(hasText("Pairing"), useUnmergedTree = true).assertExists()
        // The scan hears the same sensor with its id in lower case, so its row replaces the pick.
        port.nearby.value = listOf(SetupCandidate("cc", "Balcony", added = false))
        waitForIdle()
        onAllNodes(hasText("Balcony") and hasClickAction()).assertCountEquals(1)
        onNode(hasText("Pairing"), useUnmergedTree = true).assertExists()
    }

    @Test
    fun findSaysToHaveThePinReadyAndWhyAPairingEnded() = runComposeUiTest {
        val ready = "Have the 6 digit PIN ready. If the phone asks for it, there are 30 seconds to type it."
        val late = "The 30 seconds for the PIN ran out. Have the PIN ready and try again."
        val port = FakePort()
        val run = show(port)
        val c = run.controller!!
        onNodeWithText(ready).assertExists()
        c.find()
        c.choose(port.nearby.value.first())
        waitForIdle()
        onNodeWithText(ready).assertExists()
        port.links.getValue("AA").value = SetupLink.PairingTimedOut
        waitForIdle()
        onNodeWithText(late).assertExists()
        onNodeWithText(ready).assertDoesNotExist()
    }

    @Test
    fun systemBackBeforePairingClosesAtOnce() = runComposeUiTest {
        val run = show(FakePort())
        back.backCompleted()
        waitForIdle()
        assertFalse(run.controller!!.state.value.askClose)
        assertEquals(1, run.closes)
    }

    /** The sheet opened by itself for CC, and the person added AA in it, up to the last page. */
    private fun ComposeUiTest.addAnotherThanTheOffered(): Run {
        val port = FakePort()
        val manifest = Plans.manifest(Plans.step("wifi"))
        val source = LocationSource(LocationConfig(cell = Plans.CELL, resolution = 8, country = ""), mobility = "fixed", asks = true)
        source.written = Plans.page(cell = Plans.CELL, setupV = SetupAck.version(manifest.setup.map { it.id.id }), ack = 0b1)
        val run = show(port, source, pick = SetupCandidate("CC", "OS-3", added = false), manifest = manifest, offer = true)
        pair(port, run.controller!!)
        onNode(hasText("Next") and hasClickAction()).performClick()
        waitForIdle()
        assertEquals(SetupPage.Done, run.controller!!.state.value.page)
        return run
    }

    @Test
    fun openSensorDismissesTheOfferedSensorThatWasNotAdded() = runComposeUiTest {
        val run = addAnotherThanTheOffered()
        onNode(hasText("Open sensor") and hasClickAction()).performClick()
        waitForIdle()
        assertEquals(listOf("AA"), run.opened)
        assertEquals(listOf("CC"), run.offersClosed)
    }

    @Test
    fun closeOnTheLastPageDismissesTheOfferedSensorThatWasNotAdded() = runComposeUiTest {
        val run = addAnotherThanTheOffered()
        onNode(hasText("Close") and hasClickAction()).performClick()
        waitForIdle()
        assertEquals(1, run.closes)
        assertEquals(listOf("CC"), run.offersClosed)
    }

    @Test
    fun aCloseAfterTheHostSwappedItsLambdaCallsTheNewOne() = runComposeUiTest {
        val calls = ArrayList<String>()
        var onClose by mutableStateOf<() -> Unit>({ calls += "first" })
        var controller: SetupController? = null
        setContent {
            CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides owner) {
                MaterialTheme {
                    val scope = rememberCoroutineScope()
                    val c = controller ?: SetupController(scope, FakePort()).also { controller = it }
                    SetupScreen(controller = c, config = null, bluetooth = null, onConfigAction = {}, onClose = onClose, onOpenSensor = {})
                }
            }
        }
        waitForIdle()
        onClose = { calls += "second" }
        waitForIdle()
        back.backCompleted()
        waitForIdle()
        assertEquals(listOf("second"), calls)
    }

    @Test
    fun theToolbarArrowSaysBack() = runComposeUiTest {
        show(FakePort())
        onNodeWithContentDescription("Back").assertHasClickAction()
        onAllNodes(hasContentDescription("Close")).assertCountEquals(0)
    }

    @Test
    fun onlyAConfirmedCellOnTheBoardCountsAsLocated() = runComposeUiTest {
        val port = FakePort()
        // The board answers page 1 with a country and no cell, so the form has a location object.
        val source = LocationSource(LocationConfig(cell = "", resolution = 8, country = "GH"))
        val run = show(port, source)
        val c = run.controller!!
        pair(port, c)
        assertEquals(true, run.config!!.state.value.location.supported)
        assertEquals(false, c.state.value.step?.satisfied)
        assertFalse(c.state.value.canAdvance, "a fixed Thing needs its cell")
        source.location = LocationConfig(cell = "85283083fffffff", resolution = 5, cellResolution = 5, country = "")
        run.config!!.refresh()
        waitForIdle()
        assertEquals(true, c.state.value.step?.satisfied)
        assertTrue(c.state.value.canAdvance)
    }

    @Test
    fun aMovingThingNeedsNoCell() = runComposeUiTest {
        val port = FakePort()
        val source = LocationSource(LocationConfig(cell = "", resolution = 8, country = ""), mobility = "fixed")
        val run = show(port, source)
        val c = run.controller!!
        pair(port, c)
        assertFalse(c.state.value.canAdvance)
        source.mobility = "moving"
        run.config!!.refresh()
        waitForIdle()
        assertTrue(c.state.value.canAdvance, "a moving Thing takes its cell from its own receiver")
    }

    @Test
    fun retryWaitsForAnAreaDraftedAfterTheSensorMissedTheBit() = runComposeUiTest {
        // Through the real screen and Device settings controller.
        val port = FakePort()
        val manifest = Plans.manifest(Plans.step("location", req = true), Plans.step("wifi"))
        val version = SetupAck.version(manifest.setup.map { it.id.id })
        val source = LocationSource(LocationConfig(cell = Plans.CELL, resolution = 8, country = ""), mobility = "fixed", asks = true)
        val run = show(port, source, manifest = manifest)
        val c = run.controller!!
        pair(port, c)
        assertEquals(SetupPage.Step(StepId.LOCATION), c.state.value.page)
        onNode(hasText("Next") and hasClickAction()).performClick()
        waitForIdle()
        assertTrue(c.state.value.ackFailed, "the board did not keep the bit")
        onNode(hasText("Try again") and hasClickAction()).assertIsEnabled()
        // A country is drafted after the miss, and only the area map's Save sends it.
        run.config!!.selectLocationCountry("GH")
        waitForIdle()
        assertTrue(run.config!!.state.value.location.unsaved)
        source.written = Plans.page(cell = Plans.CELL, setupV = version, ack = 0b11)
        val writes = source.writes
        onNode(hasText("Try again") and hasClickAction()).assertIsNotEnabled()
        onNode(hasText("Next") and hasClickAction()).assertIsNotEnabled()
        onNode(hasText("Try again") and hasClickAction()).performClick()
        waitForIdle()
        assertEquals(writes, source.writes, "Retry sent no bit")
        assertEquals(SetupPage.Step(StepId.LOCATION), c.state.value.page)
    }

    @Test
    fun nextMovesOnOnceTheSensorKeepsTheBit() = runComposeUiTest {
        // The bit write sets and clears the location form's working flag, and the move once it is
        // kept must not wait on that flag.
        val port = FakePort()
        val manifest = Plans.manifest(Plans.step("location", req = true), Plans.step("wifi"))
        val version = SetupAck.version(manifest.setup.map { it.id.id })
        val source = LocationSource(LocationConfig(cell = Plans.CELL, resolution = 8, country = ""), mobility = "fixed", asks = true)
        val run = show(port, source, manifest = manifest)
        val c = run.controller!!
        pair(port, c)
        assertEquals(SetupPage.Step(StepId.LOCATION), c.state.value.page)
        source.written = Plans.page(cell = Plans.CELL, setupV = version, ack = 0b11)
        source.slow = true
        onNode(hasText("Next") and hasClickAction()).performClick()
        waitUntil(timeoutMillis = 3000) { source.writes > 0 && !c.state.value.saving }
        waitForIdle()
        assertFalse(c.state.value.ackFailed)
        assertEquals(SetupPage.Step(StepId.WIFI), c.state.value.page, "one Next moves on once the bit is kept")
    }

    @Test
    fun theSensorNameKeepsTheDigitsItWasTypedWith() = runComposeUiTest {
        val port = FakePort()
        val source = LocationSource(LocationConfig(cell = Plans.CELL, resolution = 8, country = ""), mobility = "fixed", asks = true)
        val run = show(port, source, manifest = Plans.manifest(Plans.step("name")))
        val c = run.controller!!
        pair(port, c)
        assertEquals(SetupPage.Step(StepId.NAME), c.state.value.page)
        onNode(hasSetTextAction()).performTextInput("غرفة ٢ ۳")
        waitForIdle()
        assertEquals("غرفة ٢ ۳", c.state.value.nickname)
    }
}
