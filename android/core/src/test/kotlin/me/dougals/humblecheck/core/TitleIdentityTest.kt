package me.dougals.humblecheck.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test

class TitleIdentityTest {
  private fun book(id: Long, title: String, source: BookSource = BookSource.CALIBRE_SNAPSHOT) =
    OwnedBook(id = id, title = title, source = source)

  @Test
  fun keeps_c_family_languages_and_ordinal_words_distinct() {
    assertEquals(3, listOf("Programming C", "Programming C++", "Programming C#").map(TitleNormalizer::norm).toSet().size)
    assertNotEquals(TitleNormalizer.norm("The First World War"), TitleNormalizer.norm("The Second World War"))
    assertEquals(TitleNormalizer.norm("Dune"), TitleNormalizer.norm("Dune, 2nd Edition"))
  }

  @Test
  fun different_subtitles_stay_separate_books() {
    val unified =
      LibraryDeduplicator.unifyForDisplay(
        listOf(book(1, "Hacking: The Art of Exploitation"), book(2, "Hacking: The Next Generation"))
      )
    assertEquals(2, unified.size)
  }

  @Test
  fun missing_subtitle_on_one_source_still_merges() {
    val unified =
      LibraryDeduplicator.unifyForDisplay(
        listOf(book(1, "Black Hat Go: Go Programming"), book(2, "Black Hat Go", BookSource.HUMBLE_ACCOUNT))
      )
    assertEquals(1, unified.size)
  }

  @Test
  fun purchased_book_is_not_removed_for_a_different_subtitle() {
    val plan =
      LibraryDeduplicator.buildDedupePlan(
        listOf(book(1, "Saga: Volume 1"), book(2, "Saga: Volume 2", BookSource.BUNDLE_PURCHASE))
      )
    assertTrue(plan.duplicateIdsToRemove.isEmpty())
  }

  @Test
  fun reading_status_does_not_spread_across_a_series() {
    val record =
      ReadingTracker.planStatusUpdate("Saga: Volume 1", emptyList(), null, ReadingStatus.READ, emptyList())
        .upsertRecord!!
    assertNull(ReadingTracker.resolveForOwnedBook("Saga: Volume 2", null, listOf(record)))
  }

  @Test
  fun a_new_edition_of_a_purchased_book_is_a_new_purchase() {
    assertNotEquals(
      LibraryDeduplicator.purchaseKey("Dune", "1st edition", null),
      LibraryDeduplicator.purchaseKey("Dune", "2nd edition", null),
    )
  }

  @Test
  fun only_https_humble_links_are_fetched() {
    assertTrue(HumbleUrls.isHumbleUrl("https://www.humblebundle.com/books/x"))
    assertFalse(HumbleUrls.isHumbleUrl("http://www.humblebundle.com/books/x"))
    assertFalse(HumbleUrls.isHumbleUrl("https://humblebundle.com.evil.test/books/x"))
    assertFalse(HumbleUrls.isHumbleUrl("https://evil.test@example.org/"))
  }
}
