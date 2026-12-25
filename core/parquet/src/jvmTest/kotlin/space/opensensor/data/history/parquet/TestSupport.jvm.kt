package space.opensensor.data.history.parquet

import java.io.File

private object Fixtures

actual fun fixtureBytes(path: String): ByteArray =
    checkNotNull(Fixtures::class.java.classLoader?.getResourceAsStream(path)) { "missing test resource $path" }.use { it.readBytes() }

actual fun saveSample(dir: String, name: String, bytes: ByteArray) {
    File("build/$dir").apply { mkdirs() }.resolve(name).writeBytes(bytes)
}

actual fun tempLocalFile(name: String, bytes: ByteArray): LocalFile =
    File.createTempFile(name, ".bin").apply { deleteOnExit() }.also { it.writeBytes(bytes) }

actual fun writeLocalFile(file: LocalFile, bytes: ByteArray) = file.writeBytes(bytes)
