package me.dougals.humblecheck.core

import java.util.Locale
import kotlin.math.roundToInt

/**
 * Matches parsed Humble Bundle items against a local owned-books catalog.
 *
 * A shared title is a CANDIDATE for ownership, never proof: only NOT_IN_LIBRARY
 * is a certainty without judging the edition.
 */
object BundleMatcher {

  fun match(
    bundleName: String,
    items: List<BundleItem>,
    library: List<OwnedBook>,
    ebooksOnly: Boolean = true,
  ): BundleCheckResult {
    val skipped = LinkedHashMap<String, Int>()
    val filteredItems =
      if (ebooksOnly && items.any { it.contentType != null }) {
        items.filter { item ->
          val t = item.contentType
          if (t == null || t.lowercase(Locale.ROOT) in HumbleBundleParser.EBOOK_PLATFORMS) {
            true
          } else {
            skipped[t] = (skipped[t] ?: 0) + 1
            false
          }
        }
      } else {
        items
      }

    val index = LinkedHashMap<String, MutableList<OwnedBook>>()
    val tokenSets = HashMap<Long, Set<String>>(library.size)
    for (book in library) {
      val b = TitleNormalizer.base(book.title)
      if (b.isNotEmpty()) {
        index.getOrPut(b) { mutableListOf() }.add(book)
        tokenSets[book.id] = b.split(' ').filterTo(LinkedHashSet()) { it.isNotEmpty() }
      } else {
        tokenSets[book.id] = emptySet()
      }
    }

    val matchedItems =
      filteredItems
        .sortedBy { it.title.lowercase(Locale.ROOT) }
        .map { item ->
          val k = TitleNormalizer.base(item.title)
          val exactHits = if (k.isNotEmpty()) index[k] else null
          if (!exactHits.isNullOrEmpty()) {
            val normItem = TitleNormalizer.norm(item.title)
            val dedupedHits = collapseSameEditionMatches(exactHits)
            MatchedBundleItem(
              item = item,
              bucket = MatchBucket.OWNED_CANDIDATE,
              matches =
                dedupedHits.map { book ->
                  MatchedBookInfo(
                    book = book,
                    titlesDiffer = normItem != TitleNormalizer.norm(book.title),
                  )
                },
            )
          } else {
            val toks = if (k.isNotEmpty()) k.split(' ').filterTo(LinkedHashSet()) { it.isNotEmpty() } else emptySet()
            val nearHits =
              if (toks.size >= 2) {
                library.filter { book ->
                  val ts = tokenSets[book.id].orEmpty()
                  ts.size >= 2 && (ts.containsAll(toks) || toks.containsAll(ts))
                }
              } else {
                emptyList()
              }
            if (nearHits.isNotEmpty()) {
              val normItem = TitleNormalizer.norm(item.title)
              val dedupedNear = collapseSameEditionMatches(nearHits)
              MatchedBundleItem(
                item = item,
                bucket = MatchBucket.NEAR,
                matches =
                  dedupedNear.map { book ->
                    MatchedBookInfo(
                      book = book,
                      titlesDiffer = normItem != TitleNormalizer.norm(book.title),
                    )
                  },
              )
            } else {
              MatchedBundleItem(
                item = item,
                bucket = MatchBucket.NOT_IN_LIBRARY,
                matches = emptyList(),
              )
            }
          }
        }

    return BundleCheckResult(
      bundleName = bundleName,
      items = matchedItems,
      skippedByType = skipped,
      summary = summarize(matchedItems, skipped),
    )
  }

  fun summarize(
    items: List<MatchedBundleItem>,
    skippedByType: Map<String, Int> = emptyMap(),
  ): BundleCheckSummary {
    val total = items.size
    val notInLibrary = items.count { it.bucket == MatchBucket.NOT_IN_LIBRARY }
    val ownedCandidates = items.count { it.bucket == MatchBucket.OWNED_CANDIDATE }
    val near = items.count { it.bucket == MatchBucket.NEAR }

    var confirmedNew = notInLibrary
    var confirmedOwned = 0
    var unjudged = 0

    for (entry in items) {
      if (entry.bucket == MatchBucket.NOT_IN_LIBRARY) continue
      when (entry.verdict) {
        ItemVerdict.OWNED -> confirmedOwned++
        ItemVerdict.NEWER_EDITION, ItemVerdict.DISTINCT -> confirmedNew++
        ItemVerdict.UNJUDGED -> unjudged++
      }
    }

    val floorPct = if (total == 0) 0 else (100.0 * confirmedNew / total).roundToInt()
    val ceilingPct = if (total == 0) 0 else (100.0 * (confirmedNew + unjudged) / total).roundToInt()

    return BundleCheckSummary(
      totalCompared = total,
      skippedByType = skippedByType,
      notInLibraryCount = notInLibrary,
      ownedCandidateCount = ownedCandidates,
      nearCount = near,
      confirmedNewCount = confirmedNew,
      confirmedOwnedCount = confirmedOwned,
      unjudgedCandidateCount = unjudged,
      floorNewPercent = floorPct,
      ceilingNewPercent = ceilingPct,
    )
  }

  /**
   * When multiple sources (e.g. Calibre + Humble) hold the exact same book & compatible edition,
   * keep only the highest-priority record (Calibre first) so candidate cards stay clean while
   * distinct editions are still shown side-by-side.
   */
  private fun collapseSameEditionMatches(books: List<OwnedBook>): List<OwnedBook> {
    if (books.size <= 1) return books
    return LibraryDeduplicator.unifyForDisplay(books).map { it.primary }
  }
}
