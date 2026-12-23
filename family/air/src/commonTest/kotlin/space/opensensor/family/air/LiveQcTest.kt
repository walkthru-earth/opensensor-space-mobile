package space.opensensor.family.air

import space.opensensor.data.protocol.LiveReading
import space.opensensor.data.protocol.LiveSample
import space.opensensor.model.BundledCatalog
import space.opensensor.model.Thing
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class LiveQcTest {
    /** A Waveshare LIVE sample [i], ten seconds apart, with steady counts unless given. */
    private fun sample(
        i: Int,
        pm25: Double = 12.0,
        pm10: Double = 14.0,
        rh: Double = 50.0,
        n03: String = "${900 + i}",
        pms: Int = 4,
    ) = LiveFixtures.waveshare(
        """{"seq":$i,"utc":${1_757_990_410_000_000L + i * 10_000_000L},"st":$pms,"pm1":8,"pm25":$pm25,"pm10":$pm10,"n03":$n03,"n05":250,"n1":30,"n25":2,"rh":$rh}""",
    )

    @Test
    fun flagsPm25AbovePm10AndHighHumidityAtOnce() {
        val qc = LiveQc()
        assertEquals(QcFlags.NONE, qc.add(sample(1), null))
        assertEquals(QcFlags.PM25_ABOVE_PM10, qc.add(sample(2, pm25 = 20.0, pm10 = 18.0), null))
        assertEquals(QcFlags.NONE, qc.add(sample(3, pm25 = 15.0, pm10 = 14.0), null), "within the rounding tolerance")
        assertEquals(QcFlags.HIGH_HUMIDITY, qc.add(sample(4, rh = 90.0), null))
        assertEquals(QcFlags.NONE, qc.add(sample(5, rh = 85.0), null))
    }

    @Test
    fun flagsAFlatlineOnceThirtySamplesKeepTheSameCounts() {
        val qc = LiveQc()
        val flags = (1..QcRules.FLATLINE_ROWS + 20).map { qc.add(sample(it, n03 = "900"), null) }
        assertEquals(QcFlags.NONE, flags[QcRules.FLATLINE_ROWS - 2])
        assertEquals(QcFlags.FLATLINE, flags[QcRules.FLATLINE_ROWS - 1])
        assertEquals(QcFlags.FLATLINE, flags.last(), "the window keeps the run as it slides")
        assertEquals(QcFlags.NONE, qc.add(sample(QcRules.FLATLINE_ROWS + 21), null), "moving counts end the run")
    }

    /** Each sample read twice. Counted twice its repeated time would end every flatline run. */
    @Test
    fun aSampleReadAgainIsNotCountedTwice() {
        val qc = LiveQc()
        val flags = (1..QcRules.FLATLINE_ROWS).map { i ->
            val same = sample(i, n03 = "900")
            qc.add(same, null)
            qc.add(same, null)
        }
        assertEquals(QcFlags.NONE, flags[QcRules.FLATLINE_ROWS - 2])
        assertEquals(QcFlags.FLATLINE, flags.last())
    }

    @Test
    fun onlyValidSamplesJoinTheWindow() {
        val qc = LiveQc()
        assertEquals(QcFlags.NONE, qc.add(null, 0))
        // Warming samples never join, and leave the run of valid ones as it was.
        var i = 0
        repeat(QcRules.FLATLINE_ROWS - 1) {
            qc.add(sample(++i, n03 = "900"), null)
            assertEquals(QcFlags.NONE, qc.add(sample(++i, pms = 1, n03 = "900"), null))
        }
        assertEquals(QcFlags.NONE, qc.add(sample(++i, pms = 1, rh = 95.0), null))
    }

    @Test
    fun aMissingCountSkipsTheFlatline() {
        val qc = LiveQc()
        val flags = (1..QcRules.FLATLINE_ROWS + 5).map { qc.add(sample(it, n03 = "null"), null) }
        assertEquals(List(flags.size) { QcFlags.NONE }, flags)
    }

    /** A spike needs the sample after it, so the newest sample is never one. */
    @Test
    fun theNewestSampleIsNeverASpike() {
        val qc = LiveQc()
        (1..5).forEach { qc.add(sample(it), null) }
        assertEquals(QcFlags.NONE, qc.add(sample(6, pm25 = 90.0, pm10 = 95.0), null))
    }

    @Test
    fun aSampleWithoutUtcTakesTheReceivedTime() {
        val qc = LiveQc()
        val flags = (1..QcRules.FLATLINE_ROWS).map { i ->
            qc.add(LiveFixtures.waveshare("""{"st":4,"pm25":10,"pm10":12,"n03":900,"n05":250,"n1":30,"n25":2}"""), i * 10_000L)
        }
        assertEquals(QcFlags.FLATLINE, flags.last())
    }

    /** A board with the gated PMS5003T and a second Plantower sensor whose template names no status, its LIVE keys prefixed with b. */
    private val twoPlantowers: Thing = run {
        val template = assertNotNull(BundledCatalog.template(LiveFixtures.waveshareDict))
        val own = AirColumns.all(template).first().let { air -> (listOf(air.pm25) + air.bins).map { it.name } }
        val backup = template.datastreams.filter { it.name in own }.map {
            it.copy(name = "b_${it.name}", liveKey = "b${it.liveKey}", sensor = it.sensor?.copy(procedure = "pmsa003"), validWhen = null)
        }
        Thing.join("t", template.copy(datastreams = template.datastreams + backup))
    }

    /** Sample [i] with the same steady counts, of the backup while [backup], else of the primary. */
    private fun handoff(i: Int, backup: Boolean): LiveReading {
        val counts = if (backup) """"st":0,"bpm25":12,"bn03":900,"bn05":250,"bn1":30,"bn25":2""" else """"st":4,"pm25":12,"n03":900,"n05":250,"n1":30,"n25":2"""
        return LiveReading(LiveSample.parse("""{"seq":$i,"utc":${1_757_990_410_000_000L + i * 10_000_000L},$counts}"""), twoPlantowers)
    }

    @Test
    fun aHandoffBetweenTwoSensorsNeverAddsUpToAFlatline() {
        val half = QcRules.FLATLINE_ROWS - 5
        for (backupFirst in listOf(true, false)) {
            val qc = LiveQc()
            assertEquals(backupFirst, handoff(1, backupFirst).airStandsIn)
            val flags = (1..2 * half).map { qc.add(handoff(it, backup = (it <= half) == backupFirst), null) }
            assertEquals(List(flags.size) { QcFlags.NONE }, flags, "backup first $backupFirst")
        }
    }

    @Test
    fun aSensorOnItsOwnStillFlatlinesAfterAHandoff() {
        val qc = LiveQc()
        qc.add(handoff(1, backup = true), null)
        val flags = (2..QcRules.FLATLINE_ROWS + 1).map { qc.add(handoff(it, backup = false), null) }
        assertEquals(QcFlags.NONE, flags[QcRules.FLATLINE_ROWS - 2])
        assertEquals(QcFlags.FLATLINE, flags.last())
    }
}
