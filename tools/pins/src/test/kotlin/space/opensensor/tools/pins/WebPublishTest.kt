package space.opensensor.tools.pins

import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.time.LocalDate
import kotlin.concurrent.thread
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
            val body = (file ?: online?.takeIf { missingBody == null }?.let { File(it, "404.html") })?.readBytes() ?: missingBody?.toByteArray() ?: "nothing here".toByteArray()
            exchange.responseHeaders.add("Content-Type", if (name.endsWith(".wasm")) wasmType else "text/html")
            exchange.sendResponseHeaders(if (file != null) 200 else missingStatus, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        start()
    }
    private var wasmType = "application/wasm"
    private var missingStatus = 404
    private var missingBody: String? = null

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
        now: String? = null,
        head: String = "# Policy\n\nThe policy of the web app.",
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
        val policies = listOf(date, shipped).mapIndexed { at, text -> File(answers, "policy$at").apply { writeText("$head\n\n## Publisher\n\n- Effective date $text.\n- Publisher [walkthru.earth](https://walkthru.earth).\n\n## Help\n\nOpens an email app with a draft.\n") }.path }
        val env = mapOf(
            "PATH" to "$answers:${System.getenv("PATH")}",
            "GITHUB_REF" to ref,
            "GITHUB_SHA" to sha,
            "GITHUB_REPOSITORY" to "o/r",
            "GITHUB_RUN_NUMBER" to "12",
            "GITHUB_RUN_ATTEMPT" to "$attempt",
        )
        return run(script, "gate", "--policies", *policies.toTypedArray(), *(if (now == null) emptyArray() else arrayOf("--now", now)), env = env)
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
        assertRefused("not the one that ships", gate(shipped = "2 December 2026"))
        assertRefused("is no date", gate("soon"))
        assertRefused("still to come", gate("${LocalDate.now().plusDays(3)}"))
    }

    @Test
    fun aDateCountsOnceItHasBegunInTheFirstTimeZone() {
        assertRefused("still to come", gate("27 December 2026", now = "2026-12-26T09:59:59+00:00"))
        assertEquals(0, gate("27 December 2026", now = "2026-12-26T10:00:00+00:00").first)
        assertRefused("still to come", gate("28 December 2026", now = "2026-12-26T23:00:00+00:00"))
    }

    @Test
    fun aPolicyThatWaitsForApprovalIsRefused() {
        for (head in listOf("# Policy (draft)\n\nText.", "# Policy\n\nFor the owner to approve.", "# Policy\n\nWaits for approval.", "# Draft")) {
            assertRefused("still a draft", gate(head = head))
        }
    }

    @Test
    fun theIntroductionOfThePolicyIsNotRefused() = assertEquals(0, gate(head = Repo.text("docs/privacy-policy-web.md").substringBefore("\n## ")).first)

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

    private fun previous(choice: String = "keep", at: String = address, vararg more: String): Pair<File, Pair<Int, String>> {
        val folder = File(temp, "previous-${temp.list().size}")
        return folder to run(script, "previous", folder.path, "--address", at, *more, env = mapOf("PREVIOUS_BUILD" to choice))
    }

    private fun live(version: String, vararg more: String) = run(script, "live", version, "--address", address, *more)

    private fun contents(folder: File) = folder.walk().filter { it.isFile }.associate { it.relativeTo(folder).path to it.readText() }

    @Test
    fun theFirstPublishNeedsAWord() {
        val (folder, ran) = previous()
        assertRefused("answers 404", ran)
        assertFalse(folder.exists())
        assertLeftOut()
        assertRefused("keep or leave out", previous("").second)
    }

    private fun assertLeftOut() {
        val before = asked.size
        val (none, ran) = previous("leave out")
        assertTrue(ran.first == 0 && ran.second.endsWith("\nfolder=\n") && !none.exists(), "$ran")
        assertEquals(before, asked.size)
    }

    @Test
    fun aWholeBuildIsLeftOutWhenAsked() {
        online = site("1")
        assertLeftOut()
    }

    @Test
    fun theWorkflowOffersTheTwoChoicesAndKeepsAsLongAsTheRepositoryDoes() {
        val workflow = Repo.text(".github/workflows/web-publish.yml")
        assertTrue("\n        options: [keep, leave out]\n        default: keep\n" in workflow)
        // The settings of the repository allow 14 days. GitHub shortens more with a warning only.
        assertTrue("\n          retention-days: 14\n" in workflow)
    }

    @Test
    fun eachPublishKeepsTheBuildThatIsOnlineAndDropsTheOneBefore() {
        val first = site("0.0.1-1-aaaaaaaa").also { online = it }
        val (kept, ran) = previous()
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
        }
        online = File(temp, "other").apply { mkdirs() }.also { File(it, "index.html").writeText("another site") }
        assertRefused("opens no build", previous().second)
    }

    @Test
    fun aListThatLeavesItsFolderIsRefused() {
        val listing = "${"0".repeat(64)}  ../../../outside\n"
        listed(listing.toByteArray())
        assertRefused("has the line", previous().second)
        assertTrue(asked.none { "outside" in it }, "$asked")
    }

    /** A build whose folder has the name its list asks for. */
    private fun listed(listing: ByteArray): File {
        val build = "1-${sha256(listing).take(12)}"
        online = File(temp, "listed-${temp.list().size}").apply { File(this, "builds/$build").mkdirs() }.also {
            File(it, "index.html").writeText("""<script src="builds/$build/start.js"></script>""")
            File(it, "builds/$build/files.sha256").writeBytes(listing)
        }
        return File(online, "builds/$build")
    }

    private fun sha256(bytes: ByteArray) = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /** A server that writes what [answer] writes to every connection. */
    private fun <T> withRaw(answer: (java.io.OutputStream) -> Unit, use: (String) -> T): T = ServerSocket(0, 50, InetAddress.getLoopbackAddress()).use { socket ->
        thread(isDaemon = true) {
            while (!socket.isClosed) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    runCatching {
                        client.getInputStream().bufferedReader().run { while (readLine().isNotEmpty()) Unit }
                        answer(client.getOutputStream())
                    }
                    client.close()
                }
            }
        }
        use("http://127.0.0.1:${socket.localPort}/")
    }

    private fun java.io.OutputStream.say(text: String) {
        write(text.toByteArray())
        flush()
    }

    private fun java.io.OutputStream.drip() {
        while (true) {
            say("x")
            Thread.sleep(100)
        }
    }

    @Test
    fun anAnswerThatNeverEndsIsRefused() {
        for (start in listOf("HTTP/1.1 200 OK\r\n\r\n", "HTTP/1.1 404 No\r\n\r\n", "HTTP/1.1 200 OK\r\nx-slow: ")) {
            withRaw({
                it.say(start)
                it.drip()
            }) { at ->
                val began = System.nanoTime()
                assertRefused("took over 1 second", previous("keep", at, "--limit", "1").second)
                assertTrue(System.nanoTime() - began < 20_000_000_000)
            }
        }
        withRaw({
            it.say("HTTP/1.1 200 OK\r\n\r\n")
            while (true) it.write(ByteArray(1 shl 20))
        }) { at -> assertRefused("is larger than", previous("keep", at).second) }
    }

    @Test
    fun aBuildThatIsTooLargeIsRefused() {
        assertRefused(
            "lists over",
            (1..2001).joinToString("") { "${"0".repeat(64)}  $it\n" }.let {
                listed(it.toByteArray())
                previous().second
            }
        )
        val large = ByteArray(30 shl 20)
        val folder = listed((1..5).joinToString("") { "${sha256(large)}  $it\n" }.toByteArray())
        for (name in 1..5) File(folder, "$name").writeBytes(large)
        assertRefused("in all", previous().second)
    }

    @Test
    fun aBrokenAnswerIsARefusalAndLiveGoesOnWaiting() {
        val broken = listOf("HTTP/1.1 404 No\r\nContent-Length: 99\r\n\r\nshort", "HTTP/1.1 200 OK\r\nContent-Length: 99\r\n\r\nshort", "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\nzz\r\n", "no http")
        for (answer in broken) withRaw({ it.say(answer) }) { at -> assertRefused("does not answer", previous("keep", at).second) }
        listed(byteArrayOf(-1, -2, 10))
        assertRefused("is no text", previous().second)
        assertRefused("is no text", live("1"))
        val bad = live("1", "--wait", "1")
        assertTrue("not yet" in bad.second, "$bad")
    }

    @Test
    fun livePutsThePageBesideTheOneThatWasChecked() {
        val site = site("1").also { online = it }
        val (code, said) = run(script, "page", site.path)
        val page = said.trim().removePrefix("page=")
        assertEquals(0 to sha256(File(site, "index.html").readBytes()), code to page)
        assertEquals(0, live("1", "--page", page).first)
        File(site, "index.html").appendText("<!-- changed -->")
        assertRefused("is not the one that was checked", live("1", "--page", page))
        // The output of a job that gave none.
        assertRefused("is not the one that was checked", live("1", "--page", ""))
        assertEquals(0, live("1").first)
        val workflow = Repo.text(".github/workflows/web-publish.yml")
        assertTrue("PAGE: \${{ needs.site.outputs.page }}" in workflow && "--page \"\$PAGE\"" in workflow)
    }

    @Test
    fun aLookEndsWithTheTimeToWait() = withRaw({
        it.say("HTTP/1.1 200 OK\r\n\r\n")
        it.drip()
    }) { at ->
        val began = System.nanoTime()
        assertRefused("the site took over", run(script, "live", "1", "--address", at, "--wait", "2", "--limit", "60"))
        assertTrue(System.nanoTime() - began < 20_000_000_000)
        assertRefused("took over 1 second", run(script, "live", "1", "--address", at, "--limit", "1"))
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
        // The page of an older build differs from the one of this checkout and is right.
        File(online, "404.html").appendText("<!-- older -->")
        assertEquals(0, live("1").first, live("1").second)
        missingBody = "the page of the host"
        assertRefused("not with 404.html", live("1"))
        missingBody = null
        online = site("1").also { File(builds(it).single(), "a folder/words+1.cvr").appendText("x") }
        assertRefused("words+1.cvr of", live("1"))
    }
}
