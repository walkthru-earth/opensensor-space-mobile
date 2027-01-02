package space.opensensor.archive

/**
 * One verified file in the phone archive, the plain form of Android's `archived_file` row (Room v11)
 * that both phones store behind [ArchiveIndex]. A record exists only after [ArchiveVerifier] passed
 * and the file was renamed into place, so a record is the "is synced" receipt.
 *
 * The index columns (schema v4) are null until the file is indexed, and the estimate columns
 * (schema v6) are set only for files without UTC rows whose boot later got a time anchor.
 */
data class ArchiveRecord(
    val thing: String,
    /** Relative Hive path exactly as the device reported it. */
    val name: String,
    val bytes: Long,
    /** CRC-32 (IEEE) as an unsigned 32-bit value. */
    val crc32: Long,
    /** Lowercase hex SHA-256 of the file. */
    val sha256: String,
    val syncedAtEpochMs: Long,
    /** Bluetooth address, LAN host or fake id of the device the copy came from, or [IMPORTED]. */
    val sourceDevice: String,
    val indexedAtEpochMs: Long? = null,
    /** Why indexing failed, else null. The file stays in the archive either way. */
    val indexError: String? = null,
    val rows: Long? = null,
    val rowGroups: Int? = null,
    val bootId: String? = null,
    /** `telemetry` for thing data. Other purposes (benchmark copies) stay out of history. */
    val purpose: String? = null,
    val utcRows: Long? = null,
    val firstUtcNs: Long? = null,
    val lastUtcNs: Long? = null,
    val firstMonoUs: Long? = null,
    val lastMonoUs: Long? = null,
    val firstSeq: Long? = null,
    val lastSeq: Long? = null,
    val estFirstUtcNs: Long? = null,
    val estLastUtcNs: Long? = null,
    val estAnchorFile: String? = null,
    /** The footer `dictionary.sha256` and `template.sha256`, index columns. History resolves the file's template from them at each derive. */
    val dictionarySha256: String? = null,
    val templateSha256: String? = null,
    /**
     * When an upload status listing first showed this file in the cloud with the same File Item id and
     * checksum, else null. A catch up then skips the cloud copy instead of downloading it again (#273).
     */
    val uploadedAtEpochMs: Long? = null,
) {
    val key: ArchiveKey get() = ArchiveKey(thing, name)

    /** The [FileIdentity] of this copy, null for an older receipt that holds no SHA-256. */
    val identity: FileIdentity? get() = FileIdentity.of(thing, name, sha256)

    /** A cloud copy of this file is known. */
    val isUploaded: Boolean get() = uploadedAtEpochMs != null

    /** Indexed without error, the one test of whether a record's index columns can be read. */
    val isIndexed: Boolean get() = indexedAtEpochMs != null && indexError == null

    /**
     * Never indexed, or reopened for a new index pass, so its index columns are not current yet. A
     * failed index is not waiting, it already has its answer.
     */
    val awaitsIndex: Boolean get() = indexedAtEpochMs == null

    /**
     * The footer names a version this app does not read, so the file stays in the archive and out of
     * History ([OTHER_FORMAT]). No new try can change that, so an app that reads another version reopens
     * these records in a database step.
     */
    val isOtherFormat: Boolean get() = indexError == OTHER_FORMAT

    /**
     * The index pass found no file for this record ([FILE_MISSING]). The recording is missing and not refused, so what
     * was derived from it may be the last copy.
     */
    val isFileMissing: Boolean get() = indexError == FILE_MISSING

    /** Never indexed, or its last try failed in a way a new try can mend, what [ArchiveIndex.unindexed] lists. */
    val needsIndex: Boolean get() = !isIndexed && !isOtherFormat

    /**
     * True when a template change could change what this indexed record resolves to. Its footer names
     * one of [descs], or it names one of [dicts] and its own desc is not one of [pinned], the [pin]s
     * that resolve by desc before and after the change. `ArchivedFileDao.anyIndexedNames` is the same
     * test in SQL.
     */
    fun mayResolveAnew(descs: Set<String>, dicts: Set<String>, pinned: Set<String>): Boolean {
        if (!isIndexed) return false
        if (templateSha256 in descs) return true
        val dict = dictionarySha256 ?: return false
        return dict in dicts && templateSha256?.let { pin(it, dict) } !in pinned
    }

    /** Thing data, the only purpose history reads. */
    val isTelemetry: Boolean get() = purpose == null || purpose == TELEMETRY

    /** The file has real UTC rows. */
    val hasUtc: Boolean get() = (utcRows ?: 0L) > 0L

    /** The file is placed on the timeline by an estimate only. */
    val hasEstimatedUtc: Boolean get() = !hasUtc && estFirstUtcNs != null && estLastUtcNs != null

    /** Indexed thing data with a real or estimated time, so History can place it. */
    val hasHistoryTime: Boolean get() = isIndexed && isTelemetry && (hasUtc || hasEstimatedUtc)

    /** Real or estimated span start and end, whichever the file has. */
    val timelineFirstNs: Long? get() = if (hasUtc) firstUtcNs else estFirstUtcNs
    val timelineLastNs: Long? get() = if (hasUtc) lastUtcNs else estLastUtcNs

    /** The copy matches what the device lists now, so it is synced and need not be read again. */
    fun matches(size: Long, crc32: Long): Boolean = bytes == size && this.crc32 == crc32

    /**
     * An indexed telemetry file on the timeline in `[fromNs, toNs)`, by real UTC or by its estimate. The same
     * predicate as Android's `ArchivedFileDao.withUtcBetween` query, written once for every store.
     */
    fun onTimeline(fromNs: Long, toNs: Long): Boolean {
        if (!isIndexed || !isTelemetry) return false
        // A missing end or start is no time at all, as SQL NULL fails both comparisons. No sentinel
        // stands in for it, so no real value at either edge of Long is read as missing.
        val last = timelineLastNs ?: return false
        val first = timelineFirstNs ?: return false
        return last >= fromNs && first < toNs
    }

    companion object {
        const val TELEMETRY: String = "telemetry"

        /** The [sourceDevice] of a file that a person added by hand, from a zip or alone. It is stored, so it never changes. */
        const val IMPORTED: String = "import"

        /** The [indexError] of a file whose footer version this app does not read. It is stored, so it never changes. */
        const val OTHER_FORMAT: String = "footer version not read by this app"

        /** The [indexError] of a record whose file was gone when the index pass came to it. It is stored, so it never changes. */
        const val FILE_MISSING: String = "file missing from archive"

        /** A footer that resolves by its own [desc] to a template of [dict], as [mayResolveAnew] reads it. */
        fun pin(desc: String, dict: String): String = "$desc:$dict"

        /** The order [ArchiveIndex.timeline] returns, by real or estimated first time, unplaced last. */
        val TIMELINE_ORDER: Comparator<ArchiveRecord> = compareBy(nullsLast()) { it.timelineFirstNs }
    }
}
