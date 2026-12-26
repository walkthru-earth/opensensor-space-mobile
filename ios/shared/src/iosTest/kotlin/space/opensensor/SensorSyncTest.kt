@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package space.opensensor

import androidx.room3.useWriterConnection
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID
import space.opensensor.archive.ArchiveKey
import space.opensensor.archive.IosArchiveStore
import space.opensensor.archive.IosExportSpace
import space.opensensor.collection.LinkPreference
import space.opensensor.data.archive.IosArchiveDatabase
import space.opensensor.data.archive.RoomArchiveIndex
import space.opensensor.data.archive.RoomHistoryTiers
import space.opensensor.data.history.CellTrackReader
import space.opensensor.data.history.FileTemplates
import space.opensensor.data.history.HistorySeriesReader
import space.opensensor.data.history.MetricCatalog
import space.opensensor.data.local.database.GatedDaos
import space.opensensor.data.local.database.databaseGate
import space.opensensor.data.local.database.openAppDatabase
import space.opensensor.data.protocol.Frame
import space.opensensor.data.protocol.FrameCodec
import space.opensensor.data.protocol.ListCursor
import space.opensensor.data.protocol.Opcode
import space.opensensor.data.protocol.ParquetVerify
import space.opensensor.data.protocol.ProtocolError
import space.opensensor.data.sync.ThingSource
import space.opensensor.data.sync.ThingSources
import space.opensensor.files.FilesController
import space.opensensor.history.HistoryController
import space.opensensor.link.DisconnectCause
import space.opensensor.link.LinkClosedException
import space.opensensor.link.TimeoutPhase
import space.opensensor.storage.DatabaseState
import space.opensensor.storage.testkit.FakeStorageBudget
import kotlin.concurrent.AtomicInt
import kotlin.concurrent.AtomicLong
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** The Swift-facing runner and the [IosLink] leases over a scripted sensor, on the iOS archive. */
class SensorSyncTest {
    private val base = NSTemporaryDirectory().trimEnd('/') + "/sensor-sync-" + NSUUID().UUIDString()
    private val finals = "$base/SensorArchive"
    private val store = IosArchiveStore(finals, "$base/archive-partial", Dispatchers.Default)
    private val database = IosArchiveDatabase(store, "$base/database")
    private val sync = SensorSync(store, database.index, Dispatchers.Default, Dispatchers.Default, progressInterval = 0, budget = FakeStorageBudget(), sources = ThingSources.None)
    private val thing = "53315f5f-cb85-4d8d-b623-d56266084189"

    @AfterTest
    fun cleanUp() {
        database.close()
        NSFileManager.defaultManager.removeItemAtPath(base, null)
    }

    private fun parquet(seed: Int, size: Int): ByteArray = Random(seed).nextBytes(size).also {
        ParquetVerify.MAGIC.copyInto(it, 0)
        ParquetVerify.MAGIC.copyInto(it, size - ParquetVerify.MAGIC.size)
    }

    private val files = linkedMapOf(
        "thing=$thing/year=2026/month=09/day=15/data_1000.parquet" to parquet(1, 5_000),
        "thing=$thing/year=2026/month=09/day=15/data_1015.parquet" to parquet(2, 3_000),
    )

    /** Requests seen by the sensor, by opcode. */
    private val requests = ArrayList<Int>()

    /** The Swift side of the link, answering each request on one serial queue like the firmware. */
    private class FakePort(private val onRequest: (ByteArray) -> Unit) : IosLinkPort {
        private val serial = CoroutineScope(Dispatchers.Default.limitedParallelism(1))
        override val mtu = 517

        override fun send(frame: NSData, done: (Boolean) -> Unit) {
            val req = frame.toByteArray()
            serial.launch {
                done(true)
                onRequest(req)
            }
        }

        override fun setReadPaused(paused: Boolean) = Unit
    }

    /** A link whose sensor answers each request like the firmware, through [IosLink.offer]. */
    private fun sensor(inboxBudget: Long = 1L shl 20, answer: (IosLink, ByteArray) -> Boolean = { _, _ -> false }): IosLink {
        lateinit var link: IosLink
        val port = FakePort { req ->
            requests += req[0].toInt() and 0xFF
            if (!answer(link, req)) respond(link, req)
        }
        link = IosLink(port, overWifi = true, address = "a1b2c3d4e5f6", callbacks = Dispatchers.Default, context = Dispatchers.Default, inboxBudget = inboxBudget)
        return link
    }

    private fun IosLink.reply(frame: Frame) = offer(FrameCodec.encode(frame).toNSData())

    private fun u16(b: ByteArray, at: Int) = (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)
    private fun u32(b: ByteArray, at: Int) = u16(b, at).toLong() or (u16(b, at + 2).toLong() shl 16)
    private var open: String? = null

