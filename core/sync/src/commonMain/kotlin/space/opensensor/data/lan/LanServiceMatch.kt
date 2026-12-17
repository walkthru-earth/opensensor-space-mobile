package space.opensensor.data.lan

import space.opensensor.data.protocol.LanProtocol

/**
 * Picks the known Thing a resolved `_ossync._tcp` service belongs to, the same way on both phones.
 * The TXT record carries only `proto`, `thash` and `fw` (#172). The phone computes
 * [LanProtocol.thingHash] for each Thing it knows and compares it with the TXT `thash`. A match is
 * only a hint: HELLO after the token confirms the Thing and hardware ids ([LanHandshake.verify]).
 *
 * A service whose `thash` is missing, empty or not exactly eight lowercase hex digits matches
 * nothing. So does a `thash` that no known Thing gives, or that two known Things give.
 */
object LanServiceMatch {
    /** The TXT `thash` of [txt] when it is well formed, else null. */
    fun thash(txt: Map<String, String?>): String? = txt[LanProtocol.TXT_THASH]?.takeIf(LanProtocol::isThingHash)

    /** The one Thing of [knownThings] whose hash is the TXT `thash` of [txt], or null. */
    fun match(txt: Map<String, String?>, knownThings: Collection<String>): String? = matchHash(thash(txt), knownThings)

    /** The one Thing of [knownThings] whose hash is [thash], or null. Swift reads the TXT itself and calls this. */
    fun matchHash(thash: String?, knownThings: Collection<String>): String? {
        if (!LanProtocol.isThingHash(thash)) return null
        val matches = knownThings.filter { it.isNotEmpty() }.distinct().filter { LanProtocol.thingHash(it) == thash }
        return matches.singleOrNull()
    }

    /**
     * The Thing of [wanted] whose hash is [thash], matched against [knownThings] and [wanted] together, so
     * a background browse that looks for a few Things refuses the same ambiguous `thash` the foreground
     * browse over every known Thing refuses. Null when it matches nothing, two Things, or a Thing not wanted.
     */
    fun matchWanted(thash: String?, knownThings: Collection<String>, wanted: Collection<String>): String? =
        matchHash(thash, knownThings + wanted)?.takeIf { it in wanted }
}
