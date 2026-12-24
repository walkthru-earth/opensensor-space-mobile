package space.opensensor.data.ble

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.withTimeoutOrNull
import space.opensensor.data.lan.LanAutoEnable
import space.opensensor.data.protocol.BoardSettings
import space.opensensor.data.protocol.ConfigChunkAccumulator
import space.opensensor.data.protocol.ConfigPatch
import space.opensensor.data.protocol.DeviceConfig
import space.opensensor.data.protocol.DeviceInfo
import space.opensensor.data.protocol.DeviceStatus
import space.opensensor.data.protocol.DisconnectEvent
import space.opensensor.data.protocol.Frame
import space.opensensor.data.protocol.ListCursor
import space.opensensor.data.protocol.LiveSample
import space.opensensor.data.protocol.Opcode
import space.opensensor.data.protocol.ProtocolError
import space.opensensor.data.protocol.Request
import space.opensensor.data.protocol.UploadStatus
import space.opensensor.data.protocol.UploadTarget
import space.opensensor.data.protocol.siteOf
import space.opensensor.data.sync.AdaptiveReadWindow
import space.opensensor.data.sync.ClockSyncAction
import space.opensensor.data.sync.SmartSyncPolicy
import space.opensensor.link.LinkLog
import space.opensensor.link.LinkSession
import space.opensensor.link.LinkState
import space.opensensor.link.LinkTimeoutException
import space.opensensor.link.RequestSpec
import space.opensensor.link.TransportLinkDriver
import space.opensensor.sync.nowEpochMs
import kotlin.math.abs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** The device answered a request with an `ERROR` frame. Subclasses type the v2 codes callers branch on. */
open class DeviceErrorException(val frame: Frame.Error) : Exception(frame.describe()) {
    val protocolError: ProtocolError? get() = frame.error

    companion object {
        /** Pick the typed subclass for an `ERROR` frame. */
        fun of(frame: Frame.Error): DeviceErrorException = when (frame.code) {
            ProtocolError.INVALID_CONFIG.code -> InvalidConfigException(frame)
            ProtocolError.NOT_ALLOWED_ON_LINK.code -> NotAllowedOnLinkException(frame)
            ProtocolError.AUTH_FAILED.code -> AuthFailedException(frame)
            ProtocolError.WIFI_UNAVAILABLE.code -> WifiUnavailableException(frame)
            ProtocolError.BUSY.code -> DeviceBusyException(frame)
            ProtocolError.NO_DESCRIPTOR.code -> NoDescriptorException(frame)
            else -> DeviceErrorException(frame)
        }
    }
}

/**
 * A `SET_CONFIG` carrying a secret (`wifi.psk`, `ble.pin` or an upload access key id, secret,
 * `sck_` key or SAS) was refused before it was written, because the
 * session runs on a pipe that may not carry secrets (plaintext LAN). Nothing was sent. The caller
 * offers the Bluetooth reconnect instead (#155).
 */
class SecretNeedsBluetoothException(val kind: TransportKind) : IllegalStateException("a secret config patch is sent over Bluetooth only, this link is ${kind.name}")

/** `ERROR` 17: the firmware carries no board template to serve. */
class NoDescriptorException(frame: Frame.Error) : DeviceErrorException(frame)

/** `ERROR` 12: one key was rejected and nothing changed; [key] names it. */
class InvalidConfigException(frame: Frame.Error) : DeviceErrorException(frame) {
    val key: String get() = frame.detail
}

/** `ERROR` 13: e.g. `GET_TOKEN` over LAN. */
class NotAllowedOnLinkException(frame: Frame.Error) : DeviceErrorException(frame)

/** `ERROR` 14: LAN handshake token rejected. */
class AuthFailedException(frame: Frame.Error) : DeviceErrorException(frame)

/** `ERROR` 15: the radio cannot scan right now. */
class WifiUnavailableException(frame: Frame.Error) : DeviceErrorException(frame)

/** `ERROR` 7: the sensor is busy and asks for a later try. Its detail names why, such as `queue-full`, `list`, `remount`, `preempted`, `count`, `mtu` or `ota-owner`. */
class DeviceBusyException(frame: Frame.Error) : DeviceErrorException(frame)

/** `GET_CONFIG` / `SET_CONFIG` answer: the parsed document plus the raw JSON for the debug view. */
data class ConfigSnapshot(val config: DeviceConfig, val rebootRequired: Boolean, val rawJson: String, val atEpochMs: Long) {
    /** Leaves out [rawJson], which can hold the passkey. [config] redacts its own secrets. */
    override fun toString(): String =
        "ConfigSnapshot(config=$config, rebootRequired=$rebootRequired, rawJson=<${rawJson.length} chars>, atEpochMs=$atEpochMs)"
}

