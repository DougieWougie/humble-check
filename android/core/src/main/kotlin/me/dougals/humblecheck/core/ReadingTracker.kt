package me.dougals.humblecheck.core

import java.util.Locale

/**
 * Sync-resilient reading status matching across owned books (Calibre, Humble, Purchased, Manual)
 * and checked Humble Bundle items, preserving distinct editions when known.
 */
object ReadingTracker {

  data class TrackedBookItem(
    val record: ReadingRecord,
    val ownedBook: LibraryDeduplicator.UnifiedBook?,
  ) {
    val title: String
      get() = ownedBook?.primary?.title ?: record.title

    val authors: List<String>
      get() = ownedBook?.primary?.authors?.takeIf { it.isNotEmpty() } ?: record.authors

    val pubDate: String?
      get() = ownedBook?.primary?.pubDate

    val sources: Set<BookSource>
      get() = ownedBook?.sources.orEmpty()

    val isOwned: Boolean
      get() = ownedBook != null

    val isHumble: Boolean
      get() = BookSource.HUMBLE_ACCOUNT in sources || BookSource.BUNDLE_PURCHASE in sources
  }

  data class StatusUpdatePlan(
    val deleteKeys: List<String>,
    val upsertRecord: ReadingRecord?,
  )

  fun baseKey(title: String): String =
    TitleNormalizer.base(title).ifEmpty { title.trim().lowercase(Locale.ROOT) }

  private fun titleKey(title: String): String =
    TitleNormalizer.norm(title).ifEmpty { title.trim().lowercase(Locale.ROOT) }

  fun canonicalKey(title: String, editionNumber: Int?): String {
    val key = titleKey(title)
    return if (editionNumber != null) "$key|ed:$editionNumber" else key
  }

  /**
   * Records for this work. Matching is on the stored title rather than the stored key, so records
   * written under older key formats still resolve.
   */
  private fun recordsFor(title: String, records: Collection<ReadingRecord>): List<ReadingRecord> {
    val key = titleKey(title)
    val exact = records.filter { titleKey(it.title) == key }
    if (exact.isNotEmpty()) return exact
    val related = records.filter { TitleNormalizer.sameWork(it.title, title) }
    return if (related.distinctBy { titleKey(it.title) }.size == 1) related else emptyList()
  }

  fun canonicalKey(book: OwnedBook): String =
    canonicalKey(book.title, LibraryDeduplicator.extractEditionNumber(book))

  fun canonicalKey(book: LibraryDeduplicator.UnifiedBook): String =
    canonicalKey(book.primary.title, book.editionNumber)

  fun canonicalKey(item: BundleItem): String =
    canonicalKey(
      item.title,
      LibraryDeduplicator.extractEditionNumber(item.title, item.edition, item.itemKey),
    )

  fun resolveForOwnedBook(
    title: String,
    editionNumber: Int?,
    records: Collection<ReadingRecord>,
  ): ReadingRecord? {
    val candidates = recordsFor(title, records)
    return if (editionNumber != null) {
      candidates.firstOrNull { it.editionNumber == editionNumber }
        ?: candidates.firstOrNull { it.editionNumber == null }
    } else {
      candidates.firstOrNull { it.editionNumber == null } ?: candidates.singleOrNull()
    }
  }

  fun resolveForOwnedBook(
    book: OwnedBook,
    records: Collection<ReadingRecord>,
  ): ReadingRecord? =
    resolveForOwnedBook(
      title = book.title,
      editionNumber = LibraryDeduplicator.extractEditionNumber(book),
      records = records,
    )

  fun resolveForOwnedBook(
    book: LibraryDeduplicator.UnifiedBook,
    records: Collection<ReadingRecord>,
  ): ReadingRecord? =
    resolveForOwnedBook(
      title = book.primary.title,
      editionNumber = book.editionNumber,
      records = records,
    )

  fun resolveForBundleItem(
    item: BundleItem,
    records: Collection<ReadingRecord>,
  ): ReadingRecord? {
    val edition =
      LibraryDeduplicator.extractEditionNumber(item.title, item.edition, item.itemKey)
    return resolveExact(item.title, edition, records)
  }

