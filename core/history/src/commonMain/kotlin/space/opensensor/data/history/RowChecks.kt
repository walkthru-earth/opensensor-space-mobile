package space.opensensor.data.history

import space.opensensor.archive.ArchiveRecord
import space.opensensor.model.BoardTemplate
import space.opensensor.model.RowCheck

/** How a metric reads the [RowCheck] of its sensor, the check's [RowCheck.key] and its [RowCheck.notes] bits. */
data class MetricCheck(val key: String, val notes: Int = 0)

/**
 * Which family [RowCheck]s run on the rows of a template (#91), one per sensor that has rules. The daily
 * builder stores the flags of each in its own [flagsColumn] of the day file, beside the raw columns, and
 * rolls them into the [flagsId] and [cleanId] tier companions. The check ids of a source are part of its
 * day signature ([DeriveSignature.sourceLine]), so a rule change rebuilds exactly the checked days and
 * nothing else.
 */
fun interface RowChecks {
    /** The checks of [template]'s rows, each with its own key. Empty when none applies or the template is unknown. */
    fun of(template: BoardTemplate?): List<RowCheck>

    /** The checks of [file]'s rows under the template [templates] resolves for it before it opens. */
    fun of(file: ArchiveRecord, templates: FileTemplates): List<RowCheck> = of(templates.template(file.dictionarySha256, file.templateSha256))

    companion object {
        /** No check. The golden comparisons with the builders that predate the checks use it. */
        val NONE: RowChecks = RowChecks { emptyList() }

        /** The installed families' checks ([Metrics.providers]), one per key. [Metrics.install] refuses two families with one key. */
        val INSTALLED: RowChecks = RowChecks { t -> t?.let { Metrics.providers.flatMap { p -> p.rowChecks(it) }.distinctBy { c -> c.key } }.orEmpty() }

        /**
         * The nullable INT32 day file column of each row's flags from the check without a key. Null for a
         * row it did not read, 0 for a row no rule found anything on. See [flagsColumn].
         */
        const val FLAGS_COLUMN = "qc_flags"

        /** The day file metadata key that lists the [RowCheck.id]s of its [FLAGS_COLUMN], comma separated. */
        const val CHECKS_KEY = "qc_checks"

        /**
         * The day file metadata key that lists the stored columns its [FLAGS_COLUMN] speaks for
         * ([RowCheck.judged]), comma separated and sorted. A flag says nothing about any other column.
         */
        const val JUDGED_KEY = "qc_columns"

        /** The [FLAGS_COLUMN] of the check with [key], `qc_flags_sen63c` for one. */
        fun flagsColumn(key: String): String = named(FLAGS_COLUMN, key)

        /** The [CHECKS_KEY] of the check with [key]. */
        fun checksKey(key: String): String = named(CHECKS_KEY, key)

        /** The [JUDGED_KEY] of the check with [key]. */
        fun judgedKey(key: String): String = named(JUDGED_KEY, key)

        /** True when the flags of check [key] in a day file with [keyValues] speak for [column]. */
        fun judges(keyValues: Map<String, String>, key: String, column: String): Boolean = keyValues[judgedKey(key)]?.split(',')?.contains(column) == true

        /**
         * The tier id of a bucket's flagged rows, of the check without a key. Its valid rows are the rows
         * with any flag, a note included, and its mean, min and max the OR of their flags. A bucket with
         * no such row has none. See [flagsId].
         */
        const val FLAGS_ID = "~qc"

        /** The [FLAGS_ID] of the check with [key]. */
        fun flagsId(key: String): String = named(FLAGS_ID, key)

        /**
         * The tier id of [metricId] over the bucket's rows no flag left out, for a metric with a
         * health scale and a mean rollup whose sensor a check judges. Present only where a flag took a
         * value of the metric. Its min and max equal its mean, and its mean is 0 when no valid row is left ([TierBucket.validRows] 0).
         */
        fun cleanId(metricId: String): String = "$metricId$CLEAN_SUFFIX"

        private const val CLEAN_SUFFIX = "~clean"

        private fun named(name: String, key: String): String = if (key.isEmpty()) name else "${name}_$key"
    }
}
