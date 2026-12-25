package me.dougals.humblecheck.core

import java.text.Normalizer
import java.util.Locale

/**
 * Title normaliser matching skills/humble-check/scripts/bundlecheck.py.
 */
object TitleNormalizer {
  private val STOP_WORDS =
    Regex(
      """\b(the|a|an|and|edition|ed|revised|updated|first|second|third|fourth|fifth|sixth|seventh|eighth|ninth|tenth|1st|2nd|3rd|4th|5th|6th|7th|8th|9th|10th)\b"""
    )
  private val NON_ALNUM = Regex("""[^a-z0-9]+""")
  private val WHITESPACE = Regex("""\s+""")
  private val SUBTITLE_SPLIT = Regex("""[:(–—]| - """)

  fun norm(input: String?): String {
    if (input.isNullOrBlank()) return ""
    val decomposed = Normalizer.normalize(input, Normalizer.Form.NFKD)
    val stripped = buildString(decomposed.length) {
      for (ch in decomposed) {
        val type = Character.getType(ch).toByte()
        if (
          type != Character.NON_SPACING_MARK &&
            type != Character.COMBINING_SPACING_MARK &&
            type != Character.ENCLOSING_MARK
        ) {
          append(ch)
        }
      }
    }
    val folded = NON_ALNUM.replace(stripped.lowercase(Locale.ROOT), " ")
    val noStop = STOP_WORDS.replace(folded, " ")
    return WHITESPACE.replace(noStop.trim(), " ")
  }

  /** Title with any subtitle stripped -- 'Foo: Bar' and 'Foo' collide. */
  fun base(input: String?): String {
    if (input.isNullOrBlank()) return ""
    val head = SUBTITLE_SPLIT.split(input, limit = 2).firstOrNull().orEmpty()
    return norm(head)
  }

  fun baseTokens(input: String?): Set<String> {
    val b = base(input)
    if (b.isEmpty()) return emptySet()
    return b.split(' ').filterTo(LinkedHashSet()) { it.isNotEmpty() }
  }
}
