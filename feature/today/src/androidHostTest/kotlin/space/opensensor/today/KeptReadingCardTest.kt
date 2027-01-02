package space.opensensor.today

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import space.opensensor.data.ble.ConnectionState
import space.opensensor.data.history.LatestReading
import space.opensensor.data.protocol.DeviceInfo
import space.opensensor.data.protocol.LiveSample
import space.opensensor.designsystem.OpenSensorTheme
import space.opensensor.family.air.AirMetrics
import space.opensensor.uitest.Phone
import space.opensensor.uitest.PhonePage
import space.opensensor.units.UnitFormatter
import space.opensensor.units.UnitSystem
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The words of the hero for a sensor that is away. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class KeptReadingCardTest {
    init {
        installAir()
    }

    /** Frame by frame, as a page that connects has a progress ring, which never rests. */
    private fun texts(state: TodayUiState): List<String> = PhonePage(Phone(width = 411, height = 2_000)) {
        OpenSensorTheme { TodayContent(state, units = UnitFormatter(UnitSystem.METRIC), onAction = {}, onRequestFlush = {}) }
    }.use { page -> page.nodes().flatMap { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text.replace('\u00A0', ' ') } } }

    private fun kept(hoursAgo: Int) = KeptReading(LatestReading(System.currentTimeMillis() / 1000 - hoursAgo * 3_600L - 60, 12f, AirMetrics.PM25))

    private val notConnected = "Not connected. Go near the sensor and tap Reconnect."
    private val waiting = "Waiting for a reading…"

    @Test
    fun theLastAirOfThisPhoneIsToldAsThePast() {
        val page = texts(TodayUiState(kept = kept(3)))
        assertEquals(1, page.count { it == "3 h ago" }, "$page")
        assertTrue("Fresh air" in page, "$page")
        assertTrue("12.0" in page && "Average of 15 minutes" in page && notConnected in page, "$page")
        assertTrue(page.none { it == waiting || it.equals("Right now", ignoreCase = true) || it == "Not connected" || "windows" in it }, "$page")
    }

    @Test
    fun aPhoneWithNothingSaysSo() {
        val page = texts(TodayUiState(kept = KeptReading(null)))
        assertTrue("No readings on this phone yet." in page && notConnected in page, "$page")
        assertFalse(waiting in page)
    }

    @Test
    fun nobodyIsToldToBeAwayWhileTheSensorConnects() {
        val page = texts(TodayUiState(TodaySnapshot(connection = ConnectionState.Connecting), kept = kept(3)))
        assertTrue("12.0" in page && notConnected !in page, "$page")
    }

    @Test
    fun aLinkThatFailedLeavesTheWordsToItsReason() {
        val failed = ConnectionState.Failed("bond")
        for (snapshot in listOf(TodaySnapshot(connection = failed), TodaySnapshot(connection = failed, needsPairingRepair = true), TodaySnapshot(needsPairingRepair = true))) {
            val page = texts(TodayUiState(snapshot, kept = kept(3)))
            assertTrue("12.0" in page && notConnected !in page, "$page")
        }
    }

    @Test
    fun aTimeAheadOfThePhoneHasNoAge() {
        val page = texts(TodayUiState(kept = kept(-400 * 24)))
        assertTrue("Age not known" in page && "12.0" in page, "$page")
        assertTrue(page.none { it == "just now" || it.endsWith(" ago") }, "$page")
        assertTrue("just now" in texts(TodayUiState(kept = KeptReading(LatestReading(System.currentTimeMillis() / 1000 + 600, 12f, AirMetrics.PM25)))), "the quarter that runs")
    }

    @Test
    fun onlyAFreshReadingSaysWhatToDo() {
        val info = DeviceInfo(proto = 3, schema = "waveshare-sim7670g-telemetry-v5", dict = "af5cb12e6541840adcf96908b8c48766f564d10306617aa93329a6cb86492b1c")
        fun at(ageMs: Long) = texts(
            TodayUiState(TodaySnapshot(info = info, live = LiveSample.parse("""{"st":4,"pm25":4}"""), liveAtEpochMs = System.currentTimeMillis() - ageMs)),
        )
        val advice = "Clean air. A good time to be outside."
        assertTrue(advice in at(0))
        assertTrue(advice !in at(3_600_000))
    }
}
