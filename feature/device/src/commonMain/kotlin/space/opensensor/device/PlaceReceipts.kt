package space.opensensor.device

import kotlinx.coroutines.CancellationException

/**
 * The encrypted store of the phone, one short text for each sensor. Android encrypts it with a key of the Keystore
 * that never leaves the phone, iOS keeps it in the Keychain of this device only. It is in no backup and goes to no
 * other phone. Each call throws when the store cannot be used, and [read] gives null only when there is no text.
 */
interface PlaceVault {
    suspend fun read(thing: String): String?
    suspend fun write(thing: String, text: String)
    suspend fun remove(thing: String)
}

/**
 * What this phone keeps of a try to get a place for one sensor. [sent] is set right before the key goes to the
 * board, with what page 11 said then, and tells the first file after it from older ones.
 */
data class PlaceTry(val receipt: PlaceReceipt, val sent: Sent? = null) {
    /** `last_ok` and the time of the last test. */
    data class Sent(val lastOk: Long?, val testAt: Long?)
}

/** The tries of this phone, over the [vault]. */
class PlaceReceipts(private val vault: PlaceVault, private val random: () -> ByteArray) {
    /** What the store said, [kept] null for no try. */
    class Found(val kept: PlaceTry?)

    /** Null when the store cannot be read. That is not the same as no try, as a second receipt gets no key for a day. */
    suspend fun find(thing: String): Found? = quietly { Found(vault.read(thing)?.let(::parse)) }

    /** The try of [thing], made now when there is none. It is in the store before this returns. Null when the store fails. */
    suspend fun findOrMake(thing: String): PlaceTry? {
        val found = find(thing) ?: return null
        return found.kept ?: quietly { PlaceTry(PlaceReceipt.of(random())).also { vault.write(thing, write(it)) } }
    }

    /** False when the store did not take it. */
    suspend fun keep(thing: String, kept: PlaceTry): Boolean = quietly { vault.write(thing, write(kept)) } != null

    /** The first file went up, or the person removed the sensor from the app. */
    suspend fun remove(thing: String): Boolean = quietly { vault.remove(thing) } != null

    /** An error of a store can hold what it was given, so none goes on. */
    private suspend fun <T : Any> quietly(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private fun write(kept: PlaceTry): String = listOfNotNull(FORM, kept.receipt.text, kept.sent?.let { "${it.lastOk ?: NONE} ${it.testAt ?: NONE}" }).joinToString(" ")

    /** Null for a text that no version of the app wrote. */
    private fun parse(text: String): PlaceTry? {
        val parts = text.split(' ')
        if (parts.size !in setOf(2, 4) || parts[0] != FORM) return null
        val receipt = PlaceReceipt.parse(parts[1]) ?: return null
        return PlaceTry(receipt, if (parts.size == 2) null else PlaceTry.Sent(parts[2].toLongOrNull(), parts[3].toLongOrNull()))
    }

    private companion object {
        const val FORM = "1"
        const val NONE = "-"
    }
}
