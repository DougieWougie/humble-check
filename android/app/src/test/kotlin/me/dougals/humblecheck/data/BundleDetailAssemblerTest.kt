package me.dougals.humblecheck.data

import me.dougals.humblecheck.core.BookSource
import me.dougals.humblecheck.core.MatchBucket
import me.dougals.humblecheck.data.db.BundleItemEntity
import me.dougals.humblecheck.data.db.CheckedBundleEntity
import me.dougals.humblecheck.data.db.OwnedBookEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class BundleDetailAssemblerTest {
  private val bundle = CheckedBundleEntity(id = 7, url = null, name = "Bundle")
  private val item = BundleItemEntity(id = 1, bundleId = 7, title = "Dune", matchedBookIdsJson = "[1]")

  private fun book(id: Long, source: BookSource, bundleId: Long? = null) =
    OwnedBookEntity(id = id, source = source.name, title = "Dune", bundleId = bundleId)

  private fun assemble(vararg books: OwnedBookEntity) =
    assembleBundleDetail(bundle, listOf(item), books.toList(), emptyList()).items.single().matched

  @Test
  fun matches_survive_a_resync_that_assigns_new_ids() {
    val matched = assemble(book(99, BookSource.CALIBRE_SNAPSHOT))
    assertEquals(MatchBucket.OWNED_CANDIDATE, matched.bucket)
    assertEquals(99L, matched.matches.single().book.id)
  }

  @Test
  fun purchases_from_this_bundle_do_not_count_as_already_owned() {
    val matched = assemble(book(2, BookSource.BUNDLE_PURCHASE, bundleId = 7))
    assertEquals(MatchBucket.NOT_IN_LIBRARY, matched.bucket)
  }
}
