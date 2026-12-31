@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package space.opensensor.data.local.database

import androidx.room3.useReaderConnection
import androidx.room3.useWriterConnection
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.async
import kotlinx.coroutines.await
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import space.opensensor.archive.ArchiveKey
import space.opensensor.archive.ArchiveLayout
import space.opensensor.archive.ArchiveRecord
import space.opensensor.archive.PartialMeta
import space.opensensor.archive.PrunedFile
import space.opensensor.data.archive.RoomPrunedFiles
import space.opensensor.data.history.ArchiveIndexRepair
import space.opensensor.data.history.HistoryOrchestrator
import space.opensensor.data.protocol.ParquetVerify
import space.opensensor.data.sync.DeviceCoordinator
import space.opensensor.data.sync.FileOutcome
import space.opensensor.data.sync.SyncEngine
import space.opensensor.data.sync.WholeRead
import space.opensensor.storage.DatabaseFailure
import space.opensensor.storage.DatabaseState
import space.opensensor.storage.MemoryFiles
import space.opensensor.storage.OpfsFiles
import space.opensensor.storage.WebStorageException
import space.opensensor.storage.WebStorageProblem
import space.opensensor.webtest.webFixtureBytes
import kotlin.coroutines.CoroutineContext
import kotlin.js.Promise
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

/**
 * Deletions over the real files and the real database of Chrome. A tab that is cut short here loses a worker in the middle of
 * its work, at each step there is, as when the browser kills it.
 */
class WebArchiveDeleterTest {
    private inner class Tab(url: String = WORKER, start: () -> JsWorker = ::startWorker) {
        val files = OpfsFiles(url)
        val database = WebDatabase(files, {}, start)
        val deleter: WebArchiveDeleter = WebArchiveDeleter(files, database, DERIVED, { history })
        val history: HistoryOrchestrator = HistoryOrchestrator(ArchiveIndexRepair(deleter.store, deleter.index), deleter.index)
        val pruned = RoomPrunedFiles(database.daos.prunedFiles)
        val engine = SyncEngine(deleter.store, deleter.index, coordinator = DeviceCoordinator(pruned))

        fun end() = database.close()

        suspend fun add(thing: String, name: String = NAME, bytes: ByteArray = recording(1)): FileOutcome = deleter.whileWriting {
            engine.storeWhole(thing, "file", name, bytes.size.toLong(), {}, { WholeRead.Bytes(bytes, ParquetVerify.crc32(bytes)) }) {}
        }
    }

    private val tabs = ArrayList<Tab>()
    private fun tab(url: String = WORKER, start: () -> JsWorker = ::startWorker) = Tab(url, start).also { tabs += it }

    @AfterTest
    fun endTabs() {
        arm(false)
        tabs.forEach { it.end() }
        MemoryFiles.shared.delete(DERIVED)
    }

    /** The other tabs of this window sleep with it. The memory of a page goes with the page. */
    private fun Tab.die() {
        hide()
        end()
        MemoryFiles.shared.delete(DERIVED)
    }

    /** What a page does at its start, the second part after its list. */
    private suspend fun Tab.finishAll(): DeleteResult = deleter.finish().let { if (it == DeleteResult.TRACES_LEFT) deleter.clearTraces() else it }

    private suspend fun Tab.whenOpen(): Tab = apply { eventually { database.gate.tryOpen() } }

    private suspend fun eventually(what: suspend () -> Boolean) {
        repeat(400) { if (what()) return else sleep(20).await<JsAny?>() }
        assertTrue(runCatching { what() }.getOrElse { throw AssertionError("waited too long, $it") }, "waited too long, " + tabs.map { "${it.files.isOpen} ${it.database.gate.state.value}" })
    }

    /** A tab over new storage, with a recording, a partial, a day file and a row in every table for both sensors. */
    private suspend fun full(): Tab {
        var held = ""
        val isCleared = runCatching { eventually { clearSite("opensensor", "opensensor-deletions", "opensensor-db").await<JsString>().toString().also { held = it }.isEmpty() } }.isSuccess
        assertTrue(isCleared, "the storage is not free before the test begins, $held")
        return tab().whenOpen().apply {
            for ((i, thing) in listOf(GONE, STAYS).withIndex()) {
                assertIs<FileOutcome.Synced>(add(thing, bytes = recording(i)))
                deleter.whileWriting { deleter.store.openPartial(ArchiveKey(thing, HALF), PartialMeta(9, 9)).run { writeAt(0, ByteArray(5)); sync(); close() } }
                files.exists("x")
                MemoryFiles.shared.write("$DERIVED/$thing/day=2026-01-01.parquet", byteArrayOf(1))
                fillTables(thing)
            }
        }
    }

    /** One row of [thing] in each table of the database that has none, whatever columns it needs. */
    private suspend fun Tab.fillTables(thing: String) = database.database.useWriterConnection { connection ->
        for ((table, owner) in ownedTables()) {
            val columns = connection.usePrepared("SELECT name, type, pk, \"notnull\" FROM pragma_table_info('$table')") {
                buildList { while (it.step()) if (it.getText(1) != "INTEGER" || it.getLong(2) == 0L) if (it.getLong(3) == 1L || it.getText(0) == owner) add(it.getText(0) to it.getText(1)) }
            }
            val values = columns.joinToString { (name, type) ->
                when {
                    name == owner -> "'$thing'"
                    type == "TEXT" -> "'$name of $thing'"
                    type == "BLOB" -> "x'01'"
                    else -> "1"
                }
            }
            connection.usePrepared("INSERT INTO `$table` (${columns.joinToString { "`${it.first}`" }}) SELECT $values WHERE NOT EXISTS (SELECT 1 FROM `$table` WHERE `$owner` = '$thing')") { it.step() }
        }
    }

    private suspend fun Tab.ownedTables(): Map<String, String> = database.database.useReaderConnection { connection ->
        val names = connection.usePrepared("SELECT m.name, c.name FROM sqlite_master m, pragma_table_info(m.name) c WHERE m.type = 'table' AND c.name IN ('thing', 'thing_uuid')") {
            buildMap { while (it.step()) put(it.getText(0), it.getText(1)) }
        }
        names.also { assertTrue(it.size >= 10) }
    }

    /** Every row about [thing], as text, by table. */
    private suspend fun Tab.rows(thing: String): Map<String, List<String>> = ownedTables().mapValues { (table, owner) ->
        database.database.useReaderConnection { connection ->
            connection.usePrepared("SELECT * FROM `$table` WHERE `$owner` = '$thing'") {
                buildList { while (it.step()) add(List(it.getColumnCount()) { i -> if (it.isNull(i)) "null" else it.getBlob(i).toHexString() }.joinToString()) }
            }
        }
    }

    private suspend fun Tab.fillMany(thing: String, count: Int) = database.database.useWriterConnection { connection ->
        connection.usePrepared(
            "WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < $count) INSERT INTO metric_bucket " +
                "(thing, metricId, resolution, startEpochS, rows, validRows, estimatedRows, mean, min, max, sampleIntervalMs) " +
                "SELECT '$thing', 'many', 900, i, i, 1, 0, 1, 1, 1, 1 FROM n",
        ) { it.step() }
    }

