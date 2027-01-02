package space.opensensor.web

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import space.opensensor.data.local.database.DatabaseEra
import space.opensensor.data.local.database.DeleteResult
import space.opensensor.designsystem.BodyText
import space.opensensor.designsystem.CardGap
import space.opensensor.designsystem.FitText
import space.opensensor.designsystem.InfoNote
import space.opensensor.designsystem.OutlinePillButton
import space.opensensor.designsystem.PageWidth
import space.opensensor.designsystem.Peacock
import space.opensensor.designsystem.PeacockExpression
import space.opensensor.designsystem.PillButton
import space.opensensor.designsystem.ScreenPadding
import space.opensensor.designsystem.SectionCard
import space.opensensor.designsystem.ThingTopBar
import space.opensensor.designsystem.drawnParts
import space.opensensor.designsystem.headingSemantics
import space.opensensor.designsystem.readsPlain
import space.opensensor.files.filesTitle
import space.opensensor.history.historyTitle
import space.opensensor.history.sensorLabel
import space.opensensor.imports.ImportProgress
import space.opensensor.imports.ImportResult
import space.opensensor.imports.ImportSource
import space.opensensor.imports.NotAddedReason
import space.opensensor.storage.askToKeepStorage
import space.opensensor.storage.isStorageKept
import space.opensensor.strings.resources.action_back
import space.opensensor.strings.resources.action_cancel
import space.opensensor.strings.resources.action_try_again
import space.opensensor.strings.resources.database_web_newer_body
import space.opensensor.strings.resources.database_web_other_title
import space.opensensor.strings.resources.sensor_unnamed
import space.opensensor.web.resources.Res
import space.opensensor.web.resources.web_add_adding
import space.opensensor.web.resources.web_add_already
import space.opensensor.web.resources.web_add_body
import space.opensensor.web.resources.web_add_checking
import space.opensensor.web.resources.web_add_choose
import space.opensensor.web.resources.web_add_done
import space.opensensor.web.resources.web_add_drop
import space.opensensor.web.resources.web_add_failed
import space.opensensor.web.resources.web_add_left_out
import space.opensensor.web.resources.web_add_more
import space.opensensor.web.resources.web_add_not_started
import space.opensensor.web.resources.web_add_stop
import space.opensensor.web.resources.web_add_stopped
import space.opensensor.web.resources.web_add_title
import space.opensensor.web.resources.web_add_unfinished
import space.opensensor.web.resources.web_delete
import space.opensensor.web.resources.web_delete_all
import space.opensensor.web.resources.web_delete_all_body
import space.opensensor.web.resources.web_delete_all_title
import space.opensensor.web.resources.web_delete_body
import space.opensensor.web.resources.web_delete_of
import space.opensensor.web.resources.web_delete_one_title
import space.opensensor.web.resources.web_delete_title
import space.opensensor.web.resources.web_deleting
import space.opensensor.web.resources.web_door_delete
import space.opensensor.web.resources.web_door_full
import space.opensensor.web.resources.web_door_in_use
import space.opensensor.web.resources.web_door_in_use_body
import space.opensensor.web.resources.web_door_not_loaded
import space.opensensor.web.resources.web_door_opening
import space.opensensor.web.resources.web_door_other
import space.opensensor.web.resources.web_door_refused
import space.opensensor.web.resources.web_door_reload
import space.opensensor.web.resources.web_door_unfinished
import space.opensensor.web.resources.web_here
import space.opensensor.web.resources.web_here_count
import space.opensensor.web.resources.web_keep_agreed
import space.opensensor.web.resources.web_keep_ask
import space.opensensor.web.resources.web_keep_body
import space.opensensor.web.resources.web_keep_refused
import space.opensensor.web.resources.web_my_files
import space.opensensor.web.resources.web_not_busy
import space.opensensor.web.resources.web_not_conflict
import space.opensensor.web.resources.web_not_daily
import space.opensensor.web.resources.web_not_damaged
import space.opensensor.web.resources.web_not_name
import space.opensensor.web.resources.web_not_no_sensor
import space.opensensor.web.resources.web_not_no_space
import space.opensensor.web.resources.web_not_no_time
import space.opensensor.web.resources.web_not_old_name
import space.opensensor.web.resources.web_not_other_sensor
import space.opensensor.web.resources.web_not_other_time
import space.opensensor.web.resources.web_not_recording
import space.opensensor.web.resources.web_not_removed
import space.opensensor.web.resources.web_not_storage
import space.opensensor.web.resources.web_not_too_large
import space.opensensor.web.resources.web_not_unreadable
import space.opensensor.web.resources.web_not_zip_compressed
import space.opensensor.web.resources.web_not_zip_damaged
import space.opensensor.web.resources.web_not_zip_empty
import space.opensensor.web.resources.web_not_zip_large
import space.opensensor.web.resources.web_phone_only
import space.opensensor.web.resources.web_phone_step1
import space.opensensor.web.resources.web_phone_step2
import space.opensensor.web.resources.web_phone_step3
import space.opensensor.web.resources.web_phone_title
import space.opensensor.web.resources.web_recordings
import space.opensensor.strings.resources.Res as SharedRes

