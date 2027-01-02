@file:OptIn(ExperimentalWasmJsInterop::class)

package space.opensensor.web

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.await
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import space.opensensor.data.local.database.DatabaseEra
import space.opensensor.data.local.database.DeleteResult
import space.opensensor.data.protocol.ParquetVerify
import space.opensensor.family.air.AirFamily
import space.opensensor.imports.ImportResult
import space.opensensor.imports.NotAddedReason
import space.opensensor.storage.DatabaseProblem
import space.opensensor.storage.OpfsFiles
import kotlin.js.Promise
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** What real boards wrote, through the file objects of the browser into its storage, its database and History. */
class WebArchiveTest {
    private val pages = ArrayList<Pair<WebArchive, CoroutineScope>>()

    @BeforeTest
    fun install() = AirFamily.install()

    @AfterTest
    fun closeAll() = pages.forEach { (archive, scope) ->
        scope.cancel()
        archive.close()
    }

    /** A tab that shows My files. */
    private fun page(worker: String = WORKER, slowMs: Long = 60_000): WebArchive {
        val scope = CoroutineScope(Job() + Dispatchers.Default)
        return WebArchive(worker, scope, slowMs).also { archive ->
            pages += archive to scope
            scope.launch { archive.watch() }
        }
    }

    /** All of a closed tab ends at once. */
    private suspend fun closePage(archive: WebArchive) {
        val job = pages.first { it.first === archive }.second.coroutineContext.job
        soon {
            job.cancelAndJoin()
            archive.close()
        }
    }

    private suspend fun <T> soon(block: suspend () -> T): T = withContext(Dispatchers.Default) { withTimeout(30.seconds) { block() } }

    private suspend fun fresh() {
        for (folder in listOf("opensensor", "opensensor-db")) soon { clear(folder).await<JsAny?>() }
    }

    private suspend fun WebArchive.open() = soon { door.first { it == ArchiveDoor.Open } }

    private suspend fun chosen(path: String, name: String = path.substringAfterLast('/')) = BrowserFile(fileOf("/fixtures/golden/$path", name).await<JsAny>())

    private suspend fun boards() = listOf(chosen("m5stack-cores3/data_1300.parquet"), chosen("elecrow-crowpanel-epaper-42/data_0900.parquet"), chosen("waveshare-esp32-s3-sim7670g/data_0815.parquet"))

    @Test
    fun aFileOfTheBrowserIsReadInSlices() = runTest {
        val file = chosen("m5stack-cores3/data_1300.parquet")
        val all = file.read(0, file.size.toInt())
        assertEquals(file.size, all.size.toLong())
        assertTrue(ParquetVerify.hasMagic(all.copyOf(4), all.copyOfRange(all.size - 4, all.size)))
        assertContentEquals(all.copyOfRange(5, 18), file.read(5, 13))
        assertEquals("data_1300.parquet", file.name)
    }

    @Test
    fun addedRecordingsShowInHistoryAndAreStillThereAfterAReload() = runTest(timeout = 90.seconds) {
        fresh()
        val first = page()
        first.open()
        val result: ImportResult = soon { first.import(boards() + chosen("m5stack-cores3/data_1300.json")) }
        assertEquals(listOf(NotAddedReason.NOT_A_RECORDING), result.notAdded.map { it.reason })
        assertEquals(3, result.added.size)
        first.showInHistory(result.copy(added = result.added.take(1)))
        val shown = soon { first.history.state.first { it.thing != null && it.series != null && it.days.firstDayS != null } }
        assertEquals(result.added.first().thing, shown.thing)
        assertEquals(result.added.map { it.thing }.toSet(), shown.things.toSet())
        assertEquals(result.added.map { it.thing }.toSet(), shown.boards?.keys)
        assertTrue(shown.boards.orEmpty().values.all { it != null && " with " !in it }, "${shown.boards}")
        assertEquals(3, soon { first.index.here().first { here -> here.recordings == 3 && here.sensors.all { it.board != null } } }.sensors.size)
        // A sensor chosen in History gives way to the next import, also when all of it is here already.
        first.history.selectThing(result.added[1].thing)
        soon { first.history.state.first { it.thing == result.added[1].thing } }
        val repeated = soon { first.import(boards().takeLast(1)) }
        assertEquals(1, repeated.alreadyHere.size)
        first.showInHistory(repeated)
        soon { first.history.state.first { it.thing == result.added[2].thing } }
        closePage(first)

        val second = page()
        second.open()
        val again = soon { second.history.state.first { it.thing != null && it.series != null && it.days.firstDayS != null } }
        assertEquals(shown.things, again.things)
        assertEquals(again.things.last(), again.thing, "the sensor with the newest reading")
        assertEquals(listOf(1, 1, 1), soon { second.index.here().first() }.sensors.map { it.recordings })
    }

