package space.opensensor.devices

/** One row of My devices. [link] is open or opening. */
internal data class ListedSensor(val row: DeviceRow, val link: ActiveLink?) {
    val id: String get() = row.id
}

/** What is known of a sensor that is in neither list, its link alone. */
private fun ActiveLink.row() = DeviceRow(id, name, thing = null, rssi = null, bonded = false, known = false, wifi = null, lastSeenMs = null, archive = null, nickname = nickname)

/**
 * The sensors of this phone, one row for each, also while one is connected or near. A link whose id is not that of a saved
 * sensor, as a Wi-Fi session on iOS, belongs to the one that records its thing. The order is the one a page
 * opens with, connected first, then near by signal, then the one seen last. [StandingOrder] keeps it from then on.
 */
internal fun DeviceList.added(): List<ListedSensor> {
    val rows = (nearby.filter { it.known } + known).associateBy { it.id.lowercase() }
    val strangers = nearby.filter { !it.known }.mapTo(HashSet()) { it.id.lowercase() }
    val byThing = rows.values.mapNotNull { row -> row.thing?.let { it to row } }.toMap()
    val linked = active.filter { it.id.lowercase() !in strangers }
        .map { link -> ListedSensor(rows[link.id.lowercase()] ?: link.thing?.let(byThing::get) ?: link.row(), link) }
        // Bluetooth and Wi-Fi can both be open to one sensor. The link that syncs says the most, then one that is ready.
        .groupBy { it.id.lowercase() }.values
        .map { same -> same.maxBy { (if (it.link?.collecting == true) 2 else 0) + (if (it.link?.phase == LinkPhase.CONNECTED) 1 else 0) } }
    val open = linked.mapTo(HashSet()) { it.id.lowercase() }
    return linked + rows.filterKeys { it !in open }.values.map { ListedSensor(it, link = null) }
}

/** The sensors near that this phone has not added. */
internal fun DeviceList.notAdded(): List<ListedSensor> {
    val links = active.associateBy { it.id.lowercase() }
    return nearby.filter { !it.known }.map { ListedSensor(it, links[it.id.lowercase()]) }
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
