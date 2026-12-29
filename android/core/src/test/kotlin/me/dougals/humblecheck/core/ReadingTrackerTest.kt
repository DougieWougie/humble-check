package me.dougals.humblecheck.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingTrackerTest {

  // Protects against colliding distinct editions of the same title into one reading status.
  @Test
  fun canonical_key_distinguishes_explicit_editions_for_same_title() {
    val first = ReadingTracker.canonicalKey("Fluent Python", 1)
    val second = ReadingTracker.canonicalKey("Fluent Python, 2nd Edition", 2)
    val wildcard = ReadingTracker.canonicalKey("Fluent Python", null)

    assertEquals("fluent python|ed:1", first)
    assertEquals("fluent python|ed:2", second)
    assertEquals("fluent python", wildcard)
    assertNotEquals(first, second)
    assertNotEquals(second, wildcard)
  }

  // Protects against losing reading status when Calibre specifies an edition and Humble does not (or vice versa).
  @Test
  fun resolves_owned_book_status_when_edition_is_only_known_on_one_source() {
    val wildcardRecord =
      ReadingRecord(
        bookKey = "fluent python",
        baseTitle = "fluent python",
        title = "Fluent Python",
        status = ReadingStatus.READ,
        updatedAt = 100L,
      )
    val secondEdRecord =
      ReadingRecord(
        bookKey = "designing data intensive applications|ed:2",
        baseTitle = "designing data intensive applications",
        title = "Designing Data-Intensive Applications, 2nd Edition",
        editionNumber = 2,
        status = ReadingStatus.PLAN_TO_READ,
        updatedAt = 200L,
      )
    val records = listOf(wildcardRecord, secondEdRecord)

    val resolvedWithEdition =
      ReadingTracker.resolveForOwnedBook("Fluent Python, 2nd Edition", 2, records)
    assertEquals(ReadingStatus.READ, resolvedWithEdition?.status)

    val resolvedWithoutEdition =
      ReadingTracker.resolveForOwnedBook("Designing Data-Intensive Applications", null, records)
    assertEquals(ReadingStatus.PLAN_TO_READ, resolvedWithoutEdition?.status)
  }

  // Protects against falsely displaying a status for an editionless book when multiple editions have different statuses.
  @Test
  fun does_not_guess_status_for_editionless_book_when_multiple_editions_are_tracked() {
    val records =
      listOf(
        ReadingRecord(
          bookKey = "fluent python|ed:1",
          baseTitle = "fluent python",
          title = "Fluent Python, 1st Edition",
          editionNumber = 1,
          status = ReadingStatus.READ,
          updatedAt = 100L,
        ),
        ReadingRecord(
          bookKey = "fluent python|ed:2",
          baseTitle = "fluent python",
          title = "Fluent Python, 2nd Edition",
          editionNumber = 2,
          status = ReadingStatus.PLAN_TO_READ,
          updatedAt = 200L,
        ),
      )

    assertNull(ReadingTracker.resolveForOwnedBook("Fluent Python", null, records))
  }

  // Protects against an editionless Read record hiding the option to flag a newer edition bundle item as Plan to Read.
  @Test
  fun bundle_item_with_explicit_edition_does_not_inherit_editionless_owned_status() {
    val records =
      listOf(
        ReadingRecord(
          bookKey = "fluent python",
          baseTitle = "fluent python",
          title = "Fluent Python",
          editionNumber = null,
          status = ReadingStatus.READ,
          updatedAt = 100L,
        ),
      )

    val secondEdItem =
      BundleItem(
        title = "Fluent Python",
        itemKey = "fluentpython2ndedition_oreilly_bookbundle",
        edition = "2nd edition",
      )
    val editionlessItem =
      BundleItem(
        title = "Fluent Python",
        itemKey = "fluentpython_oreilly_bookbundle",
        edition = null,
      )

    assertNull(ReadingTracker.resolveForBundleItem(secondEdItem, records))
    assertEquals(ReadingStatus.READ, ReadingTracker.resolveForBundleItem(editionlessItem, records)?.status)
  }

  // Protects against leaving stale wildcard keys behind once an owned book's edition becomes known.
  @Test
  fun plan_status_update_upgrades_wildcard_record_when_owned_edition_becomes_known() {
    val existing =
      listOf(
        ReadingRecord(
          bookKey = "fluent python",
          baseTitle = "fluent python",
          title = "Fluent Python",
          authors = listOf("Luciano Ramalho"),
          editionNumber = null,
          status = ReadingStatus.PLAN_TO_READ,
          updatedAt = 100L,
        ),
      )

    val plan =
      ReadingTracker.planStatusUpdate(
        title = "Fluent Python, 2nd Edition",
        authors = emptyList(),
        editionNumber = 2,
        newStatus = ReadingStatus.READ,
        existingRecords = existing,
        isBundleItem = false,
        nowMs = 500L,
      )

    assertEquals(listOf("fluent python"), plan.deleteKeys)
    val upsert = plan.upsertRecord
    assertNotNull(upsert)
    assertEquals("fluent python|ed:2", upsert?.bookKey)
    assertEquals(2, upsert?.editionNumber)
    assertEquals(ReadingStatus.READ, upsert?.status)
    assertEquals(listOf("Luciano Ramalho"), upsert?.authors)
    assertEquals(500L, upsert?.updatedAt)
  }

  // Protects against orphaned rows when clearing a book's reading status back to NONE.
  @Test
  fun plan_status_update_to_none_deletes_resolved_record_key() {
    val existing =
      listOf(
        ReadingRecord(
          bookKey = "rust in action|ed:1",
          baseTitle = "rust in action",
          title = "Rust in Action",
          editionNumber = 1,
          status = ReadingStatus.PLAN_TO_READ,
          updatedAt = 100L,
        ),
      )

    val plan =
      ReadingTracker.planStatusUpdate(
        title = "Rust in Action",
        authors = listOf("Tim McNamara"),
        editionNumber = null,
        newStatus = ReadingStatus.NONE,
        existingRecords = existing,
        isBundleItem = false,
        nowMs = 600L,
      )

    assertEquals(listOf("rust in action|ed:1"), plan.deleteKeys)
    assertNull(plan.upsertRecord)
  }

  // Protects the Reading tab view: owned sources attach cleanly, unowned bundle items stay visible, and newest updates come first.
  @Test
  fun build_reading_list_joins_owned_sources_preserves_unowned_bundle_items_and_sorts_by_recent_update() {
    val owned =
      listOf(
        OwnedBook(1, "Fluent Python, 2nd Edition", listOf("Luciano Ramalho"), "2022-04-24", BookSource.CALIBRE_SNAPSHOT),
        OwnedBook(2, "Fluent Python", listOf("O'Reilly"), "2nd edition", BookSource.HUMBLE_ACCOUNT, "fluentpython2ndedition"),
        OwnedBook(3, "Clean Code", listOf("Robert C. Martin"), "2008-08-01", BookSource.CALIBRE_SNAPSHOT),
      )
    val records =
      listOf(
        ReadingRecord(
          bookKey = "fluent python|ed:2",
          baseTitle = "fluent python",
          title = "Fluent Python",
          editionNumber = 2,
          status = ReadingStatus.PLAN_TO_READ,
          updatedAt = 200L,
        ),
        ReadingRecord(
          bookKey = "rust in action",
          baseTitle = "rust in action",
          title = "Rust in Action",
          authors = listOf("Tim McNamara"),
          status = ReadingStatus.PLAN_TO_READ,
          updatedAt = 400L,
        ),
        ReadingRecord(
          bookKey = "clean code",
          baseTitle = "clean code",
          title = "Clean Code",
          status = ReadingStatus.READ,
          updatedAt = 300L,
        ),
        ReadingRecord(
          bookKey = "ignored book",
          baseTitle = "ignored book",
          title = "Ignored Book",
          status = ReadingStatus.NONE,
          updatedAt = 500L,
        ),
      )

    val list = ReadingTracker.buildReadingList(records, owned)
    assertEquals(3, list.size)
    assertEquals(listOf("Rust in Action", "Clean Code", "Fluent Python, 2nd Edition"), list.map { it.title })

    val wishlist = list[0]
    assertFalse(wishlist.isOwned)
    assertFalse(wishlist.isHumble)
    assertEquals(listOf("Tim McNamara"), wishlist.authors)

    val cleanCode = list[1]
    assertTrue(cleanCode.isOwned)
    assertFalse(cleanCode.isHumble)
    assertEquals(setOf(BookSource.CALIBRE_SNAPSHOT), cleanCode.sources)

    val fluent = list[2]
    assertTrue(fluent.isOwned)
    assertTrue(fluent.isHumble)
    assertEquals(setOf(BookSource.CALIBRE_SNAPSHOT, BookSource.HUMBLE_ACCOUNT), fluent.sources)
    assertEquals(listOf("Luciano Ramalho"), fluent.authors)
  }
}
