package space.opensensor.history

import org.jetbrains.compose.resources.StringResource
import space.opensensor.history.resources.Res
import space.opensensor.history.resources.history_archive
import space.opensensor.history.resources.history_never_connected
import space.opensensor.history.resources.info_history_track1

/** The lines of History that name the phone or its link to a sensor. The web app has its own. */
internal class HistoryCopy(
    val archive: StringResource,
    /** Shown while no Thing is known. */
    val noThing: StringResource,
    val trackSource: StringResource,
)

/** The words of both phone apps. */
internal val PhoneHistoryCopy: HistoryCopy = HistoryCopy(
    archive = Res.string.history_archive,
    noThing = Res.string.history_never_connected,
    trackSource = Res.string.info_history_track1,
)

internal expect val historyCopy: HistoryCopy