    /** The `epochNanos` of the last `TIME_SET` sent, which echoes its `SET_TIME` as the contract says. */
    private val acknowledged = AtomicLong(0)

    private fun timeSetFor(req: ByteArray) =
        Frame.TimeSet(u32(req, 1), 12_345_678L, if (req.size == 13) u32(req, 9).toInt() else null).also { acknowledged.value = it.epochNanos }

    private fun respond(link: IosLink, req: ByteArray) {
        when (val op = req[0].toInt() and 0xFF) {
            Opcode.STATUS -> link.offerStatus("{\"utc\":0,\"clk\":0}")
            Opcode.SET_TIME -> link.reply(timeSetFor(req))
            Opcode.LIST -> {
                files.forEach { (name, bytes) -> link.reply(Frame.File(bytes.size.toLong(), name)) }
                link.reply(Frame.ListEnd(files.size.toLong(), 0, 0, 0))
            }
            Opcode.OPEN -> {
                val name = req.copyOfRange(1, req.size).decodeToString()
                val bytes = files.getValue(name)
                open = name
                link.reply(Frame.Opened(1, bytes.size.toLong(), ParquetVerify.crc32(bytes), name))
            }
            Opcode.READ -> {
                val bytes = files.getValue(open!!)
                val offset = u32(req, 3)
                val end = minOf(bytes.size.toLong(), offset + u32(req, 7))
                var pos = offset
                while (pos < end) {
                    val n = minOf(400L, end - pos).toInt()
                    link.reply(Frame.Chunk(1, pos, bytes.copyOfRange(pos.toInt(), pos.toInt() + n)))
                    pos += n
                }
                link.reply(Frame.ReadEnd(1, pos, 0))
            }
            Opcode.CLOSE -> link.reply(Frame.Closed(1))
            Opcode.ABORT -> link.reply(Frame.Aborted(0))
            else -> link.reply(Frame.Error(op, ProtocolError.MALFORMED_REQUEST.code, ""))
        }
    }

    private fun run(link: IosLink, progress: MutableList<SyncProgress> = ArrayList()): SyncResult = runBlocking {
        val done = CompletableDeferred<SyncResult>()
        sync.start(link, thing, "a1b2c3d4e5f6", 4096, { progress += it }) { done.complete(it) }
        withTimeout(20_000) { done.await() }
    }

    @Test
    fun everyFileIsSavedThroughTheLink() {
        val progress = ArrayList<SyncProgress>()
        val result = run(sensor(), progress)

        assertEquals(SyncEnd.COMPLETE, result.end)
        assertEquals(listOf(Opcode.STATUS, Opcode.SET_TIME), requests.take(2))
        assertEquals(2, result.files)
        assertEquals(2, result.saved)
        assertTrue(result.keepsLink)
        assertEquals(2, progress.last().filesDone)
        files.forEach { (name, bytes) ->
            val saved = NSFileManager.defaultManager.contentsAtPath("$finals/$thing/$name")!!.toByteArray()
            assertContentEquals(bytes, saved)
        }
        assertFalse(Opcode.SET_CONFIG in requests || Opcode.REBOOT in requests)
    }

