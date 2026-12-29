package me.dougals.humblecheck.core

import java.util.Locale

/**
 * Groups owned books by Humble bundle name (case-insensitively) with per-bundle reading counts,
 * placing books without a bundle name into a trailing "Other / Not in a bundle" group.
 */
object BundleGrouper {

  const val OTHER_GROUP_KEY = "__other__"
  const val OTHER_GROUP_NAME = "Other / Not in a bundle"

  data class BookWithStatus(
    val book: LibraryDeduplicator.UnifiedBook,
    val readingStatus: ReadingStatus,
  )

  data class BundleGroup(
    val key: String,
    val name: String,
    val isOtherGroup: Boolean,
    val books: List<BookWithStatus>,
    val planToReadCount: Int,
    val readCount: Int,
  ) {
    val totalCount: Int
      get() = books.size
  }

  fun group(items: List<BookWithStatus>): List<BundleGroup> {
    if (items.isEmpty()) return emptyList()

    val namedBuckets = LinkedHashMap<String, Pair<String, MutableList<BookWithStatus>>>()
    val otherBucket = mutableListOf<BookWithStatus>()

    for (entry in items) {
      val rawName = entry.book.bundleName?.trim()?.takeIf { it.isNotEmpty() }
      if (rawName == null) {
        otherBucket.add(entry)
      } else {
        val key = rawName.lowercase(Locale.ROOT)
        val bucket = namedBuckets.getOrPut(key) { rawName to mutableListOf() }
        bucket.second.add(entry)
      }
    }

    val namedGroups =
      namedBuckets.entries
        .map { (key, pair) ->
          val sortedBooks = pair.second.sortedBy { it.book.primary.title.lowercase(Locale.ROOT) }
          BundleGroup(
            key = key,
            name = pair.first,
            isOtherGroup = false,
            books = sortedBooks,
            planToReadCount = sortedBooks.count { it.readingStatus == ReadingStatus.PLAN_TO_READ },
            readCount = sortedBooks.count { it.readingStatus == ReadingStatus.READ },
          )
        }
        .sortedBy { it.name.lowercase(Locale.ROOT) }

    if (otherBucket.isEmpty()) {
      return namedGroups
    }

    val sortedOther = otherBucket.sortedBy { it.book.primary.title.lowercase(Locale.ROOT) }
    val otherGroup =
      BundleGroup(
        key = OTHER_GROUP_KEY,
        name = OTHER_GROUP_NAME,
        isOtherGroup = true,
        books = sortedOther,
        planToReadCount = sortedOther.count { it.readingStatus == ReadingStatus.PLAN_TO_READ },
        readCount = sortedOther.count { it.readingStatus == ReadingStatus.READ },
      )
    return namedGroups + otherGroup
  }
}
