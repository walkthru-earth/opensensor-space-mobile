package space.opensensor.device

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import space.opensensor.designsystem.BrandCard
import space.opensensor.designsystem.PillButton
import space.opensensor.device.resources.Res
import space.opensensor.device.resources.sensor_name_save
import space.opensensor.settings.NICKNAME_MAX
import space.opensensor.strings.resources.sensor_name_note
import space.opensensor.strings.resources.sensor_name_title
import space.opensensor.strings.resources.sensor_name_too_long
import space.opensensor.strings.resources.setting_not_saved
import space.opensensor.strings.resources.Res as SharedRes

/** What the person calls a sensor. [saved] is null without a name, [draft] is the text in the field. */
data class SensorNameState(val saved: String? = null, val draft: String = "", val failed: Boolean = false) {
    val valid: Boolean get() = draft.trim().length <= NICKNAME_MAX
    val canSave: Boolean get() = valid && draft.trim() != saved.orEmpty()
}

/**
 * The name a person gives a sensor, in the settings of this phone. It needs no link, and it goes into no frame, upload, export
 * or log. [store] gets null when the field is left empty, and then the pages show the name of the sensor again.
 */
class SensorNameController(private val scope: CoroutineScope, saved: Flow<String?>, private val store: suspend (String?) -> Unit) {
    private data class Draft(val text: String? = null, val failed: Boolean = false)

    private val draft = MutableStateFlow(Draft())

    val state: StateFlow<SensorNameState> = combine(saved, draft) { name, typed ->
        SensorNameState(name, typed.text ?: name.orEmpty(), typed.failed)
    }.stateIn(scope, SharingStarted.Eagerly, SensorNameState())

    fun edit(value: String) {
        draft.value = Draft(value.replace('\n', ' ').take(NICKNAME_MAX + 1))
    }

    fun save() = save(scope)

    /**
     * The page is gone, and [scope] outlives it. A name that was typed and not saved is kept, as on the last page of setup.
     * One that is too long is not. An emptied field changes nothing, since only a tap on save takes a name away.
     */
    fun leave(scope: CoroutineScope) {
        if (state.value.draft.isNotBlank()) save(scope)
    }

    /** Lets go of what was typed, for a sensor that leaves this phone. */
    fun drop() {
        draft.value = Draft()
    }

    private fun save(scope: CoroutineScope) {
        val asked = state.value
        if (!asked.canSave) return
        val name = asked.draft.trim()
        scope.launch {
            try {
                store(name.ifEmpty { null })
                // What was typed meanwhile stays.
                draft.update { if (it.text == asked.draft) Draft() else it }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                draft.update { it.copy(failed = true) }
            }
        }
    }
}

/** The first card of Device settings. [ownName] is what the sensor calls itself, shown in the empty field. */
@Composable
fun SensorNameCard(state: SensorNameState, ownName: String?, onEdit: (String) -> Unit, onSave: () -> Unit, modifier: Modifier = Modifier) {
    val focus = LocalFocusManager.current
    val save = {
        focus.clearFocus()
        onSave()
    }
    BrandCard(modifier = modifier) {
        val problem = when {
            !state.valid -> stringResource(SharedRes.string.sensor_name_too_long)
            state.failed -> stringResource(SharedRes.string.setting_not_saved)
            else -> null
        }
        OutlinedTextField(
            value = state.draft,
            onValueChange = onEdit,
            label = { Text(stringResource(SharedRes.string.sensor_name_title)) },
            placeholder = ownName?.let { { Text(it) } },
            singleLine = true,
            isError = problem != null,
            supportingText = {
                if (problem == null) {
                    Text(stringResource(SharedRes.string.sensor_name_note))
                } else {
                    Text(problem, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
                }
            },
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { save() }),
            modifier = Modifier.fillMaxWidth(),
        )
        // Only after a change, so a settings page that is only read stays short.
        if (state.canSave) {
            Spacer(Modifier.height(8.dp))
            PillButton(stringResource(Res.string.sensor_name_save), onClick = save)
        }
    }
}
