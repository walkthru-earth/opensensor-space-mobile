package space.opensensor.today

import space.opensensor.data.ble.ConnectionState
import space.opensensor.data.protocol.DeviceStatus
import space.opensensor.data.protocol.StatusNotice
import space.opensensor.settings.DetailLevel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class NoticeBannerTest {
    init {
        installAir()
    }

    private fun state(nt: Int?, connection: ConnectionState = ConnectionState.Ready(247), level: DetailLevel = DetailLevel.SIMPLE) = TodayUiState(
        snapshot = TodaySnapshot(connection = connection, status = DeviceStatus(noticeBits = nt)),
        level = level,
    )

    @Test
    fun simpleShowsTheTopNoticeLikeTheBoard() {
        // Battery low (bit 5) outranks setup needed (bit 0) and the flash fallback (bit 4).
        assertEquals(StatusNotice.BATTERY_LOW, state(0b110001).notice)
        assertEquals(StatusNotice.FLASH_FALLBACK, state(0b010000).notice)
    }

    @Test
    fun aStoppedUploadShowsOnlyWhenNothingElseIsRaised() {
        // Bit 6 is the lowest priority, below the flash fallback (bit 4).
        assertEquals(StatusNotice.UPLOAD_STOPPED, state(0b1000000).notice)
        assertEquals(StatusNotice.FLASH_FALLBACK, state(0b1010000).notice)
        assertFalse(StatusNotice.UPLOAD_STOPPED.isFault)
    }

    @Test
    fun noNoticeWithoutBitsOrOnOlderFirmware() {
        assertNull(state(0).notice)
        assertNull(state(null).notice)
        assertNull(TodayUiState().notice)
    }

    @Test
    fun aStatusFromAnEarlierLinkShowsNoNotice() {
        assertNull(state(0b100000, ConnectionState.Disconnected).notice)
        assertNull(state(0b100000, ConnectionState.Connecting).notice)
    }

    @Test
    fun everyNoticeHasItsOwnLine() {
        val lines = StatusNotice.entries.map(::noticeText)
        assertEquals(lines.size, lines.toSet().size)
    }
}
