package me.dougals.humblecheck.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import me.dougals.humblecheck.core.BookSource
import me.dougals.humblecheck.core.ItemVerdict
import me.dougals.humblecheck.core.MatchBucket
import me.dougals.humblecheck.core.OwnedBook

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
    )

  companion object {
    const val AUTHOR_SEP = " | "

    fun joinAuthors(authors: List<String>): String =
      authors.map { it.trim() }.filter { it.isNotEmpty() }.joinToString(AUTHOR_SEP)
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
