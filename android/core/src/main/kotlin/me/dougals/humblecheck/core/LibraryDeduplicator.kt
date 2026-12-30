package me.dougals.humblecheck.core

/**
 * Deduplicates owned books across Calibre, Humble Bundle, Purchased overlay, and Manual sources
 * while preserving distinct editions (matching the core rule: a shared title is not proof of
 * identical edition).
 */
object LibraryDeduplicator {

  data class UnifiedBook(
    val primary: OwnedBook,
    val sources: Set<BookSource>,
    val allBookIds: List<Long>,
    val editionNumber: Int? = null,
    val bundleName: String? = null,
    val formats: List<String> = emptyList(),
  )

  data class DedupePlan(
    /** Book IDs from lower-priority sources (HUMBLE_ACCOUNT / BUNDLE_PURCHASE) safely superseded by Calibre/Humble. */
    val duplicateIdsToRemove: List<Long>,
    /** Count of overlapping titles whose editions appear to differ and are therefore kept. */
    val keptDifferentEditionCount: Int,
  )

  private val SOURCE_PRIORITY =
    mapOf(
      BookSource.CALIBRE_SNAPSHOT to 0,
      BookSource.HUMBLE_ACCOUNT to 1,
      BookSource.BUNDLE_PURCHASE to 2,
      BookSource.MANUAL to 3,
    )

  private val EDITION_NUM_REGEX = Regex("""\b(\d+)(?:st|nd|rd|th)\s+edition\b""", RegexOption.IGNORE_CASE)
  private val WORD_EDITION_MAP =
    mapOf(
      "first" to 1,
      "second" to 2,
      "third" to 3,
      "fourth" to 4,
      "fifth" to 5,
      "sixth" to 6,
      "seventh" to 7,
      "eighth" to 8,
      "ninth" to 9,
      "tenth" to 10,
    )
  private val WORD_EDITION_REGEX =
    Regex("""\b(first|second|third|fourth|fifth|sixth|seventh|eighth|ninth|tenth)\s+edition\b""", RegexOption.IGNORE_CASE)

  /**
   * Extracts an edition number if explicitly present in a title, edition/pubDate note, or externalId key.
   */
  fun extractEditionNumber(
    title: String,
    editionOrPubDate: String? = null,
    externalId: String? = null,
  ): Int? {
    for (text in listOfNotNull(title, editionOrPubDate)) {
      EDITION_NUM_REGEX.find(text)?.groupValues?.get(1)?.toIntOrNull()?.let { return it }
      WORD_EDITION_REGEX.find(text)?.groupValues?.get(1)?.lowercase()?.let { w ->
        WORD_EDITION_MAP[w]?.let { return it }
      }
    }
    HumbleBundleParser.keyEdition(externalId)?.let { ed ->
      EDITION_NUM_REGEX.find(ed)?.groupValues?.get(1)?.toIntOrNull()?.let { return it }
    }
    return null
  }

  /**
   * Extracts an edition number if explicitly present in a book's title, pubDate note, or externalId key.
   */
  fun extractEditionNumber(book: OwnedBook): Int? =
    extractEditionNumber(
      title = book.title,
      editionOrPubDate = book.pubDate,
      externalId = book.externalId,
    )

  /** Identifies one purchasable book+edition. */
  fun purchaseKey(title: String, edition: String?, externalId: String?): String {
    val norm = TitleNormalizer.norm(title)
    if (norm.isEmpty()) return ""
    return "$norm|${extractEditionNumber(title, edition, externalId) ?: ""}"
  }

  /**
   * Two records are considered the same book+edition if they share a non-empty base title
   * AND their known edition numbers do not conflict.
   */
  fun editionsCompatible(a: OwnedBook, b: OwnedBook): Boolean {
    val ea = extractEditionNumber(a)
    val eb = extractEditionNumber(b)
    return ea == null || eb == null || ea == eb
  }

