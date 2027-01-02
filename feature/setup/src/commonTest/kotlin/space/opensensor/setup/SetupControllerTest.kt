package space.opensensor.setup

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import space.opensensor.data.protocol.DeviceConfig
import space.opensensor.data.protocol.SetupAck
import space.opensensor.data.sync.PlanStepKind
import space.opensensor.data.sync.SetupPlan
import space.opensensor.model.ConfigApplies
import space.opensensor.model.ConfigKeySpec
import space.opensensor.model.ConfigKeyType
import space.opensensor.model.ConfigValues
import space.opensensor.model.LocalizedText
import space.opensensor.model.ManifestStep
import space.opensensor.model.SetupManifest
import space.opensensor.model.StepId
import space.opensensor.setup.resources.Res
import space.opensensor.setup.resources.setup_leave_body
import space.opensensor.setup.resources.setup_leave_body_again
import space.opensensor.setup.resources.setup_leave_body_settings
import space.opensensor.setup.resources.setup_left_more
import space.opensensor.setup.resources.setup_left_place
import space.opensensor.setup.resources.setup_left_place_wifi
import space.opensensor.setup.resources.setup_left_wifi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

internal class FakePort : SetupPort {
    val links = mutableMapOf<String, MutableStateFlow<SetupLink>>()
    val calls = mutableListOf<String>()
    val nicknames = mutableMapOf<String, String?>()
    var full = false

    /** The names given to a connection, which the phone may save over the one it has. */
    val offeredNames = mutableListOf<Pair<String, String?>>()
    override fun connect(id: String, name: String?) { calls += "connect $id"; offeredNames += id to name }
    override fun stop(id: String) { calls += "stop $id" }
    override fun link(id: String): Flow<SetupLink> = links.getOrPut(id) { MutableStateFlow(SetupLink.Connecting) }
    val savedNames = MutableStateFlow(emptyMap<String, String>())
    override fun savedName(id: String): Flow<String?> = savedNames.map { it[id] }
    var naming: CompletableDeferred<Unit>? = null
    override suspend fun nickname(id: String): String? { naming?.await(); return nicknames[id] }
    var saving: CompletableDeferred<Unit>? = null
    override suspend fun saveNickname(id: String, nickname: String?) { saving?.await(); if (full) error("no space left"); nicknames[id] = nickname; calls += "saveNickname $id" }

    fun ready(id: String, protocol: Int? = 3) { links.getValue(id).value = SetupLink.Ready(protocol) }
}

/** The steps a test template declares, and page 1 as a board reports it. */
internal object Plans {
    const val CELL = "8828308281fffff"

    fun step(id: String, req: Boolean = false, vararg keys: String) = ManifestStep(StepId(id), req, keys.toList())

    private val panelTheme = ConfigKeySpec("panel.theme", ConfigKeyType.ENUM, ConfigValues.Choices(listOf("light", "dark")), ConfigApplies.IMMEDIATELY, page = 7)

    fun manifest(vararg steps: ManifestStep) = SetupManifest(setup = steps.toList(), configKeys = mapOf(panelTheme.key to panelTheme))

    /** Every catalog step, Name to Bonds, with Location required. */
    val BOARD = manifest(step("name"), step("location", req = true), step("site"), step("wifi"), step("pairing"), step("lan"), step("bonds"))
    val BOARD_V = SetupAck.version(BOARD.setup.map { it.id.id })

    fun page(mobility: String? = "fixed", cell: String? = "", setupV: Int? = null, ack: Int? = null): DeviceConfig {
        val thing = listOfNotNull(
            mobility?.let { """"mobility":"$it"""" },
            setupV?.let { """"setup_v":$it""" },
            ack?.let { """"setup_ack":$it""" },
        )
        val loc = """"location":{"cell":${cell?.let { "\"$it\"" } ?: "null"},"resolution":8}"""
        return DeviceConfig.parse("{$loc,\"thing\":{${thing.joinToString(",")}}}")
    }

    fun plan(manifest: SetupManifest = BOARD, page: DeviceConfig = page()) = SetupPlan.of(manifest, page)
}

@OptIn(ExperimentalCoroutinesApi::class)
class SetupControllerTest {
    private val location = StepId.LOCATION

    private val aa = SetupCandidate("AA", "OS-1")

    /** A run for [pick], tapped on My devices, or for the known sensor [resume]. */
    private fun TestScope.controller(port: FakePort, resume: String? = null, pick: SetupCandidate? = aa) =
        SetupController(backgroundScope, port, resumeId = resume, pick = pick.takeIf { resume == null }).also { testScheduler.runCurrent() }

    private fun TestScope.paired(port: FakePort): SetupController {
        val c = controller(port)
        port.ready("AA")
        testScheduler.runCurrent()
        return c
    }

    /** Paired and walking [plan] after Go on, on a board that asked for setup when the wizard read it first. */
    private fun TestScope.walking(port: FakePort, plan: SetupPlan = Plans.plan()): SetupController =
        paired(port).also {
            it.onPlan(plan.copy(boardSetUp = false))
            it.goOn()
        }

    /** A board that holds its area and asks for setup, so every page lets Next go. */
    private val located = Plans.plan(page = Plans.page(cell = Plans.CELL))

    private val SetupController.at: SetupPage get() = state.value.page

    /** Records the acks the wizard asks for, answering [answer]. */
    private class Acks(var answer: Boolean = true) {
        val sent = mutableListOf<List<StepId>>()
        val ack: suspend (Collection<StepId>) -> Boolean = { ids -> sent += ids.toList(); answer }
    }