    @Test
    fun aSyncWithNoRoomSaysSoAndHistoryAndFilesStayUsable() = runBlocking {
        val path = "$base/room/opensensor.db"
        NSFileManager.defaultManager.createDirectoryAtPath("$base/room", true, null, null)
        val db = openAppDatabase(path)
        // The volume says full too, so only the kind of failure keeps the message away.
        val gate = databaseGate(db, path, { 0L }, {})
        val daos = GatedDaos(db, gate)
        val index = RoomArchiveIndex(daos.archivedFiles)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val recording = SensorSync(store, index, Dispatchers.Default, Dispatchers.Default, progressInterval = 0, budget = FakeStorageBudget(), sources = ThingSources.None)
        suspend fun syncOnce(device: String): SyncEnd {
            val done = CompletableDeferred<SyncResult>()
            recording.start(sensor(), thing, device, 4096, {}) { done.complete(it) }
            return withTimeout(20_000) { done.await() }.end
        }

        suspend fun limitPages(count: Long) = db.useWriterConnection { it.usePrepared("PRAGMA max_page_count = $count") { row -> row.step() } }
        fun filesScreen() = FilesController(scope, store, index, IosExportSpace.inTemporaryDirectory(), flowOf(thing))
        val (second, secondBytes) = files.entries.last().toPair()
        files.remove(second)
        val first = files.keys.single()
        // Stored with each row, and a long one needs new pages.
        val longDevice = "s".repeat(50_000)
        try {
            assertEquals(SyncEnd.COMPLETE, syncOnce("a1b2c3d4e5f6"))
            val screen = filesScreen()
            val tiers = RoomHistoryTiers(daos.metricBuckets)
            val history = HistoryController(
                scope, HistorySeriesReader(store, index, tiers, gate = gate), tiers, index, MetricCatalog.shared, FileTemplates.SERVED,
                currentThing = flowOf(thing), things = flowOf(listOf(thing)),
                trackWindow = CellTrackReader(store, index, Dispatchers.Default, gate)::observeWindow,
            )
            withTimeout(20_000) {
                screen.state.first { it.shown.size == 1 }
                history.state.first { !it.initializing && it.files.total == 1 }
            }

            files[second] = secondBytes
            limitPages(1)
            assertEquals(SyncEnd.STORAGE_FAILED, syncOnce(longDevice))
            assertEquals(DatabaseState.Open, gate.state.value)
            assertEquals(listOf(first), screen.state.value.shown.map { it.name })
            // A screen opened now reads as well, and a removal, which frees room, reaches the lists.
            withTimeout(20_000) {
                filesScreen().state.first { it.shown.size == 1 }
                index.remove(ArchiveKey(thing, first))
                screen.state.first { it.shown.isEmpty() }
                history.state.first { it.files.total == 0 }
            }

            limitPages(1L shl 30)
            assertEquals(SyncEnd.COMPLETE, syncOnce(longDevice))
            withTimeout(20_000) { screen.state.first { it.shown.size == 2 } }
            assertEquals(DatabaseState.Open, gate.state.value)
        } finally {
            // A reader still in SQLite when the database closes would crash the process.
            scope.coroutineContext.job.cancelAndJoin()
            db.close()
        }
    }

    @Test
    fun aSyncRecordsTheBoardAsTheSourceOfItsThing() {
        val recording = SensorSync(store, database.index, Dispatchers.Default, Dispatchers.Default, progressInterval = 0, budget = FakeStorageBudget(), sources = database.sources)
        val result = runBlocking {
            val done = CompletableDeferred<SyncResult>()
            recording.start(sensor(), thing, "a1b2c3d4e5f6", 4096, {}) { done.complete(it) }
            withTimeout(20_000) { done.await() }
        }

        assertEquals(SyncEnd.COMPLETE, result.end)
        val sources = runBlocking { database.sources.all() }
        assertEquals(listOf(ThingSource(thing, "opensensor-board", 1)), sources)
    }

    @Test
    fun aSecondSyncOnlyLists() {
        run(sensor())
        requests.clear()

        val result = run(sensor())

        assertEquals(SyncEnd.COMPLETE, result.end)
        assertEquals(0, result.saved)
        assertEquals(listOf(Opcode.STATUS, Opcode.SET_TIME, Opcode.LIST), requests)
    }

    @Test
    fun aBoardWithListSinceGetsTheSavedCursorOnTheNextSync() {
        val cursored = SensorSync(store, database.index, Dispatchers.Default, Dispatchers.Default, progressInterval = 0, budget = FakeStorageBudget(), cursors = database.cursors, sources = ThingSources.None)
        // Mount epoch 42 in the first 4 bytes, the rest opaque.
        val next = ListCursor(
            ByteArray(ListCursor.BYTES) { i ->
                if (i == 0) {
                    42.toByte()
                } else if (i < 4) {
                    0.toByte()
                } else {
                    i.toByte()
                }
            }
        )
        val sent = ArrayList<ListCursor>()
        fun board() = sensor { link, req ->
            when (req[0].toInt() and 0xFF) {
                Opcode.STATUS -> true.also { link.offerStatus("{\"utc\":1,\"clk\":3,\"clk_age_s\":60,\"ls\":42}") }
                Opcode.LIST_SINCE -> true.also {
                    val cursor = ListCursor(req.copyOfRange(1, req.size))
                    sent += cursor
                    val listed = if (cursor.isZero) files else emptyMap()
                    listed.forEach { (name, bytes) -> link.reply(Frame.File(bytes.size.toLong(), name)) }
                    link.reply(Frame.ListSinceEnd(listed.size.toLong(), 0, 0, 0, if (cursor.isZero) Frame.ListSinceEnd.FLAG_FULL else 0, next))
                }
                else -> false
            }
        }
        fun runOn(link: IosLink): SyncResult = runBlocking {
            val done = CompletableDeferred<SyncResult>()
            cursored.start(link, thing, "a1b2c3d4e5f6", 4096, {}) { done.complete(it) }
            withTimeout(20_000) { done.await() }
        }

        assertEquals(2, runOn(board()).saved)
        val second = runOn(board())

        assertEquals(SyncEnd.COMPLETE, second.end)
        assertEquals(2, second.files, "the two files already here still count")
        assertEquals(0, second.saved)
        assertEquals(listOf(ListCursor.ZERO, next), sent)
        assertFalse(Opcode.LIST in requests)
    }