    /** The [count] rows of [fillMany] are those of one sensor, and the file has no damage. */
    private suspend fun Tab.assertManyRowsAreWhole(count: Long, message: String) = database.database.useReaderConnection { connection ->
        connection.usePrepared("SELECT count(*), sum(rows), count(DISTINCT thing) FROM metric_bucket WHERE metricId = 'many'") {
            it.step()
            assertEquals(listOf(count, count * (count + 1) / 2, 1L), (0..2).map(it::getLong), message)
        }
        connection.usePrepared("PRAGMA integrity_check") {
            it.step()
            assertEquals("ok", it.getText(0), message)
        }
    }

    /** Path and bytes of every file whose path names [thing]. */
    private suspend fun Tab.stored(thing: String): Map<String, String> =
        listOf(ArchiveLayout.ARCHIVE, ArchiveLayout.PARTIAL).flatMap { folder -> files.list(folder).keys.map { "$folder/$it" } }
            .filter { thing in it }.associateWith { files.read(it)!!.toHexString() }

    private suspend fun Tab.assertHolds(thing: String) {
        assertEquals(3, stored(thing).size, "a recording, a partial and its note")
        rows(thing).forEach { (table, rows) -> assertEquals(1, rows.size, table) }
    }

    private suspend fun Tab.assertHoldsOneMore(thing: String) = assertEquals(4, stored(thing).size)

    private suspend fun Tab.assertHoldsNothingOf(thing: String, message: String = "") {
        assertEquals(emptyMap(), stored(thing), message)
        rows(thing).forEach { (table, rows) -> assertEquals(emptyList(), rows, "$table $message") }
        assertFalse(MemoryFiles.shared.isFile("$DERIVED/$thing/day=2026-01-01.parquet"))
    }

    /** Also one that still opens or deletes, as after a test that failed. Else every later test would fail with it. */
    @Test
    fun aTabThatEndsInAnyStateHoldsNothing() = runTest(timeout = LIMIT) {
        for (ms in listOf(0, 1, 2, 5, 10, 20, 40, 80, 160)) {
            for (busy in listOf<suspend Tab.() -> Unit>({ database.gate.tryOpen() }, { whenOpen().deleter.deleteEverything() })) {
                full().end()
                val tab = tab()
                val work = launch(Dispatchers.Default) { runCatching { tab.busy() } }
                sleep(ms).await<JsAny?>()
                tab.end()
                full().end()
                work.cancelAndJoin()
                assertFalse(tab.files.isOpen, "$ms ms")
            }
        }
    }

    @Test
    fun oneSensorGoesAndTheOtherStaysByteForByte() = runTest(timeout = LIMIT) {
        val tab = full()
        tab.assertHolds(GONE)
        val before = tab.stored(STAYS) to tab.rows(STAYS)
        tab.assertHolds(STAYS)
        assertEquals(DeleteResult.DONE, tab.deleter.deleteThing(GONE))
        tab.assertHoldsNothingOf(GONE)
        assertEquals(before, tab.stored(STAYS) to tab.rows(STAYS))
        assertTrue(MemoryFiles.shared.isFile("$DERIVED/$STAYS/day=2026-01-01.parquet"))
        assertEquals(DeleteResult.DONE, tab.deleter.deleteThing(GONE), "nothing left is no failure")
    }

    /** Rows that were written anew many times leave older copies in the file, which no later statement would reach. */
    @Test
    fun noByteOfADeletedSensorIsLeftInTheFilesOfTheDatabase() = runTest(timeout = LIMIT) {
        val tab = full()
        val rows = tab.database.daos.metricBuckets
        for (round in 1..3) {
            for (thing in listOf(GONE, STAYS)) {
                rows.replaceDay(thing, 0, List(400) { MetricBucket(thing = thing, metricId = "m$it", resolution = 900, startEpochS = 900L * (it % 96), rows = round, validRows = 1, estimatedRows = 0, mean = 1f, min = 1f, max = 1f, sampleIntervalMs = 1) })
            }
        }
        assertTrue(databaseHolds(GONE).await<JsBoolean>().toBoolean())
        assertEquals(DeleteResult.DONE, tab.deleter.deleteThing(GONE))
        assertFalse(databaseHolds(GONE).await<JsBoolean>().toBoolean())
        assertTrue(databaseHolds(STAYS).await<JsBoolean>().toBoolean())
    }

    @Test
    fun everythingGoesAndThePageGoesOnWithoutAReload() = runTest(timeout = LIMIT) {
        val tab = full()
        val seen = Channel<Int>(Channel.UNLIMITED)
        val list = launch { tab.deleter.index.observeAll().collect { seen.send(it.size) } }
        assertEquals(2, seen.receive())
        assertEquals(DeleteResult.DONE, tab.deleter.deleteEverything())
        while (seen.receive() != 0) continue
        for (thing in listOf(GONE, STAYS)) tab.assertHoldsNothingOf(thing)
        assertFalse(databaseHolds(GONE).await<JsBoolean>().toBoolean())
        assertEquals("opensensor,opensensor-db,opensensor-deletions", folders().await<JsString>().toString())
        assertEquals(DatabaseState.Open, tab.database.gate.state.value)
        assertIs<FileOutcome.Synced>(tab.add(GONE))
        while (seen.receive() != 1) continue
        list.cancelAndJoin()
        tab.die()
        assertEquals(listOf(GONE), tab().whenOpen().deleter.index.things())
    }

    /** What was found in the old file says nothing about the new one, although no other tab had the files. */
    @Test
    fun aDatabaseMadeAnewIsAnotherOne() = runTest(timeout = LIMIT) {
        val tab = full()
        val before = tab.database.era
        assertEquals(before, tab.database.gate.look()?.era)
        assertEquals(DeleteResult.FAILED, tab.deleter.deleteEverything(only = before.copy(opened = before.opened - 1)))
        assertEquals(before, tab.database.era)
        tab.assertHolds(GONE)
        assertEquals(DeleteResult.DONE, tab.deleter.deleteEverything(only = before))
        assertEquals(before.copy(made = before.made + 1), tab.database.era)
        tab.whenOpen()
        assertEquals(tab.database.era, tab.database.gate.look()?.era)
        assertIs<FileOutcome.Synced>(tab.add(GONE))
        assertEquals(DeleteResult.FAILED, tab.deleter.deleteEverything(only = before), "the files of now are other ones")
        assertEquals(listOf(GONE), tab.deleter.index.things())
    }

    /** What a question about [thing] holds, or about all when it is null. */
    private suspend fun Tab.asked(thing: String?): Map<ArchiveKey, String> = recordings(deleter.index.observeAll().first().filter { thing == null || it.thing == thing })

    /** [block] in another tab while this one sleeps with its question open. */
    private suspend fun Tab.whileAsleep(block: suspend Tab.() -> Unit) {
        hide()
        tab().whenOpen().run {
            block()
            die()
        }
        sleep(100).await<JsAny?>()
        wake()
        eventually { runCatching { files.open() }.isSuccess }
    }

    /** Asks about [thing], or about all, and deletes after [change]. Then [left] files of the changed sensor are here, and a new question works. */
    private suspend fun assertChanged(thing: String?, left: Int, change: suspend Tab.() -> Unit) {
        val tab = full()
        suspend fun delete(asked: Map<ArchiveKey, String>) = if (thing == null) tab.deleter.deleteEverything(asked = asked) else tab.deleter.deleteThing(thing, asked)
        val asked = tab.asked(thing)
        tab.change()
        assertEquals(DeleteResult.CHANGED, delete(asked))
        assertEquals(left, tab.stored(GONE).size)
        tab.assertHolds(STAYS)
        assertEquals(emptyList(), tab.files.deletions())
        assertEquals(DeleteResult.DONE, delete(tab.asked(thing)))
        assertEquals(emptyMap(), tab.stored(GONE))
    }

