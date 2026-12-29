package me.dougals.humblecheck.core

import org.junit.Assert.assertEquals
import org.junit.Test

class BookFormatsTest {

  // Protects canonical format extraction and ordering across messy Humble/Calibre format labels, paths, and URLs.
  @Test
  fun normalises_format_variants_paths_urls_and_delimited_lists_in_canonical_order() {
    val raw =
      listOf(
        "PDF (HQ)",
        "EPUB (DRM-Free)",
        "PRC / MOBI",
        "/library/author/book.epub",
        "https://dl.humble.com/foo.pdf?sig=1&exp=2",
        "mobi, epub",
        "ebook",
        "zip",
        "mp3",
        "CBZ (Hi-Res)",
        "azw3",
      )

    assertEquals(
      listOf("EPUB", "PDF", "MOBI", "AZW3", "PRC", "CBZ"),
      BookFormats.canonicalSort(raw),
    )
    assertEquals("Fluent Python", BookFormats.stripTrailingFormatTag("Fluent Python (PDF)"))
    assertEquals("Fluent Python", BookFormats.stripTrailingFormatTag("Fluent Python - EPUB"))
  }

  // Protects combining duplicate Calibre + Humble rows into one displayed book with all formats merged.
  @Test
  fun unify_for_display_combines_formats_across_duplicate_calibre_and_humble_rows() {
    val books =
      listOf(
        OwnedBook(1, "Fundamentals of Data Engineering", listOf("Joe Reis"), "2022-06-29", BookSource.CALIBRE_SNAPSHOT, formats = listOf("PDF")),
        OwnedBook(2, "Fundamentals of Data Engineering", listOf("Joe Reis"), "2022-06-21", BookSource.CALIBRE_SNAPSHOT, formats = listOf("EPUB")),
        OwnedBook(3, "Fundamentals of Data Engineering", emptyList(), null, BookSource.HUMBLE_ACCOUNT, bundleName = "Data Science by O'Reilly", formats = listOf("MOBI", "PDF")),
      )

    val unified = LibraryDeduplicator.unifyForDisplay(books)
    assertEquals(1, unified.size)
    assertEquals(listOf("EPUB", "PDF", "MOBI"), unified.single().formats)
    assertEquals("Data Science by O'Reilly", unified.single().bundleName)
    assertEquals(setOf(BookSource.CALIBRE_SNAPSHOT, BookSource.HUMBLE_ACCOUNT), unified.single().sources)
  }

  // Protects extracting formats from both modern extractedBooks and legacy Humble orders, and merging duplicate title entries.
  @Test
  fun humble_orders_parser_extracts_and_merges_formats_from_legacy_and_extracted_payloads() {
    val extractedJson =
      """
      {
        "ordersScanned": 1,
        "skippedNonEbooks": 0,
        "extractedBooks": [
          {
            "title": "A Common-Sense Guide to Data Structures (PDF)",
            "machineName": "commonsense_pdf",
            "bundleName": "Humble Tech Bundle",
            "formats": ["PDF (HQ)"]
          },
          {
            "title": "A Common-Sense Guide to Data Structures (EPUB)",
            "machineName": "commonsense_epub",
            "bundleName": "Humble Tech Bundle",
            "formats": ["EPUB", "MOBI"]
          }
        ]
      }
      """
        .trimIndent()

    val extracted = HumbleOrdersParser.parseOrdersBatch(extractedJson)
    val mergedExtracted = HumbleOrdersParser.deduplicateEbooks(extracted.ebooks)
    assertEquals(1, mergedExtracted.size)
    assertEquals("A Common-Sense Guide to Data Structures", mergedExtracted.single().title)
    assertEquals(listOf("EPUB", "PDF", "MOBI"), mergedExtracted.single().formats)

    val legacyJson =
      """
      {
        "gk1": {
          "gamekey": "gk1",
          "product": {"human_name": "Humble Tech Bundle"},
          "subproducts": [
            {
              "human_name": "Fluent Python",
              "machine_name": "fluentpython_oreilly",
              "downloads": [
                {
                  "platform": "ebook",
                  "download_struct": [
                    {"name": "PDF (HQ)"},
                    {"name": "EPUB"},
                    {"name": "PRC / MOBI"}
                  ]
                }
              ]
            }
          ]
        }
      }
      """
        .trimIndent()

    val legacy = HumbleOrdersParser.parseOrdersBatch(legacyJson)
    assertEquals(listOf("EPUB", "PDF", "MOBI", "PRC"), legacy.ebooks.single().formats)
  }

  // Protects parsing formats from Calibre JSON path arrays and CSV columns.
  @Test
  fun catalog_parser_extracts_formats_from_calibre_json_paths_and_csv_columns() {
    val json =
      """
      [
        {
          "id": 1,
          "title": "Designing Data-Intensive Applications",
          "authors": ["Martin Kleppmann"],
          "formats": [
            "/home/user/Calibre/ddia.pdf",
            "/home/user/Calibre/ddia.epub"
          ]
        }
      ]
      """
        .trimIndent()

    val jsonBooks = CatalogParser.parseJson(json)
    assertEquals(listOf("EPUB", "PDF"), jsonBooks.single().formats)

    val csv =
      """
      id,title,authors,formats
      1,"Effective Kotlin","Marcin Moskala","mobi, epub, pdf"
      """
        .trimIndent()

    val csvBooks = CatalogParser.parseCsv(csv)
    assertEquals(listOf("EPUB", "PDF", "MOBI"), csvBooks.single().formats)
  }
}
