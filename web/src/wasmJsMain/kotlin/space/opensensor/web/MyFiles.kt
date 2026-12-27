package space.opensensor.web

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import space.opensensor.imports.ImportProgress
import space.opensensor.imports.ImportResult
import space.opensensor.imports.ImportSource
import space.opensensor.imports.NotAddedReason

/** What the card for adding files shows. */
internal sealed interface AddState {
    data object Idle : AddState

    data class Running(val progress: ImportProgress?) : AddState

    /** The person stopped it. What was stored until then stays. */
    data object Stopped : AddState

    data class Done(val result: ImportResult) : AddState

    /** It could not begin, so nothing was added. */
    data class NotStarted(val unfinishedDeletion: Boolean) : AddState

    /** It ended with an error before it had a result. What was stored until then stays. */
    data object Failed : AddState
}

/** One reason with every file it kept out. */
internal data class LeftOut(val reason: NotAddedReason, val files: List<String>)

/** The reasons of [result] in the order they first came, so a zip with one kind of problem gives one line. */
internal fun leftOut(result: ImportResult): List<LeftOut> =
    result.notAdded.groupBy { it.reason }.map { (reason, files) -> LeftOut(reason, files.map { (it.path ?: it.source).substringAfterLast('/') }) }

/** Adds files to the archive, one import at a time. It lives as long as the page, so another tab of the app does not stop it. */
internal class MyFiles(
    private val scope: CoroutineScope,
    private val import: suspend (List<ImportSource>, (ImportProgress) -> Unit) -> ImportResult,
    private val onAdded: (ImportResult) -> Unit = {},
) {
    private val _state = MutableStateFlow<AddState>(AddState.Idle)
    val state: StateFlow<AddState> = _state.asStateFlow()
    private var job: Job? = null

    /** Files that come while an import runs, or ends after [stop], are not taken, and the card shows that one runs. */
    fun add(files: List<ImportSource>) {
        if (files.isEmpty() || job?.isCompleted == false) return
        _state.value = AddState.Running(null)
        job = scope.launch {
            var end: AddState = AddState.Stopped
            try {
                val result = import(files) { _state.value = AddState.Running(it) }
                onAdded(result)
                end = AddState.Done(result)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ImportNotStarted) {
                end = AddState.NotStarted(e.unfinished)
            } catch (_: Exception) {
                end = AddState.Failed
            } finally {
                _state.value = end
            }
        }
    }

    /** The result of the last import, once a deletion makes it old. */
    fun forget() {
        if (_state.value !is AddState.Running) _state.value = AddState.Idle
    }

    fun stop() {
        job?.cancel()
    }
}
