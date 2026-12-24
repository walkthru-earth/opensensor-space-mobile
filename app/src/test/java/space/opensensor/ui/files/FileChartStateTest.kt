package space.opensensor.ui.files

import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import space.opensensor.data.history.ArchiveQueryResult
import space.opensensor.data.history.CoreS3Files
import space.opensensor.data.history.DerivedDayFiles
import space.opensensor.data.history.FileSummary
import space.opensensor.data.history.FileTemplates
import space.opensensor.data.history.HistoryRepository
import space.opensensor.data.history.MetricAgg
import space.opensensor.data.history.MetricCatalog
import space.opensensor.data.history.Metrics
import space.opensensor.data.history.ServedTemplates
import space.opensensor.data.history.leanLayout
import space.opensensor.data.local.database.ArchivedFile
import space.opensensor.data.local.database.ArchivedFileDao
import space.opensensor.data.local.database.MetricBucketDao
import space.opensensor.data.sync.FileArchive
import space.opensensor.family.air.AirFamily
import space.opensensor.family.air.AirMetrics
import space.opensensor.family.air.WhoGuidelines
import space.opensensor.model.BoardTemplate
import space.opensensor.model.BundledCatalog
import space.opensensor.model.ObservedProperty
import space.opensensor.model.TemplateKey
import java.lang.reflect.Proxy
import java.nio.file.Files

class FileChartStateTest {
    init {
        AirFamily.install()
    }

    private fun file(thing: String, name: String) = ArchivedFile(
        thing = thing,
        name = name,
        bytes = 100,
        crc32 = 1,
        sha256 = "verified",
        syncedAtEpochMs = 0,
        sourceDevice = thing,
    )

    /** The union as a Waveshare board shows it, the one with a corrected PM2.5. */
    private val catalog get() = Metrics.pickerOrder(MetricCatalog.shared.union.value, BundledCatalog.templates.single { it.id == "waveshare-sim7670g-telemetry-v8" })

    private val corrected get() = catalog.single { it.id == AirMetrics.PM25_CORRECTED.id }
    private val raw get() = catalog.single { it.id == AirMetrics.PM25.id }

    private fun summary(name: String) = FileSummary(name, 1, 1, 0L, 0L, emptyMap())

    @Test
    fun `a file value is judged by its own board`() {
        val bundled = BundledCatalog.templates.first()
        val pollen = bundled.copy(
            key = TemplateKey("ce".repeat(32), "ce".repeat(32)),
            datastreams = bundled.datastreams.map { if (it.name == AirFamily.PM25) it.copy(property = ObservedProperty("urn:example:pollen"), scale = null) else it },
        )
        for (union in listOf(Metrics.catalogOf(listOf(bundled, pollen)), Metrics.catalogOf(listOf(pollen, bundled)))) {
            fun shown(board: BoardTemplate) = fileChartMetrics(emptyList(), detailed = true, union, board).single { it.id == AirFamily.PM25 }
            assertNull(shown(pollen).healthScale)
            assertEquals(WhoGuidelines.PM25_ID, shown(bundled).healthScale?.id)
        }
    }

    @Test
    fun `old thing results cannot appear while the new thing is loading`() {
        val first = FileSummaryRequest("thing-a", listOf(file("thing-a", "one.parquet")))
        val second = FileSummaryRequest("thing-b", listOf(file("thing-b", "two.parquet")))
        val oldResult = ArchiveQueryResult<FileSummaryRequest?, List<FileSummary>>(first, listOf(summary("one.parquet")))

        val loading = fileChartState(raw, true, null, second, oldResult, catalog)
        assertTrue(loading.loading)
        assertTrue(loading.page.isEmpty())
        assertEquals(0, loading.total)

        val loaded = fileChartState(raw, true, null, second, ArchiveQueryResult(second, listOf(summary("two.parquet"))), catalog)
        assertFalse(loaded.loading)
        assertEquals("two.parquet", loaded.page.single().name)
    }

    @Test
    fun `archive refresh hides the previous file list until its result arrives`() {
        val old = FileSummaryRequest("thing-a", listOf(file("thing-a", "one.parquet")))
        val current = FileSummaryRequest("thing-a", old.files + file("thing-a", "two.parquet"))
        val oldResult = ArchiveQueryResult<FileSummaryRequest?, List<FileSummary>>(old, listOf(summary("one.parquet")))

        val loading = fileChartState(AirMetrics.PM25, true, 80, current, oldResult, catalog)
        assertTrue(loading.loading)
        assertTrue(loading.page.isEmpty())

        val loaded = fileChartState(AirMetrics.PM25, true, 80, current, ArchiveQueryResult(current, listOf(summary("one.parquet"), summary("two.parquet"))), catalog)
        assertFalse(loaded.loading)
        assertEquals(0, loaded.offset)
        assertEquals(2, loaded.page.size)
    }

    private fun humid(name: String) = FileSummary(name, 2, 2, 0L, 10L, mapOf(AirMetrics.PM25.id to MetricAgg(2, 20f, 10f, 30f), AirMetrics.PM25_CORRECTED.id to MetricAgg(2, 12f, 6f, 18f)))

    private fun dry(name: String) = FileSummary(name, 2, 2, 0L, 10L, mapOf(AirMetrics.PM25.id to MetricAgg(2, 20f, 10f, 30f)))

