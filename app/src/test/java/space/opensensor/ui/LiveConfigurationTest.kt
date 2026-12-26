package space.opensensor.ui

import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.LocaleList
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowActivity
import space.opensensor.AppLanguage
import space.opensensor.app.R

/** A theme or language change keeps the activity, whose replacement would show black until its first frame. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class, qualifiers = "en-rGB")
class LiveConfigurationTest {
    private val context = RuntimeEnvironment.getApplication()
    private val defaults = LocaleList.getDefault()

    @After
    fun reset() {
        AppLanguage.chosen = null
        recreated = 0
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

    /** Attached and never created, so nothing asks Hilt. [recreated] counts what would show black. */
    private fun attached() = Robolectric.buildActivity(MainActivity::class.java).get()

    @Test
    @Config(sdk = [31], shadows = [CountsRecreate::class])
    fun aThemeChangeKeepsTheActivityAndResetsTheWindow() {
        val activity = attached()
        activity.window.setBackgroundDrawable(ColorDrawable(Color.MAGENTA))
        RuntimeEnvironment.setQualifiers("+night")
        activity.onConfigurationChanged(activity.resources.configuration)
        assertEquals(activity.getColor(R.color.splash), (shadowOf(activity.window).backgroundDrawable as ColorDrawable).color)
        assertEquals(0, recreated)
    }

    @Test
    @Config(sdk = [31], shadows = [CountsRecreate::class])
    fun aChangeSetsTheDefaultLocaleBeforeTheScreensReadIt() {
        AppLanguage.chosen = "ar"
        val activity = attached()
        // Android puts the phone's own list back on every change.
        LocaleList.setDefault(LocaleList.forLanguageTags("en-GB"))
        // Runs inside super, as the screens do when they read the new configuration.
        var seen = ""
        activity.addOnConfigurationChangedListener { seen = LocaleList.getDefault().toLanguageTags() }
        activity.onConfigurationChanged(activity.resources.configuration)
        assertEquals("ar,en-GB", seen)
        assertEquals(0, recreated)
    }

    @Test
    @Config(sdk = [31], shadows = [CountsRecreate::class])
    fun anotherLeadReplacesTheActivity() {
        val activity = attached()
        AppLanguage.chosen = "ar"
        activity.onConfigurationChanged(activity.resources.configuration)
        assertEquals(1, recreated)
    }

    @Implements(Activity::class)
    class CountsRecreate : ShadowActivity() {
        @Implementation
        override fun recreate() {
            recreated++
        }
    }

    private companion object {
        var recreated = 0
    }
}
