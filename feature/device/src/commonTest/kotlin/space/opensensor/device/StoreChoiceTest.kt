package space.opensensor.device

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.testTimeSource
import space.opensensor.data.ble.ConnectionState
import space.opensensor.data.history.Metrics
import space.opensensor.data.protocol.ConfigFields
import space.opensensor.data.protocol.ThingMobility
import space.opensensor.data.protocol.UploadField
import space.opensensor.data.protocol.UploadState
import space.opensensor.data.protocol.UploadStatus
import space.opensensor.data.protocol.UploadTarget
import space.opensensor.data.protocol.UploadTest
import space.opensensor.data.protocol.UploadTestResult
import space.opensensor.data.protocol.UploadTestState
import space.opensensor.settings.DetailLevel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val THING = "3f2b9c1e-6a7d-4e58-9b1c-2d4f6a8e0c13"
private const val OTHER = "3f2b9c1e-6a7d-4e58-9b1c-2d4f6a8e0c14"
private const val NOW_S = 1_900_000_000L
private val PUBLIC = HostedPlace.PRODUCTION
private val TESTS = HostedPlace.DEVELOPMENT

/** The choice between the two stores for a typed key, and that a sensor ID is never in both. */
@OptIn(ExperimentalCoroutinesApi::class)
class StoreChoiceTest {
    init {
        Metrics.install(emptyList())
    }

    private val vault = MemoryVault()
    private val secret = UploadSecrets(secret = "example-secret-placeholder")
    private var scope: CoroutineScope? = null

    private fun source() = UploadSource().apply {
        snapshot.value = snapshot.value.copy(info = snapshot.value.info?.copy(thing = THING))
        target = UploadTarget(on = false, complete = false, gen = 0, publicEndpoint = "")
        mobility = ThingMobility.FIXED
        cell = "883f5a98b7fffff"
    }

    /** A fresh start of the app over the same [vault]. */
    private fun TestScope.app(source: UploadSource, vault: PlaceVault = this@StoreChoiceTest.vault, level: MutableStateFlow<DetailLevel> = MutableStateFlow(DetailLevel.DEVELOPER)): DeviceConfigController {
        scope?.cancel()
        val scope = CoroutineScope(backgroundScope.coroutineContext + Job(backgroundScope.coroutineContext[Job]) + UnconfinedTestDispatcher(testScheduler))
        this@StoreChoiceTest.scope = scope
        return DeviceConfigController(
            scope,
            source,
            level,
            templates = MutableStateFlow(emptyList()),
            nowEpochS = { NOW_S },
            time = testTimeSource,
            receipts = PlaceReceipts(vault) { ByteArray(32) },
        )
    }

    private fun DeviceConfigController.hostedForm(): UploadForm {
        openUploadForm()
        chooseUploadPreset(UploadPreset.HOSTED)
        return checkNotNull(state.value.upload.form)
    }

    /** The stand in leaves `public_endpoint` out after it, which a board does not. */
    private fun TestScope.forget(c: DeviceConfigController, source: UploadSource) {
        c.requestForgetUpload()
        c.confirm()
        advanceTimeBy(1_000)
        source.target = source.target?.copy(publicEndpoint = "")
        c.retryUploadRead()
        advanceTimeBy(1_000)
    }

    private val DeviceConfigController.drafted get() = state.value.upload.form?.draft?.let(HostedPlace::of)

    /** The board sent a file, and the card reads page 11 again. */
    private fun TestScope.fileGoesUp(c: DeviceConfigController, source: UploadSource, at: Long = NOW_S) {
        source.status = source.status.copy(lastOk = at)
        c.retryUploadRead()
        advanceTimeBy(1_000)
    }

