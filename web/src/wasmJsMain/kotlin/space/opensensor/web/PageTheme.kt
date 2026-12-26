@file:OptIn(ExperimentalWasmJsInterop::class)

package space.opensensor.web

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import space.opensensor.settings.ThemeChoice

/**
 * Gives the page around the app the theme chosen in Settings. `start.css` follows the system without one. A copy stays
 * in `localStorage` for `start.js`, which cannot read the settings file and draws the page before the app runs.
 */
@Composable
internal fun PageTheme(choice: ThemeChoice) = LaunchedEffect(choice) {
    when (choice) {
        ThemeChoice.SYSTEM -> followSystem()
        ThemeChoice.LIGHT -> setPageTheme("light")
        ThemeChoice.DARK -> setPageTheme("dark")
    }
}

private fun setPageTheme(theme: String): Unit = js(
    """{
    document.documentElement.dataset.theme = theme;
    try { localStorage.setItem('opensensor.theme', theme); } catch (e) {}
    }""",
)

private fun followSystem(): Unit = js(
    """{
    delete document.documentElement.dataset.theme;
    try { localStorage.removeItem('opensensor.theme'); } catch (e) {}
    }""",
)
