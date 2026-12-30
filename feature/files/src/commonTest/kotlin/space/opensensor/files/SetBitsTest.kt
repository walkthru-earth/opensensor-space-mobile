package space.opensensor.files

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import space.opensensor.archive.ArchiveKey
import space.opensensor.archive.ArchiveStore
import space.opensensor.archive.PartialMeta
import space.opensensor.archive.PartialWriter
import space.opensensor.data.history.FileTemplates
import space.opensensor.data.history.OpenSensorFooter
import space.opensensor.data.history.ServedTemplates
import space.opensensor.data.history.opensensorFooterJson
import space.opensensor.data.history.parquet.ByteArrayReader
import space.opensensor.data.history.parquet.ByteReader
import space.opensensor.data.history.parquet.ColumnValues
import space.opensensor.data.history.parquet.ParquetFile
import space.opensensor.data.history.parquet.ParquetSink
import space.opensensor.data.history.parquet.ParquetType
import space.opensensor.data.history.parquet.ParquetWriter
import space.opensensor.model.ACME_DESC
import space.opensensor.model.ACME_SOIL_PROBE_TEMPLATE
import space.opensensor.model.BitField
import space.opensensor.model.BoardTemplate
import space.opensensor.model.BundledCatalog
import space.opensensor.model.CodeClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** #350 item 4. A status column names its set bits from what the file's board template declares. */
@OptIn(ExperimentalCoroutinesApi::class)
class SetBitsTest {
    private val acme = BoardTemplate.parse(ACME_SOIL_PROBE_TEMPLATE, desc = ACME_DESC)

    private val acmeOnly = FileTemplates { _, desc -> acme.takeIf { it.key.desc == desc } }

    /** One file of [template] with [columns], each a list of 32 bit values where null is a missing one. */
    private fun file(template: BoardTemplate, columns: Map<String, List<Int?>>): ByteArray {
        val parts = ArrayList<ByteArray>()
        val sink = object : ParquetSink {
            override fun write(bytes: ByteArray) {
                parts += bytes.copyOf()
            }
        }
        val footer = opensensorFooterJson(template.dict, template.key.desc, intervalMs = 60_000)
        val writer = ParquetWriter(sink, columns.keys.map { ParquetWriter.Column(it, ParquetType.INT32) }, keyValueMetadata = mapOf(OpenSensorFooter.KEY to footer))
        writer.begin()
        writer.rowGroup(columns.values.map { v -> ColumnValues.Int32(IntArray(v.size) { v[it] ?: 0 }, BooleanArray(v.size) { v[it] != null }) })
        writer.finish()
        return parts.fold(ByteArray(0)) { all, part -> all + part }
    }

    private class OneFile(private val bytes: ByteArray) : ArchiveStore {
        override suspend fun partialLengths(thing: String): Map<String, Long> = emptyMap()
        override suspend fun openPartial(key: ArchiveKey, meta: PartialMeta): PartialWriter = error("read only")
        override suspend fun discardPartial(key: ArchiveKey) = error("read only")
        override suspend fun exists(key: ArchiveKey): Boolean = true
        override suspend fun reader(key: ArchiveKey, partial: Boolean): ByteReader = ByteArrayReader(bytes)
        override suspend fun commit(key: ArchiveKey) = error("read only")
        override suspend fun listFinal(thing: String?): List<ArchiveKey> = emptyList()
    }

    private val name = "thing=s/year=2026/month=09/day=17/data_0900.parquet"

    private suspend fun columns(bytes: ByteArray, templates: FileTemplates = FileTemplates.BUNDLED): Map<String, ColumnSummary> =
        assertIs<FileMetricsState.Loaded>(FileInspector.describe(OneFile(bytes), "s", name, templates)).columns.associateBy { it.name }

    private suspend fun rows(bytes: ByteArray, templates: FileTemplates = FileTemplates.BUNDLED): List<List<String>> =
        FileInspector.page(OneFile(bytes), "s", name, 0, templates = templates)!!.rows

    private fun List<SetBit>?.words(): List<String>? = this?.map {
        when (it) {
            is SetBit.Named -> listOfNotNull(it.label, it.value).joinToString(" ")
            is SetBit.Missing -> "${it.declared.label} missing"
            is SetBit.Undeclared -> it.bit.toString()
        }
    }

    @Test
    fun everyDeclaredBitOfEveryBundledBoardIsNamedByItsTemplate() = runTest {
        val seen = BundledCatalog.templates.associateWith { t -> t.datastreams.filter { it.bitfields.isNotEmpty() } }
        assertEquals(4, seen.size)
        // Three boards declare status bits, one of them on two sensors. The fourth declares none.
        assertEquals(listOf(0, 1, 1, 2), seen.values.map { it.size }.sorted())
        for ((template, status) in seen) {
            for (ds in status) {
                val bytes = file(template, mapOf(ds.name to ds.bitfields.map { 1 shl it.offset }))
                assertEquals(ds.bitfields.map { it.description!! }, columns(bytes).getValue(ds.name).bits.words(), "${template.id} ${ds.name}")
                assertEquals(ds.bitfields.map { listOf(it.name) }, rows(bytes), "${template.id} ${ds.name}")
            }
        }
    }