    @Test
    fun aNewSensorShowsWhatItMeasuresBeforeAnyStep() = runTest(UnconfinedTestDispatcher()) {
        val c = paired(FakePort())
        assertEquals(SetupPage.Loading, c.at)
        assertTrue(c.state.value.paired)
        assertFalse(c.state.value.canAdvance)
        c.onPlan(null)
        assertEquals(SetupPage.Loading, c.at, "no plan before page 1 is read")
        c.onPlan(Plans.plan())
        assertEquals(SetupPage.Air, c.at)
        assertEquals(listOf(location, StepId.WIFI), c.state.value.left)
        assertEquals(Res.string.setup_left_place_wifi, leftText(c.state.value.left))
        c.onPlan(Plans.plan())
        assertEquals(SetupPage.Air, c.at, "a second read moves nobody on")
        c.goOn()
        assertEquals(SetupPage.Step(location), c.at)
        assertEquals(1 to 2, c.state.value.place)
        c.goOn()
        assertEquals(SetupPage.Step(location), c.at, "a second tap passes no step")
        c.back()
        assertEquals(SetupPage.Air, c.at)
        c.back()
        assertTrue(c.state.value.askClose)
    }

    @Test
    fun laterOpensTheSensorAndSendsNothing() = runTest(UnconfinedTestDispatcher()) {
        val port = FakePort()
        val c = paired(port)
        c.onPlan(Plans.plan())
        c.later()
        assertTrue(c.state.value.closed && c.state.value.toSensor)
        assertEquals(listOf("connect AA"), port.calls)
        val walking = walking(FakePort())
        walking.later()
        assertFalse(walking.state.value.closed, "a late tap does not end a setup that goes on")
    }

    @Test
    fun goOnPassesAStepThatIsDone() = runTest(UnconfinedTestDispatcher()) {
        val c = walking(FakePort(), Plans.plan(page = Plans.page(cell = Plans.CELL, setupV = Plans.BOARD_V, ack = 0b10)))
        assertEquals(SetupPage.Step(StepId.WIFI), c.at)
        assertEquals(2 to 2, c.state.value.place)
        c.back()
        assertEquals(SetupPage.Step(location), c.at)
    }

    @Test
    fun theLineAboutWhatIsLeftNamesOnlyWhatIs() {
        assertEquals(Res.string.setup_left_place, leftText(listOf(location)))
        assertEquals(Res.string.setup_left_wifi, leftText(listOf(StepId.WIFI)))
        assertEquals(Res.string.setup_left_more, leftText(listOf(location, StepId("calibrate"), StepId.WIFI)))
    }

    @Test
    fun aPlanWithEveryStepDoneOpensTheFirstStepToEditAgain() = runTest(UnconfinedTestDispatcher()) {
        val c = walking(FakePort(), Plans.plan(page = Plans.page(cell = Plans.CELL, setupV = Plans.BOARD_V, ack = 0b1111111)))
        assertEquals(SetupPage.Step(location), c.at)
    }

    @Test
    fun aSensorThatIsSetUpAlreadyNeverShowsASetupPage() = runTest(UnconfinedTestDispatcher()) {
        // Set up with another phone or an older app, so no step is marked as done for this template.
        val page = Plans.plan(page = Plans.page(cell = Plans.CELL))
        val c = paired(FakePort())
        assertFalse(c.state.value.alreadySetUp, "nothing is known before page 1 is read")
        c.onPlan(page)
        assertTrue(c.state.value.alreadySetUp)
        assertEquals(SetupPage.Loading, c.at)
        c.onPlan(page)
        assertEquals(SetupPage.Loading, c.at, "a second read opens no page while this one leaves")
        assertTrue(c.state.value.closed && c.state.value.toSensor, "its page opens without a question")

        // Finish setup on a sensor that another phone finished meanwhile.
        val resumed = controller(FakePort(), resume = "AA")
        resumed.onPlan(Plans.plan(page = Plans.page(mobility = "moving")))
        assertTrue(resumed.state.value.alreadySetUp)
    }

    @Test
    fun aSetupThatBeganGoesOnAfterTheBoardHasWhatItNeeds() = runTest(UnconfinedTestDispatcher()) {
        val c = paired(FakePort())
        c.onPlan(Plans.plan())
        c.onPlan(Plans.plan(page = Plans.page(cell = Plans.CELL)))
        assertFalse(c.state.value.alreadySetUp)
        assertEquals(SetupPage.Air, c.at)
    }

    @Test
    fun aSetupTheSystemEndedGoesOnAtTheStepsLeft() = runTest(UnconfinedTestDispatcher()) {
        // Location is done, so the board says it is set up while Wi-Fi is left.
        val atWifi = Plans.plan(page = Plans.page(cell = Plans.CELL, setupV = Plans.BOARD_V, ack = 0b0111))
        assertTrue(atWifi.boardSetUp)
        fun after(plan: SetupPlan, goesOn: Boolean) =
            SetupController(backgroundScope, FakePort(), resumeId = "AA", goesOn = goesOn).also { it.onPlan(plan) }

        val wifi = after(atWifi, goesOn = true)
        assertEquals(SetupPage.Step(StepId.WIFI), wifi.at)
        assertFalse(wifi.state.value.alreadySetUp)
        val done = after(Plans.plan(page = Plans.page(cell = Plans.CELL, setupV = Plans.BOARD_V, ack = 0b1111111)), goesOn = true)
        assertEquals(SetupPage.Done, done.at, "it ended on the last page")

        // Finish setup, or a run that had shown no page yet, still gives way to the page of the sensor.
        assertTrue(after(atWifi, goesOn = false).state.value.alreadySetUp)
    }