    /** A recording of before stac-opensensor v0.2.0 beside one of today. */
    @Test
    fun anOldRecordingIsRefusedAndTheOneBesideItIsAdded() = runTest(timeout = 90.seconds) {
        fresh()
        val first = page()
        first.open()
        val old = BrowserFile(oldVersionOf("/fixtures/golden/m5stack-cores3/data_1300.parquet", "data_1300.parquet").await<JsAny>())
        val current = chosen("elecrow-crowpanel-epaper-42/data_0900.parquet")
        val result = soon { first.import(listOf(old, current)) }
        assertEquals(listOf("data_1300.parquet" to NotAddedReason.OLD_NAME), result.notAdded.map { it.source to it.reason })
        val added = result.added.single()
        first.showInHistory(result)
        assertEquals(added.thing, soon { first.history.state.first { it.series != null && it.days.firstDayS != null } }.thing)
        val here = soon { first.index.here().first() }
        assertEquals(listOf(added.thing to 1), here.sensors.map { it.thing to it.recordings })
    }

    /** The tab ended after the file was stored and before its record. */
    @Test
    fun theStartRecordsAFileThatHasNoRecord() = runTest(timeout = 90.seconds) {
        fresh()
        val first = page()
        first.open()
        val key = soon { first.import(boards().take(1)) }.added.single()
        soon { first.index.remove(key) }
        closePage(first)

        val second = page()
        second.open()
        val record = soon { second.index.observeAll().first { records -> records.any { it.key == key && it.isIndexed } } }.single()
        assertEquals("adopted", record.sourceDevice)
    }

    /** BUSY while the janitor of the start runs, so a deletion is asked for again, as a person would. */
    private suspend fun WebArchive.deleteSoon(what: ToDelete): DeleteResult = soon {
        var result = delete(what)
        while (result == DeleteResult.BUSY) {
            delay(50)
            result = delete(what)
        }
        result
    }

    /** What a tap on "Delete all files" in the list of now asks for. */
    private suspend fun WebArchive.all(): ToDelete = soon { index.here().first() }.toDelete

    private suspend fun WebArchive.sensor(thing: String): ToDelete = soon { index.here().first() }.sensors.single { it.thing == thing }.toDelete

    /** What a tap on "Delete all files" at the door asks for, once the door offers it. */
    private suspend fun WebArchive.offer(): ToDelete.Damaged = soon { ToDelete.Damaged(door.first { it.isOffer }.let { (it as ArchiveDoor.Failed).damaged!! }) }

    private val ArchiveDoor.isOffer: Boolean get() = this is ArchiveDoor.Failed && problem == ArchiveProblem.OTHER && damaged != null

    @Test
    fun deletedFilesAreGoneAfterAReloadAndCanBeAddedAgain() = runTest(timeout = 120.seconds) {
        fresh()
        val first = page()
        first.open()
        val added = soon { first.import(boards()) }.added
        first.showInHistory(ImportResult(added.take(1), emptyList(), emptyList()))
        soon { first.history.state.first { it.thing == added[0].thing } }
        assertEquals(DeleteResult.DONE, first.deleteSoon(first.sensor(added[0].thing)))
        assertEquals(added.drop(1).map { it.thing }.toSet(), soon { first.index.here().first { it.recordings == 2 } }.sensors.map { it.thing }.toSet())
        soon { first.history.state.first { it.thing != null && it.thing != added[0].thing } }
        assertEquals(1, soon { first.import(boards().take(1)) }.added.size)

        assertEquals(DeleteResult.DONE, first.deleteSoon(first.all()))
        assertEquals(0, soon { first.index.here().first { it.recordings == 0 } }.sensors.size)
        assertEquals(1, soon { first.import(boards().take(1)) }.added.size)
        assertEquals(DeleteResult.DONE, first.deleteSoon(first.all()))
        closePage(first)

        val second = page()
        second.open()
        assertEquals(0, soon { second.index.here().first() }.recordings)
    }