    @Test
    fun aBoardWithoutBitFieldsKeepsItsNumbers() = runTest {
        val template = BundledCatalog.templates.single { t -> t.datastreams.all { it.bitfields.isEmpty() } }
        val status = template.datastreams.first { it.classes.isNotEmpty() }.name
        val bytes = file(template, mapOf(status to listOf(1, 3)))
        val column = columns(bytes).getValue(status)
        assertNull(column.bits)
        assertEquals("1" to "3", column.min to column.max)
        assertEquals(listOf(listOf("1"), listOf("3")), rows(bytes))
    }

    @Test
    fun aRealStatusValueNamesTheFanAndNumbersTheBitNoFieldCovers() = runTest {
        val template = BundledCatalog.templates.first { t -> t.datastreams.any { it.bitfields.isNotEmpty() } }
        val status = template.datastreams.first { it.bitfields.isNotEmpty() }
        val fan = status.bitfields.single { it.name == "fan-speed-warning" }
        val bytes = file(template, mapOf(status.name to listOf(0, null, (1 shl fan.offset) or (1 shl 9), 1 shl fan.offset)))
        val column = columns(bytes).getValue(status.name)
        assertEquals(listOf("Fan speed out of range", "9"), column.bits.words())
        assertEquals(1, column.nulls)
        // A row with nothing set keeps its 0, and a missing one is never a 0 or a name.
        assertEquals(listOf("0", NO_VALUE, "fan-speed-warning, bit 9", "fan-speed-warning"), rows(bytes).map { it.single() })
    }

    @Test
    fun aColumnWithNothingSetSaysSoAndOneWithoutValuesStaysMissing() = runTest {
        val template = BundledCatalog.templates.first { t -> t.datastreams.any { it.bitfields.isNotEmpty() } }
        val status = template.datastreams.first { it.bitfields.isNotEmpty() }.name
        assertEquals(emptyList(), columns(file(template, mapOf(status to listOf(0, 0)))).getValue(status).bits)
        val missing = columns(file(template, mapOf(status to listOf(null, null)))).getValue(status)
        assertNull(missing.bits)
        assertEquals(NO_VALUE to NO_VALUE, missing.min to missing.max)
    }

    @Test
    fun aBoardNoAppCodeNamesReadsEachValueOfALongerField() = runTest {
        val served = acmeOnly
        // Low in one row and half in the next, which merged into one mask would read as full.
        val bytes = file(acme, mapOf("probe_flags" to listOf(0x10, 0x20, 0x01)))
        assertEquals(listOf("The probe cable is unplugged.", "battery-level low", "battery-level half", "battery-level empty"), columns(bytes, served).getValue("probe_flags").bits.words())
        assertEquals(listOf("battery-level low", "battery-level half", "probe-disconnected, battery-level empty"), rows(bytes, served).map { it.single() })
        // Without its template the same file shows its numbers.
        assertNull(columns(bytes).getValue("probe_flags").bits)
        assertEquals("16", rows(bytes).first().single())
    }

    @Test
    fun theHighestBitOfA32BitValueIsOneBit() {
        val col = ColumnValues.Int32(intArrayOf(Int.MIN_VALUE), null)
        assertEquals(listOf(SetBit.Undeclared(31)), setBits(col.bitsAt(0)!!, emptyList()))
        assertEquals(listOf(SetBit.Undeclared(63)), setBits(Long.MIN_VALUE, emptyList()))
    }

    @Test
    fun aFieldThatNamesNothingFallsBackToNumbersAndAMissingValueSaysNothing() {
        val unnamed = BitField(offset = 2, length = 2, classes = listOf(CodeClass(3, "set")))
        assertEquals(listOf(SetBit.Undeclared(2), SetBit.Undeclared(3)), setBits(0b1100, listOf(unnamed)))
        val level = BitField(offset = 0, length = 2, name = "level", classes = listOf(CodeClass(1, "low", title = "Low charge"), CodeClass(3, "none", nodata = true)))
        assertEquals(listOf("level Low charge"), setBits(1, listOf(level)).words())
        // A value the field does not list shows as its number.
        assertEquals(listOf("level 2"), setBits(2, listOf(level)).words())
        assertEquals(listOf("level missing"), setBits(3, listOf(level)).words())
    }

    @Test
    fun aLongerFieldThatDeclaresZeroNamesItAndAFlagAtZeroIsNotSet() = runTest {
        val empty = columns(file(acme, mapOf("probe_flags" to listOf(0, 0))), acmeOnly).getValue("probe_flags")
        assertEquals(listOf("battery-level empty"), empty.bits.words())
        // A longer field that gives 0 no meaning is not set at 0 either.
        val silent = BitField(offset = 0, length = 2, name = "level", classes = listOf(CodeClass(1, "low")))
        assertTrue(setBits(0, listOf(silent)).isEmpty())
    }

