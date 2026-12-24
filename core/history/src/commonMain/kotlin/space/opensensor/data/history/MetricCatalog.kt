package space.opensensor.data.history

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import space.opensensor.archive.ArchiveIndex
import space.opensensor.model.BoardTemplate
import space.opensensor.model.BundledCatalog
import space.opensensor.model.Thing

/**
 * The metrics the app knows. [of] gives one Thing's metrics from its resolved template, the rule LIVE
 * and History share. [union] is every metric of the bundled templates and of each template [adopt]ed
 * since, for the screens and tiers that span Things (Stations, Files, the tiers). A served or href
 * template joins it through [ServedTemplates.add]. It only grows, so a metric never leaves while a file
 * of its template is indexed. Where two templates describe one column, the first keeps its unit and
 * aggregate ([Metrics.catalogOf]).
 */
class MetricCatalog(bundled: List<BoardTemplate> = BundledCatalog.templates) {
    private val templates = MutableStateFlow(bundled)
    private val _union = MutableStateFlow(build(bundled))
    private val readable = _union.asStateFlow()

    /** Every metric of the templates known so far, each id once, in picker order. Reading [Metrics.families] checks the launch. */
    val union: StateFlow<List<MetricSpec>> get() = readable.also { Metrics.families }

    /** Adds [template]'s metrics to [union]. A template already held changes nothing. */
    fun adopt(template: BoardTemplate) {
        val held = templates.value
        if (held.any { it.key == template.key }) return
        templates.value = held + template
        rebuild()
        // Once per template and process. Only ids of the app's own families and the dictionary prefix.
        val left = Metrics.leftOut(template, Metrics.installed.orEmpty())
        if (left.metrics.isNotEmpty() || left.checks.isNotEmpty()) println("board ${template.dict.take(12)} left out metrics ${left.metrics} checks ${left.checks}")
    }

    /** Builds [union] again under the installed families ([Metrics.install]). */
    fun rebuild() {
        _union.value = build(templates.value)
    }

    /** Without the launch check, since a catalog may be made before the launch and is built again by it. */
    private fun build(templates: List<BoardTemplate>) = Metrics.catalogOf(templates, Metrics.installed.orEmpty())

    /** The [union] metric of [id], or null when no known template has it. */
    fun byId(id: String): MetricSpec? = union.value.firstOrNull { it.id == id }

    /**
     * [spec] as the tiers hold it for a thing of [template], the [union] metric of its id bound to that
     * template ([MetricSpec.inTemplate]) and shown with [spec]'s own label,
     * sensor and health scale, the spec the tiers aggregate each file of that template with.
     * Null when [template] stores the column in another unit or rolls it up another way, since its files
     * then add no buckets under that id. [spec] itself when the union has no metric of its id, and the
     * tiers then hold no buckets for it, so a reader gets an empty series rather than a wrong one.
     */
    fun tiered(spec: MetricSpec, template: BoardTemplate): MetricSpec? {
        val kept = byId(spec.id) ?: return spec
        return kept.inTemplate(template)?.shownAs(spec)
    }

    /**
     * The [union], given again whenever [templates] may resolve a file otherwise. A template that comes
     * after its file can leave the union equal, so a flow that shows metrics by a file's board reads this.
     */
    fun unionOver(templates: FileTemplates): Flow<List<MetricSpec>> = combine(union, templates.changes) { metrics, _ -> metrics }

    /**
     * The [union] as one [thing]'s own board shows it ([Metrics.pickerOrder] for the template its newest
     * file in [index] names), read again as files and templates arrive. So a list of many Things names each value by
     * the sensor of its Thing, not by the first board that has the column.
     */
    fun observe(thing: String, index: ArchiveIndex, templates: FileTemplates = FileTemplates.SERVED): Flow<List<MetricSpec>> =
        combine(index.observeThing(thing), unionOver(templates)) { records, metrics -> templates.newestOf(records) to metrics }
            .distinctUntilChanged()
            .map { (template, metrics) -> Metrics.pickerOrder(metrics, template) }

    companion object {
        /** The app's one catalog, shared by Android and iOS, grown by [ServedTemplates.shared]. */
        val shared = MetricCatalog()

        /** The metrics of [thing], from its template and profile, with the installed derived metrics. */
        fun of(thing: Thing): List<MetricSpec> = Metrics.of(thing.template, thing.profile)
    }
}
