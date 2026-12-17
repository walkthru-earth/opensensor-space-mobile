package space.opensensor.data.lan

import space.opensensor.data.protocol.LanProtocol
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LanServiceMatchTest {
    private val thing = "0f1e2d3c-4b5a-4978-8695-a4b3c2d1e0f0"
    private val other = "fixture"

    private fun txt(thash: String?) = buildMap {
        put(LanProtocol.TXT_PROTO, "3")
        put(LanProtocol.TXT_FW, "fw-placeholder")
        if (thash != null) put(LanProtocol.TXT_THASH, thash)
    }

    @Test
    fun aServiceMatchesTheKnownThingWhoseHashItCarries() {
        assertEquals(thing, LanServiceMatch.match(txt("7f346482"), listOf(other, thing)))
        assertEquals(other, LanServiceMatch.match(txt("bb8d19f2"), listOf(other, thing)))
    }

    @Test
    fun aHashNoKnownThingGivesMatchesNothing() {
        assertNull(LanServiceMatch.match(txt("00000000"), listOf(other, thing)))
        assertNull(LanServiceMatch.match(txt("7f346482"), emptyList()))
    }

    @Test
    fun aMissingEmptyOrMalformedHashIsSkipped() {
        val known = listOf(thing)
        assertNull(LanServiceMatch.match(txt(null), known))
        assertNull(LanServiceMatch.match(txt(""), known))
        assertNull(LanServiceMatch.match(txt("7F346482"), known))
        assertNull(LanServiceMatch.match(txt("7f34648"), known))
        assertNull(LanServiceMatch.match(txt("7f3464820"), known))
        assertNull(LanServiceMatch.match(txt("7f34648z"), known))
        assertNull(LanServiceMatch.thash(txt("7F346482")))
        assertNull(LanServiceMatch.matchHash(null, known))
    }

    @Test
    fun theOldThingAndDevKeysAreNotRead() {
        val legacy = mapOf(LanProtocol.TXT_PROTO to "3", "thing" to thing, "dev" to "000000000000")
        assertNull(LanServiceMatch.match(legacy, listOf(thing)))
    }

    @Test
    fun aWantedThingMatchesOnlyWhenNoOtherKnownThingGivesTheSameHash() {
        assertEquals(thing, LanServiceMatch.matchWanted("7f346482", knownThings = listOf(other), wanted = setOf(thing)))
        assertNull(LanServiceMatch.matchWanted("bb8d19f2", knownThings = listOf(other, thing), wanted = setOf(thing)))
        assertNull(LanServiceMatch.matchWanted(null, knownThings = listOf(thing), wanted = setOf(thing)))
    }

    @Test
    fun aBackgroundBrowseRefusesAHashThatAnUnwantedKnownThingAlsoGives() {
        // A real 32 bit thash collision, found by a birthday search. Matching against the wanted Thing
        // alone would accept it, the known set refuses it, as the foreground browse does.
        val wanted = "collide-132458"
        val twin = "collide-134967"
        assertEquals("6ac38bd3", LanProtocol.thingHash(wanted))
        assertEquals("6ac38bd3", LanProtocol.thingHash(twin))
        assertEquals(wanted, LanServiceMatch.matchHash("6ac38bd3", listOf(wanted)))
        assertNull(LanServiceMatch.matchWanted("6ac38bd3", knownThings = listOf(twin, wanted), wanted = setOf(wanted)))
    }

    @Test
    fun aThingListedTwiceStillMatchesOnce() {
        assertEquals(thing, LanServiceMatch.matchHash("7f346482", listOf(thing, thing, "")))
    }
}