    @Test
    fun aConnectionAlreadySynchronizedDoesNotSetTimeAgain() {
        val link = sensor { link, req ->
            (req[0].toInt() and 0xFF == Opcode.STATUS).also {
                if (it) link.offerStatus("{\"utc\":1,\"clk\":1,\"clk_age_s\":60}")
            }
        }
        assertEquals(SyncEnd.COMPLETE, run(link).end)
        assertEquals(listOf(Opcode.STATUS, Opcode.LIST), requests.take(2))
        assertFalse(Opcode.SET_TIME in requests)
    }

    @Test
    fun networkClockSurvivesANewNativeLinkAndRepeatedSync() {
        fun healthy() = sensor { link, req ->
            (req[0].toInt() and 0xFF == Opcode.STATUS).also {
                if (it) link.offerStatus("{\"utc\":1,\"clk\":3,\"clk_age_s\":60}")
            }
        }
        assertEquals(SyncEnd.COMPLETE, run(healthy()).end)
        requests.clear()
        assertEquals(SyncEnd.COMPLETE, run(healthy()).end)
        assertEquals(listOf(Opcode.STATUS, Opcode.LIST), requests)
    }

    @Test
    fun automaticClockCheckDoesNotCreateAnAcknowledgementReceiptForASkippedUpdate() = runBlocking {
        var anchorCount = 0
        val runner = SensorSync(
            store,
            database.index,
            Dispatchers.Default,
            Dispatchers.Default,
            recordClockAnchor = { _, _, _, _ -> anchorCount++ },
            budget = FakeStorageBudget(),
            sources = ThingSources.None,
        )
        val link = sensor { link, req ->
            (req[0].toInt() and 0xFF == Opcode.STATUS).also {
                if (it) link.offerStatus("{\"utc\":1,\"clk\":1,\"clk_age_s\":60}")
            }
        }.also { it.identify(thing, "same-boot", 1024) }
        val done = CompletableDeferred<SyncResult>()
        runner.start(link, thing, "a1b2c3d4e5f6", 4096, {}) { done.complete(it) }
        assertEquals(SyncEnd.COMPLETE, withTimeout(20_000) { done.await() }.end)
        assertEquals(0, anchorCount)
        assertFalse(Opcode.SET_TIME in requests)
    }

    @Test
    fun theAcknowledgedAnchorKeepsTheFullThingAndBootIdentity() = runBlocking {
        data class Anchor(val thing: String, val boot: String, val utc: Long, val mono: Long)
        val anchors = mutableListOf<Anchor>()
        val runner = SensorSync(
            store,
            database.index,
            Dispatchers.Default,
            Dispatchers.Default,
            recordClockAnchor = { st, boot, utc, mono -> anchors += Anchor(st, boot, utc, mono) },
            budget = FakeStorageBudget(),
            sources = ThingSources.None,
        )
        val link = sensor().also { it.identify(thing, "full-boot-identity", 1024) }
        val done = CompletableDeferred<SyncResult>()
        runner.start(link, thing, "a1b2c3d4e5f6", 4096, {}) { done.complete(it) }
        assertEquals(SyncEnd.COMPLETE, withTimeout(20_000) { done.await() }.end)
        assertEquals(listOf(Anchor(thing, "full-boot-identity", acknowledged.value, 12_345_678L)), anchors)
    }

    @Test
    fun refusedUtcStillPreservesOriginalArchiveFiles() {
        val link = sensor { link, req ->
            (req[0].toInt() and 0xFF == Opcode.SET_TIME).also {
                if (it) link.reply(Frame.Error(Opcode.SET_TIME, 9, "clock unavailable"))
            }
        }
        assertEquals(SyncEnd.COMPLETE, run(link).end)
        assertEquals(listOf(Opcode.STATUS, Opcode.SET_TIME), requests.take(2))
        assertTrue(Opcode.LIST in requests)
    }

    @Test
    fun aClosedLinkEndsTheSyncAsLost() {
        val result = run(sensor { link, req -> (req[0].toInt() and 0xFF == Opcode.READ).also { if (it) link.linkLost(IosLink.REASON_PEER_CLOSED) } })

        assertEquals(SyncEnd.LINK_LOST, result.end)
        assertTrue(result.resumable)
        assertFalse(result.keepsLink)
    }

