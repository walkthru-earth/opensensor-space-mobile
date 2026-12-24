package space.opensensor.data.history

import space.opensensor.model.Aggregate
import space.opensensor.model.AppProfile
import space.opensensor.model.Basis
import space.opensensor.model.BoardTemplate
import space.opensensor.model.BundledCatalog
import space.opensensor.model.Datastream
import space.opensensor.model.DerivedMetric
import space.opensensor.model.HealthScale
import space.opensensor.model.LaunchCheck
import space.opensensor.model.LocalizedText
import space.opensensor.model.PlausibleRange
import space.opensensor.model.Role
import space.opensensor.model.RowCheck
import space.opensensor.model.RowFormula
import space.opensensor.model.SensorFamily
import space.opensensor.model.SensorNames
import space.opensensor.model.ValidityGate
import space.opensensor.units.UcumDisplay
import kotlin.concurrent.Volatile

/**
 * One quantity History keeps in its tiers and charts, built from a board template datastream and the
 * app profile ([Metrics.of]). The gate, settle time, aggregate, unit and plausible range are the
 * template's. The label, decimals, display unit and health scale are the profile's, which reads them
 * from the template hints, the Collection and the registries. Nothing here names a board.
 *
 * [id] is the column name, the tier key and the picker key on both platforms. The one exception is a
 * metric the phone derives ([formula] set, from a [SensorFamily]), which has its own id.
 */
