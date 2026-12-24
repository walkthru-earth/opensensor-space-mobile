package space.opensensor.data.history.parquet

/** WKT in the form DuckDB and PostGIS print (`POINT Z (1 2 3)`, `LINESTRING EMPTY`), to compare with the oracle text. */
internal fun Geometry.toWkt(): String = buildString { appendWkt(this@toWkt, this) }

private fun appendWkt(g: Geometry, sb: StringBuilder) {
    sb.append(g.typeName.removeSuffix(g.dims.suffix).uppercase())
    if (g.dims != Geometry.Dims.XY) sb.append(g.dims.suffix)
    sb.append(' ')
    if (g.isEmpty) { sb.append("EMPTY"); return }
    when (g) {
        is Geometry.Point -> { sb.append('('); appendCoords(g.coords, 0, g.dims, sb); sb.append(')') }
        is Geometry.LineString -> appendSeq(g.coords, g.dims, sb)
        is Geometry.Polygon -> { sb.append('('); g.rings.forEachIndexed { i, r -> if (i > 0) sb.append(", "); appendSeq(r, g.dims, sb) }; sb.append(')') }
        is Geometry.MultiPoint -> { sb.append('('); g.points.forEachIndexed { i, p -> if (i > 0) sb.append(", "); appendCoords(p.coords, 0, g.dims, sb) }; sb.append(')') }
        is Geometry.MultiLineString -> { sb.append('('); g.lines.forEachIndexed { i, l -> if (i > 0) sb.append(", "); appendSeq(l.coords, g.dims, sb) }; sb.append(')') }
        is Geometry.MultiPolygon -> {
            sb.append('(')
            g.polygons.forEachIndexed { i, p -> if (i > 0) sb.append(", "); sb.append('('); p.rings.forEachIndexed { j, r -> if (j > 0) sb.append(", "); appendSeq(r, g.dims, sb) }; sb.append(')') }
            sb.append(')')
        }
        is Geometry.GeometryCollection -> { sb.append('('); g.geometries.forEachIndexed { i, c -> if (i > 0) sb.append(", "); appendWkt(c, sb) }; sb.append(')') }
    }
}

private fun appendSeq(coords: DoubleArray, dims: Geometry.Dims, sb: StringBuilder) {
    sb.append('(')
    var i = 0
    while (i < coords.size) {
        if (i > 0) sb.append(", ")
        appendCoords(coords, i, dims, sb)
        i += dims.count
    }
    sb.append(')')
}

private fun appendCoords(coords: DoubleArray, at: Int, dims: Geometry.Dims, sb: StringBuilder) {
    for (k in 0 until dims.count) {
        if (k > 0) sb.append(' ')
        val v = coords[at + k]
        if (v == kotlin.math.floor(v) && !v.isInfinite() && kotlin.math.abs(v) < 1e15) sb.append(v.toLong()) else sb.append(v)
    }
}
