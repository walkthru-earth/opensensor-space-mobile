@file:OptIn(ExperimentalWasmJsInterop::class)

package space.opensensor.units

/** The region of the browser's first language. A language without a region, such as `en`, is metric. */
actual fun systemUnitSystem(): UnitSystem = UnitSystem.forRegion(browserRegion())

private fun browserRegion(): String? = js("(() => { try { return new Intl.Locale(navigator.language).region ?? null } catch (e) { return null } })()")
