package space.opensensor.publicfeed

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import space.opensensor.net.BlockCache
import space.opensensor.net.BodyLimit
import space.opensensor.net.HttpRangeEngine
import space.opensensor.net.HttpRangeException
import space.opensensor.net.HttpRangeResponse
import space.opensensor.net.HttpTransportException
import space.opensensor.net.testkit.MemoryBlockStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Instant

/** [PublicStations] over a fake [HttpRangeEngine]. Every station in here is made up. No network. */
class PublicStationsTest {
    private val url = "https://example.test/stations.json"

    /** One file in a store, which answers `If-None-Match` and keeps to the limit as the real engines do. */
    private inner class Store : HttpRangeEngine {
        var body: String? = null
        var etag: String? = "\"1\""
        var failure: Throwable? = null
        var status: Int? = null

        /** The `If-None-Match` of each request, and the status it got. */
        val requests = mutableListOf<Pair<String?, Int>>()

        override suspend fun get(url: String, range: String?, ifRange: String?, ifNoneMatch: String?, limit: BodyLimit): HttpRangeResponse {
            assertEquals(this@PublicStationsTest.url, url)
            assertNull(range)
            val bytes = body?.encodeToByteArray()
            val code = status ?: if (bytes == null) {
                404
            } else if (ifNoneMatch != null && ifNoneMatch == etag) {
                304
            } else {
                200
            }
            requests += ifNoneMatch to code
            failure?.let { throw it }
            if (code != 200) return HttpRangeResponse(code, etag, null, null, ByteArray(0))
            if (bytes!!.size > limit.of(code)) throw HttpRangeException(code, url)
            return HttpRangeResponse(code, etag, null, null, bytes)
        }
    }

    private class FakeClock(var ms: Long = Instant.parse("2027-01-02T10:00:00Z").toEpochMilliseconds()) : Clock {
        override fun now(): Instant = Instant.fromEpochMilliseconds(ms)
    }

    private val store = Store()
    private val clock = FakeClock()
    private val disk = MemoryBlockStore()

    private fun stations() = PublicStations(store, url, clock, BlockCache(disk, { 64L * 1024 * 1024 }))

    private fun id(n: Int) = "00000000-0000-4000-8000-" + n.toString(16).padStart(12, '0')

    private fun line(
        n: Int = 1,
        id: String = id(n),
        name: String = "Roof $n",
        entry: Boolean = true,
        cell: String = CELL,
        seen: String = "2027-01-02T09:30:00Z",
        last: String = ""","column":"pm25_ug_m3","value":13.7,"from":"2027-01-02T09:15:00Z","to":"2027-01-02T09:30:00Z"""",
    ) = """{"id":"$id","name":"$name","entry":$entry,"cell":"$cell","seen":"$seen"$last}"""

    private fun file(vararg lines: String, version: Int = 1, license: String = "CC-BY-4.0", generated: String = "2027-01-02T09:39:00Z") =
        """{"version":$version,"generated":"$generated","license":"$license","stations":[${lines.joinToString(",")}]}"""

    private suspend fun read(body: String): StationList? {
        store.body = body
        return PublicStations(store, url, clock).read().list
    }

    @Test
    fun `a station has its name its cell its last file and its last value`() = runTest {
        store.body = file(line())
        val value = StationValue("pm25_ug_m3", 13.7, Instant.parse("2027-01-02T09:15:00Z"), Instant.parse("2027-01-02T09:30:00Z"))
        val station = PublicStation(id(1), "Roof 1", CELL.toLong(16), StationPlacement.UNKNOWN, Instant.parse("2027-01-02T09:30:00Z"), value)
        assertEquals(StationsSnapshot(StationList(Instant.parse("2027-01-02T09:39:00Z"), listOf(station)), current = true), stations().read())
    }

    @Test
    fun `a name is given only once the entry was accepted`() = runTest {
        assertNull(read(file(line(name = "My home", entry = false)))!!.stations.single().name)
        assertNull(read(file(line().replace(""""entry":true,""", "")))!!.stations.single().name)
    }