    @Test
    fun thePublicNetworkIsPreselectedAndEverythingFollowsTheChoice() = runTest {
        val source = source()
        val c = app(source)
        assertEquals(PUBLIC.draft(THING), c.hostedForm().draft)
        c.chooseStore(TESTS)
        assertEquals(TESTS.draft(THING), c.state.value.upload.form?.draft)
        c.chooseStore(PUBLIC)
        assertEquals(PUBLIC.draft(THING), c.state.value.upload.form?.draft)
        assertTrue(source.sent.isEmpty(), "a choice sends nothing")
        c.chooseStore(TESTS)
        assertTrue(c.saveUpload(secret))
        advanceTimeBy(1_000)
        assertEquals(DeviceUploadResult.SAVED, c.state.value.upload.result)
        assertTrue(checkNotNull(source.target).holds(TESTS.draft(THING)))
        assertEquals(UploadPreset.HOSTED, UploadPreset.of(source.target, THING), "the card knows it again")
    }

    @Test
    fun theChoiceStaysOverALostLinkAndNotForAnotherSensor() = runTest {
        val source = source()
        val ready = source.snapshot.value
        val c = app(source)
        c.hostedForm()
        c.chooseStore(TESTS)
        source.snapshot.value = ready.copy(connection = ConnectionState.Disconnected, info = null)
        assertEquals(TESTS, c.state.value.store)
        source.snapshot.value = ready
        advanceTimeBy(1_000)
        assertEquals(TESTS, c.drafted, "the form opens again as it was")
        source.snapshot.value = ready.copy(info = ready.info?.copy(thing = OTHER))
        advanceTimeBy(1_000)
        assertEquals(PUBLIC, c.state.value.store)
    }

    /** On purpose, and the card says it before the save. */
    @Test
    fun beforeItsFirstFileASensorCanStillChange() = runTest {
        for ((here, there) in listOf(PUBLIC to TESTS, TESTS to PUBLIC)) {
            val source = source()
            val c = app(source)
            c.chooseStore(here)
            c.hostedForm()
            c.saveUpload(secret)
            advanceTimeBy(1_000)
            val again = app(source)
            assertEquals(here, again.state.value.store, "what the board holds")
            again.openUploadForm()
            assertEquals(here, again.drafted)
            assertNull(again.state.value.leavesStore)
            val sent = source.sent.size
            again.chooseStore(there)
            assertEquals(there, again.drafted)
            assertEquals(here, again.state.value.leavesStore)
            assertEquals(sent, source.sent.size, "nothing switches before the save")
            assertFalse(again.saveUpload(UploadSecrets.NONE), "each store has keys of its own")
            assertTrue(again.saveUpload(secret))
            advanceTimeBy(1_000)
            assertEquals(there, HostedPlace.of(source.target))
        }
    }

    /** The first file goes up between the last read of the card and the save. */
    @Test
    fun aFileThatWentUpSinceTheLastReadStopsTheSave() = runTest {
        val source = source()
        val c = app(source)
        c.hostedForm()
        c.saveUpload(secret)
        advanceTimeBy(1_000)
        c.openUploadForm()
        c.chooseStore(TESTS)
        val stored = source.target
        val sent = source.sent.size
        source.status = source.status.copy(lastOk = NOW_S)
        c.saveUpload(secret)
        advanceTimeBy(1_000)
        assertEquals(PUBLIC, c.state.value.stores.used)
        assertEquals(stored, source.target)
        assertEquals(sent, source.sent.size)
        assertFalse(c.state.value.upload.working)
    }

    @Test
    fun theListOpensOnlyOnceTheBoardWasRead() = runTest {
        val source = source().apply { statusFails = true }
        val c = app(source)
        assertFalse(c.state.value.canChooseStore)
        c.chooseStore(TESTS)
        assertEquals(PUBLIC, c.state.value.store)
        source.statusFails = false
        c.retryUploadRead()
        advanceTimeBy(1_000)
        assertTrue(c.state.value.canChooseStore)
    }

