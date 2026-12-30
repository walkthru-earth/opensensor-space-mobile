package space.opensensor.usb

import space.opensensor.data.protocol.ProtocolError
import space.opensensor.data.sync.ArchiveCollector
import space.opensensor.data.sync.CollectionProgress
import space.opensensor.data.sync.CollectionSummary
import space.opensensor.data.sync.FileOutcome
import space.opensensor.data.sync.WholeRead
import space.opensensor.link.DisconnectCause
import space.opensensor.link.LinkClosedException

/** One finished collection over the cable. [damagedLines] files may be missing from this listing, a later run finds them. */
class SerialCollection(val identity: SerialIdentity, val summary: CollectionSummary, val damagedLines: Int)

/**
 * Copies the finished files of the sensor on a serial cable into the shared archive. It adds no rule
 * of its own. [ArchiveCollector] plans, checks, commits and records every file as it does for Bluetooth
 * and Wi-Fi, under the same (thing, name), so a file one link saved is never fetched over another.
 */
class SerialCollector(
    private val collector: ArchiveCollector,
    /** `ArchiveRecord.sourceDevice` of the copies, since the console does not say the hardware id. */
    private val sourceDevice: String = SOURCE,
) {
    /**
     * One run over an open [client]. It throws a busy [LinkClosedException] when this phone or browser
     * already collects the same Thing over another link.
     */
    suspend fun collect(
        client: SerialArchiveClient,
        onOutcome: (FileOutcome) -> Unit = {},
        onProgress: (CollectionProgress) -> Unit = {},
    ): SerialCollection {
        val identity = client.identify()
        val coordinator = collector.coordinator
        if (!coordinator.tryAdmit(identity.thing)) throw LinkClosedException(DisconnectCause.Busy)
        try {
            val listing = client.list()
            val summary = collector.collectWhole(identity.thing, sourceDevice, listing.files, onOutcome, onProgress) { entry, onFile ->
                // Asked for here and not left out of the listing, so the plan drops the files of another
                // Thing and the ones without a slot name first, whatever their size.
                if (entry.bytes in SerialLimits.SERVED_BYTES) {
                    client.get(entry.name, onFile)
                } else {
                    WholeRead.Refused("the file has a size the board cannot serve", ProtocolError.NOT_FINALIZED_PARQUET)
                }
            }
            return SerialCollection(identity, summary, listing.damagedLines)
        } finally {
            coordinator.release(identity.thing)
        }
    }

    companion object {
        const val SOURCE: String = "usb"
    }
}
