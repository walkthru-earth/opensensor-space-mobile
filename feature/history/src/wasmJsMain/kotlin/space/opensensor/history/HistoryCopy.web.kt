package space.opensensor.history

import space.opensensor.history.resources.Res
import space.opensensor.history.resources.web_history_archive
import space.opensensor.history.resources.web_history_no_thing
import space.opensensor.history.resources.web_info_history_track1

/** The words for files a browser holds, in this source set's own catalogue. */
internal actual val historyCopy: HistoryCopy = HistoryCopy(
    archive = Res.string.web_history_archive,
    noThing = Res.string.web_history_no_thing,
    trackSource = Res.string.web_info_history_track1,
)
