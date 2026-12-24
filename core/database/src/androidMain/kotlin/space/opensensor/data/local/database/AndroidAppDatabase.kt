package space.opensensor.data.local.database

import android.content.Context
import android.util.Log
import androidx.room.Room
import space.opensensor.storage.DatabaseGate

/** The app's database file in the Android databases directory, the same `opensensor.db` every build used. */
fun openAppDatabase(context: Context): AppDatabase {
    val app = context.applicationContext
    return AppDatabase.configured(Room.databaseBuilder<AppDatabase>(app, app.getDatabasePath(AppDatabase.FILE_NAME).absolutePath))
}

/** The gate of the database [openAppDatabase] made. */
fun appDatabaseGate(context: Context, database: AppDatabase): DatabaseGate {
    val file = context.applicationContext.getDatabasePath(AppDatabase.FILE_NAME)
    return databaseGate(
        database,
        file.absolutePath,
        freeBytes = { context.applicationContext.filesDir.usableSpace },
        log = { Log.w("DatabaseGate", it) },
    )
}