/** The names shown under one reason. A zip can hold thousands. */
private const val NAMES_SHOWN = 5

/**
 * [content] once this page has the recordings, and before that why not. The bar stays, so Back works. Leaving the page
 * keeps the files open, since an import may still run.
 */
@Composable
internal fun WhenOpen(archive: WebArchive, onBack: (() -> Unit)?, deleting: Deleting, content: @Composable () -> Unit) {
    LaunchedEffect(archive) { archive.watch() }
    val door by archive.door.collectAsState()
    val left by archive.left.collectAsState()
    if (door == ArchiveDoor.Open) content() else DoorScreen(door, onBack, archive::tryAgain, deleting, left)
}

/**
 * It never says that nothing was deleted. While the files do not open nobody can tell whether an earlier deletion began. Only
 * the page without [onBack] offers to delete everything, when the database is damaged.
 */
@Composable
internal fun DoorScreen(door: ArchiveDoor, onBack: (() -> Unit)?, onTryAgain: () -> Unit, deleting: Deleting, left: DeleteResult?) = Page(onBack) {
    val deletion by deleting.state.collectAsState()
    Peacock(size = 96.dp, expression = if (door is ArchiveDoor.Failed) PeacockExpression.CONFUSED else PeacockExpression.WORKING)
    Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when (door) {
            ArchiveDoor.Opening, ArchiveDoor.StillOpening, ArchiveDoor.Open -> BodyText(stringResource(Res.string.web_door_opening))
            ArchiveDoor.InUse -> {
                BodyText(stringResource(Res.string.web_door_in_use), Modifier.headingSemantics(), style = MaterialTheme.typography.titleLarge, heading = true)
                BodyText(stringResource(Res.string.web_door_in_use_body))
            }
            is ArchiveDoor.Failed -> {
                BodyText(stringResource(SharedRes.string.database_web_other_title), Modifier.headingSemantics(), style = MaterialTheme.typography.titleLarge, heading = true)
                BodyText(stringResource(door.problem.words))
            }
        }
    }
    // An earlier deletion that only left traces says so in My files, where its button is.
    val ends = deletion.ends(left).filter { it != DeleteResult.TRACES_LEFT || deletion == DeleteState.Ended(it) }
    Deletion(deletion, ends.map { if (it == DeleteResult.UNFINISHED) Res.string.web_door_unfinished else it.words })
    if (door == ArchiveDoor.StillOpening) {
        PillButton(stringResource(SharedRes.string.action_try_again), onClick = onTryAgain, enabled = deletion != DeleteState.Running, arrow = false)
    }
    if (door is ArchiveDoor.Failed) {
        // Neither a page without its files nor one from before an update is helped by asking again.
        val reload = door.problem == ArchiveProblem.NOT_LOADED || door.problem == ArchiveProblem.NEWER_VERSION
        PillButton(stringResource(if (reload) Res.string.web_door_reload else SharedRes.string.action_try_again), onClick = if (reload) ::reloadPage else onTryAgain, enabled = deletion != DeleteState.Running, arrow = false)
        if (door.damaged != null && onBack == null) DeleteAtTheDoor(door.damaged, enabled = deletion != DeleteState.Running) { deleting.start(ToDelete.Damaged(door.damaged)) }
    }
}

