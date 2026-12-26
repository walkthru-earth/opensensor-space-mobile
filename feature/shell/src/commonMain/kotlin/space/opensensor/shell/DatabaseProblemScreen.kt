package space.opensensor.shell

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import space.opensensor.designsystem.BodyText
import space.opensensor.designsystem.OutlinePillButton
import space.opensensor.designsystem.Peacock
import space.opensensor.designsystem.PeacockExpression
import space.opensensor.designsystem.PillButton
import space.opensensor.designsystem.headingSemantics
import space.opensensor.storage.DatabaseGate
import space.opensensor.storage.DatabaseProblem
import space.opensensor.storage.DatabaseState
import space.opensensor.strings.resources.Res
import space.opensensor.strings.resources.action_try_again
import space.opensensor.strings.resources.database_full_body
import space.opensensor.strings.resources.database_full_title
import space.opensensor.strings.resources.database_map
import space.opensensor.strings.resources.database_newer_body
import space.opensensor.strings.resources.database_newer_title
import space.opensensor.strings.resources.database_not_loaded_body
import space.opensensor.strings.resources.database_not_loaded_title
import space.opensensor.strings.resources.database_other_body
import space.opensensor.strings.resources.database_other_title
import space.opensensor.strings.resources.database_refused_body
import space.opensensor.strings.resources.database_refused_title
import space.opensensor.strings.resources.database_safe
import space.opensensor.strings.resources.database_still
import space.opensensor.strings.resources.nav_settings

/** What the shell shows while the phone's database is not open, over one [DatabaseGate]. */
@Stable
internal class DatabaseNotice(
    private val gate: DatabaseGate,
    private val scope: CoroutineScope,
    private val readState: () -> DatabaseState,
    private val readUncovered: () -> Boolean,
    private val writeUncovered: (Boolean) -> Unit,
) {
    /** A tap on Try again ran, so another failure is said out loud. */
    private var tapped by mutableStateOf(false)

    val open: Boolean get() = readState() == DatabaseState.Open
    val failed: DatabaseState.Failed? get() = readState() as? DatabaseState.Failed

    /** The message covers the whole app until the person asks for a page that works without them. */
    val coversApp: Boolean get() = failed != null && !readUncovered()

    /** The last try was the person's own and did not help. */
    val stillFailed: Boolean get() = tapped && failed?.retrying == false

    fun tryAgain() {
        tapped = true
        scope.launch { gate.tryOpen() }
    }

    /** One quiet try when the app returns, since space may be free, or the phone or the file unlocked by now. */
    fun onResume() {
        if (!open) scope.launch { gate.tryOpen() }
    }

    fun uncover() = writeUncovered(true)

    fun onOpen() {
        tapped = false
        writeUncovered(false)
    }
}

@Composable
internal fun rememberDatabaseNotice(gate: DatabaseGate): DatabaseNotice {
    val state = gate.state.collectAsState()
    val uncovered = rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val notice = remember(gate) { DatabaseNotice(gate, scope, { state.value }, { uncovered.value }, { uncovered.value = it }) }
    LaunchedEffect(gate) { gate.awaitOpen() }
    LaunchedEffect(notice.open) { if (notice.open) notice.onOpen() }
    LifecycleResumeEffect(notice) {
        notice.onResume()
        onPauseOrDispose { }
    }
    return notice
}

/**
 * The one message for saved sensors that cannot be read, the same on both apps. It says what the person
 * can do and that nothing was lost, and it never offers to delete or reset anything. [onOpen] leads to
 * Discover and Settings, the pages that work without them, and is null where the bottom bar already does.
 */
@Composable
internal fun DatabaseProblemScreen(
    problem: DatabaseProblem,
    retrying: Boolean,
    stillFailed: Boolean,
    onTryAgain: () -> Unit,
    modifier: Modifier = Modifier,
    onOpen: ((TopTab) -> Unit)? = null,
) {
    Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(Modifier.windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState()), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 480.dp).fillMaxWidth().padding(horizontal = 24.dp, vertical = 32.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Peacock(size = 96.dp, expression = PeacockExpression.CONFUSED)
                BodyText(stringResource(problem.title), Modifier.headingSemantics(), style = MaterialTheme.typography.headlineSmall, heading = true)
                BodyText(stringResource(problem.body), style = MaterialTheme.typography.bodyLarge)
                BodyText(stringResource(Res.string.database_safe), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                // The region stays while its words come and go, so a screen reader hears them.
                Box(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                    if (stillFailed) BodyText(stringResource(Res.string.database_still), style = MaterialTheme.typography.bodyMedium)
                }
                PillButton(stringResource(Res.string.action_try_again), onClick = onTryAgain, enabled = !retrying, arrow = false)
                if (onOpen != null) {
                    OutlinePillButton(stringResource(Res.string.database_map), onClick = { onOpen(TopTab.DISCOVER) })
                    OutlinePillButton(stringResource(Res.string.nav_settings), onClick = { onOpen(TopTab.SETTINGS) })
                }
            }
        }
    }
}

private val DatabaseProblem.title: StringResource
    get() = when (this) {
        DatabaseProblem.STORAGE_FULL -> Res.string.database_full_title
        DatabaseProblem.NEWER_VERSION -> Res.string.database_newer_title
        DatabaseProblem.STORAGE_REFUSED -> Res.string.database_refused_title
        DatabaseProblem.NOT_LOADED -> Res.string.database_not_loaded_title
        DatabaseProblem.OTHER -> Res.string.database_other_title
    }

private val DatabaseProblem.body: StringResource
    get() = when (this) {
        DatabaseProblem.STORAGE_FULL -> Res.string.database_full_body
        DatabaseProblem.NEWER_VERSION -> Res.string.database_newer_body
        DatabaseProblem.STORAGE_REFUSED -> Res.string.database_refused_body
        DatabaseProblem.NOT_LOADED -> Res.string.database_not_loaded_body
        DatabaseProblem.OTHER -> Res.string.database_other_body
    }