    /** One board whose only status field is a level where 3 means it has no value. */
    private fun levelOnly(vararg more: BitField): BoardTemplate {
        val level = BitField(offset = 0, length = 2, name = "level", classes = listOf(CodeClass(1, "low"), CodeClass(3, "none", nodata = true)))
        return acme.copy(datastreams = acme.datastreams.map { if (it.name == "probe_flags") it.copy(bitfields = listOf(level) + more) else it })
    }

    @Test
    fun aFieldThatHeldOnlyItsNodataValueIsMissingNotClear() = runTest {
        val board = levelOnly(BitField(offset = 4, length = 1, name = "fault", classes = emptyList()))
        val templates = FileTemplates { _, _ -> board }
        suspend fun bits(vararg raw: Int?) = columns(file(board, mapOf("probe_flags" to raw.toList())), templates).getValue("probe_flags").bits.words()
        assertEquals(listOf("level missing"), bits(3, null, 3))
        assertEquals(listOf("level missing", "fault"), bits(3, 0x13))
        // A row with a value settles the field, also one at a 0 without a meaning.
        assertEquals(listOf("level low"), bits(3, 1))
        assertEquals(emptyList(), bits(3, 0))
        assertEquals(listOf(listOf("level n/a")), rows(file(board, mapOf("probe_flags" to listOf(3))), templates))
    }

    @Test
    fun aFloatIsReadAsBitsOnlyWhenItIsAWholeNumber() {
        val fields = acme.datastreams.single { it.name == "probe_flags" }.bitfields
        fun bits(vararg v: Float) = FileInspector.summarize("f", ParquetType.FLOAT, null, ColumnValues.Float32(v, null), null, null, fields)
        fun bits(vararg v: Double) = FileInspector.summarize("f", ParquetType.DOUBLE, null, ColumnValues.Float64(v, null), null, null, fields)
        assertEquals(listOf("battery-level low"), bits(16f).bits.words())
        assertEquals(listOf("battery-level low"), bits(16.0, Double.NaN).bits.words())
        // One value that is no whole number keeps the range, so it is not hidden behind names.
        for (v in listOf(16.7f, 0.5f, -1f, Float.NaN, Float.POSITIVE_INFINITY, 1e20f)) {
            assertNull(ColumnValues.Float32(floatArrayOf(v), null).bitsAt(0), "$v")
            assertNull(ColumnValues.Float64(doubleArrayOf(v.toDouble()), null).bitsAt(0), "$v")
            assertNull(bits(v).bits, "$v")
        }
        assertNull(bits(16f, 16.7f).bits)
        assertEquals("16.70", bits(16f, 16.7f).max)
    }

    @Test
    fun aFloatRowKeepsItsOwnValue() = runTest {
        val parts = ArrayList<ByteArray>()
        val sink = object : ParquetSink {
            override fun write(bytes: ByteArray) {
                parts += bytes.copyOf()
            }
        }
        val writer = ParquetWriter(sink, listOf(ParquetWriter.Column("probe_flags", ParquetType.FLOAT)))
        writer.begin()
        writer.rowGroup(listOf(ColumnValues.Float32(floatArrayOf(16f, 16.7f, 0.5f, Float.NaN), null)))
        writer.finish()
        val pf = ParquetFile.wrap(parts.fold(ByteArray(0)) { all, part -> all + part })
        val named = FileInspector.page(pf, 0, 4, FileTemplates { _, _ -> acme }).rows.map { it.single() }
        val plain = FileInspector.page(pf, 0, 4, FileTemplates { _, _ -> null }).rows.map { it.single() }
        assertEquals("battery-level low", named.first())
        assertEquals(plain.drop(1), named.drop(1))
        assertEquals("16.70", named[1])
    }

    @Test
    fun theControllerNamesTheBitsOfATemplateServedOverTheNetwork() = runTest {
        val served = ServedTemplates()
        val bytes = file(acme, mapOf("probe_flags" to listOf(0x11)))
        val io = UnconfinedTestDispatcher(testScheduler)
        fun controller() = FileMetricsController(CoroutineScope(backgroundScope.coroutineContext + io), OneFile(bytes), io, FileTemplates.over(served)).apply {
            load("s", name)
            page(0)
        }
        fun FileMetricsController.bits() = assertIs<FileMetricsState.Loaded>(state.value).columns.single().bits.words()
        fun FileMetricsController.cell() = assertIs<RowsState.Shown>(rows.value).page.rows.single().single()
        val before = controller()
        assertNull(before.bits())
        assertEquals("17", before.cell())
        served.add(acme)
        val after = controller()
        assertEquals(listOf("The probe cable is unplugged.", "battery-level low"), after.bits())
        assertEquals("probe-disconnected, battery-level low", after.cell())
    }
}
