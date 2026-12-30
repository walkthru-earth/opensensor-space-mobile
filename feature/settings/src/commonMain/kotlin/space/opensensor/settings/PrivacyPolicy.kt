package space.opensensor.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource
import space.opensensor.designsystem.DocumentSection
import space.opensensor.designsystem.DocumentSheet
import space.opensensor.settings.resources.Res
import space.opensensor.settings.resources.settings_privacy_copy
import space.opensensor.settings.resources.settings_privacy_draft
import space.opensensor.settings.resources.settings_privacy_intro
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
    sectionTexts(markdown).mapNotNull { section ->
        val body = section.substringAfter('\n', "").trim()
        val paragraphs = body.split(Regex("\n\\s*\n|\n(?=- )")).map { paragraph ->
            paragraph.lines().joinToString(" ") { it.trim() }.replace("**", "").replace(Regex("^- "), "• ")
        }.filterNot(PLACEHOLDER::containsMatchIn)
        if (paragraphs.isEmpty()) return@mapNotNull null
        DocumentSection(section.substringBefore('\n').trim(), paragraphs.joinToString("\n\n"))
    }

/** Whether a section of the policy still holds a detail nobody has set. */
internal fun isDraft(markdown: String): Boolean = sectionTexts(markdown).any(PLACEHOLDER::containsMatchIn)

/** The text of each `## ` section. What stands before the first is a note for the repository. */
private fun sectionTexts(markdown: String): List<String> = markdown.replace("\r\n", "\n").split(Regex("(?m)^## ")).drop(1)

private val PLACEHOLDER = Regex("\\[[^\\]]+]")

/**
 * The text of a sheet, made by [read] off the main thread. Null until then. A browser may not get a file, for example
 * without a connection. [onFailed] then closes the sheet and says so, and the next tap asks again. A read that is
 * cancelled, because the sheet closes or its [keys] change, says nothing.
 */
@Composable
internal fun <T : Any> readSections(vararg keys: Any?, onFailed: () -> Unit, read: suspend () -> T): T? {
    val failed by rememberUpdatedState(onFailed)
    val sections by produceState<T?>(null, *keys) {
        try {
            value = withContext(Dispatchers.Default) { read() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // In a browser Compose reports a cancelled read as a missing file.
            currentCoroutineContext().ensureActive()
            // A browser's own errors are no Exception. Uncaught, one would stop the whole app.
            failed()
        }
    }
    return sections
}

/**
 * The bundled policy, shown once its text is read off the main thread. Once a page is [published] it stands in
 * for that page, when no app on the phone opens it. Without a page it says that it is a draft for as long as [isDraft].
 */
@Composable
internal fun PrivacyPolicySheet(
    published: Boolean,
    onFailed: () -> Unit,
    onDismiss: () -> Unit,
    read: suspend () -> String = { Res.readBytes(settingsCopy.policyFile).decodeToString() },
) {
    val policy = readSections(settingsCopy.policyFile, onFailed = onFailed) {
        val text = read()
        policySections(text) to isDraft(text)
    }
    val (sections, draft) = policy ?: return
    DocumentSheet(
        title = stringResource(Res.string.settings_privacy_policy),
        intro = stringResource(
            when {
                published -> Res.string.settings_privacy_copy
                draft -> Res.string.settings_privacy_draft
                else -> Res.string.settings_privacy_intro
            },
        ),
        sections = sections,
        onDismiss = onDismiss,
    )
}