@Composable
private fun DeleteAtTheDoor(damaged: DatabaseEra, enabled: Boolean, onDelete: () -> Unit) {
    // A dialog about other files closes.
    var asked by remember(damaged) { mutableStateOf(false) }
    SectionCard(stringResource(Res.string.web_delete_title)) {
        BodyText(stringResource(Res.string.web_door_delete))
        OutlinePillButton(stringResource(Res.string.web_delete_all), { asked = true }, Modifier.padding(top = 12.dp), enabled = enabled)
    }
    if (asked) {
        DeleteDialog(name = null) { yes ->
            asked = false
            if (yes) onDelete()
        }
    }
}

/**
 * That a deletion runs, or the words of its [ends]. The region stays while its words change, so a screen reader hears the end. The
 * button is far below on a narrow page, so the region comes into view when a deletion starts and when it ends.
 */
@Composable
private fun Deletion(state: DeleteState, ends: List<StringResource>) {
    val view = remember { BringIntoViewRequester() }
    var seen by remember { mutableStateOf(state) }
    LaunchedEffect(state) {
        if (state == seen) return@LaunchedEffect
        seen = state
        // The new words have no place before their first frame.
        withFrameNanos {}
        if (state != DeleteState.Idle) view.bringIntoView()
    }
    Column(Modifier.fillMaxWidth().bringIntoViewRequester(view).semantics { liveRegion = LiveRegionMode.Polite }) {
        if (state == DeleteState.Running) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            BodyText(stringResource(Res.string.web_deleting), Modifier.padding(vertical = 8.dp))
        } else {
            for (end in ends) BodyText(stringResource(end), Modifier.padding(bottom = 12.dp))
        }
    }
}

private val ArchiveProblem.words: StringResource
    get() = when (this) {
        ArchiveProblem.FULL -> Res.string.web_door_full
        ArchiveProblem.REFUSED -> Res.string.web_door_refused
        ArchiveProblem.NOT_LOADED -> Res.string.web_door_not_loaded
        ArchiveProblem.NEWER_VERSION -> SharedRes.string.database_web_newer_body
        ArchiveProblem.OTHER -> Res.string.web_door_other
    }

/** The page "My files". Add files, what became of them, the way to History and Files, and how to delete them. */
@Composable
internal fun MyFilesScreen(
    adding: MyFiles,
    deleting: Deleting,
    left: DeleteResult?,
    here: Here?,
    onChoose: () -> Unit,
    onHistory: () -> Unit,
    onFiles: () -> Unit,
    keeping: Keeping = Keeping(),
    drops: (onOver: (Boolean) -> Unit, onDropped: (List<ImportSource>) -> Unit) -> (() -> Unit) = { over, dropped -> DropArea(over, dropped)::close },
) = Page(onBack = null) {
    val state by adding.state.collectAsState()
    val deletion by deleting.state.collectAsState()
    val add = remember(adding, deleting) {
        { files: List<ImportSource> ->
            deleting.forget()
            adding.add(files)
        }
    }
    var over by remember { mutableStateOf(false) }
    DisposableEffect(adding) {
        val stop = drops({ over = it }, add)
        onDispose(stop)
    }
    SectionCard(stringResource(Res.string.web_add_title)) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            BodyText(stringResource(if (over) Res.string.web_add_drop else Res.string.web_add_body))
            val running = state as? AddState.Running
            if (running == null) PillButton(stringResource(Res.string.web_add_choose), onClick = onChoose, arrow = false) else Running(running.progress, adding::stop)
            // The region stays while its words change, so a screen reader hears the result.
            Column(Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when (val s = state) {
                    is AddState.Done -> Result(s.result)
                    AddState.Stopped -> BodyText(stringResource(Res.string.web_add_stopped))
                    is AddState.NotStarted -> BodyText(stringResource(if (s.unfinishedDeletion) Res.string.web_add_unfinished else Res.string.web_add_not_started))
                    AddState.Failed -> BodyText(stringResource(Res.string.web_add_failed))
                    AddState.Idle, is AddState.Running -> Unit
                }
            }
        }
    }
    if (here?.recordings == 0) FromThePhone()
    // The words of a deletion stay after the last file is gone.
    val ends = deletion.ends(left)
    if (here != null && (here.recordings > 0 || deletion == DeleteState.Running || ends.isNotEmpty())) {
        val mayDelete = state !is AddState.Running && deletion != DeleteState.Running
        SectionCard(stringResource(Res.string.web_here)) {
            Deletion(deletion, ends.map { it.words })
            if (here.recordings == 0) {
                // The words of what is left send the person to this button.
                if (left != null && deletion != DeleteState.Running) Delete(here, mayDelete, deleting::start)
                return@SectionCard
            }
            BodyText(pluralStringResource(Res.plurals.web_here_count, here.recordings, here.recordings, here.sensors.size))
            FlowRow(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinePillButton(historyTitle(), onHistory)
                OutlinePillButton(filesTitle(), onFiles)
            }
            Keep(keeping)
            Delete(here, mayDelete, deleting::start)
        }
    }
}

