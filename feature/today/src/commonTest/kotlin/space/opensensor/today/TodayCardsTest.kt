package space.opensensor.today

import space.opensensor.collection.SyncEndReason
import space.opensensor.data.SyncProgress
import space.opensensor.data.protocol.DeviceInfo
import space.opensensor.data.protocol.LiveSample
import space.opensensor.data.sync.FileOutcome
import space.opensensor.family.air.pmState
import space.opensensor.settings.DetailLevel
import space.opensensor.strings.UiText
import space.opensensor.strings.cardText
import space.opensensor.strings.text
import space.opensensor.today.TodayCard.BOARD
import space.opensensor.today.TodayCard.CLOCK
import space.opensensor.today.TodayCard.DEVICE_INFO
import space.opensensor.today.TodayCard.ENVIRONMENT
import space.opensensor.today.TodayCard.NOW
import space.opensensor.today.TodayCard.PARTICLES
import space.opensensor.today.TodayCard.READINGS
import space.opensensor.today.TodayCard.SENSORS
import space.opensensor.today.TodayCard.SMART_SYNC
import space.opensensor.today.TodayCard.STORAGE
import space.opensensor.today.TodayCard.TODAY_SO_FAR
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TodayCardsTest {
    init {
        installAir()
    }

    private val waveshare = DeviceInfo(proto = 3, schema = "waveshare-sim7670g-telemetry-v5", dict = "af5cb12e6541840adcf96908b8c48766f564d10306617aa93329a6cb86492b1c")
    private val cores3 = DeviceInfo(proto = 1, schema = "cores3-telemetry-v5", dict = "66a8ddb5c75809db24018273705fbe1a53899818fcebce878d7846e235c80fa6")
    private val particleSample = LiveSample.parse("""{"st":4,"pm25":14.9}""")
    private val absentSensor = LiveSample.parse("""{"st":0,"pm25":null}""")

    private fun state(info: DeviceInfo?, live: LiveSample?, level: DetailLevel) = TodayUiState(
        snapshot = TodaySnapshot(
            info = info,
            live = live,
        ),
        level = level,
    )

    @Test
    fun simpleShowsTheHeroTodayAndSync() {
        assertEquals(
            listOf(NOW, TODAY_SO_FAR, ENVIRONMENT, SMART_SYNC),
            state(waveshare, particleSample, DetailLevel.SIMPLE).cards,
        )
    }

    @Test
    fun detailedAddsMeasurementsBoardStorageAndDevice() {
        assertEquals(
            listOf(NOW, TODAY_SO_FAR, ENVIRONMENT, SMART_SYNC, READINGS, PARTICLES, SENSORS, BOARD, STORAGE, DEVICE_INFO),
            state(waveshare, particleSample, DetailLevel.DETAILED).cards,
        )
    }

    @Test
    fun onlyDeveloperAddsTheClock() {
        assertEquals(
            listOf(NOW, TODAY_SO_FAR, ENVIRONMENT, SMART_SYNC, CLOCK, READINGS, PARTICLES, SENSORS, BOARD, STORAGE, DEVICE_INFO),
            state(waveshare, particleSample, DetailLevel.DEVELOPER).cards,
        )
    }

    @Test
    fun aBoardTemperatureDeviceGetsTheEnvironmentHeroAndNoParticleCards() {
        // A CoreS3 sample without a PM sensor reports board temperature only, so neither the mood nor the ambient card applies.
        val boardOnly = LiveSample.parse("""{"st":0,"imu_t":31.0}""")
        assertEquals(listOf(NOW, TODAY_SO_FAR, SMART_SYNC), state(cores3, boardOnly, DetailLevel.SIMPLE).cards)
        assertEquals(
            listOf(NOW, TODAY_SO_FAR, SMART_SYNC, BOARD, STORAGE, DEVICE_INFO),
            state(cores3, boardOnly, DetailLevel.DETAILED).cards,
        )
        // With its PM sensor the CoreS3 gets the mood but never the ambient card.
        assertEquals(listOf(NOW, TODAY_SO_FAR, SMART_SYNC), state(cores3, particleSample, DetailLevel.SIMPLE).cards)
    }

    @Test
    fun anAbsentParticleSensorNeverShowsAMood() {
        val cards = state(waveshare, absentSensor, DetailLevel.DETAILED).cards
        assertEquals(NOW, cards.first())
        assertFalse(PARTICLES in cards)
        assertFalse(READINGS in cards)
    }

    @Test
    fun noLiveSampleYetKeepsTheTopOfTheList() {
        val cards = state(waveshare, null, DetailLevel.SIMPLE).cards
        assertEquals(listOf(NOW, TODAY_SO_FAR, SMART_SYNC), cards)
    }

    @Test
    fun theDeviceCardNeedsInfo() {
        assertFalse(DEVICE_INFO in state(null, null, DetailLevel.DEVELOPER).cards)
    }

    @Test
    fun cardKeysAreUniqueWithinOneList() {
        for (level in DetailLevel.entries) {
            for (live in listOf(particleSample, absentSensor, null)) {
                val keys = state(waveshare, live, level).cards.map { it.key }
                assertEquals(keys.size, keys.toSet().size, "duplicate key at $level with $live")
            }
        }
    }

    @Test
    fun syncMoodFollowsWhatThePlatformReports() {
        assertEquals(SyncMood.EMPTY, syncMood(SyncProgress(), TodayArchive()))
        assertEquals(SyncMood.READY, syncMood(SyncProgress(), TodayArchive(files = 3)))
        assertEquals(SyncMood.RUNNING, syncMood(SyncProgress(running = true, filesTotal = 53), TodayArchive(files = 3)))
        assertEquals(SyncMood.CAUGHT_UP, syncMood(SyncProgress(finishedAtEpochMs = 1), TodayArchive(), allHere = true))
        assertEquals(
            SyncMood.SOME_FAILED,
            syncMood(SyncProgress(finishedAtEpochMs = 1, outcomes = listOf(FileOutcome.Failed("x.parquet", "crc"))), TodayArchive()),
        )
    }

    @Test
    fun theFileListShowsUntilASyncRuns() {
        val ended = SyncProgress(finishedAtEpochMs = 1, endReason = SyncEndReason.LINK_LOST)
        assertEquals(SyncMood.LISTING, syncMood(SyncProgress(), TodayArchive(files = 3), listing = true))
        assertEquals(SyncMood.LISTING, syncMood(ended, TodayArchive(), listing = true))
        assertEquals(SyncMood.RUNNING, syncMood(SyncProgress(running = true, filesTotal = 53), TodayArchive(), listing = true))
    }

    @Test
    fun aRunningSyncReadsTheFileListUntilItsTotalIsKnown() {
        val started = SyncProgress(running = true)
        assertEquals(SyncMood.LISTING, syncMood(started, TodayArchive(files = 3)))
        assertEquals(SyncMood.RUNNING, syncMood(started.copy(filesTotal = 53), TodayArchive(files = 3)))
        // A list with no files ends as caught up.
        val none = started.copy(running = false, finishedAtEpochMs = 1, endReason = SyncEndReason.COMPLETED)
        assertEquals(SyncMood.CAUGHT_UP, syncMood(none, TodayArchive(), allHere = true))
    }

    @Test
    fun anEarlyEndIsNeverCaughtUp() {
        val done = SyncProgress(finishedAtEpochMs = 1, endReason = SyncEndReason.COMPLETED)
        assertEquals(SyncMood.CAUGHT_UP, syncMood(done, TodayArchive(), allHere = true))
        assertEquals(SyncMood.STOPPED, syncMood(done.copy(endReason = SyncEndReason.STOPPED), TodayArchive(), allHere = true))
        assertEquals(SyncMood.STOPPED, syncMood(done.copy(endReason = SyncEndReason.INTERRUPTED), TodayArchive()))
        SyncEndReason.entries.filter { it !in setOf(SyncEndReason.COMPLETED, SyncEndReason.STOPPED, SyncEndReason.INTERRUPTED) }.forEach { reason ->
            assertEquals(SyncMood.FAILED, syncMood(done.copy(endReason = reason), TodayArchive(files = 3)), reason.name)
            // A failure without a finish instant is still a failure.
            assertEquals(SyncMood.FAILED, syncMood(SyncProgress(endReason = reason), TodayArchive()), reason.name)
        }
        assertEquals(SyncMood.RUNNING, syncMood(done.copy(running = true, filesTotal = 5, endReason = SyncEndReason.LINK_LOST), TodayArchive()))
    }

    @Test
    fun everyEarlyEndHasALineAtEachLevelAndOnlyDeveloperNamesTheToken() {
        val tokenEnds = setOf(SyncEndReason.TOKEN_ROTATED, SyncEndReason.TOKEN_REJECTED)
        DetailLevel.entries.forEach { level ->
            SyncEndReason.entries.filter { it != SyncEndReason.COMPLETED }.forEach { reason ->
                val line = syncEndLine(SyncProgress(endReason = reason), level)
                assertFalse(line.isEmpty, "$reason $level")
                assertEquals(reason.cardText(developer = level == DetailLevel.DEVELOPER), line, "$reason $level")
                // The card says what the message says. Pairing has a shorter line, and Developer names the token.
                val ownLine = reason == SyncEndReason.PAIRING_REPAIR || (level == DetailLevel.DEVELOPER && reason in tokenEnds)
                assertEquals(!ownLine, line == reason.text(), "$reason $level")
            }
            assertEquals(UiText.None, syncEndLine(SyncProgress(endReason = SyncEndReason.COMPLETED), level))
            assertEquals(UiText.None, syncEndLine(SyncProgress(running = true, endReason = SyncEndReason.LINK_LOST), level))
        }
    }

    @Test
    fun unknownDictionaryShowsNoLiveReadings() {
        val unknown = waveshare.copy(dict = "0".repeat(64))
        val state = state(unknown, LiveSample.parse("""{"st":4,"pm25":14.9,"t":22.5,"imu_t":40.0,"rh":50.0}"""), DetailLevel.SIMPLE)
        assertNull(state.capabilities.thing)
        assertNull(state.reading)
        assertEquals(LiveSupport.UNSUPPORTED, state.liveSupport)
        assertEquals(listOf(NOW, TODAY_SO_FAR, SMART_SYNC), state.cards)
    }

    @Test
    fun pendingInfoIsAQuietWaitNeverUnsupported() {
        // #152. Before INFO arrives nothing says the board is unsupported.
        assertEquals(LiveSupport.PENDING, state(null, null, DetailLevel.SIMPLE).liveSupport)
        assertEquals(LiveSupport.PENDING, state(null, particleSample, DetailLevel.SIMPLE).liveSupport)
        assertEquals(LiveSupport.READY, state(waveshare, null, DetailLevel.SIMPLE).liveSupport)
        assertEquals(LiveSupport.UNSUPPORTED, state(DeviceInfo(proto = 3), null, DetailLevel.SIMPLE).liveSupport)
    }

    @Test
    fun anOverflowSampleClearsEveryLiveValueAndKeepsTheCards() {
        val overflow = LiveSample.parse("""{"seq":null,"utc":null,"st":null,"pm25":null,"t":null,"rh":null}""")
        val before = state(waveshare, particleSample, DetailLevel.DETAILED)
        val after = state(waveshare, overflow, DetailLevel.DETAILED)
        assertEquals(14.9, before.reading?.value("pm25_ug_m3"))
        assertNull(after.reading?.value("pm25_ug_m3"))
        assertNull(after.reading?.value("ambient_temperature_c"))
        assertNull(after.reading?.pmState)
        assertEquals(before.cards, after.cards, "a null reading never hides a card")
    }
}
