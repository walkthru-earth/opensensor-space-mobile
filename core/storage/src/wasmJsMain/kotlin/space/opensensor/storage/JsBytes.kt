@file:OptIn(ExperimentalWasmJsInterop::class)

package space.opensensor.storage

/** Copies the first [length] bytes of this `Uint8Array` to [target] from [at], four per JavaScript call. */
fun JsAny.copyBytesInto(target: ByteArray, at: Int, length: Int) {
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

/** A copy of these bytes as an `ArrayBuffer`, four per JavaScript call. */
internal fun ByteArray.toJsBuffer(): JsAny {
    val view = newView(size)
    val words = size and 3.inv()
    var i = 0
    while (i < words) {
        val word = (this[i].toInt() and 0xff) or ((this[i + 1].toInt() and 0xff) shl 8) or ((this[i + 2].toInt() and 0xff) shl 16) or (this[i + 3].toInt() shl 24)
        putInt32(view, i, word)
        i += 4
    }
    while (i < size) {
        putInt8(view, i, this[i].toInt())
        i++
    }
    return bufferOf(view)
}

private fun newView(length: Int): JsAny = js("new DataView(new ArrayBuffer(length))")

private fun putInt32(view: JsAny, at: Int, value: Int): Unit = js("view.setInt32(at, value, true)")

private fun putInt8(view: JsAny, at: Int, value: Int): Unit = js("view.setInt8(at, value)")

private fun bufferOf(view: JsAny): JsAny = js("view.buffer")
