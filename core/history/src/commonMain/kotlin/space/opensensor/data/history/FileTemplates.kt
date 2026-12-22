package space.opensensor.data.history

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import space.opensensor.archive.ArchiveRecord
import space.opensensor.model.BoardTemplate
import space.opensensor.model.BundledCatalog
import space.opensensor.model.TemplateIndex

/**
 * What one file's `opensensor` footer says about how to read it. [template] is the board template its
 * `template.sha256` or `dictionary.sha256` names, or null when nothing resolves them, and the file then
 * has no metric values. [sampleIntervalMs] is the footer `acquisition.sample_interval_ms`, else the
 * template default, else 0 for unknown (rules 12 and 23, the footer wins and nothing assumes 10 s).
 * [footer] is null for a file without a footer History can trust.
 */
data class FileTemplate(val template: BoardTemplate?, val sampleIntervalMs: Long, val footer: OpenSensorFooter? = null) {
    /** Each of [metrics] as this file's template defines it, null where the file cannot give it values. */
    fun bind(metrics: List<MetricSpec>): List<MetricSpec?> {
        val t = template ?: return metrics.map { null }
        return metrics.map { it.inTemplate(t) }
    }
}

/**
 * Resolves a file's board template from its footer. The app reads [SERVED], the templates boards
 * served and then the bundled ones. Tests pass [BUNDLED] or their own.
 */
fun interface FileTemplates {
    /**
     * The template whose exact bytes hash to [desc] (footer `template.sha256`), or null when none is known.
     * Only a footer without a desc resolves by [dict] (footer `dictionary.sha256`). The rule is
     * [TemplateIndex.resolve], the same one LIVE uses.
     */
    fun template(dict: String?, desc: String?): BoardTemplate?

    /**
     * The templates held beside the bundled ones, emitted whenever [template] may answer differently, so
     * History derives again. Empty and unchanging when only bundled templates resolve.
     */
    val changes: StateFlow<List<BoardTemplate>> get() = UNCHANGING

    /**
     * The metrics a file these templates resolve is aggregated with, every metric of the templates they
     * know ([MetricCatalog.union]). A file whose template lacks one gives it no values.
     */
    val metrics: List<MetricSpec> get() = MetricCatalog.shared.union.value

    /**
     * Which template [record]'s footer digests resolve to now, its full desc or `dict:<dict>` for a
     * bundled one without, else null. Part of every day signature, so a template that starts or stops
     * resolving rebuilds exactly the days of its files.
     */
    fun digestOf(record: ArchiveRecord): String? = template(record.dictionarySha256, record.templateSha256)?.let { it.key.desc ?: "dict:${it.dict}" }

    /**
     * These templates as they resolve with [held] in place of the served ones, so [TemplateRederive] can
     * compare what a file resolved to before and after a change. Itself when only bundled templates resolve.
     */
    fun at(held: List<BoardTemplate>): FileTemplates = this

    /**
     * The [ArchiveRecord.pin]s of the templates a footer resolves to by its own desc with [held] in place
     * of the served ones, so [TemplateRederive] skips the files a change of their dict leaves as they
     * are. Empty, which skips none, when only bundled templates resolve.
     */
    fun pinned(held: List<BoardTemplate>): Set<String> = emptySet()

    /** The template the newest of [records] that resolves one names, or null when none does. */
    fun newestOf(records: List<ArchiveRecord>): BoardTemplate? =
        newestUsed(records.map { TemplateUse(it.dictionarySha256, it.templateSha256, it.lastUtcNs, it.syncedAtEpochMs) })

    /** [newestOf] over [uses], for a caller that reads only the digests of a thing's files. */
    fun newestUsed(uses: List<TemplateUse>): BoardTemplate? =
        uses.sortedWith(compareByDescending<TemplateUse> { it.lastUtcNs ?: Long.MIN_VALUE }.thenByDescending { it.syncedAtEpochMs })
            .firstNotNullOfOrNull { template(it.dictionarySha256, it.templateSha256) }

    /** The [FileTemplate] of a raw file with Parquet [keyValues], from its `opensensor` footer. */
    fun of(keyValues: Map<String, String>): FileTemplate = of(OpenSensorFooter.of(keyValues))

    /** The [FileTemplate] of a derived day file with Parquet [keyValues], from its app-private [AppDay] entry. */
    fun ofDay(keyValues: Map<String, String>): FileTemplate = of(AppDay.of(keyValues)?.asFooter())

    /** The [FileTemplate] that [footer] names. */
    fun of(footer: OpenSensorFooter?): FileTemplate {
        val template = template(footer?.dictionarySha256, footer?.templateSha256)
        val fallback = template?.defaultSampleIntervalS?.takeIf { it > 0 && it.isFinite() }?.let { (it * MS_PER_S).toLong() }
        return FileTemplate(template, footer?.sampleIntervalMs ?: fallback ?: 0L, footer)
    }

    companion object {
        private const val MS_PER_S = 1000.0

        private val UNCHANGING: StateFlow<List<BoardTemplate>> = MutableStateFlow(emptyList())

        /**
         * The bundled templates, by [TemplateIndex.resolve]. A file no bundled template resolves keeps its
         * rows and has no metrics.
         */
        val BUNDLED: FileTemplates = FileTemplates { dict, desc -> BundledCatalog.resolve(dict, desc) }

        /** [over] the app's [ServedTemplates.shared]. */
        val SERVED: FileTemplates = over(ServedTemplates.shared)

        /**
         * The templates in [served], as boards served them over `GET_DESCRIPTOR` (#191), then the bundled
         * ones, by [TemplateIndex.resolve]. [served] is read at each call, so a file synced before its
         * board served the template its desc names binds its metrics at the next derive. Its [changes]
         * are [served]'s, so a template a board serves or the cache loads derives History again, and its
         * [metrics] are [served]'s catalog, so that template's columns aggregate too.
         */
        fun over(served: ServedTemplates): FileTemplates = object : FileTemplates {
            override val changes: StateFlow<List<BoardTemplate>> get() = served.all

            override val metrics: List<MetricSpec> get() = served.catalog.union.value

            override fun template(dict: String?, desc: String?): BoardTemplate? = BundledCatalog.resolve(dict, desc, served.all.value)

            override fun at(held: List<BoardTemplate>): FileTemplates = FileTemplates { dict, desc -> BundledCatalog.resolve(dict, desc, held) }

            override fun pinned(held: List<BoardTemplate>): Set<String> =
                (held + BundledCatalog.templates).mapNotNullTo(HashSet()) { t -> t.key.desc?.let { ArchiveRecord.pin(it, t.dict) } }
        }
    }
}

/** The footer digests of a file or of a group of files, with its newest row and sync. */
data class TemplateUse(val dictionarySha256: String?, val templateSha256: String?, val lastUtcNs: Long?, val syncedAtEpochMs: Long)
