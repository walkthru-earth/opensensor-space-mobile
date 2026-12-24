package space.opensensor.data.history

import space.opensensor.family.air.AirFamily
import space.opensensor.family.air.WhoGuidelines
import space.opensensor.model.BoardTemplate
import space.opensensor.model.BundledCatalog
import space.opensensor.model.Datastream
import space.opensensor.model.ObservedProperty
import space.opensensor.model.TemplateKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * One column name on several boards. Each board judges its value by its own property and unit, whichever
 * board the phone met first, and a value no scale fits has no scale, so it shows without a colour or word.
 */
class OwnScaleTest {
    init {
        AirFamily.install()
    }

    private val id = AirFamily.PM25
    private val air = BundledCatalog.templates.first()

    /** [air] under the digest of [digit], its [id] column changed by [edit]. */
    private fun board(digit: String, name: String, edit: (Datastream) -> Datastream?): BoardTemplate =
        air.copy(key = TemplateKey(digit.repeat(64), desc = digit.repeat(64)), id = name, datastreams = air.datastreams.mapNotNull { if (it.name == id) edit(it) else it }, primary = air.primary.takeIf { edit(air.datastream(id)!!) != null })

    private val dust = board("1", "dust") { it.copy(property = ObservedProperty("urn:example:pollen"), scale = null) }
    private val milli = board("2", "milli") { it.copy(unit = "mg/m3", unitLabel = null) }
    private val without = board("3", "without") { null }

    private fun orders(boards: List<BoardTemplate>): List<List<BoardTemplate>> =
        if (boards.isEmpty()) listOf(emptyList()) else boards.flatMap { b -> orders(boards - b).map { listOf(b) + it } }

    @Test
    fun everyBoardIsJudgedByItsOwnColumnInEveryOrder() {
        for (order in orders(listOf(air, dust, milli, without))) {
            val catalog = MetricCatalog(emptyList()).apply { order.forEach(::adopt) }
            val name = order.joinToString { it.id }
            fun shown(board: BoardTemplate) = Metrics.pickerOrder(catalog.union.value, board).single { it.id == id }

            // History, Stations and Files read the picker, Today the tiered metric. Values stored in another
            // unit than the first board's are in no tier (rule 9), so there is nothing to judge there.
            for (board in listOf(air, dust, milli)) {
                val own = Metrics.of(board).single { it.id == id }
                val held = catalog.union.value.single { it.id == id }.inTemplate(board) != null
                assertEquals(own.healthScale.takeIf { held }, shown(board).healthScale, "$name shows ${board.id}")
                assertEquals(own.property, shown(board).property, name)
                assertEquals(held, catalog.tiered(own, board) != null, name)
                catalog.tiered(own, board)?.let { assertEquals(listOf(own.healthScale, own.unit, own.property), listOf(it.healthScale, it.unit, it.property), name) }
                if (board === air && held) {
                    assertEquals(WhoGuidelines.PM25_ID, shown(air).healthScale?.id, name)
                    assertTrue(shown(air).cleanable, name)
                    // The mean without the flagged rows is kept, whatever board came first.
                    val metrics = catalog.union.value
                    assertTrue(id in Aggregator("thing", metrics = metrics).cleaned.map { metrics[it].id }, name)
                }
            }
            // It may hold older values of another board, and the boards do not agree on how to judge them.
            assertEquals(null, shown(without).healthScale, name)
        }
    }
}