    @Test
    fun leavingSaysWhereTheStepsLeftAre() {
        assertEquals(Res.string.setup_leave_body, leaveText(null))
        assertEquals(Res.string.setup_leave_body_again, leaveText(Plans.plan()))
        assertEquals(Res.string.setup_leave_body_settings, leaveText(Plans.plan(page = Plans.page(cell = Plans.CELL, setupV = Plans.BOARD_V, ack = 0b0011))))
    }

    @Test
    fun onlyThePlaceWifiAndWhatTheBoardRequiresHaveAPage() = runTest(UnconfinedTestDispatcher()) {
        assertEquals(listOf(location, StepId.WIFI), walking(FakePort()).state.value.order)
        // The board of the altitude, and one that requires a step of its own.
        val own = Plans.manifest(
            Plans.step("name"),
            Plans.step("mobility"),
            Plans.step("location", req = true),
            Plans.step("site"),
            Plans.step("sen6x", false, "panel.theme"),
            Plans.step("calibrate", true, "panel.theme"),
            Plans.step("wifi"),
        )
        val c = walking(FakePort(), Plans.plan(own))
        assertEquals(listOf("location", "calibrate", "wifi"), c.state.value.order.map { it.id })
        assertEquals(listOf("name", "mobility", "site", "sen6x"), c.state.value.hidden.map { it.id })
    }

    @Test
    fun withoutATemplateAFixedThingWalksOnlyTheLocationStep() = runTest(UnconfinedTestDispatcher()) {
        val c = walking(FakePort(), Plans.plan(SetupManifest.NONE))
        assertEquals(listOf(location), c.state.value.order)
        assertEquals(SetupPage.Step(location), c.at)
        val moving = walking(FakePort(), Plans.plan(SetupManifest.NONE, Plans.page(mobility = "moving")))
        assertEquals(SetupPage.Done, moving.at)
    }

    @Test
    fun aRequiredLocationKeepsNextAndSkipOffUntilTheBoardHoldsACell() = runTest(UnconfinedTestDispatcher()) {
        val port = FakePort()
        val c = walking(port)
        val acks = Acks()
        assertEquals(SetupPage.Step(location), c.at)
        assertFalse(c.state.value.canAdvance)
        assertFalse(c.state.value.canSkip)
        c.skip(acks.ack) { SetupForms() }
        c.next(ack = acks.ack) { SetupForms() }
        assertEquals(SetupPage.Step(location), c.at)
        assertTrue(acks.sent.isEmpty())
        c.onPlan(Plans.plan(page = Plans.page(cell = Plans.CELL)))
        assertTrue(c.state.value.canAdvance)
        c.next(ack = acks.ack) { SetupForms() }
        assertEquals(SetupPage.Step(StepId.WIFI), c.at)
    }

    @Test
    fun nextAcksTheStepWithTheHiddenStepsAndMovesOn() = runTest(UnconfinedTestDispatcher()) {
        val c = walking(FakePort(), located)
        val acks = Acks()
        c.next(ack = acks.ack) { SetupForms() }
        assertEquals(listOf(listOf(location, StepId.NAME, StepId.SITE, StepId.PAIRING, StepId.LAN, StepId.BONDS)), acks.sent)
        assertEquals(SetupPage.Step(StepId.WIFI), c.at)
    }

    @Test
    fun theBoardIsToldThatTheStepsInTheSettingsAreDone() = runTest(UnconfinedTestDispatcher()) {
        // What the board keeps after the first page is all it needs to never ask for one of them again.
        val c = walking(FakePort(), located)
        var kept: Int? = null
        c.next(ack = { ids -> located.ackWith(ids).also { kept = it } != null }) { SetupForms() }
        val after = Plans.plan(page = Plans.page(cell = Plans.CELL, setupV = Plans.BOARD_V, ack = kept))
        assertEquals(listOf(StepId.WIFI), after.steps.filterNot { it.done }.map { it.id })
        assertTrue(after.boardSetUp)
    }

    @Test
    fun skipAcksAnOptionalStepAndMovesOn() = runTest(UnconfinedTestDispatcher()) {
        val c = walking(FakePort(), located)
        c.next { SetupForms() }
        assertEquals(SetupPage.Step(StepId.WIFI), c.at)
        assertTrue(c.state.value.canSkip)
        val acks = Acks()
        c.skip(acks.ack) { SetupForms() }
        assertEquals(StepId.WIFI, acks.sent.single().first())
        assertEquals(SetupPage.Done, c.at)
    }

    @Test
    fun aFailedSaveOrAckStaysOnThePage() = runTest(UnconfinedTestDispatcher()) {
        val c = walking(FakePort(), located)
        c.next { SetupForms() }
        assertEquals(SetupPage.Step(StepId.WIFI), c.at)
        val acks = Acks()
        c.next(save = { false }, ack = acks.ack) { SetupForms() }
        assertEquals(SetupPage.Step(StepId.WIFI), c.at, "a refused or unconfirmed save stays")
        assertTrue(acks.sent.isEmpty(), "nothing is acked before the save is confirmed")
        acks.answer = false
        c.next(save = { true }, ack = acks.ack) { SetupForms() }
        assertEquals(SetupPage.Step(StepId.WIFI), c.at, "an ack the device did not confirm stays")
        c.skip(acks.ack) { SetupForms() }
        assertEquals(SetupPage.Step(StepId.WIFI), c.at)
        acks.answer = true
        c.next(save = { true }, ack = acks.ack) { SetupForms() }
        assertEquals(SetupPage.Done, c.at)
    }

