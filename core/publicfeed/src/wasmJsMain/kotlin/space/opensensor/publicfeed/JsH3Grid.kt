@file:OptIn(ExperimentalWasmJsInterop::class)

package space.opensensor.publicfeed

/**
 * H3 through the npm package `h3-js`, the H3 C library compiled to JavaScript. Its functions work in
 * degrees and take an index as its hex string. A bad argument throws a JavaScript error there and an
 * [IllegalStateException] here, as on iOS.
 */
internal object JsH3Grid : H3Grid {
    override fun latLngToCell(lat: Double, lng: Double, res: Int): Long = h3 { H3Index.fromHex(H3Js.latLngToCell(lat, lng, res)) }

    override fun cellToLatLng(cell: Long): LatLng = h3 { latLng(H3Js.cellToLatLng(H3Index.toHex(cell))) }

    override fun cellToBoundary(cell: Long): List<LatLng> = h3 { H3Js.cellToBoundary(H3Index.toHex(cell)).map(::latLng) }

    override fun gridDisk(cell: Long, k: Int): List<Long> {
        require(k >= 0) { "grid disk k must not be negative" }
        return h3 { H3Js.gridDisk(H3Index.toHex(cell), k).map(::cell) }
    }

    override fun polygonToCells(ring: List<LatLng>, res: Int): List<Long> {
        val loop = JsArray<JsArray<JsNumber>>()
        ring.forEachIndexed { i, p -> loop[i] = pair(p.lat, p.lng) }
        return h3 { H3Js.polygonToCells(loop, res).map(::cell) }
    }

    override fun isValidCell(cell: Long): Boolean = h3 { H3Js.isValidCell(H3Index.toHex(cell)) }

    override fun cellsToMultiPolygon(cells: Collection<Long>): List<List<List<LatLng>>> {
        if (cells.isEmpty()) return emptyList()
        val set = JsArray<JsString>()
        cells.forEachIndexed { i, cell -> set[i] = H3Index.toHex(cell).toJsString() }
        return h3 { H3Js.cellsToMultiPolygon(set).map { polygon -> polygon.map { loop -> loop.map(::latLng) } } }
    }

    /** [JsException] is no [Exception], so shared code would not catch it. */
    private inline fun <R> h3(call: () -> R): R = try {
        call()
    } catch (e: JsException) {
        throw IllegalStateException("h3-js failed. ${e.message}", e)
    }

    private fun cell(hex: JsString): Long = H3Index.fromHex(hex.toString())

    private fun latLng(p: JsArray<JsNumber>): LatLng = LatLng(checkNotNull(p[0]).toDouble(), checkNotNull(p[1]).toDouble())

    private inline fun <T : JsAny, R> JsArray<T>.map(f: (T) -> R): List<R> = List(length) { f(checkNotNull(this[it])) }
}

private fun pair(a: Double, b: Double): JsArray<JsNumber> = js("[a, b]")

@JsModule("h3-js")
private external object H3Js : JsAny {
    fun latLngToCell(lat: Double, lng: Double, res: Int): String

    fun cellToLatLng(cell: String): JsArray<JsNumber>

    fun cellToBoundary(cell: String): JsArray<JsArray<JsNumber>>

    fun gridDisk(cell: String, k: Int): JsArray<JsString>

    fun polygonToCells(loop: JsArray<JsArray<JsNumber>>, res: Int): JsArray<JsString>

    fun isValidCell(cell: String): Boolean

    fun cellsToMultiPolygon(cells: JsArray<JsString>): JsArray<JsArray<JsArray<JsArray<JsNumber>>>>
}

actual fun platformH3Grid(): H3Grid = JsH3Grid
