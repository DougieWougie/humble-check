package me.dougals.humblecheck.core

import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Title normaliser matching skills/humble-check/scripts/bundlecheck.py.
 */
object TitleNormalizer {
  private const val MAX_CACHE = 50_000
  private val STOP_WORDS = Regex("""\b(the|a|an|and|edition|ed|revised|updated)\b""")
  // Ordinals are only noise when they number an edition ("Second World War" keeps its word).
  private val ORDINAL_EDITION =
    Regex(
      """\b(first|second|third|fourth|fifth|sixth|seventh|eighth|ninth|tenth|\d+(st|nd|rd|th))\s+(?=((revised|updated)\s+)?(edition|ed)\b)"""
    )
  private val PLUS_PLUS = Regex("""(?<=[a-z])\+\+""")
  private val SHARP = Regex("""(?<![a-z0-9])([a-z])#""")
  private val NON_ALNUM = Regex("""[^a-z0-9]+""")
  private val WHITESPACE = Regex("""\s+""")
  private val SUBTITLE_SPLIT = Regex("""[:(–—]| - """)

  private val cache = ConcurrentHashMap<String, String>()

  fun norm(input: String?): String {
    if (input.isNullOrBlank()) return ""
    cache[input]?.let { return it }
    if (cache.size >= MAX_CACHE) cache.clear()
    return normalise(input).also { cache[input] = it }
  }

  /**
   * Whether two titles name the same work: identical once normalised, or one of them simply omits
   * the other's subtitle. Two different subtitles are two different books.
   */
  fun sameWork(a: String, b: String): Boolean {
    val na = norm(a)
    val nb = norm(b)
    if (na.isEmpty() || nb.isEmpty()) return a.trim().equals(b.trim(), ignoreCase = true)
    if (na == nb) return true
    val ba = base(a)
    return ba == base(b) && (na == ba || nb == ba)
  }

  private fun normalise(input: String): String {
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
    val languages =
      SHARP.replace(PLUS_PLUS.replace(stripped.lowercase(Locale.ROOT), " plusplus "), "$1 sharp ")
    val folded = NON_ALNUM.replace(languages, " ")
    val noStop = STOP_WORDS.replace(ORDINAL_EDITION.replace(folded, ""), " ")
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
