package space.opensensor.model

/**
 * What one sensor family (`:family:*`) brings, with no Compose. As a [DerivedMetricProvider], its
 * derived metrics, row checks and capabilities, and [discoverColumns] for the Discover map. Its Today
 * hero is the UI half, `FamilyUi` in `:feature:today`, picked by one of its capabilities. Both apps
 * read the one list of families in `:family:registry`.
 */
interface SensorFamily : DerivedMetricProvider {
    /** The feed properties this family knows, for a feed that has no Collection of its own. */
    val discoverColumns: List<DiscoverColumn>
}

/**
 * One property of the public feed, by its feed [id]. [property] is its
 * `opensensor:property`, which gives its label, and [scaleId] the bundled registry scale it is judged
 * on, or null for a neutral ramp.
 */
data class DiscoverColumn(val id: String, val property: String, val scaleId: String? = null)
