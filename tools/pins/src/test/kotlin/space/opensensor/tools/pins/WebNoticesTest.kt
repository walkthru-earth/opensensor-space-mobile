package space.opensensor.tools.pins

import kotlin.test.Test
import kotlin.test.assertEquals

/** Gradle lists no npm package, so the notices of the web app name each one by hand in `config/aboutlibraries-web/`. */
class WebNoticesTest {
    @Test
    fun everyNpmPackageOfTheWebAppIsListedAtItsVersion() {
        // A key is `"@js-joda/core@3.2.0":`. The part after the last @ is the version asked for.
        val locked = Regex("""(?m)^"?((?:@[^/\s"]+/)?[^@\s"]+)@[^\n]*:\n\s+version "([^"]+)"""").findAll(Repo.text("kotlin-js-store/wasm/yarn.lock"))
            .associate { it.groupValues[1] to it.groupValues[2] }
        fun field(text: String, name: String) = Regex(""""$name": "([^"]+)"""").find(text)!!.groupValues[1]
        val listed = Repo.files("config/aboutlibraries-web/libraries") { it.extension == "json" }.map { it.readText() }.associate { field(it, "uniqueId") to field(it, "artifactVersion") }
        // Code inside those packages and inside Skiko.
        assertEquals(locked + mapOf("moment-timezone" to "0.5.2", "emscripten" to "4.0.7"), listed)
    }
}
