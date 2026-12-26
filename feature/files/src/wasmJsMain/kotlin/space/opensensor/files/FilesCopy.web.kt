package space.opensensor.files

import space.opensensor.files.resources.Res
import space.opensensor.files.resources.web_file_kept
import space.opensensor.files.resources.web_files_empty_body
import space.opensensor.files.resources.web_fm_failed_archive_safe
import space.opensensor.files.resources.web_fm_failed_missing
import space.opensensor.files.resources.web_fm_failed_unreadable

/** A browser holds copies its user added. Its words are in this source set's own catalogue. */
internal actual val filesCopy: FilesCopy = FilesCopy(
    emptyBody = Res.string.web_files_empty_body,
    kept = Res.string.web_file_kept,
    failedMissing = Res.string.web_fm_failed_missing,
    failedUnreadable = Res.string.web_fm_failed_unreadable,
    failedArchiveSafe = Res.string.web_fm_failed_archive_safe,
)
