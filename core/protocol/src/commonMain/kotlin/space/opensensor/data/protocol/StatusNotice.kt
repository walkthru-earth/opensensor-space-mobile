package space.opensensor.data.protocol

/**
 * One notice bit of STATUS `nt` (firmware decision record 0005, `docs/shared/ble-sync-protocol.md`).
 * [bit] is the bit position, fixed and never reused. Priority is not bit order, see [StatusNotices.PRIORITY].
 * A bit the app does not know is ignored.
 */
enum class StatusNotice(val bit: Int) {
    /** Nothing is recorded until the setup wizard finishes. */
    SETUP_NEEDED(0),

    /** Rows reach no file (a card or flash fault). */
    STORAGE_STOPPED(1),

    /** No UTC anchor yet, rows wait in RAM. */
    TIME_NEEDED(2),

    /** Still no UTC, the oldest waiting rows drop. Rises only beside [TIME_NEEDED]. */
    HOLD_FULL(3),

    /** New rows go to the internal flash because the card cannot take them. Rows are still saved, not a fault. */
    FLASH_FALLBACK(4),

    /** A critical battery on no external power, nothing is recorded until it recovers. */
    BATTERY_LOW(5),

    /**
     * The uploader stopped and waits for the owner to fix its target (firmware #144). Every row is still
     * on the card, so it is not a fault. The lowest priority.
     */
    UPLOAD_STOPPED(6),
    ;

    /** True when this notice says rows are not being saved as they should. [FLASH_FALLBACK] and [UPLOAD_STOPPED] are not. */
    val isFault: Boolean get() = this != FLASH_FALLBACK && this != UPLOAD_STOPPED
}

/** Reads the STATUS `nt` u16. The same order as the firmware `notice::kAll`, so the phone shows what the board screen shows. */
object StatusNotices {
    /** Highest first. Bit 5, 0, 1, 3, 2, 4, 6. */
    val PRIORITY: List<StatusNotice> = listOf(
        StatusNotice.BATTERY_LOW,
        StatusNotice.SETUP_NEEDED,
        StatusNotice.STORAGE_STOPPED,
        StatusNotice.HOLD_FULL,
        StatusNotice.TIME_NEEDED,
        StatusNotice.FLASH_FALLBACK,
        StatusNotice.UPLOAD_STOPPED,
    )

    /** Every raised notice the app knows, highest priority first. Null (older firmware) and 0 give an empty list. */
    fun raised(bits: Int?): List<StatusNotice> {
        if (bits == null || bits == 0) return emptyList()
        return PRIORITY.filter { (bits shr it.bit) and 1 == 1 }
    }

    /** True when [bits] raises a notice this app does not know, from a later firmware. */
    fun hasUnknown(bits: Int): Boolean = StatusNotice.entries.fold(bits) { left, notice -> left and (1 shl notice.bit).inv() } != 0

    /** The raised notice with the highest priority, or null when none the app knows is raised. */
    fun top(bits: Int?): StatusNotice? = raised(bits).firstOrNull()
}
