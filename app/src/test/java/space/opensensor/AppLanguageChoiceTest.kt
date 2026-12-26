package space.opensensor

import android.app.Application
import android.content.res.Configuration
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

/** The language chosen in Settings on Android 12, where the app keeps it (AppLanguage). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], application = Application::class, qualifiers = "en-rGB")
class AppLanguageChoiceTest {
    private val context = RuntimeEnvironment.getApplication()
    private val defaults = LocaleList.getDefault()

    @After
    fun reset() {
        AppLanguage.chosen = null
        LocaleList.setDefault(defaults)
    }

    @Test
    fun arabicTurnsAnEnglishPhoneRightToLeftWithArabicStrings() {
        AppLanguage.chosen = "ar"
        val wrapped = AppLanguage.wrap(context)
        assertEquals(View.LAYOUT_DIRECTION_RTL, wrapped.resources.configuration.layoutDirection)
        assertEquals("ar", wrapped.getString(R.string.locale_tag))
        assertEquals("ar", Locale.getDefault().language)
    }

    @Test
    fun automaticFollowsThePhoneAgain() {
        AppLanguage.chosen = "ar"
        AppLanguage.alignDefault(context)
        AppLanguage.chosen = null
        val wrapped = AppLanguage.wrap(context)
        assertEquals(View.LAYOUT_DIRECTION_LTR, wrapped.resources.configuration.layoutDirection)
        assertEquals("en", wrapped.getString(R.string.locale_tag))
        assertEquals("en", Locale.getDefault().language)
    }

    @Test
    fun theChoiceLeadsAndKeepsThePhonesRegionForThatLanguage() {
        val phone = listOf("en-GB", "ar-MA").map(Locale::forLanguageTag)
        assertEquals(listOf("ar-MA", "en-GB"), AppLanguage.ordered(phone, "ar", "en").map(Locale::toLanguageTag))
        assertEquals(listOf("ar", "en-GB"), AppLanguage.ordered(phone.take(1), "ar", "en").map(Locale::toLanguageTag))
        assertEquals(listOf("en-GB", "ar-MA"), AppLanguage.ordered(phone, null, "en").map(Locale::toLanguageTag))
    }
}
