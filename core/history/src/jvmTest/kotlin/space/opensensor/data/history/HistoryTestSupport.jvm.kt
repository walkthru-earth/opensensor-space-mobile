package space.opensensor.data.history

private object Fixtures

/** Reads the fixture from the classpath, where `testFixtures(project(":core:parquet"))` puts it. */
actual fun rawFixtureBytes(path: String): ByteArray =
    checkNotNull(Fixtures::class.java.classLoader?.getResourceAsStream(path)) { "missing test resource $path" }.use { it.readBytes() }

actual fun newTestDir(prefix: String): String = java.nio.file.Files.createTempDirectory(prefix).toFile().absolutePath

actual fun deleteTestDir(path: String) {
    java.io.File(path).deleteRecursively()
}

actual fun platformAtomicFiles(tempDir: String): space.opensensor.storage.AtomicFiles = space.opensensor.storage.JvmAtomicFiles(java.io.File(tempDir))

actual fun platformStorageTree(): space.opensensor.storage.StorageTree = space.opensensor.storage.JvmStorageTree()

actual fun saveDerivedSample(name: String, bytes: ByteArray) {
    java.io.File("build/parquet-samples").apply { mkdirs() }.resolve(name).writeBytes(bytes)
}
