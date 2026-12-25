package me.dougals.humblecheck.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
  entities = [
    OwnedBookEntity::class,
    CheckedBundleEntity::class,
    BundleItemEntity::class,
  ],
  version = 1,
  exportSchema = false,
)
abstract class HumbleCheckDatabase : RoomDatabase() {
  abstract fun dao(): HumbleCheckDao

  companion object {
    @Volatile private var instance: HumbleCheckDatabase? = null

    fun getInstance(context: Context): HumbleCheckDatabase =
      instance
        ?: synchronized(this) {
          instance
            ?: Room.databaseBuilder(
                context.applicationContext,
                HumbleCheckDatabase::class.java,
                "humble_check.db",
              )
              .build()
              .also { instance = it }
        }
  }
}
