package space.opensensor.devices

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import space.opensensor.data.history.LatestDay
import space.opensensor.data.history.LatestReading
import space.opensensor.designsystem.OpenSensorTheme
import space.opensensor.designsystem.PeacockExpression
import space.opensensor.family.air.AirFamily
import space.opensensor.family.air.AirMetrics
import space.opensensor.family.air.WhoStep
import space.opensensor.permissions.AccessKind
import space.opensensor.permissions.RuntimeAccess
import space.opensensor.settings.DetailLevel
import space.opensensor.uitest.Phone
import space.opensensor.uitest.PhonePage
import space.opensensor.uitest.SmallPhones

/** Each own sensor is one card of the same form, connected or not: bird, name, one number, how old. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OwnSensorCardTest {
    init {
        AirFamily.install()
    }

    private val minuteS = 60L
    private val nowS = System.currentTimeMillis() / 1000

    private fun reading(minutesAgo: Long, mean: Float = 9f) = LatestReading(nowS - minutesAgo * minuteS - 20, mean, AirMetrics.PM25)

    private fun glance(newest: LatestReading?, files: Int = 7) =
        ArchiveGlance(files, nowS * 1000 - 20 * minuteS * 1000, 1L, LatestDay(86_400, 12.34f, 1f, AirMetrics.PM25_CORRECTED), newest, newestRead = true)

    private fun row(id: String, name: String, archive: ArchiveGlance?) = DeviceRow(
        id, name, thing = "st-$id", rssi = -60, bonded = true, known = true, wifi = WifiTag.WITH_ACCESS, lastSeenMs = nowS * 1000 - 90 * minuteS * 1000, archive = archive,
    )

    private val connected = row("a", "OS-1a2b", glance(reading(10))).copy(nickname = "Bedroom")
    private val link = ActiveLink("a", "OS-1a2b", LinkPhase.CONNECTED)
    private val away = row("b", "OS-3c4d", glance(reading(26 * 60, mean = 31f))).copy(nickname = "Balcony", rssi = null, wifi = null)
    private val empty = row("c", "OS-5e6f", null).copy(rssi = null, wifi = null)

    private fun page(phone: Phone, rows: List<DeviceRow>, level: DetailLevel = DetailLevel.SIMPLE, link: ActiveLink? = this.link, onAction: (DevicesAction) -> Unit = {}) = PhonePage(phone) {
        OpenSensorTheme {
            MyDevicesScreen(DevicesUiState(DeviceList(active = listOfNotNull(link), known = rows, knownCount = rows.size)), level, RuntimeAccess(AccessKind.BLUETOOTH), DevicesPlatform(collectInBackground = true), onAction = onAction)
        }
    }

    private fun SemanticsNode.words() = config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text.replace('\u00A0', ' ').filterNot { c -> c == '\u2060' } }
    private fun SemanticsNode.spoken() = config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()

    private val phone = Phone(width = 400, height = 1600)

    /** What the card with [name] shows, and what a screen reader says of it. */
    private fun PhonePage.card(name: String): SemanticsNode = nodes(merged = true).single { name in it.words() && it.config.contains(SemanticsActions.OnClick) }

    @Test
    fun aCardSaysNameMoodNumberAndAgeConnectedOrNot() = page(phone, listOf(connected, away, empty)).use { page ->
        val near = page.card("Bedroom")
        assertTrue(near.words().toString(), near.words().containsAll(listOf("Bedroom", "OS-1a2b", "Fresh air", "10 min ago", "Connected, on Wi-Fi")))
        assertTrue(near.spoken().toString(), near.spoken().any { "9.0 µg/m³" in it })
        val far = page.card("Balcony")
        assertTrue(far.words().toString(), far.words().containsAll(listOf("Balcony", "1 d ago")))
        assertTrue(far.spoken().toString(), far.spoken().any { "31.0 µg/m³" in it })
        assertTrue("No readings yet" in page.card("OS-5e6f").words())
    }

    @Test
    fun simpleKeepsTheCardShortAndDetailedHasTheRest() {
        val rest = listOf("paired", "7 files")
        fun words(level: DetailLevel, link: ActiveLink? = this.link) = page(phone, listOf(connected), level, link).use { it.card("Bedroom").let { card -> (card.words() + card.spoken()).joinToString() } }
        val simple = words(DetailLevel.SIMPLE)
        val detailed = words(DetailLevel.DETAILED)
        rest.forEach {
            assertFalse("$it in $simple", it in simple)
            assertTrue("$it not in $detailed", it in detailed)
        }
        assertTrue("near now, on Wi-Fi" in words(DetailLevel.SIMPLE, link = null))
    }

    @Test
    fun aCardOfASensorThatIsAwaySaysWhenItWasLastSeen() = page(phone, listOf(away), link = null).use { page ->
        assertTrue(page.card("Balcony").words().toString(), "seen 1 h ago" in page.card("Balcony").words())
    }

    @Test
    fun aLinkThatBreaksUnderASyncKeepsItsCount() {
        val broken = link.copy(phase = LinkPhase.RECONNECTING, collecting = true, filesDone = 12, filesTotal = 53)
        page(phone, listOf(connected), link = broken).use { assertTrue(it.card("Bedroom").words().toString(), "Reconnecting, 12 of 53…" in it.card("Bedroom").words()) }
    }

    @Test
    fun aCardKeepsItsHeightWhenItsNumberArrives() {
        for (phone in SmallPhones.map { it.copy(height = 2600) } + listOf(Phone(width = 400, height = 900), Phone(width = 900, height = 900))) {
            for (level in DetailLevel.entries) {
                fun height(archive: ArchiveGlance) = page(phone, listOf(connected.copy(archive = archive)), level).use { it.card("Bedroom").size.height }
                val asked = height(glance(null).copy(newestRead = false))
                // One number of each mood, as some words are longer than others.
                for (mean in listOf(9f, 20f, 31f, 45f, 60f, 90f)) assertEquals("$phone $level $mean", height(glance(reading(10, mean))), asked)
            }
        }
    }

    @Test
    fun anOldNumberIsNotInTheColoursOfTheAirNow() = page(phone, listOf(connected, away)).use { page ->
        fun colour(word: String) = page.nodes().single { word in it.words() }.let { node ->
            val layouts = mutableListOf<TextLayoutResult>()
            node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
            layouts.single().layoutInput.style.color
        }
        assertEquals("both are quiet", colour("OS-3c4d"), colour("Getting hazy"))
        assertNotEquals(colour("OS-1a2b"), colour("Fresh air"))
    }

    @Test
    fun aTapOpensTheSensorAndAsksForNothing() {
        val sent = mutableListOf<DevicesAction>()
        page(phone, listOf(connected, away)) { sent += it }.use { page ->
            for (name in listOf("Bedroom", "Balcony")) page.card(name).config[SemanticsActions.OnClick].action?.invoke()
        }
        assertEquals(listOf("a" to "OS-1a2b", "b" to "OS-3c4d"), sent.filterIsInstance<DevicesAction.Open>().map { it.id to it.name })
    }

    @Test
    fun everyWordFitsASmallPhoneInBothLanguages() {
        val busy = connected.copy(needsSetup = true)
        val collecting = link.copy(collecting = true, filesDone = 12, filesTotal = 53)
        for (phone in SmallPhones) {
            for (level in DetailLevel.entries) {
                page(phone, listOf(busy, away.copy(failed = true), empty), level, collecting).use { assertEquals("$phone $level", emptySet<String>(), it.cutTextsOfThePage()) }
            }
        }
    }

    @Test
    fun theBirdSleepsWhenTheReadingIsOldAndNeverJudgesAValueThatIsNotThere() {
        val fresh = DayLine("9", "µg/m³", WhoStep.GUIDELINE)
        val nowMs = 10 * AWAKE_MS
        fun at(ageMs: Long) = LatestReading((nowMs - ageMs) / 1000, 9f, AirMetrics.PM25)
        assertEquals(PeacockExpression.HAPPY, cardBird(at(AWAKE_MS), fresh, nowMs))
        assertEquals(PeacockExpression.SLEEPING, cardBird(at(AWAKE_MS + 1000), fresh, nowMs))
        assertEquals(PeacockExpression.SLEEPING, cardBird(null, null, nowMs))
        assertEquals(PeacockExpression.CONFUSED, cardBird(at(0), null, nowMs))
        assertEquals(PeacockExpression.WELCOME, cardBird(at(0), DayLine("21", "°C", null), nowMs))
    }

    @Test
    fun simpleShowsNoNumberThatFailedItsCheck() {
        val bad = glance(reading(10).copy(flaggedRows = 90, flags = 1, cleanMean = null))
        fun spoken(level: DetailLevel) = page(phone, listOf(connected.copy(archive = bad)), level).use { it.card("Bedroom").spoken().joinToString() }
        assertFalse("9.0" in spoken(DetailLevel.SIMPLE))
        assertTrue("9.0" in spoken(DetailLevel.DETAILED))
    }
}
