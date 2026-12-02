package space.opensensor

/**
 * The routes of [mainViewController] through the debug demo sensor (#310). Each takes the Swift
 * route and returns one that serves the demo's own peripheral or hardware id in Kotlin and passes
 * every other id to Swift unchanged.
 *
 * `DemoBuild` makes them. `src/iosDemo` builds them over `:core:demo` (`IosDemo`), and `src/iosNoDemo`
 * has none, so a Release framework never links the demo. `ios/shared/build.gradle.kts` picks the
 * source set from the Xcode configuration.
 */
internal interface DemoRoutes {
    fun opening(real: (String) -> Unit, closeReal: () -> Unit): (String) -> Unit

    fun closing(real: (String) -> Unit): (String) -> Unit

    fun closingIdle(real: (String) -> Unit): (String) -> Unit

    fun closingAll(real: () -> Unit): () -> Unit

    fun syncing(real: (String) -> Unit): (String) -> Unit

    fun syncingOne(real: (String, String) -> Unit): (String, String) -> Unit

    fun commanding(real: (String, SensorCommand) -> Unit): (String, SensorCommand) -> Unit

    fun linking(real: (String) -> IosLink?): (String) -> IosLink?
}