    private val addedHere: suspend Tab.() -> Unit = { assertIs<FileOutcome.Synced>(add(GONE, OTHER_NAME, recording(7))) }
    private val addedElsewhere: suspend Tab.() -> Unit = { whileAsleep(addedHere) }
    private val goneElsewhere: suspend Tab.() -> Unit = { whileAsleep { assertEquals(DeleteResult.DONE, deleter.deleteThing(GONE)) } }

    @Test
    fun aQuestionAboutOneSensorEndsWithAnImportOfThisTab() = runTest(timeout = LIMIT) { assertChanged(GONE, left = 4, addedHere) }

    @Test
    fun aQuestionAboutOneSensorEndsWithAnImportOfAnotherTab() = runTest(timeout = LIMIT) { assertChanged(GONE, left = 4, addedElsewhere) }

    @Test
    fun aQuestionAboutOneSensorEndsWhenItsFilesWentAway() = runTest(timeout = LIMIT) { assertChanged(GONE, left = 0, goneElsewhere) }

    @Test
    fun aQuestionAboutAllFilesEndsWithAnImportOfThisTab() = runTest(timeout = LIMIT) { assertChanged(null, left = 4, addedHere) }

    @Test
    fun aQuestionAboutAllFilesEndsWithAnImportOfAnotherTab() = runTest(timeout = LIMIT) { assertChanged(null, left = 4, addedElsewhere) }

    @Test
    fun aQuestionAboutAllFilesEndsWhenSomeWentAway() = runTest(timeout = LIMIT) { assertChanged(null, left = 0, goneElsewhere) }

    @Test
    fun aQuestionAboutOneSensorIsNotAboutTheOthersAndKnowsOtherBytes() = runTest(timeout = LIMIT) {
        val tab = full()
        val asked = tab.asked(GONE)
        assertIs<FileOutcome.Synced>(tab.add(STAYS, OTHER_NAME, recording(7)))
        val key = asked.keys.single()
        tab.deleter.index.update(key) { it.copy(sha256 = "0".repeat(64)) }
        assertEquals(DeleteResult.CHANGED, tab.deleter.deleteThing(GONE, asked))
        tab.deleter.index.update(key) { it.copy(sha256 = asked.getValue(key)) }
        assertEquals(DeleteResult.DONE, tab.deleter.deleteThing(GONE, asked))
        assertEquals(2, tab.asked(STAYS).size)
    }

    /** Holds a coroutine back before its step number [step], as a page that sleeps between two answers of its workers. */
    private class PausedAt(private val step: Int) : CoroutineDispatcher() {
        private val held = ArrayList<Pair<CoroutineContext, Runnable>>()
        private var steps = 0
        private var goesOn = false
        val isPaused get() = held.isNotEmpty()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            if (++steps < step || goesOn) Dispatchers.Default.dispatch(context, block) else held += context to block
        }

