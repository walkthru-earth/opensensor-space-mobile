@file:OptIn(ExperimentalWasmJsInterop::class)

package space.opensensor.net

/** Copies the first [length] bytes of this `Uint8Array` to [target] from [at], four per JavaScript call. */
internal fun JsAny.copyBytesInto(target: ByteArray, at: Int, length: Int) {
    val view = dataView(this)
    val words = length and 3.inv()
    var i = 0
    while (i < words) {
        val word = int32(view, i)
        target[at + i] = word.toByte()
        target[at + i + 1] = (word shr 8).toByte()
        target[at + i + 2] = (word shr 16).toByte()
        target[at + i + 3] = (word shr 24).toByte()
        i += 4
    }
    while (i < length) {
        target[at + i] = int8(view, i).toByte()
        i++
    }
}

private fun dataView(bytes: JsAny): JsAny = js("new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength)")

private fun int32(view: JsAny, at: Int): Int = js("view.getInt32(at, true)")

private fun int8(view: JsAny, at: Int): Int = js("view.getInt8(at)")
