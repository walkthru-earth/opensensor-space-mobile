package space.opensensor.designsystem

import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.intl.Locale
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.jetbrains.compose.resources.Font
import org.jetbrains.compose.resources.FontResource
import space.opensensor.designsystem.resources.Res
import space.opensensor.designsystem.resources.cairo
import space.opensensor.designsystem.resources.quicksand

/** Tabular figures where a font has them, so live numbers do not jitter as digits change. */
const val TABULAR = "tnum"

/** The one fixed width face, for file names, endpoints, frames and logs. Screens reach it through [mono]. */
val MonoFamily: FontFamily = FontFamily.Monospace

/** [this] style set in [MonoFamily], for a text that is a code as a whole ([codeDirection]). */
@Composable
fun TextStyle.mono(): TextStyle = copy(fontFamily = MonoFamily).codeDirection()

/**
 * [this] style for an address, a hash, a path, a file name or other code that runs left to right in every language.
 * In a line read from right to left `12:AB:34` draws as `AB:34:12`. The text stays at the side where the page starts
 * and gets no marks, so a copy of it is plain. For a code inside a sentence use [drawnValue], for a block of several
 * lines or a line that scrolls sideways use [LeftToRight].
 */
@Composable
fun TextStyle.codeDirection(): TextStyle =
    if (LocalLayoutDirection.current == LayoutDirection.Rtl) copy(textDirection = TextDirection.Ltr, textAlign = TextAlign.Right) else this

/**
 * [content] laid out from left to right in every language, for a block of code or a line that scrolls sideways. It
 * opens at the start of its lines and keeps their indents, where a line set at the right would open at its end.
 */
@Composable
fun LeftToRight(content: @Composable () -> Unit) = CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr, content = content)

/**
 * Shared line and scale limits so system font scaling up to 200 percent wraps instead of clipping
 * headings, labels, and display numerals on 320 dp phones. Labels that fit to one line use
 * [FitText] and [FitTextLimits].
 */
object TypographyLimits {
    val EyebrowMaxLines: Int = 2
    val StatLabelMaxLines: Int = 3
    val StatValueMaxLines: Int = 2
    val TickingMaxLines: Int = 2

    /**
     * Maximum effective scale multiplier for display numerals (`displayLarge` 84 sp, `displayMedium`
     * 48 sp, `displaySmall` 32 sp). Body, label, title, and headline styles scale all the way to 200
     * percent (`fontScale = 2.0f`), while display numerals cap at 1.35x in converted `dp` so 3-digit
     * readings fit on 320 dp screens without horizontal clipping. The Android 14 and later non-linear
     * tables stay under the cap, so it holds linear scales such as iOS's.
     */
    val MaxDisplayFontScale: Float = 1.35f
}

/**
 * Caps a display numeral of [baseSp] at [TypographyLimits.MaxDisplayFontScale] times [baseSp] dp,
 * measured through [density]'s own `sp` to `dp` converter (the Android 14 and later non-linear
 * tables on Android, a linear scale on iOS). Below the cap the numeral follows the system scale.
 * Both converters only grow text above scale 1.0, so it never renders smaller than its 1.0x `dp`
 * size there. `DisplayFontScaleTest` pins that against every real Android table.
 */
fun clampedDisplaySizeSp(baseSp: Float, density: Density): TextUnit = with(density) {
    baseSp.sp.toDp().coerceAtMost((baseSp * TypographyLimits.MaxDisplayFontScale).dp).toSp()
}

/** The display numeral sizes at font scale 1.0, in sp (equal to dp there). */
object DisplaySizes {
    const val LARGE: Int = 84
    const val MEDIUM: Int = 48
    const val SMALL: Int = 32
}

/**
 * The size of [style] at font scale 1.0. [brandTypography] has already clamped its display styles
 * for the current scale (`displaySmall` is 21.6 sp at scale 2.0), so a display style resolves to its
 * [DisplaySizes] token. Every other style scales linearly, so its own sp is its 1.0 size.
 *
 * A display style is known by its clamped size with tabular figures, the two things a caller keeps
 * when it copies one to change the line height, colour or weight (#154).
 */
fun Typography.oneScaleSize(style: TextStyle): TextUnit {
    if (style.fontFeatureSettings != TABULAR) return style.fontSize
    val display = listOf(displayLarge to DisplaySizes.LARGE, displayMedium to DisplaySizes.MEDIUM, displaySmall to DisplaySizes.SMALL)
    val match = display.firstOrNull { (token, _) -> token.fontFeatureSettings == TABULAR && token.fontSize == style.fontSize }
    return match?.second?.sp ?: style.fontSize
}

