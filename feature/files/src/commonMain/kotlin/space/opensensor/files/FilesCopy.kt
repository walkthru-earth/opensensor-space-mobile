package space.opensensor.files

import org.jetbrains.compose.resources.StringResource
import space.opensensor.files.resources.Res
import space.opensensor.files.resources.file_synced
import space.opensensor.files.resources.files_empty_body
import space.opensensor.files.resources.fm_failed_archive_safe
import space.opensensor.files.resources.fm_failed_missing
import space.opensensor.files.resources.fm_failed_unreadable

/** The lines of Files that name the phone or its sync. The web app has its own. */
internal class FilesCopy(
    val emptyBody: StringResource,
    /** The state of a file that is here and checked. */
    val kept: StringResource,
    val failedMissing: StringResource,
    val failedUnreadable: StringResource,
    val failedArchiveSafe: StringResource,
)

/** The words of both phone apps. */
internal val PhoneFilesCopy: FilesCopy = FilesCopy(
    emptyBody = Res.string.files_empty_body,
    kept = Res.string.file_synced,
    failedMissing = Res.string.fm_failed_missing,
    failedUnreadable = Res.string.fm_failed_unreadable,
    failedArchiveSafe = Res.string.fm_failed_archive_safe,
)

internal expect val filesCopy: FilesCopy
