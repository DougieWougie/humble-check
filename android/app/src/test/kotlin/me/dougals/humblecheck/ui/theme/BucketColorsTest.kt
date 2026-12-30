package me.dougals.humblecheck.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertTrue
import org.junit.Test

class BucketColorsTest {
  private fun contrast(a: Color, b: Color): Float {
    val (hi, lo) = listOf(a.luminance(), b.luminance()).sortedDescending()
    return (hi + 0.05f) / (lo + 0.05f)
  }

  @Test
  fun bucket_text_is_readable_in_both_themes() {
    for (dark in listOf(false, true)) {
      val c = bucketColors(dark)
      for (tone in listOf(c.new, c.candidate, c.near)) {
        assertTrue("dark=$dark $tone", contrast(tone.text, tone.container) >= 4.5f)
      }
    }
  }
}
