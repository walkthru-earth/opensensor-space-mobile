package space.opensensor.tools.pins

import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** `tools/web_site.py` and `tools/check_web_bundle.py` on a small stand-in for the production files of `:web`. */
class WebSiteTest {
    private val temp: File = createTempDirectory("web-site").toFile()

    private val resources = "web/src/wasmJsMain/resources"
    private val words = "composeResources/space.opensensor.discover.resources/values/strings.commonMain.cvr"
    private val places = "composeResources/space.opensensor.map.resources/files/places/countries.parquet"

    @AfterTest
    fun cleanUp() {
        temp.deleteRecursively()
    }

    /** The files of a build, with the page as it is in the checkout. */
    private fun build(version: String, change: File.() -> Unit = {}): File = File(temp, "files-$version-${temp.list().size}").apply {
        write("index.html", Repo.text("$resources/index.html").replace("@VERSION@", version))
        write("404.html", Repo.text("$resources/404.html"))
        for (name in listOf("start.css", "icon.png", "opensensor.js", "opfs-worker.js", "map-worker.js", "38.js", words)) write(name, name)
        write("start.js", Repo.text("$resources/start.js"))
        write(places, "PAR1 outlines PAR1")
        write(APP, "WebDiscoverPrefs of $version")
        for (other in 1..4) write("${other}123456789abcdef0123.wasm", "wasm $other")
        change()
    }

    private fun File.write(name: String, text: String) = File(this, name).apply { parentFile.mkdirs() }.writeText(text)

    private fun run(vararg command: String): Pair<Int, String> {
        val process = ProcessBuilder("python3", *command).redirectErrorStream(true).apply { environment()["PYTHONDONTWRITEBYTECODE"] = "1" }.start()
        val said = process.inputStream.bufferedReader().readText()
        return process.waitFor() to said
    }

    private fun layOut(files: File, previous: File? = null): Pair<File, Pair<Int, String>> {
        val site = File(temp, "site-${temp.list().size}")
        return site to run(Repo.file("tools/web_site.py").path, files.path, site.path, *(if (previous == null) emptyArray() else arrayOf("--previous", previous.path)))
    }

    private fun site(files: File, previous: File? = null): File = layOut(files, previous).let { (site, ran) -> site.also { assertEquals(0, ran.first, ran.second) } }

    private fun check(site: File, publish: Boolean = true) = run(Repo.file("tools/check_web_bundle.py").path, site.path, *(if (publish) arrayOf("--publish") else emptyArray()))

    private fun assertRefused(because: String, site: File) = check(site).let { (code, said) -> assertTrue(code == 1 && because in said, "$code $said") }

    private fun builds(site: File): Set<String> = File(site, "builds").list().toSet()

