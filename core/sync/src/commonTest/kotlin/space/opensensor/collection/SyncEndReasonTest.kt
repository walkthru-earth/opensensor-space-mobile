package space.opensensor.collection

import space.opensensor.data.DeviceContinuityPolicy.Reason
import space.opensensor.link.DisconnectCause
import space.opensensor.link.retryable
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class SyncEndReasonTest {
    @Test
    fun aRefusedIdentityNamesDifferentHardwareAndIsNeverRetried() {
        val different = DisconnectCause.Rejected("identity", Reason.HARDWARE_CHANGED)
        assertEquals(SyncEndReason.DIFFERENT_HARDWARE, different.endReason())
        assertFalse(different.retryable)
        assertEquals(SyncEndReason.OTHER, DisconnectCause.Rejected("identity", Reason.THING_MISSING).endReason())
        assertEquals(SyncEndReason.OTHER, DisconnectCause.Rejected("setup failed").endReason())
    }
}
