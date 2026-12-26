package space.opensensor.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import space.opensensor.designsystem.BodyText
import space.opensensor.designsystem.FitText
import space.opensensor.designsystem.FloatingControl
import space.opensensor.designsystem.MinTouchTarget
import space.opensensor.designsystem.cardSemantics
import space.opensensor.settings.resources.Res
import space.opensensor.settings.resources.settings_language
import space.opensensor.settings.resources.storage_cancel
import space.opensensor.settings.resources.units_auto
import space.opensensor.strings.Languages

/** How this platform lets the person choose the app language (docs/screens.md, Languages). */
sealed interface LanguageControl {
    /** The tag chosen for this app. Null, or a language the app does not ship, is Automatic. */
    val current: String?

    /** The app offers the list and applies the choice at once. [onSelect] gets null for Automatic. */
    class InApp(override val current: String?, val onSelect: (String?) -> Unit) : LanguageControl

    /** The system keeps the choice, and [onOpen] opens its page for this app (iOS). */
    class SystemPage(override val current: String?, val onOpen: () -> Unit) : LanguageControl
}

/** The language in force, and the way to change it. */
@Composable
internal fun LanguageRow(control: LanguageControl) {
    var choosing by rememberSaveable { mutableStateOf(false) }
    val chosen = Languages.of(control.current)
    val automatic = stringResource(Res.string.units_auto)
    // At large text the chosen language moves under the label, so neither is cut.
    FlowRow(
        Modifier
            .fillMaxWidth()
            .heightIn(min = MinTouchTarget)
            .cardSemantics()
            .clickable(role = Role.Button) {
                when (control) {
                    is LanguageControl.InApp -> choosing = true
                    is LanguageControl.SystemPage -> control.onOpen()
                }
            },
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.Center,
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        FitText(stringResource(Res.string.settings_language), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(end = 12.dp))
        FitText(chosen?.ownName ?: automatic, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (choosing && control is LanguageControl.InApp) {
        // Automatic first, then each shipped language under its own name.
        val options = listOf<Pair<String?, String>>(null to automatic) + Languages.shipped.map { it.tag to it.ownName }
        AlertDialog(
            onDismissRequest = { choosing = false },
            title = { BodyText(stringResource(Res.string.settings_language), heading = true) },
            text = {
                Column(Modifier.selectableGroup().verticalScroll(rememberScrollState())) {
                    for ((tag, name) in options) {
                        val selected = tag == chosen?.tag
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = MinTouchTarget)
                                .selectable(selected = selected, role = Role.RadioButton) {
                                    choosing = false
                                    if (!selected) control.onSelect(tag)
                                },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            RadioButton(selected = selected, onClick = null, colors = RadioButtonDefaults.colors(selectedColor = FloatingControl.Selected))
                            FitText(name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { choosing = false }) { FitText(stringResource(Res.string.storage_cancel)) } },
        )
    }
}
