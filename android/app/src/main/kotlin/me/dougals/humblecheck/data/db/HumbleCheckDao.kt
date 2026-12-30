package me.dougals.humblecheck.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow
import me.dougals.humblecheck.core.BookSource

@Dao
interface HumbleCheckDao {

  // --- Owned Books ---

  @Query("SELECT * FROM owned_books ORDER BY title COLLATE NOCASE ASC")
  fun observeAllBooks(): Flow<List<OwnedBookEntity>>

  @Query("SELECT * FROM owned_books ORDER BY title COLLATE NOCASE ASC")
  suspend fun getAllBooks(): List<OwnedBookEntity>

  @Query("SELECT * FROM owned_books WHERE source = :source")
  suspend fun getBooksBySource(source: String): List<OwnedBookEntity>

  @Query("SELECT * FROM owned_books WHERE id = :bookId")
  suspend fun getBook(bookId: Long): OwnedBookEntity?

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun insertBooks(books: List<OwnedBookEntity>)

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun insertBook(book: OwnedBookEntity): Long

  @Query("DELETE FROM owned_books WHERE source = :source")
  suspend fun deleteBooksBySource(source: String)

  @Query("DELETE FROM owned_books WHERE id = :bookId")
  suspend fun deleteBookById(bookId: Long)

  @Query("DELETE FROM owned_books WHERE id IN (:bookIds)")
  suspend fun deleteBooksByIds(bookIds: List<Long>)

  @Transaction
  suspend fun replaceCalibreSnapshot(books: List<OwnedBookEntity>) {
    deleteBooksBySource(BookSource.CALIBRE_SNAPSHOT.name)
    if (books.isNotEmpty()) {
      insertBooks(books)
    }
  }

  @Transaction
  suspend fun replaceHumbleAccountSnapshot(books: List<OwnedBookEntity>) {
    deleteBooksBySource(BookSource.HUMBLE_ACCOUNT.name)
    if (books.isNotEmpty()) {
      insertBooks(books)
    }
  }

  // --- Checked Bundles ---

  @Query("SELECT * FROM checked_bundles ORDER BY checkedAt DESC")
  fun observeCheckedBundles(): Flow<List<CheckedBundleEntity>>

  @Query("SELECT * FROM checked_bundles WHERE id = :bundleId")
  fun observeBundle(bundleId: Long): Flow<CheckedBundleEntity?>

  @Query("SELECT * FROM checked_bundles WHERE id = :bundleId")
  suspend fun getBundle(bundleId: Long): CheckedBundleEntity?

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun insertBundle(bundle: CheckedBundleEntity): Long

  @Query("UPDATE checked_bundles SET purchased = :purchased WHERE id = :bundleId")
  suspend fun updateBundlePurchased(bundleId: Long, purchased: Boolean)

  @Query("DELETE FROM checked_bundles WHERE id = :bundleId")
  suspend fun deleteBundle(bundleId: Long)

  // --- Bundle Items ---

  @Query("SELECT * FROM bundle_items WHERE bundleId = :bundleId ORDER BY title COLLATE NOCASE ASC")
  fun observeBundleItems(bundleId: Long): Flow<List<BundleItemEntity>>

  @Query("SELECT * FROM bundle_items WHERE bundleId = :bundleId ORDER BY title COLLATE NOCASE ASC")
  suspend fun getBundleItems(bundleId: Long): List<BundleItemEntity>

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun insertBundleItems(items: List<BundleItemEntity>)

  @Query("DELETE FROM bundle_items WHERE bundleId = :bundleId")
  suspend fun deleteBundleItems(bundleId: Long)

  @Query("UPDATE bundle_items SET verdict = :verdict WHERE id = :itemId")
  suspend fun updateItemVerdict(itemId: Long, verdict: String)

  @Query("UPDATE bundle_items SET bought = :bought WHERE id IN (:itemIds)")
  suspend fun updateItemsBought(itemIds: List<Long>, bought: Boolean)

  @Transaction
  suspend fun saveBundleWithItems(
    bundle: CheckedBundleEntity,
    items: List<BundleItemEntity>,
  ): Long {
    val id = insertBundle(bundle)
    insertBundleItems(items.map { it.copy(bundleId = id) })
    return id
  }

  @Transaction
  suspend fun replaceBundleItems(bundleId: Long, items: List<BundleItemEntity>) {
    deleteBundleItems(bundleId)
    insertBundleItems(items.map { it.copy(bundleId = bundleId) })
  }

  // --- Reading Statuses ---

  @Query("SELECT * FROM reading_statuses ORDER BY updatedAt DESC, title COLLATE NOCASE ASC")
  fun observeAllReadingStatuses(): Flow<List<ReadingStatusEntity>>

  @Query("SELECT * FROM reading_statuses ORDER BY updatedAt DESC, title COLLATE NOCASE ASC")
  suspend fun getAllReadingStatuses(): List<ReadingStatusEntity>

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertReadingStatus(entity: ReadingStatusEntity)

  @Query("DELETE FROM reading_statuses WHERE bookKey = :bookKey")
  suspend fun deleteReadingStatus(bookKey: String)

  @Query("DELETE FROM reading_statuses WHERE bookKey IN (:bookKeys)")
  suspend fun deleteReadingStatuses(bookKeys: List<String>)

  @Transaction
  suspend fun applyReadingStatusUpdate(
    deleteKeys: List<String>,
    upsert: ReadingStatusEntity?,
  ) {
    if (deleteKeys.isNotEmpty()) {
      deleteReadingStatuses(deleteKeys)
    }
    if (upsert != null) {
      upsertReadingStatus(upsert)
    }
  }
}