data class MetricSpec(
    val id: String,
    /** The stored column the values come from. */
    val column: String,
    /** English label, from the profile, else the column name. */
    val label: String,
    /** Unit text the screens show, from the profile, else the template unit. */
    val unit: String,
    /** The template's UCUM unit of [column]. Files whose template disagrees are not mixed in (rule 9). */
    val sourceUnit: String? = null,
    /** The template's `opensensor:valid_when`, or null when every non-null value counts. */
    val gate: ValidityGate? = null,
    /** The template's `opensensor:settle_s`. Rows that early after power on count but are flagged as settling. Not a gate. */
    val settleSeconds: Double = 0.0,
    /** How a tier bucket rolls rows up. A missing aggregate is a mean, an unknown one is a point. */
    val aggregate: Aggregate = Aggregate.MEAN,
    /** The template's `opensensor:plausible_range`, the axis bounds of a neutral chart. */
    val plausibleRange: PlausibleRange? = null,
    /**
     * The published scale that colours and names a value ([AppProfile.scales]), or null for a metric
     * shown in a neutral colour. Its unit must match [unit].
     */
    val healthScale: HealthScale? = null,
    /** The quantity this metric measures, its `opensensor:property` URI, else [id]. Two views of one quantity share it. */
    val property: String = id,
    /**
     * Raw or corrected, for a stored column with a derived corrected view and for that view, so every
     * chart and card can say which it shows. Null for every other metric. It says nothing about the
     * family, the label comes from [property].
     */
    val basis: Basis? = null,
    /**
     * The per row formula of a derived metric, or null for a metric shown as stored. When set, each
     * row's value is the formula of [column] and [auxColumn], computed per row before any rollup, and a
     * row the formula gives no value (no valid RH, say) has none.
     */
    val formula: RowFormula? = null,
    /** The second stored column [formula] reads, or null when it reads only [column]. */
    val auxColumn: String? = null,
    /** The family that derives it, which says how for each board ([inTemplate]). Null for a stored column. */
    val family: SensorFamily? = null,
    /** True for the profile's primary column and its corrected view, the metric Simple offers. */
    val primary: Boolean = false,
    /** Labels by language from the profile, or null when it has none. */
    val labels: LocalizedText? = null,
    /** The decimals a value shows with, from the profile ([AppProfile.decimalsOf]). */
    val decimals: Int = 2,
    /**
     * True for an `auxiliaryInformation` column, such as a board temperature or a battery, and its
     * derived views. Pickers list it after the measurements, and Simple never offers it.
     */
    val auxiliary: Boolean = false,
    /**
     * The sensor that measures it, the template's `opensensor:procedure`, or null when it names none.
     * One [property] may come from several sensors of a board, so two metrics are the same quantity of
     * the same sensor only when both match ([sameSource]).
     */
    val procedure: String? = null,
    /** The name of that sensor, only where several of the board measure one quantity ([AppProfile.sensors]). */
    val sensorName: String? = null,
    /** How it reads the stored row check of its sensor (#91), or null when no check judges its column. */
    val check: MetricCheck? = null,
    /** True in a union where some board's metric of this id is [cleanable], see [keepsClean]. */
    val cleanOnSomeBoard: Boolean = false,
) {
    init {
        require(healthScale == null || healthScale.unit == unit) { "a health scale reads only its own unit ($unit)" }
        require(decimals in 0..Datastream.MAX_DECIMALS) { "decimals out of range" }
        require(auxColumn == null || formula != null) { "only a derived metric reads a second column" }
    }

    /** True for a metric the phone derives per row, see [formula]. */
    val derived: Boolean get() = formula != null

    /**
     * The value a row shows from its stored [raw] value and its [aux] value, or null when it has none. A
     * [formula] that throws gives the row no value ([familyCall]).
     */
    fun valueOf(raw: Double, aux: Double?): Double? = when {
        !raw.isFinite() -> null
        formula == null -> raw
        else -> familyCall({ "the formula of $id" }, null) { formula.valueOf(raw, aux) }
    }

    /** The stored columns a row's value reads. */
    val sourceColumns: List<String> get() = listOfNotNull(column, auxColumn)

    /** True when the tiers keep a min and max worth drawing as an envelope, which only a mean has. */
    val envelope: Boolean get() = aggregate == Aggregate.MEAN

    val banded: Boolean get() = healthScale != null

    /**
     * True when a stored row check leaves flagged rows out of this metric's clean values (#91), a metric
     * with a health scale rolled up as a mean, so Simple judges its step on the rows left. False for a
     * sensor without a [check], whose rows all stay.
     */
    val cleanable: Boolean get() = banded && aggregate == Aggregate.MEAN && check != null

    /** True when the tiers keep the clean mean of this metric, for whichever board of a union judges it. */
    val keepsClean: Boolean get() = cleanable || cleanOnSomeBoard

    /** True when [other] is the same quantity from the same sensor, as a column and its corrected view are. */
    fun sameSource(other: MetricSpec): Boolean = property == other.property && procedure == other.procedure

    /**
     * This metric as [own] shows it on one Thing, with its label, decimals, sensor, check, basis and primary
     * flag, and judged by its property and scale. Where [own] stores another unit or rolls up another way
     * the values are not its own, so they have no scale.
     */
    internal fun shownAs(own: MetricSpec): MetricSpec = (if (own.sourceUnit == sourceUnit && own.aggregate == aggregate) copy(unit = own.unit, healthScale = own.healthScale) else copy(healthScale = null)).copy(
        property = own.property,
        label = own.label,
        labels = own.labels,
        procedure = own.procedure,
        sensorName = own.sensorName,
        check = own.check,
        basis = own.basis,
        primary = own.primary,
        decimals = own.decimals,
    )

    /** The label in [language], else the English one. */
    fun label(language: String): String = labels?.get(language) ?: label

    /**
     * This metric as [template] defines it, with that template's gate and settle time, or null when
     * the template lacks a source column, stores it in another unit or rolls it up another way. A file
     * of another template then gives this metric no values, so units never mix in one bucket. A derived
     * metric is computed the way its [family] derives it on [template], never the way it does on another
     * board, and is null where the family derives none. [column] and [property] are then the ones of [template].
     */
    fun inTemplate(template: BoardTemplate): MetricSpec? {
        if (family != null) {
            val own = Metrics.derivedOn(template, (Metrics.families + family).distinct()).firstOrNull { (by, metric) -> by == family && metric.datastream.name == id }?.second ?: return null
            val from = own.datastream.sourceColumns
            return copy(
                column = from.first(),
                auxColumn = from.getOrNull(1),
                formula = own.formula,
                gate = own.datastream.validWhen,
                settleSeconds = own.datastream.settleSeconds,
                property = own.viewOf?.let(template::datastream)?.let(Metrics::propertyOf) ?: id,
            )
        }
        val ds = template.datastream(column) ?: return null
        if (ds.unit != sourceUnit || Metrics.rollupOf(ds) != aggregate) return null
        val means = Metrics.propertyOf(ds)
        return if (ds.validWhen == gate && ds.settleSeconds == settleSeconds && means == property) this else copy(gate = ds.validWhen, settleSeconds = ds.settleSeconds, property = means)
    }
}