        fun goOn() {
            goesOn = true
            held.forEach { (context, block) -> Dispatchers.Default.dispatch(context, block) }
            held.clear()
        }
    }

    /**
     * Runs [delete] with a sleep before its first step, then before its second, until it runs through. During each sleep another tab
     * adds a recording, after it ended what was noted. That recording must stay, its file and its row.
     */
    private suspend fun CoroutineScope.sleepEverywhere(prepare: suspend Tab.() -> Unit = {}, delete: suspend Tab.(Map<ArchiveKey, String>) -> DeleteResult, all: Boolean = false) {
        val lost = ArrayList<String>()
        val key = ArchiveKey(GONE, OTHER_NAME)
        var step = 1
        while (true) {
            val tab = full()
            val asked = tab.asked(if (all) null else GONE)
            tab.prepare()
            val pause = PausedAt(step)
            val deletion = async(pause) { tab.delete(asked) }
            while (!pause.isPaused && deletion.isActive) sleep(1).await<JsAny?>()
            if (!pause.isPaused) break
            tab.whileAsleep { assertIs<FileOutcome.Synced>(add(GONE, OTHER_NAME, recording(7))) }
            pause.goOn()
            val message = "step $step, ${deletion.await()}"
            tab.whenOpen()
            assertEquals(DeleteResult.DONE, tab.finishAll(), message)
            if (!tab.files.exists(ArchiveLayout.finalPath(key))) lost += "$message, the file"
            if (tab.deleter.index.get(key) == null) lost += "$message, the row"
            if (!all) tab.assertHolds(STAYS)
            tab.die()
            step++
        }
        assertEquals(emptyList(), lost, "lost in $step steps")
        assertTrue(step > 5, "$step steps")
    }

    @Test
    fun aSleepAtAnyStepOfADeletionOfOneSensorLosesNothingNew() = runTest(timeout = LIMIT) { sleepEverywhere(delete = { deleter.deleteThing(GONE, it) }) }

    @Test
    fun aSleepAtAnyStepOfADeletionOfAllFilesLosesNothingNew() = runTest(timeout = LIMIT) { sleepEverywhere(delete = { deleter.deleteEverything(asked = it) }, all = true) }

    /** The deletion was noted and cut short, so the other tab ends it first. */
    @Test
    fun aSleepAtAnyStepOfTheEndOfACutDeletionLosesNothingNew() = runTest(timeout = LIMIT) {
        sleepEverywhere(prepare = { assertTrue(files.removeFolders(GONE, "no/such/folder")) }, delete = { deleter.finish() })
    }

    @Test
    fun theSameFileCanBeAddedAgain() = runTest(timeout = LIMIT) {
        for (all in listOf(false, true)) {
            val tab = full()
            // A file the person once removed is refused, and the deletion takes that note too.
            val bytes = recording(7)
            tab.pruned.put(PrunedFile(GONE, OTHER_NAME, bytes.size.toLong(), 1, 1))
            assertIs<FileOutcome.Removed>(tab.add(GONE, OTHER_NAME, bytes))
            assertEquals(DeleteResult.DONE, if (all) tab.deleter.deleteEverything() else tab.deleter.deleteThing(GONE))
            assertFalse(assertIs<FileOutcome.Synced>(tab.add(GONE, OTHER_NAME, bytes)).alreadyArchived)
            assertFalse(assertIs<FileOutcome.Synced>(tab.add(GONE)).alreadyArchived)
            assertContentEquals(bytes, tab.deleter.store.reader(ArchiveKey(GONE, OTHER_NAME)).use { it.read(0, bytes.size) })
            assertEquals(2, tab.deleter.index.observeThing(GONE).first().size)
            tab.die()
        }
    }

    /**
     * Runs [delete] cut short at its first step, then at its second, until it runs through. Each time another tab goes on. The
     * first [whileWhole] cuts come before it is noted, so nothing may be missing after them. Where there are too many steps for the
     * time of one test, each of [parts] tests takes every so many of them, from [first] on.
     */
    private suspend fun cutEverywhere(whileWhole: Int, of: suspend (cut: Int) -> Tab, delete: suspend (Tab) -> DeleteResult, check: suspend (Tab, String) -> Unit, first: Int = 1, parts: Int = 1): Int {
        var cut = first
        while (true) {
            full().die()
            val tab = of(cut).whenOpen()
            arm()
            val result = delete(tab)
            arm(false)
            val message = "cut $cut, $result"
            tab.die()
            val next = tab().whenOpen()
            assertEquals(DeleteResult.DONE, next.finishAll(), message)
            if (cut <= whileWhole) for (thing in listOf(GONE, STAYS)) next.assertHolds(thing) else check(next, message)
            next.die()
            if (result == DeleteResult.DONE) return cut - 1
            cut += parts
        }
    }

    private val cutFiles: suspend (Int) -> Tab = { cut -> tab(cuttingWorker(cut, webFixtureBytes("opfs-worker.js").decodeToString())) }
    private val cutDatabase: suspend (Int) -> Tab = { cut ->
        tab { cuttingAt(startWorker(), cut, ::hide) }
    }

    private val sensorIsGone: suspend (Tab, String) -> Unit = { tab, message ->
        tab.assertHoldsNothingOf(GONE, message)
        tab.assertHolds(STAYS)
        assertFalse(databaseHolds(GONE).await<JsBoolean>().toBoolean(), message)
    }

    private val allIsGone: suspend (Tab, String) -> Unit = { tab, message ->
        for (thing in listOf(GONE, STAYS)) tab.assertHoldsNothingOf(thing, message)
        assertEquals("opensensor,opensensor-db,opensensor-deletions", folders().await<JsString>().toString(), message)
    }

    @Test
    fun aSensorIsGoneAfterACutAtAnyStepOfTheFiles() = runTest(timeout = LIMIT) {
        cutEverywhere(1, cutFiles, { it.deleter.deleteThing(GONE) }, sensorIsGone).let { cuts -> assertTrue(cuts >= 5, "$cuts cuts") }
    }

    private suspend fun cutSensor(first: Int) {
        cutEverywhere(0, cutDatabase, { it.deleter.deleteThing(GONE) }, sensorIsGone, first, parts = 2).let { cuts -> assertTrue(cuts >= 20, "$cuts cuts") }
    }

    @Test
    fun aSensorIsGoneAfterACutAtAnyStepOfTheDatabase1Of2() = runTest(timeout = LIMIT) { cutSensor(first = 1) }

    @Test
    fun aSensorIsGoneAfterACutAtAnyStepOfTheDatabase2Of2() = runTest(timeout = LIMIT) { cutSensor(first = 2) }

    @Test
    fun everythingIsGoneAfterACutAtAnyStepOfTheFiles() = runTest(timeout = LIMIT) {
        cutEverywhere(1, cutFiles, { it.deleter.deleteEverything() }, allIsGone).let { cuts -> assertTrue(cuts >= 5, "$cuts cuts") }
    }

    private suspend fun cutEverything(first: Int) {
        cutEverywhere(0, cutDatabase, { it.deleter.deleteEverything() }, allIsGone, first, parts = 4).let { cuts -> assertTrue(cuts >= 5, "$cuts cuts") }
    }

    @Test
    fun everythingIsGoneAfterACutAtAnyStepOfTheDatabase1Of4() = runTest(timeout = LIMIT) { cutEverything(first = 1) }

    @Test
    fun everythingIsGoneAfterACutAtAnyStepOfTheDatabase2Of4() = runTest(timeout = LIMIT) { cutEverything(first = 2) }

    @Test
    fun everythingIsGoneAfterACutAtAnyStepOfTheDatabase3Of4() = runTest(timeout = LIMIT) { cutEverything(first = 3) }

    @Test
    fun everythingIsGoneAfterACutAtAnyStepOfTheDatabase4Of4() = runTest(timeout = LIMIT) { cutEverything(first = 4) }

    /** Every page of the file is written anew then, the ones of the other sensor too. */
    @Test
    fun aCutInTheMiddleOfVacuumLosesNoRowOfTheOtherSensor() = runTest(timeout = LIMIT) {
        var cuts = 0
        for (ms in listOf(0, 2, 5, 10, 20, 40, 80)) {
            full().apply {
                for (thing in listOf(GONE, STAYS)) fillMany(thing, 60_000)
                die()
            }
            // A cut that comes after the deletion would put the next tab to sleep.
            var isLate = false
            val tab = tab { cuttingVacuum(startWorker(), ms) { if (!isLate) hide() } }.whenOpen()
            if (tab.deleter.deleteThing(GONE) != DeleteResult.DONE) cuts++
            isLate = true
            tab.die()
            val next = tab().whenOpen()
            assertEquals(DeleteResult.DONE, next.finishAll())
            next.assertManyRowsAreWhole(60_000, "$ms ms")
            assertFalse(databaseHolds(GONE).await<JsBoolean>().toBoolean())
            next.die()
        }
        assertTrue(cuts >= 3, "$cuts cuts")
    }

    /** The first tab began, another one finished it and got new recordings. They are not part of that deletion. */
    @Test
    fun aDeletionThatAnotherTabFinishedTakesNothingNew() = runTest(timeout = LIMIT) {
        full().die()
        val first = cutFiles(2).whenOpen()
        assertEquals(DeleteResult.UNFINISHED, first.deleter.deleteEverything())
        val second = tab().whenOpen()
        assertIs<FileOutcome.Synced>(second.add(STAYS))
        second.end()
        eventually { first.deleter.finish() == DeleteResult.DONE }
        assertEquals(listOf(STAYS), first.deleter.index.things())
        assertNotNull(first.deleter.index.get(ArchiveKey(STAYS, NAME)))
    }

    @Test
    fun theSamePageFinishesByItsNextWrite() = runTest(timeout = LIMIT) {
        for (all in listOf(false, true)) {
            full().die()
            val tab = cutFiles(3).whenOpen()
            assertEquals(DeleteResult.UNFINISHED, if (all) tab.deleter.deleteEverything() else tab.deleter.deleteThing(GONE))
            assertFalse(assertIs<FileOutcome.Synced>(tab.add(GONE)).alreadyArchived)
            assertEquals(1, tab.deleter.index.observeThing(GONE).first().size)
            assertEquals(if (all) 1 else 2, tab.deleter.index.things().size)
            tab.die()
        }
    }

    @Test
    fun aSecondTabGetsNothingDuringADeletion() = runTest(timeout = LIMIT) {
        for (all in listOf(false, true)) {
            val first = full()
            val second = tab()
            suspend fun problem() = (runCatching { second.files.open() }.exceptionOrNull() as? WebStorageException)?.problem
            assertEquals(WebStorageProblem.IN_USE, problem())
            assertEquals(DeleteResult.IN_USE, second.deleter.deleteThing(GONE))
            assertEquals(DeleteResult.IN_USE, second.deleter.deleteEverything())
            var ran = false
            assertFailsWith<WebStorageException> { second.deleter.whileWriting { ran = true } }
            assertFalse(ran, "a deletion of the first tab may still have to be finished")
            first.assertHolds(GONE)
            val deletion = async { if (all) first.deleter.deleteEverything() else first.deleter.deleteThing(GONE) }
            testScheduler.runCurrent()
            var asked = 0
            while (deletion.isActive) {
                assertEquals(WebStorageProblem.IN_USE, problem())
                assertFalse(second.database.gate.tryOpen())
                asked++
            }
            assertTrue(asked > 0)
            assertEquals(DeleteResult.DONE, deletion.await())
            assertEquals(WebStorageProblem.IN_USE, problem(), "the first tab goes on")
            // Every tab here is in one window, so the second one sleeps with the first and wakes after it.
            first.die()
            sleep(100).await<JsAny?>()
            wake()
            second.whenOpen().assertHoldsNothingOf(GONE)
            second.die()
        }
    }

    @Test
    fun aDeletionDuringAnImportIsRefusedAndAnImportWaitsForADeletion() = runTest(timeout = LIMIT) {
        val tab = full()
        val goOn = CompletableDeferred<Unit>()
        val runs = CompletableDeferred<Unit>()
        val import = launch {
            tab.deleter.whileWriting {
                runs.complete(Unit)
                goOn.await()
            }
        }
        runs.await()
        assertEquals(DeleteResult.BUSY, tab.deleter.finish())
        assertEquals(DeleteResult.BUSY, tab.deleter.deleteThing(GONE))
        assertEquals(DeleteResult.BUSY, tab.deleter.deleteEverything())
        tab.assertHolds(GONE)
        goOn.complete(Unit)
        import.join()

        val deletion = async { tab.deleter.deleteThing(GONE) }
        testScheduler.runCurrent()
        assertEquals(DeleteResult.BUSY, tab.deleter.deleteEverything(), "one at a time")
        assertIs<FileOutcome.Synced>(tab.add(GONE))
        assertTrue(deletion.isCompleted)
        assertEquals(DeleteResult.DONE, deletion.await())
        assertEquals(1, tab.deleter.index.observeThing(GONE).first().size, "the import came after")
    }

    /** A list that asks at the wrong moment would open the database again, before its folder is gone or while the new one is made. */
    @Test
    fun aPageThatReadsAllTheTimeDisturbsNoDeletion() = runTest(timeout = LIMIT) {
        val tab = full()
        var reading = true
        val seen = HashSet<String>()
        val reads = List(4) {
            launch {
                while (reading) {
                    seen += runCatching { "${tab.deleter.index.things().size}" }.getOrElse { if (failureOf(it) == DatabaseFailure.BUSY) "busy" else "$it" }
                    sleep(1).await<JsAny?>()
                }
            }
        }
        val states = ArrayList<DatabaseState>()
        val watch = launch { tab.database.gate.state.collect { states += it } }
        eventually { "2" in seen }
        assertEquals(DeleteResult.DONE, tab.deleter.deleteEverything())
        eventually { "0" in seen }
        reading = false
        reads.forEach { it.join() }
        watch.cancelAndJoin()
        assertEquals(setOf("2", "busy", "0"), seen)
        assertEquals(listOf<DatabaseState>(DatabaseState.Open), states, "busy is no failure, so no screen says one")
    }

    /** Chrome refuses to remove a folder with an open file, and frees the files of an ended worker late. */
    @Test
    fun aFileThatIsFreedLateIsWaitedFor() = runTest(timeout = LIMIT) {
        val tab = full()
        for (path in listOf("opensensor/archive/$GONE/held", "opensensor-db/held")) {
            holdFile(path, 700).await<JsAny?>()
            assertEquals(DeleteResult.DONE, if (path.startsWith("opensensor-db")) tab.deleter.deleteEverything() else tab.deleter.deleteThing(GONE), path)
            tab.assertHoldsNothingOf(GONE)
        }
    }

    /** Averages it still has in memory would come back after the deletion. */
    @Test
    fun aDeletionWaitsForAPassOfHistory() = runTest(timeout = LIMIT) {
        val tab = full()
        for (delete in listOf(suspend { tab.deleter.deleteThing(GONE) }, suspend { tab.deleter.deleteEverything() })) {
            val goOn = CompletableDeferred<Unit>()
            val pass = launch { tab.history.derivePass { goOn.await() } }
            testScheduler.runCurrent()
            val deletion = async { delete() }
            sleep(500).await<JsAny?>()
            assertTrue(deletion.isActive)
            tab.assertHolds(STAYS)
            goOn.complete(Unit)
            pass.join()
            assertEquals(DeleteResult.DONE, deletion.await())
        }
    }

    /** So a page that forgets [WebArchiveDeleter.whileWriting] adds nothing at all, which its first import shows. */
    @Test
    fun aWriteThatGoesAroundIsRefused() = runTest(timeout = LIMIT) {
        val tab = full()
        val key = ArchiveKey(GONE, OTHER_NAME)
        val record = ArchiveRecord(GONE, OTHER_NAME, 1, 1, "a", 1, "s")
        assertFailsWith<IllegalStateException> { tab.deleter.store.openPartial(key, PartialMeta(1, 1)) }
        assertFailsWith<IllegalStateException> { tab.deleter.store.commit(ArchiveKey(GONE, HALF)) }
        assertFailsWith<IllegalStateException> { tab.deleter.index.put(record) }
        assertFailsWith<IllegalStateException> { tab.deleter.index.putIfAbsent(record) }
        tab.assertHolds(GONE)
        assertTrue(tab.deleter.whileWriting { tab.deleter.whileWriting { tab.deleter.index.putIfAbsent(record) } }, "one inside another")
        assertEquals(DeleteResult.DONE, tab.deleter.deleteThing(GONE))
    }

    /** Chrome then makes no file, not even an empty one, and refuses each write that needs more room. */
    @Test
    fun aFullStorageCanBeEmptied() = runTest(timeout = LIMIT) {
        for (all in listOf(false, true)) {
            full().die()
            val tab = tab(fullWorker(webFixtureBytes("opfs-worker.js").decodeToString())).whenOpen()
            assertEquals(WebStorageProblem.FULL, assertFailsWith<WebStorageException> { tab.files.start("p", "p.meta", "", keep = false) }.problem)
            assertEquals(DeleteResult.DONE, if (all) tab.deleter.deleteEverything() else tab.deleter.deleteThing(GONE))
            tab.assertHoldsNothingOf(GONE)
            tab.die()
        }
    }

    /**
     * [DeleteResult.FAILED] promises that nothing goes later either. A flush that fails leaves its bytes in the file, and the next
     * tab goes by them.
     */
    @Test
    fun theAnswerIsTrueWhenTheNoteOfADeletionCannotBeStored() = runTest(timeout = LIMIT) {
        val source = webFixtureBytes("opfs-worker.js").decodeToString()
        for (all in listOf(false, true)) {
            val results = HashSet<DeleteResult>()
            for (fault in listOf("flush", "write", "short")) {
                for (times in listOf(1, 1_000)) {
                    for (nth in 1..4) {
                        full().die()
                        val tab = tab(noteFault(fault, nth, times, source)).whenOpen()
                        val result = if (all) tab.deleter.deleteEverything() else tab.deleter.deleteThing(GONE)
                        val message = "$fault $nth, $times times, all $all, $result"
                        results += result
                        // The note itself fails first. It can be taken back once writing works again, and else nobody knows.
                        if (nth == 1) assertEquals(if (times == 1) DeleteResult.FAILED else DeleteResult.UNFINISHED, result, message)
                        if (result == DeleteResult.FAILED) for (thing in listOf(GONE, STAYS)) tab.assertHolds(thing)
                        if (result == DeleteResult.DONE) tab.assertHoldsNothingOf(GONE, message)
                        tab.die()
                        val next = tab().whenOpen()
                        assertEquals(DeleteResult.DONE, next.finishAll(), message)
                        val isWhole = next.stored(GONE).isNotEmpty()
                        when (result) {
                            DeleteResult.FAILED -> assertTrue(isWhole, message)
                            DeleteResult.DONE -> assertFalse(isWhole, message)
                            else -> assertEquals(DeleteResult.UNFINISHED, result, message)
                        }
                        if (isWhole) next.assertHolds(GONE) else next.assertHoldsNothingOf(GONE, message)
                        if (isWhole || !all) next.assertHolds(STAYS) else next.assertHoldsNothingOf(STAYS, message)
                        next.die()
                    }
                }
            }
            assertEquals(setOf(DeleteResult.FAILED, DeleteResult.UNFINISHED), results - DeleteResult.DONE)
        }
    }

    /** A second try that cannot be noted is no reason to say that nothing changed. */
    @Test
    fun aDeletionThatBeganIsNeverSaidToHaveFailed() = runTest(timeout = LIMIT) {
        full().die()
        val first = cutFiles(3).whenOpen()
        assertEquals(DeleteResult.UNFINISHED, first.deleter.deleteThing(GONE))
        first.die()
        val second = tab(noteFault("write", 1, 1, webFixtureBytes("opfs-worker.js").decodeToString())).whenOpen()
        assertEquals(DeleteResult.UNFINISHED, second.deleter.deleteThing(GONE))
        second.die()
        val broken = tab { missingWorker() }
        eventually { runCatching { broken.files.open() }.isSuccess }
        assertEquals(DeleteResult.UNFINISHED, broken.deleter.deleteThing(GONE))
    }

    /** Written halfway, a name can be the one of another sensor. */
    @Test
    fun aNoteWrittenHalfwayNamesNoOtherSensor() = runTest(timeout = LIMIT) {
        val source = webFixtureBytes("opfs-worker.js").decodeToString()
        full().die()
        val seen = HashSet<List<String>>()
        for (length in 0..40) {
            val tab = tab(noteFault("cut", length, 1, source))
            eventually { runCatching { tab.files.open() }.isSuccess }
            assertFailsWith<WebStorageException> { tab.files.removeFolders("one-two-three", "no/such/folder") }
            tab.die()
            val next = tab()
            eventually { runCatching { next.files.open() }.isSuccess }
            seen.add(next.files.deletions())
            next.die()
        }
        assertEquals(setOf(emptyList(), listOf("one-two-three")), seen)
    }

    /** Whichever part of the note is lost later, what was added after the deletion stays. */
    @Test
    fun aDeletionThatEndedNeverCountsAgain() = runTest(timeout = LIMIT) {
        for (slot in 0..1) {
            val tab = full()
            assertEquals(DeleteResult.DONE, tab.deleter.deleteThing(GONE))
            assertIs<FileOutcome.Synced>(tab.add(GONE))
            tab.die()
            eventually { runCatching { clearSlot(slot).await<JsAny?>() }.isSuccess }
            val next = tab().whenOpen()
            assertEquals(DeleteResult.DONE, next.finishAll())
            assertEquals(1, next.stored(GONE).size)
            next.die()
        }
    }

    /** With too little room for `VACUUM` the sensor is gone for the app and everything else goes on. */
    @Test
    fun littleRoomLeavesTracesAndStopsNoImport() = runTest(timeout = LIMIT) {
        val results = ArrayList<DeleteResult>()
        for (room in listOf(0, 200_000, 800_000, 1_000_000, 100_000_000)) {
            full().apply {
                for (thing in listOf(GONE, STAYS)) fillMany(thing, if (thing == GONE) 1_000 else 20_000)
                die()
            }
            val tab = tab { faultyWorker("room $room") }.whenOpen()
            val result = tab.deleter.deleteThing(GONE).also { results += it }
            if (result == DeleteResult.TRACES_LEFT) {
                tab.assertHoldsNothingOf(GONE)
                assertTrue(databaseHolds(GONE).await<JsBoolean>().toBoolean(), "so DONE would be wrong")
                assertFalse(noteHolds(GONE).await<JsBoolean>().toBoolean(), "the note keeps no name either")
                assertEquals(DeleteResult.TRACES_LEFT, tab.deleter.finish())
                tab.add(STAYS, OTHER_NAME, recording(9)).let { assertIs<FileOutcome.Synced>(it) }
                repeat(5) { assertEquals(DeleteResult.TRACES_LEFT, tab.deleter.clearTraces()) }
                assertEquals(listOf("~0"), tab.files.deletions(), "a full storage is no try, so the next visit can do it")
            }
            tab.die()
            val next = tab().whenOpen()
            assertEquals(DeleteResult.DONE, next.finishAll(), "$room bytes, $result")
            next.assertHoldsNothingOf(GONE)
            assertFalse(databaseHolds(GONE).await<JsBoolean>().toBoolean(), "$room bytes, $result")
            next.assertManyRowsAreWhole(20_000, "$room bytes, $result")
            assertEquals(DeleteResult.DONE, next.finishAll())
            next.die()
        }
        assertEquals(DeleteResult.DONE, results.last(), "$results")
        assertTrue(results.any { it == DeleteResult.TRACES_LEFT }, "$results")
    }

    /** The next deletion writes the file anew too, and so ends what the first one left. */
    @Test
    fun theNextDeletionClearsTheTraces() = runTest(timeout = LIMIT) {
        full().apply {
            fillMany(STAYS, 20_000)
            die()
        }
        val tab = tab { faultyWorker("room 800000") }.whenOpen()
        assertEquals(DeleteResult.TRACES_LEFT, tab.deleter.deleteThing(GONE))
        tab.die()
        val next = tab().whenOpen()
        assertEquals(DeleteResult.DONE, next.deleter.deleteThing(STAYS))
        assertFalse(databaseHolds(GONE).await<JsBoolean>().toBoolean())
        assertEquals(emptyList(), next.files.deletions())
    }

    /** A phone may end the page for the memory of `VACUUM`. That must not keep the name, and not come back at every start. */
    @Test
    fun aPageThatAlwaysEndsInVacuumIsLeftAloneAfterThreeTries() = runTest(timeout = LIMIT) {
        full().die()
        var tries = 0
        suspend fun phone() = tab {
            dyingAtVacuum(startWorker()) {
                tries++
                hide()
            }
        }.whenOpen()
        phone().run {
            assertEquals(DeleteResult.TRACES_LEFT, deleter.deleteThing(GONE))
            die()
        }
        assertFalse(noteHolds(GONE).await<JsBoolean>().toBoolean(), "the name goes before the step that can end the page")
        for (start in 1..5) {
            val tab = phone()
            val before = tries
            assertEquals(DeleteResult.TRACES_LEFT, tab.deleter.finish())
            assertIs<FileOutcome.Synced>(tab.add(STAYS, OTHER_NAME, recording(9)))
            assertEquals(before, tries, "the start of the page and an import do not try")
            tab.assertHoldsNothingOf(GONE)
            assertEquals(DeleteResult.TRACES_LEFT, tab.deleter.clearTraces())
            assertEquals(minOf(start + 1, 3), tries)
            tab.die()
        }
        val well = tab().whenOpen()
        assertEquals(DeleteResult.TRACES_LEFT, well.deleter.clearTraces())
        assertTrue(databaseHolds(GONE).await<JsBoolean>().toBoolean(), "so DONE would be wrong")
        assertEquals(DeleteResult.DONE, well.deleter.deleteThing(OTHER))
        assertFalse(databaseHolds(GONE).await<JsBoolean>().toBoolean())
        assertEquals(DeleteResult.DONE, well.deleter.clearTraces())
        well.assertHoldsOneMore(STAYS)
    }

    /** The start of a page ends a deletion that was cut short, but leaves the long step for later. */
    @Test
    fun theStartOfAPageWritesNoDatabaseAnew() = runTest(timeout = LIMIT) {
        full().die()
        cutFiles(3).whenOpen().run {
            assertEquals(DeleteResult.UNFINISHED, deleter.deleteThing(GONE))
            die()
        }
        var tries = 0
        val next = tab { dyingAtVacuum(startWorker()) { tries++ } }.whenOpen()
        assertEquals(DeleteResult.UNFINISHED, next.deleter.clearTraces(), "first the deletion")
        assertEquals(DeleteResult.TRACES_LEFT, next.deleter.finish())
        next.assertHoldsNothingOf(GONE)
        assertEquals(0, tries)
        next.die()
        assertEquals(DeleteResult.DONE, tab().whenOpen().deleter.clearTraces())
        assertFalse(databaseHolds(GONE).await<JsBoolean>().toBoolean())
    }

    /** An earlier deletion may be noted there, so "nothing goes later" would be wrong. */
    @Test
    fun filesThatDoNotOpenSayNothingAboutAnEarlierDeletion() = runTest(timeout = LIMIT) {
        full().die()
        cutFiles(3).whenOpen().run {
            assertEquals(DeleteResult.UNFINISHED, deleter.deleteThing(GONE))
            die()
        }
        tab("/no-such-worker.js").run {
            for (answer in listOf(deleter.deleteThing(GONE), deleter.deleteEverything(), deleter.finish(), deleter.clearTraces())) assertEquals(DeleteResult.NOT_OPEN, answer)
            die()
        }
        val next = tab().whenOpen()
        assertEquals(DeleteResult.DONE, next.finishAll())
        next.assertHoldsNothingOf(GONE)
        next.assertHolds(STAYS)
    }

    /** Two bytes that make one letter must not move the second slot. The open would miss that everything has to go. */
    @Test
    fun aDamagedSlotLeavesTheOtherOneReadable() = runTest(timeout = LIMIT) {
        full().run {
            // An ended deletion, so that the next note goes to the second slot.
            assertTrue(files.removeFolders("one", "no/such/folder"))
            files.endDeletion("one")
            die()
        }
        cutFiles(2).whenOpen().run {
            assertEquals(DeleteResult.UNFINISHED, deleter.deleteEverything())
            die()
        }
        assertEquals("*", secondSlot().await<JsString>().toString().trimEnd('\u0000').substringAfterLast('\n'))
        eventually { runCatching { clearSlot(0, damaged = true).await<JsAny?>() }.isSuccess }
        val next = tab()
        eventually { runCatching { next.files.open() }.isSuccess }
        for (thing in listOf(GONE, STAYS)) assertEquals(emptyMap(), next.stored(thing), "the open itself ends it")
    }

    @Test
    fun aDatabaseThatDoesNotOpenKeepsTheFilesOfASensorButNotEverything() = runTest(timeout = LIMIT) {
        full().die()
        var broken = true
        val tab = tab { if (broken) missingWorker() else startWorker() }
        eventually { runCatching { tab.files.open() }.isSuccess }
        assertEquals(DeleteResult.FAILED, tab.deleter.deleteThing(GONE))
        assertEquals(3, tab.stored(GONE).size)
        assertEquals(DeleteResult.UNFINISHED, tab.deleter.deleteEverything())
        broken = false
        assertEquals(DeleteResult.DONE, tab.deleter.finish())
        assertEquals(DatabaseState.Open, tab.database.gate.state.value)
        tab.assertHoldsNothingOf(GONE)
    }

    private fun recording(seed: Int): ByteArray = ParquetVerify.MAGIC + Random(seed).nextBytes(3_000) + ParquetVerify.MAGIC

    private companion object {
        const val WORKER = "/fixtures/opfs-worker.js"

        /**
         * The longest test opens 144 tabs at about 0.15 seconds each, 33 seconds in all, and takes 7 times as long on a processor that
         * four programs share. Below the limit of Mocha in `tools/web-test`, since a test that Mocha gives up runs on and takes the
         * lock from the next one.
         */
        val LIMIT = 5.minutes
        const val DERIVED = "/derived/v1"
        const val GONE = "53315f5f-cb85-4d8d-b623-d56266084189"
        const val OTHER = "never-seen"
        const val STAYS = "0b6c1f0e-8a43-4a6e-9f0e-2f8d7f0a1c55"
        const val NAME = "year=2026/month=10/day=01/data_0000.parquet"
        const val OTHER_NAME = "year=2026/month=10/day=01/data_0100.parquet"
        const val HALF = "year=2026/month=10/day=01/data_0001.parquet"
    }
}

