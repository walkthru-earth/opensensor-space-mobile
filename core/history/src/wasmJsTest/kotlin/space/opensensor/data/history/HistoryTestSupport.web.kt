package space.opensensor.data.history

import space.opensensor.storage.AtomicFiles
import space.opensensor.storage.MemoryAtomicFiles
import space.opensensor.storage.MemoryFiles
import space.opensensor.storage.MemoryStorageTree
import space.opensensor.storage.StorageTree
import space.opensensor.webtest.webFixtureBytes

private var dirs = 0

actual fun rawFixtureBytes(path: String): ByteArray = webFixtureBytes(path)

actual fun newTestDir(prefix: String): String = "/tmp/$prefix-${dirs++}".also(MemoryFiles.shared::makeDirs)

actual fun deleteTestDir(path: String) = MemoryFiles.shared.delete(path)

actual fun platformAtomicFiles(tempDir: String): AtomicFiles = MemoryAtomicFiles(tempDir)

actual fun platformStorageTree(): StorageTree = MemoryStorageTree()

actual fun saveDerivedSample(name: String, bytes: ByteArray) = Unit