    /** The values of [place] by hand. */
    private fun typeOther(c: DeviceConfigController, place: HostedPlace) {
        val draft = place.draft(THING)
        c.chooseUploadPreset(UploadPreset.CUSTOM)
        c.editUpload(UploadField.ENDPOINT, draft.endpoint)
        c.editUpload(UploadField.PUBLIC_ENDPOINT, draft.publicEndpoint)
        c.editUpload(UploadField.BUCKET, draft.bucket)
        c.editUpload(UploadField.REGION, draft.region)
        c.editUpload(UploadField.PREFIX, draft.prefix)
    }

    @Test
    fun aStoreThatTookAFileKeepsTheSensorForGood() = runTest {
        for (place in HostedPlace.entries) {
            val other = HostedPlace.entries.single { it != place }
            vault.texts.clear()
            val source = source()
            val c = app(source)
            c.chooseStore(place)
            c.hostedForm()
            c.saveUpload(secret)
            advanceTimeBy(1_000)
            fileGoesUp(c, source)
            assertEquals(place, c.state.value.stores.used)
            forget(c, source)
            source.status = source.status.copy(lastOk = null)
            val again = app(source)
            advanceTimeBy(1_000)
            assertEquals(false, again.state.value.upload.stored?.hasTarget)
            assertEquals(place, again.state.value.stores.used, "also after the target is forgotten and the app was closed")
            assertEquals(place.draft(THING), again.hostedForm().draft)
            again.chooseStore(other)
            assertEquals(place, again.drafted)
            typeOther(again, other)
            assertTrue(again.state.value.formAtOtherStore)
            val sent = source.sent.size
            assertFalse(again.saveUpload(UploadSecrets("id-placeholder", "example-secret-placeholder")))
            assertEquals(sent, source.sent.size)
            // A factory reset gives a new ID, and that one is free.
            source.snapshot.value = source.snapshot.value.let { it.copy(info = it.info?.copy(thing = OTHER)) }
            advanceTimeBy(1_000)
            assertNull(again.state.value.stores.used)
        }
    }

    /** Page 11 counts since the start of the board, so what went to the store before says nothing. */
    @Test
    fun aFileFromBeforeTheTargetDoesNotCount() = runTest {
        val source = source().apply {
            commitFromAnotherLink("mine")
            target = target?.copy(publicEndpoint = "")
            status = status.copy(lastOk = NOW_S - 10, test = UploadTest(UploadTestState.DONE, UploadTestResult.OK, at = NOW_S - 20))
        }
        val c = app(source)
        c.chooseStore(TESTS)
        c.hostedForm()
        c.saveUpload(secret)
        advanceTimeBy(1_000)
        c.retryUploadRead()
        advanceTimeBy(1_000)
        assertNull(c.state.value.stores.used)
        fileGoesUp(c, source, NOW_S + 1)
        assertEquals(TESTS, c.state.value.stores.used)
    }

    /** A board that uploads to a store of its owner, with files waiting. */
    private fun uploadsElsewhere() = source().apply {
        commitFromAnotherLink("mine")
        target = target?.copy(on = true, publicEndpoint = "")
        status = status.copy(state = UploadState.UPLOADING, lastOk = NOW_S - 10, test = UploadTest(UploadTestState.DONE, UploadTestResult.OK, at = NOW_S - 20))
    }

    /** Page 11 says [change] from now on, and the card reads it. */
    private fun TestScope.page11(c: DeviceConfigController, source: UploadSource, change: UploadStatus.() -> UploadStatus) {
        source.status = source.status.change()
        c.retryUploadRead()
        advanceTimeBy(1_000)
    }

