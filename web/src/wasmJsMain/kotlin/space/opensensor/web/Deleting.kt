package space.opensensor.web

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource
import space.opensensor.archive.ArchiveIndex
import space.opensensor.archive.ArchiveKey
import space.opensensor.data.local.database.DatabaseEra
import space.opensensor.data.local.database.DeleteResult
import space.opensensor.data.local.database.recordings
import space.opensensor.history.observeBoards
import space.opensensor.web.resources.Res
import space.opensensor.web.resources.web_delete_busy
import space.opensensor.web.resources.web_delete_changed
import space.opensensor.web.resources.web_delete_done
import space.opensensor.web.resources.web_delete_failed
import space.opensensor.web.resources.web_delete_in_use
import space.opensensor.web.resources.web_delete_not_open
import space.opensensor.web.resources.web_delete_traces
import space.opensensor.web.resources.web_delete_unfinished

/** One sensor whose files this browser holds. [board] is null while no template names it. */
internal data class HereSensor(val thing: String, val board: String?, val files: Map<ArchiveKey, String>) {
    val recordings: Int get() = files.size
    val toDelete: ToDelete.Sensor get() = ToDelete.Sensor(thing, files)
}

/** What this browser holds. */
internal data class Here(val sensors: List<HereSensor>) {
    val recordings: Int get() = sensors.sumOf { it.recordings }
    val toDelete: ToDelete.All get() = ToDelete.All(sensors.flatMap { it.files.entries }.associate { it.toPair() })
}

internal fun ArchiveIndex.here(): Flow<Here> = combine(observeAll(), observeBoards(this)) { records, boards ->
    Here(records.groupBy { it.thing }.map { (thing, own) -> HereSensor(thing, boards[thing], recordings(own)) }.sortedWith(compareBy(nullsLast<String>()) { sensor: HereSensor -> sensor.board }.thenBy { it.thing }))
}

/** What a person confirmed. [Sensor] and [All] hold the files the list showed then, and nothing is deleted once they are other ones. */
internal sealed interface ToDelete {
    data class Sensor(val thing: String, val files: Map<ArchiveKey, String>) : ToDelete

    /** Every file, from the list of an open archive. */
    data class All(val files: Map<ArchiveKey, String>) : ToDelete

    /** Every file, but only while they are the ones of [era], which the door offered since their database is damaged. */
    data class Damaged(val era: DatabaseEra) : ToDelete
}

internal sealed interface DeleteState {
    data object Idle : DeleteState

    data object Running : DeleteState

    data class Ended(val result: DeleteResult) : DeleteState
}

/** Deletes for a person who confirmed it, one deletion at a time. It lives as long as the page, as [MyFiles] does. */
internal class Deleting(private val scope: CoroutineScope, private val onStart: () -> Unit = {}, private val delete: suspend (ToDelete) -> DeleteResult) {
    private val _state = MutableStateFlow<DeleteState>(DeleteState.Idle)
    val state: StateFlow<DeleteState> = _state.asStateFlow()

    fun start(what: ToDelete) {
        if (_state.value == DeleteState.Running) return
        _state.value = DeleteState.Running
        isOld = false
        onStart()
        scope.launch {
            val result = try {
                delete(what)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Nobody knows how far it came.
                DeleteResult.UNFINISHED
            }
            _state.value = if (isOld && result == DeleteResult.DONE) DeleteState.Idle else DeleteState.Ended(result)
        }
    }

    /** New files came while it ran, and "deleted" above them would be wrong. */
    private var isOld = false

    /** The answer was read, or new files make it old. */
    fun forget() {
        if (_state.value == DeleteState.Running) isOld = true
        if (_state.value is DeleteState.Ended) _state.value = DeleteState.Idle
    }
}

/**
 * What to say, how the last deletion ended and then what is [left] of any. A later try can finish a deletion that began, and a
 * refused one or that of another sensor finishes nothing, so [left] alone says whether something remains.
 */
internal fun DeleteState.ends(left: DeleteResult?): List<DeleteResult> = when (this) {
    DeleteState.Idle -> listOfNotNull(left)
    DeleteState.Running -> emptyList()
    is DeleteState.Ended -> listOfNotNull(result.takeIf { it != DeleteResult.UNFINISHED && it != DeleteResult.TRACES_LEFT }, left)
}

internal val DeleteResult.words: StringResource
    get() = when (this) {
        DeleteResult.DONE -> Res.string.web_delete_done
        DeleteResult.TRACES_LEFT -> Res.string.web_delete_traces
        DeleteResult.BUSY -> Res.string.web_delete_busy
        DeleteResult.IN_USE -> Res.string.web_delete_in_use
        DeleteResult.NOT_OPEN -> Res.string.web_delete_not_open
        DeleteResult.UNFINISHED -> Res.string.web_delete_unfinished
        DeleteResult.CHANGED -> Res.string.web_delete_changed
        DeleteResult.FAILED -> Res.string.web_delete_failed
    }
