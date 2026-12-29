package space.opensensor.shell

import org.jetbrains.compose.resources.StringResource
import space.opensensor.strings.resources.Res
import space.opensensor.strings.resources.database_full_body
import space.opensensor.strings.resources.database_full_title
import space.opensensor.strings.resources.database_newer_body
import space.opensensor.strings.resources.database_other_body
import space.opensensor.strings.resources.database_other_title
import space.opensensor.strings.resources.database_safe

/** The lines of [DatabaseProblemScreen] that speak of the phone or of the installed app. The web app has its own. */
internal class DatabaseCopy(
    val fullTitle: StringResource,
    val fullBody: StringResource,
    val newerBody: StringResource,
    val otherTitle: StringResource,
    val otherBody: StringResource,
    val safe: StringResource,
)

/** The words of both phone apps. */
internal val PhoneDatabaseCopy: DatabaseCopy = DatabaseCopy(
    fullTitle = Res.string.database_full_title,
    fullBody = Res.string.database_full_body,
    newerBody = Res.string.database_newer_body,
    otherTitle = Res.string.database_other_title,
    otherBody = Res.string.database_other_body,
    safe = Res.string.database_safe,
)

internal expect val databaseCopy: DatabaseCopy
