package space.opensensor.imports

import space.opensensor.archive.ArchiveKey

/** Why a chosen file, or a file inside a chosen zip, was not added. Each one has its own words on the screen. */
enum class NotAddedReason {
    /** The zip is compressed or locked, so its files cannot be read here. Unzipped first, they can. */
    ZIP_COMPRESSED,

    /** The zip is cut short or contradicts itself, as after a download that stopped. */
    ZIP_DAMAGED,

    /** The zip holds more files than one import takes. */
    ZIP_TOO_LARGE,

    /** The zip holds no recording at all. */
    ZIP_EMPTY,

    /** A daily file, which the app derives from the recordings and never takes as one. */
    DAILY_EXPORT,

    /** Neither a zip nor a Parquet file, such as the description a board writes beside a recording. */
    NOT_A_RECORDING,

    /** A Parquet file that does not say which sensor wrote it. */
    NO_SENSOR,

    /** The folder or the name says another sensor than the file itself. */
    OTHER_SENSOR,

    /** A recording in an old format the app no longer reads, by its name or by the version of its footer. */
    OLD_NAME,

    /** A single file whose name does not say its place, and the file cannot say it alone. */
    NAME_UNKNOWN,

    /** The first row was measured at another time than the name or the path says, or the rows lie days apart. */
    OTHER_TIME,

    /** The first row has no time, so nothing proves the place under a day. */
    NO_TIME,

    /** Its bytes fail a check or do not decode. */
    DAMAGED,

    /** Larger than any recording of a board, as a file ([ArchiveImporter.MAX_FILE_BYTES]) or once it is decoded. */
    TOO_LARGE,

    /** A different file is already here under that sensor and name. It was kept. */
    CONFLICT,

    /** The person removed this file from the archive earlier. */
    REMOVED,

    /** The platform could not read the chosen file, for example because it changed or was moved. */
    UNREADABLE,

    /** Files of this sensor arrive over another way right now. */
    BUSY,

    /** The storage is full. */
    NO_SPACE,

    /** The storage failed in another way. */
    STORAGE,
}

/** One file that was not added. [source] is the chosen file and [path] the name inside it when it is a zip. */
data class NotAdded(val source: String, val path: String?, val reason: NotAddedReason)

/**
 * What one import did. Every chosen file and every file of a chosen zip is counted in exactly one of the three
 * lists, except what the operating system adds (`__MACOSX`, `.DS_Store`), which is in none. A zip that is
 * refused as a whole counts as one file.
 */
data class ImportResult(
    /** Checked, stored and indexed now. */
    val added: List<ArchiveKey>,
    /** Already here with the same bytes, or chosen twice. */
    val alreadyHere: List<ArchiveKey>,
    val notAdded: List<NotAdded>,
)

/** How far an import is. [CHECKING] counts the chosen files, [ADDING] the recordings found in them. */
data class ImportProgress(val step: Step, val done: Int, val total: Int) {
    enum class Step { CHECKING, ADDING }
}