    @Test
    fun `the chart opens on corrected PM2_5 and Simple never offers raw beside it`() {
        // #92. Corrected is the default at every level. Raw is a chip only in Detailed.
        val request = FileSummaryRequest("thing-a", listOf(file("thing-a", "one.parquet")))
        val result = ArchiveQueryResult<FileSummaryRequest?, List<FileSummary>>(request, listOf(humid("one.parquet"), dry("two.parquet")))
        val simple = fileChartState(null, false, null, request, result, catalog)
        assertEquals(corrected, simple.metric)
        assertFalse(raw in simple.metrics)
        val detailed = fileChartState(null, true, null, request, result, catalog)
        assertEquals(corrected, detailed.metric)
        assertEquals(listOf(corrected, raw), detailed.metrics.take(2))
        assertEquals(raw, fileChartState(raw, true, null, request, result, catalog).metric)
        // Raw picked in Detailed, then the level goes back to Simple. The chart returns to corrected.
        assertEquals(corrected, fileChartState(raw, false, null, request, result, catalog).metric)
    }

    @Test
    fun `files without humidity open on raw PM2_5 and offer no corrected chip`() {
        // A CoreS3, or a board whose RH column is all null. Raw is all there is, labelled raw, at every level.
        val request = FileSummaryRequest("thing-a", listOf(file("thing-a", "one.parquet")))
        val result = ArchiveQueryResult<FileSummaryRequest?, List<FileSummary>>(request, listOf(dry("one.parquet")))
        for (detailed in listOf(false, true)) {
            val state = fileChartState(null, detailed, null, request, result, catalog)
            assertEquals(raw, state.metric)
            assertFalse(corrected in state.metrics)
            assertEquals(raw, state.metrics.first())
        }
    }

    @Test
    fun `while the summaries load Simple opens on corrected PM2_5 never raw`() {
        // #136. No summary is read yet, so nothing says the files lack humidity. Simple keeps corrected.
        val request = FileSummaryRequest("thing-a", listOf(file("thing-a", "one.parquet")))
        val pending = ArchiveQueryResult<FileSummaryRequest?, List<FileSummary>>(request, null)
        val simple = fileChartState(null, false, null, request, pending, catalog)
        assertTrue(simple.loading)
        assertEquals(corrected, simple.metric)
        assertFalse(raw in simple.metrics)
    }

    @Test
    fun `Simple offers only the primary metric and Detailed every metric`() {
        val request = FileSummaryRequest("thing-a", listOf(file("thing-a", "one.parquet")))
        val result = ArchiveQueryResult<FileSummaryRequest?, List<FileSummary>>(request, listOf(humid("one.parquet")))
        val simple = fileChartState(null, false, null, request, result, catalog).metrics
        assertTrue(simple.isNotEmpty() && simple.all { it.primary })
        assertFalse(AirMetrics.PARTICLES_GT03 in simple)
        assertFalse(AirMetrics.PM10 in simple)
        val detailed = fileChartState(null, true, null, request, result, catalog).metrics
        assertEquals(catalog, detailed)
    }

    @Test
    fun `a template that comes after the chart is open fills it at once`() = runBlocking {
        val dir = Files.createTempDirectory("file-chart").toFile().apply { deleteOnExit() }
        val archive = FileArchive(dir)
        val row = file("thing-a", "thing=thing-a/year=2026/month=09/day=17/data_0930.parquet").copy(indexedAtEpochMs = 1)
        val fixture = checkNotNull(javaClass.classLoader?.getResourceAsStream("parquet/device/v3-board-2rg-105rows.parquet")).readBytes()
        archive.fileFor(row.thing, row.name).apply { parentFile!!.mkdirs() }.writeBytes(leanLayout(fixture))
        val coreS3 = checkNotNull(CoreS3Files.template(null, null))
        val pollen = coreS3.copy(
            key = TemplateKey("ab".repeat(32), "ab".repeat(32)),
            datastreams = coreS3.datastreams.map { if (it.name == AirFamily.PM25) it.copy(property = ObservedProperty("urn:example:pollen"), scale = null) else it },
        )
        val late = coreS3.copy(key = TemplateKey("cd".repeat(32), "cd".repeat(32)))
        val served = ServedTemplates().apply { add(pollen) }
        val union = served.catalog.union.value
        // The fixture is older than the footer digests, so every file is read as the late board's.
        val over = FileTemplates.over(served)
        val templates = object : FileTemplates {
            override val changes get() = over.changes
            override val metrics get() = over.metrics
            override fun template(dict: String?, desc: String?) = over.template(late.dict, late.key.desc)
        }
        val archived = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(ArchivedFileDao::class.java)) { _, m, _ -> error(m.name) } as ArchivedFileDao
        val buckets = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(MetricBucketDao::class.java)) { _, m, _ -> error(m.name) } as MetricBucketDao
        val history = HistoryRepository(archive, archived, buckets, DerivedDayFiles.NONE, { 0L }, templates)
        val requests = flowOf(FileSummaryRequest(row.thing, listOf(row)))
        val summaries = observeFileSummaries(requests, served.catalog, templates, history::fileSummaries)
        val chart = observeFileChart(flowOf(null), flowOf(true), flowOf(null), requests, summaries, served.catalog, templates).stateIn(this)
        try {
            val before = withTimeout(20_000) { chart.first { !it.loading } }
            assertTrue(before.page.single().metrics.isEmpty())
            served.add(late)
            assertEquals("the union stays equal, so only the templates tell", union, served.catalog.union.value)
            val after = withTimeoutOrNull(20_000) { chart.first { it.page.singleOrNull()?.metrics?.isNotEmpty() == true && it.metric.healthScale != null } }
            assertEquals(105, checkNotNull(after) { "the file keeps no metrics" }.page.single().agg(AirMetrics.PM25)?.n)
            assertEquals(WhoGuidelines.PM25_ID, after.metrics.single { it.id == AirFamily.PM25 }.healthScale?.id)
        } finally {
            coroutineContext.cancelChildren()
            dir.deleteRecursively()
        }
    }
}
