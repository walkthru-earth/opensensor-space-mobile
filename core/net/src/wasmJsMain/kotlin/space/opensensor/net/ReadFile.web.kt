package space.opensensor.net

import space.opensensor.storage.MemoryFiles

internal actual fun readFileOrNull(path: String): ByteArray? = MemoryFiles.shared.read(path)
