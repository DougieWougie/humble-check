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

  fun canonicalKey(title: String, editionNumber: Int?): String {
    val base = baseKey(title)
    return if (editionNumber != null) "$base|ed:$editionNumber" else base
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
    val base = baseKey(title)
    if (base.isEmpty()) return null
    val exactKey = canonicalKey(title, editionNumber)
    records.firstOrNull { it.bookKey == exactKey }?.let { return it }

    if (editionNumber != null) {
      records.firstOrNull { it.bookKey == base && it.editionNumber == null }?.let { return it }
    } else {
      val editionedMatches = records.filter { it.baseTitle == base && it.editionNumber != null }
      if (editionedMatches.size == 1) return editionedMatches.single()
    }
    return null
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
    val base = baseKey(item.title)
    if (base.isEmpty()) return null
    val ed = LibraryDeduplicator.extractEditionNumber(item.title, item.edition, item.itemKey)
    val exactKey = canonicalKey(item.title, ed)
    records.firstOrNull { it.bookKey == exactKey }?.let { return it }

    if (ed == null) {
      val editionedMatches = records.filter { it.baseTitle == base && it.editionNumber != null }
      if (editionedMatches.size == 1) return editionedMatches.single()
    }
    return null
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
        val base = baseKey(title)
        val exactKey = canonicalKey(title, editionNumber)
        existingRecords.firstOrNull { it.bookKey == exactKey }
          ?: if (editionNumber == null && base.isNotEmpty()) {
            val editionedMatches = existingRecords.filter { it.baseTitle == base && it.editionNumber != null }
            editionedMatches.singleOrNull()
          } else {
            null
          }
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
      val hit = unifiedByExactKey[record.bookKey]?.firstOrNull { it.primary.id !in claimedUnified }
      if (hit != null) {
        matchedByRecordKey[record.bookKey] = hit
        claimedUnified.add(hit.primary.id)
      }
    }

    // Second pass: unique compatible match where edition is missing on one side
    for (record in activeRecords) {
      if (matchedByRecordKey.containsKey(record.bookKey)) continue
      val candidates =
        unifiedByBase[record.baseTitle]
          .orEmpty()
          .filter { u ->
            u.primary.id !in claimedUnified &&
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
