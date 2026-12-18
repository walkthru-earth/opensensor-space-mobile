package space.opensensor

import space.opensensor.collection.LinkPreference

/**
 * A framework with the demo sensor (#310), what a Debug configuration builds. [IosDemo] still
 * offers it only in a debug binary.
 */
internal object DemoBuild {
    /** The peripheral id My devices opens as the demo, null in a release binary. */
    val peripheral: String? get() = IosDemo.PERIPHERAL.takeIf { IosDemo.enabled }

    fun forApp(state: CompanionState, devices: DevicesBridge): DemoRoutes? = IosDemo.forApp(state, devices)

    fun collections(
        sync: SensorSync,
        make: (pick: (String, LinkPreference) -> IosLink?, dial: (String, LinkPreference, (DialResult) -> Unit) -> Unit) -> SensorCollections,
        pick: (String, LinkPreference) -> IosLink?,
        dial: (String, LinkPreference, (DialResult) -> Unit) -> Unit,
    ): SensorCollections = IosDemo.collections(sync, make, pick, dial)
}
