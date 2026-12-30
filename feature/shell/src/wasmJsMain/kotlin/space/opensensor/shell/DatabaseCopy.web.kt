package space.opensensor.shell

import space.opensensor.shell.resources.Res
import space.opensensor.shell.resources.web_database_full_body
import space.opensensor.shell.resources.web_database_full_title
import space.opensensor.shell.resources.web_database_other_body
import space.opensensor.shell.resources.web_database_safe
import space.opensensor.strings.resources.database_web_newer_body
import space.opensensor.strings.resources.database_web_other_title
import space.opensensor.strings.resources.Res as SharedRes

/** The words for files a browser holds, in this source set's own catalogue. */
internal actual val databaseCopy: DatabaseCopy = DatabaseCopy(
    fullTitle = Res.string.web_database_full_title,
    fullBody = Res.string.web_database_full_body,
    newerBody = SharedRes.string.database_web_newer_body,
    otherTitle = SharedRes.string.database_web_other_title,
    otherBody = Res.string.web_database_other_body,
    safe = Res.string.web_database_safe,
)