    /** The store said no for today, so it has nothing of this sensor yet and the other one can still be chosen. */
    @Test
    fun filesThatWaitForATimeTieTheSensorToNoStore() = runTest {
        for (before in listOf("nothing", "files to a store of the owner")) {
            vault.texts.clear()
            val source = if (before == "nothing") source() else uploadsElsewhere()
            val c = app(source)
            c.chooseStore(TESTS)
            c.hostedForm()
            source.afterWrite = { lines -> if (ConfigFields.UP_COMMIT in lines) source.status = source.status.copy(state = UploadState.OFF) }
            c.saveUpload(secret)
            advanceTimeBy(60_000)
            source.afterWrite = null
            source.target = source.target?.copy(on = true)
            for (state in listOf(UploadState.UPLOADING, UploadState.IDLE)) {
                page11(c, source) { copy(state = state, queued = 4, taken = 0, http = 429, waitUntil = NOW_S + 18_000) }
                assertNull(c.state.value.stores.used, "$before $state")
            }
            val again = app(source)
            advanceTimeBy(1_000)
            assertNull(again.state.value.stores.used, "$before, a new start of the app")
            page11(again, source) { copy(state = UploadState.UPLOADING, queued = 3, lastOk = NOW_S + 18_100, waitUntil = null) }
            assertEquals(TESTS, again.state.value.stores.used, "$before, the first file after the time")
        }
    }

    /** Nothing was sent to the store for tests, so the phone must not say so, as its words lead to a factory reset. */
    @Test
    fun aFileFromBeforeTheTargetDoesNotCountOnANewScreenEither() = runTest {
        for (how in listOf("read back", "closed before the read back", "a file while the save ran", "a file still on its way", "closed while a file is on its way")) {
            val late = "on its way" in how
            vault.texts.clear()
            val source = uploadsElsewhere()
            val c = app(source)
            c.chooseStore(TESTS)
            c.hostedForm()
            source.afterWrite = { lines ->
                if (ConfigFields.UP_COMMIT in lines) {
                    if (how == "closed before the read back") source.readsBeforeFailure = 0
                    if (how == "a file while the save ran") source.status = source.status.copy(lastOk = NOW_S - 5)
                    // The board ends the file that it sends, and says so only then.
                    if (!late) source.status = source.status.copy(state = UploadState.OFF)
                }
            }
            c.saveUpload(secret)
            advanceTimeBy(60_000)
            source.afterWrite = null
            source.readsBeforeFailure = null
            assertEquals(TESTS, HostedPlace.of(source.target), how)
            assertNull(c.state.value.stores.used, how)
            if (how == "a file still on its way") {
                page11(c, source) { copy(lastOk = NOW_S - 5) }
                assertNull(c.state.value.stores.used, how)
                page11(c, source) { copy(state = UploadState.OFF) }
                assertNull(c.state.value.stores.used, how)
            }
            if (late) source.status = source.status.copy(state = UploadState.OFF, lastOk = NOW_S - 5)
            val again = app(source)
            advanceTimeBy(1_000)
            assertNull(again.state.value.stores.used, how)
            assertTrue(again.state.value.canChooseStore, how)
            source.target = source.target?.copy(on = true)
            page11(again, source) { copy(state = UploadState.UPLOADING) }
            assertNull(again.state.value.stores.used, how)
            page11(again, source) { copy(lastOk = NOW_S + 1) }
            assertEquals(TESTS, again.state.value.stores.used, how)
        }
    }

    /** Upload was turned on right before the save, so `off` on page 11 is the old answer and a first file can be on its way. */
    @Test
    fun offRightAfterATurnOnProvesNothing() = runTest {
        val source = uploadsElsewhere().apply { status = status.copy(state = UploadState.OFF) }
        val c = app(source)
        c.chooseStore(TESTS)
        c.hostedForm()
        c.saveUpload(secret)
        advanceTimeBy(1_000)
        assertEquals(TESTS, HostedPlace.of(source.target))
        page11(c, source) { copy(state = UploadState.OFF, lastOk = NOW_S - 5) }
        assertNull(c.state.value.stores.used)
        assertNull(app(source).state.value.stores.used)
    }

