package space.opensensor.data.local.database

/** A fresh in-memory [AppDatabase] on the bundled driver, configured as the app configures it. */
expect fun inMemoryAppDatabase(): AppDatabase

/** The [AppDatabase] in the file at [path], configured as the app configures it. Missing parent directories are created. */
expect fun fileAppDatabase(path: String): AppDatabase

/** A new empty directory for one test. */
expect fun newTempDir(): String

/** The bytes of the file at [path]. */
expect fun fileBytes(path: String): ByteArray

/** Removes [dir] and everything below it. */
expect fun deleteTempDir(dir: String)

/** Replaces the file at [path] with [bytes]. */
expect fun writeFile(path: String, bytes: ByteArray)

/** The file at [path] in `src/commonTest/fixtures`. */
expect fun fixtureBytes(path: String): ByteArray
