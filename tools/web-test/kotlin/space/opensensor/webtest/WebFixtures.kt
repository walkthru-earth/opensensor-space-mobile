@file:OptIn(ExperimentalWasmJsInterop::class)

package space.opensensor.webtest

/**
 * The bytes of [path] in the folder a module gave `webTestFixtures`, which Karma serves as `/fixtures/`
 * (`tools/web-test/karma.config.d`). The request is synchronous, as the shared tests read fixtures
 * without suspending. A browser allows that for text only, so each byte arrives as one character.
 */
internal fun webFixtureBytes(path: String): ByteArray {
    val text = fetchText("/fixtures/" + path.split('/').joinToString("/", transform = ::encodeSegment)) ?: error("no fixture $path")
    return ByteArray(text.length) { text[it].code.toByte() }
}

private fun encodeSegment(segment: String): String = js("encodeURIComponent(segment)")

private fun fetchText(url: String): String? = js(
    """{
    const request = new XMLHttpRequest();
    request.open("GET", url, false);
    request.overrideMimeType("text/plain; charset=x-user-defined");
    request.send();
    return request.status === 200 ? request.responseText : null;
    }""",
)
