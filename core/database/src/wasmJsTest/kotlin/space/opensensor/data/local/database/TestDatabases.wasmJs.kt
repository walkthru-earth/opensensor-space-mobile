package space.opensensor.data.local.database

import androidx.room3.Room

private val driver = WebSqliteDriver(SqliteWorker())

actual fun inMemoryAppDatabase(): AppDatabase = AppDatabase.configured(Room.inMemoryDatabaseBuilder<AppDatabase>(), driver)
