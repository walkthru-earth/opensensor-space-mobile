package space.opensensor.web

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import space.opensensor.archive.ArchiveIndex
import space.opensensor.designsystem.BodyText
import space.opensensor.designsystem.CardGap
import space.opensensor.designsystem.InfoNote
import space.opensensor.designsystem.OutlinePillButton
import space.opensensor.designsystem.Peacock
import space.opensensor.designsystem.PeacockExpression
import space.opensensor.designsystem.PillButton
import space.opensensor.designsystem.ScreenPadding
import space.opensensor.designsystem.SectionCard
import space.opensensor.designsystem.ThingTopBar
import space.opensensor.designsystem.headingSemantics
import space.opensensor.files.filesTitle
import space.opensensor.history.historyTitle
import space.opensensor.imports.ImportProgress
import space.opensensor.imports.ImportResult
import space.opensensor.imports.ImportSource
import space.opensensor.imports.NotAddedReason
import space.opensensor.storage.askToKeepStorage
import space.opensensor.storage.isStorageKept
import space.opensensor.strings.resources.action_back
import space.opensensor.strings.resources.action_try_again
import space.opensensor.strings.resources.database_web_newer_body
import space.opensensor.strings.resources.database_web_other_title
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
import space.opensensor.web.resources.web_add_stop
import space.opensensor.web.resources.web_add_stopped
import space.opensensor.web.resources.web_add_title
import space.opensensor.web.resources.web_door_full
import space.opensensor.web.resources.web_door_in_use
import space.opensensor.web.resources.web_door_in_use_body
import space.opensensor.web.resources.web_door_not_loaded
import space.opensensor.web.resources.web_door_opening
import space.opensensor.web.resources.web_door_other
import space.opensensor.web.resources.web_door_refused
import space.opensensor.web.resources.web_door_reload
import space.opensensor.web.resources.web_door_safe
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
import space.opensensor.strings.resources.Res as SharedRes

/** The names shown under one reason. A zip can hold thousands. */
private const val NAMES_SHOWN = 5

private val PageWidth = 720.dp

/**
 * [content] once this page has the recordings, and before that why not. The bar stays, so Back works. Leaving the page
 * keeps the files open, since an import may still run.
 */
@Composable
internal fun WhenOpen(archive: WebArchive, onBack: (() -> Unit)?, content: @Composable () -> Unit) {
    LaunchedEffect(archive) { archive.watch() }
    val door by archive.door.collectAsState()
    if (door == ArchiveDoor.Open) content() else DoorScreen(door, onBack, archive::tryAgain)
}

@Composable
internal fun DoorScreen(door: ArchiveDoor, onBack: (() -> Unit)?, onTryAgain: () -> Unit) = Page(onBack) {
    Peacock(size = 96.dp, expression = if (door is ArchiveDoor.Failed) PeacockExpression.CONFUSED else PeacockExpression.WORKING)
    Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when (door) {
            ArchiveDoor.Opening, ArchiveDoor.Open -> BodyText(stringResource(Res.string.web_door_opening))
            ArchiveDoor.InUse -> {
                BodyText(stringResource(Res.string.web_door_in_use), Modifier.headingSemantics(), style = MaterialTheme.typography.titleLarge, heading = true)
                BodyText(stringResource(Res.string.web_door_in_use_body))
            }
            is ArchiveDoor.Failed -> {
                BodyText(stringResource(SharedRes.string.database_web_other_title), Modifier.headingSemantics(), style = MaterialTheme.typography.titleLarge, heading = true)
                BodyText(stringResource(door.problem.words))
                InfoNote(stringResource(Res.string.web_door_safe))
            }
        }
    }
    if (door is ArchiveDoor.Failed) {
        // Neither a page without its files nor one from before an update is helped by asking again.
        val reload = door.problem == ArchiveProblem.NOT_LOADED || door.problem == ArchiveProblem.NEWER_VERSION
        PillButton(stringResource(if (reload) Res.string.web_door_reload else SharedRes.string.action_try_again), onClick = if (reload) ::reloadPage else onTryAgain, arrow = false)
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

/** How much this browser holds. */
internal data class Here(val recordings: Int, val sensors: Int)

internal fun ArchiveIndex.here(): Flow<Here> = observeAll().map { records -> Here(records.size, records.distinctBy { it.thing }.size) }

/** The page "My files". Add files, what became of them, and the way to History and Files. */
@Composable
internal fun MyFilesScreen(
    adding: MyFiles,
    here: Here?,
    onChoose: () -> Unit,
    onHistory: () -> Unit,
    onFiles: () -> Unit,
    keeping: Keeping = Keeping(),
    drops: (onOver: (Boolean) -> Unit, onDropped: (List<ImportSource>) -> Unit) -> (() -> Unit) = { over, dropped -> DropArea(over, dropped)::close },
) = Page(onBack = null) {
    val state by adding.state.collectAsState()
    var over by remember { mutableStateOf(false) }
    DisposableEffect(adding) {
        val stop = drops({ over = it }, adding::add)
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
                    AddState.Failed -> BodyText(stringResource(Res.string.web_add_failed))
                    AddState.Idle, is AddState.Running -> Unit
                }
            }
        }
    }
    if (here != null && here.recordings > 0) {
        SectionCard(stringResource(Res.string.web_here)) {
            BodyText(pluralStringResource(Res.plurals.web_here_count, here.recordings, here.recordings, here.sensors))
            FlowRow(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinePillButton(historyTitle(), onHistory)
                OutlinePillButton(filesTitle(), onFiles)
            }
            Keep(keeping)
        }
    }
}

/** What the browser says about deleting files on its own, and how to ask it not to. */
internal class Keeping(val isKept: suspend () -> Boolean = ::isStorageKept, val ask: suspend () -> Boolean = ::askToKeepStorage)

/** Firefox asks the person, so the browser is asked only by the button. */
@Composable
private fun Keep(keeping: Keeping) {
    // Null until the browser said how it stands.
    var kept by remember { mutableStateOf<Boolean?>(null) }
    var refused by remember { mutableStateOf(false) }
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
                scope.launch { keeping.ask().let { yes -> kept = yes; refused = !yes } }
            })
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
