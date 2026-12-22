package space.opensensor.data.protocol

import space.opensensor.data.protocol.StatusNotice.BATTERY_LOW
import space.opensensor.data.protocol.StatusNotice.FLASH_FALLBACK
import space.opensensor.data.protocol.StatusNotice.HOLD_FULL
import space.opensensor.data.protocol.StatusNotice.SETUP_NEEDED
import space.opensensor.data.protocol.StatusNotice.STORAGE_STOPPED
import space.opensensor.data.protocol.StatusNotice.TIME_NEEDED
import space.opensensor.data.protocol.StatusNotice.UPLOAD_STOPPED
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** STATUS `nt` per firmware `docs/shared/ble-sync-protocol.md`, priority bit 5, 0, 1, 3, 2, 4, 6. */
class StatusNoticeTest {
    private fun bits(vararg notices: StatusNotice): Int = notices.fold(0) { acc, n -> acc or (1 shl n.bit) }

    @Test
    fun bitsMatchTheFirmwareContract() {
        assertEquals(
            listOf(0, 1, 2, 3, 4, 5, 6),
            listOf(SETUP_NEEDED, STORAGE_STOPPED, TIME_NEEDED, HOLD_FULL, FLASH_FALLBACK, BATTERY_LOW, UPLOAD_STOPPED).map { it.bit },
        )
        assertEquals(listOf(5, 0, 1, 3, 2, 4, 6), StatusNotices.PRIORITY.map { it.bit })
    }

    @Test
    fun absentOnOlderFirmwareRaisesNothing() {
        val status = DeviceStatus.parse("""{"up_s":10,"fail":0}""")
        assertNull(status.noticeBits)
        assertNull(status.topNotice)
        assertTrue(status.notices.isEmpty())
    }

    @Test
    fun zeroRaisesNothing() {
        val status = DeviceStatus.parse("""{"nt":0}""")
        assertEquals(0, status.noticeBits)
        assertNull(status.topNotice)
        assertTrue(status.notices.isEmpty())
    }

    @Test
    fun eachBitAloneIsTheTopNotice() {
        StatusNotice.entries.forEach { notice ->
            val status = DeviceStatus.parse("""{"nt":${1 shl notice.bit}}""")
            assertEquals(notice, status.topNotice)
            assertEquals(listOf(notice), status.notices)
        }
    }

    @Test
    fun batteryLowBeatsSetupNeeded() {
        assertEquals(BATTERY_LOW, StatusNotices.top(bits(SETUP_NEEDED, BATTERY_LOW)))
    }

    @Test
    fun batteryLowOutranksEveryOtherBit() {
        assertEquals(BATTERY_LOW, StatusNotices.top(0x7F))
        assertEquals(
            listOf(BATTERY_LOW, SETUP_NEEDED, STORAGE_STOPPED, HOLD_FULL, TIME_NEEDED, FLASH_FALLBACK, UPLOAD_STOPPED),
            StatusNotices.raised(0x7F),
        )
    }

    @Test
    fun storageStoppedBeatsHoldFull() {
        assertEquals(STORAGE_STOPPED, StatusNotices.top(bits(HOLD_FULL, TIME_NEEDED, STORAGE_STOPPED)))
    }

    @Test
    fun holdFullBeatsTimeNeeded() {
        assertEquals(HOLD_FULL, StatusNotices.top(bits(TIME_NEEDED, HOLD_FULL)))
    }

    @Test
    fun flashFallbackIsBelowEveryFault() {
        assertEquals(TIME_NEEDED, StatusNotices.top(bits(FLASH_FALLBACK, TIME_NEEDED)))
        assertEquals(SETUP_NEEDED, StatusNotices.top(bits(FLASH_FALLBACK, SETUP_NEEDED)))
        assertEquals(FLASH_FALLBACK, StatusNotices.raised(bits(FLASH_FALLBACK, HOLD_FULL, TIME_NEEDED)).last())
    }

    @Test
    fun uploadStoppedIsLowest() {
        assertEquals(FLASH_FALLBACK, StatusNotices.top(bits(UPLOAD_STOPPED, FLASH_FALLBACK)))
        assertEquals(TIME_NEEDED, StatusNotices.top(bits(UPLOAD_STOPPED, TIME_NEEDED)))
        assertEquals(UPLOAD_STOPPED, StatusNotices.raised(bits(UPLOAD_STOPPED, FLASH_FALLBACK, SETUP_NEEDED)).last())
        assertEquals(UPLOAD_STOPPED, DeviceStatus.parse("""{"nt":64}""").topNotice)
    }

    @Test
    fun unknownHighBitsAreIgnored() {
        assertNull(StatusNotices.top(0xFF80))
        assertTrue(StatusNotices.raised(0xFF80).isEmpty())
        assertEquals(FLASH_FALLBACK, DeviceStatus.parse("""{"nt":${0x8080 or bits(FLASH_FALLBACK)}}""").topNotice)
    }

    @Test
    fun onlyFlashFallbackAndUploadStoppedAreNotFaults() {
        assertFalse(FLASH_FALLBACK.isFault)
        assertFalse(UPLOAD_STOPPED.isFault)
        assertTrue(StatusNotice.entries.filter { it != FLASH_FALLBACK && it != UPLOAD_STOPPED }.all { it.isFault })
    }

    @Test
    fun rowsAreSavedOnlyWhenTheSensorSaysSo() {
        assertTrue(DeviceStatus.parse("""{"nt":0}""").savesRows)
        assertFalse(DeviceStatus.parse("{}").savesRows, "older firmware does not say")
        for (notice in StatusNotice.entries) assertEquals(!notice.isFault, DeviceStatus.parse("""{"nt":${bits(notice)}}""").savesRows, notice.name)
        assertFalse(DeviceStatus.parse("""{"nt":${bits(FLASH_FALLBACK, BATTERY_LOW)}}""").savesRows)
        assertTrue(DeviceStatus.parse("""{"nt":${bits(FLASH_FALLBACK, UPLOAD_STOPPED)}}""").savesRows)
        for (bit in listOf(7, 15)) {
            assertFalse(DeviceStatus.parse("""{"nt":${1 shl bit}}""").savesRows, "bit $bit may be a new reason not to record")
            assertFalse(DeviceStatus.parse("""{"nt":${(1 shl bit) or bits(FLASH_FALLBACK)}}""").savesRows, "bit $bit beside a known one")
        }
    }
}