private fun hide(): Unit = js("{ window.dispatchEvent(new Event('pagehide')); }")

private fun wake(): Unit = js("{ window.dispatchEvent(new Event('pageshow')); }")

private fun sleep(ms: Int): Promise<JsAny?> = js("new Promise((resolve) => setTimeout(() => resolve(null), ms))")

/** Empty once all is gone. Else what is in the way, such as a file that a worker still holds, and the locks somebody has. */
private fun clearSite(archive: String, mark: String, database: String): Promise<JsString> = js(
    """navigator.storage.getDirectory().then(async (root) => {
        for (const name of [archive, mark, database]) {
            try { await root.removeEntry(name, { recursive: true }); } catch (e) {
                if (e.name === "NotFoundError") continue;
                const locks = (await navigator.locks.query()).held.map((lock) => lock.name);
                return name + " " + e.name + ", locks held [" + locks + "]";
            }
        }
        return "";
    })""",
)

/** Holds a new file open for [ms] from another worker, and answers once it does. */
private fun holdFile(path: String, ms: Int): Promise<JsAny?> = js(
    """new Promise((resolve, reject) => {
        const hold = async ({ data }) => {
            let folder = await navigator.storage.getDirectory();
            const parts = data.path.split("/"), name = parts.pop();
            for (const part of parts) folder = await folder.getDirectoryHandle(part);
            const handle = await (await folder.getFileHandle(name, { create: true })).createSyncAccessHandle();
            postMessage(0);
            setTimeout(() => { handle.close(); close(); }, data.ms);
        };
        const worker = new Worker(URL.createObjectURL(new Blob(["onmessage = " + hold], { type: "text/javascript" })));
        worker.onmessage = () => resolve(null);
        worker.onerror = reject;
        worker.postMessage({ path, ms });
    })""",
)

