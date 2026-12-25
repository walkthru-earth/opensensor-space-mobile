package space.opensensor.usb

/**
 * One USB serial port as a byte stream. A platform adapter implements it, such as Web Serial in a
 * browser. The client reads from one coroutine and writes from another, one of each at a time.
 *
 * [settings][SerialSettings] say how to open it. An adapter never pulses DTR or RTS, and it never
 * logs what it carries, since a serial stream can hold a PIN or a Wi-Fi password.
 *
 * Every call suspends without blocking its thread and is cancellable, since the client bounds each
 * one in time and cancels it. The client gives up on a call that ignores that and goes on without it
 * ([SerialArchiveClient.use]). A call that blocks the thread cannot be bounded here. Every failure
 * is an [Exception], so a browser adapter wraps what a rejected promise throws.
 */
interface SerialPort {
    /** Opens the port. Throws when it is gone, refused or held by another program. */
    suspend fun open(settings: SerialSettings)

    /**
     * Waits for the next bytes, at least one. Returns null once the port has closed or the cable is
     * out, and may throw instead. It is only cancelled when the link ends.
     */
    suspend fun read(): ByteArray?

    /** Writes every byte of [bytes], or throws. */
    suspend fun write(bytes: ByteArray)

    /** Closes the port and ends a waiting [read]. Safe to call twice, and after an [open] that failed or was cancelled. */
    suspend fun close()
}

/**
 * How the console port is opened, 8 data bits, no parity, 1 stop bit and no flow control.
 *
 * [dataTerminalReady] and [requestToSend] are the states to hold while the port is open. Both stay
 * on. On the USB port of the ESP32-S3 (CoreS3, ePaper-3.97) RTS on with DTR off restarts the board,
 * and an operating system that opened the port with both on passes through that state when DTR is
 * cleared first. On a board with a USB to UART bridge (Waveshare V2, CrowPanel) both on is a rest
 * state too, but opening the port alone can restart it. See docs/transports.md.
 */
data class SerialSettings(
    val baudRate: Int,
    val dataTerminalReady: Boolean = true,
    val requestToSend: Boolean = true,
) {
    companion object {
        /** The console of every board, `CONFIG_ESP_CONSOLE_UART_BAUDRATE`. The ESP32-S3 USB port ignores the rate. */
        val CONSOLE: SerialSettings = SerialSettings(baudRate = 115_200)
    }
}
