@file:OptIn(ExperimentalWasmJsInterop::class)

package space.opensensor.uitest

import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.await
import kotlinx.coroutines.promise
import kotlinx.coroutines.test.TestResult
import kotlin.js.Promise

/** A test that renders more than one screen. Return the result from the test function. */
@OptIn(DelicateCoroutinesApi::class)
fun renderTests(test: suspend () -> Unit): TestResult = GlobalScope.promise {
    test()
    null
}.unsafeCast<TestResult>()

/** Waits for a rendering and fails as it failed. */
internal suspend fun TestResult.finish() {
    unsafeCast<Promise<JsAny?>>().await<JsAny?>()
}

/** Runs [block] in a browser set to [language], such as `ar` or `ar-EG`. This page alone sees it. */
inline fun <T> inLanguage(language: String, block: () -> T): T {
    val before = browserLanguage()
    setBrowserLanguage(language)
    try {
        return block()
    } finally {
        setBrowserLanguage(before)
    }
}

fun browserLanguage(): String = js("navigator.language")

/** Compose reads the language again on the event. */
fun setBrowserLanguage(language: String): Unit = js(
    """{
    Object.defineProperty(navigator, 'language', { value: language, configurable: true });
    Object.defineProperty(navigator, 'languages', { value: [language], configurable: true });
    window.dispatchEvent(new Event('languagechange'));
    }""",
)
