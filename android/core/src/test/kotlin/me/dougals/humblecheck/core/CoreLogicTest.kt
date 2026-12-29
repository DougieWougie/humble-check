package me.dougals.humblecheck.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreLogicTest {

  @Test
  fun normalizerStripsDiacriticsStopWordsAndEditions() {
    assertEquals("fluent python", TitleNormalizer.norm("Fluent Python, 2nd Edition"))
    assertEquals("cafes of paris", TitleNormalizer.norm("The Cafés of Paris (Revised 3rd Ed.)"))
    assertEquals("bare metal c", TitleNormalizer.base("Bare Metal C: Embedded Programming for the Real World"))
    assertEquals("clean code", TitleNormalizer.base("Clean Code — A Handbook of Agile Software Craftsmanship"))
    assertEquals("clean code", TitleNormalizer.base("Clean Code - Updated Edition"))
  }

  @Test
  fun keyEditionExtractsOrdinalEditions() {
    assertEquals("2nd edition", HumbleBundleParser.keyEdition("fluentpython2ndedition_oreilly_bookbundle"))
    assertEquals("3rd edition", HumbleBundleParser.keyEdition("my_book_3e_bundle_bookbundle"))
    assertEquals("11th edition", HumbleBundleParser.keyEdition("foo11thedition_bundle_bookbundle"))
    assertNull(HumbleBundleParser.keyEdition("fluentpython_oreilly_bookbundle"))
  }

  @Test
  fun parsesNextJsFlightPayloadAndDeduplicatesTierReferences() {
    val payload =
      """
      1:T123,"bundlePage":{"title":"O'Reilly Python Bundle","totalItems":2,"tiers":[
        {"bundleItems":[
          {"id":"item-1","title":"Fluent Python","key":"fluentpython2ndedition_py_bookbundle","platforms":["ebook"],"developers":[{"name":"Luciano Ramalho"}]},
          {"id":"item-2","title":"Python Audio Course","key":"pyaudio_py_bookbundle","platforms":["audio"],"developers":[{"name":"Jane Doe"}]}
        ]},
        {"bundleItems":[
          "${"$"}e:item-1",
          {"id":"item-1","title":"Fluent Python","key":"fluentpython2ndedition_py_bookbundle","platforms":["ebook"],"developers":[{"name":"Luciano Ramalho"}]}
        ]}
      ]}
      """
        .trimIndent()
    val escapedPayload =
      payload.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")
    val html =
      """<html><script>self.__next_f.push([1,"$escapedPayload"])</script></html>"""

    val parsed = HumbleBundleParser.parseHtml(html)
    assertEquals("O'Reilly Python Bundle", parsed.name)
    assertEquals(2, parsed.items.size)
    assertNull(parsed.warning)

    val first = parsed.items[0]
    assertEquals("Fluent Python", first.title)
    assertEquals("ebook", first.contentType)
    assertEquals("2nd edition", first.edition)
    assertEquals("Luciano Ramalho", first.authors)

    assertEquals("audio", parsed.items[1].contentType)
  }

  @Test
  fun parsesEpubAndPdfPlatformsAsEbooks() {
    val payload =
      """
      1:T1,"bundlePage":{"title":"Apress Python & Rust","totalItems":3,"tiers":[
        {"bundleItems":[
          {"id":"1","title":"Beginning Axum","key":"beginningaxum_apress_bookbundle","platforms":["epub"],"developers":[{"name":"Indo Yoon"}]},
          {"id":"2","title":"Numerical Python","key":"numericalpython_apress_bookbundle","platforms":["pdf"],"developers":[{"name":"Robert Johansson"}]},
          {"id":"3","title":"Bonus Audio","key":"bonusaudio_apress_bookbundle","platforms":["audio"],"developers":[]}
        ]}
      ]}
      """
        .trimIndent()
    val escaped = payload.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")
    val html = """<html><script>self.__next_f.push([1,"$escaped"])</script></html>"""

    val parsed = HumbleBundleParser.parseHtml(html)
    assertEquals(3, parsed.items.size)
    assertEquals("ebook", parsed.items[0].contentType)
    assertEquals("ebook", parsed.items[1].contentType)
    assertEquals("audio", parsed.items[2].contentType)

    val result = BundleMatcher.match(parsed.name!!, parsed.items, emptyList(), ebooksOnly = true)
    assertEquals(2, result.summary.totalCompared)
    assertEquals(mapOf("audio" to 1), result.skippedByType)
  }

  @Test
  fun parsesLegacyWebpackPayloadFallback() {
    val html =
      """
      <html>
        <script id="webpack-bundle-page-data" type="application/json">
        {
          "bundleData": {
            "basic_data": {"human_name": "Legacy Packt Bundle"},
            "tier_item_data": {
              "a": {"human_name": "Learning Kotlin", "item_content_type": "ebook"},
              "b": {"human_name": "Kotlin Video", "item_content_type": "video"}
            }
          }
        }
        </script>
      </html>
      """
        .trimIndent()

    val parsed = HumbleBundleParser.parseHtml(html)
    assertEquals("Legacy Packt Bundle", parsed.name)
    assertEquals(2, parsed.items.size)
    assertTrue(parsed.items.any { it.title == "Learning Kotlin" && it.contentType == "ebook" })
  }

  @Test
  fun matcherBucketsAndVerdictPercentagesMatchSpec() {
    val library =
      listOf(
        OwnedBook(1, "Fluent Python", listOf("Luciano Ramalho"), "2015-08-20"),
        OwnedBook(2, "Bare Metal C: Embedded Programming for the Real World", listOf("Stephen Oualline"), "2022-05-01"),
      )
    val items =
      listOf(
        BundleItem("Fluent Python", contentType = "ebook", edition = "2nd edition", authors = "Luciano Ramalho"),
        BundleItem("Bare-Metal Embedded C Programming", contentType = "ebook"),
        BundleItem("Rust in Action", contentType = "ebook"),
        BundleItem("Rust Audio Companion", contentType = "audio"),
      )

    val result = BundleMatcher.match("Test Bundle", items, library, ebooksOnly = true)
    assertEquals(3, result.summary.totalCompared)
    assertEquals(mapOf("audio" to 1), result.skippedByType)

    val byTitle = result.items.associateBy { it.item.title }
    assertEquals(MatchBucket.OWNED_CANDIDATE, byTitle.getValue("Fluent Python").bucket)
    assertFalse(byTitle.getValue("Fluent Python").matches.single().titlesDiffer)
    assertEquals(MatchBucket.NEAR, byTitle.getValue("Bare-Metal Embedded C Programming").bucket)
    assertTrue(byTitle.getValue("Bare-Metal Embedded C Programming").matches.single().titlesDiffer)
    assertEquals(MatchBucket.NOT_IN_LIBRARY, byTitle.getValue("Rust in Action").bucket)

    // Before judging: 1 of 3 definitely new (33%), up to 3 of 3 (100%)
    assertEquals(33, result.summary.floorNewPercent)
    assertEquals(100, result.summary.ceilingNewPercent)

    // After judging Fluent Python as NEWER_EDITION and Bare-Metal as DISTINCT -> 100% effective new
    val judged =
      result.items.map { entry ->
        when (entry.item.title) {
          "Fluent Python" -> entry.copy(verdict = ItemVerdict.NEWER_EDITION)
          "Bare-Metal Embedded C Programming" -> entry.copy(verdict = ItemVerdict.DISTINCT)
          else -> entry
        }
      }
    val updatedSummary = BundleMatcher.summarize(judged, result.skippedByType)
    assertTrue(updatedSummary.allJudged)
    assertEquals(100, updatedSummary.floorNewPercent)
    assertEquals(100, updatedSummary.ceilingNewPercent)
  }

  @Test
  fun catalogParserHandlesJsonAndCsv() {
    val calibreJson =
      """
      [
        {"id": 12, "title": "Fluent Python", "authors": "Luciano Ramalho & Coauthor", "pubdate": "2022-04-12T00:00:00+00:00"},
        {"id": 13, "title": "Designing Data-Intensive Applications", "authors": ["Martin Kleppmann"], "pubdate": "2017-03-16"}
      ]
      """
        .trimIndent()
    val jsonBooks = CatalogParser.parseJson(calibreJson)
    assertEquals(2, jsonBooks.size)
    assertEquals(listOf("Luciano Ramalho", "Coauthor"), jsonBooks[0].authors)
    assertEquals("2022-04-12", jsonBooks[0].pubDate)
    assertEquals(listOf("Martin Kleppmann"), jsonBooks[1].authors)

    val csv =
      """
      id,title,authors,pubdate
      1,"Effective Kotlin","Marcin Moskala",2023-01-01
      2,"Clean Architecture","Robert C. Martin",2017-09-20
      """
        .trimIndent()
    val csvBooks = CatalogParser.parseCsv(csv)
    assertEquals(2, csvBooks.size)
    assertEquals("Effective Kotlin", csvBooks[0].title)
    assertEquals("2017-09-20", csvBooks[1].pubDate)
  }

  @Test
  fun humbleOrdersParserFiltersEbooksAndExtractsEditions() {
    val keysJson = """[{"gamekey":"gk1"},{"gamekey":"gk2"},{"gamekey":"gk1"}]"""
    assertEquals(listOf("gk1", "gk2"), HumbleOrdersParser.parseGamekeys(keysJson))

    val ordersJson =
      """
      {
        "gk1": {
          "gamekey": "gk1",
          "created": "2024-06-10T12:00:00.000",
          "subproducts": [
            {
              "human_name": "Fluent Python",
              "machine_name": "fluentpython2ndedition_oreilly_bookbundle",
              "payee": {"human_name": "O'Reilly Media"},
              "downloads": [
                {"platform": "ebook", "download_struct": [{"name": "EPUB"}, {"name": "PDF"}]}
              ]
            },
            {
              "human_name": "Beginning Axum",
              "machine_name": "beginningaxum_apress_bookbundle",
              "payee": {"human_name": "Apress"},
              "downloads": [
                {"platform": "epub", "download_struct": [{"name": "EPUB"}]}
              ]
            },
            {
              "human_name": "Python Audiobook",
              "machine_name": "pyaudio_bundle",
              "downloads": [
                {"platform": "audio", "download_struct": [{"name": "MP3"}]}
              ]
            },
            {
              "human_name": "Cool Indie Game",
              "machine_name": "indiegame_windows",
              "downloads": [
                {"platform": "windows", "download_struct": [{"name": "Download"}, {"name": "PDF"}]}
              ]
            }
          ]
        }
      }
      """
        .trimIndent()

    val parsed = HumbleOrdersParser.parseOrdersBatch(ordersJson)
    assertEquals(1, parsed.ordersScanned)
    assertEquals(2, parsed.ebooks.size)
    assertEquals(2, parsed.skippedNonEbooks)
    assertEquals("Fluent Python", parsed.ebooks[0].title)
    assertEquals("2nd edition · 2024-06-10", parsed.ebooks[0].pubDate)
    assertEquals(listOf("O'Reilly Media"), parsed.ebooks[0].authors)
    assertEquals("Beginning Axum", parsed.ebooks[1].title)

    assertEquals(
      "_simpleauth_sess=abc123",
      HumbleOrdersParser.normalizeCookieHeader("abc123"),
    )
    assertEquals(
      "_simpleauth_sess=abc123; cf_clearance=xyz",
      HumbleOrdersParser.normalizeCookieHeader("Cookie: _simpleauth_sess=abc123; cf_clearance=xyz"),
    )
  }

  @Test
  fun deduplicatorMergesSameEditionAndKeepsDifferentEditions() {
    val books =
      listOf(
        OwnedBook(1, "Fluent Python, 2nd Edition", listOf("Luciano Ramalho"), "2022-04-24", BookSource.CALIBRE_SNAPSHOT),
        OwnedBook(2, "Fluent Python", listOf("O'Reilly"), "2nd edition", BookSource.HUMBLE_ACCOUNT, externalId = "fluentpython2ndedition"),
        OwnedBook(3, "Python for Data Analysis, 2nd Edition", listOf("Wes McKinney"), "2017-10-01", BookSource.CALIBRE_SNAPSHOT),
        OwnedBook(4, "Python for Data Analysis, 3rd Edition", listOf("O'Reilly"), "3rd edition", BookSource.HUMBLE_ACCOUNT, externalId = "pythonfordataanalysis3rdedition"),
        OwnedBook(5, "LLMOps", listOf("O'Reilly"), null, BookSource.HUMBLE_ACCOUNT),
        OwnedBook(6, "Fluent Python", listOf("Luciano Ramalho"), "2nd edition", BookSource.BUNDLE_PURCHASE),
        OwnedBook(7, "Python for Data Analysis, 4th Edition", listOf("Wes McKinney"), "4th edition", BookSource.BUNDLE_PURCHASE),
      )

    val plan = LibraryDeduplicator.buildDedupePlan(books)
    // HUMBLE_ACCOUNT rows (2, 4) are preserved so bundle metadata & Humble badges stay intact.
    // Only superseded BUNDLE_PURCHASE row (6) is removed; different-edition purchase (7) is kept.
    assertEquals(listOf(6L), plan.duplicateIdsToRemove)
    assertEquals(1, plan.keptDifferentEditionCount)

    val unified = LibraryDeduplicator.unifyForDisplay(books)
    // Calibre + Humble + Purchase for Fluent Python 2nd ed collapse into one unified row
    assertEquals(5, unified.size)
    val fluent = unified.first { it.primary.id == 1L }
    assertEquals(setOf(BookSource.CALIBRE_SNAPSHOT, BookSource.HUMBLE_ACCOUNT, BookSource.BUNDLE_PURCHASE), fluent.sources)

    val humbleOnly = LibraryDeduplicator.humbleOnlyBooks(books)
    assertEquals(listOf(5L), humbleOnly.map { it.id })
  }

  @Test
  fun humbleOrdersParserRecognisesPdfMobiEpubVariantsAndPreservesTitleEditions() {
    val ordersJson =
      """
      {
        "gk1": {
          "gamekey": "gk1",
          "product": {"human_name": "Mixed Formats Bundle"},
          "subproducts": [
            {
              "human_name": "Mobi Book",
              "machine_name": "mobibook_bundle",
              "downloads": [{"platform": "mobi", "download_struct": [{"name": "MOBI"}]}]
            },
            {
              "human_name": "Other PDF HQ Book",
              "machine_name": "otherpdfhq_bundle",
              "downloads": [{"platform": "other", "download_struct": [{"name": "PDF (HQ)"}]}]
            },
            {
              "human_name": "Empty Platform Kindle Book",
              "machine_name": "emptyplat_bundle",
              "downloads": [{"platform": "", "download_struct": [{"name": "MOBI (Kindle)"}]}]
            },
            {
              "human_name": "EPUB DRM Free Book",
              "machine_name": "epubdrmfree_bundle",
              "downloads": [{"platform": "other", "download_struct": [{"name": "EPUB (DRM-Free)"}]}]
            },
            {
              "human_name": "CBZ Hi Res Comic",
              "machine_name": "cbzhires_bundle",
              "downloads": [{"platform": "other", "download_struct": [{"name": "CBZ (Hi-Res)"}]}]
            },
            {
              "human_name": "Windows Game With PDF Manual",
              "machine_name": "wingame_windows",
              "downloads": [{"platform": "windows", "download_struct": [{"name": "Download"}, {"name": "PDF"}]}]
            }
          ]
        }
      }
      """
        .trimIndent()

    val parsed = HumbleOrdersParser.parseOrdersBatch(ordersJson)
    assertEquals(5, parsed.ebooks.size)
    assertEquals(1, parsed.skippedNonEbooks)
    assertTrue(parsed.ebooks.none { it.title == "Windows Game With PDF Manual" })

    val deduped =
      HumbleOrdersParser.deduplicateEbooks(
        listOf(
          ImportedBookRecord("k1", "Python Guide, 2nd Edition", emptyList(), null, bundleName = null),
          ImportedBookRecord("k2", "Python Guide, 2nd Edition", emptyList(), null, bundleName = "Python Bundle"),
          ImportedBookRecord("k3", "Python Guide, 3rd Edition", emptyList(), null, bundleName = "Python Bundle 2"),
        )
      )
    assertEquals(2, deduped.size)
    assertEquals("Python Bundle", deduped[0].bundleName)
    assertEquals("Python Bundle 2", deduped[1].bundleName)
  }
}