  /** Like [resolveForOwnedBook], but a specific edition never inherits an editionless record. */
  private fun resolveExact(
    title: String,
    editionNumber: Int?,
    records: Collection<ReadingRecord>,
  ): ReadingRecord? {
    val candidates = recordsFor(title, records)
    return candidates.firstOrNull { it.editionNumber == editionNumber }
      ?: if (editionNumber == null) candidates.singleOrNull() else null
  }

  fun planStatusUpdate(
    title: String,
    authors: List<String>,
    editionNumber: Int?,
    newStatus: ReadingStatus,
    existingRecords: Collection<ReadingRecord>,
    isBundleItem: Boolean = false,
    nowMs: Long = System.currentTimeMillis(),
  ): StatusUpdatePlan {
    val matched =
      if (isBundleItem) {
        resolveExact(title, editionNumber, existingRecords)
      } else {
        resolveForOwnedBook(title, editionNumber, existingRecords)
      }

    if (newStatus == ReadingStatus.NONE) {
      return StatusUpdatePlan(
        deleteKeys = if (matched != null) listOf(matched.bookKey) else emptyList(),
        upsertRecord = null,
      )
    }

    val targetEdition = editionNumber ?: matched?.editionNumber
    val upgradeWildcard =
      matched != null && matched.editionNumber == null && editionNumber != null && !isBundleItem
    val targetKey =
      when {
        upgradeWildcard -> canonicalKey(title, editionNumber)
        matched != null -> matched.bookKey
        else -> canonicalKey(title, editionNumber)
      }
    val deleteKeys = if (upgradeWildcard) listOf(matched.bookKey) else emptyList()

    val record =
      ReadingRecord(
        bookKey = targetKey,
        baseTitle = baseKey(title),
        title = title.ifBlank { matched?.title.orEmpty() },
        authors = authors.ifEmpty { matched?.authors.orEmpty() },
        editionNumber = targetEdition,
        status = newStatus,
        updatedAt = nowMs,
      )
    return StatusUpdatePlan(deleteKeys = deleteKeys, upsertRecord = record)
  }

  fun buildReadingList(
    records: List<ReadingRecord>,
    ownedBooks: List<OwnedBook>,
  ): List<TrackedBookItem> {
    val activeRecords = records.filter { it.status != ReadingStatus.NONE }
    if (activeRecords.isEmpty()) return emptyList()

    val unified = LibraryDeduplicator.unifyForDisplay(ownedBooks)
    val unifiedByExactKey = HashMap<String, MutableList<LibraryDeduplicator.UnifiedBook>>()
    val unifiedByBase = HashMap<String, MutableList<LibraryDeduplicator.UnifiedBook>>()
    for (u in unified) {
      unifiedByExactKey.getOrPut(canonicalKey(u)) { mutableListOf() }.add(u)
      unifiedByBase.getOrPut(baseKey(u.primary.title)) { mutableListOf() }.add(u)
    }

    val claimedUnified = HashSet<Long>()
    val matchedByRecordKey = HashMap<String, LibraryDeduplicator.UnifiedBook>()

    // First pass: exact canonical key matches
    for (record in activeRecords) {
      val hit =
        unifiedByExactKey[canonicalKey(record.title, record.editionNumber)]?.firstOrNull {
          it.primary.id !in claimedUnified
        }
      if (hit != null) {
        matchedByRecordKey[record.bookKey] = hit
        claimedUnified.add(hit.primary.id)
      }
    }

    // Second pass: unique compatible match where edition is missing on one side
    for (record in activeRecords) {
      if (matchedByRecordKey.containsKey(record.bookKey)) continue
      val candidates =
        unifiedByBase[baseKey(record.title)]
          .orEmpty()
          .filter { u ->
            u.primary.id !in claimedUnified &&
              TitleNormalizer.sameWork(u.primary.title, record.title) &&
              (record.editionNumber == null || u.editionNumber == null)
          }
      if (candidates.size == 1) {
        val hit = candidates.single()
        matchedByRecordKey[record.bookKey] = hit
        claimedUnified.add(hit.primary.id)
      }
    }

    return activeRecords
      .map { record ->
        TrackedBookItem(
          record = record,
          ownedBook = matchedByRecordKey[record.bookKey],
        )
      }
      .sortedWith(
        compareByDescending<TrackedBookItem> { it.record.updatedAt }
          .thenBy { it.title.lowercase(Locale.ROOT) }
      )
  }
}