    @Test
    fun withADamagedDatabaseEverythingCanBeDeletedAndThePageGoesOn() = runTest(timeout = 120.seconds) {
        fresh()
        val first = page()
        first.open()
        soon { first.import(boards()) }
        closePage(first)
        // A worker that ended can still hold a file for a moment.
        soon { while (!damageDatabase().await<JsBoolean>().toBoolean()) delay(100) }

        val second = page()
        assertEquals(DeleteResult.DONE, second.deleteSoon(second.offer()))
        second.open()
        assertEquals(0, soon { second.index.here().first() }.recordings)
        assertEquals(1, soon { second.import(boards().take(1)) }.added.size)
    }

    /** The first folder goes and the rest fails, now and at each open. */
    @Test
    fun aDeletionCutShortIsKnownAtTheFailedDoorAndEndsInTheNextPage() = runTest(timeout = 120.seconds) {
        fresh()
        val first = page(halfDeletingWorker())
        first.open()
        soon { first.import(boards()) }
        assertEquals(DeleteResult.UNFINISHED, first.deleteSoon(first.all()))
        assertEquals(ArchiveDoor.Failed(ArchiveProblem.OTHER), soon { first.door.first { it is ArchiveDoor.Failed } })
        assertEquals(DeleteResult.UNFINISHED, first.left.value)
        closePage(first)

        val second = page()
        second.open()
        assertEquals(0, soon { second.index.here().first() }.recordings)
        assertEquals(null, second.left.value)
    }

    /** The first try at the opening fails, and the janitor of the same start finishes the deletion. */
    @Test
    fun aDeletionTheJanitorFinishedIsNoLongerSaid() = runTest(timeout = 120.seconds) {
        fresh()
        val first = page()
        first.open()
        val thing = soon { first.import(boards()) }.added.first().thing
        closePage(first)
        note(thing)
        val second = page(failingOnceWorker())
        val said = ArrayList<DeleteResult?>()
        val listening = CoroutineScope(Dispatchers.Default).launch { second.left.collect { said += it } }
        second.open()
        assertEquals(DeleteResult.UNFINISHED, soon { second.left.first { it != null } })
        soon { second.left.first { it == null } }
        assertEquals(2, soon { second.index.here().first { it.recordings == 2 } }.sensors.size)
        // Nothing of it is said again once the traces were cleared.
        soon { delay(3_000) }
        listening.cancel()
        assertEquals(listOf(null, DeleteResult.UNFINISHED, null), said)
    }

    /** Nothing tells this from a program that is still on its way, so the page offers another try and goes on waiting. */
    @Test
    fun aDatabaseWorkerThatSaysNothingLeavesAWayOut() = runTest(timeout = 120.seconds) {
        fresh()
        val end = silenceDatabaseWorkers()
        try {
            val archive = page(slowMs = 2_000)
            soon { archive.door.first { it == ArchiveDoor.StillOpening } }
            end()
            soon { delay(3_000) }
            assertEquals(ArchiveDoor.StillOpening, archive.door.value, "the silent one is still there")
            archive.tryAgain()
            assertEquals(ArchiveDoor.Opening, archive.door.value)
            archive.open()
        } finally {
            end()
        }
    }

    /** Else "Your files did not open" stands beside "The files are deleted." until the page asks again. */
    @Test
    fun theDoorOfADamagedDatabaseGoesWithItsDeletion() = runTest(timeout = 120.seconds) {
        fresh()
        page().run {
            open()
            soon { import(boards().take(1)) }
            closePage(this)
        }
        soon { while (!damageDatabase().await<JsBoolean>().toBoolean()) delay(100) }
        val archive = page()
        val offer = archive.offer()
        val doors = ArrayList<ArchiveDoor>()
        val deleting = Deleting(CoroutineScope(Dispatchers.Default), delete = { archive.delete(it).also { doors += archive.door.value } })
        deleting.start(offer)
        soon { deleting.state.first { it is DeleteState.Ended } }
        assertEquals(DeleteState.Ended(DeleteResult.DONE), deleting.state.value)
        assertEquals(false, doors.single() is ArchiveDoor.Failed)
        archive.open()
    }

