@file:OptIn(ExperimentalWasmJsInterop::class)

package space.opensensor.settings

import androidx.compose.runtime.Composable

internal actual fun phoneDetails(): PhoneDetails = browserDetails(userAgent(), touchPoints())

/**
 * The browser with its main version, and the system by name alone. Browsers no longer tell its real version.
 * Safari on an iPad says it is a Mac when it asks for desktop sites, its default. No Mac has a touch screen.
 */
internal fun browserDetails(userAgent: String, touchPoints: Int): PhoneDetails {
    val named = Systems.firstOrNull { (mark, _) -> mark in userAgent }?.second ?: "unknown"
    val system = if (named == "macOS" && touchPoints > 1) "iPadOS" else named
    val browser = Browsers.firstNotNullOfOrNull { (mark, name) -> Regex("$mark/(\\d+)").find(userAgent)?.let { "$name ${it.groupValues[1]}" } } ?: "unknown"
    return PhoneDetails(system, browser, "Browser")
}

// The first match counts. Edge and Opera also say Chrome, Android also says Linux and an iPhone also says Mac OS X.
private val Systems = listOf("Windows" to "Windows", "Android" to "Android", "iPhone" to "iOS", "iPad" to "iPadOS", "CrOS" to "ChromeOS", "Mac OS X" to "macOS", "Linux" to "Linux")
private val Browsers = listOf("Edg(?:A|iOS)?" to "Edge", "OPR" to "Opera", "SamsungBrowser" to "Samsung Internet", "(?:Firefox|FxiOS)" to "Firefox", "(?:Chrome|CriOS)" to "Chrome", "Version" to "Safari")

@Composable
internal actual fun rememberOpenMail(): (url: String, onFailed: () -> Unit) -> Unit = { url, onFailed ->
    openAddress(url)
    onFailed()
}

private fun userAgent(): String = js("navigator.userAgent")

private fun touchPoints(): Int = js("navigator.maxTouchPoints || 0")

/** The page stays, since a mail address hands over to another app. */
private fun openAddress(url: String): Unit = js("{ location.href = url; }")
