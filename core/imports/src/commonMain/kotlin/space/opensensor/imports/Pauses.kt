package space.opensensor.imports

import space.opensensor.storage.letThePageRun

/**
 * Lets the page of a browser run after every [VALUES] units of work, about ten milliseconds. One unit is one
 * decoded value. The count and not the clock decides, as in the file inspector, so a test sees the same steps on
 * every machine.
 */
internal class Pauses {
    private var done = 0L

    /** Call before a step of [work] units. */
    suspend fun before(work: Long) {
        if (done > 0 && done + work > VALUES) {
            letThePageRun()
            done = 0
        }
        done += work
    }

    companion object {
        private const val VALUES = 50_000L

        /** One entry of a zip or of a comparison. */
        const val ENTRY = 10L
    }
}
