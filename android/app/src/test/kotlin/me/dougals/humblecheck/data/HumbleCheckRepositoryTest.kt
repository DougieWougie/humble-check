package me.dougals.humblecheck.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HumbleCheckRepositoryTest {
  @Test
  fun extractsBundleUrlFromSharedText() {
    val shared = "Check out this bundle: https://www.humblebundle.com/books/oreilly-python-books."
    assertEquals(
      "https://www.humblebundle.com/books/oreilly-python-books",
      HumbleCheckRepository.extractFirstUrl(shared),
    )
    assertNull(HumbleCheckRepository.extractFirstUrl("No link here"))
  }
}
