package space.opensensor.designsystem

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.unit.LayoutDirection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.resources.FontResource
import org.jetbrains.compose.resources.getFontResourceBytes
import org.jetbrains.compose.resources.getSystemResourceEnvironment
import org.jetbrains.compose.resources.preloadFont
import space.opensensor.designsystem.resources.Res
import space.opensensor.designsystem.resources.cairo
import space.opensensor.designsystem.resources.quicksand
import kotlin.time.Duration.Companion.seconds

/**
 * The longest wait for a font that neither arrives nor fails. The page then opens without it, in the engine's own Latin
 * face, and takes it when it arrives.
 * It starts once the app runs. `start.js` asks for the fonts before the app's files, which are 20 times larger, so on a
 * slow connection they are here by then.
 */
private val FONT_WAIT = 4.seconds

/**
 * What a phone gives every screen and a browser does not. Call it once, around everything the web app shows.
 *
 * The layout runs right to left where the words are Arabic. Compose for web always starts left to right.
 *
 * [content] shows once Quicksand and Cairo have each arrived or failed. A browser fetches them, and text drawn before that
 * changes its face and its width when they arrive. Cairo also becomes the face for letters another face
 * lacks, such as an Arabic place name in an English screen or a file name set in [MonoFamily]. The entry
 * of the web app sets `fontFallbackUrl` to null, so Compose downloads no face from Google, and this is
 * the only one it falls back to.
 */
@Composable
fun BrowserRoot(content: @Composable () -> Unit) = BrowserRoot(Res.font.quicksand, Res.font.cairo, content)

@Composable
internal fun BrowserRoot(quicksand: FontResource, cairo: FontResource, content: @Composable () -> Unit) {
    val latinDrawn = QuicksandWeights.map { preloaded(quicksand, it) }.all { it }
    val arabicDrawn = CairoWeights.map { preloaded(cairo, it) }.all { it }
    val latin by rememberUpdatedState(latinDrawn)
    val arabic by rememberUpdatedState(arabicDrawn)
    val resolver = LocalFontFamilyResolver.current
    // The resolver of the text on the page, which knows the face for letters another one lacks.
    var faces by remember(resolver) { mutableStateOf(resolver) }
    var ready by remember { mutableStateOf(false) }
    LaunchedEffect(resolver) {
        // Each font on its own, so one that fails never holds back the other or the page, and a late one still counts.
        val fonts = listOf(
            launch { if (fontBytes(quicksand) != null) snapshotFlow { latin }.first { it } },
            launch {
                val bytes = fontBytes(cairo) ?: return@launch
                // Text on the page keeps its empty boxes in the resolver it was drawn with, so a late Cairo gets a new one.
                val target = if (ready) createFontFamilyResolver() else resolver
                target.preload(FontFamily(Font("Cairo", bytes)))
                faces = target
                snapshotFlow { arabic }.first { it }
            },
        )
        withTimeoutOrNull(FONT_WAIT) { fonts.joinAll() }
        ready = true
    }
    val direction = if (preferredLanguage() == "ar") LayoutDirection.Rtl else LayoutDirection.Ltr
    if (ready) CompositionLocalProvider(LocalLayoutDirection provides direction, LocalFontFamilyResolver provides faces, content = content)
}

/** The file of [font], or null when it did not arrive. The browser's own errors are no [Exception]. */
private suspend fun fontBytes(font: FontResource): ByteArray? = try {
    getFontResourceBytes(getSystemResourceEnvironment(), font)
} catch (e: CancellationException) {
    throw e
} catch (_: Throwable) {
    null
}

@Composable
private fun preloaded(resource: FontResource, weight: Int): Boolean {
    val font by preloadFont(resource, FontWeight(weight), variationSettings = FontVariation.Settings(FontVariation.weight(weight)))
    return font != null
}
