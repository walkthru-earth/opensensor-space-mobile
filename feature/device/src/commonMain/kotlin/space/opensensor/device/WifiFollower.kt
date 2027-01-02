package space.opensensor.device

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import space.opensensor.data.WifiScanState
import space.opensensor.data.ble.ConfigSnapshot
import space.opensensor.data.protocol.WifiConfig
import space.opensensor.data.protocol.WifiState

/**
 * Keeps the Wi-Fi state of a sensor up to date while somebody looks at it. The board answers a save before it acts
 * on it, so the state in that answer is the one from before: off, failed, or connected to the former network. After
 * each save the config is read once more, and after a join [shown] stays `connecting` until that read came.
 *
 * While the board says `connecting` it is read every [QUICK_MS] for up to a minute. A join that still runs then says
 * so once. The board tries a failed join again every 30 s by itself, so the Wi-Fi page of setup, where Next waits for
 * the join, goes on reading every [SLOW_MS] until the sensor is connected ([watch]).
 *
 * Nothing is read while a person types a password ([typing]), as a read takes the button away for a moment. A try
 * the board starts by itself after a failed one stays a failure in [shown], so the page does not change its words every 30 s.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class WifiFollower(private val scope: CoroutineScope, private val source: DeviceConfigSource, tellStillJoining: () -> Unit) {
    private val _shown = MutableStateFlow<WifiState?>(null)

    /** What a person is told of the Wi-Fi. Null while the sensor was not read on this link. */
    val shown: StateFlow<WifiState?> = _shown.asStateFlow()

    private val joining = MutableStateFlow(false)
    private val watched = MutableStateFlow(false)
    private val typed = MutableStateFlow(false)
    private var job: Job? = null

    /** The network that [shown] is about. */
    private var network: String? = null

    private enum class Need { NONE, QUICK, SLOW }

    init {
        scope.launch {
            source.snapshot.map { it.config?.config?.wifi }.distinctUntilChanged().collect { wifi ->
                // The state of the former try is not the answer to a new one.
                if (!joining.value) show(wifi)
            }
        }
        scope.launch {
            combine(source.snapshot, joining, watched) { s, joining, watched ->
                val wifi = s.config?.config?.wifi
                when {
                    joining || !s.connection.isReady -> Need.NONE
                    wifi?.wifiState == WifiState.CONNECTING -> Need.QUICK
                    watched && wifi?.isOn == true && wifi.wifiState in setOf(WifiState.OFF, WifiState.FAILED) -> Need.SLOW
                    else -> Need.NONE
                }
            }.distinctUntilChanged().collectLatest { need ->
                if (need == Need.NONE) return@collectLatest
                if (need == Need.QUICK) {
                    repeat(QUICK_READS) {
                        delay(QUICK_MS)
                        // The reads wait behind the sheet and do not run out, as nothing else reads in Device settings.
                        typed.first { !it }
                        readIfFree()
                    }
                    delay(QUICK_MS)
                    if (_shown.value != WifiState.FAILED) tellStillJoining()
                }
                // Also a join that takes longer than the quick reads, once somebody watches it.
                while (true) {
                    delay(SLOW_MS)
                    if (watched.value) readIfFree()
                }
            }
        }
    }

    /** True while the Wi-Fi page of setup is on the screen. */
    fun watch(on: Boolean) {
        watched.value = on
    }

    /** True while the sheet for the password is open. */
    fun typing(on: Boolean) {
        typed.value = on
    }

    /** Called right before a save of Wi-Fi keys goes out. [join] when the sensor is to be on a network after it. */
    fun saving(join: Boolean) {
        val before = source.snapshot.value.config
        job?.cancel()
        joining.value = join
        if (join) _shown.value = WifiState.CONNECTING
        job = scope.launch {
            if (answered(before)) {
                for (read in 1..READ_TRIES) {
                    delay(QUICK_MS)
                    typed.first { !it }
                    if (readAgain()) break
                }
            }
            joining.value = false
            show(source.snapshot.value.config?.config?.wifi)
        }
    }

    /** The link is gone, and with it the answer. */
    fun drop() {
        job?.cancel()
        job = null
        joining.value = false
        network = null
        _shown.value = null
    }

    private fun show(wifi: WifiConfig?) {
        val told = wifi?.wifiState
        val again = told == WifiState.CONNECTING && _shown.value == WifiState.FAILED && wifi.ssid == network
        _shown.value = if (again) WifiState.FAILED else told
        network = wifi?.ssid
    }

    /** False when the save was refused, which ends without a new config. */
    private suspend fun answered(before: ConfigSnapshot?): Boolean {
        var ran = false
        val end = withTimeoutOrNull(ANSWER_MS) {
            source.snapshot.first { s ->
                if (s.busy) ran = true
                !s.busy && (ran || s.config !== before)
            }
        }
        return end != null && end.config !== before
    }

    private suspend fun readAgain(): Boolean {
        val before = source.snapshot.value.config
        return readIfFree() && withTimeoutOrNull(ANSWER_MS) { source.snapshot.first { it.config !== before } } != null
    }

    /** A read must not meet another command, which would tell the person that the link is busy. */
    private fun readIfFree(): Boolean {
        val s = source.snapshot.value
        if (typed.value || s.busy || s.wifiScan is WifiScanState.Scanning) return false
        source.refreshConfig()
        return true
    }

    companion object {
        const val QUICK_MS = 3_000L
        const val QUICK_READS = 20
        const val SLOW_MS = 10_000L

        /** The longest wait for the answer to a save or a read. */
        const val ANSWER_MS = 15_000L
        private const val READ_TRIES = 5
    }
}