private fun folders(): Promise<JsString> = js(
    """navigator.storage.getDirectory().then(async (root) => {
        const names = [];
        for await (const name of root.keys()) if (name.startsWith("opensensor")) names.push(name);
        return names.sort().join();
    })""",
)

/** Looks for [text] in every byte of the folder of the database. */
private fun databaseHolds(text: String): Promise<JsBoolean> = js(
    """navigator.storage.getDirectory().then(async (root) => {
        const pool = await (await root.getDirectoryHandle("opensensor-db")).getDirectoryHandle(".opaque");
        for await (const entry of pool.values()) {
            const bytes = await (await entry.getFile()).arrayBuffer();
            if (new TextDecoder("latin1").decode(bytes).includes(text)) return true;
        }
        return false;
    })""",
)

private fun noteHolds(text: String): Promise<JsBoolean> = js(
    "navigator.storage.getDirectory().then((root) => root.getFileHandle('opensensor-deletions')).then((file) => file.getFile()).then((file) => file.text()).then((all) => all.includes(text))",
)

private fun secondSlot(): Promise<JsString> = js(
    "navigator.storage.getDirectory().then((root) => root.getFileHandle('opensensor-deletions')).then((file) => file.getFile()).then((file) => file.slice(4096).text())",
)

/** Empties one of the two slots of the note, as a disk that lost it, or fills it with letters of two bytes. */
private fun clearSlot(slot: Int, damaged: Boolean = false): Promise<JsAny?> = js(
    """new Promise((resolve, reject) => {
        const clear = async ({ data }) => {
            try {
                const file = await (await navigator.storage.getDirectory()).getFileHandle("opensensor-deletions");
                const handle = await file.createSyncAccessHandle();
                handle.write(data.damaged ? new TextEncoder().encode("\u00e9".repeat(2048)) : new Uint8Array(4096), { at: 4096 * data.slot });
                handle.close();
                postMessage(true);
            } catch (e) { postMessage(false); }
            close();
        };
        const worker = new Worker(URL.createObjectURL(new Blob(["onmessage = " + clear], { type: "text/javascript" })));
        worker.onmessage = ({ data }) => data ? resolve(null) : reject(new Error("held"));
        worker.onerror = reject;
        worker.postMessage({ slot, damaged });
    })""",
)

