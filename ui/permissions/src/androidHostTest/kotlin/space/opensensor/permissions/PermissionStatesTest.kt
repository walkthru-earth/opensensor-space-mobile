package space.opensensor.permissions

import android.Manifest
import kotlin.test.Test
import kotlin.test.assertEquals

/** Android tells only granted or not, so these are the two states it can have. */
class PermissionStatesTest {
    @Test
    fun android12HasNoNotificationPermission() {
        val states = androidPermissionStates(31, granted = { true }, notificationsOn = { error("not read") })
        assertEquals(mapOf(AccessKind.BLUETOOTH to AccessStatus.GRANTED, AccessKind.APPROX_LOCATION to AccessStatus.GRANTED), states)
    }

    @Test
    fun android13ReportsEachAndBluetoothNeedsBothGrants() {
        val granted = setOf(Manifest.permission.BLUETOOTH_SCAN)
        val states = androidPermissionStates(33, granted = { it in granted }, notificationsOn = { true })
        val expected = mapOf(AccessKind.BLUETOOTH to AccessStatus.DENIED, AccessKind.APPROX_LOCATION to AccessStatus.DENIED, AccessKind.NOTIFICATIONS to AccessStatus.GRANTED)
        assertEquals(expected, states)
    }

    /** The group grant does not promise this one, so it has its own line (docs/lessons-learned.md). */
    @Test
    fun android37ShowsTheLocalNetworkPermission() {
        val bluetoothOnly = setOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        val missing = androidPermissionStates(37, granted = { it in bluetoothOnly }, notificationsOn = { false })
        assertEquals(AccessStatus.DENIED, missing[AccessKind.LOCAL_NETWORK])
        assertEquals(AccessStatus.DENIED, missing[AccessKind.NOTIFICATIONS])
        val held = androidPermissionStates(37, granted = { true }, notificationsOn = { true })
        assertEquals(AccessStatus.GRANTED, held[AccessKind.LOCAL_NETWORK])
        assertEquals(null, androidPermissionStates(36, granted = { true }, notificationsOn = { true })[AccessKind.LOCAL_NETWORK])
    }
}
