package space.opensensor.data.sync

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The sensors whose Add sensor sheet opened by itself and was closed, so it never opens by itself for
 * them again. [stored] is the saved list and [save] writes one sensor of it, both from the
 * `DismissedSetupStore` of `:core:settings`. The list stays on the phone and no id of it is logged.
 *
 * A choice of this run counts at once, before it is saved, so a sheet closed right before the app
 * comes back to the front cannot open again. [scope] outlives every screen, as closing the sheet ends
 * the scope of the sheet.
 */
class DismissedSetups(
    private val stored: Flow<Set<String>>,
    private val scope: CoroutineScope,
    private val save: suspend (id: String, dismissed: Boolean) -> Unit,
) {
    private val choices = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    private val saving = Mutex()

    /** The dismissed ids in lowercase, null until the phone read the saved list. */
    val ids: Flow<Set<String>?> = combine(stored.onStart<Set<String>?> { emit(null) }, choices) { saved, chosen ->
        saved?.let { list -> list.filterTo(HashSet()) { chosen[it] != false } + chosen.filterValues { it }.keys }
    }

    fun set(id: String, dismissed: Boolean) {
        val key = id.lowercase()
        choices.update { it + (key to dismissed) }
        scope.launch {
            // Saves can start in any order, so each one writes the newest choice.
            saving.withLock {
                try {
                    save(key, choices.value.getValue(key))
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // A full phone. The choice then holds until the app ends, and the sheet may open once more after that.
                }
            }
        }
    }
}
