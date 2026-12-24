package space.opensensor.model

/**
 * What one sensor family (`:family:*`) brings to the generic core, with no Compose. Its phone derived
 * metrics, each named as data, so History builds them like a stored column and holds no family code,
 * its capabilities, row checks and Discover columns. Its Today hero is the UI half, `FamilyUi` in
 * `:feature:today`, picked by one of its capabilities. Both apps read the one list of families in
 * `:family:registry`.
 *
 * A function here that throws, or a formula or row check it gave, costs only what it was asked for. The
 * stored readings and the other families stay, and a row check that failed counts as not run. The days
 * built so far are not built again for it, so the fix raises [derivedVersion] or the id of the check. The
 * properties are plain data and must not throw.
 */
interface SensorFamily {
    /**
     * The id of every metric [derive] can give, on any board, with its UCUM unit. One id is one quantity,
     * of one family in one unit, whichever boards the phone meets. So two families with one id fail at
     * launch, a stored column of that name is no metric, and a derived metric that is not declared here
     * or does not roll up as a mean is left out.
     */
    val derivedUnits: Map<String, String> get() = emptyMap()

    /**
     * The version of what [derive] computes, a part of the signature of each day it reads. So a new family
     * and a raised version rebuild the days of the boards this family fits and no other day. 0 leaves the
     * signature as it was before families had a version, for the one family whose days were derived then.
     */
    val derivedVersion: Int get() = 1

    /**
     * The metrics the phone derives for [template], empty when it lacks their source columns. At most one
     * is the view of a column ([DerivedMetric.viewOf]).
     */
    fun derive(template: BoardTemplate): List<DerivedMetric> = emptyList()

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
