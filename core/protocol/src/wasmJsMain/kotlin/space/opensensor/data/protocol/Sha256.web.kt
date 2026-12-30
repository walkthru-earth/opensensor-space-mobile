package space.opensensor.data.protocol

/** Browser SHA-256 through [PortableSha256]. */
actual class Sha256 actual constructor() {
    private val delegate = PortableSha256()

    actual fun update(bytes: ByteArray, offset: Int, length: Int) = delegate.update(bytes, offset, length)

    actual fun digest(): ByteArray = delegate.digest()
}
