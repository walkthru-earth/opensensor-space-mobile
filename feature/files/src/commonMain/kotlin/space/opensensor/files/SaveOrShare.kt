package space.opensensor.files

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import space.opensensor.designsystem.BodyText
import space.opensensor.designsystem.FitText
import space.opensensor.designsystem.OutlinePillButton
import space.opensensor.designsystem.headingSemantics
import space.opensensor.files.resources.Res
import space.opensensor.files.resources.files_one_zip
import space.opensensor.files.resources.files_one_zip_opens
import space.opensensor.files.resources.files_save_or_share
import space.opensensor.files.resources.files_share
import space.opensensor.strings.resources.action_cancel
import space.opensensor.strings.resources.action_save
import space.opensensor.strings.resources.Res as SharedRes

/**
 * The one way out for the files of this page, at every level. It makes the zip that the web app opens
 * (`ArchiveImporter`), and the person says where it goes. The question about a track comes after that
 * (`FilesController.mayLeave`).
 */
@Composable
internal fun SaveOrShare(state: FilesState, controller: FilesController, presenter: ExportPresenter, modifier: Modifier = Modifier) {
    var asks by rememberSaveable { mutableStateOf(false) }
    OutlinePillButton(stringResource(Res.string.files_save_or_share), onClick = { asks = true }, modifier = modifier.fillMaxWidth(), enabled = !state.exporting)
    if (!asks) return
    AlertDialog(
        onDismissRequest = { asks = false },
        title = { BodyText(stringResource(Res.string.files_save_or_share), Modifier.headingSemantics()) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                BodyText(pluralStringResource(Res.plurals.files_one_zip, state.shown.size, state.shown.size, formatBytes(state.archivedBytes)))
                BodyText(stringResource(Res.string.files_one_zip_opens))
                OutlinePillButton(stringResource(SharedRes.string.action_save), onClick = { asks = false; controller.saveZip(presenter) }, modifier = Modifier.fillMaxWidth())
                OutlinePillButton(stringResource(Res.string.files_share), onClick = { asks = false; controller.shareZip(presenter) }, modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = { TextButton(onClick = { asks = false }) { FitText(stringResource(SharedRes.string.action_cancel)) } },
    )
}
