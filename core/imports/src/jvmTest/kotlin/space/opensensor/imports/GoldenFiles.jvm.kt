package space.opensensor.imports

import java.io.File

actual fun goldenFile(path: String): ByteArray = File(System.getProperty("golden.root") ?: error("golden.root is not set"), path).readBytes()
