package space.opensensor.settings

import platform.Foundation.NSArgumentDomain
import platform.Foundation.NSUserDefaults

/** Runs [block] on a phone set to [language], such as `ar-EG`. The argument domain lives in this process only. */
internal fun <T> onPhoneIn(language: String, block: () -> T): T {
    val defaults = NSUserDefaults.standardUserDefaults
    val before = defaults.volatileDomainForName(NSArgumentDomain)
    defaults.removeVolatileDomainForName(NSArgumentDomain)
    defaults.setVolatileDomain(before + mapOf("AppleLanguages" to listOf(language), "AppleLocale" to language.replace('-', '_')), NSArgumentDomain)
    try {
        return block()
    } finally {
        defaults.removeVolatileDomainForName(NSArgumentDomain)
        defaults.setVolatileDomain(before, NSArgumentDomain)
    }
}