    private fun opened(site: File): String = Regex("""src="builds/([^/]+)/start\.js"""").find(File(site, "index.html").readText())!!.groupValues[1]

    @Test
    fun onlyThePagesHaveAFixedAddress() {
        val site = site(build("1.2.3"))
        assertEquals(setOf("index.html", "404.html", "builds"), site.list().toSet())
        assertTrue(opened(site).startsWith("1.2.3-"), opened(site))
        val folder = File(site, "builds/${opened(site)}")
        assertTrue(File(folder, words).isFile && File(folder, "38.js").isFile)
        assertEquals(0, check(site).first, check(site).second)
    }

    @Test
    fun theBuildBeforeStaysAndTheOneBeforeThatGoes() {
        val first = site(build("1"))
        val second = site(build("2"), previous = first)
        val third = site(build("3"), previous = second)
        assertEquals(setOf(opened(first), opened(second)), builds(second))
        assertEquals(setOf(opened(second), opened(third)), builds(third))
        assertEquals(0, check(third).first, check(third).second)
        // The same build again changes nothing.
        assertEquals(builds(third), builds(site(build("3"), previous = third)))
    }

    @Test
    fun aChangedFileMakesAnotherBuildAndNeedsAnotherVersion() {
        val online = site(build("1"))
        val changed = build("1") { write(words, "other words") }
        assertNotEquals(opened(online), opened(site(changed)))
        val (code, said) = layOut(changed, previous = online).second
        assertTrue(code != 0 && "give this build a new version" in said, "$code $said")
    }

    @Test
    fun theSiteThatIsOnlineIsNeverOverwritten() {
        val online = site(build("1"))
        val (code, _) = run(Repo.file("tools/web_site.py").path, build("2").path, online.path, "--previous", online.path)
        assertTrue(code != 0)
        assertEquals(0, check(online).first)
    }

    @Test
    fun aBuildWithFilesOfAnotherIsRefused() {
        val site = site(build("1"))
        File(site, "builds/${opened(site)}/$words").writeText("words of another build")
        assertRefused("is not the build it was", site)
    }

    @Test
    fun aFileOutsideItsBuildIsRefused() = assertRefused("outside builds/", site(build("1")).apply { write("opensensor.js", "x") })

    @Test
    fun aBuildToPublishNeedsAVersion() {
        val site = site(build("dev"))
        assertRefused("set OPENSENSOR_VERSION_NAME", site)
        assertEquals(0, check(site, publish = false).first)
    }

    @Test
    fun aPathOfTheComputerThatBuiltItIsRefused() {
        for (path in listOf("/Users/someone/code/Main.kt", "/home/someone/code/Main.kt", "${Repo.file("web")}/src/Main.kt")) {
            assertRefused("paths of the computer", site(build("1") { write("574.js", "File '<web>$path'") }))
        }
        // A gate without a version refuses them too, so none passes here and fails on CI. Only the names of private functions
        // hold them then, in a wasm file.
        val own = "<walkthru-earth.core:storage>${Repo.file("web")}/src/Main.kt"
        for (text in listOf("file://${Repo.file("web")}/x.mjs", own)) assertEquals(1, check(site(build("dev") { write("574.js", text) }), publish = false).first, text)
        val named = { version: String -> site(build(version) { File(this, APP).writeBytes(wasm(IMPORTS to own, DATA to "WebDiscoverPrefs")) }) }
        assertEquals(0, check(named("dev"), publish = false).first, check(named("dev"), publish = false).second)
        assertRefused("paths of the computer", named("1"))
        // Text of the app that only looks like such a name.
        for (file in listOf(wasm(IMPORTS to own, DATA to "WebDiscoverPrefs $own"), "WebDiscoverPrefs $own".encodeToByteArray())) {
            val (code, said) = check(site(build("dev") { File(this, APP).writeBytes(file) }), publish = false)
            assertTrue(code == 1 && "paths of the computer" in said, "$code $said")
        }
        // The build machines of Skia and MapLibre, in their published files.
        val site = site(build("1") { write("574.js", "/home/runner/.cargo/registry/x.rs /Users/runner/_work/mln/x.cpp /home/web_user") })
        assertEquals(0, check(site).first, check(site).second)
    }

    @Test
    fun readingsAreRefusedInAnyFormat() {
        val names = listOf("cells.parquet", "cells.parquet.gz", "cells.json", "cells.csv").flatMap { listOf(it, "composeResources/space.opensensor.map.resources/files/places/$it") }
        for (name in names) assertRefused("Add it to ALLOWED", site(build("1") { write(name, "x") }))
        assertRefused("cells file", site(build("1") { write(places, "PAR1 h3_index PAR1") }))
    }

    @Test
    fun theBuildBeforeIsJudgedByItsChecksumsAndNotByTheRulesOfToday() {
        // Made when the rules were others. It has a file ALLOWED does not name, one wasm file less, and no icon.
        val old = build("1") {
            write("engine.dat", "x")
            File(this, "1123456789abcdef0123.wasm").delete()
            File(this, "icon.png").delete()
        }
        val site = site(build("2"), previous = site(old))
        assertEquals(0, check(site).first, check(site).second)
        val before = File(site, "builds/${builds(site).single { it.startsWith("1-") }}")
        File(before, "engine.dat").writeText("y")
        assertRefused("is not the build it was", site)
    }

    @Test
    fun theBuildBeforeShipsNoDemoAndNoReadings() {
        assertRefused("carries the demo sensor", site(build("2"), previous = site(build("1") { write("574.js", "DemoSensor") })))
        assertRefused("cells file", site(build("2"), previous = site(build("1") { write("cells.parquet", "PAR1 h3_index PAR1") })))
    }

    @Test
    fun aResourcePathIsNotProofThatTheAppIsReadable() =
        assertRefused("so the demo scan sees nothing", site(build("1") { write(APP, "composeResources/space.opensensor.web.resources/values") }))

    @Test
    fun aMissingFileASourceMapAndTheDemoAreRefused() {
        assertRefused("has no icon.png", site(build("1") { File(this, "icon.png").delete() }))
        assertRefused("has 4 wasm files", site(build("1") { File(this, "1123456789abcdef0123.wasm").delete() }))
        assertRefused("source map", site(build("1") { write("opensensor.js.map", "{}") }))
        assertRefused("carries the demo sensor", site(build("1") { write("574.js", "DemoSensor") }))
    }

    @Test
    fun aChangedScriptOf404NeedsItsHash() =
        assertRefused("the hash is sha256-", site(build("1") { write("404.html", Repo.text("$resources/404.html").replace("var name", "let name")) }))

    @Test
    fun aScriptIsFoundHoweverItIsWritten() {
        for (tag in listOf("<script type=\"module\">", "<SCRIPT>", "<script\n>", "<Script defer >")) {
            val page = Repo.text("$resources/404.html")
            assertRefused("the hash is sha256-", site(build("1") { write("404.html", page.replace("</body>", "${tag}alert(1)</script ></body>")) }))
            assertRefused("a script in the page", site(build("1") { write("index.html", Repo.text("$resources/index.html").replace("@VERSION@", "1").replace("</body>", "${tag}alert(1)</SCRIPT></body>")) }))
        }
        assertRefused("loads a script", site(build("1") { write("404.html", Repo.text("$resources/404.html").replace("</body>", "<script SRC='x.js'></script></body>")) }))
    }

    @Test
    fun stringsThatStartJsDoesNotLoadAreRefused() =
        assertRefused("Add them to WORDS", site(build("1") { write("composeResources/space.opensensor.fresh.resources/values-ar/strings.commonMain.cvr", "x") }))

    @Test
    fun onlyASiteThisScriptMadeIsReplaced() {
        val files = build("2")
        fun again(target: File) = run(Repo.file("tools/web_site.py").path, files.path, target.path)
        assertEquals(0, again(site(build("1"))).first)
        val seen = site(build("1")).apply {
            write(".DS_Store", "Finder")
            write("builds/.DS_Store", "Finder")
        }
        assertEquals(0 to "", again(seen).let { (code, said) -> code to said.takeIf { code != 0 }.orEmpty() })
        for (other in listOf(".git/HEAD", "CNAME", "notes.txt", ".DS_Store2", "builds/mine/x")) {
            val target = site(build("1")).apply { write(other, "keep") }
            val (code, said) = again(target)
            assertTrue(code != 0 && "not a site this script made" in said, "$code $said")
            assertEquals("keep", File(target, other).readText())
        }
        val folder = File(temp, "mine").apply { write("index.html", "mine") }
        assertTrue(again(folder).first != 0)
        assertEquals("mine", File(folder, "index.html").readText())
    }

    /** A wasm file of these sections, each a number and what it holds. */
    private fun wasm(vararg sections: Pair<Int, String>): ByteArray = sections.fold(byteArrayOf(0, 'a'.code.toByte(), 's'.code.toByte(), 'm'.code.toByte(), 1, 0, 0, 0)) { file, (number, text) ->
        val held = text.encodeToByteArray()
        file + number.toByte() + (held.size % 128 + 128).toByte() + (held.size / 128).toByte() + held
    }

    private companion object {
        const val IMPORTS = 2
        const val DATA = 11

        /** The wasm file of the app itself. */
        const val APP = "0123456789abcdef0123.wasm"
    }
}
