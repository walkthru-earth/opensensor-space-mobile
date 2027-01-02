package space.opensensor.setup

import space.opensensor.data.protocol.WifiState
import space.opensensor.data.sync.PlanStepKind
import space.opensensor.device.DeviceConfigUiState
import space.opensensor.model.StepId

/** What the Device settings forms under the wizard's page hold, read the moment the wizard would move on. */
data class SetupForms(
    /** The area map holds a cell or country the board does not store. Only the map's Save sends it. */
    val locationUnsaved: Boolean = false,
    /** A location, site or board form is sending. */
    val working: Boolean = false,
    /** The sensor says that it is not on a Wi-Fi network now, also while it joins one and after a failed try. */
    val offWifi: Boolean = false,
) {
    companion object {
        /** The forms of [config], none before the picked sensor's controller exists. */
        fun of(config: DeviceConfigUiState?): SetupForms = SetupForms(
            locationUnsaved = config?.location?.unsaved == true,
            working = config != null && (config.location.working || config.site.working || config.board.working),
            offWifi = config?.wifiState.let { it != null && it != WifiState.CONNECTED },
        )
    }
}

/**
 * The page draws the area map, a Location or Mobility page that is not a board or unsupported step.
 * It is known by the page id, so it still holds once its step left the plan.
 */
val SetupUiState.drawsAreaMap: Boolean get() {
    val id = (page as? SetupPage.Step)?.id ?: return false
    val kind = step?.kind
    return (id == StepId.LOCATION || id == StepId.MOBILITY) && kind != PlanStepKind.GENERIC && kind != PlanStepKind.UNSUPPORTED
}

/**
 * The one rule for moving on from the wizard's page, asked by Next and by Retry after an unconfirmed
 * bit before they send. The page passes [SetupUiState.canAdvance], no form is sending, and an unsaved
 * area holds the page that draws the area map. A plan that drops the Location step while its page
 * shows cannot open the way, as the hold follows the page and not the plan step. Skip is not asked,
 * since it leaves the page without its values.
 */
fun mayAdvance(state: SetupUiState, forms: SetupForms): Boolean =
    state.canAdvance && !forms.working && !(forms.locationUnsaved && state.drawsAreaMap)

/**
 * Next on the Wi-Fi page waits for the join, so nobody leaves with a mistyped passphrase unseen. The way
 * past it is Skip, which says *Go on without Wi-Fi* there. No plan requires Wi-Fi, so Skip is always there.
 * Only the tap on Next asks this. A network lost while the bit is sent keeps nobody on the page.
 */
fun waitsForWifi(state: SetupUiState, forms: SetupForms): Boolean =
    forms.offWifi && state.step?.id == StepId.WIFI

/**
 * The rule again once the save or bit of Next or Retry ended, before the page moves on. That work sets
 * and clears the forms' working flag itself, and a derived form state can still show it, so the flag
 * is not asked again. An area drafted while the bit was sent still holds the page.
 */
fun mayMoveOn(state: SetupUiState, forms: SetupForms): Boolean = mayAdvance(state, forms.copy(working = false))