    @Test
    fun aTryAgainThatWorksEndsTheDeletionAndItsWords() = runTest(timeout = 120.seconds) {
        fresh()
        val archive = page(halfDeletingWorker())
        archive.open()
        soon { archive.import(boards()) }
        val deleting = Deleting(CoroutineScope(Dispatchers.Default), delete = { archive.deleteSoon(it) })
        deleting.start(archive.all())
        soon { archive.door.first { it is ArchiveDoor.Failed } }
        soon { deleting.state.first { it == DeleteState.Ended(DeleteResult.UNFINISHED) } }
        assertEquals(listOf(DeleteResult.UNFINISHED), deleting.state.value.ends(archive.left.value))
        val end = makeRoom()
        try {
            soon {
                while (archive.door.value != ArchiveDoor.Open) {
                    archive.tryAgain()
                    delay(500)
                }
            }
            assertEquals(0, soon { archive.index.here().first() }.recordings)
            assertEquals(DeleteState.Ended(DeleteResult.UNFINISHED), deleting.state.value)
            assertEquals(emptyList(), deleting.state.value.ends(archive.left.value))
        } finally {
            end()
        }
    }

    /** Notes what an earlier page left. */
    private suspend fun note(deletion: String) = soon {
        val files = OpfsFiles(WORKER)
        files.open()
        files.endDeletion("none", instead = deletion)
        files.close()
    }

    @Test
    fun tracesOfAnEarlierPageAreClearedOrSaid() = runTest(timeout = 120.seconds) {
        fresh()
        val first = page()
        first.open()
        soon { first.import(boards().take(1)) }
        closePage(first)
        // As after three tries, which the deleter does not go over.
        note("~3")
        val second = page()
        second.open()
        soon { second.left.first { it == DeleteResult.TRACES_LEFT } }
        assertEquals(1, soon { second.index.here().first() }.recordings)
        assertEquals(DeleteResult.DONE, second.deleteSoon(second.all()))
        assertEquals(null, second.left.value)
        closePage(second)
    }

    @Test
    fun aDamagedDatabaseThatKeepsADeletionFromEndingIsSaid() = runTest(timeout = 120.seconds) {
        fresh()
        val first = page()
        first.open()
        val thing = soon { first.import(boards()) }.added.first().thing
        closePage(first)
        note(thing)
        soon { while (!damageDatabase().await<JsBoolean>().toBoolean()) delay(100) }
        val second = page()
        val offer = second.offer()
        assertEquals(DeleteResult.UNFINISHED, second.left.value)
        assertEquals(DeleteResult.DONE, second.deleteSoon(offer))
        second.open()
        assertEquals(null, second.left.value)
    }

    /** An archive of three recordings whose tab closed, and whose database is damaged. */
    private suspend fun damagedArchive() {
        fresh()
        page().run {
            open()
            soon { import(boards()) }
            closePage(this)
        }
        soon { while (!damageDatabase().await<JsBoolean>().toBoolean()) delay(100) }
    }

    /**
     * The first tab says "damaged" and sleeps. A second one makes a new archive with one recording meanwhile and closes. Answers
     * the first one, still asleep, and what it offers.
     */
    private suspend fun oldOfferOfADamagedDatabase(): Pair<WebArchive, ToDelete> {
        damagedArchive()
        val first = page()
        val offer = first.offer()
        sleep()
        val second = page()
        assertEquals(DeleteResult.DONE, second.deleteSoon(second.offer()))
        second.open()
        assertEquals(1, soon { second.import(boards().take(1)) }.added.size)
        closePage(second)
        return first to offer
    }

    /** The page leaves the old door by itself, and the new archive is whole. */
    private suspend fun WebArchive.assertHoldsTheNewArchive() {
        open()
        assertEquals(1, soon { index.here().first() }.recordings)
    }

