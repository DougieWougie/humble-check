package me.dougals.humblecheck.core

import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray

data class HumbleOrderParseResult(
  val ordersScanned: Int,
  val ebooks: List<ImportedBookRecord>,
  val skippedNonEbooks: Int,
)

/**
 * Parses Humble Bundle's authenticated order API JSON responses:
 * - GET /api/v1/user/order -> [{"gamekey": "..."}, ...]
 * - GET /api/v1/orders?all_tpkds=true&gamekeys=... -> {"<gamekey>": { ... }, ...}
 */
object HumbleOrdersParser {
  private val json = Json { ignoreUnknownKeys = true; isLenient = true }

  private val NON_EBOOK_PLATFORMS =
    setOf("audio", "audiobook", "video", "music", "windows", "mac", "linux", "android", "asmjs")
  private val EBOOK_FORMAT_REGEX =
    Regex("""\b(ebook|epub|pdf|mobi|prc|azw3?|cbz|cbr|djvu|kindle|kobo)\b""", RegexOption.IGNORE_CASE)

  fun parseGamekeys(rawJson: String): List<String> {
    val arr = json.parseToJsonElement(rawJson).jsonArray
    return arr.mapNotNull { el ->
      val obj = el as? JsonObject ?: return@mapNotNull null
      obj.stringOrNull("gamekey")?.takeIf { it.isNotBlank() }
    }.distinct()
  }

  /**
   * Parses either legacy `/api/v1/orders` JSON OR generic extracted items JSON
   * (`{"extractedBooks": [{"title":..., "machineName":..., "authors":..., "pubDate":...}]}`).
   */
  fun parseOrdersBatch(rawJson: String): HumbleOrderParseResult {
    val root = json.parseToJsonElement(rawJson)

    // Direct extracted-books payload from the 2026 Next.js /home/library WebView sync
    if (root is JsonObject && root["extractedBooks"] is JsonArray) {
      val arr = root["extractedBooks"] as JsonArray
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

    val orderObjects: List<JsonObject> =
      when (root) {
        is JsonObject -> {
          // Could be either {"gamekey1": {...}, "gamekey2": {...}} or a single order object
          if (root.containsKey("subproducts") && root.containsKey("gamekey")) {
            listOf(root)
          } else {
            root.values.mapNotNull { it as? JsonObject }
          }
        }
        is JsonArray -> root.mapNotNull { it as? JsonObject }
        else -> emptyList()
      }

    val books = mutableListOf<ImportedBookRecord>()
    var skipped = 0

    for (order in orderObjects) {
      val gamekey = order.stringOrNull("gamekey").orEmpty()
      val productName =
        (order["product"] as? JsonObject)?.stringOrNull("human_name")?.trim()?.takeIf { it.isNotEmpty() }
      val createdDate = order.stringOrNull("created")?.trim()?.take(10)?.takeIf { it.isNotEmpty() }
      val subproducts = order["subproducts"] as? JsonArray ?: continue

      for (subEl in subproducts) {
        val sub = subEl as? JsonObject ?: continue
        val title = sub.stringOrNull("human_name")?.trim().orEmpty()
        if (title.isEmpty()) continue

        if (!isEbookSubproduct(sub)) {
          skipped++
          continue
        }

        val machineName = sub.stringOrNull("machine_name")?.trim()?.takeIf { it.isNotEmpty() }
        val edition = HumbleBundleParser.keyEdition(machineName)
        val payee = (sub["payee"] as? JsonObject)?.stringOrNull("human_name")?.trim()?.takeIf { it.isNotEmpty() }

        val pubInfo =
          listOfNotNull(edition, createdDate).joinToString(" · ").ifBlank { null }
        val formats = extractSubproductFormats(sub)

        books.add(
          ImportedBookRecord(
            externalId = machineName ?: "$gamekey:$title",
            title = title,
            authors = if (payee != null) listOf(payee) else emptyList(),
            pubDate = pubInfo,
            bundleName = productName,
            formats = formats,
          )
        )
      }
    }

    return HumbleOrderParseResult(
      ordersScanned = orderObjects.size,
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

  internal fun extractSubproductFormats(subproduct: JsonObject): List<String> {
    val downloads = subproduct["downloads"] as? JsonArray ?: return emptyList()
    val collected = mutableListOf<String>()
    for (dlEl in downloads) {
      val dl = dlEl as? JsonObject ?: continue
      val platform = dl.stringOrNull("platform")?.lowercase(Locale.ROOT).orEmpty()
      if (platform.isNotEmpty() && platform in NON_EBOOK_PLATFORMS) continue
      if (platform.isNotEmpty()) collected.add(platform)
      val structs = dl["download_struct"] as? JsonArray ?: continue
      for (stEl in structs) {
        val name = (stEl as? JsonObject)?.stringOrNull("name") ?: continue
        collected.add(name)
      }
    }
    return BookFormats.canonicalSort(collected)
  }

  internal fun isEbookSubproduct(subproduct: JsonObject): Boolean {
    val downloads = subproduct["downloads"] as? JsonArray ?: return false
    for (dlEl in downloads) {
      val dl = dlEl as? JsonObject ?: continue
      val platform = dl.stringOrNull("platform")?.lowercase(Locale.ROOT).orEmpty()
      if (platform in HumbleBundleParser.EBOOK_PLATFORMS || EBOOK_FORMAT_REGEX.containsMatchIn(platform)) {
        return true
      }
      if (platform.isNotEmpty() && platform in NON_EBOOK_PLATFORMS) {
        continue
      }
      // Fallback: check download_struct format names when platform is absent/generic (e.g. "other")
      val structs = dl["download_struct"] as? JsonArray ?: continue
      val hasEbookStruct =
        structs.any { stEl ->
          val name = (stEl as? JsonObject)?.stringOrNull("name").orEmpty()
          EBOOK_FORMAT_REGEX.containsMatchIn(name)
        }
      if (hasEbookStruct) return true
    }
    return false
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
