package space.opensensor.data

/**
 * Continuity checks after reading INFO, before persisting identity or collecting files.
 * Addresses and hardware IDs correlate an enrolled peer; neither is a cryptographic fingerprint.
 * [authenticatedBle] means the caller has completed the enrolled/owner-approved BLE connection.
 * A LAN HELLO and discovery records cannot authorize enrollment or a thing-generation change.
 * Boot and dictionary changes are deliberately not identity inputs. Firmware is one only for the
 * hardware id re-pin below.
 *
 * The hardware id (`dev`) is a salted id the firmware makes once (#172). The reflash that
 * creates the salt changes it while the Thing stays. So a changed `dev` is re-pinned quietly
 * ([Decision.Accept.hardwareRepinned]) only over authenticated Bluetooth, only with the same
 * Thing, and only when INFO `fw` differs from the [Identity.firmware] of the last session. Any
 * other changed `dev` is [Reason.HARDWARE_CHANGED]. Over LAN no changed `dev` is ever accepted. It
 * is [Reason.HARDWARE_CHANGE_REQUIRES_BLE], which sends the caller on to bonded Bluetooth.
 */
object DeviceContinuityPolicy {
    /** [firmware] is INFO `fw`, for the saved side the one of the last accepted session. */
    data class Identity(val address: String, val deviceId: String?, val thing: String?, val firmware: String? = null)

    sealed interface Decision {
        /** [hardwareRepinned] means the caller saves the observed hardware id in place of the old one. */
        data class Accept(
            val thingChanged: Boolean = false,
            val invalidateLanToken: Boolean = false,
            val hardwareRepinned: Boolean = false,
        ) : Decision
        data class Reject(val reason: Reason) : Decision
    }

    /** Mapped to copy in the UI (`DeviceMessages.kt`). */
    enum class Reason {
        ENDPOINT_CHANGED,
        HARDWARE_CHANGED,

        /** Seen over LAN only. Bonded Bluetooth decides, see `DisconnectCause.bluetoothDecides`. */
        HARDWARE_CHANGE_REQUIRES_BLE,
        HARDWARE_MISSING,
        HARDWARE_MALFORMED,
        THING_MISSING,
        THING_MALFORMED,
        ENROLLMENT_REQUIRES_BLE,
        THING_CHANGE_REQUIRES_BLE,
        THING_CHANGE_REQUIRES_HARDWARE,
    }

    fun evaluate(expected: Identity?, observed: Identity, authenticatedBle: Boolean): Decision {
        if (observed.thing.isNullOrBlank()) return Decision.Reject(Reason.THING_MISSING)
        if (observed.thing in setOf(".", "..") || !thingId.matches(observed.thing)) {
            return Decision.Reject(Reason.THING_MALFORMED)
        }
        if (expected != null && !expected.address.equals(observed.address, ignoreCase = true)) {
            return Decision.Reject(Reason.ENDPOINT_CHANGED)
        }
        if (observed.deviceId != null && !hardwareId.matches(observed.deviceId)) {
            return Decision.Reject(Reason.HARDWARE_MALFORMED)
        }
        val previousId = expected?.deviceId
        if (previousId != null) {
            if (observed.deviceId == null) return Decision.Reject(Reason.HARDWARE_MISSING)
            if (!previousId.equals(observed.deviceId, ignoreCase = true)) {
                return when {
                    !authenticatedBle -> Decision.Reject(Reason.HARDWARE_CHANGE_REQUIRES_BLE)
                    reflashed(expected, observed) -> Decision.Accept(hardwareRepinned = true)
                    else -> Decision.Reject(Reason.HARDWARE_CHANGED)
                }
            }
        }
        val previousThing = expected?.thing
        if (previousThing == null) {
            return if (authenticatedBle) Decision.Accept() else Decision.Reject(Reason.ENROLLMENT_REQUIRES_BLE)
        }
        if (previousThing == observed.thing) return Decision.Accept()
        if (!authenticatedBle) return Decision.Reject(Reason.THING_CHANGE_REQUIRES_BLE)
        if (previousId == null || !hardwareId.matches(previousId)) {
            return Decision.Reject(Reason.THING_CHANGE_REQUIRES_HARDWARE)
        }
        return Decision.Accept(thingChanged = true, invalidateLanToken = true)
    }

    /** The salt making reflash, asked over bonded Bluetooth only. The same Thing and a firmware other than last time. */
    private fun reflashed(expected: Identity, observed: Identity): Boolean {
        if (expected.thing.isNullOrBlank() || expected.thing != observed.thing) return false
        val before = expected.firmware?.takeIf { it.isNotBlank() } ?: return false
        val now = observed.firmware?.takeIf { it.isNotBlank() } ?: return false
        return before != now
    }

    private val hardwareId = Regex("[0-9a-fA-F]{12}")
    private val thingId = Regex("[0-9A-Za-z._-]+")
}