    /** It went to the public network, and the sensor was moved meanwhile. It counts for neither of the two. */
    @Test
    fun aFirstFileOnItsWayToOneStoreDoesNotCountForTheOther() = runTest {
        val source = source()
        val c = app(source)
        c.hostedForm()
        c.saveUpload(secret)
        advanceTimeBy(1_000)
        source.target = source.target?.copy(on = true)
        page11(c, source) { copy(state = UploadState.UPLOADING) }
        c.openUploadForm()
        c.chooseStore(TESTS)
        c.saveUpload(secret)
        advanceTimeBy(1_000)
        page11(c, source) { copy(state = UploadState.OFF, lastOk = NOW_S) }
        assertEquals(TESTS, HostedPlace.of(source.target))
        assertNull(c.state.value.stores.used)
        assertNull(app(source).state.value.stores.used)
    }

    /** Another phone set it up, so nobody knows where the older files went, and one can still be on its way. */
    @Test
    fun whatWasThereAtTheFirstLookDoesNotCount() = runTest {
        val source = source()
        app(source, MemoryVault()).run {
            chooseStore(TESTS)
            hostedForm()
            saveUpload(secret)
        }
        advanceTimeBy(1_000)
        source.target = source.target?.copy(on = true)
        source.status = source.status.copy(state = UploadState.UPLOADING, lastOk = NOW_S, taken = 2)
        val c = app(source)
        advanceTimeBy(1_000)
        assertNull(c.state.value.stores.used)
        page11(c, source) { copy(lastOk = NOW_S + 1) }
        assertNull(c.state.value.stores.used)
        page11(c, source) { copy(lastOk = NOW_S + 2) }
        assertEquals(TESTS, c.state.value.stores.used)
    }

    /** Another phone sent a file to the other store meanwhile and came back to this one, and `last_ok` does not say where it went. */
    @Test
    fun whatThePhoneKeptEndsWithACommitOfAnotherPhone() = runTest {
        for (commits in listOf(0, 2)) {
            vault.texts.clear()
            val source = source()
            val c = app(source)
            c.chooseStore(TESTS)
            c.hostedForm()
            c.saveUpload(secret)
            advanceTimeBy(1_000)
            page11(c, source) { copy(state = UploadState.OFF) }
            source.target = source.target?.let { it.copy(on = true, gen = checkNotNull(it.gen) + commits) }
            source.status = source.status.copy(state = UploadState.IDLE, lastOk = NOW_S)
            val again = app(source)
            advanceTimeBy(1_000)
            assertEquals(TESTS.takeIf { commits == 0 }, again.state.value.stores.used, "$commits commits")
        }
    }

    /** Page 11 does not say which target it is about, so an open card with the target of before must not tie the sensor to that one. */
    @Test
    fun anotherPhoneThatSetsUpTheOtherStoreWhileTheCardIsOpenTiesNothing() = runTest {
        val went = mapOf<String, UploadStatus.() -> UploadStatus>(
            "a file" to { copy(state = UploadState.UPLOADING, lastOk = NOW_S) },
            "a test" to { copy(test = UploadTest(UploadTestState.DONE, UploadTestResult.OK, at = NOW_S)) },
            "files there" to { copy(state = UploadState.UPLOADING, taken = 2) },
        )
        for (way in listOf("the card follows", "a save")) {
            for ((what, change) in went) {
                vault.texts.clear()
                val source = source()
                val c = app(source)
                c.chooseStore(TESTS)
                c.hostedForm()
                c.saveUpload(secret)
                advanceTimeBy(1_000)
                page11(c, source) { copy(state = UploadState.OFF) }
                source.target = source.target?.copy(on = true)
                page11(c, source) { copy(state = UploadState.UPLOADING) }
                val ours = checkNotNull(source.target)
                source.target = PUBLIC.draft(THING).let { ours.copy(gen = checkNotNull(ours.gen) + 1, endpoint = it.endpoint, publicEndpoint = it.publicEndpoint, s3 = ours.s3?.copy(bucket = it.bucket)) }
                assertEquals(PUBLIC, HostedPlace.of(source.target))
                source.status = source.status.change()
                if (way == "a save") {
                    c.openUploadForm()
                    c.saveUpload(secret)
                    advanceTimeBy(1_000)
                } else {
                    c.showUpload(true)
                    advanceTimeBy(60_000)
                    assertEquals(1, source.genPeeks, "$what, one read says it all")
                    c.showUpload(false)
                }
                assertNull(c.state.value.stores.used, "$way, $what")
                assertNull(app(source).state.value.stores.used, "$way, $what, on a new screen")
            }
        }
    }