    @Test
    fun `a name stays on one line and cannot turn the text around it`() = runTest {
        assertEquals("Roof of hall", read(file(line(name = " Roof\\n of \\u202Ehall\\u2066\\u0007 ")))!!.stations.single().name)
        assertEquals("سطح المدرسة", read(file(line(name = "سطح المدرسة")))!!.stations.single().name)
        assertEquals("Roof of hall", read(file(line(name = "Roof\\u2028of\\u2029\\u0085\\u00A0hall")))!!.stations.single().name)
        // The marks and joiners inside a name stay.
        for (name in listOf("حساس\u200F (A)", "می\u200Cخواهم", "\uD83D\uDC69\u200D\uD83D\uDD2C")) {
            assertEquals(name, read(file(line(name = name)))!!.stations.single().name)
        }
    }

    @Test
    fun `a long name is cut and never in the middle of an emoji`() = runTest {
        assertEquals("a".repeat(200), read(file(line(name = "a".repeat(900))))!!.stations.single().name)
        assertEquals("a".repeat(199), read(file(line(name = "a".repeat(199) + "\uD83C\uDF33")))!!.stations.single().name)
    }

    @Test
    fun `a name that nobody can see is no name`() = runTest {
        for (name in listOf("", " ", "\\u202E", "\\u200B", "\\uFEFF", "\\u00AD", "\\u200E", "\\u200F \\u061C", "\\u2028", "\\u3164", "\\uFE0F")) {
            assertNull(read(file(line(name = name)))!!.stations.single().name, name)
        }
    }

    @Test
    fun `indoors or outdoors is read and any other word is unknown and keeps the line`() = runTest {
        suspend fun placement(given: String) = read(file(line().replaceFirst("{", "{$given")))!!.stations.single().placement
        assertEquals(StationPlacement.INDOOR, placement(""""placement":"indoor","""))
        assertEquals(StationPlacement.OUTDOOR, placement(""""placement":"outdoor","""))
        for (other in listOf("", """"placement":null,""", """"placement":"balcony",""", """"placement":"",""", """"placement":1,""", """"placement":{"a":[1]},""")) {
            assertEquals(StationPlacement.UNKNOWN, placement(other), other)
        }
    }

    @Test
    fun `a bad line is left out alone`() = runTest {
        val bad = listOf(
            "7",
            "{}",
            line(id = "not-an-id"),
            line(cell = "zz"),
            // A finer and a coarser cell than the one that is public.
            line(cell = "89283082803ffff"),
            line(cell = "872830828ffffff"),
            line(seen = "yesterday"),
            line(seen = "2031-01-01T00:00:00Z"),
            line(last = ""","value":{"a":1}"""),
        )
        for (one in bad) assertEquals(listOf(id(2)), read(file(one, line(2)))!!.stations.map { it.id }, one)
        // The same station twice counts once.
        assertEquals(1, read(file(line(), line(id = id(1).uppercase())))!!.stations.size)
    }

    @Test
    fun `a value without its column or a right time is no value`() = runTest {
        val times = ""","from":"2027-01-02T09:15:00Z","to":"2027-01-02T09:30:00Z""""
        val bad = listOf(
            "",
            ""","column":"pm25_ug_m3","value":null$times""",
            ""","value":3.1$times""",
            ""","column":"pm25_ug_m3","value":3.1""",
            ""","column":"pm25_ug_m3","value":3.1,"from":"2027-01-02T09:30:00Z","to":"2027-01-02T09:15:00Z"""",
            ""","column":"pm25_ug_m3","value":3.1,"from":"2027-01-02T09:15:00Z","to":"2031-01-01T00:00:00Z"""",
        )
        for (one in bad) {
            val station = read(file(line(last = one)))!!.stations.single()
            assertNull(station.last, one)
        }
    }

    @Test
    fun `no file is no station and not a failure`() = runTest {
        assertEquals(StationsSnapshot(null, current = true), stations().read())
        // A list with nobody in it is one too.
        store.body = file()
        assertEquals(emptyList<PublicStation>(), stations().read().list!!.stations)
    }

    @Test
    fun `the file is asked for once an hour and not loaded again while it is the same`() = runTest {
        store.body = file(line())
        val stations = stations()
        val first = stations.read()
        clock.ms += PublicStations.TTL_MS - 1
        assertEquals(first, stations.read())
        assertEquals(1, store.requests.size)
        clock.ms += 1
        assertEquals(first, stations.read())
        // After a restart the copy on the disk answers for the same file.
        assertEquals(first, stations().read())
        assertEquals(listOf(null to 200, "\"1\"" to 304, "\"1\"" to 304), store.requests)

        store.body = file(line(2))
        store.etag = "\"2\""
        clock.ms += PublicStations.TTL_MS
        assertEquals(listOf(id(2)), stations.read().list!!.stations.map { it.id })
    }

