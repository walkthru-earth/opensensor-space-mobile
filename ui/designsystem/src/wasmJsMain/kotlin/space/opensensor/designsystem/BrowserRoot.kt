package space.opensensor.designsystem

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.unit.LayoutDirection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.resources.FontResource
import org.jetbrains.compose.resources.getFontResourceBytes
import org.jetbrains.compose.resources.getSystemResourceEnvironment
import org.jetbrains.compose.resources.preloadFont
import space.opensensor.designsystem.resources.Res
import space.opensensor.designsystem.resources.cairo
import space.opensensor.designsystem.resources.quicksand
import kotlin.time.Duration.Companion.seconds

/** A page still opens without the bundled faces, in the engine's own Latin face. */
private val FONT_WAIT = 10.seconds

/**
 * What a phone gives every screen and a browser does not. Call it once, around everything the web app shows.
 *
 * The layout runs right to left where the words are Arabic. Compose for web always starts left to right.
 *
 * [content] shows once Quicksand and Cairo are here. A browser fetches them, and text drawn before that
 * changes its face and its width when they arrive. Cairo also becomes the face for letters another face
 * lacks, such as an Arabic place name in an English screen or a file name set in [MonoFamily]. The entry
 * of the web app sets `fontFallbackUrl` to null, so Compose downloads no face from Google, and this is
 * the only one it falls back to.
 */
@Composable
fun BrowserRoot(content: @Composable () -> Unit) {
    val faces = QuicksandWeights.map { preloaded(Res.font.quicksand, it) } + CairoWeights.map { preloaded(Res.font.cairo, it) }
    val latest = remember { mutableStateOf(false) }.apply { value = faces.all { it } }
    val resolver = LocalFontFamilyResolver.current
    var ready by remember { mutableStateOf(false) }
    LaunchedEffect(resolver) {
        try {
            withTimeoutOrNull(FONT_WAIT) {
                resolver.preload(FontFamily(Font("Cairo", getFontResourceBytes(getSystemResourceEnvironment(), Res.font.cairo))))
                snapshotFlow { latest.value }.first { it }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // The font file did not arrive.
        }
        ready = true
    }
    val direction = if (preferredLanguage() == "ar") LayoutDirection.Rtl else LayoutDirection.Ltr
    if (ready) CompositionLocalProvider(LocalLayoutDirection provides direction, content)
}

@Composable
private fun preloaded(resource: FontResource, weight: Int): Boolean {
    val font by preloadFont(resource, FontWeight(weight), variationSettings = FontVariation.Settings(FontVariation.weight(weight)))
    return font != null
}
