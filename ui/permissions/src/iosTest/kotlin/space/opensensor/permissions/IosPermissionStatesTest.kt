package space.opensensor.permissions

import kotlin.test.Test
import kotlin.test.assertEquals

/** Every system value keeps its meaning in the Permissions row. */
class IosPermissionStatesTest {
    private fun states(bluetooth: Long, location: Long, notifications: Long) = iosPermissionStates(bluetooth, location, notifications).values.toList()

    @Test
    fun neverAskedRestrictedDeniedAndGrantedStayApart() {
        assertEquals(List(3) { AccessStatus.NOT_DETERMINED }, states(0, 0, 0))
        assertEquals(listOf(AccessStatus.RESTRICTED, AccessStatus.RESTRICTED, AccessStatus.DENIED), states(1, 1, 1))
        assertEquals(listOf(AccessStatus.DENIED, AccessStatus.DENIED, AccessStatus.GRANTED), states(2, 2, 2))
        assertEquals(List(3) { AccessStatus.GRANTED }, states(3, 3, 3))
        assertEquals(listOf(AccessStatus.UNKNOWN, AccessStatus.GRANTED, AccessStatus.GRANTED), states(9, 4, 4))
    }

    @Test
    fun localNetworkHasNoLine() {
        assertEquals(listOf(AccessKind.BLUETOOTH, AccessKind.APPROX_LOCATION, AccessKind.NOTIFICATIONS), iosPermissionStates(3, 3, 2).keys.toList())
    }
}