    @Test
    fun anUnconfirmedAckSaysWhyAndRetrySendsOnlyTheAck() = runTest(UnconfinedTestDispatcher()) {
        val c = walking(FakePort(), located)
        c.next { SetupForms() }
        val acks = Acks(answer = false)
        var saves = 0
        c.next(save = { saves++; true }, ack = acks.ack) { SetupForms() }
        assertEquals(SetupPage.Step(StepId.WIFI), c.at)
        assertTrue(c.state.value.ackFailed, "the page says the sensor did not confirm")
        c.retryAck(acks.ack) { SetupForms() }
        assertTrue(c.state.value.ackFailed, "a second miss still says why")
        acks.answer = true
        c.retryAck(acks.ack) { SetupForms() }
        assertEquals(1, saves, "Retry sends only the ack, the values are already on the sensor")
        assertEquals(3, acks.sent.size)
        assertEquals(SetupPage.Done, c.at)
        assertFalse(c.state.value.ackFailed)
    }

    @Test
    fun retryWaitsForAnAreaDraftedAfterAFailedBit() = runTest(UnconfinedTestDispatcher()) {
        // The bit failed on Location, then a new area was drafted.
        val manifest = Plans.manifest(Plans.step("location", req = true), Plans.step("wifi"))
        val c = walking(FakePort(), Plans.plan(manifest, Plans.page(cell = Plans.CELL)))
        assertEquals(SetupPage.Step(location), c.at)
        val acks = Acks(answer = false)
        c.next(ack = acks.ack) { SetupForms() }
        assertTrue(c.state.value.ackFailed)
        acks.answer = true
        var forms = SetupForms(locationUnsaved = true)
        c.retryAck(acks.ack) { forms }
        assertEquals(1, acks.sent.size, "Retry sends nothing while the area is unsaved")
        assertEquals(SetupPage.Step(location), c.at)
        forms = SetupForms()
        c.retryAck(acks.ack) { forms }
        assertEquals(SetupPage.Step(StepId.WIFI), c.at)
    }

    @Test
    fun nextWaitsForAnUnsavedAreaAfterTheLocationStepLeftThePlan() = runTest(UnconfinedTestDispatcher()) {
        // No template Location, so a fixed Thing gets the app's own, and a mobility this app does not
        // know drops it while the page shows the area map.
        val manifest = Plans.manifest(Plans.step("wifi"))
        val c = walking(FakePort(), Plans.plan(manifest))
        assertEquals(SetupPage.Step(location), c.at)
        c.onPlan(Plans.plan(manifest, Plans.page(mobility = "unknown")))
        assertNull(c.state.value.step)
        val acks = Acks()
        c.next(ack = acks.ack) { SetupForms(locationUnsaved = true) }
        assertTrue(acks.sent.isEmpty())
        assertEquals(SetupPage.Step(location), c.at)
        c.next(ack = acks.ack) { SetupForms() }
        assertEquals(SetupPage.Step(StepId.WIFI), c.at)
    }

    @Test
    fun anAreaDraftedWhileTheBitIsSentKeepsThePage() = runTest(UnconfinedTestDispatcher()) {
        val manifest = Plans.manifest(Plans.step("location", req = true), Plans.step("wifi"))
        val c = walking(FakePort(), Plans.plan(manifest, Plans.page(cell = Plans.CELL)))
        val kept = CompletableDeferred<Boolean>()
        var forms = SetupForms()
        c.next(ack = { kept.await() }) { forms }
        assertTrue(c.state.value.saving)
        // A country found for the area lands in the draft while the bit is on its way.
        forms = SetupForms(locationUnsaved = true)
        kept.complete(true)
        assertEquals(SetupPage.Step(location), c.at, "the move asks the same rule as Next")
        assertFalse(c.state.value.ackFailed)
        forms = SetupForms()
        c.next(ack = { true }) { forms }
        assertEquals(SetupPage.Step(StepId.WIFI), c.at)
    }

    @Test
    fun aWorkingFlagLeftByTheKeptBitDoesNotHoldThePage() = runTest(UnconfinedTestDispatcher()) {
        // The bit write sets and clears the location form's working flag, and a derived form state
        // can still show it once the bit is kept.
        val manifest = Plans.manifest(Plans.step("location", req = true), Plans.step("wifi"))
        val c = walking(FakePort(), Plans.plan(manifest, Plans.page(cell = Plans.CELL)))
        val kept = CompletableDeferred<Boolean>()
        var forms = SetupForms()
        c.next(ack = { kept.await() }) { forms }
        forms = SetupForms(working = true)
        kept.complete(true)
        assertEquals(SetupPage.Step(StepId.WIFI), c.at, "one Next moves on once the bit is kept")
    }

    @Test
    fun nextWaitsForTheWifiAndSkipAndRetryDoNot() = runTest(UnconfinedTestDispatcher()) {
        val manifest = Plans.manifest(Plans.step("location", req = true), Plans.step("wifi"))
        val c = walking(FakePort(), Plans.plan(manifest, Plans.page(cell = Plans.CELL)))
        c.next(ack = { true }) { SetupForms() }
        assertEquals(SetupPage.Step(StepId.WIFI), c.at)
        val acks = Acks()
        c.next(ack = acks.ack) { SetupForms(offWifi = true) }
        assertTrue(acks.sent.isEmpty(), "Next sends nothing before the sensor is on a network")
        c.skip({ false }) { SetupForms(offWifi = true) }
        assertTrue(c.state.value.ackFailed)
        c.retryAck(acks.ack) { SetupForms(offWifi = true) }
        assertEquals(1, acks.sent.size)
        assertTrue(c.at != SetupPage.Step(StepId.WIFI))
    }