/**
 * The address of an archive worker that cannot store its note. Once a deletion began, the flush or write number [nth] of the
 * note and the next ones fail, [times] in all. A "short" write stores half of its bytes first. A "cut" one stores [nth] bytes, and
 * nothing that follows arrives, as when the computer stops.
 */
private fun noteFault(kind: String, nth: Int, times: Int, source: String): String = js(
    """{
    const prefix = (kind, nth, times) => {
        const files = FileSystemSyncAccessHandle.prototype;
        const { write, flush } = files;
        const access = FileSystemFileHandle.prototype.createSyncAccessHandle;
        const notes = new WeakSet();
        let armed = false, count = 0, stopped = false;
        addEventListener("message", ({ data }) => { if (data.op.startsWith("remove")) armed = true; });
        FileSystemFileHandle.prototype.createSyncAccessHandle = async function () {
            const handle = await access.call(this);
            if (this.name === "opensensor-deletions") notes.add(handle);
            return handle;
        };
        const fails = (handle) => armed && notes.has(handle) && ++count >= nth && count < nth + times;
        const error = () => new DOMException("", "UnknownError");
        files.flush = function () {
            if (kind === "flush" && fails(this)) throw error();
            return flush.call(this);
        };
        files.write = function (bytes, options) {
            if (kind === "cut" && armed && notes.has(this)) {
                if (!stopped) write.call(this, bytes.subarray(0, nth), options);
                stopped = true;
                throw error();
            }
            if (kind === "flush" || kind === "cut" || !fails(this)) return write.call(this, bytes, options);
            if (kind === "short") write.call(this, bytes.subarray(0, bytes.length / 2), options);
            throw error();
        };
    };
    const code = "(" + prefix + ")(" + JSON.stringify(kind) + "," + nth + "," + times + ");" + source;
    return URL.createObjectURL(new Blob([code], { type: "text/javascript" }));
    }""",
)

