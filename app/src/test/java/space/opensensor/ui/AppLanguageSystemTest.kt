package space.opensensor.ui

import android.app.Application
import android.app.LocaleManager
import android.os.LocaleList
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import space.opensensor.AppLanguage
import space.opensensor.settings.LanguageControl
import space.opensensor.ui.settings.rememberSystemLanguageControl

/** The per-app language from Android 13, which the system keeps. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en-rGB")
class AppLanguageSystemTest {
    private val context = RuntimeEnvironment.getApplication()

    private fun picked(tag: String?, vararg phone: String) = AppLanguage.perApp(tag, LocaleList.forLanguageTags(phone.joinToString(","))).toLanguageTags()

    @Test
    fun theChoiceKeepsThePhonesRegionForThatLanguage() {
        assertEquals("en-GB", picked("en", "en-GB"))
        assertEquals("en-GB", picked("en", "ar-EG", "en-GB", "en-US"))
        assertEquals("ar-MA", picked("ar", "en-GB", "ar-MA"))
        assertEquals("ar", picked("ar", "en-GB"))
        assertEquals("", picked(null, "en-GB"))
    }

    /** Picking the phone's own first language on the system page changes no configuration. */
    @Test
    fun theRowReadsTheChoiceAgainOnReturn() {
        var control: LanguageControl? = null
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        activity.get().setContent { control = rememberSystemLanguageControl() }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(null, control?.current)

        activity.pause()
        context.getSystemService(LocaleManager::class.java).applicationLocales = LocaleList.forLanguageTags("en-GB")
        activity.resume()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("en-GB", control?.current)
    }
}