/** Quicksand's variable `wght` axis (300 to 700). */
internal val QuicksandWeights = listOf(300, 400, 500, 600, 700)

/** The Cairo weights the type scale uses (its `wght` axis runs 200 to 1000). */
internal val CairoWeights = listOf(400, 500, 600, 700, 800)

/**
 * One bundled variable TTF per face, pinned to each weight through the `wght` axis. Compose
 * resources pass [FontVariation.Settings] to Android's `Typeface` builder and to Skia's
 * `Typeface.makeClone` on iOS, and the font cache key includes the weight and the settings, so
 * every weight is its own instance on every platform.
 */
@Composable
private fun variableFamily(resource: FontResource, weights: List<Int>): FontFamily = FontFamily(
    weights.map { weight ->
        Font(
            resource,
            weight = FontWeight(weight),
            variationSettings = FontVariation.Settings(FontVariation.weight(weight)),
        )
    },
)

/**
 * Quicksand, the website's heading and body face (`app/globals.css`, `--font-quicksand`), bundled
 * as the OFL variable TTF from google/fonts `ofl/quicksand`. The app works offline, so nothing is
 * downloaded at runtime. The license text ships in `composeResources/files/licenses/`.
 */
@Composable
fun quicksandFontFamily(): FontFamily = variableFamily(Res.font.quicksand, QuicksandWeights)

/**
 * Cairo, the website's Arabic face (`--font-cairo`), the OFL variable TTF `Cairo[slnt,wght].ttf`
 * version 3.130 from google/fonts `ofl/cairo` with its `slnt` axis pinned to 0 by fontTools 4.63.0
 * (`fonttools varLib.instancer Cairo[slnt,wght].ttf slnt=0`). The full weight axis, every glyph and
 * every OpenType feature stay, and the file drops from 599,548 to 316,644 bytes. Used
 * for the whole UI when the language is written in Arabic script or the layout runs right to left.
 *
 * It also sets the big numbers. Quicksand has proportional digits and no `tnum` feature, so a
 * 10-second reading would shift sideways as it changes. Cairo's Latin digits all share one advance
 * width, which keeps live values still without a system font that breaks the brand look.
 */
@Composable
fun cairoFontFamily(): FontFamily = variableFamily(Res.font.cairo, CairoWeights)

/** Cairo's tall Arabic ascent and descent would pad big numbers, so trim the line box to the digits. */
private val TrimmedNumbers = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.Both)

private val ArabicScriptLanguages = setOf("ar", "fa", "ur", "ps", "ckb", "sd", "ug")

/**
 * Languages written in Arabic script get Cairo for all text. Accepts a bare ISO 639 code or a
 * BCP 47 tag such as `ar-EG` or `ckb_IQ`.
 */
fun usesArabicScript(language: String): Boolean =
    language.substringBefore('-').substringBefore('_').lowercase() in ArabicScriptLanguages

/**
 * Cairo sets the text when the language is written in Arabic script or the layout runs right to
 * left. Latin left-to-right languages keep Quicksand.
 */
fun usesCairoText(language: String, direction: LayoutDirection): Boolean =
    usesArabicScript(language) || direction == LayoutDirection.Rtl

/**
 * The app's locale, read where Compose resources read it (`Locale.current`), so the font and every
 * template label always match the strings on screen. Each platform first moves the language its own
 * resources resolved to the front (Android `AppLanguage`, iOS `AppLanguage` in `AppDelegate.swift`),
 * so a phone set to French then Arabic gets Arabic strings, Cairo and a right-to-left layout together.
 * Compose 1.13 deprecates `Locale.current` for `LocalLocale`, but Compose Multiplatform 1.13.0
 * resources still pick strings by `Locale.current`, so this is the one place that reads it.
 */
@Suppress("DEPRECATION")
@Composable
fun appLocale(): Locale = Locale.current

/** The language of [appLocale]. */
@Composable
fun preferredLanguage(): String = appLocale().language

/**
 * The type scale. Headings are bold and rounded like the website (`.brand-page h1..h4` are weight
 * 700 with slightly negative tracking). Body text stays at Material sizes for a phone. Display
 * styles carry numbers and use [numbers], capping their rendered `dp` size through [density] at
 * [TypographyLimits.MaxDisplayFontScale] times their 1.0x size ([clampedDisplaySizeSp]).
 *
 * With [arabicScript] no style is tightened. Arabic letters join, and Android measures a joined word with
 * negative tracking narrower than it draws it, so a title with room to spare lost its last letter.
 */
