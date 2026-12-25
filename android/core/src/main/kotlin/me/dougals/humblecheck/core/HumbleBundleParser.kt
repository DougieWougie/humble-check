package me.dougals.humblecheck.core

import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class BundleParseException(message: String) : Exception(message)

/**
 * Parses Humble Bundle HTML pages (Next.js RSC flight payload + legacy webpack JSON)
 * and plain newline-delimited title lists.
 */
object HumbleBundleParser {
  private val json = Json { ignoreUnknownKeys = true; isLenient = true }

  private val NEXT_F_REGEX =
    Regex("""self\.__next_f\.push\((\[.*?])\)</script>""", setOf(RegexOption.DOT_MATCHES_ALL))
  private val WEBPACK_DATA_REGEX =
    Regex(
      """<script[^>]*id="webpack-bundle-page-data"[^>]*>(.*?)</script>""",
      setOf(RegexOption.DOT_MATCHES_ALL),
    )
  private val APP_JSON_SCRIPT_REGEX =
    Regex(
      """<script[^>]*type="application/json"[^>]*>(.*?)</script>""",
      setOf(RegexOption.DOT_MATCHES_ALL),
    )
  private val KEY_EDITION_REGEX = Regex("""(\d+)(?:st|nd|rd|th)?(?:edition|e)$""")

  fun parseHtml(html: String): ParsedBundle {
    parseNextJsItems(html)?.let { return it }
    parseLegacyItems(html)?.let { return it }
    throw BundleParseException(
      "No item data found in the page. Humble may have changed the page structure or blocked the fetch. " +
        "Use Paste Titles as a fallback."
    )
  }

  fun parseTitleList(text: String, bundleName: String = "Manual title list"): ParsedBundle {
    val items =
      text
        .lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") }
        .map { BundleItem(title = it) }
        .toList()
    if (items.isEmpty()) {
      throw BundleParseException("No titles found in the provided list.")
    }
    return ParsedBundle(name = bundleName, items = items)
  }

  internal fun extractNextFlight(html: String): String {
    val out = StringBuilder()
    for (match in NEXT_F_REGEX.findAll(html)) {
      val chunk = match.groupValues[1]
      val array = runCatching { json.parseToJsonElement(chunk).jsonArray }.getOrNull() ?: continue
      if (array.size > 1) {
        val flag = (array[0] as? JsonPrimitive)?.intOrNull
        val payload = array[1] as? JsonPrimitive
        if (flag == 1 && payload != null && payload.isString) {
          out.append(payload.content)
        }
      }
    }
    return out.toString()
  }

  internal fun keyEdition(key: String?): String? {
    if (key.isNullOrBlank()) return null
    val trimmed = key.trim()
    val parts = trimmed.split('_')
    val candidate =
      when {
        KEY_EDITION_REGEX.containsMatchIn(trimmed) -> trimmed
        parts.size > 2 -> parts.dropLast(2).joinToString("_")
        else -> parts.firstOrNull().orEmpty()
      }
    val m = KEY_EDITION_REGEX.find(candidate) ?: return null
    val n = m.groupValues[1].toIntOrNull() ?: return null
    val suffix =
      if (n % 100 in 10..20) {
        "th"
      } else {
        when (n % 10) {
          1 -> "st"
          2 -> "nd"
          3 -> "rd"
          else -> "th"
        }
      }
    return "$n$suffix edition"
  }

  internal val EBOOK_PLATFORMS =
    setOf("ebook", "epub", "pdf", "mobi", "prc", "azw", "azw3", "cbz", "cbr", "djvu", "kobo", "kindle")

