package space.opensensor.family.air

import space.opensensor.model.BoardTemplate
import space.opensensor.model.BundledCatalog
import space.opensensor.model.RowValues
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The rules of the SEN63C and SPS30, picked by the sensor model and the same on every board. */
class SensirionQcTest {
    private val nan = Double.NaN

    private fun checks(template: BoardTemplate) = AirFamily.rowChecks(template).associateBy { it.key }
    private val boards = BundledCatalog.templates.filter { b -> b.datastreams.any { it.sensor?.procedure == "sen63c" } }
    private val waveshare = assertNotNull(BundledCatalog.template(LiveFixtures.waveshareDict))

    @Test
    fun theTwoRulesTakeARowOutAndHumidityIsOnlyANote() {
        assertEquals(QcFlags.NONE, SensirionQc.flags(12.0, 13.0, 80.0, fanWarning = false), "80 is still in the recommended range")
        assertEquals(QcFlags.NONE, SensirionQc.flags(13.0, 12.0, 50.0, fanWarning = false), "within the tolerance")
        assertEquals(QcFlags.PM25_ABOVE_PM10, SensirionQc.flags(13.1, 12.0, 50.0, fanWarning = false))
        assertEquals(QcFlags.FAN_SPEED, SensirionQc.flags(12.0, 13.0, 50.0, fanWarning = true))
        val humid = SensirionQc.flags(12.0, 13.0, 95.0, fanWarning = false)
        assertEquals(QcFlags.HUMIDITY_ABOVE_RECOMMENDED, humid)
        assertEquals(QcFlags.NONE, QcFlags.suspect(humid))
        assertEquals(QcFlags.FAN_SPEED, QcFlags.suspect(SensirionQc.flags(12.0, 13.0, 95.0, fanWarning = true)))
        assertEquals(QcFlags.NONE, SensirionQc.flags(nan, nan, 95.0, fanWarning = true), "a row without a mass has nothing to flag")
    }

    @Test
    fun theOldBitsKeepTheirMeaning() {
        assertEquals(listOf(1, 2, 4, 8), listOf(QcFlags.PM25_ABOVE_PM10, QcFlags.FLATLINE, QcFlags.SPIKE, QcFlags.HIGH_HUMIDITY))
        assertEquals(listOf(16, 32), listOf(QcFlags.FAN_SPEED, QcFlags.HUMIDITY_ABOVE_RECOMMENDED))
        assertEquals(0, QcFlags.NOTES and 15, "no flag of the Plantower rules is a note")
    }

    @Test
    fun oneModelHasTheSameRulesOnEveryBoard() {
        assertEquals(3, boards.size)
        val steps = LongArray(40) { it * 10_000L }
        val results = boards.map { board ->
            val sen = checks(board).getValue("sen63c") as SensirionQc
            assertNotNull(sen.status, board.id)
            assertNotNull(sen.rh, board.id)
            assertEquals(1L shl 21, sen.fanWarning, board.id)
            val byName = mapOf(
                sen.pm25 to DoubleArray(40) {
                    if (it == 3) {
                        20.0
                    } else if (it == 20) {
                        150.0
                    } else {
                        12.0
                    }
                },
                sen.pm10 to DoubleArray(40) { if (it == 20) 150.0 else 13.0 },
                sen.rh to DoubleArray(40) { if (it == 7) 95.0 else 50.0 },
                // Bit 21 is the warning. Bit 12, a CO2 error, says nothing about the particles.
                sen.status to DoubleArray(40) {
                    if (it == 9) {
                        (1 shl 21).toDouble()
                    } else if (it == 11) {
                        4096.0
                    } else {
                        0.0
                    }
                },
            )
            sen.id to sen.flags(steps, sen.columns.map { RowValues.of(byName.getValue(it)) }).toList()
        }
        assertEquals(1, results.toSet().size)
        val (id, flags) = results.first()
        assertEquals("air-qc-sen63c-v1", id)
        // The jump of row 20 and the 29 equal rows before it raise nothing, there is no such rule.
        assertEquals(mapOf(3 to QcFlags.PM25_ABOVE_PM10, 7 to QcFlags.HUMIDITY_ABOVE_RECOMMENDED, 9 to QcFlags.FAN_SPEED), flags.withIndex().filter { it.value != 0 }.associate { it.index to it.value })
    }

    @Test
    fun eachSensorOfTheWaveshareHasItsOwnCheckOfItsOwnColumns() {
        val checks = checks(waveshare)
        assertEquals(setOf("", "sen63c", "sps30"), checks.keys)
        for ((key, check) in checks) {
            val procedure = key.ifEmpty { "pms5003t" }
            val read = check.columns.filter { it.isNotEmpty() }
            assertTrue((read + check.judged).all { waveshare.datastream(it)?.sensor?.procedure == procedure }, key)
        }
        assertEquals("air-qc-v2", checks.getValue("").id, "the Plantower rules keep their id, so no day of theirs rebuilds again")
        assertEquals(0, checks.getValue("").notes)
        val sps = checks.getValue("sps30") as SensirionQc
        assertEquals("sps30_flags", sps.status)
        assertNull(sps.rh, "the SPS30 has no humidity and takes none of another particle sensor")
    }

    /** SPS30 firmware before 2.2 has no status register, so the column is null in every row. */
    @Test
    fun withoutAStatusRegisterTheFanRuleDoesNotRun() {
        val sps = checks(waveshare).getValue("sps30")
        val mass = doubleArrayOf(12.0, 20.0)
        val ten = doubleArrayOf(13.0, 13.0)
        val none = doubleArrayOf(nan, nan)
        assertEquals(listOf(0, QcFlags.PM25_ABOVE_PM10), sps.flags(longArrayOf(0, 1), listOf(mass, ten, none, none).map(RowValues::of)).toList(), "the other rule still runs")
    }

    @Test
    fun aModelWithoutRulesHasNoCheck() {
        val other = waveshare.copy(datastreams = waveshare.datastreams.map { ds -> if (ds.sensor?.procedure == "sps30") ds.copy(sensor = ds.sensor?.copy(procedure = "other")) else ds })
        assertEquals(setOf("", "sen63c"), checks(other).keys)
    }
}
