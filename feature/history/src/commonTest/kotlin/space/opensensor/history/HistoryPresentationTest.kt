package space.opensensor.history

import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import space.opensensor.archive.ArchiveIndex
import space.opensensor.archive.ArchiveRecord
import space.opensensor.data.history.FileTemplates
import space.opensensor.data.history.MetricCatalog
import space.opensensor.data.history.MetricSpec
import space.opensensor.data.history.Metrics
import space.opensensor.data.history.startOfDay
import space.opensensor.family.air.AirFamily
import space.opensensor.family.air.AirMetrics
import space.opensensor.model.BoardTemplate
import space.opensensor.model.BundledCatalog
import space.opensensor.model.ObservedProperty
import space.opensensor.model.TemplateKey
import space.opensensor.settings.DetailLevel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HistoryPresentationTest {
    init {
        AirFamily.install()
    }

    private fun file(thing: String, producer: String, dated: Boolean, indexed: Boolean = true, lastUtcNs: Long = 1_800_000_000_000_000_000): ArchiveRecord = ArchiveRecord(
        thing = thing,
        name = if (dated) "thing=$producer/year=2026/month=09/day=29/sample.parquet" else "thing=$producer/unsynced/boot=one/sample.parquet",
        bytes = 10,
        crc32 = 1,
        sha256 = "hash",
        syncedAtEpochMs = 1,
        sourceDevice = "device",
        indexedAtEpochMs = if (indexed) 1 else null,
        indexError = if (producer != thing) "File belongs to thing $producer" else null,
        utcRows = if (dated && producer == thing) 1 else 0,
        lastUtcNs = if (dated && producer == thing) lastUtcNs else null,
    )

    @Test
    fun aValueIsJudgedByItsOwnBoardAndNotByTheFirstOneWithItsColumn() {
        val bundled = BundledCatalog.templates.first()
        val pollen = bundled.copy(
            key = TemplateKey("ce".repeat(32), "ce".repeat(32)),
            datastreams = bundled.datastreams.map { if (it.name == AirFamily.PM25) it.copy(property = ObservedProperty("urn:example:pollen"), scale = null) else it },
        )
        for (union in listOf(Metrics.catalogOf(listOf(bundled, pollen)), Metrics.catalogOf(listOf(pollen, bundled)))) {
            fun shown(board: BoardTemplate) = thingMetrics(union, listOf(file("a", "a", dated = true)), FileTemplates { _, _ -> board }).available.single { it.id == AirFamily.PM25 }
            assertEquals(null, shown(pollen).stepName(80.0, "en"))
            assertEquals(null, shown(pollen).moodScale)
            assertEquals("Above every WHO target", shown(bundled).stepName(80.0, "en"))
        }
    }

    @Test
    fun earlierTimedThingOpensByDefaultButAnExplicitCurrentSelectionStays() {
        val earlier = file("earlier", "earlier", dated = true)
        val current = file("current", "current", dated = false)
        assertEquals("earlier", preferredHistoryThing("current", listOf("earlier", "current"), ArchiveIndex.latestTimedEnds(listOf(earlier, current)), null))
        assertEquals("current", preferredHistoryThing("current", listOf("earlier", "current"), ArchiveIndex.latestTimedEnds(listOf(earlier, current)), "current"))
    }

    @Test
    fun aThingWhoseTimedFilesHaveNoEndRanksBelowAnyRealEnd() {
        val latest = mapOf<String, Long?>("noEnd" to null, "lowEnd" to Long.MIN_VALUE)
        assertEquals("lowEnd", preferredHistoryThing("current", listOf("noEnd", "lowEnd", "current"), latest, null))
        assertEquals("lowEnd", preferredHistoryThing("current", listOf("lowEnd", "noEnd", "current"), latest, null))
        assertEquals("noEnd", preferredHistoryThing("current", listOf("noEnd", "current"), latest, null))
    }

    @Test
    fun retainedProducerCopiesAreSeparateFromUntimedAndPendingFiles() {
        val own = file("current", "current", dated = false)
        val retained = file("current", "earlier", dated = true)
        val pending = file("current", "current", dated = false, indexed = false).copy(name = "thing=current/unsynced/boot=one/pending.parquet")
        val counts = countHistoryFiles(listOf(own, retained, pending))
        assertEquals(2, counts.total)
        assertEquals(1, counts.otherThing)
        assertEquals(1, counts.untimed)
        assertEquals(1, counts.pending)
        assertEquals(0, counts.failed)
    }

    @Test
    fun filesOfAnotherFormatAreCountedApartFromFailedOnes() {
        val other = file("current", "current", dated = true).copy(indexError = ArchiveRecord.OTHER_FORMAT)
        val failed = file("current", "current", dated = true).copy(indexError = "unreadable")
        val counts = countHistoryFiles(listOf(file("current", "current", dated = true), other, failed))
        assertEquals(1, counts.otherFormat)
        assertEquals(1, counts.failed)
        assertEquals(1, counts.withTime)
        assertEquals(3, counts.total)
    }

    @Test
    fun latestDayFollowsThePhoneCalendarForAnEarlierThing() {
        val zone = TimeZone.of("Africa/Cairo")
        // 2026-09-29T13:00Z is the afternoon of 29 September in Cairo, so the day ends at local midnight of the 30th.
        val earlier = file("earlier", "earlier", dated = true, lastUtcNs = 1_790_686_800L * 1_000_000_000L)
        assertEquals(startOfDay(LocalDate(2026, 9, 30), zone), latestHistoryDayEnd(listOf(earlier), zone))
    }

    @Test
    fun archiveThingsListTheMostRecentLast() {
        val old = file("old", "old", dated = true, lastUtcNs = 1_000)
        val recent = file("recent", "recent", dated = true, lastUtcNs = 2_000)
        val untimed = file("untimed", "untimed", dated = false)
        assertEquals(listOf("untimed", "old", "recent"), archiveThings(listOf(recent, untimed, old)))
    }

    @Test
    fun aThingWithNoTimedReadingRanksBelowEvenTheLowestRealEnd() {
        // A sentinel low end would tie with a real one and fall back to the name order.
        val lowest = file("a", "a", dated = true, lastUtcNs = Long.MIN_VALUE)
        val untimed = file("b", "b", dated = false)
        assertEquals(listOf("b", "a"), archiveThings(listOf(lowest, untimed)))
    }

    /** The metrics as a Waveshare board shows them, the only board with a corrected PM2.5. */
    private val waveshare = Metrics.pickerOrder(MetricCatalog.shared.union.value, BundledCatalog.templates.single { it.id == "waveshare-sim7670g-telemetry-v8" })
    private val corrected = waveshare.single { it.id == AirMetrics.PM25_CORRECTED.id }
    private val raw = waveshare.single { it.id == AirMetrics.PM25.id }

    @Test
    fun simpleOffersCorrectedPm25OnlyAndDetailedOffersCorrectedThenRaw() {
        val both = listOf(corrected, raw, AirMetrics.AMBIENT_TEMP)
        assertEquals(listOf(corrected), pickerMetrics(both, DetailLevel.SIMPLE))
        assertEquals(both, pickerMetrics(both, DetailLevel.DETAILED))
        // No humidity anywhere, so Simple keeps raw PM2.5, labelled raw.
        val rawOnly = listOf(raw, AirMetrics.AMBIENT_TEMP)
        assertEquals(listOf(raw), pickerMetrics(rawOnly, DetailLevel.SIMPLE))
    }

    @Test
    fun simpleOffersOnlyThePrimaryMetric() {
        val measured = listOf(corrected, raw, AirMetrics.PM10, AirMetrics.PARTICLES_GT03, AirMetrics.PM1, AirMetrics.PARTICLES_GT25)
        assertTrue(raw.primary && corrected.primary && !AirMetrics.PM10.primary && !AirMetrics.PM1.primary)
        assertEquals(listOf(corrected), pickerMetrics(measured, DetailLevel.SIMPLE))
        assertEquals(measured, pickerMetrics(measured, DetailLevel.DETAILED))
        assertEquals(measured, pickerMetrics(measured, DetailLevel.DEVELOPER))
        // A board with no primary metric still offers its metrics in Simple.
        val noPrimary = listOf(AirMetrics.PARTICLES_GT03, AirMetrics.PARTICLES_GT25)
        assertEquals(noPrimary, pickerMetrics(noPrimary, DetailLevel.SIMPLE))
    }

    @Test
    fun anAuxiliaryMetricChartsInDetailedOnly() {
        val battery = MetricSpec(id = "battery_mv", column = "battery_mv", label = "battery", unit = "mV", auxiliary = true)
        val withPrimary = listOf(corrected, AirMetrics.PM10, battery)
        assertEquals(listOf(corrected), pickerMetrics(withPrimary, DetailLevel.SIMPLE))
        assertEquals(withPrimary, pickerMetrics(withPrimary, DetailLevel.DETAILED))
        val noPrimary = listOf(AirMetrics.PARTICLES_GT03, battery)
        assertEquals(listOf(AirMetrics.PARTICLES_GT03), pickerMetrics(noPrimary, DetailLevel.SIMPLE))
        assertEquals(listOf(battery), pickerMetrics(listOf(battery), DetailLevel.SIMPLE))
    }
}