  internal fun itemKind(obj: JsonObject): String? {
    val platforms = (obj["platforms"] as? JsonArray)?.mapNotNull {
      (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.lowercase(Locale.ROOT)
    } ?: emptyList()
    if (platforms.isEmpty()) return null
    return if (platforms.any { it in EBOOK_PLATFORMS }) "ebook" else platforms.first()
  }

  internal fun parseNextJsItems(html: String): ParsedBundle? {
    val flight = extractNextFlight(html)
    val marker = "\"bundlePage\":"
    val pos = flight.indexOf(marker)
    if (pos < 0) return null

    val objectSlice = extractJsonObject(flight, pos + marker.length) ?: return null
    val page = runCatching { json.parseToJsonElement(objectSlice).jsonObject }.getOrNull() ?: return null

    val seen = LinkedHashMap<String, JsonObject>()
    val tiers = page["tiers"] as? JsonArray ?: JsonArray(emptyList())
    for (tierEl in tiers) {
      val tierObj = tierEl as? JsonObject ?: continue
      val bundleItems = tierObj["bundleItems"] as? JsonArray ?: continue
      for (itemEl in bundleItems) {
        val itemObj = itemEl as? JsonObject ?: continue
        val title = itemObj.stringOrNull("title")?.takeIf { it.isNotBlank() } ?: continue
        val id = itemObj.stringOrNull("id")?.takeIf { it.isNotBlank() } ?: title
        seen.putIfAbsent(id, itemObj)
      }
    }
    if (seen.isEmpty()) return null

    val items =
      seen.values.map { itemObj ->
        val title = itemObj.stringOrNull("title").orEmpty()
        val key = itemObj.stringOrNull("key")
        val developers = (itemObj["developers"] as? JsonArray)?.mapNotNull { devEl ->
          (devEl as? JsonObject)?.stringOrNull("name")?.takeIf { it.isNotBlank() }
        }.orEmpty()
        BundleItem(
          title = title,
          itemKey = key,
          contentType = itemKind(itemObj),
          edition = keyEdition(key),
          authors = developers.joinToString(", ").ifBlank { null },
        )
      }

    val expected = (page["totalItems"] as? JsonPrimitive)?.intOrNull
    val warning =
      if (expected != null && expected != items.size) {
        "Page says $expected items, parsed ${items.size}"
      } else {
        null
      }

    return ParsedBundle(
      name = page.stringOrNull("title"),
      items = items,
      expectedTotalItems = expected,
      warning = warning,
    )
  }

  internal fun parseLegacyItems(html: String): ParsedBundle? {
    val primaryBlobs = WEBPACK_DATA_REGEX.findAll(html).map { it.groupValues[1] }.toList()
    val blobs =
      primaryBlobs.ifEmpty {
        APP_JSON_SCRIPT_REGEX.findAll(html)
          .map { it.groupValues[1] }
          .filter { "tier_item_data" in it }
          .toList()
      }
    for (blob in blobs) {
      val root = runCatching { json.parseToJsonElement(blob) }.getOrNull() ?: continue
      val tierItemData = findKey(root, "tier_item_data") as? JsonObject ?: continue
      val basicData = findKey(root, "basic_data") as? JsonObject
      val name = basicData?.stringOrNull("human_name")
      val out =
        tierItemData.values.mapNotNull { el ->
          val obj = el as? JsonObject ?: return@mapNotNull null
          val humanName = obj.stringOrNull("human_name")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
          BundleItem(
            title = humanName,
            contentType = obj.stringOrNull("item_content_type"),
          )
        }
      if (out.isNotEmpty()) {
        return ParsedBundle(name = name, items = out)
      }
    }
    return null
  }

  private fun findKey(element: JsonElement, key: String): JsonElement? {
    return when (element) {
      is JsonObject -> {
        element[key]?.let { return it }
        for (v in element.values) {
          findKey(v, key)?.let { return it }
        }
        null
      }
      is JsonArray -> {
        for (v in element) {
          findKey(v, key)?.let { return it }
        }
        null
      }
      else -> null
    }
  }

  internal fun extractJsonObject(source: String, startIndex: Int): String? {
    var i = startIndex
    while (i < source.length && source[i].isWhitespace()) i++
    if (i >= source.length || source[i] != '{') return null
    val begin = i
    var depth = 0
    var inString = false
    var escaped = false
    while (i < source.length) {
      val c = source[i]
      if (inString) {
        if (escaped) {
          escaped = false
        } else if (c == '\\') {
          escaped = true
        } else if (c == '"') {
          inString = false
        }
      } else {
        when (c) {
          '"' -> inString = true
          '{' -> depth++
          '}' -> {
            depth--
            if (depth == 0) {
              return source.substring(begin, i + 1)
            }
          }
        }
      }
      i++
    }
    return null
  }

  private fun JsonObject.stringOrNull(key: String): String? {
    val p = this[key] as? JsonPrimitive ?: return null
    return if (p.isString) p.content else null
  }
}
