package space.opensensor.ui

import android.app.Application
import android.content.ComponentName
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.LocaleList
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import space.opensensor.AppLanguage

/** A theme or language change keeps the activity, whose replacement would show black until its first frame. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class, qualifiers = "en-rGB")
class LiveConfigurationTest {
    private val context = RuntimeEnvironment.getApplication()
    private val defaults = LocaleList.getDefault()

    @After
    fun reset() {
        AppLanguage.chosen = null
        LocaleList.setDefault(defaults)
    }

    @Test
    fun mainActivityHandlesThemeAndLanguageAndNothingElse() {
        val info = context.packageManager.getActivityInfo(ComponentName(context, MainActivity::class.java), 0)
        // Android adds the two of the SIM card to every activity.
        val always = ActivityInfo.CONFIG_MCC or ActivityInfo.CONFIG_MNC
        // The first language change of a start also reports a new screen layout (Android 16, OnePlus 7 Pro).
        val live = ActivityInfo.CONFIG_UI_MODE or ActivityInfo.CONFIG_LOCALE or ActivityInfo.CONFIG_LAYOUT_DIRECTION or ActivityInfo.CONFIG_SCREEN_LAYOUT
        assertEquals(live, info.configChanges and always.inv())
    }

    @Test
    fun aPhoneThatLeadsWithTheAppsLanguageNeedsNoLead() = assertNull(AppLanguage.lead(context))

    /** Android 12 with Arabic chosen in Settings. The locales are fixed there, dark mode and the text size are not. */
    @Test
    @Config(sdk = [31])
    fun aLeadFixesOnlyTheLocales() {
        AppLanguage.chosen = "ar"
        assertEquals("ar,en-GB", AppLanguage.lead(context)?.toLanguageTags())
        val wrapped = AppLanguage.wrap(context)
        RuntimeEnvironment.setQualifiers("+night")
        RuntimeEnvironment.setFontScale(1.5f)
        val now = wrapped.resources.configuration
        assertEquals("ar", now.locales[0].toLanguageTag())
        assertEquals(Configuration.UI_MODE_NIGHT_YES, now.uiMode and Configuration.UI_MODE_NIGHT_MASK)
        assertEquals(1.5f, now.fontScale)
    }
}