/** `WIFI_SCAN` answer. */
data class WifiScanResult(val accessPoints: List<Frame.WifiAp>, val end: Frame.WifiScanEnd)

/**
 * `LOG_TAIL` answer. [complete] is false when the concatenated slices do not add up to
 * `LOG_END.returned`; the text is still shown (it is for humans), flagged as possibly missing a slice.
 */
data class LogTail(val text: String, val totalBytesSinceBoot: Long, val returned: Int, val receivedBytes: Int) {
    val complete: Boolean get() = returned == receivedBytes
}

/** A debug raw command named an opcode in [RawCommandPolicy.DENYLIST]; nothing was sent. */
class RawCommandRefusedException(val op: Int) : IllegalArgumentException("${Opcode.name(op)} is not sent from the raw command; use the Device screen, which asks for confirmation")

/** The device sent a reply that breaks the contract, for example a LIST whose count does not match. */
class ProtocolViolationException(message: String) : Exception(message)

/**
 * A `READ` window arrived incomplete: a `CHUNK` skipped ahead of the expected offset, or
 * `READ_END.next_offset` did not match the bytes received. The window's `READ_END` has been
 * consumed, so the caller may immediately re-issue `READ` from [receivedUpTo] — offsets are absolute
 * and file bytes are immutable, so the retry is idempotent. Seen 2026-09-17 on a OnePlus 7 Pro
 * (Android 16): 16–18 consecutive `CHUNK`s missing at the start of every window. Root cause was a
 * firmware frame of 514 bytes exceeding the 512-byte GATT attribute limit (Android discards such
 * notifications silently); fixed there, but a lossy link must still end in a re-read, not an abort.
 */
class WindowLostException(val receivedUpTo: Long, reason: String) : Exception(reason)

/**
 * The most a multi-frame reply may carry. A reply past a limit is a [ProtocolViolationException],
 * so a device cannot grow the phone's memory without bound. [listFiles] is about 28 years
 * of 15 minute files. [logBytes] is the `LOG_TAIL` contract maximum.
 */
data class ReplyLimits(val listFiles: Int = 1_000_000, val logBytes: Int = DeviceSession.LOG_RING_BYTES)

/**
 * The typed device API, a thin view over one [LinkSession]. The session owns the reply routing,
 * the drain of abandoned replies and any owed `CLOSE`, so any number of views on one session share
 * them. A view keeps only [latestStatus], the last status it asked for, so a view made per run starts
 * without one and asks again.
 *
 * [transport] supplies identity, connection state, the GATT reads and the push flows. It is
 * never read for replies. [frames] records raw
 * frames for Advanced, Debug, filled by the driver ([TransportLinkDriver]) with secrets redacted.
 */