    /** The save never reached the board, and the one commit that did was of the other phone. */
    @Test
    fun theCommitOfAnotherPhoneIsNotTakenForASaveWithNoAnswer() = runTest {
        val source = source()
        val c = app(source)
        c.chooseStore(TESTS)
        c.hostedForm()
        c.saveUpload(secret)
        advanceTimeBy(1_000)
        page11(c, source) { copy(state = UploadState.OFF) }
        val ours = checkNotNull(source.target)
        source.droppedOn = ConfigFields.UP_COMMIT
        source.onDrop = {
            source.target = PUBLIC.draft(THING).let { ours.copy(gen = checkNotNull(ours.gen) + 1, endpoint = it.endpoint, publicEndpoint = it.publicEndpoint, s3 = ours.s3?.copy(bucket = it.bucket)) }
            source.status = source.status.copy(test = UploadTest(UploadTestState.DONE, UploadTestResult.OK, at = NOW_S))
        }
        c.openUploadForm()
        c.saveUpload(secret)
        advanceTimeBy(60_000)
        assertEquals(PUBLIC, HostedPlace.of(source.target))
        assertEquals(DeviceUploadResult.NOT_CONFIRMED, c.state.value.upload.result)
        assertNull(c.state.value.stores.used)
        assertNull(app(source).state.value.stores.used, "on a new screen")
    }

    /** In doubt nothing counts, and the next file asks again. */
    @Test
    fun aFileCountsOnlyOncePage8WasReadAfterIt() = runTest {
        val source = source()
        val c = app(source)
        c.hostedForm()
        c.saveUpload(secret)
        advanceTimeBy(1_000)
        source.genPeeksRefused = true
        fileGoesUp(c, source)
        advanceTimeBy(60_000)
        assertNull(c.state.value.stores.used)
        source.genPeeksRefused = false
        fileGoesUp(c, source, NOW_S + 1)
        assertEquals(PUBLIC, c.state.value.stores.used)
    }

    /** Below Developer there is no list, so the way that the card names has to lead to the public network. */
    @Test
    fun forgettingTheStorageLeavesTheStoreForTestsBelowDeveloper() = runTest {
        for (way in listOf(DetailLevel.SIMPLE to PUBLIC, DetailLevel.DEVELOPER to TESTS)) {
            vault.texts.clear()
            val source = source()
            val level = MutableStateFlow(DetailLevel.DEVELOPER)
            val c = app(source, level = level)
            c.chooseStore(TESTS)
            c.hostedForm()
            c.saveUpload(secret)
            advanceTimeBy(1_000)
            level.value = way.first
            forget(c, source)
            assertEquals(way.second.draft(THING), c.hostedForm().draft, "${way.first}")
        }
    }