    @Test
    fun skipWaitsWhileAFormUnderThePageSends() = runTest(UnconfinedTestDispatcher()) {
        val manifest = Plans.manifest(Plans.step("location", req = true), Plans.step("wifi"))
        val c = walking(FakePort(), Plans.plan(manifest, Plans.page(cell = Plans.CELL)))
        c.next(ack = { true }) { SetupForms() }
        assertEquals(SetupPage.Step(StepId.WIFI), c.at)
        assertTrue(c.state.value.canSkip)
        val acks = Acks()
        c.skip(acks.ack) { SetupForms(working = true) }
        assertTrue(acks.sent.isEmpty(), "Skip sends no bit while a form sends")
        assertEquals(SetupPage.Step(StepId.WIFI), c.at)
        c.skip(acks.ack) { SetupForms(locationUnsaved = true) }
        assertEquals(1, acks.sent.size, "an unsaved area does not hold Skip")
        assertTrue(c.at != SetupPage.Step(StepId.WIFI))
    }

    @Test
    fun aRefusedSaveIsNoAckFailureAndBackClearsOne() = runTest(UnconfinedTestDispatcher()) {
        val c = walking(FakePort(), located)
        c.next { SetupForms() }
        val acks = Acks(answer = false)
        c.next(save = { false }, ack = acks.ack) { SetupForms() }
        assertFalse(c.state.value.ackFailed, "a refused save shows its own error")
        c.skip(acks.ack) { SetupForms() }
        assertTrue(c.state.value.ackFailed, "a Skip whose ack is not confirmed says why too")
        c.back()
        assertFalse(c.state.value.ackFailed)
        c.retryAck(acks.ack) { SetupForms() }
        assertEquals(1, acks.sent.size, "Retry does nothing once the page left the failure")
    }

    @Test
    fun skipWaitsForASaveAndASaveEndingAfterBackNeverMoves() = runTest(UnconfinedTestDispatcher()) {
        val c = walking(FakePort(), located)
        c.next { SetupForms() }
        val result = CompletableDeferred<Boolean>()
        c.next(save = { result.await() }) { SetupForms() }
        assertTrue(c.state.value.saving)
        assertFalse(c.state.value.canSkip)
        c.skip { SetupForms() }
        assertEquals(SetupPage.Step(StepId.WIFI), c.at, "Skip cannot race the save")
        c.back()
        assertEquals(SetupPage.Step(location), c.at)
        result.complete(true)
        assertEquals(SetupPage.Step(location), c.at, "a save that ends after Back never moves the wizard")
        assertFalse(c.state.value.saving)
    }

    @Test
    fun doneWaitsForEveryRequiredStep() = runTest(UnconfinedTestDispatcher()) {
        val c = walking(FakePort(), Plans.plan(page = Plans.page(cell = Plans.CELL)))
        c.next { SetupForms() }
        assertEquals(SetupPage.Step(StepId.WIFI), c.at)
        // The board's cell went away after Location, so Wi-Fi Next must not reach Done.
        c.onPlan(Plans.plan())
        c.next { SetupForms() }
        assertEquals(SetupPage.Step(StepId.WIFI), c.at)
        c.onPlan(Plans.plan(page = Plans.page(cell = Plans.CELL)))
        c.skip { SetupForms() }
        assertEquals(SetupPage.Done, c.at)
    }

    @Test
    fun theLastPageAcksTheHiddenStepsNotDoneThenOpensTheSensor() = runTest(UnconfinedTestDispatcher()) {
        // Both pages are acked, the hidden steps are not, so they would stay pending.
        val port = FakePort()
        val c = walking(port, Plans.plan(page = Plans.page(cell = Plans.CELL, setupV = Plans.BOARD_V, ack = 0b1010)))
        repeat(2) { c.next { SetupForms() } }
        assertEquals(SetupPage.Done, c.at)
        c.setNickname("Balcony")
        val acks = Acks(answer = false)
        c.next(ack = acks.ack) { SetupForms() }
        assertEquals(listOf(listOf(StepId.NAME, StepId.SITE, StepId.PAIRING, StepId.LAN, StepId.BONDS)), acks.sent)
        assertFalse(c.state.value.closed, "an unconfirmed ack stays on Done")
        assertTrue(c.state.value.ackFailed)
        c.setNickname("Kitchen")
        acks.answer = true
        c.retryAck(acks.ack) { SetupForms() }
        assertEquals(2, acks.sent.size)
        assertTrue(c.state.value.closed && c.state.value.toSensor)
        assertEquals("Kitchen", port.nicknames["AA"], "the name as it is now")
    }

    @Test
    fun anUnsupportedRequiredStepOffersNeitherNextNorSkip() = runTest(UnconfinedTestDispatcher()) {
        val manifest = Plans.manifest(Plans.step("calibrate", req = true))
        val c = walking(FakePort(), Plans.plan(manifest, Plans.page(mobility = "moving")))
        assertEquals(SetupPage.Step(StepId("calibrate")), c.at)
        assertEquals(PlanStepKind.UNSUPPORTED, c.state.value.step?.kind)
        assertFalse(c.state.value.canAdvance)
        assertFalse(c.state.value.canSkip)
    }

