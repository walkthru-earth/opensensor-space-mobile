package space.opensensor.setup

import space.opensensor.data.ble.ConfigSnapshot
import space.opensensor.data.protocol.DeviceConfig
import space.opensensor.data.protocol.WifiConfig
import space.opensensor.data.sync.SetupPlan
import space.opensensor.device.DeviceConfigSnapshot
import space.opensensor.device.DeviceConfigUiState
import space.opensensor.model.StepId
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The one rule Next, Retry and the move after a kept bit ask, on plain states. */
class SetupGateTest {
    private val unsaved = SetupForms(locationUnsaved = true)
    private val saved = SetupForms()

    private fun on(id: StepId, plan: SetupPlan, saving: Boolean = false) =
        SetupUiState(page = SetupPage.Step(id), paired = true, plan = plan, saving = saving)

    /** A fixed Thing that stores a cell, with Location and Wi-Fi declared. */
    private val located = Plans.plan(Plans.manifest(Plans.step("location", req = true), Plans.step("wifi")), Plans.page(cell = Plans.CELL))

    @Test
    fun nextStaysOffOnTheLocationPageWhileTheAreaIsUnsaved() {
        val s = on(StepId.LOCATION, located)
        assertTrue(s.canAdvance, "the plan alone lets the page go")
        assertFalse(mayAdvance(s, unsaved))
        assertTrue(mayAdvance(s, saved))
    }

    @Test
    fun nextStaysOffOnAMobilityPageWhileTheAreaIsUnsaved() {
        // No Location declared and a mobility this app does not know, so Mobility has its own page.
        val plan = Plans.plan(Plans.manifest(Plans.step("mobility"), Plans.step("wifi")), Plans.page(mobility = "unknown"))
        val s = on(StepId.MOBILITY, plan)
        assertFalse(mayAdvance(s, unsaved))
        assertTrue(mayAdvance(s, saved))
    }

    @Test
    fun anUnsavedAreaHoldsTheLocationPageAfterItsStepLeftThePlan() {
        // No template Location, and a Thing that is no longer fixed drops the app's own Location step
        // while its page still shows the area map.
        val plan = Plans.plan(Plans.manifest(Plans.step("wifi")), Plans.page(mobility = "unknown"))
        val s = on(StepId.LOCATION, plan)
        assertTrue(s.step == null && s.canAdvance, "the plan no longer holds the page")
        assertTrue(s.drawsAreaMap)
        assertFalse(mayAdvance(s, unsaved))
        assertTrue(mayAdvance(s, saved))
    }

    @Test
    fun retryStaysOffWhileAnAreaDraftedAfterAFailedBitIsUnsaved() {
        // Retry asks the same rule as Next.
        val s = on(StepId.LOCATION, located).copy(ackFailed = true)
        assertFalse(mayAdvance(s, unsaved))
        assertTrue(mayAdvance(s, saved))
    }

    @Test
    fun anUnsavedAreaDoesNotHoldAPageWithoutTheAreaMap() {
        assertTrue(mayAdvance(on(StepId.WIFI, located), unsaved))
        assertTrue(mayAdvance(SetupUiState(page = SetupPage.Done, paired = true, plan = located), unsaved))
    }

    @Test
    fun nextStaysOffWhileSavingWhileAFormSendsAndOnARequiredStepNotDone() {
        assertFalse(mayAdvance(on(StepId.LOCATION, located, saving = true), saved), "Next or Retry is already sending")
        assertFalse(mayAdvance(on(StepId.WIFI, located), SetupForms(working = true)), "a form is sending")
        val noCell = Plans.plan(Plans.manifest(Plans.step("location", req = true)), Plans.page(cell = ""))
        assertFalse(mayAdvance(on(StepId.LOCATION, noCell), saved), "a fixed Thing needs its cell")
        assertFalse(mayAdvance(SetupUiState(page = SetupPage.Loading, paired = true), saved))
        assertFalse(mayAdvance(SetupUiState(), saved), "Find has no Next")
    }

    @Test
    fun theMoveAfterTheWorkAsksTheAreaButNotTheWorkingFlag() {
        val s = on(StepId.LOCATION, located)
        assertTrue(mayMoveOn(s, SetupForms(working = true)), "the work itself set the flag")
        assertFalse(mayMoveOn(s, SetupForms(locationUnsaved = true, working = true)))
        assertFalse(mayMoveOn(on(StepId.LOCATION, located, saving = true), saved))
    }

    private fun wifi(state: String?) = SetupForms.of(
        DeviceConfigUiState(DeviceConfigSnapshot(config = ConfigSnapshot(DeviceConfig(wifi = WifiConfig(on = 1, ssid = "home", state = state)), rebootRequired = false, rawJson = "", atEpochMs = 1))),
    )

    @Test
    fun nextOnTheWifiPageWaitsUntilTheSensorIsOnANetwork() {
        val s = on(StepId.WIFI, located)
        for (state in listOf("off", "connecting", "failed")) assertTrue(waitsForWifi(s, wifi(state)), state)
        assertFalse(waitsForWifi(s, wifi("connected")))
        assertFalse(waitsForWifi(s, wifi(null)), "a sensor that reports no state holds nobody")
        assertFalse(waitsForWifi(s, SetupForms.of(null)))
        assertTrue(mayMoveOn(s, wifi("failed")), "a network lost while the bit is sent does not hold the page")
    }

    @Test
    fun onlyTheWifiPageWaitsForWifiAndItAlwaysHasAWayPastIt() {
        assertFalse(waitsForWifi(on(StepId.LOCATION, located), wifi("failed")))
        val needed = Plans.plan(Plans.manifest(Plans.step("wifi", req = true)), Plans.page(cell = Plans.CELL))
        assertTrue(on(StepId.WIFI, needed).canSkip, "also on a board that calls Wi-Fi required")
    }
}