/** The way of a file from the phone to this page, for somebody who has none here yet. */
@Composable
private fun FromThePhone() = SectionCard(stringResource(Res.string.web_phone_title)) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(Res.string.web_phone_step1, Res.string.web_phone_step2, Res.string.web_phone_step3).forEachIndexed { i, step ->
            // Number and words are read as one.
            Row(Modifier.semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                BodyText("${i + 1}", style = MaterialTheme.typography.titleMedium)
                BodyText(stringResource(step), Modifier.weight(1f))
            }
        }
        InfoNote(stringResource(Res.string.web_phone_only))
    }
}

/** What a dialog asks about, one sensor or all of them. */
private data class Doomed(val what: ToDelete, val name: String?)

@Composable
private fun Delete(here: Here, enabled: Boolean, onDelete: (ToDelete) -> Unit) {
    var asked by remember { mutableStateOf<Doomed?>(null) }
    // A question about other files than those of now closes, and does not come back with them.
    val offers = remember(here) { here.sensors.map { it.toDelete } + here.toDelete }
    LaunchedEffect(offers) { if (asked?.what !in offers) asked = null }
    val boards = here.sensors.associate { it.thing to it.board }
    val unnamed = stringResource(SharedRes.string.sensor_unnamed)
    Column(Modifier.padding(top = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        BodyText(stringResource(Res.string.web_delete_title), Modifier.headingSemantics(), style = MaterialTheme.typography.titleSmall, heading = true)
        for (sensor in here.sensors) {
            val name = sensorLabel(sensor.thing, boards.keys.toList(), boards, unnamed)
            val description = stringResource(Res.string.web_delete_of, name)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    drawnParts(name).let { BodyText(it, Modifier.readsPlain(it)) }
                    InfoNote(pluralStringResource(Res.plurals.web_recordings, sensor.recordings, sensor.recordings))
                }
                TextButton({ asked = Doomed(sensor.toDelete, name) }, Modifier.semantics { contentDescription = description }, enabled) { FitText(stringResource(Res.string.web_delete)) }
            }
        }
        OutlinePillButton(stringResource(Res.string.web_delete_all), { asked = Doomed(here.toDelete, null) }, enabled = enabled)
    }
    asked?.takeIf { it.what in offers }?.let { doomed ->
        DeleteDialog(doomed.name) { yes ->
            asked = null
            if (yes) onDelete(doomed.what)
        }
    }
}

/** [name] is the sensor, null for everything. */
@Composable
private fun DeleteDialog(name: String?, onAnswer: (Boolean) -> Unit) = AlertDialog(
    onDismissRequest = { onAnswer(false) },
    title = {
        val title = if (name == null) stringResource(Res.string.web_delete_all_title) else stringResource(Res.string.web_delete_one_title, drawnParts(name))
        // The heading is around the text, whose own semantics [readsPlain] replaces.
        Box(Modifier.semantics(mergeDescendants = true) { heading() }) { BodyText(title, Modifier.readsPlain(title), heading = true) }
    },
    text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            BodyText(stringResource(Res.string.web_delete_body))
            if (name == null) BodyText(stringResource(Res.string.web_delete_all_body))
        }
    },
    confirmButton = { TextButton({ onAnswer(true) }) { FitText(stringResource(Res.string.web_delete)) } },
    dismissButton = { TextButton({ onAnswer(false) }) { FitText(stringResource(SharedRes.string.action_cancel)) } },
)

/** What the browser says about deleting files on its own, and how to ask it not to. */
internal class Keeping(val isKept: suspend () -> Boolean = ::isStorageKept, val ask: suspend () -> Boolean = ::askToKeepStorage)

