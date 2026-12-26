package space.opensensor.data.local.database

import androidx.room3.Room

actual fun inMemoryAppDatabase(): AppDatabase = AppDatabase.configured(Room.inMemoryDatabaseBuilder<AppDatabase>())
