package space.opensensor.data.history

/**
 * The identity of one logged row, used to drop the copy that a FLUSH file or a second sync of the same
 * window puts in another file. The tiers ([Aggregator]), the day chart and the derived daily file all
 * de-duplicate with this one key, so their row counts agree (docs/history-pipeline.md).
 *
 * The key is the `boot_id` and the `sequence` of the row, inside one Thing (firmware decision 0008). A
 * row that lacks either has no key and is never a repeat, so [RowKeys] always keeps it. Without that rule
 * every file with no `boot_id` would share one boot, and rows of different boots with equal sequence
 * numbers would be dropped. Time is never part of the key, a clock correction can give two rows one time.
 *
 * [RowKeys] stores the same two fields in primitive arrays, this class names the identity for tests
 * and docs.
 */
data class RowKey(val boot: Long, val sequence: Long) {
    companion object {
        /** The key of a row, null when it has no [boot] or no [sequence]. */
        fun of(boot: Long?, sequence: Long?): RowKey? = if (boot != null && sequence != null) RowKey(boot, sequence) else null

        /** The 64-bit hash [RowKeys] probes with. Equal keys hash equally, unequal keys may collide. */
        fun hash(boot: Long, sequence: Long): Long = mix(mix(boot + GOLDEN) xor sequence)

        private const val GOLDEN = -0x61c8864680b583ebL

        // The 64-bit finaliser of MurmurHash3.
        private fun mix(x: Long): Long {
            var z = x
            z = (z xor (z ushr 33)) * -0xae502812aa7333L
            z = (z xor (z ushr 33)) * -0x3b314601e57a13adL
            return z xor (z ushr 33)
        }
    }
}

/**
 * The rows seen so far in one pass. [firstSight] is true once per [RowKey], and always for a row without
 * one. An open-addressing set of 64-bit hashes with the key fields in parallel `LongArray`s, so a row
 * costs no object. A hash match is confirmed field by field, a collision of two different rows keeps both.
 */
class RowKeys internal constructor(private val hasher: (Long, Long) -> Long) {
    constructor() : this(RowKey::hash)

    private var hashes = LongArray(INITIAL)
    private var boots = LongArray(INITIAL)
    private var sequences = LongArray(INITIAL)
    private var used = BooleanArray(INITIAL)
    private var mask = INITIAL - 1

    /** Keys the arrays have room for. */
    internal val capacity: Int get() = hashes.size

    /** Distinct keys held. */
    var size: Int = 0
        private set

    /** False only when a row of the same [boot] and [sequence] was seen before. A null in either is always a first sight. */
    fun firstSight(boot: Long?, sequence: Long?): Boolean = if (boot != null && sequence != null) firstSight(boot, sequence) else true

    /** The unboxed form for row [i] of a file's columns, null for a column the file lacks. */
    internal fun firstSight(boot: LongColumn?, sequence: LongColumn?, i: Int): Boolean =
        if (boot != null && sequence != null && boot.has(i) && sequence.has(i)) firstSight(boot.values[i], sequence.values[i]) else true

    /** The unboxed form of [firstSight] for callers that read the columns as primitive arrays. */
    fun firstSight(boot: Long, sequence: Long): Boolean {
        val h = hasher(boot, sequence)
        var i = slot(h)
        while (used[i]) {
            if (hashes[i] == h && sequences[i] == sequence && boots[i] == boot) return false
            i = (i + 1) and mask
        }
        hashes[i] = h
        boots[i] = boot
        sequences[i] = sequence
        used[i] = true
        if (++size * 4 > hashes.size * 3) grow()
        return true
    }

    /** Forgets every key and frees their arrays. */
    fun clear() {
        hashes = LongArray(INITIAL)
        boots = LongArray(INITIAL)
        sequences = LongArray(INITIAL)
        used = BooleanArray(INITIAL)
        mask = INITIAL - 1
        size = 0
    }

    private fun slot(h: Long): Int = (h xor (h ushr 32)).toInt() and mask

    private fun grow() {
        val oldHashes = hashes
        val oldBoots = boots
        val oldSequences = sequences
        val oldUsed = used
        val capacity = oldHashes.size * 2
        hashes = LongArray(capacity)
        boots = LongArray(capacity)
        sequences = LongArray(capacity)
        used = BooleanArray(capacity)
        mask = capacity - 1
        for (j in oldHashes.indices) {
            if (!oldUsed[j]) continue
            var i = slot(oldHashes[j])
            while (used[i]) i = (i + 1) and mask
            hashes[i] = oldHashes[j]
            boots[i] = oldBoots[j]
            sequences[i] = oldSequences[j]
            used[i] = true
        }
    }

    private companion object {
        const val INITIAL = 64
    }
}