    /** A test writes files too, so it waits for the notes of the phone as a save does. */
    @Test
    fun nothingStartsAtAStoreBeforeThePhoneReadItsNotes() = runTest {
        val source = source()
        app(source, MemoryVault()).run {
            chooseStore(TESTS)
            hostedForm()
            saveUpload(secret)
        }
        advanceTimeBy(1_000)
        source.sent.clear()
        PlaceReceipts(vault) { ByteArray(32) }.use(THING, PUBLIC)
        val slow = CompletableDeferred<Unit>()
        val c = app(
            source,
            object : PlaceVault by vault {
                override suspend fun read(thing: String): String? = slow.await().let { vault.read(thing) }
            }
        )
        for (known in listOf(false, true)) {
            if (known) slow.complete(Unit)
            advanceTimeBy(1_000)
            assertEquals(known, c.state.value.stores.loaded)
            for (start in listOf({ c.setUploadOn(true) }, { c.testUpload() }, { c.retryUpload() })) {
                start()
                advanceTimeBy(1_000)
                assertNull(c.dialog.value)
                assertFalse(c.state.value.upload.working || c.state.value.upload.testing)
            }
        }
        assertEquals(emptyList(), source.sent)
        // Off needs no notes.
        source.target = source.target?.copy(on = true)
        app(
            source,
            object : PlaceVault by vault {
                override suspend fun read(thing: String): String? = kotlinx.coroutines.awaitCancellation()
            }
        ).setUploadOn(false)
        advanceTimeBy(1_000)
        assertEquals(false, source.target?.on)
    }

    /** A test has a time of its own, and the board starts none at another target. */
    @Test
    fun aGoodTestCountsAtOnceAndAFailedOneNever() = runTest {
        for ((result, used) in listOf(UploadTestResult.OK to TESTS, UploadTestResult.FAILED to null)) {
            vault.texts.clear()
            val source = uploadsElsewhere()
            val c = app(source)
            c.chooseStore(TESTS)
            c.hostedForm()
            c.saveUpload(secret)
            advanceTimeBy(1_000)
            assertNull(c.state.value.stores.used)
            page11(c, source) { copy(test = UploadTest(UploadTestState.DONE, result, at = NOW_S)) }
            assertEquals(used, c.state.value.stores.used)
        }
    }

    /** It went to the store before, so the sensor belongs there, and nothing starts at the new one. */
    @Test
    fun aFileThatGoesUpWhileTheSaveRunsBelongsToTheStoreBefore() = runTest {
        val source = source()
        val c = app(source)
        c.hostedForm()
        c.saveUpload(secret)
        advanceTimeBy(1_000)
        c.openUploadForm()
        c.chooseStore(TESTS)
        source.afterWrite = { if (ConfigFields.UP_COMMIT in it) source.status = source.status.copy(lastOk = NOW_S) }
        c.saveUpload(secret)
        advanceTimeBy(1_000)
        source.afterWrite = null
        assertEquals(PUBLIC, c.state.value.stores.used)
        assertEquals(TESTS, c.state.value.storedAtOtherStore)
    }

    /** Another phone, which does not know where this sensor belongs, set up the other store. */
    @Test
    fun nothingStartsAtTheStoreThatTheSensorDoesNotBelongTo() = runTest {
        for (place in HostedPlace.entries) {
            val other = HostedPlace.entries.single { it != place }
            vault.texts.clear()
            val source = source()
            val otherPhone = MemoryVault()
            app(source, otherPhone).run {
                chooseStore(other)
                hostedForm()
                saveUpload(secret)
            }
            advanceTimeBy(1_000)
            assertEquals(other, HostedPlace.of(source.target))
            PlaceReceipts(vault) { ByteArray(32) }.use(THING, place)
            val c = app(source)
            advanceTimeBy(1_000)
            assertEquals(other, c.state.value.storedAtOtherStore)
            source.sent.clear()
            for (start in listOf({ c.setUploadOn(true) }, { c.testUpload() }, { c.retryUpload() })) {
                start()
                advanceTimeBy(1_000)
                assertNull(c.dialog.value)
                assertFalse(c.state.value.upload.working || c.state.value.upload.testing)
            }
            assertEquals(emptyList(), source.sent)
            // Off always works, and the form leads back.
            source.target = source.target?.copy(on = true)
            c.setUploadOn(false)
            advanceTimeBy(1_000)
            assertEquals(false, source.target?.on)
            c.openUploadForm()
            assertEquals(place, c.drafted)
            assertTrue(c.saveUpload(secret))
            advanceTimeBy(1_000)
            assertEquals(place, HostedPlace.of(source.target))
            assertNull(c.state.value.storedAtOtherStore)
            c.setUploadOn(true)
            advanceTimeBy(1_000)
            assertTrue(c.dialog.value is DeviceConfigDialog.UploadConsent)
        }
    }

