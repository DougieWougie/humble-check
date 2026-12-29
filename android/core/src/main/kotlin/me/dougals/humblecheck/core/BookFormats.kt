package me.dougals.humblecheck.core

import java.util.Locale

/**
 * Normalises, deduplicates, and canonically orders ebook format labels extracted from
 * Humble Bundle downloads, Calibre metadata/exports, file paths, or signed URLs.
 */
object BookFormats {

  val CANONICAL_ORDER =
    listOf("EPUB", "PDF", "MOBI", "AZW3", "AZW", "PRC", "CBZ", "CBR", "DJVU")

  private val ORDER_INDEX = CANONICAL_ORDER.withIndex().associate { (i, f) -> f to i }

  private val FORMAT_TOKEN_REGEX =
    Regex("""\b(epub|pdf|mobi|azw3|azw|prc|cbz|cbr|djvu)\b""", RegexOption.IGNORE_CASE)
  private val FORMAT_EXT_REGEX =
    Regex("""\.(epub|pdf|mobi|azw3|azw|prc|cbz|cbr|djvu)(?:\b|\?|#|$)""", RegexOption.IGNORE_CASE)
  private val TRAILING_FORMAT_PAREN_REGEX =
    Regex("""\s*\(\s*(?:(?:epub|pdf|mobi|azw3|azw|prc|cbz|cbr|djvu|hq|hd|drm-free|kindle|kobo)[\s,/|-]*)+\s*\)\s*$""", RegexOption.IGNORE_CASE)
  private val TRAILING_FORMAT_DASH_REGEX =
    Regex("""\s*[-–—]\s*(?:epub|pdf|mobi|azw3|azw|prc|cbz|cbr|djvu)\s*$""", RegexOption.IGNORE_CASE)

  fun extractFromText(raw: String?): List<String> {
    if (raw.isNullOrBlank()) return emptyList()
    val found = LinkedHashSet<String>()
    for (m in FORMAT_EXT_REGEX.findAll(raw)) {
      found.add(m.groupValues[1].uppercase(Locale.ROOT))
    }
    for (m in FORMAT_TOKEN_REGEX.findAll(raw)) {
      found.add(m.groupValues[1].uppercase(Locale.ROOT))
    }
    return canonicalSortNormalized(found)
  }

  fun canonicalSort(formats: Iterable<String>): List<String> {
    val found = LinkedHashSet<String>()
    for (entry in formats) {
      for (token in extractFromText(entry)) {
        found.add(token)
      }
    }
    return canonicalSortNormalized(found)
  }

  fun stripTrailingFormatTag(title: String): String {
    var cleaned = title.trim()
    var prev: String
    do {
      prev = cleaned
      cleaned = TRAILING_FORMAT_PAREN_REGEX.replace(cleaned, "").trim()
      cleaned = TRAILING_FORMAT_DASH_REGEX.replace(cleaned, "").trim()
    } while (cleaned != prev)
    return cleaned.ifEmpty { title.trim() }
  }

  private fun canonicalSortNormalized(found: Set<String>): List<String> =
    found.sortedWith(compareBy<String> { ORDER_INDEX[it] ?: Int.MAX_VALUE }.thenBy { it })
}
