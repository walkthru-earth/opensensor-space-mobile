package space.opensensor.devices

/** One row of My devices. [row] is null only for a link to a sensor that is in neither list. [link] is open or opening. */
internal data class ListedSensor(val id: String, val row: DeviceRow?, val link: ActiveLink?)

/**
 * The sensors of this phone, one row for each, also while one is connected or near. The order is the one a page
 * opens with, connected first, then near by signal, then the one seen last. [StandingOrder] keeps it from then on.
 */
internal fun DeviceList.added(): List<ListedSensor> {
    val rows = (nearby.filter { it.known } + known).associateBy { it.id.lowercase() }
    val strangers = nearby.filter { !it.known }.mapTo(HashSet()) { it.id.lowercase() }
    val linked = active.filter { it.id.lowercase() !in strangers }.map { ListedSensor(it.id, rows[it.id.lowercase()], it) }
    val open = linked.mapTo(HashSet()) { it.id.lowercase() }
    return linked + rows.filterKeys { it !in open }.values.map { ListedSensor(it.id, it, link = null) }
}

/** The sensors near that this phone has not added. */
internal fun DeviceList.notAdded(): List<ListedSensor> {
    val links = active.associateBy { it.id.lowercase() }
    return nearby.filter { !it.known }.map { ListedSensor(it.id, it, links[it.id.lowercase()]) }
}

/**
 * Keeps each row where it first stood while the page is open, so nobody taps the wrong one when a signal changes.
 * A new row joins at the end, and one that left and comes back finds its place again.
 */
internal class StandingOrder {
    private val places = HashMap<String, Int>()

    fun arrange(rows: List<ListedSensor>): List<ListedSensor> {
        for (row in rows) places.getOrPut(row.id.lowercase()) { places.size }
        return rows.sortedBy { places.getValue(it.id.lowercase()) }
    }
}
