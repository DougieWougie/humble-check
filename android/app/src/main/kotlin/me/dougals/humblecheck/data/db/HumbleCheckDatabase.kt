package me.dougals.humblecheck.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
  entities = [
    OwnedBookEntity::class,
    CheckedBundleEntity::class,
    BundleItemEntity::class,
    ReadingStatusEntity::class,
  ],
  version = 4,
  exportSchema = false,
)
abstract class HumbleCheckDatabase : RoomDatabase() {
  abstract fun dao(): HumbleCheckDao

  companion object {
    val MIGRATION_1_2 =
      object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
          db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `reading_statuses` (
              `bookKey` TEXT NOT NULL,
              `baseTitle` TEXT NOT NULL,
              `title` TEXT NOT NULL,
              `authorsJoined` TEXT NOT NULL,
              `editionNumber` INTEGER,
              `status` TEXT NOT NULL,
              `updatedAt` INTEGER NOT NULL,
              PRIMARY KEY(`bookKey`)
            )
            """
              .trimIndent()
          )
          db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_reading_statuses_status` ON `reading_statuses` (`status`)"
          )
          db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_reading_statuses_baseTitle` ON `reading_statuses` (`baseTitle`)"
          )
        }
      }

    val MIGRATION_2_3 =
      object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
          db.execSQL("ALTER TABLE `owned_books` ADD COLUMN `bundleName` TEXT")
          db.execSQL(
            """
            UPDATE `owned_books`
            SET `bundleName` = (
              SELECT `name` FROM `checked_bundles`
              WHERE `checked_bundles`.`id` = `owned_books`.`bundleId`
            )
            WHERE `bundleId` IS NOT NULL AND `bundleName` IS NULL
            """
              .trimIndent()
          )
          db.execSQL(
            """
            UPDATE `owned_books`
            SET `bundleName` = `authorsJoined`
            WHERE `source` = 'HUMBLE_ACCOUNT' AND `bundleName` IS NULL AND `authorsJoined` != ''
            """
              .trimIndent()
          )
        }
      }

    val MIGRATION_3_4 =
      object : Migration(3, 4) {
        override fun migrate(db: SupportSQLiteDatabase) {
          db.execSQL("ALTER TABLE `owned_books` ADD COLUMN `formatsJoined` TEXT")
        }
      }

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
              .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
              .build()
              .also { instance = it }
        }
  }
}