    /** A refused deletion opens the database too, so the look at the door beside it finds it busy. Neither proves damage. */
    @Test
    fun anOldOfferOfADamagedDatabaseDoesNotDeleteTheNewArchive() = runTest(timeout = 120.seconds) {
        val (first, offer) = oldOfferOfADamagedDatabase()
        val looks = CoroutineScope(Dispatchers.Default)
        wake()
        try {
            val refused = looks.async { first.deleteSoon(offer) }
            // The page looks at the door in the middle of the deletion.
            repeat(5) {
                looks.launch { withTimeoutOrNull(900) { first.watch() } }
                soon { delay(20) }
            }
            assertEquals(DeleteResult.FAILED, soon { refused.await() })
            // The person taps again, while the page may still show the offer.
            assertEquals(DeleteResult.FAILED, first.deleteSoon(offer))
            first.assertHoldsTheNewArchive()
        } finally {
            looks.cancel()
        }
    }

    /** The person tapped the offer, and the page worked that off after its door had opened on the new archive of the other tab. */
    @Test
    fun aTapOnTheOfferThatRunsOnceTheDoorIsOpenDeletesNothing() = runTest(timeout = 120.seconds) {
        val (first, offer) = oldOfferOfADamagedDatabase()
        wake()
        first.open()
        assertEquals(DeleteResult.FAILED, first.deleteSoon(offer))
        first.assertHoldsTheNewArchive()
    }

    /** A second tap right after a deletion at the door. No other tab had the files, but the page made a new database and has a new file. */
    @Test
    fun aSecondTapOnTheOfferDoesNotDeleteWhatCameAfterTheFirst() = runTest(timeout = 120.seconds) {
        damagedArchive()
        val archive = page()
        val offer = archive.offer()
        assertEquals(DeleteResult.DONE, archive.deleteSoon(offer))
        assertEquals(false, archive.door.value.isOffer)
        assertEquals(1, soon { archive.import(boards().take(1)) }.added.size)
        assertEquals(DeleteResult.FAILED, archive.deleteSoon(offer))
        archive.assertHoldsTheNewArchive()
    }

    /** The page wakes while the other tab still has the new archive, and gets it once that one closes. */
    @Test
    fun aTapOnAnOldOfferWhileAnotherTabHasTheFilesDeletesNothing() = runTest(timeout = 120.seconds) {
        damagedArchive()
        val first = page()
        val offer = first.offer()
        sleep()
        val second = page()
        assertEquals(DeleteResult.DONE, second.deleteSoon(second.offer()))
        second.open()
        assertEquals(1, soon { second.import(boards().take(1)) }.added.size)
        wake()
        assertEquals(DeleteResult.IN_USE, soon { first.delete(offer) })
        soon { first.door.first { it == ArchiveDoor.InUse } }
        assertEquals(DeleteResult.IN_USE, soon { first.delete(offer) })
        closePage(second)
        first.assertHoldsTheNewArchive()
    }

    /** The files went, but the new database could not be made at once. The page makes it later, under the same lock. */
    @Test
    fun aDatabaseMadeLaterIsNeverOfferedForTheOldDamage() = runTest(timeout = 120.seconds) {
        damagedArchive()
        val archive = page()
        val offer = archive.offer()
        val doors = ArrayList<ArchiveDoor>()
        val looks = CoroutineScope(Dispatchers.Default)
        try {
            val repair = breakDatabaseWorkers()
            try {
                assertEquals(DeleteResult.UNFINISHED, archive.deleteSoon(offer))
                looks.launch { archive.door.collect { doors += it } }
                // The page looks every second.
                soon { delay(1_500) }
            } finally {
                repair()
            }
            archive.tryAgain()
            archive.open()
            assertEquals(1, soon { archive.import(boards().take(1)) }.added.size)
            soon { delay(1_500) }
        } finally {
            looks.cancel()
        }
        assertEquals(emptyList(), doors.filter { it.isOffer })
        archive.assertHoldsTheNewArchive()
    }

    /** The question was opened, and the files changed before the yes. The list of the page may not show that yet. */
    @Test
    fun aQuestionDoesNotDeleteWhatThisTabAddedAfterIt() = runTest(timeout = 120.seconds) {
        fresh()
        val archive = page()
        archive.open()
        soon { archive.import(boards().take(1)) }
        val question = archive.all()
        assertEquals(1, soon { archive.import(boards().take(2)) }.added.size)
        assertEquals(DeleteResult.CHANGED, archive.deleteSoon(question))
        assertEquals(2, soon { archive.index.here().first() }.recordings)
        assertEquals(DeleteResult.DONE, archive.deleteSoon(archive.all()))
    }

