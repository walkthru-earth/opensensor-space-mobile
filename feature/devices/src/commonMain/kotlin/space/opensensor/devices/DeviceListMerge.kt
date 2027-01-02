package space.opensensor.devices

import space.opensensor.data.protocol.Advertisement
import space.opensensor.settings.nicknameOf

/**
 * Merges the radios and the known store into one list. Pure, so both apps and the tests read the
 * same rules.
 *
 * - A nearby sensor is matched to a known one by id. Nearby rows sort by signal, strongest first.
 * - A known sensor that does not advertise is listed under known, most recently seen first.
 * - A known sensor whose thing is on the Wi-Fi carries a Wi-Fi tag, with or without access.
 * - A known sensor saved without a name shows the name it announces on the Wi-Fi
 *   ([DeviceRow.wifiName]), which is never saved. An iPhone that holds only a sensor's Wi-Fi token has no saved name.
 * - A Wi-Fi sensor whose thing matches no known sensor is listed on its own. It cannot be opened
 *   until it is connected over Bluetooth once, because the token comes over Bluetooth only.
 * - The archive glance is keyed by thing.
 * - Only a link that is open or opening is active. A [LinkPhase.FAILED] one is no link, so its sensor stays with the
 *   nearby or known ones and its row says that the connection failed. A failed sensor in neither list shows nowhere.
 * - A row whose id has a name in `nicknames`, the settings of this phone, carries it ([DeviceRow.nickname]).
 * - A row whose id is in [setup] (lowercase) asks for setup, from the shared ThingSetupWatch.
 */
object DeviceListMerge {
    fun merge(
        nearby: List<NearbySensor>,
        known: List<KnownSensor>,
        wifi: List<WifiSensor>,
        active: List<ActiveLink>,
        archive: Map<String, ArchiveGlance>,
        setup: Set<String> = emptySet(),
        nicknames: Map<String, String> = emptyMap(),
    ): DeviceList {
        val knownById = known.associateBy { it.id }
        val failed = active.filter { it.phase == LinkPhase.FAILED }.associate { it.id.lowercase() to it.failure }
        val wifiThings = wifi.mapNotNull { it.thing }.toSet()

        fun wifiName(thing: String?): String? = thing?.let { t -> wifi.firstOrNull { it.thing == t }?.name }

        fun wifiTag(k: KnownSensor?): WifiTag? = when {
            k?.thing == null || k.thing !in wifiThings -> null
            k.hasWifiAccess -> WifiTag.WITH_ACCESS
            else -> WifiTag.NO_ACCESS
        }

        val nearbyRows = nearby.distinctBy { it.id }.sortedByDescending { it.rssi }.map { n ->
            val k = knownById[n.id]
            val name = n.name ?: k?.name
            DeviceRow(
                id = n.id,
                name = name,
                thing = k?.thing,
                rssi = n.rssi,
                bonded = n.bonded,
                known = k != null,
                wifi = wifiTag(k),
                lastSeenMs = k?.lastSeenMs,
                archive = k?.thing?.let(archive::get),
                needsSetup = n.id.lowercase() in setup,
                setUp = n.id.lowercase() !in setup && n.advertFlags?.let { it and Advertisement.FLAG_SETUP == 0 } == true,
                wifiName = if (name == null) wifiName(k?.thing) else null,
                failed = n.id.lowercase() in failed,
                failure = failed[n.id.lowercase()],
                nickname = nicknames.nicknameOf(n.id),
            )
        }
        val nearbyIds = nearbyRows.map { it.id }.toSet()
        val knownRows = known.distinctBy { it.id }.filter { it.id !in nearbyIds }
            .sortedByDescending { it.lastSeenMs ?: Long.MIN_VALUE }
            .map { k ->
                DeviceRow(
                    id = k.id,
                    name = k.name,
                    thing = k.thing,
                    rssi = null,
                    bonded = false,
                    known = true,
                    wifi = wifiTag(k),
                    lastSeenMs = k.lastSeenMs,
                    archive = k.thing?.let(archive::get),
                    needsSetup = k.id.lowercase() in setup,
                    wifiName = if (k.name == null) wifiName(k.thing) else null,
                    failed = k.id.lowercase() in failed,
                    failure = failed[k.id.lowercase()],
                    nickname = nicknames.nicknameOf(k.id),
                )
            }
        val knownThings = known.mapNotNull { it.thing }.toSet()
        val wifiOnly = wifi.filter { it.thing == null || it.thing !in knownThings }.distinctBy { it.name }.sortedBy { it.name }
        val open = active.filter { it.phase != LinkPhase.FAILED }
        val linkedIds = open.mapTo(HashSet()) { it.id.lowercase() }
        val linkedThings = open.mapNotNullTo(HashSet()) { it.thing }
        return DeviceList(
            active = active.filter { it.phase != LinkPhase.FAILED }.distinctBy { it.id }.map { it.copy(nickname = nicknames.nicknameOf(it.id)) },
            nearby = nearbyRows,
            known = knownRows,
            wifiOnly = wifiOnly,
            knownCount = known.distinctBy { it.id }.size,
            syncCount = known.distinctBy { it.id }.count { it.id.lowercase() !in linkedIds && it.thing !in linkedThings },
        )
    }
}
