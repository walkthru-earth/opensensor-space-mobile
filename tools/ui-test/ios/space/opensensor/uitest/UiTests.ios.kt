package space.opensensor.uitest

import kotlinx.coroutines.test.TestResult
import platform.Foundation.NSArgumentDomain
import platform.Foundation.NSUserDefaults
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine

/** A test that renders more than one screen. Return the result from the test function. */
fun renderTests(test: suspend () -> Unit): TestResult {
    // A rendering blocks here, so nothing suspends and the test is over when this returns.
    var result: Result<Unit>? = null
    test.startCoroutine(Continuation(EmptyCoroutineContext) { result = it })
    checkNotNull(result) { "the test is still running" }.getOrThrow()
}

/** The result of a rendering is ready at once here. */
internal fun TestResult.finish() = Unit

/**
 * Runs [block] on a phone set to [language], such as `ar` or `ar-EG`. The argument domain lives in this
 * process only. A stored default would stay on the simulator and reach the tests of every module.
 */
inline fun <T> inLanguage(language: String, block: () -> T): T {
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
