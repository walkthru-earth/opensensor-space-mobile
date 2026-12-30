package space.opensensor.ui.scan

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import space.opensensor.data.ble.BleScanner
import space.opensensor.data.ble.ScannedDevice

@OptIn(ExperimentalCoroutinesApi::class)
class NearbyAdvertsTest {
    @Test
    fun `100 adverts per second touch Room once a minute and publish at most 4 times a second`() = runTest {
        val touches = mutableListOf<Long>()
        val now = { testScheduler.currentTime }
        val adverts = NearbyAdverts(touch = { touches += now() }, nowMs = now)
        val emissions = mutableListOf<Long>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { adverts.seen.collect { if (it.isNotEmpty()) emissions += now() } }
        val events = flow {
            repeat(13_000) {
                // 130 s at 100 per second
                emit(BleScanner.Event.Seen(ScannedDevice("AA:BB", "AQ", -50 - it % 10, false, now())))
                delay(10)
            }
        }
        assertNull(adverts.collect(events))

        assertEquals(listOf(0L, 60_000L, 120_000L), touches)
        val perSecond = emissions.groupingBy { it / 1_000 }.eachCount()
        assertTrue("emissions per second $perSecond", perSecond.values.all { it <= 4 })
        assertTrue(emissions.size >= 4 * 129)
        assertEquals(1, adverts.seen.value.size)
    }

    @Test
    fun `a failure ends the session and is returned`() = runTest {
        val adverts = NearbyAdverts(touch = {}, nowMs = { testScheduler.currentTime })
        val failed = BleScanner.Event.Failed(2, "registration")
        val events = flow {
            emit(BleScanner.Event.Seen(ScannedDevice("AA:BB", "AQ", -50, false, 0)))
            emit(failed)
            delay(1_000)
            emit(BleScanner.Event.Seen(ScannedDevice("CC:DD", "AQ", -50, false, 0)))
        }
        assertEquals(failed, adverts.collect(events))
        assertEquals(setOf("AA:BB"), adverts.seen.value.keys)
    }

    @Test
    fun `quiet devices drop out of the list`() = runTest {
        val now = { testScheduler.currentTime }
        val adverts = NearbyAdverts(touch = {}, nowMs = now)
        val events = flow {
            emit(BleScanner.Event.Seen(ScannedDevice("AA:BB", "AQ", -50, false, now())))
            repeat(200) {
                emit(BleScanner.Event.Seen(ScannedDevice("CC:DD", "AQ", -50, false, now())))
                delay(100)
            }
        }
        adverts.collect(events)
        assertEquals(setOf("CC:DD"), adverts.seen.value.keys)
    }

    @Test
    fun `a new session within a minute does not touch again`() = runTest {
        var touches = 0
        val now = { testScheduler.currentTime }
        val adverts = NearbyAdverts(touch = { touches++ }, nowMs = now)
        val one = flow { emit(BleScanner.Event.Seen(ScannedDevice("AA:BB", "AQ", -50, false, now()))) }
        adverts.collect(one)
        delay(30_000)
        adverts.collect(one)
        assertEquals(1, touches)
        delay(30_000)
        adverts.collect(one)
        assertEquals(2, touches)
    }

    @Test
    fun `every advert under the service UUID is listed whatever its name`() = runTest {
        val adverts = NearbyAdverts(touch = {}, nowMs = { testScheduler.currentTime })
        val events = flow {
            emit(BleScanner.Event.Seen(ScannedDevice("AA:BB", "OS-89ab", -50, false, 0)))
            emit(BleScanner.Event.Seen(ScannedDevice("CC:DD", "SL-0001", -50, false, 0)))
            emit(BleScanner.Event.Seen(ScannedDevice("EE:FF", null, -50, false, 0)))
        }
        adverts.collect(events)
        assertEquals(mapOf("AA:BB" to "OS-89ab", "CC:DD" to "SL-0001", "EE:FF" to null), adverts.seen.value.mapValues { it.value.name })
    }

    @Test
    fun `only a heard name is saved, once it comes, and it stays between adverts`() = runTest {
        val saved = mutableListOf<String?>()
        val adverts = NearbyAdverts(touch = { saved += it.name }, nowMs = { testScheduler.currentTime })
        val silent = ScannedDevice("AA:BB", null, -50, true, 0, heldName = "Old name")
        val events = flow {
            repeat(2) { emit(BleScanner.Event.Seen(silent)) }
            emit(BleScanner.Event.Seen(silent.copy(name = "Kitchen")))
            repeat(2) { emit(BleScanner.Event.Seen(silent)) }
        }
        adverts.collect(events)
        assertEquals(listOf(null, "Kitchen"), saved)
        assertEquals("Kitchen", adverts.seen.value.getValue("AA:BB").name)
    }

