package space.opensensor.model

/**
 * What one sensor family (`:family:*`) brings to the generic core, with no Compose. Its phone derived
 * metrics, each named as data, so History builds them like a stored column and holds no family code,
 * its capabilities, row checks and Discover columns. Its Today hero is the UI half, `FamilyUi` in
 * `:feature:today`, picked by one of its capabilities. Both apps read the one list of families in
 * `:family:registry`.
 */
fun interface SensorFamily {
    /**
     * The metrics the phone derives for [template], empty when it lacks their source columns. At most one
     * is the view of a column ([DerivedMetric.viewOf]).
     */
    fun derive(template: BoardTemplate): List<DerivedMetric>

    /** The family capabilities [thing] has, beyond the generic ones core reads from any template. */
    fun capabilitiesOf(thing: Thing): Set<Capability> = emptySet()

    /**
     * The quality checks this family runs on the rows of [template], one per sensor model it has rules
     * for, each with its own [RowCheck.key]. A sensor without rules has none, and nothing says it passed.
     */
    fun rowChecks(template: BoardTemplate): List<RowCheck> = emptyList()

    /** The feed properties this family knows, for a feed that has no Collection of its own. */
    val discoverColumns: List<DiscoverColumn> get() = emptyList()
}

/**
 * One property of the public feed, by its feed [id]. [property] is its
 * `opensensor:property`, which gives its label, and [scaleId] the bundled registry scale it is judged
 * on, or null for a neutral ramp.
 */
data class DiscoverColumn(val id: String, val property: String, val scaleId: String? = null)
