package space.opensensor

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import space.opensensor.app.R
import java.util.Locale

/**
 * One language for the whole app (docs/cross-platform-guide.md, Languages and right to left).
 *
 * Android resources walk the phone's whole language list and take the first language the app
 * ships, so with French then Arabic `res/` answers in Arabic. Compose resources (the shared screens)
 * read only the first locale, `Locale.getDefault()`, and the layout direction follows that first
 * locale too, so the same phone would show English shared screens, left to right, beside Arabic
 * Android screens. [align] moves the locale Android resolved to the front of the list, for this
 * process only. It saves nothing, so an explicit per-app language (Android 13 and later) stays the
 * user's choice. That choice is already first in the list, so [alignDefault] leaves it alone.
 *
 * On Android 12 the system has no per-app language. The app keeps the Settings choice itself and
 * [chosen] leads the list instead (docs/screens.md, Languages).
 */
object AppLanguage {
    /** The language chosen in Settings on Android 12, null for Automatic. Always null on Android 13 and later. */
    @Volatile
    var chosen: String? = null

    /**
     * The language `res/` resolved from the phone's list, read from the `locale_tag` string that
     * each `values*` folder carries.
     */
    fun resolved(context: Context): String = context.resources.getString(R.string.locale_tag)

    /**
     * [locales] with the first locale whose language is [language] moved to the front, or null when
     * it already leads or the list has no such locale (then the default English copy applies and
     * nothing mixes).
     */
    fun reorder(locales: List<Locale>, language: String): List<Locale>? {
        val index = locales.indexOfFirst { it.language == language }
        if (index <= 0) return null
        return listOf(locales[index]) + locales.filterIndexed { i, _ -> i != index }
    }

    /** The list this process runs with, [chosen] first, else the language [resolved] first. */
    fun ordered(phone: List<Locale>, chosen: String?, resolved: String): List<Locale> {
        if (chosen == null) return reorder(phone, resolved) ?: phone
        val lead = phone.firstOrNull { it.language == chosen } ?: Locale.forLanguageTag(chosen)
        return listOf(lead) + phone.filter { it.language != chosen }
    }

    /**
     * The phone's languages. From Android 13 the process default carries the per-app language. Below
     * it the default may already hold an earlier [chosen], so the system's own list is read.
     */
    private fun phoneLocales(): List<Locale> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) LocaleList.getDefault().toList() else Resources.getSystem().configuration.locales.toList()

    /**
     * Sets the process default locales so Compose resources, `Locale.getDefault()` and formatters
     * follow the app's language. [context] carries the phone's own configuration. Call from the
     * Application at start and after each configuration change, because Android resets the default to
     * the phone's list on a change.
     */
    fun alignDefault(context: Context) {
        val ordered = ordered(phoneLocales(), chosen, resolved(context))
        if (ordered != LocaleList.getDefault().toList()) LocaleList.setDefault(LocaleList(*ordered.toTypedArray()))
    }

    /** The locales to put in front of [base]'s own, null when its list already leads with the app's language. */
    fun lead(base: Context): LocaleList? {
        val current = base.resources.configuration.locales.toList()
        val ordered = if (chosen == null) reorder(current, resolved(base)) else ordered(current, chosen, resolved(base))
        return ordered?.let { LocaleList(*it.toTypedArray()) }
    }

    /**
     * [base] with its configuration's locales reordered, so the activity's layout direction and
     * `LocalConfiguration` follow the app's language. Returns [base] when nothing changes. Only the
     * locales are fixed. Light, dark and the rest keep following the phone, because MainActivity
     * lives through a theme change.
     */
    fun wrap(base: Context): Context {
        alignDefault(base)
        val lead = lead(base) ?: return base
        // Zero leaves the text size to the phone. A new Configuration would set it to 1.
        val locales = Configuration().apply {
            fontScale = 0f
            setLocales(lead)
        }
        return base.createConfigurationContext(locales)
    }

    /**
     * The per-app language to hand the system for [tag], empty for Automatic. It keeps the region
     * the person uses with that language, as [ordered] does on Android 12, so dates keep their order.
     * [phone] is the phone's own list, not this app's.
     */
    fun perApp(tag: String?, phone: LocaleList): LocaleList {
        if (tag == null) return LocaleList.getEmptyLocaleList()
        return LocaleList(phone.toList().firstOrNull { it.language == tag } ?: Locale.forLanguageTag(tag))
    }

    private fun LocaleList.toList(): List<Locale> = List(size()) { get(it) }
}
