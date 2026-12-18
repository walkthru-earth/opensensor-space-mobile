package space.opensensor

import space.opensensor.collection.LinkPreference

/**
 * A framework without the demo sensor (#310), what a Release configuration builds. It offers and
 * opens nothing and keeps Swift's routes, and this source set never reaches `:core:demo`.
 */
internal object DemoBuild {
    /** The peripheral id My devices opens as the demo, null as this build has none. */
    val peripheral: String? = null

    fun forApp(state: CompanionState, devices: DevicesBridge): DemoRoutes? = null

    fun collections(
        sync: SensorSync,
        make: (pick: (String, LinkPreference) -> IosLink?, dial: (String, LinkPreference, (DialResult) -> Unit) -> Unit) -> SensorCollections,
        pick: (String, LinkPreference) -> IosLink?,
        dial: (String, LinkPreference, (DialResult) -> Unit) -> Unit,
    ): SensorCollections = make(pick, dial)
}