    @Test
    fun aRejectedTokenAndABusySensorAreTyped() {
        val auth = run(sensor { link, _ -> link.reply(Frame.Error(0, ProtocolError.AUTH_FAILED.code, "")).let { true } })
        assertEquals(SyncEnd.AUTH_FAILED, auth.end)

        val busy = run(sensor { link, req -> link.reply(Frame.Error(req[0].toInt() and 0xFF, ProtocolError.BUSY.code, "")).let { true } })
        assertEquals(SyncEnd.BUSY, busy.end)
    }

    @Test
    fun aTokenRefusedMidSyncEndsAsAuthFailed() {
        var opens = 0
        val result = run(
            sensor { link, req ->
                (req[0].toInt() and 0xFF == Opcode.OPEN && ++opens == 2).also {
                    if (it) link.reply(Frame.Error(0, ProtocolError.AUTH_FAILED.code, ""))
                }
            },
        )

        assertEquals(SyncEnd.AUTH_FAILED, result.end)
        assertEquals(2, opens)
    }

    @Test
    fun aThingSyncsOverOneLinkAtATime() = runBlocking {
        val first = CompletableDeferred<SyncResult>()
        val second = CompletableDeferred<SyncResult>()
        val quiet = sensor { _, _ -> true }
        val handle = sync.start(quiet, thing, "a1b2c3d4e5f6", 4096, {}) { first.complete(it) }
        sync.start(sensor(), thing, "a1b2c3d4e5f6", 4096, {}) { second.complete(it) }

        assertEquals(SyncEnd.IN_USE, withTimeout(5_000) { second.await() }.end)
        handle.cancel()
        assertEquals(SyncEnd.STOPPED, withTimeout(5_000) { first.await() }.end)
    }