    @Test
    fun aQuestionDoesNotDeleteWhatAnotherTabAddedAfterIt() = runTest(timeout = 120.seconds) {
        fresh()
        val first = page()
        first.open()
        soon { first.import(boards().take(1)) }
        val question = first.all()
        sleep()
        val second = page()
        second.open()
        assertEquals(2, soon { second.import(boards()) }.added.size)
        closePage(second)
        wake()
        assertEquals(DeleteResult.CHANGED, first.deleteSoon(question))
        first.open()
        assertEquals(3, soon { first.index.here().first() }.recordings)
    }

    @Test
    fun aQuestionAboutFilesThatWentAwayDeletesNothing() = runTest(timeout = 120.seconds) {
        fresh()
        val first = page()
        first.open()
        val gone = soon { first.import(boards()) }.added.first().thing
        val questions = listOf(first.sensor(gone), first.all())
        sleep()
        val second = page()
        second.open()
        assertEquals(DeleteResult.DONE, second.deleteSoon(second.sensor(gone)))
        closePage(second)
        wake()
        assertEquals(listOf(DeleteResult.CHANGED, DeleteResult.CHANGED), questions.map { first.deleteSoon(it) }, "one sensor, all")
        first.open()
        assertEquals(2, soon { first.index.here().first() }.recordings)
    }

    /** Nobody touched the damaged archive while the page slept. The first tap only makes it look again, and says no more than that. */
    @Test
    fun aDamagedDatabaseIsLookedAtAgainAfterASleep() = runTest(timeout = 120.seconds) {
        damagedArchive()
        val archive = page()
        val offer = archive.offer()
        sleep()
        wake()
        assertEquals(DeleteResult.FAILED, archive.deleteSoon(offer))
        assertEquals(null, archive.left.value)
        // The offer counts again once the damage was found again.
        soon { while (archive.delete(archive.offer()) != DeleteResult.DONE) delay(200) }
        archive.open()
        assertEquals(0, soon { archive.index.here().first() }.recordings)
    }

    /**
     * Another page holds the files of the database for a while after the wake, so nothing is known about the new archive. A person
     * taps what the page offers, and an old "damaged" offered for the new files would delete them.
     */
    @Test
    fun aBusyDatabaseAfterASleepIsNoProofOfDamage() = runTest(timeout = 120.seconds) {
        val (first, offer) = oldOfferOfADamagedDatabase()
        val release = soon { holdDatabase().await<JsAny>() }
        val doors = ArrayList<ArchiveDoor>()
        try {
            wake()
            // The old door may stand until the first look.
            soon { delay(2_000) }
            soon { withTimeoutOrNull(10_000) { first.door.collect { doors += it } } }
        } finally {
            soon { let(release).await<JsAny?>() }
        }
        (first.door.value as? ArchiveDoor.Failed)?.damaged?.let { assertEquals(DeleteResult.FAILED, first.deleteSoon(ToDelete.Damaged(it)), "a tap on the offer") }
        assertEquals(emptyList(), doors.filter { it is ArchiveDoor.Failed })
        first.assertHoldsTheNewArchive()
    }

    /** The offer is about the files from before the sleep, so it goes before they are read again, and comes back with the damage. */
    @Test
    fun anOfferGoesWhileTheFilesAreReadAgainAfterASleep() = runTest(timeout = 120.seconds) {
        damagedArchive()
        val archive = page()
        archive.offer()
        sleep()
        wake()
        soon { archive.door.first { it == ArchiveDoor.Opening } }
        assertEquals(DeleteResult.DONE, archive.deleteSoon(archive.offer()))
    }

    /** The door of a page that slept is still open, and another tab was closed in the middle of a deletion meanwhile. */
    @Test
    fun aDeletionAnotherTabBeganWhileThisOneSleptIsFinished() = runTest(timeout = 120.seconds) {
        fresh()
        val archive = page()
        archive.open()
        val thing = soon { archive.import(boards()) }.added.first().thing
        soon { archive.left.first { it == null } }
        sleep()
        note(thing)
        wake()
        assertEquals(2, soon { archive.index.here().first { it.recordings == 2 } }.sensors.size)
        soon { archive.left.first { it == null } }
    }

