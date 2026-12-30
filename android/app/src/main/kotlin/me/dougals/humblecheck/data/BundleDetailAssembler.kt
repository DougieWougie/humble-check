package me.dougals.humblecheck.data

import java.util.Locale
import kotlinx.serialization.json.Json
import me.dougals.humblecheck.core.BookSource
import me.dougals.humblecheck.core.BundleItem
import me.dougals.humblecheck.core.BundleMatcher
import me.dougals.humblecheck.core.ItemVerdict
import me.dougals.humblecheck.core.ReadingStatus
import me.dougals.humblecheck.core.ReadingTracker
import me.dougals.humblecheck.data.db.BundleItemEntity
import me.dougals.humblecheck.data.db.CheckedBundleEntity
import me.dougals.humblecheck.data.db.OwnedBookEntity
import me.dougals.humblecheck.data.db.ReadingStatusEntity

internal fun BundleItemEntity.toBundleItem() =
  BundleItem(
    title = title,
    itemKey = itemKey,
    contentType = contentType,
    edition = edition,
    authors = authors,
  )

/**
 * Builds a saved bundle check against the library as it is now. Matches are never read from
 * storage, because a sync deletes and re-inserts books under new IDs.
 */
internal fun assembleBundleDetail(
  bundle: CheckedBundleEntity,
  itemEntities: List<BundleItemEntity>,
  bookEntities: List<OwnedBookEntity>,
  readingEntities: List<ReadingStatusEntity>,
): CheckedBundleDetail {
  // Buying from this bundle must not turn its own check into "already owned".
  val library =
    bookEntities
      .filterNot { it.source == BookSource.BUNDLE_PURCHASE.name && it.bundleId == bundle.id }
      .map { it.toDomain() }
  val records = readingEntities.map { it.toDomain() }
  // match() sorts by lower-cased title; sorting the same way first keeps the two lists aligned.
  val entities = itemEntities.sortedBy { it.title.lowercase(Locale.ROOT) }
  val matched =
    BundleMatcher.match(bundle.name, entities.map { it.toBundleItem() }, library, ebooksOnly = false)
      .items

  val uiItems =
    entities.zip(matched) { entity, match ->
      val verdict =
        runCatching { ItemVerdict.valueOf(entity.verdict) }.getOrDefault(ItemVerdict.UNJUDGED)
      BundleItemUiModel(
        entityId = entity.id,
        matched = match.copy(verdict = verdict),
        bought = entity.bought,
        readingStatus =
          ReadingTracker.resolveForBundleItem(match.item, records)?.status ?: ReadingStatus.NONE,
        matchedBookStatuses =
          match.matches.associate {
            it.book.id to
              (ReadingTracker.resolveForOwnedBook(it.book, records)?.status ?: ReadingStatus.NONE)
          },
      )
    }

  val skipped =
    runCatching { Json.decodeFromString<Map<String, Int>>(bundle.skippedJson) }
      .getOrDefault(emptyMap())
  return CheckedBundleDetail(
    bundle = bundle,
    items = uiItems,
    summary = BundleMatcher.summarize(uiItems.map { it.matched }, skipped),
  )
}