fun brandTypography(text: FontFamily, numbers: FontFamily, density: Density = Density(1f, 1f), arabicScript: Boolean = false): Typography {
    val base = Typography()
    fun tight(tracking: Double) = if (arabicScript) 0.sp else tracking.sp
    fun TextStyle.brand(weight: FontWeight) = copy(fontFamily = text, fontWeight = weight)
    fun number(weight: FontWeight, size: Int, lineHeight: Int, tracking: Double): TextStyle {
        val clampedFontSize = clampedDisplaySizeSp(size.toFloat(), density)
        val scaleRatio = clampedFontSize.value / size.toFloat()
        return TextStyle(
            fontFamily = numbers,
            fontWeight = weight,
            fontSize = clampedFontSize,
            lineHeight = (lineHeight * scaleRatio).sp,
            letterSpacing = tight(tracking * scaleRatio),
            fontFeatureSettings = TABULAR,
            lineHeightStyle = TrimmedNumbers,
        )
    }

    // Every style breaks only between words and never hyphenates. Sentences use the paragraph
    // strategy, numbers, headings, titles and labels the heading one (FitText.kt).
    fun TextStyle.words(heading: Boolean) =
        copy(lineBreak = if (heading) LineBreak.Heading else LineBreak.Paragraph, hyphens = Hyphens.None)
    val styles = Typography(
        displayLarge = number(FontWeight.ExtraBold, DisplaySizes.LARGE, 88, -2.0),
        displayMedium = number(FontWeight.Bold, DisplaySizes.MEDIUM, 54, -1.0),
        displaySmall = number(FontWeight.SemiBold, DisplaySizes.SMALL, 38, -0.5),
        headlineLarge = base.headlineLarge.brand(FontWeight.Bold).copy(letterSpacing = tight(-0.5)),
        headlineMedium = base.headlineMedium.brand(FontWeight.Bold).copy(letterSpacing = tight(-0.4)),
        headlineSmall = base.headlineSmall.brand(FontWeight.Bold),
        titleLarge = base.titleLarge.brand(FontWeight.Bold),
        titleMedium = base.titleMedium.brand(FontWeight.Bold),
        titleSmall = base.titleSmall.brand(FontWeight.Bold),
        bodyLarge = base.bodyLarge.brand(FontWeight.Medium),
        bodyMedium = base.bodyMedium.brand(FontWeight.Medium),
        bodySmall = base.bodySmall.brand(FontWeight.Medium),
        labelLarge = base.labelLarge.brand(FontWeight.Bold),
        labelMedium = base.labelMedium.brand(FontWeight.Bold),
        labelSmall = base.labelSmall.brand(FontWeight.Bold).copy(letterSpacing = 0.8.sp),
    )
    return styles.copy(
        displayLarge = styles.displayLarge.words(heading = true),
        displayMedium = styles.displayMedium.words(heading = true),
        displaySmall = styles.displaySmall.words(heading = true),
        headlineLarge = styles.headlineLarge.words(heading = true),
        headlineMedium = styles.headlineMedium.words(heading = true),
        headlineSmall = styles.headlineSmall.words(heading = true),
        titleLarge = styles.titleLarge.words(heading = true),
        titleMedium = styles.titleMedium.words(heading = true),
        titleSmall = styles.titleSmall.words(heading = true),
        bodyLarge = styles.bodyLarge.words(heading = false),
        bodyMedium = styles.bodyMedium.words(heading = false),
        bodySmall = styles.bodySmall.words(heading = false),
        labelLarge = styles.labelLarge.words(heading = true),
        labelMedium = styles.labelMedium.words(heading = true),
        labelSmall = styles.labelSmall.words(heading = true),
    )
}

/**
 * The brand type scale for the current locale and [density]. Quicksand text, or Cairo for
 * Arabic-script languages and right-to-left layouts, with Cairo display numbers either way.
 */
@Composable
fun rememberBrandTypography(
    arabicScript: Boolean = usesCairoText(preferredLanguage(), LocalLayoutDirection.current),
    density: Density = LocalDensity.current,
): Typography {
    val quicksand = quicksandFontFamily()
    val cairo = cairoFontFamily()
    return remember(arabicScript, quicksand, cairo, density) {
        brandTypography(text = if (arabicScript) cairo else quicksand, numbers = cairo, density = density, arabicScript = arabicScript)
    }
}