/**
 * Builds History's metrics from board templates and app profiles. [MetricCatalog] holds what the
 * screens pick from, one Thing's metrics and the union of every known template. The tiers and readers
 * take any list, so a template the app does not bundle aggregates the same way once something resolves
 * it. Nothing here names a column. Labels, decimals and scales come from the profile, and family
 * knowledge from the [families].
 */
object Metrics {
    @Volatile
    internal var installed: List<SensorFamily>? = null

    /** The sensor families every catalog applies, in order. None before [install], see [LaunchCheck]. */
    val families: List<SensorFamily> get() = LaunchCheck.installedOr(installed, "Metrics", emptyList())

    /**
     * Makes [families], the app's families, the ones every catalog applies, and builds
     * [MetricCatalog.shared] again under them. Each app calls it once at launch, before any screen reads
     * a metric. Two families that claim one metric of a bundled board are a mistake in the app and fail
     * here ([requireNoClash]). A board the app does not bundle never fails ([leftOut]).
     */
    fun install(families: List<SensorFamily>) {
        requireNoClash(BundledCatalog.templates, families.distinct())
        installed = families.distinct()
        MetricCatalog.shared.rebuild()
    }

    /** The axis floor of [metric]'s health scale, so the guideline stays in view, or null for a neutral metric. */
    fun axisFloorOf(metric: MetricSpec): Float? = metric.healthScale?.axisFloor?.toFloat()

    /** The aggregate the tiers apply to [ds]. A missing aggregate is a mean, an unknown one a point (rule 5). */
    fun rollupOf(ds: Datastream): Aggregate = if (ds.aggregate == null) Aggregate.MEAN else ds.rollup

    /** The quantity [ds] measures ([MetricSpec.property]). */
    internal fun propertyOf(ds: Datastream): String = ds.property?.id ?: ds.name

    /**
     * The metric for [ds] under [profile]. [basis] marks a column with a derived corrected view. The
     * profile's scale for the column becomes its [HealthScale], and a column without one stays neutral.
     * [check] is the stored row check of its sensor.
     */
    fun of(ds: Datastream, profile: AppProfile, basis: Basis? = null, check: MetricCheck? = null): MetricSpec {
        val labels = profile.labelOf(ds)
        val unit = profile.displayUnitOf(ds).orEmpty()
        return MetricSpec(
            id = ds.name,
            column = ds.name,
            label = labels.get(LocalizedText.ENGLISH),
            unit = unit,
            sourceUnit = ds.unit,
            gate = ds.validWhen,
            settleSeconds = ds.settleSeconds,
            aggregate = rollupOf(ds),
            plausibleRange = ds.plausibleRange,
            healthScale = profile.scales[ds.name]?.let { HealthScale.of(it, unit) },
            property = propertyOf(ds),
            basis = basis,
            primary = ds.name == profile.primary,
            labels = labels,
            decimals = profile.decimalsOf(ds),
            auxiliary = ds.role == Role.AUXILIARY_INFORMATION,
            procedure = ds.sensor?.procedure,
            sensorName = profile.sensors[ds.name],
            check = check,
        )
    }

