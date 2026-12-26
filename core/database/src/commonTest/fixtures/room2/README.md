# Database files written by Room 2

Every row is invented, no file comes from a phone. The only input is `Room2Rows`, constants in the code of the tests.
`Room2FilesTest` compares the rows with it and counts those of every table, so a row from anywhere else fails it.

| Folder | What it is |
| --- | --- |
| `closed/` | A new database with `Room2Rows.FIRST`, then a normal close |
| `stopped/` | The same file after `Room2Rows.SECOND`, copied while the app had it open. Those rows are only in `opensensor.db-wal` |

## How they were written

`Room2FixtureWriter`, a test on the JVM, wrote them on 2026-12-26 with the app code of commit `40de8d37`, which has Room
2.8.5, androidx.sqlite 2.6.2 and the bundled driver. The journal is WAL, as on a phone. The writer is not compiled here,
since it needs Room 2. To write such files again, in a clean checkout of `40de8d37`:

1. Copy `Room2Rows.kt` into `core/database/src/commonTest/kotlin/space/opensensor/data/local/database/`.
2. Save the code below as `Room2FixtureWriter.kt` in
   `core/database/src/androidHostTest/kotlin/space/opensensor/data/local/database/`.
3. Run `ROOM2_FIXTURE_OUT=/an/empty/folder ./gradlew :core:database:testAndroidHostTest --tests '*Room2FixtureWriter*'`.

```kotlin
package space.opensensor.data.local.database

import android.content.Context
import android.content.ContextWrapper
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

class Room2FixtureWriter {
    private class Paths : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
        override fun getDatabasePath(name: String): File = File(name)
    }

    /** With WAL, which Room 2 picks on every phone that is not a low memory one. */
    private fun open(file: File) = AppDatabase.configured(
        Room.databaseBuilder<AppDatabase>(Paths(), file.path).setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING),
    )

    @Test
    fun write() = runBlocking {
        val out = File(System.getenv("ROOM2_FIXTURE_OUT") ?: return@runBlocking)
        val work = File(newTempDir(), AppDatabase.FILE_NAME)
        val parts = listOf("", "-wal", "-shm")
        fun copy(to: String) = parts.map { File(work.path + it) }.filter { it.exists() }.forEach { it.copyTo(File(out, "$to/${it.name}"), overwrite = true) }

        open(work).run {
            Room2Rows.write(this, Room2Rows.FIRST)
            close()
        }
        copy("closed")
        open(work).run {
            Room2Rows.write(this, Room2Rows.SECOND)
            assertEquals(Room2Rows.expected(Room2Rows.FIRST, Room2Rows.SECOND), Room2Rows.read(this))
            copy("stopped")
            close()
        }
    }
}
```

Do not replace these files with ones of a newer Room.