    @Test
    fun aCancelBeforeTheWorkStartsStillFinishesOnceAndFreesTheThing() = runBlocking {
        // Work waits in this queue until the test runs it, so cancel() lands before dispatch.
        val queue = Channel<Runnable>(Channel.UNLIMITED)
        val held = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                queue.trySend(block)
            }
        }
        val gated = SensorSync(store, database.index, held, Dispatchers.Default, progressInterval = 0, budget = FakeStorageBudget(), sources = ThingSources.None)
        suspend fun pumpUntil(done: CompletableDeferred<*>) = withTimeout(20_000) {
            while (!done.isCompleted) {
                queue.tryReceive().getOrNull()?.run() ?: yield()
            }
        }

        val calls = AtomicInt(0)
        val first = CompletableDeferred<SyncResult>()
        gated.start(sensor(), thing, "a1b2c3d4e5f6", 4096, {}) {
            calls.incrementAndGet()
            first.complete(it)
        }.cancel()
        pumpUntil(first)
        assertEquals(SyncEnd.STOPPED, first.await().end)

        val second = CompletableDeferred<SyncResult>()
        gated.start(sensor(), thing, "a1b2c3d4e5f6", 4096, {}) { second.complete(it) }
        pumpUntil(second)
        assertEquals(SyncEnd.COMPLETE, second.await().end)
        assertEquals(1, calls.value)
    }

    @Test
    fun aFileThisPhoneCannotStoreFailsAloneAndKeepsTheLink() {
        val (blocked, other) = files.keys.toList()
        // A directory where the archived file belongs, so the move into the archive fails.
        assertTrue(NSFileManager.defaultManager.createDirectoryAtPath("$finals/$thing/$blocked", true, null, null))

        val result = run(sensor())

        assertEquals(SyncEnd.STORAGE_FAILED, result.end)
        assertTrue(result.keepsLink)
        assertEquals(1, result.saved)
        assertEquals(1, result.notSaved)
        assertContentEquals(files.getValue(other), NSFileManager.defaultManager.contentsAtPath("$finals/$thing/$other")!!.toByteArray())
    }

    @Test
    fun aProtocolFaultFailsTheSyncAndKeepsTheLink() {
        val result = run(
            sensor { link, req ->
                (req[0].toInt() and 0xFF == Opcode.READ).also {
                    if (it) link.reply(Frame.Chunk(9, 0, ByteArray(16)))
                }
            },
        )

        assertEquals(SyncEnd.FAILED, result.end)
        assertTrue(result.keepsLink)
    }

    private fun op(req: ByteArray) = req[0].toInt() and 0xFF

    @Test
    fun theSameLinkChecksTheClockOnce() {
        val link = sensor()
        assertEquals(SyncEnd.COMPLETE, run(link).end)
        requests.clear()

        assertEquals(SyncEnd.COMPLETE, run(link).end)
        assertEquals(listOf(Opcode.LIST), requests)
    }

    @Test
    fun aCancelMidReadDrainsAndClosesBeforeTheNextRun() = runBlocking {
        val reading = CompletableDeferred<Unit>()
        var quiet = true
        val link = sensor { link, req ->
            when (op(req)) {
                Opcode.READ -> quiet.also { if (it) reading.complete(Unit) }
                Opcode.ABORT -> link.reply(Frame.Aborted(Opcode.READ)).let { true }
                else -> false
            }
        }
        val first = CompletableDeferred<SyncResult>()
        val handle = sync.start(link, thing, "a1b2c3d4e5f6", 4096, {}) { first.complete(it) }
        withTimeout(5_000) { reading.await() }
        handle.cancel()
        assertEquals(SyncEnd.STOPPED, withTimeout(5_000) { first.await() }.end)

        quiet = false
        assertEquals(SyncEnd.COMPLETE, run(link).end)
        val after = requests.drop(requests.indexOf(Opcode.READ) + 1)
        assertEquals(listOf(Opcode.ABORT, Opcode.CLOSE, Opcode.LIST), after.take(3))
    }

    @Test
    fun aCancelledCommandEndsStopped() = runBlocking {
        val flushing = CompletableDeferred<Unit>()
        val link = sensor { link, req ->
            when (op(req)) {
                Opcode.FLUSH -> flushing.complete(Unit).let { true }
                Opcode.ABORT -> link.reply(Frame.Aborted(Opcode.FLUSH)).let { true }
                else -> false
            }
        }
        val done = CompletableDeferred<CommandResult>()
        val handle = sync.command(link, SensorCommand.FLUSH) { done.complete(it) }
        withTimeout(5_000) { flushing.await() }
        handle.cancel()
        val result = withTimeout(5_000) { done.await() }
        assertTrue(result.stopped)
        assertTrue(link.isOpen)
    }

    /** A sensor with Wi-Fi sync off, answering GET_CONFIG and SET_CONFIG like the firmware. */
    private fun lanOffSensor(): IosLink = sensor { link, req ->
        when (op(req)) {
            Opcode.GET_CONFIG -> link.reply(Frame.Config(0, "{\"lan\":{\"on\":0}}")).let { true }
            Opcode.SET_CONFIG -> link.reply(Frame.Config(0, "{\"lan\":{\"on\":1}}")).let { true }
            else -> false
        }
    }.also { it.identify(thing, "upkeep-boot", 1024) }

    private fun SensorSync.upkeepAndWait(link: IosLink) = runBlocking {
        val done = CompletableDeferred<Unit>()
        upkeep(link) { done.complete(Unit) }
        withTimeout(5_000) { done.await() }
    }

    @Test
    fun upkeepSetsTheClockOncePerConnectionAndSwitchesWifiSyncBackOn() {
        var anchors = 0
        val runner = SensorSync(
            store,
            database.index,
            Dispatchers.Default,
            Dispatchers.Default,
            recordClockAnchor = { _, _, _, _ -> anchors++ },
            developer = { false },
            budget = FakeStorageBudget(),
            sources = ThingSources.None,
        )
        val link = lanOffSensor()

        runner.upkeepAndWait(link)
        assertEquals(listOf(Opcode.STATUS, Opcode.SET_TIME, Opcode.STATUS, Opcode.GET_CONFIG, Opcode.SET_CONFIG, Opcode.GET_DIAG), requests)
        assertEquals(1, anchors)

        // The same connection never asks again, neither from a second upkeep nor from a sync.
        // A refused GET_DIAG is an answer, so the last Bluetooth drop is not asked for again either.
        requests.clear()
        runner.upkeepAndWait(link)
        assertEquals(listOf(Opcode.GET_CONFIG), requests)
        requests.clear()
        val done = CompletableDeferred<SyncResult>()
        runner.start(link, thing, "a1b2c3d4e5f6", 4096, {}) { done.complete(it) }
        assertEquals(SyncEnd.COMPLETE, runBlocking { withTimeout(20_000) { done.await() } }.end)
        assertFalse(Opcode.SET_TIME in requests || Opcode.SET_CONFIG in requests)
        assertEquals(1, anchors)

        // A new connection checks the clock again.
        requests.clear()
        runner.upkeepAndWait(lanOffSensor())
        assertEquals(listOf(Opcode.STATUS, Opcode.SET_TIME, Opcode.STATUS, Opcode.GET_CONFIG, Opcode.SET_CONFIG, Opcode.GET_DIAG), requests)
    }

    @Test
    fun upkeepAtTheDeveloperLevelLeavesWifiSyncOff() {
        val runner = SensorSync(store, database.index, Dispatchers.Default, Dispatchers.Default, developer = { true }, budget = FakeStorageBudget(), sources = ThingSources.None)
        runner.upkeepAndWait(lanOffSensor())
        assertTrue(Opcode.SET_TIME in requests)
        assertTrue(Opcode.GET_CONFIG in requests)
        assertFalse(Opcode.SET_CONFIG in requests)
    }

    @Test
    fun aClockTheSensorKeepsIsLeftAloneAndAFailedConfigReadEndsQuietly() {
        val link = sensor { link, req ->
            (op(req) == Opcode.STATUS).also { if (it) link.offerStatus("{\"utc\":1,\"clk\":1,\"clk_age_s\":60}") }
        }
        // GET_CONFIG and GET_DIAG are answered with ERROR by the scripted sensor. Upkeep still finishes.
        sync.upkeepAndWait(link)
        assertEquals(listOf(Opcode.STATUS, Opcode.GET_CONFIG, Opcode.GET_DIAG), requests)
        assertTrue(link.isOpen)
    }

    @Test
    fun framesOfferedBeforeTheLinkWasLostStillArrive() = runBlocking {
        val link = sensor { link, req ->
            (op(req) == Opcode.LIST).also {
                if (it) {
                    files.forEach { (name, bytes) -> link.reply(Frame.File(bytes.size.toLong(), name)) }
                    link.reply(Frame.ListEnd(files.size.toLong(), 0, 0, 0))
                    link.linkLost(IosLink.REASON_PEER_CLOSED)
                }
            }
        }
        val listed = withTimeout(5_000) { link.leased(LeaseKind.FILES) { it.list() } }
        assertEquals(files.keys.toList(), listed.first.map { it.name })
        withTimeout(5_000) { while (link.isOpen) yield() }
    }

    @Test
    fun theInboxPausesReadingAtHalfItsBudgetAndResumesBelowAQuarter() {
        val pauses = ArrayList<Boolean>()
        val port = object : IosLinkPort {
            override val mtu = 517
            override fun send(frame: NSData, done: (Boolean) -> Unit) = done(true)
            override fun setReadPaused(paused: Boolean) {
                pauses += paused
            }
        }
        val link = IosLink(port, true, "a1b2c3d4e5f6", Dispatchers.Default, Dispatchers.Default, inboxBudget = 4_000)
        var level = 0L
        link.inboxLevel = { level }
        listOf(1_000L, 2_000L, 2_500L, 1_500L, 999L, 10L).forEach {
            level = it
            link.onInboxLevel(it)
        }
        assertEquals(listOf(true, false), pauses)
        link.close()
    }

    @Test
    fun aStaleInboxReportNeitherPausesNorResumesReading() {
        val pauses = ArrayList<Boolean>()
        val port = object : IosLinkPort {
            override val mtu = 517
            override fun send(frame: NSData, done: (Boolean) -> Unit) = done(true)
            override fun setReadPaused(paused: Boolean) {
                pauses += paused
            }
        }
        val link = IosLink(port, true, "a1b2c3d4e5f6", Dispatchers.Default, Dispatchers.Default, inboxBudget = 4_000)
        var level = 0L
        link.inboxLevel = { level }
        // A high report that lost the race to the read that emptied the inbox.
        link.onInboxLevel(3_000)
        assertEquals(emptyList(), pauses)
        level = 3_000
        link.onInboxLevel(3_000)
        // A low report that lost the race to frames that filled it again.
        link.onInboxLevel(10)
        assertEquals(listOf(true), pauses)
        level = 0
        link.onInboxLevel(0)
        assertEquals(listOf(true, false), pauses)
        link.close()
    }

    @Test
    fun leasesShareOneSessionAndASecondSyncIsRefused() = runBlocking {
        val link = sensor()
        val debug = link.leased(LeaseKind.DEBUG) { it }
        assertSame(debug, link.leased(LeaseKind.DEBUG) { it })
        assertFalse(link.leased)

        val sync = link.acquire(LeaseKind.SYNC)
        assertTrue(link.syncRunning)
        assertTrue(assertFailsWith<LeaseRefusedException> { link.acquire(LeaseKind.SYNC) }.syncRunning)
        assertTrue(assertFailsWith<LeaseRefusedException> { link.acquire(LeaseKind.CONFIG) }.syncRunning)
        sync.end()
        sync.end()
        assertFalse(link.leased)
        link.leased(LeaseKind.CONFIG) { }
    }

    @Test
    fun aCancelledLeaseTakesNothingAndGivesBackWhatItHeld() = runBlocking {
        val link = sensor()
        val held = link.acquire(LeaseKind.DEBUG)
        // Undispatched, so the waiter is parked on the lock before the cancel.
        val waiting = launch(start = CoroutineStart.UNDISPATCHED) { link.leased(LeaseKind.CONFIG) { error("never granted") } }
        waiting.cancel()
        waiting.join()
        held.end()
        assertFalse(link.leased)

        val holding = launch(Dispatchers.Default) { link.leased(LeaseKind.FILES) { awaitCancellation() } }
        withTimeout(5_000) { while (!link.leased) yield() }
        holding.cancel()
        holding.join()
        assertFalse(link.leased)
        withTimeout(5_000) { link.leased(LeaseKind.DEBUG) { } }
    }

    @Test
    fun aClosedLinkRefusesLeasesAndTellsSwiftOnce() = runBlocking {
        val link = sensor()
        val closed = CompletableDeferred<Unit>()
        val calls = AtomicInt(0)
        link.whenClosed {
            calls.incrementAndGet()
            closed.complete(Unit)
        }
        link.close()
        link.close()
        withTimeout(5_000) { closed.await() }
        assertFalse(link.isOpen)
        assertFalse(assertFailsWith<LeaseRefusedException> { link.acquire(LeaseKind.DEBUG) }.syncRunning)
        link.whenClosed { calls.incrementAndGet() }
        assertEquals(2, calls.value)
    }

    @Test
    fun theProviderLendsASyncLeaseAndReleaseGivesItBackOnce() = runBlocking {
        val link = sensor().also { it.identify(thing, "boot", 1024) }
        val provider = IosLinkProvider({ link }, 5.seconds, Dispatchers.Default)
        val lent = provider.connect("a1b2c3d4e5f6", LinkPreference.ANY)
        assertEquals(thing, lent.thing)
        assertEquals(1024, lent.maxRead)
        assertTrue(link.syncRunning)
        lent.release()
        lent.release()
        assertFalse(link.leased)
        assertEquals(DisconnectCause.Unreachable, assertFailsWith<LinkClosedException> { provider.connect("a1b2c3d4e5f6", LinkPreference.BLE) }.disconnectCause)
    }

    @Test
    fun aProviderConnectTimesOutOrCancelsAndLendsNothing() = runBlocking {
        val link = sensor().also { it.identify(thing, "boot", 1024) }
        val held = link.acquire(LeaseKind.DEBUG)
        val provider = IosLinkProvider({ link }, 200.milliseconds, Dispatchers.Default)
        val timedOut = assertFailsWith<LinkClosedException> { provider.connect("a1b2c3d4e5f6", LinkPreference.ANY) }
        assertEquals(DisconnectCause.Timeout(TimeoutPhase.OPEN, 0), timedOut.disconnectCause)

        val waiting = launch(start = CoroutineStart.UNDISPATCHED) {
            IosLinkProvider({ link }, 5.seconds, EmptyCoroutineContext).connect("a1b2c3d4e5f6", LinkPreference.ANY)
        }
        waiting.cancel()
        waiting.join()
        held.end()
        assertFalse(link.leased)
        withTimeout(5_000) { link.leased(LeaseKind.DEBUG) { } }
    }

    @Test
    fun aCancelRightAfterTheProviderTookTheLeaseGivesItBack() = runBlocking {
        val link = sensor().also { it.identify(thing, "boot", 1024) }
        val took = CompletableDeferred<Unit>()
        val provider = IosLinkProvider({ link }, 5.seconds, EmptyCoroutineContext, granted = {
            took.complete(Unit)
            currentCoroutineContext().job.cancel()
        })
        val connecting = launch(Dispatchers.Default) { provider.connect("a1b2c3d4e5f6", LinkPreference.ANY) }
        connecting.join()
        assertTrue(took.isCompleted)
        assertTrue(connecting.isCancelled)
        assertFalse(link.leased)
        withTimeout(5_000) { link.leased(LeaseKind.DEBUG) { } }
    }

    @Test
    fun aLeaseQueuedBehindASyncIsRefusedWhenTheSyncStarts() = runBlocking {
        val link = sensor()
        val debug = link.acquire(LeaseKind.DEBUG)
        val sync = async(start = CoroutineStart.UNDISPATCHED) { link.acquire(LeaseKind.SYNC) }
        val config = async(start = CoroutineStart.UNDISPATCHED) { runCatching { link.acquire(LeaseKind.CONFIG) } }
        val command = async(start = CoroutineStart.UNDISPATCHED) { link.acquire(LeaseKind.COMMAND) }
        debug.end()
        val refused = withTimeout(5_000) { config.await() }.exceptionOrNull()
        assertTrue(refused is LeaseRefusedException && refused.syncRunning, "config was $refused")
        val held = withTimeout(5_000) { sync.await() }
        assertTrue(link.syncRunning)
        assertFalse(command.isCompleted, "a command still waits its turn behind the sync")
        held.end()
        withTimeout(5_000) { command.await() }.end()
        assertFalse(link.leased)
    }
}
