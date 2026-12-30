package space.opensensor

import android.app.UiModeManager
import org.junit.Assert.assertEquals
import org.junit.Test
import space.opensensor.settings.ThemeChoice

/** What the system is told for each theme of Settings (docs/screens.md, Theme). */
class AppThemeTest {
    @Test
    fun systemHandsTheNightModeBackToThePhone() {
        assertEquals(
            listOf(UiModeManager.MODE_NIGHT_AUTO, UiModeManager.MODE_NIGHT_NO, UiModeManager.MODE_NIGHT_YES),
            ThemeChoice.entries.map { it.nightMode },
        )
    }
}
