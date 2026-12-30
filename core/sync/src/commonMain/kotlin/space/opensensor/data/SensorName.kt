package space.opensensor.data

/**
 * Which name of a sensor is right for its hardware id (INFO `dev`). By the contract a board names itself in Bluetooth
 * adverts, in GAP and in mDNS with its prefix and the last four digits of `dev`, so a new `dev` changes the name. A phone
 * can hold the older one for long. A name of another form says nothing about the hardware id.
 */
object SensorName {
    private const val DIGITS = 4
    private val made = Regex("[A-Za-z0-9-]{1,7}[0-9A-Fa-f]{$DIGITS}")
    private val hardwareId = Regex("[0-9A-Fa-f]{12}")

    /** True when a board with the hardware id [device] gives itself [name]. */
    fun isOf(name: String?, device: String?): Boolean =
        name != null && device != null && made.matches(name) && hardwareId.matches(device) && name.endsWith(device.takeLast(DIGITS), ignoreCase = true)

    /**
     * The name to save when [device] was pinned in place of [previousDevice]. [held] is the one the phone holds for the
     * link. A [saved] name that the old id made gets the digits of the new one, so it is right without a scan.
     */
    fun afterReflash(saved: String?, held: String?, previousDevice: String?, device: String?): String? = when {
        saved == null -> held
        isOf(saved, device) || !made.matches(saved) -> saved
        isOf(held, device) -> held
        isOf(saved, previousDevice) && device != null -> saved.dropLast(DIGITS) + device.takeLast(DIGITS).lowercase()
        else -> saved
    }

    /**
     * The name to save on a connection with the hardware id saved before. [offered] can be one the phone holds from
     * before a reflash, so it does not replace the right [saved] one.
     */
    fun onConnect(saved: String?, offered: String?, device: String?): String? = when {
        offered.isNullOrBlank() -> saved
        isOf(saved, device) && made.matches(offered) && !isOf(offered, device) -> saved
        else -> offered
    }
}
