package space.opensensor.tools.pins

import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.time.LocalDate
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** `tools/web_publish.py` against a stand-in for `gh` and a local server in place of the live site. */
class WebPublishTest {
    private val temp: File = createTempDirectory("web-publish").toFile()
    private val resources = "web/src/wasmJsMain/resources"
    private val sha = "a".repeat(40)
    private var online: File? = null
    private val asked = mutableListOf<String>()
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
        createContext("/") { exchange ->
            val name = exchange.requestURI.path.removePrefix("/").ifEmpty { "index.html" }
            asked += name
            val file = online?.let { File(it, name) }?.takeIf { it.isFile }
            val body = (file ?: online?.let { File(it, "404.html") })?.readBytes() ?: "nothing here".toByteArray()
            exchange.responseHeaders.add("Content-Type", if (name.endsWith(".wasm")) wasmType else "text/html")
            exchange.sendResponseHeaders(if (file != null) 200 else missingStatus, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        start()
    }
    private var wasmType = "application/wasm"
    private var missingStatus = 404

    @AfterTest
    fun cleanUp() {
        server.stop(0)
        temp.deleteRecursively()
    }

    private fun run(vararg command: String, env: Map<String, String> = emptyMap()): Pair<Int, String> {
        val process = ProcessBuilder("python3", *command).redirectErrorStream(true).apply { environment() += env + ("PYTHONDONTWRITEBYTECODE" to "1") }.start()
        val said = process.inputStream.bufferedReader().readText()
        return process.waitFor() to said
    }

    private fun assertRefused(because: String, ran: Pair<Int, String>) = assertTrue(ran.first == 1 && because in ran.second && "version=" !in ran.second && "folder=" !in ran.second, "$ran")

    // gate

    private val script = Repo.file("tools/web_publish.py").path

    private fun aRun(number: Int, id: Int, change: Pair<String, String>? = null): String {
        val fields = mapOf("head_sha" to sha, "head_branch" to "main", "event" to "push", "html_url" to "https://example.org") + listOfNotNull(change)
        return """{"id": $id, "run_number": $number, ${fields.entries.joinToString { "\"${it.key}\": \"${it.value}\"" }}}"""
    }

    private fun job(status: String, conclusion: String?, name: String = "./gradlew verifyWeb") = """{"name": "$name", "status": "$status", "conclusion": ${conclusion?.let { "\"$it\"" }}}"""

    private fun gate(
        date: String = "1 December 2026",
        shipped: String = date,
        ref: String = "refs/heads/main",
        attempt: Int = 1,
        runs: List<String> = listOf(aRun(1, 7)),
        jobs: Map<Int, List<String>> = mapOf(7 to listOf(job("completed", "success"))),
    ): Pair<Int, String> {
        val answers = File(temp, "gh-${temp.list().size}").apply { mkdirs() }
        File(answers, "runs").writeText("""{"workflow_runs": [${runs.joinToString()}]}""")
        for ((id, list) in jobs) File(answers, "$id").writeText("""{"jobs": [${list.joinToString()}]}""")
        File(answers, "gh").apply {
            writeText("#!/bin/sh\ncase \"$2\" in */verify.yml/runs?head_sha=$sha*) cat '$answers/runs';; */jobs?*) id=\${2%/jobs*}; cat \"$answers/\${id##*/}\";; *) exit 1;; esac\n")
            setExecutable(true)
        }
        val policies = listOf(date, shipped).mapIndexed { at, text -> File(answers, "policy$at").apply { writeText("# Policy\n\n- Effective date $text.\n- Publisher [walkthru.earth](https://walkthru.earth).\n") }.path }
        val env = mapOf(
            "PATH" to "$answers:${System.getenv("PATH")}",
            "GITHUB_REF" to ref,
            "GITHUB_SHA" to sha,
            "GITHUB_REPOSITORY" to "o/r",
            "GITHUB_RUN_NUMBER" to "12",
            "GITHUB_RUN_ATTEMPT" to "$attempt",
        )
        return run(script, "gate", *policies.toTypedArray(), env = env)
    }

    @Test
    fun aGreenCommitOnMainGetsAVersionOfItsOwn() {
        assertEquals(0 to "version=0.0.12-1-aaaaaaaa\n", gate())
        assertNotEquals(gate(), gate(attempt = 2))
        for (date in listOf("2026-12-01", "December 1, 2026", "${LocalDate.now()}")) assertEquals(0, gate(date).first, date)
    }

    @Test
    fun aPolicyWithoutADateThatHasComeIsRefused() {
        assertRefused("no effective date", gate("[date]"))
        assertRefused("no effective date", gate(shipped = "[date]"))
        assertRefused("is no date", gate("soon"))
        assertRefused("still to come", gate("${LocalDate.now().plusDays(3)}"))
    }

    @Test
    fun onlyMainIsPublished() = assertRefused("only main", gate(ref = "refs/heads/other"))

    @Test
    fun verifyWebMustBeGreenForThisCommit() {
        assertRefused("no run on main", gate(runs = emptyList()))
        for (other in listOf("head_sha" to "b".repeat(40), "head_branch" to "other", "event" to "pull_request")) assertRefused("no run on main", gate(runs = listOf(aRun(1, 7, other))))
        for (result in listOf("failure", "cancelled", "skipped", "timed_out")) assertRefused("verifyWeb is $result", gate(jobs = mapOf(7 to listOf(job("completed", result)))))
        assertRefused("verifyWeb is in_progress", gate(jobs = mapOf(7 to listOf(job("in_progress", null)))))
        assertRefused("verifyWeb is missing", gate(jobs = mapOf(7 to listOf(job("completed", "success", name = "./gradlew verify")))))
        assertRefused("GitHub did not answer", gate(jobs = emptyMap()))
    }

    @Test
    fun theNewestRunDecides() {
        val runs = listOf(aRun(1, 7), aRun(2, 8))
        assertRefused("verifyWeb is failure", gate(runs = runs, jobs = mapOf(7 to listOf(job("completed", "success")), 8 to listOf(job("completed", "failure")))))
        assertEquals(0, gate(runs = runs, jobs = mapOf(7 to listOf(job("completed", "failure")), 8 to listOf(job("completed", "success")))).first)
    }

    @Test
    fun theGateReadsAJobThatExists() = assertTrue("\n    name: ./gradlew verifyWeb\n" in Repo.text(".github/workflows/verify.yml"))

    // previous and live

    private val address = "http://127.0.0.1:${server.address.port}/"

    private fun site(version: String, previous: File? = null): File {
        val files = File(temp, "files-${temp.list().size}").apply { File(this, "a folder").mkdirs() }
        File(files, "index.html").writeText(Repo.text("$resources/index.html").replace("@VERSION@", version))
        for (name in listOf("404.html", "start.js", "start.css", "icon.png")) Repo.file("$resources/$name").copyTo(File(files, name))
        File(files, "a folder/words+1.cvr").writeText("words of $version")
        File(files, "app.wasm").writeText("app $version")
        val site = File(temp, "site-${temp.list().size}")
        val ran = run(Repo.file("tools/web_site.py").path, files.path, site.path, *(if (previous == null) emptyArray() else arrayOf("--previous", previous.path)))
        assertEquals(0, ran.first, ran.second)
        return site
    }

    private fun builds(site: File): List<File> = File(site, "builds").listFiles()!!.sortedBy { it.name }

    private fun previous(allowNone: Boolean = false): Pair<File, Pair<Int, String>> {
        val folder = File(temp, "previous-${temp.list().size}")
        return folder to run(script, "previous", folder.path, "--address", address, env = mapOf("ALLOW_NO_PREVIOUS" to "$allowNone"))
    }

    private fun live(version: String) = run(script, "live", version, "--address", address)

    private fun contents(folder: File) = folder.walk().filter { it.isFile }.associate { it.relativeTo(folder).path to it.readText() }

    @Test
    fun theFirstPublishNeedsAWord() {
        val (folder, ran) = previous()
        assertRefused("answers 404", ran)
        assertFalse(folder.exists())
        val (none, first) = previous(allowNone = true)
        assertTrue(first.first == 0 && first.second.endsWith("\nfolder=\n") && !none.exists(), "$first")
    }

    @Test
    fun eachPublishKeepsTheBuildThatIsOnlineAndDropsTheOneBefore() {
        val first = site("0.0.1-1-aaaaaaaa").also { online = it }
        val (kept, ran) = previous(allowNone = true)
        assertTrue(ran.first == 0 && "folder=${kept.path}\n" in ran.second, "$ran")
        assertEquals(contents(first).minus("404.html"), contents(kept))
        // The same commit again, by its second run.
        val second = site("0.0.2-1-aaaaaaaa", kept).also { online = it }
        assertEquals(2, builds(second).size)
        assertEquals(contents(builds(first).single()), contents(builds(second).first()))
        val third = site("0.0.3-1-bbbbbbbb", previous().first)
        assertEquals(listOf("0.0.2-1-aaaaaaaa", "0.0.3-1-bbbbbbbb"), builds(third).map { it.name.substringBeforeLast('-') })
    }

    @Test
    fun aDamagedOrMissingFileOfTheLastBuildIsRefused() {
        val breaks: List<Pair<String, (File) -> Unit>> = listOf(
            "app.wasm of" to { File(it, "app.wasm").appendText("x") },
            "start.css answers 404" to { File(it, "start.css").delete() },
            "is not the one its folder is named after" to { File(it, "files.sha256").appendText("${"0".repeat(64)}  ../../index.html\n") },
            "files.sha256 answers 404" to { File(it, "files.sha256").delete() },
        )
        for ((because, change) in breaks) {
            online = site("1").also { change(builds(it).single()) }
            val (folder, ran) = previous()
            assertRefused(because, ran)
            assertFalse(folder.exists())
            assertEquals(0, previous(allowNone = true).second.first)
        }
        online = File(temp, "other").apply { mkdirs() }.also { File(it, "index.html").writeText("another site") }
        assertRefused("opens no build", previous().second)
    }

    @Test
    fun aListThatLeavesItsFolderIsRefused() {
        val listing = "${"0".repeat(64)}  ../../../outside\n"
        val hash = java.security.MessageDigest.getInstance("SHA-256").digest(listing.toByteArray()).joinToString("") { "%02x".format(it) }.take(12)
        online = File(temp, "other").apply { File(this, "builds/1-$hash").mkdirs() }.also {
            File(it, "index.html").writeText("""<script src="builds/1-$hash/start.js"></script>""")
            File(it, "builds/1-$hash/files.sha256").writeText(listing)
        }
        assertRefused("has the line", previous().second)
        assertTrue(asked.none { "outside" in it }, "$asked")
    }

    @Test
    fun theLiveAddressMustServeThisVersion() {
        online = site("1")
        assertEquals(0, live("1").first, live("1").second)
        assertRefused("not version 2", live("2"))
        wasmType = "application/octet-stream"
        assertRefused("not as application/wasm", live("1"))
        wasmType = "application/wasm"
        missingStatus = 200
        assertRefused("an unknown address answers 200", live("1"))
        missingStatus = 404
        File(online, "404.html").writeText("the page of the host")
        assertRefused("not with 404.html", live("1"))
        online = site("1").also { File(builds(it).single(), "a folder/words+1.cvr").appendText("x") }
        assertRefused("words+1.cvr of", live("1"))
    }
}