    @Test
    fun theEndOfAnotherSensorDoesNotHideAnUnfinishedDeletion() = runTest(timeout = 120.seconds) {
        fresh()
        val archive = page(halfDeletingWorker())
        archive.open()
        val (first, second, third) = soon { archive.import(boards()) }.added.map { it.thing }
        assertEquals(DeleteResult.UNFINISHED, archive.deleteSoon(archive.sensor(first)))
        assertEquals(DeleteResult.UNFINISHED, archive.left.value)
        val end = makeRoom()
        try {
            assertEquals(DeleteResult.DONE, archive.deleteSoon(archive.sensor(second)))
            // Nothing says "finished" while the first one is still there.
            assertEquals(listOf(third), soon { archive.index.here().first() }.sensors.map { it.thing })
            soon { archive.left.first { it == null } }
        } finally {
            end()
        }
    }

    @Test
    fun onlyProvenDamageOffersToDeleteEverything() {
        for (problem in DatabaseProblem.entries) {
            val files = DatabaseEra(opened = 1, made = 0)
            assertEquals(null, failedDoor(problem, damaged = null).damaged, "$problem")
            assertEquals(files.takeIf { problem == DatabaseProblem.OTHER }, failedDoor(problem, files).damaged, "$problem")
        }
    }

    @Test
    fun anImportThatFindsTheFilesInAnotherTabDidNotStart() = runTest(timeout = 90.seconds) {
        fresh()
        val first = page()
        first.open()
        val second = page()
        soon { second.door.first { it == ArchiveDoor.InUse } }
        assertFailsWith<ImportNotStarted> { soon { second.import(boards().take(1)) } }
        assertEquals(DeleteResult.IN_USE, soon { second.delete(ToDelete.All(emptyMap())) })
    }

    @Test
    fun aSecondTabWaitsAndGoesOnWithoutAReload() = runTest(timeout = 90.seconds) {
        fresh()
        val first = page()
        first.open()
        val second = page()
        soon { second.door.first { it == ArchiveDoor.InUse } }
        // Longer than one caller of the database waits, which is 8 s.
        soon { delay(10_000) }
        assertEquals(ArchiveDoor.InUse, second.door.value)
        closePage(first)
        second.open()
        assertEquals(1, soon { second.import(boards().take(1)) }.added.size)
    }

    @Test
    fun aFileTheBrowserCannotReadIsAnExceptionOfKotlin() = runTest {
        assertFailsWith<IllegalStateException> { BrowserFile(brokenFile()).read(0, 4) }
        Unit
    }
}

/** Every page here goes to sleep, as one that the browser freezes or keeps for the Back button. A later one is awake. */
private fun sleep(): Unit = js("{ window.dispatchEvent(new Event('pagehide')); }")

private fun wake(): Unit = js("{ window.dispatchEvent(new Event('pageshow')); }")

private fun clear(folder: String): Promise<JsAny?> =
    js("navigator.storage.getDirectory().then((root) => root.removeEntry(folder, { recursive: true })).then(() => null, () => null)")

private const val WORKER = "/fixtures/opfs-worker.js"

/** The file worker, in which only the first removal of a whole folder works, until [makeRoom]. */
private fun halfDeletingWorker(): String = js(
    """URL.createObjectURL(new Blob([
        "const real = FileSystemDirectoryHandle.prototype.removeEntry; let folders = 0;" +
        "FileSystemDirectoryHandle.prototype.removeEntry = function (name, options) {" +
        "  if (!options || !options.recursive || folders++ === 0) return real.call(this, name, options);" +
        "  return navigator.locks.query().then(({ held }) => {" +
        "    if (held.some((it) => it.name === 'room')) return real.call(this, name, options);" +
        "    throw new DOMException('no', 'UnknownError'); }); };" +
        "importScripts('" + location.origin + "/fixtures/opfs-worker.js');"], { type: "text/javascript" }))""",
)