/** Firefox asks the person, so the browser is asked only by the button. */
@Composable
private fun Keep(keeping: Keeping) {
    // Null until the browser said how it stands.
    var kept by remember { mutableStateOf<Boolean?>(null) }
    var refused by remember { mutableStateOf(false) }
    // A second question while the first one is open is answered with no.
    var asking by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(keeping) { kept = keeping.isKept() }
    val agreed = kept ?: return
    Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val words = if (agreed) {
            Res.string.web_keep_agreed
        } else if (refused) {
            Res.string.web_keep_refused
        } else {
            Res.string.web_keep_body
        }
        InfoNote(stringResource(words), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        if (!agreed) {
            OutlinePillButton(stringResource(Res.string.web_keep_ask), {
                asking = true
                scope.launch {
                    try {
                        keeping.ask().let { yes -> kept = yes; refused = !yes }
                    } finally {
                        asking = false
                    }
                }
            }, enabled = !asking)
        }
    }
}

@Composable
private fun Running(progress: ImportProgress?, onStop: () -> Unit) {
    if (progress == null || progress.total == 0) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
    } else {
        LinearProgressIndicator({ progress.done.toFloat() / progress.total }, Modifier.fillMaxWidth())
        val words = if (progress.step == ImportProgress.Step.CHECKING) Res.string.web_add_checking else Res.string.web_add_adding
        BodyText(stringResource(words, progress.done, progress.total))
    }
    OutlinePillButton(stringResource(Res.string.web_add_stop), onStop)
}

@Composable
private fun Result(result: ImportResult) {
    if (result.added.isNotEmpty() || (result.alreadyHere.isEmpty() && result.notAdded.isEmpty())) BodyText(pluralStringResource(Res.plurals.web_add_done, result.added.size, result.added.size))
    if (result.alreadyHere.isNotEmpty()) BodyText(pluralStringResource(Res.plurals.web_add_already, result.alreadyHere.size, result.alreadyHere.size))
    if (result.notAdded.isEmpty()) return
    BodyText(pluralStringResource(Res.plurals.web_add_left_out, result.notAdded.size, result.notAdded.size))
    for (group in leftOut(result)) {
        Column {
            BodyText(stringResource(group.reason.words))
            for (name in group.files.take(NAMES_SHOWN)) InfoNote(name)
            val more = group.files.size - NAMES_SHOWN
            if (more > 0) InfoNote(stringResource(Res.string.web_add_more, more))
        }
    }
}

internal val NotAddedReason.words: StringResource
    get() = when (this) {
        NotAddedReason.ZIP_COMPRESSED -> Res.string.web_not_zip_compressed
        NotAddedReason.ZIP_DAMAGED -> Res.string.web_not_zip_damaged
        NotAddedReason.ZIP_TOO_LARGE -> Res.string.web_not_zip_large
        NotAddedReason.ZIP_EMPTY -> Res.string.web_not_zip_empty
        NotAddedReason.DAILY_EXPORT -> Res.string.web_not_daily
        NotAddedReason.NOT_A_RECORDING -> Res.string.web_not_recording
        NotAddedReason.NO_SENSOR -> Res.string.web_not_no_sensor
        NotAddedReason.OTHER_SENSOR -> Res.string.web_not_other_sensor
        NotAddedReason.OLD_NAME -> Res.string.web_not_old_name
        NotAddedReason.NAME_UNKNOWN -> Res.string.web_not_name
        NotAddedReason.OTHER_TIME -> Res.string.web_not_other_time
        NotAddedReason.NO_TIME -> Res.string.web_not_no_time
        NotAddedReason.DAMAGED -> Res.string.web_not_damaged
        NotAddedReason.TOO_LARGE -> Res.string.web_not_too_large
        NotAddedReason.CONFLICT -> Res.string.web_not_conflict
        NotAddedReason.REMOVED -> Res.string.web_not_removed
        NotAddedReason.UNREADABLE -> Res.string.web_not_unreadable
        NotAddedReason.BUSY -> Res.string.web_not_busy
        NotAddedReason.NO_SPACE -> Res.string.web_not_no_space
        NotAddedReason.STORAGE -> Res.string.web_not_storage
    }

@Composable
private fun Page(onBack: (() -> Unit)?, content: @Composable () -> Unit) = Scaffold(
    topBar = {
        ThingTopBar(title = { Text(stringResource(Res.string.web_my_files), Modifier.headingSemantics()) }, onBack = onBack, backLabel = stringResource(SharedRes.string.action_back))
    },
) { padding ->
    Box(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = PageWidth).fillMaxWidth().padding(ScreenPadding), verticalArrangement = Arrangement.spacedBy(CardGap)) { content() }
    }
}
