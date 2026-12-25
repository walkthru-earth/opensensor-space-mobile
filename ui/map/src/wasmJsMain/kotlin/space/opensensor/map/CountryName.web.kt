@file:OptIn(ExperimentalWasmJsInterop::class)

package space.opensensor.map

actual fun countryName(code: String, languageTag: String): String = regionName(code, languageTag) ?: code

/** Null for a code or a language `Intl` refuses. */
private fun regionName(code: String, languageTag: String): String? =
    js("(() => { try { return new Intl.DisplayNames([languageTag], { type: 'region' }).of(code) || null } catch (e) { return null } })()")