    /** `last_ok` is empty after a restart of the board, and `taken` is not. Until the first step of a new upload it is the number of the target before. */
    @Test
    fun filesThatTheStoreHasAlreadyCountOnceUploadRunsThere() = runTest {
        val source = uploadsElsewhere().apply { status = status.copy(taken = 529) }
        val c = app(source)
        c.chooseStore(TESTS)
        c.hostedForm()
        c.saveUpload(secret)
        advanceTimeBy(1_000)
        page11(c, source) { copy(state = UploadState.OFF) }
        assertNull(c.state.value.stores.used)
        source.target = source.target?.copy(on = true)
        page11(c, source) { copy(state = UploadState.OFF, taken = 529) }
        assertNull(c.state.value.stores.used, "right after the turn on")
        assertNull(app(source).state.value.stores.used, "also on a new screen")
        val again = app(source)
        page11(again, source) { copy(state = UploadState.UPLOADING, taken = null, lastOk = null) }
        assertNull(again.state.value.stores.used)
        page11(again, source) { copy(taken = 2) }
        assertEquals(TESTS, again.state.value.stores.used)
    }

    @Test
    fun aVaultThatFailsLocksNothingAndKeepsWhatTheScreenSaw() = runTest {
        vault.fails = true
        val source = source()
        val c = app(source)
        assertTrue(c.state.value.stores.loaded && c.state.value.canChooseStore)
        c.hostedForm()
        c.saveUpload(secret)
        advanceTimeBy(1_000)
        fileGoesUp(c, source)
        assertEquals(PUBLIC, c.state.value.stores.used)
        assertEquals(emptyMap(), vault.texts)
        // The next look writes it, also when the storage is forgotten by then.
        vault.fails = false
        forget(c, source)
        assertEquals(PUBLIC, app(source).state.value.stores.used)
    }

    /** A vault can need a moment, and until then nobody knows where the sensor belongs. */
    @Test
    fun noSaveAtAStoreBeforeThePhoneReadItsNotes() = runTest {
        val source = source()
        PlaceReceipts(vault) { ByteArray(32) }.use(THING, PUBLIC)
        val slow = CompletableDeferred<Unit>()
        val c = app(
            source,
            object : PlaceVault by vault {
                override suspend fun read(thing: String): String? = slow.await().let { vault.read(thing) }
            }
        )
        c.openUploadForm()
        typeOther(c, TESTS)
        val typed = UploadSecrets("id-placeholder", "example-secret-placeholder")
        assertFalse(c.saveUpload(typed))
        slow.complete(Unit)
        advanceTimeBy(1_000)
        assertTrue(c.state.value.formAtOtherStore)
        assertFalse(c.saveUpload(typed))
        assertEquals(emptyList(), source.sent)
    }

    @Test
    fun nothingChangesWhileASaveRuns() = runTest {
        val source = source()
        val c = app(source)
        c.hostedForm()
        source.gate = CompletableDeferred()
        c.saveUpload(secret)
        c.chooseStore(TESTS)
        source.gate?.complete(Unit)
        source.gate = null
        advanceTimeBy(1_000)
        assertEquals(PUBLIC, HostedPlace.of(source.target))
        assertTrue(source.sent.none { it[ConfigFields.UP_ENDPOINT] == "https://${TESTS.gateway}" })
    }
}