    @Test
    fun `a later scan does not take over the name of an old one`() = runTest {
        val saved = mutableListOf<String?>()
        val now = { testScheduler.currentTime }
        val adverts = NearbyAdverts(touch = { saved += it.name }, nowMs = now)
        fun heard(name: String?) = BleScanner.Event.Seen(ScannedDevice("AA:BB", name, -50, true, now()))
        adverts.collect(flow { emit(heard("Kitchen")) })
        delay(600_000)
        adverts.collect(
            flow {
                emit(heard(null))
                delay(4_000)
                emit(heard("Balcony"))
            },
        )
        assertEquals(listOf("Kitchen", null, "Balcony"), saved)
        assertEquals("Balcony", adverts.seen.value.getValue("AA:BB").name)
    }

    @Test
    fun `a rename within a minute is saved at once, and two names in turn are saved rarely`() = runTest {
        val saved = mutableListOf<Pair<Long, String?>>()
        val now = { testScheduler.currentTime }
        val adverts = NearbyAdverts(touch = { saved += now() to it.name }, nowMs = now)
        fun heard(name: String) = BleScanner.Event.Seen(ScannedDevice("AA:BB", name, -50, true, now()))
        adverts.collect(
            flow {
                emit(heard("Kitchen"))
                delay(4_000)
                emit(heard("Balcony"))
            },
        )
        assertEquals(listOf(0L to "Kitchen", 4_000L to "Balcony"), saved)

        saved.clear()
        adverts.collect(
            flow {
                repeat(1_200) {
                    emit(heard(if (it % 2 == 0) "Kitchen" else "Balcony"))
                    delay(100)
                }
            },
        )
        assertTrue("${saved.size} writes for 1200 adverts in 2 minutes", saved.size in 2..13)
    }

    @Test
    fun `a scan started again at once does not show the name of the one before`() = runTest {
        val now = { testScheduler.currentTime }
        val adverts = NearbyAdverts(touch = {}, nowMs = now)
        adverts.collect(flow { emit(BleScanner.Event.Seen(ScannedDevice("AA:BB", "Kitchen", -50, true, now()))) })
        delay(2_000)
        adverts.collect(flow { emit(BleScanner.Event.Seen(ScannedDevice("AA:BB", null, -50, true, now(), heldName = "Balcony"))) })
        assertEquals("Balcony", adverts.seen.value.getValue("AA:BB").shownName(saved = null))
    }

    /** Names [heard] at their times in ms, in one scan that goes on until [endMs]. Returns the writes. */
    private suspend fun TestScope.writes(endMs: Long, vararg heard: Pair<Long, String>): List<Pair<Long, String?>> {
        val saved = mutableListOf<Pair<Long, String?>>()
        val now = { testScheduler.currentTime }
        NearbyAdverts(touch = { saved += now() to it.name }, nowMs = now).collect(
            flow {
                for ((at, name) in heard) {
                    delay(at - now())
                    emit(BleScanner.Event.Seen(ScannedDevice("AA:BB", name, -50, true, now())))
                }
                delay(endMs - now())
            },
        )
        return saved
    }

    @Test
    fun `a name that has to wait is written without another advert`() = runTest {
        assertEquals(listOf(0L to "A", 1_000L to "B", 11_000L to "C"), writes(30_000, 0L to "A", 1_000L to "B", 2_000L to "C"))
    }

    @Test
    fun `a name that has to wait is written when the scan ends`() = runTest {
        assertEquals(listOf(0L to "A", 1_000L to "B", 5_000L to "C"), writes(5_000, 0L to "A", 1_000L to "B", 2_000L to "C"))
    }

    @Test
    fun `a name that waited in a cancelled scan is not written by the next one`() = runTest {
        val saved = mutableListOf<Pair<Long, String?>>()
        val now = { testScheduler.currentTime }
        val adverts = NearbyAdverts(touch = { saved += now() to it.name }, nowMs = now)
        val scan = launch {
            adverts.collect(
                flow {
                    for (name in listOf("A", "B", "C")) {
                        emit(BleScanner.Event.Seen(ScannedDevice("AA:BB", name, -50, true, now())))
                        delay(1_000)
                    }
                    awaitCancellation()
                },
            )
        }
        delay(4_000)
        scan.cancelAndJoin()
        assertEquals("C", adverts.seen.value.getValue("AA:BB").name)
        // The next scan hears nothing, and "C" is not stale yet when its wait is over.
        adverts.collect(flow { delay(10_000) })
        assertEquals(listOf(0L to "A", 1_000L to "B"), saved)
    }

    @Test
    fun `a new name in the write of each minute counts for the wait`() = runTest {
        assertEquals(listOf(0L to "A", 61_000L to "B", 71_000L to "C"), writes(80_000, 0L to "A", 61_000L to "B", 62_000L to "C"))
    }
}
