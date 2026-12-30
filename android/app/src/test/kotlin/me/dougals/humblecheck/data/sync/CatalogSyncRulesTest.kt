package me.dougals.humblecheck.data.sync

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CatalogSyncRulesTest {
  @get:Rule val cache = TemporaryFolder()

  @Test
  fun rejects_a_catalog_with_no_books() {
    assertThrows(IllegalArgumentException::class.java) {
      CalibreCatalogLoader.loadFromStream(cache.root, """{"books":[]}""".byteInputStream())
    }
  }

  @Test
  fun auto_sync_follows_the_source_used_last() {
    assertEquals(SyncSource.FILE, autoSyncSource("File (metadata.db)", hasWebDav = true, hasFile = true))
    assertEquals(SyncSource.WEBDAV, autoSyncSource("WebDAV / URL", hasWebDav = true, hasFile = true))
  }

  @Test
  fun only_transient_failures_are_retried() {
    assertTrue(isTransient(IOException("timeout")))
    assertTrue(isTransient(CatalogHttpException(503)))
    assertFalse(isTransient(CatalogHttpException(401)))
    assertFalse(isTransient(IllegalArgumentException("empty")))
  }
}