class DeviceSession(
    val link: LinkSession,
    val transport: DeviceTransport,
    val frames: FrameRecorder = FrameRecorder(),
    private val limits: ReplyLimits = ReplyLimits(),
) {
    val address: String get() = transport.address
    val connectionState get() = transport.connectionState

    /** `payload_max = MTU − 3`. */
    val payloadMax: Int get() = transport.mtu - 3

    private var window: AdaptiveReadWindow? = null

    /**
     * The adaptive `READ` window of this link (#98), made on first use from the device's [maxRead],
     * the link kind and [payloadMax], and kept for every later file so a weak link stays small.
     */
    fun readWindow(maxRead: Int?): AdaptiveReadWindow {
        val fresh = AdaptiveReadWindow.of(transport.kind, payloadMax, maxRead)
        val held = window
        if (held != null && held.max == fresh.max && held.frame == fresh.frame) return held
        return fresh.also { window = it }
    }

    val status: Flow<DeviceStatus> = transport.statusNotifications.mapNotNull { raw ->
        runCatching { DeviceStatus.parse(raw.decodeToString()) }.getOrNull()
    }

    val live: Flow<LiveSample> = transport.liveNotifications.mapNotNull { raw ->
        runCatching { LiveSample.parse(raw.decodeToString()) }.getOrNull()
    }

    /** The raw `status` JSON text as it arrives, for the debug view (pretty-printed there). */
    val statusJson: Flow<String> = transport.statusNotifications.map { it.decodeToString() }

    suspend fun readInfo(): DeviceInfo = DeviceInfo.parse(transport.readInfo().decodeToString())
    suspend fun readStatus(): DeviceStatus = DeviceStatus.parse(transport.readStatus().decodeToString())
    suspend fun readLive(): LiveSample = LiveSample.parse(transport.readLive().decodeToString())

    /**
     * `LIST` → `FILE` × n, then `LIST_END`. An incomplete listing is never a successful snapshot.
     * The count is checked after `LIST_END` was consumed, so a wrong count leaves the link ready.
     */
    suspend fun list(): Pair<List<Frame.File>, Frame.ListEnd> {
        val files = ArrayList<Frame.File>()
        val end = request(Request.List) { frame ->
            when (frame) {
                is Frame.File -> {
                    files.addListed(frame, "LIST")
                    null
                }
                is Frame.ListEnd -> frame
                else -> throw unexpected("LIST", frame)
            }
        }
        if (files.size.toLong() != end.count) throw ProtocolViolationException("LIST count ${end.count} differs from ${files.size} FILE frames")
        return files to end
    }

    /**
     * `LIST_SINCE cursor` → `FILE` × n, then `LIST_SINCE_END`. Firmware without it answers `ERROR`
     * 11, thrown as [DeviceErrorException]. A walk that ends early throws, so the caller keeps its
     * previous cursor. The count is checked as for [list].
     */
    suspend fun listSince(cursor: ListCursor): Pair<List<Frame.File>, Frame.ListSinceEnd> {
        val files = ArrayList<Frame.File>()
        val end = request(Request.ListSince(cursor)) { frame ->
            when (frame) {
                is Frame.File -> {
                    files.addListed(frame, "LIST_SINCE")
                    null
                }
                is Frame.ListSinceEnd -> frame
                else -> throw unexpected("LIST_SINCE", frame)
            }
        }
        if (files.size.toLong() != end.count) throw ProtocolViolationException("LIST_SINCE count ${end.count} differs from ${files.size} FILE frames")
        return files to end
    }

    /**
     * `OPEN name` → `OPENED` or `ERROR`. The device computes the CRC-32 over the whole file before
     * answering, so the first frame may take up to [RequestSpec.SLOW_FIRST_FRAME].
     */
    suspend fun open(name: String): Frame.Opened = single(Request.Open(name), "OPEN")

    /**
     * `READ handle offset length` → `CHUNK` × n, then `READ_END`. Chunks are handed to [onChunk]
     * as they arrive, so a large file never has to sit in memory twice. A suspending [onChunk]
     * holds the reply, so the caller's next `READ` waits until it accepted this window.
     *
     * Continuity is checked against the absolute offsets the contract puts in every `CHUNK`. A
     * chunk that skips ahead, or a `READ_END.next_offset` that does not equal the bytes received,
     * means notifications were lost on the way to the phone. The rest of the window is consumed
     * and discarded until its `READ_END`, and only then is [WindowLostException] thrown. The caller
     * re-issues `READ` from [WindowLostException.receivedUpTo]. A `CHUNK` for another handle is a
     * [ProtocolViolationException]: that stream is malformed, not lossy. So is a `CHUNK` that ends
     * past `offset + length`, which [onChunk] never sees.
     */
    suspend fun read(
        handle: Int,
        offset: Long,
        length: Long,
        onChunk: suspend (Frame.Chunk) -> Unit,
    ): Frame.ReadEnd {
        var expected = offset
        var lost: String? = null
        var discarded = 0
        val windowEnd = offset + length
        val end = request(Request.Read(handle, offset, length)) { frame ->
            when (frame) {
                is Frame.Chunk -> {
                    if (frame.handle != handle) {
                        throw ProtocolViolationException("CHUNK for handle ${frame.handle}, expected $handle")
                    }
                    if (frame.offset + frame.payload.size > windowEnd) {
                        throw ProtocolViolationException("CHUNK ends at ${frame.offset + frame.payload.size}, past the READ window end $windowEnd")
                    }
                    when {
                        lost != null -> discarded++
                        frame.offset > expected -> {
                            lost = "gap in stream: expected offset $expected, got CHUNK at ${frame.offset}"
                            discarded++
                        }
                        else -> {
                            // In order, or a duplicate/overlap (identical bytes: the file is immutable).
                            onChunk(frame)
                            expected = maxOf(expected, frame.offset + frame.payload.size)
                        }
                    }
                    null
                }
                is Frame.ReadEnd -> frame
                else -> throw unexpected("READ", frame)
            }
        }
        lost?.let { throw WindowLostException(expected, "$it; $discarded later CHUNK(s) of the window discarded") }
        if (end.ok && end.nextOffset != expected) {
            throw WindowLostException(expected, "READ_END next_offset=${end.nextOffset} but $expected is where the received bytes end")
        }
        return end
    }

    /** `CLOSE handle` → `CLOSED`. */
    suspend fun close(handle: Int): Frame.Closed = single(Request.Close(handle), "CLOSE", oweCloseIfUnsent = handle)

    /**
     * Leave `CLOSE handle` to the link without waiting. Used when a transfer is cancelled or
     * failed, so Stop never waits behind the abandoned `READ` ([LinkSession.oweClose]).
     */
    fun oweClose(handle: Int) = link.oweClose(handle)

    /** `SET_TIME` → `TIME_SET` or `ERROR` 9. The acknowledged anchor also reconciles earlier boot rows. */
    suspend fun setTime(epochSeconds: Long, subsecondMicros: Int? = null): Frame.TimeSet =
        single(Request.SetTime(epochSeconds, subsecondMicros), "SET_TIME")

    /**
     * Automatic UTC anchor. Retry legacy seconds only when old firmware rejects the extension.
     * Null when the acknowledged `epoch_s` is more than [CLOCK_ECHO_TOLERANCE_S] from the second
     * sent. The contract echoes the request, so any other value is no clock evidence.
     */
    suspend fun synchronizeClock(nowMillis: () -> Long = ::nowEpochMs): Frame.TimeSet? {
        val millis = nowMillis()
        var sent = millis / 1000
        val ack = try {
            setTime(sent, ((millis % 1000) * 1000).toInt())
        } catch (e: DeviceErrorException) {
            if (e.protocolError != ProtocolError.MALFORMED_REQUEST) throw e
            sent = nowMillis() / 1000
            setTime(sent)
        }
        return ack.takeIf { abs(it.epochSeconds - sent) <= CLOCK_ECHO_TOLERANCE_S }
    }

    /**
     * Shared Android/iOS clock maintenance. Request fresh STATUS before deciding, rather than
     * treating reconnect or a new native byte pipe as a reason to cut the current archive window.
     * Null means the external clock is already usable; only a real TIME_SET is receipt evidence.
     * Legacy status has no age/drift fields, so a reported usable UTC anchor is retained.
     * [onDecided] runs once STATUS answered or timed out. Only [synchronizeClockOnce] calls this,
     * so every check takes the once per connection claim.
     */
    private suspend fun clockCheck(nowMillis: () -> Long, onDecided: () -> Unit): Frame.TimeSet? {
        val before = nowMillis()
        val elapsed = TimeSource.Monotonic.markNow()
        val snapshot = freshStatus()?.let { (status, pushed) ->
            // Native characteristic/LAN reads can return cached snapshots. Quality and
            // age still guide initialization/maintenance; cached UTC cannot measure drift.
            if (pushed) status else status.copy(utcEpochMillis = null)
        }
        onDecided()
        val delayMillis = elapsed.elapsedNow().inWholeMilliseconds.coerceAtLeast(0)
        val midpoint = before + delayMillis / 2
        val proto = (link.state.value as? LinkState.Ready)?.info?.proto
        val decision = SmartSyncPolicy.decide(snapshot, midpoint, (delayMillis + 1) / 2, proto)
        return if (decision.action == ClockSyncAction.SET_TIME) synchronizeClock(nowMillis) else null
    }

    /**
     * The automatic clock check, at most once per connection. A later call on the same link,
     * from a run or a screen, returns null without asking again, also when STATUS timed out, since
     * that is a decision to leave the clock alone. A sensor ERROR reply to `SET_TIME` is its answer
     * and keeps the claim too. A check that is cancelled, fails before STATUS answers, or sends
     * `SET_TIME` and gets no reply (a timeout or a transport error) gives the claim back, so the
     * next call runs it, the same way [enableLanOnce] retries.
     */
    suspend fun synchronizeClockOnce(nowMillis: () -> Long = ::nowEpochMs): Frame.TimeSet? {
        if (!link.claimOnce(CLOCK_CHECK)) return null
        var decided = false
        try {
            return clockCheck(nowMillis) { decided = true }
        } catch (e: CancellationException) {
            link.release(CLOCK_CHECK)
            throw e
        } catch (e: Exception) {
            // An ERROR reply is the sensor's answer, except BUSY, which asks for a later try.
            if (!decided || e !is DeviceErrorException || e is DeviceBusyException) link.release(CLOCK_CHECK)
            throw e
        }
    }

    /**
     * Turns Wi-Fi sync back on when the sensor reports it off, at most once per connection. Wi-Fi
     * sync is on for everyone, and only the Developer level may keep it off ([developer] true skips
     * this). Returns the new config when it sent `lan.on=1`, else null. A refusal from the sensor
     * keeps the claim. A cancelled, busy or unanswered request gives it back, so the next call retries.
     */
    suspend fun enableLanOnce(config: DeviceConfig?, developer: Boolean): ConfigSnapshot? {
        if (!LanAutoEnable.shouldEnable(config, developer) || !link.claimOnce(LAN_ENABLE)) return null
        try {
            return setConfig(ConfigPatch.build { lanOn(true) })
        } catch (e: CancellationException) {
            link.release(LAN_ENABLE)
            throw e
        } catch (e: Exception) {
            // An ERROR reply is the sensor's answer, except BUSY, which asks for a later try.
            if (e !is DeviceErrorException || e is DeviceBusyException) link.release(LAN_ENABLE)
            throw e
        }
    }

    /**
     * The newest Bluetooth event (link 0) of the sensor's disconnect ring, read with `GET_DIAG` at
     * most once per connection. BLE never sends `BYE`, so this is how the phone learns why its last
     * Bluetooth link dropped. Null when the ring holds no Bluetooth event or this link already
     * asked. Read only. A plain BUSY, a cancel or no reply gives the claim back. Any other ERROR
     * reply keeps it, including BUSY `"mtu"` from a link too narrow for the DIAG header.
     */
    suspend fun lastBleDropOnce(): DisconnectEvent? {
        if (!link.claimOnce(DIAG)) return null
        try {
            return single<Frame.Diag>(Request.GetDiag, "GET_DIAG").events.lastOrNull { it.link == BLE_LINK }
        } catch (e: CancellationException) {
            link.release(DIAG)
            throw e
        } catch (e: Exception) {
            val answered = e is DeviceErrorException && (e !is DeviceBusyException || e.frame.detail == MTU_DETAIL)
            if (!answered) link.release(DIAG)
            throw e
        }
    }

    /** `FLUSH` → `FLUSHED` or `ERROR` 10. Finalizes the RAM batch into a short file. */
    suspend fun flush(): Frame.Flushed = single(Request.Flush, "FLUSH")

    /** `STATUS` → a `status` notification only; no `response` frame is defined. */
    suspend fun requestStatus() = link.send(RequestSpec.of(Request.Status, link.kind))

    /** The last status [freshStatus] got on this session, null before one. */
    var latestStatus: DeviceStatus? = null
        private set

    /**
     * Asks for a `status` push and waits up to 5 s for it, else reads the cached characteristic.
     * True with a pushed snapshot. Null when neither answered.
     */
    suspend fun freshStatus(): Pair<DeviceStatus, Boolean>? = coroutineScope {
        val waiting = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeoutOrNull(STATUS_CLOCK_TIMEOUT_MS) { status.first() }
        }
        try {
            requestStatus()
            waiting.await()?.let { it to true } ?: try {
                readStatus() to false
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        } finally {
            waiting.cancel()
        }
    }?.also { latestStatus = it.first }

    // ------------------------------------------------------------------------ v2

    /** `GET_CONFIG` → `CONFIG`. */
    suspend fun getConfig(): ConfigSnapshot = config(Request.GetConfig, "GET_CONFIG")

    /**
     * The whole `GET_CONFIG` location page, its `location` and `thing` objects. Null on firmware
     * that refuses the page selector as a malformed request or an unknown opcode.
     */
    suspend fun getLocationPage(): space.opensensor.data.protocol.DeviceConfig? = try {
        config(Request.GetConfigPage(Request.GetConfigPage.LOCATION), "GET_CONFIG location").config
    } catch (e: DeviceErrorException) {
        if (e.protocolError == ProtocolError.MALFORMED_REQUEST || e.protocolError == ProtocolError.UNKNOWN_OPCODE) null else throw e
    }

    /**
     * The owner site from `GET_CONFIG` pages 5 and 6, merged ([siteOf]), or null when the board has
     * no site keys. Page 5 answering `ERROR` 1 (or an unknown opcode), or answering without an `owner`
     * object as legacy firmware that ignores the page byte does, means no site keys. That is never an
     * empty site. Once page 5 answered, page 6 must answer too: its `ERROR` is thrown and a page 6
     * without `owner` is a [ProtocolViolationException], never an empty description.
     */
    suspend fun getSite(): space.opensensor.model.ThingSite? {
        val main = try {
            config(Request.GetConfigPage(Request.GetConfigPage.SITE), "GET_CONFIG site").config
        } catch (e: DeviceErrorException) {
            if (e.protocolError == ProtocolError.MALFORMED_REQUEST || e.protocolError == ProtocolError.UNKNOWN_OPCODE) return null
            throw e
        }
        if (main.owner == null) return null
        val more = config(Request.GetConfigPage(Request.GetConfigPage.SITE_DESCRIPTION), "GET_CONFIG site description").config
        if (more.owner == null) throw ProtocolViolationException("GET_CONFIG page 6 has no owner object")
        return siteOf(main, more)
    }

    /**
     * `SET_CONFIG key=value…` → `CONFIG` (the new state) or `ERROR` 12 ([InvalidConfigException]
     * with the offending key; nothing changed). Values are validated by [ConfigPatch] before send.
     *
     * A patch that [ConfigPatch.carriesSecret] goes only over a link whose real driver
     * [TransportKind.carriesSecrets], else [SecretNeedsBluetoothException] and nothing is written.
     * The check reads [LinkSession.kind], the pipe the bytes would take, not [transport]'s label.
     */
    suspend fun setConfig(patch: ConfigPatch): ConfigSnapshot {
        require(!patch.isEmpty) { "empty config patch" }
        if (patch.carriesSecret && !link.kind.carriesSecrets) throw SecretNeedsBluetoothException(link.kind)
        return config(Request.SetConfig(patch), "SET_CONFIG")
    }

    /**
     * The board keys a template declares, from `GET_CONFIG` page
     * [Request.GetConfigPage.BOARD_SETTINGS], keyed by `SET_CONFIG` key. An `ERROR` is thrown, a
     * board that declares no key answers an empty object.
     */
    suspend fun getBoardSettings(): BoardSettings {
        val page = config(Request.GetConfigPage(Request.GetConfigPage.BOARD_SETTINGS), "GET_CONFIG board settings")
        return BoardSettings.parse(page.rawJson)
    }

    /**
     * The committed upload target, `GET_CONFIG` page 8 merged with pages 9, 10 and 12, or null when
     * the board shows no upload. Page 8 answering `ERROR` 1 `page` or an unknown opcode, or a page 8
     * without an `up` object, shows none, and pages 9 to 12 are not asked. `ERROR` 1 with any other detail
     * is thrown, as `json` comes from a board that has the page and could not write it. Null hides the
     * upload screen and is no proof that the board does not upload. A board answers `page` too while it
     * starts, or when it had no memory for the upload settings. Once page 8 answered, an `ERROR` from
     * pages 9, 10 or 12 is thrown.
     */
    suspend fun getUploadTarget(): UploadTarget? {
        val page8 = try {
            config(Request.GetConfigPage(Request.GetConfigPage.UPLOAD_TARGET), "GET_CONFIG upload target")
        } catch (e: DeviceErrorException) {
            if ((e.protocolError == ProtocolError.MALFORMED_REQUEST && e.frame.detail == PAGE_DETAIL) || e.protocolError == ProtocolError.UNKNOWN_OPCODE) return null
            throw e
        }
        if (!UploadTarget.offered(page8.rawJson)) return null
        val page9 = config(Request.GetConfigPage(Request.GetConfigPage.UPLOAD_ENDPOINT), "GET_CONFIG upload endpoint")
        val page10 = config(Request.GetConfigPage(Request.GetConfigPage.UPLOAD_PREFIX), "GET_CONFIG upload prefix")
        val page12 = config(Request.GetConfigPage(Request.GetConfigPage.UPLOAD_HOST), "GET_CONFIG upload host")
        return UploadTarget.parse(page8.rawJson, page9.rawJson, page10.rawJson, page12.rawJson)
    }

    /**
     * `gen` of `GET_CONFIG` page 8 alone, the count of target commits, or null when the page holds
     * none. An `ERROR` is thrown. An upload plan reads it before its first request and again after a
     * request got no answer, to learn whether its commit landed (#403).
     */
    suspend fun getUploadGen(): Long? =
        UploadTarget.parse(config(Request.GetConfigPage(Request.GetConfigPage.UPLOAD_TARGET), "GET_CONFIG upload target").rawJson).gen

    /** The uploader status and the last test result, `GET_CONFIG` page 11. An `ERROR` is thrown. */
    suspend fun getUploadStatus(): UploadStatus =
        UploadStatus.parse(config(Request.GetConfigPage(Request.GetConfigPage.UPLOAD_STATUS), "GET_CONFIG upload status").rawJson)

    /** One `CONFIG`, or `CONFIG_CHUNK` slices that end the reply once they add up. */
    private suspend fun config(request: Request, label: String): ConfigSnapshot {
        val accumulator = ConfigChunkAccumulator()
        val frame = request(request) { frame ->
            when (frame) {
                is Frame.Config -> frame
                is Frame.ConfigChunk -> try {
                    accumulator.add(frame)
                } catch (e: Exception) {
                    throw ProtocolViolationException("CONFIG_CHUNK invalid: ${e.message}")
                }
                else -> throw unexpected(label, frame)
            }
        }
        val parsed = try {
            DeviceConfig.parse(frame.json)
        } catch (e: Exception) {
            // The parser's own message can quote page 5 owner values, so only its type is kept.
            throw ProtocolViolationException("CONFIG JSON did not parse (${e::class.simpleName})")
        }
        return ConfigSnapshot(parsed, frame.rebootRequired, frame.json, nowEpochMs())
    }

    /**
     * `WIFI_SCAN` → `WIFI_AP` × n, then `WIFI_SCAN_END`. Takes 2–4 s on the device. `ERROR` 15 (or a
     * non-zero end status) surfaces as [WifiUnavailableException].
     */
    suspend fun wifiScan(): WifiScanResult {
        val aps = ArrayList<Frame.WifiAp>()
        val end = request(Request.WifiScan) { frame ->
            when (frame) {
                is Frame.WifiAp -> {
                    aps += frame
                    null
                }
                is Frame.WifiScanEnd -> frame
                else -> throw unexpected("WIFI_SCAN", frame)
            }
        }
        if (!end.ok) throw DeviceErrorException.of(Frame.Error(Opcode.WIFI_SCAN, end.status, "WIFI_SCAN_END status"))
        return WifiScanResult(aps, end)
    }

    /**
     * `REBOOT` → `REBOOTING delay_ms`; the device finalizes its RAM batch and restarts. The caller
     * should disconnect within `delayMs` and reconnect afterwards.
     */
    suspend fun reboot(): Frame.Rebooting = single(Request.Reboot, "REBOOT")

    /** `LOG_TAIL max_bytes` → `LOG` × n, then `LOG_END`. Text for humans, not an API. */
    suspend fun logTail(maxBytes: Int = LOG_RING_BYTES): LogTail {
        val slices = ArrayList<ByteArray>()
        var received = 0L
        val end = request(Request.LogTail(maxBytes.coerceIn(0, 0xFFFF))) { frame ->
            when (frame) {
                is Frame.Log -> {
                    received += frame.bytes.size
                    if (received > limits.logBytes) {
                        throw ProtocolViolationException("LOG_TAIL sent more than ${limits.logBytes} bytes")
                    }
                    // An empty slice adds nothing, so it is not kept and cannot grow the list.
                    if (frame.bytes.isNotEmpty()) slices += frame.bytes
                    null
                }
                is Frame.LogEnd -> frame
                else -> throw unexpected("LOG_TAIL", frame)
            }
        }
        val bytes = concat(slices)
        return LogTail(bytes.decodeToString(), end.total, end.returned, bytes.size)
    }

    /**
     * `GET_TOKEN` → `TOKEN port, token`. BLE only: over LAN the device answers `ERROR` 13
     * ([NotAllowedOnLinkException]). The token is a bearer secret — store it, never log it.
     */
    suspend fun getToken(): Frame.Token = single(Request.GetToken, "GET_TOKEN")

    /** One `GET_DESCRIPTOR` slice of the board template (#191). */
    suspend fun descriptorChunk(offset: Long, length: Int): Frame.DescriptorChunk =
        single(Request.GetDescriptor(offset, length), "GET_DESCRIPTOR")

    /**
     * The whole board template the firmware serves, reassembled by [DescriptorDownload]. Throws
     * without sending anything unless the link is open, which on BLE includes the bond. Throws
     * [NoDescriptorException] when the firmware has none. The caller verifies the bytes.
     */
    suspend fun downloadDescriptor(): ByteArray {
        val ready = link.state.value as? LinkState.Ready ?: throw IllegalStateException("GET_DESCRIPTOR needs an open link")
        return DescriptorDownload.fetch(DescriptorDownload.chunkLength(ready.info.payloadMax), ::descriptorChunk)
    }

    /**
     * Advanced → Debug "raw command": write arbitrary bytes and return the reply frames the link
     * routes to that opcode, through its terminal frame. An unknown opcode ends with the device's
     * `ERROR`. Without a terminal within [quiet] the frames so far are returned, and the link
     * drains the rest within its [space.opensensor.link.DrainBound] (with `ABORT` on proto 3).
     * Frames the link cannot decode are dropped there and never reach this list.
     */
    suspend fun rawCommand(request: ByteArray, quiet: Duration = RAW_QUIET): List<Pair<ByteArray, Frame?>> {
        require(request.isNotEmpty() && request.size <= RawCommandPolicy.MAX_BYTES) { "request must be 1..512 bytes" }
        // The data layer enforces the denylist itself, so a UI path that forgets its own guard
        // still cannot reboot the device or change its configuration without a confirmation.
        val op = request[0].toInt() and 0xFF
        if (RawCommandPolicy.isRefused(request)) throw RawCommandRefusedException(op)
        val got = ArrayList<Pair<ByteArray, Frame?>>()
        val spec = RequestSpec(op, request, firstFrameTimeout = quiet, interFrameTimeout = quiet, expectsResponse = op != Opcode.STATUS)
        try {
            if (!spec.expectsResponse) {
                link.send(spec)
                return got
            }
            link.exchangeRaw(spec) { raw, frame, terminal ->
                got += raw to frame
                if (terminal) Unit else null
            }
        } catch (_: LinkTimeoutException) {
            // Quiet: what arrived is the answer. The link drains the rest.
        } finally {
            frames.flush()
        }
        return got
    }

    /**
     * Run one request on the link. An `ERROR` routed to it ends the reply, and becomes the typed
     * [DeviceErrorException]. [onFrame] returns the result on the terminal frame, null before it.
     */
    private suspend fun <R : Any> request(request: Request, oweCloseIfUnsent: Int? = null, onFrame: suspend (Frame) -> R?): R = try {
        link.exchange(RequestSpec.of(request, link.kind), oweCloseIfUnsent) { frame, _ ->
            if (frame is Frame.Error) throw DeviceErrorException.of(frame)
            onFrame(frame)
        }
    } finally {
        frames.flush()
    }

    private suspend inline fun <reified F : Frame> single(request: Request, label: String, oweCloseIfUnsent: Int? = null): F =
        request(request, oweCloseIfUnsent) { frame -> frame as? F ?: throw unexpected(label, frame) }

    /** Keeps one `FILE` of a listing, or refuses a listing longer than [ReplyLimits.listFiles]. */
    private fun MutableList<Frame.File>.addListed(file: Frame.File, request: String) {
        if (size >= limits.listFiles) throw ProtocolViolationException("$request sent more than ${limits.listFiles} FILE frames")
        add(file)
    }

    private fun concat(slices: List<ByteArray>): ByteArray {
        val out = ByteArray(slices.sumOf { it.size })
        var at = 0
        for (slice in slices) {
            slice.copyInto(out, at)
            at += slice.size
        }
        return out
    }

    private fun unexpected(request: String, frame: Frame) =
        ProtocolViolationException("unexpected ${frame::class.simpleName} frame in response to $request")

    companion object {
        private const val STATUS_CLOCK_TIMEOUT_MS = 5_000L

        /** [LinkSession.claimOnce] keys of the automatic, once per connection device changes and reads. */
        private const val CLOCK_CHECK = "clock"
        private const val LAN_ENABLE = "lan.on"
        private const val DIAG = "diag"

        /** The `link` of a Bluetooth [DisconnectEvent]. */
        private const val BLE_LINK = 0

        /** The `ERROR` 7 detail of a link narrower than the 38-byte `DIAG` header. */
        private const val MTU_DETAIL = "mtu"

        /** The detail of `ERROR` 1 for a page the firmware does not know. */
        private const val PAGE_DETAIL = "page"

        /** The most a `LOG_TAIL` returns, the `max_bytes` u16 of the request. */
        const val LOG_RING_BYTES = 0xFFFF

        /** How far an acknowledged `TIME_SET.epoch_s` may be from the second sent. */
        const val CLOCK_ECHO_TOLERANCE_S = 2L

        /** How long a raw command waits for a first or next frame before it shows what came. */
        val RAW_QUIET: Duration = 1.5.seconds

        /**
         * A view over [transport] with its own unopened [LinkSession], run by a
         * [TransportLinkDriver]. Call [LinkSession.open] once the transport may connect. [info] stands in
         * for the `info` read on a transport that cannot read it. The link runs in [scope] until it
         * closes, and [LinkSession.close] disconnects the transport. [openTimeout] covers a Bluetooth
         * connect plus the bond, where the user types the PIN, so it outlasts the transport's own.
         */
        fun over(
            transport: DeviceTransport,
            scope: CoroutineScope,
            frames: FrameRecorder = FrameRecorder(),
            log: LinkLog = LinkLog.NONE,
            info: (suspend () -> DeviceInfo)? = null,
            openTimeout: Duration = OPEN_TIMEOUT,
        ): DeviceSession {
            val driver = TransportLinkDriver(transport, scope, frames, info)
            return DeviceSession(LinkSession(driver, scope, openTimeout = openTimeout, log = log), transport, frames)
        }

        /** Above a Bluetooth connect (30 s) plus a bond (120 s), so the transport's typed timeout wins. */
        val OPEN_TIMEOUT: Duration = 180.seconds
    }
}
