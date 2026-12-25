package space.opensensor.data.history.parquet

import space.opensensor.storage.MemoryFiles
import space.opensensor.webtest.webFixtureBytes

private var temps = 0

actual fun fixtureBytes(path: String): ByteArray = webFixtureBytes(path)

actual fun saveSample(dir: String, name: String, bytes: ByteArray) = Unit

actual fun tempLocalFile(name: String, bytes: ByteArray): LocalFile = LocalFile("/tmp/$name-${temps++}.bin").also { writeLocalFile(it, bytes) }

actual fun writeLocalFile(file: LocalFile, bytes: ByteArray) = MemoryFiles.shared.write(file.path, bytes)
