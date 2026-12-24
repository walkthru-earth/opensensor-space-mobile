package space.opensensor.data.local.database

import android.content.Context
import android.util.Log
import androidx.room.Room
import space.opensensor.archive.ArchiveLayout
import space.opensensor.storage.DatabaseGate
import java.io.File

/** The app's database file in the Android databases directory, the same `opensensor.db` every build used. */
fun openAppDatabase(context: Context): AppDatabase {
    val app = context.applicationContext
    return AppDatabase.configured(Room.databaseBuilder<AppDatabase>(app, app.getDatabasePath(AppDatabase.FILE_NAME).absolutePath))
}

/**
 * The gate of the database [openAppDatabase] made. Sensor files reach the archive only through an open
 * database, so an empty database file beside them is one that was lost.
 */
fun appDatabaseGate(context: Context, database: AppDatabase): DatabaseGate {
    val file = context.applicationContext.getDatabasePath(AppDatabase.FILE_NAME)
    return databaseGate(
        database,
        file.absolutePath,
        freeBytes = { context.applicationContext.filesDir.usableSpace },
        log = { Log.w("DatabaseGate", it) },
        emptied = { file.exists() && file.length() == 0L && File(context.applicationContext.filesDir, ArchiveLayout.ARCHIVE).list().orEmpty().isNotEmpty() },
    )
}
