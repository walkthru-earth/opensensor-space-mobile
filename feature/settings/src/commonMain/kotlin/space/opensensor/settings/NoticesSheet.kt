package space.opensensor.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import org.jetbrains.compose.resources.stringResource
import space.opensensor.designsystem.DocumentSheet
import space.opensensor.settings.resources.Res
import space.opensensor.settings.resources.settings_notices
import space.opensensor.settings.resources.settings_notices_body

/**
 * The files under `composeResources/files/notices/` that both apps show under About, *Third-party
 * notices*. They are byte copies of the repository `NOTICE`, the Apache License 2.0 text of the
 * vendored H3 library (Apache-2.0 section 4) and the OFL texts of the bundled fonts, kept equal by
 * `BundledNoticesTest`. `NOTICE` carries the GeoNames (CC BY 4.0) and Natural Earth credits.
 */
internal val NOTICE_FILES: List<String> = listOf("NOTICE.txt", "Apache-2.0.txt", "Cairo-OFL.txt", "Quicksand-OFL.txt")

/** The third-party notices sheet, shown once its texts are read. */
@Composable
internal fun NoticesSheet(onDismiss: () -> Unit) {
    val texts by produceState<List<String>?>(null) {
        value = NOTICE_FILES.map { Res.readBytes("files/notices/$it").decodeToString() }
    }
    val documents = texts ?: return
    DocumentSheet(
        title = stringResource(Res.string.settings_notices),
        intro = stringResource(Res.string.settings_notices_body),
        documents = documents,
        onDismiss = onDismiss,
    )
}