    @Test
    fun aBoardStepTitleIsItsTemplateLabelInTheAppLanguage() = runTest(UnconfinedTestDispatcher()) {
        val label = LocalizedText(mapOf(LocalizedText.UNTAGGED to "Display", "ar" to "الشاشة"))
        val manifest = Plans.manifest(ManifestStep(StepId("panel"), required = true, keys = listOf("panel.theme"), label = label), Plans.step("tune", true, "panel.theme"))
        val c = walking(FakePort(), Plans.plan(manifest, Plans.page(mobility = "moving")))
        assertEquals("Display", c.state.value.title("en"))
        assertEquals("الشاشة", c.state.value.title("ar"))
        c.next { SetupForms() }
        assertEquals(SetupPage.Step(StepId("tune")), c.at)
        assertNull(c.state.value.title("en"), "a step without a label keeps the Sensor settings title")
    }

    @Test
    fun aBoardStepShowsItsFieldsAndSavesBeforeItsAck() = runTest(UnconfinedTestDispatcher()) {
        val manifest = Plans.manifest(Plans.step("panel", true, "panel.theme"))
        val c = walking(FakePort(), Plans.plan(manifest, Plans.page(mobility = "moving")))
        assertEquals(PlanStepKind.GENERIC, c.state.value.step?.kind)
        assertEquals(listOf("panel.theme"), c.state.value.step?.fields?.map { it.field.key })
        val order = mutableListOf<String>()
        c.next(save = { order += "save"; true }, ack = { order += "ack"; true }) { SetupForms() }
        assertEquals(listOf("save", "ack"), order)
        assertEquals(SetupPage.Done, c.at)
    }

    @Test
    fun mobilityFoldsIntoLocationWhenBothArePlanned() = runTest(UnconfinedTestDispatcher()) {
        val manifest = Plans.manifest(
            Plans.step("name", req = false),
            Plans.step("mobility", req = false),
            Plans.step("location", req = true),
            Plans.step("wifi", req = false),
        )
        val c = walking(FakePort(), Plans.plan(manifest, Plans.page(cell = Plans.CELL)))
        assertEquals(listOf(StepId.LOCATION, StepId.WIFI), c.state.value.order)
        assertTrue(StepId.MOBILITY in c.state.value.hidden)
        val acks = Acks()
        assertEquals(SetupPage.Step(StepId.LOCATION), c.at)
        c.next(ack = acks.ack) { SetupForms() } // Location (also acks hidden Mobility)
        assertTrue(StepId.MOBILITY in acks.sent.last())
        assertEquals(SetupPage.Step(StepId.WIFI), c.at)
    }

    @Test
    fun mobilityStaysAckedWhenSwitchingFixedToMovingOnSyntheticLocation() = runTest(UnconfinedTestDispatcher()) {
        val manifest = Plans.manifest(Plans.step("mobility", req = false), Plans.step("wifi", req = false))
        val c = walking(FakePort(), Plans.plan(manifest, Plans.page(mobility = "fixed")))
        assertEquals(SetupPage.Step(StepId.LOCATION), c.at)
        assertTrue(StepId.MOBILITY in c.state.value.hidden)
        // Switching to moving drops the synthetic Location step while the Location page is still open.
        c.onPlan(Plans.plan(manifest, Plans.page(mobility = "moving")))
        assertTrue(StepId.MOBILITY in c.state.value.hidden)
        val acks = Acks()
        c.next(ack = acks.ack) { SetupForms() }
        assertTrue(StepId.MOBILITY in acks.sent.last())
        assertEquals(SetupPage.Step(StepId.WIFI), c.at)
    }

    @Test
    fun aStepThatLeavesThePlanStillAdvances() = runTest(UnconfinedTestDispatcher()) {
        // No template Location, so a fixed Thing gets the app's own. Choosing moving drops it.
        val manifest = Plans.manifest(Plans.step("wifi"))
        val c = walking(FakePort(), Plans.plan(manifest))
        assertEquals(SetupPage.Step(location), c.at)
        assertFalse(c.state.value.canAdvance)
        c.onPlan(Plans.plan(manifest, Plans.page(mobility = "moving")))
        assertEquals(SetupPage.Step(location), c.at, "the page stays while the owner reads it")
        assertTrue(c.state.value.canAdvance)
        c.next { SetupForms() }
        assertEquals(SetupPage.Step(StepId.WIFI), c.at)
        c.back()
        assertEquals(SetupPage.Step(location), c.at)
    }

    @Test
    fun backStopsAtTheFirstPageAfterPairingAndCloseAsks() = runTest(UnconfinedTestDispatcher()) {
        val c = walking(FakePort(), located)
        c.next { SetupForms() }
        assertEquals(SetupPage.Step(StepId.WIFI), c.at)
        c.back()
        assertEquals(SetupPage.Step(location), c.at)
        assertTrue(c.state.value.canGoBack)
        c.back()
        assertEquals(SetupPage.Air, c.at)
        c.back()
        assertEquals(SetupPage.Air, c.at)
        assertTrue(c.state.value.askClose)
        c.dismissClose()
        c.leave { SetupForms() }
        assertTrue(c.state.value.askClose, "the arrow of the bar asks too")
        c.finish()
        assertTrue(c.state.value.closed)
        assertFalse(c.state.value.toSensor)
    }

    @Test
    fun closingBeforePairingDoesNotAsk() = runTest(UnconfinedTestDispatcher()) {
        val c = controller(FakePort())
        c.back()
        assertFalse(c.state.value.askClose)
        assertTrue(c.state.value.closed)
    }