    /**
     * The metrics of [template] under [profile]. The [families]' derived metrics come first, then the
     * profile's primary column, then every other measured (`physicalMeasurement` or
     * `modelResult`) column, in template order, then every
     * `auxiliaryInformation` column that [charts]. A board-derived column counts
     * when the file stores it, and a file without it gives it no values. A template with none of a
     * family's source columns simply gets none of its metrics. Ids are unique, and board data never
     * fails. An id a family declares ([SensorFamily.derivedUnits]) is that family's on every board, so
     * a stored column of that name gets no metric. Of two corrected views of one column the first
     * family's stays ([derivedOn]).
     */
    fun of(
        template: BoardTemplate,
        profile: AppProfile = AppProfile.derive(template),
        families: List<SensorFamily> = this.families,
    ): List<MetricSpec> {
        val gives = derivedOn(template, families)
        val derived = gives.map { (family, metric) -> of(metric, family, template, profile) }.distinctBy { it.id }
        val views = gives.mapNotNullTo(HashSet()) { it.second.viewOf }
        val checks = checksOf(template, families)
        fun checkOf(column: String): MetricCheck? = checks.firstOrNull { column in it.judged }?.let { MetricCheck(it.key, it.notes) }
        val columns = LinkedHashSet<String>()
        profile.primary?.let(columns::add)
        template.datastreams.filter { it.role?.isMeasurement == true }.mapTo(columns) { it.name }
        template.datastreams.filter { it.role == Role.AUXILIARY_INFORMATION && charts(it) }.mapTo(columns) { it.name }
        val stored = (columns - declared(families)).mapNotNull { name -> template.datastream(name)?.let { of(it, profile, if (name in views) Basis.RAW else null, checkOf(name)) } }
        return derived.map { it.copy(check = checkOf(it.column)) } + stored
    }

    /** Every id [families] declare, whatever the board. */
    private fun declared(families: List<SensorFamily>): Set<String> = families.flatMapTo(HashSet()) { it.derivedUnits.keys }

    /** What [family] gives for [template], nothing when it throws. */
    private fun deriveOn(template: BoardTemplate, family: SensorFamily): List<DerivedMetric> =
        familyCall({ "derive of ${family::class.simpleName}" }, emptyList()) { family.derive(template) }

    /**
     * What [family] derives on [template] as it declares it ([SensorFamily.derivedUnits]), from columns
     * the template stores, each id once.
     */
    private fun derivedOf(template: BoardTemplate, family: SensorFamily): List<DerivedMetric> = deriveOn(template, family).filter { metric ->
        val ds = metric.datastream
        ds.unit != null && ds.unit == family.derivedUnits[ds.name] && rollupOf(ds) == Aggregate.MEAN && ds.sourceColumns.all { template.datastream(it) != null }
    }.distinctBy { it.datastream.name }

    /**
     * What each of [families] derives on [template], in their order. A corrected view of a column that an
     * earlier one already corrects is left out, and [leftOut] names it.
     */
    internal fun derivedOn(template: BoardTemplate, families: List<SensorFamily>): List<Pair<SensorFamily, DerivedMetric>> {
        val viewed = HashSet<String>()
        return families.flatMap { family -> derivedOf(template, family).map { family to it } }.filter { (_, metric) -> metric.viewOf?.let(viewed::add) ?: true }
    }

    /**
     * What [families] make of a day of [template] in its signature, sorted. `<id>@<version>` for a metric
     * derived there, and `-<id>` for a stored column that a declared id takes the metric from, whose
     * buckets of before must go.
     */
    internal fun derivedMarks(template: BoardTemplate, families: List<SensorFamily> = this.families): List<String> =
        (derivedOn(template, families).map { (family, metric) -> "${metric.datastream.name}@${family.derivedVersion}" } + declared(families).filter { template.datastream(it) != null }.map { "-$it" }).sorted()

