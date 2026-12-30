package me.dougals.humblecheck.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

data class HumbleOrderParseResult(
  val ordersScanned: Int,
  val ebooks: List<ImportedBookRecord>,
  val skippedNonEbooks: Int,
)

/** Parses the ebooks extracted from Humble's library page by the WebView sync. */
object HumbleOrdersParser {
  private val json = Json { ignoreUnknownKeys = true; isLenient = true }

  /** Parses `{"extractedBooks": [{"title":..., "machineName":..., "author":..., ...}]}`. */
  fun parseOrdersBatch(rawJson: String): HumbleOrderParseResult {
    val root = json.parseToJsonElement(rawJson) as? JsonObject
    val arr =
      root?.get("extractedBooks") as? JsonArray
        ?: throw IllegalArgumentException("Unrecognised Humble library data.")
    val ordersScanned =
      (root["ordersScanned"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: arr.size
    val skipped =
      (root["skippedNonEbooks"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0
    val books =
      arr.mapNotNull { el ->
        val obj = el as? JsonObject ?: return@mapNotNull null
        val title = obj.stringOrNull("title")?.trim().orEmpty()
        if (title.isEmpty() || title.equals("No Content", ignoreCase = true)) return@mapNotNull null
        val key = obj.stringOrNull("machineName")?.trim()?.takeIf { it.isNotEmpty() }
        if (key.equals("less_than_initial", ignoreCase = true)) return@mapNotNull null
        val edition = HumbleBundleParser.keyEdition(key)
        val rawDate = obj.stringOrNull("pubDate")?.trim().orEmpty()
        val created =
          when {
            rawDate.startsWith("\$D") -> rawDate.removePrefix("\$D").take(10)
            rawDate.startsWith("\$") -> null
            rawDate.isNotEmpty() -> rawDate.take(10)
            else -> null
          }
        val author =
          obj.stringOrNull("author")?.trim()?.takeIf { it.isNotEmpty() && !it.startsWith("\$") }
        val bundleName =
          obj.stringOrNull("bundleName")?.trim()?.takeIf { it.isNotEmpty() && !it.startsWith("\$") }
        val formats =
          when (val fmtEl = obj["formats"]) {
            is JsonArray ->
              BookFormats.canonicalSort(
                fmtEl.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
              )
            is JsonPrimitive -> BookFormats.extractFromText(fmtEl.contentOrNull)
            else -> emptyList()
          }
        ImportedBookRecord(
          externalId = key ?: title,
          title = title,
          authors = if (author != null) listOf(author) else emptyList(),
          pubDate = listOfNotNull(edition, created).joinToString(" · ").ifBlank { null },
          bundleName = bundleName,
          formats = formats,
        )
      }
    return HumbleOrderParseResult(
      ordersScanned = ordersScanned,
      ebooks = books,
      skippedNonEbooks = skipped,
    )
  }

  fun deduplicateEbooks(records: List<ImportedBookRecord>): List<ImportedBookRecord> {
    val seen = LinkedHashMap<String, ImportedBookRecord>()
    for (rec in records) {
      val cleanTitle = BookFormats.stripTrailingFormatTag(rec.title)
      val editionPart =
        LibraryDeduplicator.extractEditionNumber(cleanTitle, rec.pubDate, rec.externalId)?.toString().orEmpty()
      val key = "${TitleNormalizer.norm(cleanTitle)}|$editionPart"
      if (key.isEmpty()) continue
      val existing = seen[key]
      if (existing == null) {
        seen[key] =
          rec.copy(
            title = cleanTitle,
            formats = BookFormats.canonicalSort(rec.formats),
          )
      } else {
        val mergedFormats = BookFormats.canonicalSort(existing.formats + rec.formats)
        val mergedBundle =
          existing.bundleName?.takeIf { it.isNotBlank() } ?: rec.bundleName?.takeIf { it.isNotBlank() }
        val mergedAuthors = existing.authors.ifEmpty { rec.authors }
        val mergedPubDate = existing.pubDate?.takeIf { it.isNotBlank() } ?: rec.pubDate?.takeIf { it.isNotBlank() }
        val existingClean = existing.title == BookFormats.stripTrailingFormatTag(existing.title)
        val mergedTitle = if (existingClean) existing.title else cleanTitle
        seen[key] =
          existing.copy(
            title = mergedTitle,
            authors = mergedAuthors,
            pubDate = mergedPubDate,
            bundleName = mergedBundle,
            formats = mergedFormats,
          )
      }
    }
    return seen.values.toList()
  }

  /**
   * Normalises user-pasted cookie input: accepts either a raw `_simpleauth_sess`
   * token value or a full `Cookie:` header string.
   */
  fun normalizeCookieHeader(rawInput: String): String {
    val trimmed = rawInput.trim().removePrefix("Cookie:").removePrefix("cookie:").trim()
    if (trimmed.isEmpty()) return ""
    return if ("=" in trimmed) {
      trimmed
    } else {
      "_simpleauth_sess=$trimmed"
    }
  }

  private fun JsonObject.stringOrNull(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
}