    @Test
    fun backFromAWrongTapEndsItsConnection() = runTest(UnconfinedTestDispatcher()) {
        val port = FakePort()
        controller(port).back()
        assertEquals(listOf("connect AA", "stop AA"), port.calls)
        // Nothing runs any more after a failure, and a sensor that is added stays connected.
        val failed = FakePort()
        controller(failed).also { failed.links.getValue("AA").value = SetupLink.Unreachable }.back()
        val added = FakePort()
        paired(added).finish()
        val known = FakePort()
        controller(known, resume = "AA").finish()
        for (other in listOf(failed, added, known)) assertEquals(listOf("connect AA"), other.calls)
    }

    @Test
    fun aPageWithNoSensorClosesAtOnce() = runTest(UnconfinedTestDispatcher()) {
        // An older app could save its Find page, and that page does not exist any more.
        val port = FakePort()
        assertTrue(controller(port, pick = null).state.value.closed)
        assertEquals(emptyList(), port.calls)
    }

    @Test
    fun tryAgainDoesNothingWithoutAFailure() = runTest(UnconfinedTestDispatcher()) {
        val port = FakePort()
        val c = controller(port)
        c.retry()
        assertEquals(1, port.calls.count { it == "connect AA" }, "it still connects")
        port.ready("AA")
        c.retry()
        assertEquals(SetupPage.Loading, c.at)
        assertEquals(1, port.calls.count { it == "connect AA" })
    }

    @Test
    fun oldFirmwareFailsWithUpdateFirmware() = runTest(UnconfinedTestDispatcher()) {
        val port = FakePort()
        val c = controller(port)
        port.ready("AA", protocol = 2)
        assertEquals(SetupFailure.UPDATE_FIRMWARE, c.state.value.failure)
        assertEquals(SetupPage.Connect, c.at)
    }

    @Test
    fun wrongPinAndCancelShowOneMessage() = runTest(UnconfinedTestDispatcher()) {
        val port = FakePort()
        val c = controller(port)
        port.links.getValue("AA").value = SetupLink.PairingRefused
        assertEquals(SetupFailure.PAIRING, c.state.value.failure)
        assertFalse(c.state.value.pairing)
        port.links.getValue("AA").value = SetupLink.Connecting
        c.retry()
        assertNull(c.state.value.failure)
        assertEquals(aa, c.state.value.selected, "it connects the same sensor again")
        assertTrue(c.state.value.pairing)
        assertEquals(2, port.calls.count { it == "connect AA" })
        port.links.getValue("AA").value = SetupLink.Unreachable
        assertEquals(SetupFailure.UNREACHABLE, c.state.value.failure)
        port.links.getValue("AA").value = SetupLink.Connecting
        c.retry()
        port.links.getValue("AA").value = SetupLink.PairingTimedOut
        assertEquals(SetupFailure.PAIRING_TIME, c.state.value.failure, "the PIN came too late, which the person can change")
    }

    @Test
    fun aNewSensorPickedOnMyDevicesPairsAtOnce() = runTest(UnconfinedTestDispatcher()) {
        val port = FakePort()
        val c = SetupController(backgroundScope, port, pick = aa)
        assertTrue("connect AA" in port.calls)
        assertTrue(c.state.value.pairing)
        port.ready("AA")
        assertEquals(SetupPage.Loading, c.at)
        assertTrue(c.state.value.paired)
    }

    @Test
    fun anAddedSensorRunsSetupAgainWithItsNickname() = runTest(UnconfinedTestDispatcher()) {
        val port = FakePort()
        port.nicknames["BB"] = "Kitchen"
        val c = controller(port, pick = SetupCandidate("BB", "OS-2"))
        port.ready("BB")
        assertEquals(SetupPage.Loading, c.at)
        assertEquals("Kitchen", c.state.value.nickname)
    }

    @Test
    fun resumeWaitsForThePlanAndReconnectsSilently() = runTest(UnconfinedTestDispatcher()) {
        val port = FakePort()
        val c = controller(port, resume = "AA")
        assertEquals(SetupPage.Loading, c.at)
        assertTrue(c.state.value.paired)
        assertTrue("connect AA" in port.calls)
        port.links.getValue("AA").value = SetupLink.Unreachable
        assertNull(c.state.value.failure)
        c.onPlan(Plans.plan(page = Plans.page(setupV = Plans.BOARD_V, ack = 0b1)))
        assertEquals(SetupPage.Step(location), c.at, "Finish setup goes straight to what is left")
        assertFalse(c.state.value.canAdvance)
        assertFalse(c.state.value.canGoBack)
        c.back()
        assertTrue(c.state.value.askClose)
    }

    @Test
    fun aSetupTakenUpAgainFollowsTheSavedName() = runTest(UnconfinedTestDispatcher()) {
        val port = FakePort()
        port.savedNames.value = mapOf("AA" to "Kitchen")
        val c = controller(port, resume = "AA")
        assertEquals("Kitchen", c.state.value.sensorName)
        // A scan heard the new name while the wizard shows.
        port.savedNames.value = mapOf("AA" to "Office")
        assertEquals("Office", c.state.value.sensorName)
    }

