package space.opensensor.permissions

import android.Manifest
import kotlin.test.Test
import kotlin.test.assertEquals

class PermissionStatesTest {
    @Test
    fun android12HasNoNotificationPermission() {
        val states = androidPermissionStates(31, granted = { true }, notificationsOn = { error("not read") })
        assertEquals(mapOf(AccessKind.BLUETOOTH to true, AccessKind.APPROX_LOCATION to true), states)
    }

    @Test
    fun android13ReportsEachAndBluetoothNeedsBothGrants() {
        val granted = setOf(Manifest.permission.BLUETOOTH_SCAN)
        val states = androidPermissionStates(33, granted = { it in granted }, notificationsOn = { true })
        assertEquals(mapOf(AccessKind.BLUETOOTH to false, AccessKind.APPROX_LOCATION to false, AccessKind.NOTIFICATIONS to true), states)
    }
}
