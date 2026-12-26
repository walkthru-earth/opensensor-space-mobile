package space.opensensor

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.LocaleList
import android.view.View
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import space.opensensor.app.R
import java.util.Locale

/** A phone whose first language the app lacks shows the person's next one that it has, not English. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31, 33, 36], application = Application::class)
class PhoneLanguageListTest {
    private val defaults = LocaleList.getDefault()

    @After
    fun reset() {
        LocaleList.setDefault(defaults)
        system(defaults)
    }

    /** Android 12 reads the phone's list here (AppLanguage). */
    @Suppress("DEPRECATION")
    private fun system(list: LocaleList) = with(Resources.getSystem()) {
        updateConfiguration(Configuration(configuration).apply { setLocales(list) }, displayMetrics)
    }

    /** The app on Automatic, on a phone set to [languages]. */
    private fun phone(languages: String): Context {
        val list = LocaleList.forLanguageTags(languages)
        system(list)
        LocaleList.setDefault(list)
        val config = Configuration(RuntimeEnvironment.getApplication().resources.configuration).apply { setLocales(list) }
        return AppLanguage.wrap(RuntimeEnvironment.getApplication().createConfigurationContext(config))
    }

    private fun Context.language() = listOf(
        getString(R.string.locale_tag),
        resources.configuration.locales[0].language,
        Locale.getDefault().language,
        if (resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL) "rtl" else "ltr",
    )

    @Test
    fun frenchThenArabicIsArabic() {
        assertEquals(listOf("ar", "ar", "ar", "rtl"), phone("fr-FR,ar-EG").language())
        assertEquals("ar-EG,fr-FR", LocaleList.getDefault().toLanguageTags())
        assertEquals(listOf("ar", "ar", "ar", "rtl"), phone("fr-FR,ar-EG,en-GB").language())
    }

    @Test
    fun frenchThenEnglishIsEnglish() {
        assertEquals(listOf("en", "en", "en", "ltr"), phone("fr-FR,en-GB,ar-EG").language())
    }

    /** No language of the phone is in the app, so its text is English and nothing is reordered. */
    @Test
    fun onlyFrenchIsEnglishText() {
        assertEquals("en", phone("fr-FR").getString(R.string.locale_tag))
    }
}