    @Test
    fun onlyATappedRowOffersItsNameToTheConnection() = runTest(UnconfinedTestDispatcher()) {
        val resumed = FakePort()
        resumed.savedNames.value = mapOf("AA" to "Kitchen")
        val c = controller(resumed, resume = "AA")
        assertEquals("Kitchen", c.state.value.sensorName)
        assertEquals(listOf<Pair<String, String?>>("AA" to null), resumed.offeredNames, "a cached name could replace one a scan just saved")

        val tapped = FakePort()
        tapped.savedNames.value = mapOf("BB" to "Garage")
        controller(tapped, pick = SetupCandidate("BB", "OS-2"))
        assertEquals(listOf<Pair<String, String?>>("BB" to "OS-2"), tapped.offeredNames)
    }

    @Test
    fun aTappedSensorFollowsItsSavedNameOnly() = runTest(UnconfinedTestDispatcher()) {
        val port = FakePort()
        val c = paired(port)
        assertEquals("OS-1", c.state.value.sensorName, "the tapped row names it until the phone saved one")
        port.savedNames.value = mapOf("BB" to "Garage")
        assertEquals("OS-1", c.state.value.sensorName)
        port.savedNames.value = mapOf("AA" to "Office")
        assertEquals("Office", c.state.value.sensorName)
    }

    @Test
    fun aNameThePhoneCannotSaveStaysOnThePageAndSaysSo() = runTest(UnconfinedTestDispatcher()) {
        val port = FakePort()
        val c = atTheEnd(port)
        c.setNickname("Balcony")
        port.full = true
        c.next { SetupForms() }
        assertEquals(SetupPage.Done, c.at)
        assertTrue(c.state.value.notSaved)
        assertFalse(c.state.value.saving || c.state.value.closed)
        port.full = false
        c.next { SetupForms() }
        assertEquals("Balcony", port.nicknames["AA"])
        assertTrue(c.state.value.toSensor)
    }

    /** On the last page, with every bit on the board. */
    private fun TestScope.atTheEnd(port: FakePort): SetupController {
        val c = walking(port, Plans.plan(page = Plans.page(cell = Plans.CELL, setupV = Plans.BOARD_V, ack = 0b1111111)))
        repeat(2) { c.next { SetupForms() } }
        assertEquals(SetupPage.Done, c.at)
        return c
    }

    @Test
    fun theArrowOnTheLastPageKeepsTheTypedName() = runTest(UnconfinedTestDispatcher()) {
        val port = FakePort()
        val c = atTheEnd(port)
        c.setNickname("Balcony")
        c.leave { SetupForms() }
        assertEquals("Balcony", port.nicknames["AA"])
        assertTrue(c.state.value.closed && c.state.value.toSensor)

        // A phone that cannot save it says so once, and the next tap leaves.
        val full = FakePort().apply { this.full = true }
        val stuck = atTheEnd(full)
        stuck.setNickname("Balcony")
        stuck.leave { SetupForms() }
        assertTrue(stuck.state.value.notSaved)
        stuck.leave { SetupForms() }
        assertTrue(stuck.state.value.closed)
    }

    @Test
    fun theLastPageLeavesASavedNameAlone() = runTest(UnconfinedTestDispatcher()) {
        val port = FakePort()
        port.nicknames["AA"] = "Kitchen"
        port.naming = CompletableDeferred()
        val c = controller(port, resume = "AA")
        c.onPlan(Plans.plan(Plans.manifest(Plans.step("wifi")), Plans.page(cell = Plans.CELL)).copy(boardSetUp = false))
        c.next { SetupForms() }
        assertEquals(SetupPage.Done, c.at)
        assertEquals("", c.state.value.nickname, "the phone has not read it yet")
        c.next { SetupForms() }
        assertEquals("Kitchen", port.nicknames["AA"])
        assertTrue(c.state.value.toSensor)
    }

    /** Android ended the app on the last page. The phone still has the name from before. */
    @Test
    fun aNameTypedBeforeTheAppEndedIsInTheFieldAgainAndIsSaved() = runTest(UnconfinedTestDispatcher()) {
        val port = FakePort()
        port.nicknames["AA"] = "Kitchen"
        val c = SetupController(backgroundScope, port, resumeId = "AA", goesOn = true, typed = "Balcony")
        c.onPlan(Plans.plan(page = Plans.page(cell = Plans.CELL, setupV = Plans.BOARD_V, ack = 0b1111111)))
        assertEquals(SetupPage.Done, c.at)
        assertEquals("Balcony", c.state.value.nickname)
        c.next { SetupForms() }
        assertEquals("Balcony", port.nicknames["AA"])
    }

    @Test
    fun nicknameIsAtMost32CharactersAndOnlyReachesTheStore() = runTest(UnconfinedTestDispatcher()) {
        val port = FakePort()
        val c = atTheEnd(port)
        c.setNickname("x".repeat(40))
        assertFalse(c.state.value.nicknameValid)
        assertFalse(c.state.value.canAdvance)
        c.next { SetupForms() }
        assertFalse(c.state.value.closed)
        c.setNickname("  Balcony  ")
        c.next { SetupForms() }
        assertEquals("Balcony", port.nicknames["AA"])
        assertEquals(listOf("saveNickname AA"), port.calls.filter { it.contains("AA") && !it.startsWith("connect") })
        assertTrue(port.calls.none { it.contains("Balcony") })
    }

    @Test
    fun anEmptyNameTakesTheSavedOneAway() = runTest(UnconfinedTestDispatcher()) {
        val port = FakePort()
        port.nicknames["AA"] = "Old"
        val c = atTheEnd(port)
        assertEquals("Old", c.state.value.nickname)
        c.setNickname(" ")
        c.next { SetupForms() }
        assertNull(port.nicknames["AA"])
    }
}