/** The file worker, in which the first removal of a whole folder fails. */
private fun failingOnceWorker(): String = js(
    """URL.createObjectURL(new Blob([
        "const real = FileSystemDirectoryHandle.prototype.removeEntry; let folders = 0;" +
        "FileSystemDirectoryHandle.prototype.removeEntry = function (name, options) {" +
        "  if (options && options.recursive && folders++ === 0) return Promise.reject(new DOMException('no', 'UnknownError'));" +
        "  return real.call(this, name, options); };" +
        "importScripts('" + location.origin + "/fixtures/opfs-worker.js');"], { type: "text/javascript" }))""",
)

/** Every worker of the database that starts now says nothing, until the answer is called. The one of the files works. */
private fun silenceDatabaseWorkers(): () -> Unit = js(
    """(() => {
        const Real = window.Worker;
        window.Worker = function (url, options) {
            return String(url).includes("opfs-worker") ? new Real(url, options) : new Real(URL.createObjectURL(new Blob([""], { type: "text/javascript" })));
        };
        return () => { window.Worker = Real; };
    })()""",
)

/** From now on every worker of [halfDeletingWorker] can remove, a later one too, until the answer is called. */
private fun makeRoom(): () -> Unit = js("(() => { let end; navigator.locks.request('room', () => new Promise((resolve) => { end = resolve; })); return () => end?.(); })()")

/** Writes over the first page of the database, behind the header its pool keeps and the name of the format. False while a file is held or none was found. */
private fun damageDatabase(): Promise<JsBoolean> = js(
    """(async () => {
        const root = await navigator.storage.getDirectory();
        const folder = await (await root.getDirectoryHandle("opensensor-db")).getDirectoryHandle(".opaque");
        let found = 0;
        for await (const file of folder.values()) {
            if ((await file.getFile()).size <= 4096) continue;
            try {
                const writer = await file.createWritable({ keepExistingData: true });
                await writer.write({ type: "write", position: 4112, data: new Uint8Array(4000).fill(238) });
                await writer.close();
                found++;
            } catch (e) { return false; }
        }
        return found > 0;
    })()""",
)

/** Another writer holds every file of the database until [let] gets the answer. Waits for a worker that just ended. */
private fun holdDatabase(): Promise<JsAny> = js(
    """(async () => {
        const root = await navigator.storage.getDirectory();
        const folder = await (await root.getDirectoryHandle("opensensor-db")).getDirectoryHandle(".opaque");
        const held = [];
        for await (const file of folder.values()) {
            for (;;) {
                try { held.push(await file.createWritable({ keepExistingData: true })); break; } catch (e) { await new Promise((next) => setTimeout(next, 50)); }
            }
        }
        return held;
    })()""",
)

private fun let(held: JsAny): Promise<JsAny?> = js("Promise.all(held.map((writer) => writer.abort())).then(() => null)")

private fun fileOf(address: String, name: String): Promise<JsAny> =
    js("fetch(address).then((answer) => { if (!answer.ok) throw new Error('no fixture ' + address); return answer.blob(); }).then((blob) => new File([blob], name))")

/** The file at [address] with the footer version of before in place of its own, which has the same length. */
private fun oldVersionOf(address: String, name: String): Promise<JsAny> = js(
    """fetch(address).then((answer) => answer.arrayBuffer()).then((bytes) => {
        const text = new TextDecoder("latin1").decode(bytes);
        const current = '"version":"0.2.1"';
        const at = text.indexOf(current);
        if (at < 0 || text.indexOf(current, at + 1) >= 0) throw new Error("not one footer version in " + address);
        new Uint8Array(bytes).set(new TextEncoder().encode('"version":"0.1.0"'), at);
        return new File([bytes], name);
    })""",
)

private fun brokenFile(): JsAny = js("({ name: 'x', size: 4, slice: () => ({ arrayBuffer: () => Promise.reject(new DOMException('gone', 'NotReadableError')) }) })")

/** Every worker of the database that starts now ends with an error at once, until the answer is called. The one of the files works. */
private fun breakDatabaseWorkers(): () -> Unit = js(
    """(() => {
        const Real = window.Worker;
        window.Worker = function (url, options) {
            return String(url).includes("opfs-worker") ? new Real(url, options) : new Real(URL.createObjectURL(new Blob(["throw new Error('broken')"], { type: "text/javascript" })));
        };
        return () => { window.Worker = Real; };
    })()""",
)