    /**
     * The row checks of [families] on [template]. A check whose key is taken, or that judges a column an
     * earlier check judges, is left out, in the order of [families]. [leftOut] names it.
     */
    internal fun checksOf(template: BoardTemplate, families: List<SensorFamily> = this.families): List<RowCheck> = splitChecks(template, families).first

    /** The row checks that run on [template], and those left out. */
    private fun splitChecks(template: BoardTemplate, families: List<SensorFamily>): Pair<List<RowCheck>, List<RowCheck>> {
        val keys = HashSet<String>()
        val judged = HashSet<String>()
        return families.flatMap { family -> familyCall({ "rowChecks of ${family::class.simpleName}" }, emptyList()) { family.rowChecks(template) } }.partition { check ->
            (check.key !in keys && check.judged.none(judged::contains)).also { kept ->
                if (kept) {
                    keys += check.key
                    judged += check.judged
                }
            }
        }
    }

    /** The ids of the metrics and of the row checks that [template] does not get from [families], empty for a bundled board. */
    data class LeftOut(val metrics: List<String>, val checks: List<String>)

    /**
     * What [families] leave out on [template], for the log and the device card at Developer. A metric is a
     * stored column with a declared id, one its family derives in another way than it declares, or a second
     * corrected view of one column. A row
     * check is one whose key or columns an earlier check has ([checksOf]), so its rules did not run.
     */
    fun leftOut(template: BoardTemplate, families: List<SensorFamily> = this.families): LeftOut {
        val stored = declared(families).filter { template.datastream(it) != null }
        val gives = derivedOn(template, families).groupBy({ it.first }, { it.second.datastream.name })
        val derived = families.flatMap { family -> deriveOn(template, family).map { it.datastream.name } - gives[family].orEmpty().toSet() }
        return LeftOut((stored + derived).distinct(), splitChecks(template, families).second.map { it.id })
    }

    /** Fails when two of [families] declare one id, or when one of [templates] would lose something ([leftOut]). */
    internal fun requireNoClash(templates: List<BoardTemplate>, families: List<SensorFamily>) {
        val repeated = families.flatMap { it.derivedUnits.keys }.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
        require(repeated.isEmpty()) { "two families claim the metric ${repeated.joinToString()}" }
        for (template in templates) {
            val left = leftOut(template, families)
            require(left.metrics.isEmpty() && left.checks.isEmpty()) { "${template.id} loses ${left.metrics + left.checks} to a clash" }
        }
    }

    /** [metric] on [template], sharing the profile unit, scale, decimals and primary flag of the column it is a view of. */
    private fun of(metric: DerivedMetric, family: SensorFamily, template: BoardTemplate, profile: AppProfile): MetricSpec {
        val ds = metric.datastream
        val from = ds.sourceColumns
        val shown = metric.viewOf?.let(template::datastream)?.let { of(it, profile) }
        val labels = SensorNames.label(metric.label, shown?.sensorName)
        return MetricSpec(
            id = ds.name,
            column = from.first(),
            label = labels.get(LocalizedText.ENGLISH),
            labels = labels,
            unit = shown?.unit ?: ds.unit.orEmpty(),
            sourceUnit = ds.unit,
            gate = ds.validWhen,
            settleSeconds = ds.settleSeconds,
            aggregate = rollupOf(ds),
            plausibleRange = ds.plausibleRange,
            healthScale = shown?.healthScale,
            property = shown?.property ?: ds.name,
            basis = if (metric.viewOf != null) Basis.CORRECTED else null,
            formula = metric.formula,
            auxColumn = from.getOrNull(1),
            family = family,
            primary = shown?.primary ?: false,
            decimals = shown?.decimals ?: profile.decimalsOf(ds),
            auxiliary = shown?.auxiliary ?: false,
            procedure = if (shown != null) shown.procedure else ds.sensor?.procedure,
            sensorName = shown?.sensorName,
        )
    }