    @Test
    fun `without internet the last good copy answers and the network is tried again soon`() = runTest {
        store.failure = HttpTransportException("no route")
        assertEquals(StationsSnapshot(null, current = false), stations().read())
        store.failure = null
        store.body = file(line())
        val good = stations().read().list

        store.failure = HttpTransportException("no route")
        val stations = stations()
        assertEquals(StationsSnapshot(good, current = false), stations.read())
        val asked = store.requests.size
        clock.ms += PublicStations.RETRY_MS - 1
        stations.read()
        assertEquals(asked, store.requests.size)
        store.failure = null
        clock.ms += 1
        assertEquals(StationsSnapshot(good, current = true), stations.read())
    }

    @Test
    fun `a server that fails leaves the last good copy`() = runTest {
        store.body = file(line())
        val good = stations().read().list
        for (status in listOf(302, 403, 429, 500, 503)) {
            store.status = status
            assertEquals(StationsSnapshot(good, current = false), stations().read(), "$status")
        }
    }

    @Test
    fun `a file that cannot be used leaves the last good copy and is not loaded every time`() = runTest {
        store.body = file(line())
        val good = assertNotNull(stations().read().list)
        val broken = listOf(
            "",
            "<html>",
            "[]",
            file(line(2)).dropLast(9),
            file(line(2), version = 2),
            file(line(2), license = "proprietary"),
            file(line(2), generated = "today"),
            // Made after today, with readings that would look new for years.
            file(line(2), generated = "2027-01-03T12:00:00Z"),
            file(line(2).replace("2027", "2099"), generated = "2099-01-02T09:39:00Z"),
            file("{}", "7"),
            file(*lines(50_000)),
        )
        for ((n, body) in broken.withIndex()) {
            store.body = body
            store.etag = "\"broken $n\""
            val stations = stations()
            assertEquals(StationsSnapshot(good, current = false), stations.read(), body.take(80))
            val asked = store.requests.size
            clock.ms += PublicStations.RETRY_MS
            stations.read()
            assertEquals(asked, store.requests.size, body.take(80))
        }
    }

    @Test
    fun `a phone whose clock is up to a day behind still reads the list`() = runTest {
        assertEquals(1, read(file(line(), generated = "2027-01-03T10:00:00Z"))!!.stations.size)
    }

    @Test
    fun `a list that was taken away is gone from the phone too`() = runTest {
        store.body = file(line())
        stations().read()
        store.body = null
        assertEquals(StationsSnapshot(null, current = true), stations().read())
        assertTrue(disk.list().isEmpty())
        store.failure = HttpTransportException("no route")
        assertEquals(StationsSnapshot(null, current = false), stations().read())
    }

    @Test
    fun `a damaged copy on the disk is not used and the file is loaded whole`() = runTest {
        store.body = file(line())
        stations().read()
        disk.write(disk.list().single().name, "{".encodeToByteArray())
        assertEquals(listOf(id(1)), stations().read().list!!.stations.map { it.id })
        assertEquals(listOf<Pair<String?, Int>>(null to 200, null to 200), store.requests)
    }

    @Test
    fun `ten and a thousand stations are read with one request and fifty thousand are too many`() = runTest {
        for (count in listOf(10, 1_000)) {
            store.requests.clear()
            assertEquals(count, read(file(*lines(count)))!!.stations.size)
            assertEquals(1, store.requests.size)
        }
        // The limit holds about 4,400 lines, so the warning of the registry at 2,000 comes long before.
        assertEquals(4_000, read(file(*lines(4_000)))!!.stations.size)
        assertTrue(file(*lines(50_000)).length > 9 * PublicStations.MAX_BYTES)
        assertNull(read(file(*lines(50_000))))
    }

    @Test
    fun `a cancelled read is not an answer`() = runTest {
        store.body = file(line())
        store.failure = CancellationException("the screen closed")
        val stations = stations()
        assertFailsWith<CancellationException> { stations.read() }
        store.failure = null
        assertTrue(stations.read().current)
    }

    private fun lines(count: Int) = Array(count) { line(it, name = "New sensor ${it.toString(16).padStart(8, '0')}", entry = false) }

    private companion object {
        const val CELL = "8828308281fffff"
    }
}