/** From now on the requests to a worker of [cuttingAt] count. */
private fun arm(on: Boolean = true): Unit = js("{ globalThis.cutIsArmed = on; }")

/** Before the request number [cut] the whole tab ends, once. */
private fun cuttingAt(worker: JsWorker, cut: Int, onCut: () -> Unit): JsWorker = js(
    """{
    let count = 0;
    const post = worker.postMessage;
    worker.postMessage = function (...args) {
        if (globalThis.cutIsArmed && ++count === cut) { globalThis.cutIsArmed = false; onCut(); }
        else post.apply(this, args);
    };
    return worker;
    }""",
)

/** The tab ends in place of each `VACUUM`. */
private fun dyingAtVacuum(worker: JsWorker, onVacuum: () -> Unit): JsWorker = js(
    """{
    let next = false;
    const post = worker.postMessage;
    worker.postMessage = function (message, ...more) {
        if (message.cmd === "prepare" && message.sql === "VACUUM") next = true;
        else if (next && message.cmd === "run") { next = false; return onVacuum(); }
        post.call(this, message, ...more);
    };
    return worker;
    }""",
)

/** The whole tab ends [ms] after `VACUUM` began. */
private fun cuttingVacuum(worker: JsWorker, ms: Int, onCut: () -> Unit): JsWorker = js(
    """{
    let next = false;
    const post = worker.postMessage;
    worker.postMessage = function (message, ...more) {
        post.call(this, message, ...more);
        if (message.cmd === "prepare" && message.sql === "VACUUM") next = true;
        else if (next && message.cmd === "run") { next = false; setTimeout(onCut, ms); }
    };
    return worker;
    }""",
)

/**
 * The address of the archive worker that dies once, before its step number [cut] of a deletion. A step is a file opened for
 * writing, a removal, a removal that stops after half of a folder, or an answer.
 */
private fun cuttingWorker(cut: Int, source: String): String = js(
    """{
    const prefix = (cut, done) => {
        const post = globalThis.postMessage.bind(globalThis);
        const home = () => navigator.storage.getDirectory();
        const { removeEntry, getFileHandle, getDirectoryHandle } = FileSystemDirectoryHandle.prototype;
        const access = FileSystemFileHandle.prototype.createSyncAccessHandle;
        let count = 0, armed = false, checked = false;
        addEventListener("message", ({ data }) => { if (data.op.startsWith("remove")) armed = true; });
        const step = async () => {
            if (!armed) return;
            if (!checked) {
                checked = true;
                const died = await getFileHandle.call(await home(), done).then(() => true, () => false);
                if (died) cut = Infinity;
            }
            if (++count !== cut) return;
            await getFileHandle.call(await home(), done, { create: true });
            post({ gone: true });
            close();
            await new Promise(() => {});
        };
        FileSystemDirectoryHandle.prototype.removeEntry = async function (name, options) {
            await step();
            if (options && options.recursive && count + 1 === cut) {
                const half = await getDirectoryHandle.call(this, name).catch(() => null);
                if (half) for await (const child of half.keys()) { await removeEntry.call(half, child, options); break; }
            }
            if (options && options.recursive) await step();
            return removeEntry.call(this, name, options);
        };
        FileSystemFileHandle.prototype.createSyncAccessHandle = async function () {
            await step();
            return access.call(this);
        };
        globalThis.postMessage = async (answer, moved) => { await step(); post(answer, moved); };
    };
    const code = "(" + prefix + ")(" + cut + ", 'cut-" + crypto.randomUUID() + "');" + source;
    return URL.createObjectURL(new Blob([code], { type: "text/javascript" }));
    }""",
)

/** The address of an archive worker over a full storage. The first removal makes room. */
private fun fullWorker(source: String): String = js(
    """{
    const prefix = () => {
        const { removeEntry, getFileHandle } = FileSystemDirectoryHandle.prototype;
        const { write } = FileSystemSyncAccessHandle.prototype;
        let full = true;
        FileSystemDirectoryHandle.prototype.removeEntry = function (...args) { full = false; return removeEntry.apply(this, args); };
        FileSystemDirectoryHandle.prototype.getFileHandle = function (name, options) {
            return getFileHandle.call(this, name).catch((e) => {
                if (!options || !options.create) throw e;
                if (full) throw new DOMException("", "QuotaExceededError");
                return getFileHandle.call(this, name, options);
            });
        };
        FileSystemSyncAccessHandle.prototype.write = function (bytes, at) {
            if (full && at.at + bytes.byteLength > this.getSize()) throw new DOMException("", "QuotaExceededError");
            return write.call(this, bytes, at);
        };
    };
    return URL.createObjectURL(new Blob(["(" + prefix + ")();" + source], { type: "text/javascript" }));
    }""",
)