    /**
     * True for a numeric column whose unit shows a symbol, the auxiliary columns History and Files
     * chart. A code that shows no unit, such as `{code}`, `{boolean}`, `{count}` or `1`, is a state
     * or a tally, not a quantity.
     */
    fun charts(ds: Datastream): Boolean = ds.isNumeric && UcumDisplay.of(ds.unit.orEmpty()).isNotEmpty()

    /**
     * Every metric of [templates] under their derived profiles and [families], each id once,
     * in the order of [templates] and then of each template's metrics, the auxiliary ones last. Where
     * two boards describe one column, the first keeps its unit and aggregate and the plausible ranges
     * join. A board that stores it otherwise gives it no values ([MetricSpec.inTemplate]). Where the boards
     * differ in its health scale or property it has no scale here, and each board brings its own back
     * ([MetricSpec.shownAs]).
     */
    fun catalogOf(templates: List<BoardTemplate>, families: List<SensorFamily> = this.families): List<MetricSpec> =
        merge(templates.map { of(it, families = families) }).sortedBy { it.auxiliary }

    /**
     * [metrics] in the stable order a picker lists them for a Thing of [template]. The metrics
     * [template] defines come first, in its own order, then the rest in the order of [metrics], and the
     * auxiliary ones last. Each metric [template] defines shows as that template names it, with its own
     * label, sensor, health scale and primary flag, since two boards may give one column to different sensors. A null
     * [template] keeps [metrics] and their order, the auxiliary ones last.
     */
    fun pickerOrder(metrics: List<MetricSpec>, template: BoardTemplate?): List<MetricSpec> {
        val own = template?.let { of(it) }.orEmpty().withIndex().associateBy { it.value.id }
        return metrics.map { m -> own[m.id]?.let { m.shownAs(it.value) } ?: m }
            .sortedWith(compareBy<MetricSpec> { it.auxiliary }.thenBy { own[it.id]?.index ?: Int.MAX_VALUE })
    }

    internal fun merge(lists: List<List<MetricSpec>>): List<MetricSpec> {
        val out = LinkedHashMap<String, MetricSpec>()
        for (spec in lists.flatten()) {
            val known = out[spec.id]
            out[spec.id] = when {
                known == null -> spec
                else -> known.copy(
                    plausibleRange = join(known.plausibleRange, spec.plausibleRange),
                    primary = known.primary || spec.primary,
                    label = if (known.labels == null && spec.labels != null) spec.label else known.label,
                    labels = known.labels ?: spec.labels,
                    check = known.check ?: spec.check,
                    healthScale = known.healthScale?.takeIf { it == spec.healthScale && known.property == spec.property },
                    cleanOnSomeBoard = known.keepsClean || spec.keepsClean,
                )
            }
        }
        return out.values.toList()
    }

    private fun join(a: PlausibleRange?, b: PlausibleRange?): PlausibleRange? =
        if (a == null || b == null) a ?: b else PlausibleRange(minOf(a.min, b.min), maxOf(a.max, b.max))

    /**
     * The metric History opens on for [metrics], the first primary stored column, or its corrected
     * view when one exists (#92). When nothing is primary, the first metric with a health scale, else the
     * first one, as [AppProfile.derive] picks a primary. Null for an empty list.
     */
    fun defaultOf(metrics: List<MetricSpec>): MetricSpec? {
        val first = metrics.firstOrNull { it.primary && !it.derived } ?: return metrics.firstOrNull { it.banded } ?: metrics.firstOrNull()
        return metrics.firstOrNull { it.derived && it.sameSource(first) && first.basis == Basis.RAW } ?: first
    }

    /**
     * [metrics] without each raw column whose corrected view is also in [metrics], the two sharing one
     * property and one sensor. Simple shows the corrected value only, and raw only where no view exists.
     */
    fun withoutViewedRaw(metrics: List<MetricSpec>): List<MetricSpec> {
        val views = metrics.filter { it.basis == Basis.CORRECTED }
        return metrics.filterNot { raw -> raw.basis == Basis.RAW && views.any(raw::sameSource) }
    }
}
