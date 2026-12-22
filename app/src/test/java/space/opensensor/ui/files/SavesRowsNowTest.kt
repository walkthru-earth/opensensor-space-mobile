package space.opensensor.ui.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import space.opensensor.data.ble.ConnectionState
import space.opensensor.data.protocol.DeviceStatus
import space.opensensor.data.protocol.StatusNotice

/** When the empty Files page may promise that the sensor saves files. */
class SavesRowsNowTest {
    private val ready = ConnectionState.Ready(247)

    private fun now(raw: String?, connection: ConnectionState = ready) = savesRowsNow(connection, raw?.let(DeviceStatus::parse), raw)

    @Test
    fun `only a sensor that says so saves its rows`() {
        assertTrue(now("""{"nt":0}"""))
        for (notice in StatusNotice.entries) assertEquals(notice.name, !notice.isFault, now("""{"nt":${1 shl notice.bit}}"""))
        assertFalse("older firmware does not say", now("{}"))
        assertFalse("no status yet", now(null))
    }

    @Test
    fun `a status kept over a disconnect promises nothing`() {
        assertFalse(now("""{"nt":0}""", ConnectionState.Disconnected))
    }

    @Test
    fun `an unreadable status after a good one promises nothing until the next good one`() {
        val good = DeviceStatus.parse("""{"nt":0}""")
        assertFalse(savesRowsNow(ready, good, "not json"))
        assertTrue(savesRowsNow(ready, good, """{"nt":0}"""))
        assertTrue("a status read by a request has no raw text", savesRowsNow(ready, good, null))
    }
}
