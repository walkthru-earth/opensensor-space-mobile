package space.opensensor.ui.components

import android.app.LocaleManager
import android.content.Context
import android.content.res.Resources
import android.icu.util.LocaleData
import android.icu.util.ULocale
import android.os.Build
import androidx.compose.runtime.staticCompositionLocalOf
import space.opensensor.units.UnitFormatter
import space.opensensor.units.UnitSystem
import java.util.Locale

/**
 * The display units for every reading, provided once by [space.opensensor.ui.MainActivity]
 * from the Settings choice. Conversion happens in `:core:units`. Stored data stays SI.
 */
val LocalUnits = staticCompositionLocalOf { UnitFormatter.Metric }

/**
 * The Settings choice resolved to METRIC or IMPERIAL. Automatic follows ICU's measurement system for
 * the phone's own first locale, never the app language, whose tag may carry no region (US for the United States, Liberia and Myanmar, and honours a `-u-ms-`
 * override), falling back to the region code.
 */
fun resolveUnits(choice: UnitSystem, context: Context): UnitSystem {
    if (choice != UnitSystem.AUTO) return choice
    val locale = ULocale.forLocale(phoneLocale(context))
    return runCatching { if (LocaleData.getMeasurementSystem(locale) == LocaleData.MeasurementSystem.US) UnitSystem.IMPERIAL else UnitSystem.METRIC }
        .getOrElse { UnitSystem.forRegion(locale.country) }
}

/** The first locale of the phone itself. A per-app language never changes it. */
private fun phoneLocale(context: Context): Locale = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
    context.getSystemService(LocaleManager::class.java).systemLocales[0]
} else {
    Resources.getSystem().configuration.locales[0]
}
