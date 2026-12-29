package me.dougals.humblecheck.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BundleGrouperTest {

  private fun item(
    id: Long,
    title: String,
    bundleName: String?,
    status: ReadingStatus = ReadingStatus.NONE,
    source: BookSource = BookSource.HUMBLE_ACCOUNT,
  ): BundleGrouper.BookWithStatus =
    BundleGrouper.BookWithStatus(
      book =
        LibraryDeduplicator.UnifiedBook(
          primary = OwnedBook(id = id, title = title, source = source, bundleName = bundleName),
          sources = setOf(source),
          allBookIds = listOf(id),
          bundleName = bundleName,
        ),
      readingStatus = status,
    )

  // Protects against splitting the same bundle across case variants or showing bundles in arbitrary order.
  @Test
  fun groups_books_by_bundle_name_case_insensitively_and_sorts_alphabetically() {
    val items =
      listOf(
        item(1, "Rust in Action", "Systems Bundle"),
        item(2, "Zero to Production", "systems bundle"),
        item(3, "Fluent Python", "Python Classics"),
        item(4, "Architecture Patterns", "Python Classics"),
      )

    val groups = BundleGrouper.group(items)
    assertEquals(listOf("Python Classics", "Systems Bundle"), groups.map { it.name })
    assertEquals(listOf("Architecture Patterns", "Fluent Python"), groups[0].books.map { it.book.primary.title })
    assertEquals(listOf("Rust in Action", "Zero to Production"), groups[1].books.map { it.book.primary.title })
    assertTrue(groups.none { it.isOtherGroup })
  }

  // Protects against mixing Calibre-only/Manual books into a fake bundle or burying them above real bundles.
  @Test
  fun places_books_without_bundle_in_other_group_at_end() {
    val items =
      listOf(
        item(1, "Clean Code", null, source = BookSource.CALIBRE_SNAPSHOT),
        item(2, "Fluent Python", "Python Classics"),
        item(3, "My Notes", "   ", source = BookSource.MANUAL),
      )

    val groups = BundleGrouper.group(items)
    assertEquals(2, groups.size)
    assertEquals("Python Classics", groups[0].name)
    assertFalse(groups[0].isOtherGroup)

    assertEquals(BundleGrouper.OTHER_GROUP_KEY, groups[1].key)
    assertEquals(BundleGrouper.OTHER_GROUP_NAME, groups[1].name)
    assertTrue(groups[1].isOtherGroup)
    assertEquals(listOf("Clean Code", "My Notes"), groups[1].books.map { it.book.primary.title })
  }

  // Protects against rendering an empty "Other / Not in a bundle" section when every displayed book belongs to a bundle.
  @Test
  fun omits_other_group_when_all_books_belong_to_a_bundle() {
    val items =
      listOf(
        item(1, "Fluent Python", "Python Classics"),
        item(2, "Effective Python", "Python Classics"),
      )

    val groups = BundleGrouper.group(items)
    assertEquals(1, groups.size)
    assertFalse(groups.single().isOtherGroup)
  }

  // Protects bundle header summaries showing accurate totals, Plan to Read, and Read counts.
  @Test
  fun computes_plan_to_read_and_read_counts_per_bundle() {
    val items =
      listOf(
        item(1, "Book A", "O'Reilly Bundle", ReadingStatus.PLAN_TO_READ),
        item(2, "Book B", "O'Reilly Bundle", ReadingStatus.READ),
        item(3, "Book C", "O'Reilly Bundle", ReadingStatus.READ),
        item(4, "Book D", "O'Reilly Bundle", ReadingStatus.NONE),
      )

    val group = BundleGrouper.group(items).single()
    assertEquals(4, group.totalCount)
    assertEquals(1, group.planToReadCount)
    assertEquals(2, group.readCount)
  }

  // Protects against losing Humble bundle metadata when a book is merged with its Calibre record.
  @Test
  fun unify_for_display_preserves_humble_bundle_name_when_merged_with_calibre() {
    val books =
      listOf(
        OwnedBook(1, "Fluent Python, 2nd Edition", listOf("Luciano Ramalho"), "2022-04-24", BookSource.CALIBRE_SNAPSHOT),
        OwnedBook(
          id = 2,
          title = "Fluent Python",
          authors = listOf("O'Reilly"),
          pubDate = "2nd edition",
          source = BookSource.HUMBLE_ACCOUNT,
          externalId = "fluentpython2ndedition",
          bundleName = "Humble Tech Book Bundle: Python",
        ),
      )

    val unified = LibraryDeduplicator.unifyForDisplay(books).single()
    assertEquals("Humble Tech Book Bundle: Python", unified.bundleName)
    assertEquals(BookSource.CALIBRE_SNAPSHOT, unified.primary.source)
  }

  // Protects extraction of bundle names from both modern WebView extractedBooks and legacy order payloads.
  @Test
  fun humble_orders_parser_extracts_bundle_name_from_extracted_and_legacy_payloads() {
    val extractedJson =
      """
      {
        "ordersScanned": 1,
        "skippedNonEbooks": 0,
        "extractedBooks": [
          {
            "title": "Fluent Python",
            "machineName": "fluentpython2ndedition_py",
            "author": "O'Reilly Media",
            "bundleName": "Humble Book Bundle: Python",
            "pubDate": "2024-05-01"
          }
        ]
      }
      """
        .trimIndent()
    val extractedResult = HumbleOrdersParser.parseOrdersBatch(extractedJson)
    assertEquals("Humble Book Bundle: Python", extractedResult.ebooks.single().bundleName)

    val legacyJson =
      """
      {
        "gk1": {
          "gamekey": "gk1",
          "product": {"human_name": "Humble Legacy Rust Bundle"},
          "created": "2024-06-10T12:00:00.000",
          "subproducts": [
            {
              "human_name": "Rust in Action",
              "machine_name": "rustinaction_manning",
              "downloads": [{"platform": "ebook", "download_struct": [{"name": "EPUB"}]}]
            }
          ]
        }
      }
      """
        .trimIndent()
    val legacyResult = HumbleOrdersParser.parseOrdersBatch(legacyJson)
    assertEquals("Humble Legacy Rust Bundle", legacyResult.ebooks.single().bundleName)
  }
}
