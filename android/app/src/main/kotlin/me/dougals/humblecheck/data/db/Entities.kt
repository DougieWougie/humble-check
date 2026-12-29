package me.dougals.humblecheck.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import me.dougals.humblecheck.core.BookFormats
import me.dougals.humblecheck.core.BookSource
import me.dougals.humblecheck.core.ItemVerdict
import me.dougals.humblecheck.core.MatchBucket
import me.dougals.humblecheck.core.OwnedBook
import me.dougals.humblecheck.core.ReadingRecord
import me.dougals.humblecheck.core.ReadingStatus

@Entity(
  tableName = "owned_books",
  indices = [Index("source"), Index("title")],
)
data class OwnedBookEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  val source: String,
  val externalId: String? = null,
  val title: String,
  val authorsJoined: String = "",
  val pubDate: String? = null,
  val bundleId: Long? = null,
  val bundleName: String? = null,
  val formatsJoined: String? = null,
  val addedAt: Long = System.currentTimeMillis(),
) {
  fun toDomain(): OwnedBook =
    OwnedBook(
      id = id,
      title = title,
      authors = authorsJoined.split(AUTHOR_SEP).map { it.trim() }.filter { it.isNotEmpty() },
      pubDate = pubDate,
      source = runCatching { BookSource.valueOf(source) }.getOrDefault(BookSource.CALIBRE_SNAPSHOT),
      externalId = externalId,
      bundleName = bundleName,
      formats = BookFormats.canonicalSort(formatsJoined.orEmpty().split(AUTHOR_SEP)),
    )

  companion object {
    const val AUTHOR_SEP = " | "

    fun joinAuthors(authors: List<String>): String =
      authors.map { it.trim() }.filter { it.isNotEmpty() }.joinToString(AUTHOR_SEP)

    fun joinFormats(formats: List<String>): String? =
      BookFormats.canonicalSort(formats).takeIf { it.isNotEmpty() }?.joinToString(AUTHOR_SEP)
  }
}

@Entity(tableName = "checked_bundles")
data class CheckedBundleEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  val url: String?,
  val name: String,
  val checkedAt: Long = System.currentTimeMillis(),
  val ebooksOnly: Boolean = true,
  val skippedJson: String = "{}",
  val warning: String? = null,
  val purchased: Boolean = false,
)

@Entity(
  tableName = "bundle_items",
  foreignKeys = [
    ForeignKey(
      entity = CheckedBundleEntity::class,
      parentColumns = ["id"],
      childColumns = ["bundleId"],
      onDelete = ForeignKey.CASCADE,
    )
  ],
  indices = [Index("bundleId")],
)
data class BundleItemEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  val bundleId: Long,
  val title: String,
  val itemKey: String? = null,
  val edition: String? = null,
  val authors: String? = null,
  val contentType: String? = null,
  val bucket: String = MatchBucket.NOT_IN_LIBRARY.name,
  val matchedBookIdsJson: String = "[]",
  val verdict: String = ItemVerdict.UNJUDGED.name,
  val bought: Boolean = false,
)

@Entity(
  tableName = "reading_statuses",
  indices = [Index("status"), Index("baseTitle")],
)
data class ReadingStatusEntity(
  @PrimaryKey val bookKey: String,
  val baseTitle: String,
  val title: String,
  val authorsJoined: String = "",
  val editionNumber: Int? = null,
  val status: String,
  val updatedAt: Long = System.currentTimeMillis(),
) {
  fun toDomain(): ReadingRecord =
    ReadingRecord(
      bookKey = bookKey,
      baseTitle = baseTitle,
      title = title,
      authors =
        authorsJoined
          .split(OwnedBookEntity.AUTHOR_SEP)
          .map { it.trim() }
          .filter { it.isNotEmpty() },
      editionNumber = editionNumber,
      status = runCatching { ReadingStatus.valueOf(status) }.getOrDefault(ReadingStatus.NONE),
      updatedAt = updatedAt,
    )

  companion object {
    fun fromDomain(record: ReadingRecord): ReadingStatusEntity =
      ReadingStatusEntity(
        bookKey = record.bookKey,
        baseTitle = record.baseTitle,
        title = record.title,
        authorsJoined = OwnedBookEntity.joinAuthors(record.authors),
        editionNumber = record.editionNumber,
        status = record.status.name,
        updatedAt = record.updatedAt,
      )
  }
}