  /**
   * Produces a deduplicated display list combining records from multiple sources that represent
   * the same book (preferring Calibre as primary since it carries full author & pubdate metadata).
   */
  fun unifyForDisplay(books: List<OwnedBook>): List<UnifiedBook> {
    val sorted =
      books.sortedWith(
        compareBy<OwnedBook> { SOURCE_PRIORITY[it.source] ?: 99 }
          .thenBy { it.title.lowercase() }
      )
    // Normalised full title -> one group per distinct edition.
    val byTitle = LinkedHashMap<String, MutableList<Group>>()
    for (book in sorted) {
      val key = TitleNormalizer.norm(book.title).ifEmpty { "id:${book.id}" }
      byTitle.getOrPut(key) { mutableListOf() }.addToEdition(extractEditionNumber(book), listOf(book))
    }

    // A title with its subtitle left off joins the subtitled one, but only if there is exactly one.
    val subtitledByBase = HashMap<String, MutableList<String>>()
    for ((key, editions) in byTitle) {
      val base = TitleNormalizer.base(editions.first().books.first().title)
      if (base.isNotEmpty() && key != base) subtitledByBase.getOrPut(base) { mutableListOf() }.add(key)
    }
    for ((base, subtitled) in subtitledByBase) {
      val bare = byTitle[base] ?: continue
      val target = byTitle.getValue(subtitled.singleOrNull() ?: continue)
      bare.forEach { target.addToEdition(it.edition, it.books) }
      byTitle.remove(base)
    }

    val groups =
      byTitle.values.flatten().map { group ->
        group.books.sortedBy { SOURCE_PRIORITY[it.source] ?: 99 }
      }

    return groups
      .map { list ->
        val primary = list.first()
        UnifiedBook(
          primary = primary,
          sources = list.mapTo(LinkedHashSet()) { it.source },
          allBookIds = list.map { it.id },
          editionNumber = list.firstNotNullOfOrNull { extractEditionNumber(it) },
          bundleName = list.firstNotNullOfOrNull { it.bundleName?.trim()?.takeIf { s -> s.isNotEmpty() } },
          formats = BookFormats.canonicalSort(list.flatMap { it.formats }),
        )
      }
      .sortedBy { it.primary.title.lowercase() }
  }

  private class Group(var edition: Int?, val books: MutableList<OwnedBook>)

  private fun MutableList<Group>.addToEdition(edition: Int?, books: List<OwnedBook>) {
    val group =
      firstOrNull { it.edition == edition }
        ?: firstOrNull { edition == null || it.edition == null }
        ?: Group(edition, mutableListOf()).also { add(it) }
    group.edition = group.edition ?: edition
    group.books.addAll(books)
  }

  /**
   * Computes which Purchased overlay rows can be safely deleted because Calibre or Humble Account
   * already owns the same title without an edition conflict.
   *
   * HUMBLE_ACCOUNT rows are intentionally preserved so bundle metadata and Humble source badges
   * remain intact; unifyForDisplay() and BundleMatcher already merge overlaps in memory.
   */
  fun buildDedupePlan(books: List<OwnedBook>): DedupePlan {
    val calibreByBase =
      books
        .filter { it.source == BookSource.CALIBRE_SNAPSHOT }
        .groupBy { TitleNormalizer.base(it.title) }
        .filterKeys { it.isNotEmpty() }

    val humbleByBase =
      books
        .filter { it.source == BookSource.HUMBLE_ACCOUNT }
        .groupBy { TitleNormalizer.base(it.title) }
        .filterKeys { it.isNotEmpty() }

    val toRemove = mutableListOf<Long>()
    var keptDiffEdition = 0

    for (book in books) {
      if (book.source != BookSource.BUNDLE_PURCHASE) continue
      val base = TitleNormalizer.base(book.title)
      if (base.isEmpty()) continue

      val syncedHits =
        (calibreByBase[base].orEmpty() + humbleByBase[base].orEmpty())
          .filter { TitleNormalizer.sameWork(it.title, book.title) }
      if (syncedHits.isNotEmpty()) {
        if (syncedHits.any { editionsCompatible(it, book) }) {
          toRemove.add(book.id)
        } else {
          keptDiffEdition++
        }
      }
    }

    return DedupePlan(
      duplicateIdsToRemove = toRemove,
      keptDifferentEditionCount = keptDiffEdition,
    )
  }

  /**
   * Returns Humble books whose base title is not present in Calibre (helpful to see
   * which Humble purchases have not been imported into Calibre yet).
   */
  fun humbleOnlyBooks(books: List<OwnedBook>): List<OwnedBook> {
    val calibreByBase =
      books
        .filter { it.source == BookSource.CALIBRE_SNAPSHOT }
        .groupBy { TitleNormalizer.base(it.title) }
    return books.filter { book ->
      book.source == BookSource.HUMBLE_ACCOUNT &&
        calibreByBase[TitleNormalizer.base(book.title)]
          .orEmpty()
          .none { TitleNormalizer.sameWork(it.title, book.title) }
    }
  }
}
