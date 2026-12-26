package space.opensensor.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource
import space.opensensor.designsystem.DocumentSection
import space.opensensor.designsystem.DocumentSheet
import space.opensensor.settings.resources.Res
import space.opensensor.settings.resources.settings_privacy_copy
import space.opensensor.settings.resources.settings_privacy_draft
import space.opensensor.settings.resources.settings_privacy_policy

/** Where *Privacy policy* under Settings, *About and help* leads, the same on both phones. The web app has a text of its own ([SettingsCopy.policyFile]). */
sealed interface PrivacyPolicy {
    /** Not published yet. The app shows the bundled draft. */
    data object Bundled : PrivacyPolicy

    /** Published at [url], which opens in the browser, or as the bundled text when no app opens it. */
    data class Published(val url: String) : PrivacyPolicy

    companion object {
        /** What this build was configured with, `opensensor.privacyPolicyUrl` in `gradle.properties`. */
        val Configured: PrivacyPolicy = of(PRIVACY_POLICY_URL)

        internal fun of(url: String): PrivacyPolicy = if (url.isBlank()) Bundled else Published(url)
    }
}

/**
 * The `## ` sections of the bundled policy as plain paragraphs. What stands before the first section
 * is a note for the repository and is left out. A wrapped line joins the one before it, and each
 * list item is its own paragraph. A paragraph with a `[placeholder]` is a detail nobody has set yet, so
 * it is left out, and so is a section with nothing else.
 */
internal fun policySections(markdown: String): List<DocumentSection> =
    markdown.replace("\r\n", "\n").split(Regex("(?m)^## ")).drop(1).mapNotNull { section ->
        val body = section.substringAfter('\n', "").trim()
        val paragraphs = body.split(Regex("\n\\s*\n|\n(?=- )")).map { paragraph ->
            paragraph.lines().joinToString(" ") { it.trim() }.replace("**", "").replace(Regex("^- "), "• ")
        }.filterNot(PLACEHOLDER::containsMatchIn)
        if (paragraphs.isEmpty()) return@mapNotNull null
        DocumentSection(section.substringBefore('\n').trim(), paragraphs.joinToString("\n\n"))
    }

private val PLACEHOLDER = Regex("\\[[^\\]]+]")

/**
 * The text of a sheet, made by [read] off the main thread. Null until then. A browser may not get a file, for example
 * without a connection. [onFailed] then closes the sheet and says so, and the next tap asks again.
 */
@Composable
internal fun readSections(vararg keys: Any?, onFailed: () -> Unit, read: suspend () -> List<DocumentSection>): List<DocumentSection>? {
    val failed by rememberUpdatedState(onFailed)
    val sections by produceState<List<DocumentSection>?>(null, *keys) {
        try {
            value = withContext(Dispatchers.Default) { read() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // A browser's own errors are no Exception. Uncaught, one would stop the whole app.
            failed()
        }
    }
    return sections
}

/**
 * The bundled policy, shown once its text is read off the main thread. It is the draft while nothing is
 * [published], and then stands in for a page that no app on the phone opens.
 */
@Composable
internal fun PrivacyPolicySheet(published: Boolean, onFailed: () -> Unit, onDismiss: () -> Unit) {
    val sections = readSections(settingsCopy.policyFile, onFailed = onFailed) { policySections(Res.readBytes(settingsCopy.policyFile).decodeToString()) }
    DocumentSheet(
        title = stringResource(Res.string.settings_privacy_policy),
        intro = stringResource(if (published) Res.string.settings_privacy_copy else Res.string.settings_privacy_draft),
        sections = sections ?: return,
        onDismiss = onDismiss,
    )
}
