@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package space.opensensor

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID
import space.opensensor.archive.IosArchiveStore
import space.opensensor.data.archive.IosArchiveDatabase
import space.opensensor.data.sync.ThingSources
import space.opensensor.demo.DemoSensor
import space.opensensor.model.ThingId
import space.opensensor.storage.testkit.FakeStorageBudget
import kotlin.concurrent.Volatile
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** The debug demo sensor on iOS (#310) runs the shared pages over the shared `:core:demo` board. */
class IosDemoTest {
    private class Opened {
        val calls = mutableListOf<List<String?>>()
        var accept = true

        fun open(peripheral: String, name: String?, thing: String, device: String): SensorOpenResult {
            calls += listOf(peripheral, name, thing, device)
            return SensorOpenResult(accept, null, null)
        }
    }

    private fun CoroutineScope.demo(
        state: CompanionState,
        opened: Opened,
        sensor: DemoSensor,
        engine: SensorSync? = null,
        main: CoroutineContext = mainLoop,
        collections: () -> SensorCollections? = { null },
    ) = IosDemo(
        state,
        opened::open,
        main = main,
        work = Dispatchers.Default,
        sensor = sensor,
        engines = { engine },
        collections = collections,
    )

    /**
     * Callbacks on this test's main loop that count each one that ran. A runner hops here only to
     * deliver, so the count says when a cancelled run's late end has been delivered.
     */
    private class Callbacks(private val main: CoroutineDispatcher) : CoroutineDispatcher() {
        var ran = 0
            private set

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            main.dispatch(
                context,
                object : Runnable {
                    override fun run() {
                        block.run()
                        ran++
                    }
                },
            )
        }
    }

    /** This test's main loop, which keeps back what arrives once [link] closed until [release]. */
    private class LateMain(private val main: CoroutineDispatcher) : CoroutineDispatcher() {
        private val kept = Channel<Pair<CoroutineContext, Runnable>>(Channel.UNLIMITED)

        @Volatile
        var link: IosLink? = null

        @Volatile
        private var released = false

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            if (link?.isOpen != false) return main.dispatch(context, block)
            kept.trySend(context to block)
            if (released) release()
        }

        fun release() {
            released = true
            while (true) kept.tryReceive().getOrNull()?.let { (context, block) -> main.dispatch(context, block) } ?: break
        }
    }

    private val CoroutineScope.mainLoop: CoroutineDispatcher get() = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher

    /** A real runner over a fresh archive. Its callbacks run on this test's main loop through the [Callbacks] it passes. */
    private suspend fun CoroutineScope.withEngine(body: suspend (SensorSync, Callbacks) -> Unit) {
        val base = NSTemporaryDirectory().trimEnd('/') + "/ios-demo-" + NSUUID().UUIDString()
        val store = IosArchiveStore("$base/SensorArchive", "$base/archive-partial", Dispatchers.Default)
        val database = IosArchiveDatabase(store, "$base/database")
        try {
            val callbacks = Callbacks(mainLoop)
            body(SensorSync(store, database.index, Dispatchers.Default, callbacks, progressInterval = 0, budget = FakeStorageBudget(), sources = ThingSources.None), callbacks)
        } finally {
            database.close()
            NSFileManager.defaultManager.removeItemAtPath(base, null)
        }
    }

    private class Syncing(val demo: IosDemo, val runs: SensorCollections, val callbacks: Callbacks)

    /** A demo whose syncs run through collections on [engine], lent the demo's own link on this test's main loop. */
    private fun CoroutineScope.syncingDemo(state: CompanionState, sensor: DemoSensor, engine: SensorSync): Syncing {
        val callbacks = Callbacks(mainLoop)
        var demo: IosDemo? = null
        val provider = IosLinkProvider({ demo?.linkFor(it) }, 5.seconds, mainLoop, { _, _, done -> done(DialResult.REFUSED) }, poll = 10.milliseconds)
        val runs = SensorCollections(engine, provider, { _, _, _, _ -> }, Dispatchers.Default, callbacks, progressInterval = 0)
        return Syncing(demo(state, Opened(), sensor, engine) { runs }.also { demo = it }, runs, callbacks)
    }

    private suspend fun until(check: () -> Boolean) = withTimeout(10_000) {
        while (!check()) delay(10)
    }

    @Test
    fun aDebugTestBinaryOffersTheDemo() {
        assertTrue(IosDemo.enabled)
    }

    @Test
    fun openReadsTheBoardIntoTodayAndLendsAnIdentifiedLink() = runBlocking<Unit> {
        val state = CompanionState()
        val opened = Opened()
        val sensor = DemoSensor()
        val demo = demo(state, opened, sensor)

        demo.open()
        until { state.connected }

        assertEquals(IosDemo.PERIPHERAL, state.selectedId)
        assertEquals(sensor.deviceId, state.info?.dev)
        assertEquals(listOf<List<String?>>(listOf(IosDemo.PERIPHERAL, sensor.displayName, sensor.thing, sensor.deviceId)), opened.calls)
        until { state.live != null && state.status != null }

        val link = assertNotNull(demo.linkFor(sensor.deviceId))
        assertEquals(sensor.thing, link.thing)
        assertEquals(sensor.bootId, link.boot)
        assertNull(demo.linkFor("000000000000"))
        val lease = link.acquire(LeaseKind.FILES)
        try {
            val (files, _) = link.session.list()
            assertEquals(sensor.files.map { it.name }.sorted(), files.map { it.name }.sorted())
        } finally {
            lease.end()
        }

        demo.close()
        assertNull(state.selectedId)
        assertFalse(state.connected)
        assertNull(demo.linkFor(sensor.deviceId))
        assertFalse(link.isOpen)
    }

    @Test
    fun aRefusedSensorClosesWithoutALink() = runBlocking<Unit> {
        val state = CompanionState()
        val opened = Opened().apply { accept = false }
        val sensor = DemoSensor()
        val demo = demo(state, opened, sensor)

        demo.open()
        until { opened.calls.isNotEmpty() && state.selectedId == null }

        assertFalse(state.connected)
        assertNull(demo.linkFor(sensor.deviceId))
    }

    @Test
    fun everyOtherIdGoesToSwiftUnchanged() = runBlocking<Unit> {
        val state = CompanionState()
        val demo = demo(state, Opened(), DemoSensor())
        val real = mutableListOf<String>()

        demo.closing { real += "close $it" }("swift-id")
        demo.closingIdle { real += "idle $it" }("swift-id")
        demo.syncing { real += "sync $it" }("swift-id")
        demo.syncingOne { id, name -> real += "one $id $name" }("swift-id", "a.parquet")
        demo.commanding { id, _ -> real += "command $id" }("swift-id", SensorCommand.FLUSH)
        assertNull(demo.linking { real += "link $it"; null }("aabbccddeeff"))
        assertEquals(
            listOf("close swift-id", "idle swift-id", "sync swift-id", "one swift-id a.parquet", "command swift-id", "link aabbccddeeff"),
            real,
        )

        // The demo's own id never reaches Swift.
        real.clear()
        demo.closing { real += it }(IosDemo.PERIPHERAL)
        demo.syncing { real += it }(IosDemo.PERIPHERAL)
        assertTrue(real.isEmpty())
    }

    @Test
    fun openingTheDemoClosesTheRealLinkAndOpeningARealOneClosesTheDemo() = runBlocking<Unit> {
        val state = CompanionState()
        val sensor = DemoSensor()
        val demo = demo(state, Opened(), sensor)
        val calls = mutableListOf<String>()
        val open = demo.opening({ calls += "open $it" }, { calls += "close real" })

        open(IosDemo.PERIPHERAL)
        until { state.connected }
        assertEquals(listOf("close real"), calls)

        open("swift-id")
        assertEquals(listOf("close real", "open swift-id"), calls)
        assertNull(demo.linkFor(sensor.deviceId))
    }

    @Test
    fun theLastPageLeavingWaitsForALeaseSuchAsCollectAllToEnd() = runBlocking<Unit> {
        val state = CompanionState()
        val sensor = DemoSensor()
        val demo = demo(state, Opened(), sensor)
        demo.open()
        until { demo.linkFor(sensor.deviceId) != null }
        val link = assertNotNull(demo.linkFor(sensor.deviceId))

        // Collect all and Auto-sync borrow the link under a SYNC lease (IosLinkProvider.lend).
        val lease = link.acquire(LeaseKind.SYNC)
        demo.closeIdle()
        delay(200)
        assertTrue(link.isOpen)
        assertEquals(IosDemo.PERIPHERAL, state.selectedId)

        lease.end()
        until { !link.isOpen }
        assertNull(state.selectedId)
        assertNull(demo.linkFor(sensor.deviceId))
    }

    @Test
    fun openingTheDemoAgainKeepsALinkWhoseLastPageLeft() = runBlocking<Unit> {
        val state = CompanionState()
        val sensor = DemoSensor()
        val demo = demo(state, Opened(), sensor)
        demo.open()
        until { demo.linkFor(sensor.deviceId) != null }
        val link = assertNotNull(demo.linkFor(sensor.deviceId))

        val lease = link.acquire(LeaseKind.FILES)
        demo.closeIdle()
        demo.open()
        lease.end()
        delay(300)
        assertTrue(link.isOpen)
        assertEquals(link, demo.linkFor(sensor.deviceId))
        demo.close()
    }

    @Test
    fun theLastPageLeavingDuringACommandClosesOnceTheCommandEnds() = runBlocking<Unit> {
        withEngine { engine, _ ->
            val state = CompanionState()
            val sensor = DemoSensor()
            val demo = demo(state, Opened(), sensor, engine)
            demo.open()
            until { demo.linkFor(sensor.deviceId) != null }
            val link = assertNotNull(demo.linkFor(sensor.deviceId))

            demo.command(SensorCommand.FLUSH)
            demo.closeIdle()
            assertTrue(link.isOpen)

            until { !link.isOpen }
            assertNull(state.selectedId)
            assertNull(demo.linkFor(sensor.deviceId))
        }
    }

    @Test
    fun theLastPageLeavingDuringASyncClosesOnceTheSyncEnds() = runBlocking<Unit> {
        withEngine { engine, _ ->
            val state = CompanionState()
            val sensor = DemoSensor()
            val syncing = syncingDemo(state, sensor, engine)
            val demo = syncing.demo
            val runs = syncing.runs
            demo.open()
            until { demo.linkFor(sensor.deviceId) != null }
            val link = assertNotNull(demo.linkFor(sensor.deviceId))

            // The smallest file, so the run ends well inside the wait.
            demo.sync(sensor.files.minBy { it.bytes.size }.name)
            assertTrue(state.syncBusy)
            demo.closeIdle()
            assertTrue(link.isOpen)

            until { !runs.isActive(ThingId.BleAddress(sensor.deviceId)) }
            until { !link.isOpen }
            assertFalse(state.syncBusy)
            assertNull(state.selectedId)
        }
    }

    @Test
    fun aSyncCancelledByCloseLeavesTheNextSensorsSyncAlone() = runBlocking<Unit> {
        withEngine { engine, _ ->
            val state = CompanionState()
            val sensor = DemoSensor()
            val syncing = syncingDemo(state, sensor, engine)
            val demo = syncing.demo
            demo.open()
            until { demo.linkFor(sensor.deviceId) != null }
            demo.sync(null)

            demo.close()
            // A real sensor's sync starts before the cancelled demo run reports its end.
            state.bluetoothSyncStarted()
            // The run stopped before it reached the link, so its only callback is that late end.
            until { syncing.callbacks.ran == 1 }
            assertFalse(syncing.runs.isActive(ThingId.BleAddress(sensor.deviceId)))

            assertTrue(state.syncBusy)
            assertNull(state.lastSyncResult)
        }
    }

    @Test
    fun aCommandCancelledByCloseLeavesTheNextSensorsCommandAlone() = runBlocking<Unit> {
        withEngine { engine, callbacks ->
            val state = CompanionState()
            val sensor = DemoSensor()
            val demo = demo(state, Opened(), sensor, engine)
            demo.open()
            until { demo.linkFor(sensor.deviceId) != null }
            demo.command(SensorCommand.FLUSH)

            demo.close()
            // A real sensor's command starts before the cancelled demo command reports its end.
            state.today.commandStarted()
            // The runner calls back twice in all, the upkeep's end and the command's late end.
            until { callbacks.ran == 2 }

            assertTrue(state.today.commandBusy)
        }
    }

    @Test
    fun closingMidCommandWithNoNextSensorLeavesTodayFree() = runBlocking<Unit> {
        withEngine { engine, callbacks ->
            val state = CompanionState()
            val sensor = DemoSensor()
            val demo = demo(state, Opened(), sensor, engine)
            demo.open()
            until { demo.linkFor(sensor.deviceId) != null }
            demo.command(SensorCommand.FLUSH)
            assertTrue(state.today.commandBusy)

            demo.close()
            assertFalse(state.today.commandBusy)
            // The late end of the cancelled command changes nothing.
            until { callbacks.ran == 2 }
            assertFalse(state.today.commandBusy)
        }
    }

    @Test
    fun aRebootDropsTheDemoLinkAsADisconnectedPeripheralDoes() = runBlocking<Unit> {
        val state = CompanionState()
        val sensor = DemoSensor()
        val demo = demo(state, Opened(), sensor)
        demo.open()
        until { demo.linkFor(sensor.deviceId) != null }
        val link = assertNotNull(demo.linkFor(sensor.deviceId))

        link.leased(LeaseKind.COMMAND) { it.reboot() }

        // The link closes first and Today lets go of the sensor a callback later, so wait for Today.
        until { state.selectedId == null }
        assertFalse(state.connected)
        assertFalse(link.isOpen)
        assertNull(demo.linkFor(sensor.deviceId))
    }

    @Test
    fun aLostLinkIsNeverLentWhileTodayStillShowsTheSensor() = runBlocking<Unit> {
        val state = CompanionState()
        val sensor = DemoSensor()
        val main = LateMain(mainLoop)
        val demo = demo(state, Opened(), sensor, main = main)
        demo.open()
        until { demo.linkFor(sensor.deviceId) != null }
        val link = assertNotNull(demo.linkFor(sensor.deviceId))
        main.link = link

        link.leased(LeaseKind.COMMAND) { it.reboot() }

        until { !link.isOpen }
        assertEquals(IosDemo.PERIPHERAL, state.selectedId)
        assertNull(demo.linkFor(sensor.deviceId))

        main.release()
        until { state.selectedId == null }
        assertFalse(state.connected)
    }
}
