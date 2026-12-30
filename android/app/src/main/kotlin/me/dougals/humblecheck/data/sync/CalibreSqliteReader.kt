package me.dougals.humblecheck.data.sync

import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.io.InputStream
import me.dougals.humblecheck.core.BookFormats
import me.dougals.humblecheck.core.CatalogParser
import me.dougals.humblecheck.core.ImportedBookRecord

/**
 * Reads book catalogs from either a Calibre SQLite `metadata.db`, a JSON export,
 * or a CSV export by inspecting the file header/content.
 */
object CalibreCatalogLoader {
  private val SQLITE_MAGIC = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)

  fun loadFromStream(
    cacheDir: File,
    input: InputStream,
    fileNameHint: String? = null,
  ): List<ImportedBookRecord> {
    val tempFile = File.createTempFile("catalog_import_", ".tmp", cacheDir)
    try {
      tempFile.outputStream().use { out -> input.copyTo(out) }
      if (tempFile.length() == 0L) {
        throw IllegalArgumentException("Selected catalog file is empty.")
      }
      val records = if (isSqliteFile(tempFile)) {
        readCalibreMetadataDb(tempFile)
      } else {
        val text = tempFile.readText(Charsets.UTF_8)
        val trimmed = text.trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        val lowerHint = fileNameHint.orEmpty().lowercase()
        when {
          trimmed.startsWith("{") || trimmed.startsWith("[") || lowerHint.endsWith(".json") ->
            CatalogParser.parseJson(text)
          else -> CatalogParser.parseCsv(text)
        }
      }
      // An empty snapshot would silently delete every synced Calibre book.
      require(records.isNotEmpty()) { "No books found in the catalog." }
      return records
    } finally {
      tempFile.delete()
      // Clean up any -shm / -wal files SQLite might have looked for
      File(tempFile.path + "-wal").delete()
      File(tempFile.path + "-shm").delete()
    }
  }

  private fun isSqliteFile(file: File): Boolean {
    if (file.length() < SQLITE_MAGIC.size) return false
    val header = ByteArray(SQLITE_MAGIC.size)
    file.inputStream().use { stream ->
      val read = stream.read(header)
      if (read < SQLITE_MAGIC.size) return false
    }
    return header.contentEquals(SQLITE_MAGIC)
  }

  private fun readCalibreMetadataDb(dbFile: File): List<ImportedBookRecord> {
    val db = SQLiteDatabase.openDatabase(dbFile.path, null, SQLiteDatabase.OPEN_READONLY)
    try {
      val authorsByBook = HashMap<Long, MutableList<String>>()
      db.rawQuery(
          """
          SELECT l.book, a.name
          FROM books_authors_link l
          JOIN authors a ON a.id = l.author
          ORDER BY l.id
          """
            .trimIndent(),
          null,
        )
        .use { cursor ->
          while (cursor.moveToNext()) {
            val bookId = cursor.getLong(0)
            val name = cursor.getString(1)?.trim().orEmpty()
            if (name.isNotEmpty()) {
              authorsByBook.getOrPut(bookId) { mutableListOf() }.add(name)
            }
          }
        }

      val formatsByBook = HashMap<Long, MutableList<String>>()
      runCatching {
        db.rawQuery("SELECT book, format FROM data ORDER BY format", null).use { cursor ->
          while (cursor.moveToNext()) {
            val bookId = cursor.getLong(0)
            val format = cursor.getString(1)?.trim().orEmpty()
            if (format.isNotEmpty()) {
              formatsByBook.getOrPut(bookId) { mutableListOf() }.add(format)
            }
          }
        }
      }

      val records = mutableListOf<ImportedBookRecord>()
      db.rawQuery("SELECT id, title, pubdate FROM books ORDER BY id", null).use { cursor ->
        while (cursor.moveToNext()) {
          val id = cursor.getLong(0)
          val title = cursor.getString(1)?.trim().orEmpty()
          if (title.isEmpty()) continue
          val pubDate = cursor.getString(2)?.trim()?.take(10)?.takeIf { it.isNotEmpty() }
          records.add(
            ImportedBookRecord(
              externalId = id.toString(),
              title = title,
              authors = authorsByBook[id].orEmpty(),
              pubDate = pubDate,
              formats = BookFormats.canonicalSort(formatsByBook[id].orEmpty()),
            )
          )
        }
      }
      return records
    } finally {
      db.close()
    }
  }
}
