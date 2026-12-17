package space.opensensor.data

/**
 * The pure part of choosing a pipe for a connect (contract, "LAN transport"). LAN is tried only
 * when the device's thing is discovered on this network and a token is stored, else Bluetooth.
 * The caller looks the thing up in its discovery map and resolves the host; this decides the
 * rest from plain values, so both apps apply the same rule.
 */
object TransportSelector {
    /**
     * The port to try over LAN, or null when Bluetooth must be used. A missing or out-of-range
     * [advertisedPort] falls back to the port stored with the token. The TXT record carries no
     * hardware id (#172), so HELLO after the token is where the Thing and hardware ids are checked.
     */
    fun lanPort(hasLanToken: Boolean, advertisedPort: Int, knownPort: Int?): Int? {
        if (!hasLanToken) return null
        return advertisedPort.takeIf { it in 1..65535 } ?: knownPort
    }
}
