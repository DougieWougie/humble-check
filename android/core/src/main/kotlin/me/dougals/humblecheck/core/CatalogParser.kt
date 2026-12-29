package me.dougals.humblecheck.core

import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

data class ImportedBookRecord(
  val externalId: String?,
  val title: String,
  val authors: List<String>,
  val pubDate: String?,
  val bundleName: String? = null,
  val formats: List<String> = emptyList(),
)

/**
 * Parses lightweight Calibre/book catalog snapshots from JSON or CSV.
 *
 * Supported JSON layouts:
 * - `calibredb list --fields title,authors,pubdate --for-machine` (top-level array)
 * - `{"books": [ ... ]}` (export-calibre-catalog.py format)
 *
 * Supported CSV layouts:
 * - Header row with `title` and optional `authors`/`author`, `pubdate`/`published`/`year`, `id`.
 */
object CatalogParser {
  private val json = Json { ignoreUnknownKeys = true; isLenient = true }

  fun parseJson(raw: String): List<ImportedBookRecord> {
    val root = json.parseToJsonElement(raw)
    val array =
      when (root) {
        is JsonArray -> root
        is JsonObject -> root["books"] as? JsonArray
          ?: throw IllegalArgumentException("JSON object does not contain a 'books' array.")
        else -> throw IllegalArgumentException("Expected a JSON array or {\"books\": [...]} object.")
      }

    return array.mapNotNull { el ->
      val obj = el as? JsonObject ?: return@mapNotNull null
      val title = obj.stringField("title")?.trim().orEmpty()
      if (title.isEmpty()) return@mapNotNull null

      val externalId = obj["id"]?.let { idEl ->
        (idEl as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
      }
      val authors = parseAuthorsElement(obj["authors"] ?: obj["author"])
      val pubDate =
        (obj.stringField("pubdate") ?: obj.stringField("pubDate") ?: obj.stringField("published"))
          ?.trim()
          ?.take(10)
          ?.takeIf { it.isNotEmpty() }
      val formats = parseFormatsElement(obj["formats"])

      ImportedBookRecord(
        externalId = externalId,
        title = title,
        authors = authors,
        pubDate = pubDate,
        formats = formats,
      )
    }
  }

  fun parseCsv(raw: String): List<ImportedBookRecord> {
    val rows = parseCsvRows(raw)
    if (rows.isEmpty()) return emptyList()

    val headers = rows.first().map { it.trim().trimStart('\uFEFF').lowercase(Locale.ROOT) }
    val titleIdx = headers.indexOfFirst { it == "title" || it == "book title" }
    if (titleIdx < 0) {
      throw IllegalArgumentException("CSV header must include a 'title' column.")
    }
    val authorsIdx = headers.indexOfFirst { it == "authors" || it == "author" }
    val pubDateIdx = headers.indexOfFirst {
      it == "pubdate" || it == "pub_date" || it == "published" || it == "year" || it == "year published"
    }
    val idIdx = headers.indexOfFirst { it == "id" || it == "book id" }
    val formatsIdx = headers.indexOfFirst { it == "formats" || it == "format" }

    return rows.drop(1).mapNotNull { row ->
      val title = row.getOrNull(titleIdx)?.trim().orEmpty()
      if (title.isEmpty()) return@mapNotNull null
      val authorsRaw = authorsIdx.takeIf { it >= 0 }?.let { row.getOrNull(it) }.orEmpty()
      val authors = splitAuthorsString(authorsRaw)
      val pubDate =
        pubDateIdx.takeIf { it >= 0 }?.let { row.getOrNull(it) }?.trim()?.take(10)?.takeIf { it.isNotEmpty() }
      val extId = idIdx.takeIf { it >= 0 }?.let { row.getOrNull(it) }?.trim()?.takeIf { it.isNotEmpty() }
      val formats =
        formatsIdx.takeIf { it >= 0 }?.let { row.getOrNull(it) }?.let { BookFormats.extractFromText(it) }.orEmpty()
      ImportedBookRecord(
        externalId = extId,
        title = title,
        authors = authors,
        pubDate = pubDate,
        formats = formats,
      )
    }
  }

  private fun parseFormatsElement(el: JsonElement?): List<String> =
    when (el) {
      is JsonArray ->
        BookFormats.canonicalSort(el.mapNotNull { (it as? JsonPrimitive)?.contentOrNull })
      is JsonPrimitive -> BookFormats.extractFromText(el.contentOrNull)
      else -> emptyList()
    }

  private fun parseAuthorsElement(el: JsonElement?): List<String> =
    when (el) {
      is JsonArray ->
        el.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }
      is JsonPrimitive -> splitAuthorsString(el.contentOrNull.orEmpty())
      else -> emptyList()
    }

  internal fun splitAuthorsString(raw: String): List<String> {
    if (raw.isBlank()) return emptyList()
    val delimiter =
      when {
        "&" in raw -> "&"
        ";" in raw -> ";"
        "|" in raw -> "|"
        else -> null
      }
    val parts = if (delimiter != null) raw.split(delimiter) else listOf(raw)
    return parts.map { it.trim() }.filter { it.isNotEmpty() }
  }

  private fun JsonObject.stringField(key: String): String? {
    val p = this[key] as? JsonPrimitive ?: return null
    return p.contentOrNull
  }

  private fun parseCsvRows(text: String): List<List<String>> {
    val rows = mutableListOf<List<String>>()
    var currentRow = mutableListOf<String>()
    val cell = StringBuilder()
    var inQuotes = false
    var i = 0
    while (i < text.length) {
      val c = text[i]
      if (inQuotes) {
        if (c == '"') {
          if (i + 1 < text.length && text[i + 1] == '"') {
            cell.append('"')
            i++
          } else {
            inQuotes = false
          }
        } else {
          cell.append(c)
        }
      } else {
        when (c) {
          '"' -> inQuotes = true
          ',' -> {
            currentRow.add(cell.toString())
            cell.setLength(0)
          }
          '\r' -> {
            if (i + 1 < text.length && text[i + 1] == '\n') i++
            currentRow.add(cell.toString())
            cell.setLength(0)
            if (currentRow.any { it.isNotBlank() }) rows.add(currentRow)
            currentRow = mutableListOf()
          }
          '\n' -> {
            currentRow.add(cell.toString())
            cell.setLength(0)
            if (currentRow.any { it.isNotBlank() }) rows.add(currentRow)
            currentRow = mutableListOf()
          }
          else -> cell.append(c)
        }
      }
      i++
    }
    if (cell.isNotEmpty() || currentRow.isNotEmpty()) {
      currentRow.add(cell.toString())
      if (currentRow.any { it.isNotBlank() }) rows.add(currentRow)
    }
    return rows
  }
}
