package me.dougals.humblecheck.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import me.dougals.humblecheck.core.BookSource
import me.dougals.humblecheck.core.BundleCheckSummary
import me.dougals.humblecheck.core.BundleItem
import me.dougals.humblecheck.core.BundleMatcher
import me.dougals.humblecheck.core.HumbleBundleParser
import me.dougals.humblecheck.core.HumbleOrdersParser
import me.dougals.humblecheck.core.ImportedBookRecord
import me.dougals.humblecheck.core.ItemVerdict
import me.dougals.humblecheck.core.LibraryDeduplicator
import me.dougals.humblecheck.core.MatchBucket
import me.dougals.humblecheck.core.MatchedBookInfo
import me.dougals.humblecheck.core.MatchedBundleItem
import me.dougals.humblecheck.core.OwnedBook
import me.dougals.humblecheck.core.ReadingRecord
import me.dougals.humblecheck.core.ReadingStatus
import me.dougals.humblecheck.core.ReadingTracker
import me.dougals.humblecheck.core.TitleNormalizer
import me.dougals.humblecheck.data.db.BundleItemEntity
import me.dougals.humblecheck.data.db.CheckedBundleEntity
import me.dougals.humblecheck.data.db.HumbleCheckDao
import me.dougals.humblecheck.data.db.OwnedBookEntity
import me.dougals.humblecheck.data.db.ReadingStatusEntity
import me.dougals.humblecheck.data.sync.CalibreCatalogLoader
import me.dougals.humblecheck.data.sync.HumbleHttpClient
import me.dougals.humblecheck.data.sync.SyncPreferences

data class BundleItemUiModel(
  val entityId: Long,
  val matched: MatchedBundleItem,
  val bought: Boolean,
  val readingStatus: ReadingStatus = ReadingStatus.NONE,
  val matchedBookStatuses: Map<Long, ReadingStatus> = emptyMap(),
)

data class CheckedBundleDetail(
  val bundle: CheckedBundleEntity,
  val items: List<BundleItemUiModel>,
  val summary: BundleCheckSummary,
)

data class CheckedBundleOverview(
  val bundle: CheckedBundleEntity,
  val summary: BundleCheckSummary,
)

class HumbleCheckRepository(
  private val context: Context,
  private val dao: HumbleCheckDao,
  private val syncPreferences: SyncPreferences,
  private val httpClient: HumbleHttpClient,
) {
  private val json = Json { ignoreUnknownKeys = true }

  val ownedBooks: Flow<List<OwnedBook>> =
    dao.observeAllBooks().map { rows -> rows.map { it.toDomain() } }

  val readingRecords: Flow<List<ReadingRecord>> =
    dao.observeAllReadingStatuses().map { rows -> rows.map { it.toDomain() } }

  val checkedBundles: Flow<List<CheckedBundleEntity>> = dao.observeCheckedBundles()

  fun observeBundleDetail(bundleId: Long): Flow<CheckedBundleDetail?> =
    combine(
      dao.observeBundle(bundleId),
      dao.observeBundleItems(bundleId),
      dao.observeAllBooks(),
      dao.observeAllReadingStatuses(),
    ) { bundle, itemEntities, bookEntities, readingEntities ->
      if (bundle == null) return@combine null
      val bookMap = bookEntities.associateBy({ it.id }, { it.toDomain() })
      val readingRecords = readingEntities.map { it.toDomain() }
      val skipped = decodeSkippedMap(bundle.skippedJson)

      val uiItems =
        itemEntities.map { entity ->
          val ids = decodeLongList(entity.matchedBookIdsJson)
          val normItem = TitleNormalizer.norm(entity.title)
          val rawBooks = ids.mapNotNull { id -> bookMap[id] }
          val dedupedUnified =
            if (rawBooks.size > 1) {
              LibraryDeduplicator.unifyForDisplay(rawBooks)
            } else {
              rawBooks.map {
                LibraryDeduplicator.UnifiedBook(
                  primary = it,
                  sources = setOf(it.source),
                  allBookIds = listOf(it.id),
                  editionNumber = LibraryDeduplicator.extractEditionNumber(it),
                  bundleName = it.bundleName,
                  formats = it.formats,
                )
              }
            }
          val matches =
            dedupedUnified.map { unified ->
              MatchedBookInfo(
                book = unified.primary,
                titlesDiffer = normItem != TitleNormalizer.norm(unified.primary.title),
              )
            }
          val matchedBookStatuses =
            dedupedUnified.associate { unified ->
              unified.primary.id to
                (ReadingTracker.resolveForOwnedBook(unified, readingRecords)?.status ?: ReadingStatus.NONE)
            }
          val bundleItem =
            BundleItem(
              title = entity.title,
              itemKey = entity.itemKey,
              contentType = entity.contentType,
              edition = entity.edition,
              authors = entity.authors,
            )
          val readingStatus =
            ReadingTracker.resolveForBundleItem(bundleItem, readingRecords)?.status ?: ReadingStatus.NONE
          val bucket = runCatching { MatchBucket.valueOf(entity.bucket) }.getOrDefault(MatchBucket.NOT_IN_LIBRARY)
          val verdict = runCatching { ItemVerdict.valueOf(entity.verdict) }.getOrDefault(ItemVerdict.UNJUDGED)
          BundleItemUiModel(
            entityId = entity.id,
            matched =
              MatchedBundleItem(
                item = bundleItem,
                bucket = bucket,
                matches = matches,
                verdict = verdict,
              ),
            bought = entity.bought,
            readingStatus = readingStatus,
            matchedBookStatuses = matchedBookStatuses,
          )
        }

      val summary = BundleMatcher.summarize(uiItems.map { it.matched }, skipped)
      CheckedBundleDetail(bundle = bundle, items = uiItems, summary = summary)
    }

  suspend fun checkBundleUrl(rawUrl: String, ebooksOnly: Boolean): Long {
    val cleanUrl = extractFirstUrl(rawUrl) ?: rawUrl.trim()
    val html = httpClient.fetchHumbleBundleHtml(cleanUrl)
    val parsed = HumbleBundleParser.parseHtml(html)
    val bundleName = parsed.name?.takeIf { it.isNotBlank() } ?: cleanUrl
    return saveMatchedBundle(
      url = cleanUrl,
      bundleName = bundleName,
      items = parsed.items,
      ebooksOnly = ebooksOnly,
      warning = parsed.warning,
    )
  }

  suspend fun checkTitleList(bundleName: String, titlesText: String): Long {
    val parsed =
      HumbleBundleParser.parseTitleList(
        text = titlesText,
        bundleName = bundleName.ifBlank { "Manual title list" },
      )
    return saveMatchedBundle(
      url = null,
      bundleName = parsed.name ?: "Manual title list",
      items = parsed.items,
      ebooksOnly = false,
      warning = null,
    )
  }

  suspend fun rematchBundle(bundleId: Long) {
    val bundle = dao.getBundle(bundleId) ?: return
    val existingItems = dao.getBundleItems(bundleId)
    val previousVerdicts = existingItems.associate { it.title to it.verdict }
    val previousBought = existingItems.associate { it.title to it.bought }
    val rawItems =
      existingItems.map {
        BundleItem(
          title = it.title,
          itemKey = it.itemKey,
          contentType = it.contentType,
          edition = it.edition,
          authors = it.authors,
        )
      }
    val library = dao.getAllBooks().map { it.toDomain() }
    val matchResult = BundleMatcher.match(bundle.name, rawItems, library, ebooksOnly = false)
    val newEntities =
      matchResult.items.map { m ->
        BundleItemEntity(
          bundleId = bundleId,
          title = m.item.title,
          itemKey = m.item.itemKey,
          edition = m.item.edition,
          authors = m.item.authors,
          contentType = m.item.contentType,
          bucket = m.bucket.name,
          matchedBookIdsJson = json.encodeToString(m.matches.map { it.book.id }),
          verdict =
            if (m.bucket == MatchBucket.NOT_IN_LIBRARY) {
              ItemVerdict.UNJUDGED.name
            } else {
              previousVerdicts[m.item.title] ?: ItemVerdict.UNJUDGED.name
            },
          bought = previousBought[m.item.title] ?: false,
        )
      }
    dao.replaceBundleItems(bundleId, newEntities)
  }

  private suspend fun saveMatchedBundle(
    url: String?,
    bundleName: String,
    items: List<BundleItem>,
    ebooksOnly: Boolean,
    warning: String?,
  ): Long {
    val library = dao.getAllBooks().map { it.toDomain() }
    val result = BundleMatcher.match(bundleName, items, library, ebooksOnly = ebooksOnly)
    val bundleEntity =
      CheckedBundleEntity(
        url = url,
        name = result.bundleName,
        checkedAt = System.currentTimeMillis(),
        ebooksOnly = ebooksOnly,
        skippedJson = json.encodeToString(result.skippedByType),
        warning = warning,
        purchased = false,
      )
    val itemEntities =
      result.items.map { m ->
        BundleItemEntity(
          bundleId = 0,
          title = m.item.title,
          itemKey = m.item.itemKey,
          edition = m.item.edition,
          authors = m.item.authors,
          contentType = m.item.contentType,
          bucket = m.bucket.name,
          matchedBookIdsJson = json.encodeToString(m.matches.map { it.book.id }),
          verdict = ItemVerdict.UNJUDGED.name,
          bought = false,
        )
      }
    return dao.saveBundleWithItems(bundleEntity, itemEntities)
  }

  suspend fun setItemVerdict(itemEntityId: Long, verdict: ItemVerdict) {
    dao.updateItemVerdict(itemEntityId, verdict.name)
  }

  suspend fun setOwnedBookReadingStatus(
    unified: LibraryDeduplicator.UnifiedBook,
    status: ReadingStatus,
  ) {
    val existing = dao.getAllReadingStatuses().map { it.toDomain() }
    val plan =
      ReadingTracker.planStatusUpdate(
        title = unified.primary.title,
        authors = unified.primary.authors,
        editionNumber = unified.editionNumber,
        newStatus = status,
        existingRecords = existing,
        isBundleItem = false,
      )
    dao.applyReadingStatusUpdate(
      deleteKeys = plan.deleteKeys,
      upsert = plan.upsertRecord?.let { ReadingStatusEntity.fromDomain(it) },
    )
  }

  suspend fun setBundleItemReadingStatus(
    item: BundleItem,
    status: ReadingStatus,
  ) {
    val existing = dao.getAllReadingStatuses().map { it.toDomain() }
    val authorsList =
      item.authors?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
    val editionNumber =
      LibraryDeduplicator.extractEditionNumber(item.title, item.edition, item.itemKey)
    val plan =
      ReadingTracker.planStatusUpdate(
        title = item.title,
        authors = authorsList,
        editionNumber = editionNumber,
        newStatus = status,
        existingRecords = existing,
        isBundleItem = true,
      )
    dao.applyReadingStatusUpdate(
      deleteKeys = plan.deleteKeys,
      upsert = plan.upsertRecord?.let { ReadingStatusEntity.fromDomain(it) },
    )
  }

  suspend fun setReadingRecordStatus(
    record: ReadingRecord,
    status: ReadingStatus,
  ) {
    if (status == ReadingStatus.NONE) {
      dao.deleteReadingStatus(record.bookKey)
    } else {
      dao.upsertReadingStatus(
        ReadingStatusEntity.fromDomain(
          record.copy(status = status, updatedAt = System.currentTimeMillis())
        )
      )
    }
  }

  suspend fun restoreReadingRecord(record: ReadingRecord) {
    if (record.status == ReadingStatus.NONE) {
      dao.deleteReadingStatus(record.bookKey)
    } else {
      dao.upsertReadingStatus(ReadingStatusEntity.fromDomain(record))
    }
  }

  suspend fun markItemsPurchased(bundleId: Long, itemEntityIds: List<Long>): Int {
    if (itemEntityIds.isEmpty()) return 0
    val items = dao.getBundleItems(bundleId).filter { it.id in itemEntityIds }
    if (items.isEmpty()) return 0
    val bundle = dao.getBundle(bundleId)

    val existingPurchaseKeys =
      dao.getBooksBySource(BookSource.BUNDLE_PURCHASE.name)
        .map { TitleNormalizer.norm(it.title) }
        .toHashSet()

    val toInsert = mutableListOf<OwnedBookEntity>()
    for (item in items) {
      val norm = TitleNormalizer.norm(item.title)
      if (norm.isNotEmpty() && existingPurchaseKeys.add(norm)) {
        val authorsList =
          item.authors?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        toInsert.add(
          OwnedBookEntity(
            source = BookSource.BUNDLE_PURCHASE.name,
            externalId = item.itemKey,
            title = item.title,
            authorsJoined = OwnedBookEntity.joinAuthors(authorsList),
            pubDate = item.edition,
            bundleId = bundleId,
            bundleName = bundle?.name,
          )
        )
      }
    }

    if (toInsert.isNotEmpty()) {
      dao.insertBooks(toInsert)
    }
    dao.updateItemsBought(items.map { it.id }, bought = true)
    dao.updateBundlePurchased(bundleId, purchased = true)
    return toInsert.size
  }

  suspend fun deleteBundle(bundleId: Long) {
    dao.deleteBundle(bundleId)
  }

  suspend fun addManualBook(title: String, authors: String, pubDate: String?) {
    val cleanTitle = title.trim()
    if (cleanTitle.isEmpty()) return
    val authorList =
      authors.split(",", "&", ";").map { it.trim() }.filter { it.isNotEmpty() }
    dao.insertBook(
      OwnedBookEntity(
        source = BookSource.MANUAL.name,
        title = cleanTitle,
        authorsJoined = OwnedBookEntity.joinAuthors(authorList),
        pubDate = pubDate?.trim()?.takeIf { it.isNotEmpty() },
      )
    )
  }

  suspend fun deleteBook(bookId: Long) {
    dao.deleteBookById(bookId)
  }

  suspend fun deduplicateSources(): LibraryDeduplicator.DedupePlan {
    val allBooks = dao.getAllBooks().map { it.toDomain() }
    val plan = LibraryDeduplicator.buildDedupePlan(allBooks)
    if (plan.duplicateIdsToRemove.isNotEmpty()) {
      dao.deleteBooksByIds(plan.duplicateIdsToRemove)
    }
    return plan
  }

  /**
   * Finds BUNDLE_PURCHASE overlay books that are now present in the synced Calibre snapshot.
   */
  suspend fun countReconcilablePurchases(): Int {
    return findReconcilablePurchaseIds().size
  }

  suspend fun reconcilePurchasedWithCalibre(): Int {
    val ids = findReconcilablePurchaseIds()
    if (ids.isNotEmpty()) {
      dao.deleteBooksByIds(ids)
    }
    return ids.size
  }

  private suspend fun findReconcilablePurchaseIds(): List<Long> {
    val syncedBases =
      (dao.getBooksBySource(BookSource.CALIBRE_SNAPSHOT.name) +
          dao.getBooksBySource(BookSource.HUMBLE_ACCOUNT.name))
        .map { TitleNormalizer.base(it.title) }
        .filter { it.isNotEmpty() }
        .toHashSet()
    if (syncedBases.isEmpty()) return emptyList()
    return dao.getBooksBySource(BookSource.BUNDLE_PURCHASE.name)
      .filter { TitleNormalizer.base(it.title) in syncedBases }
      .map { it.id }
  }

  // --- Humble Bundle Account Sync ---

  data class HumbleSyncSummary(
    val ordersScanned: Int,
    val ebooksImported: Int,
    val skippedNonEbooks: Int,
  )

  suspend fun syncHumbleAccountWithCookie(
    rawCookieInput: String,
    userAgent: String? = null,
    saveSession: Boolean = true,
    onProgress: (String) -> Unit = {},
  ): HumbleSyncSummary =
    withContext(Dispatchers.IO) {
      val cookieHeader = HumbleOrdersParser.normalizeCookieHeader(rawCookieInput)
      if (cookieHeader.isBlank()) {
        throw IllegalArgumentException("Session cookie cannot be empty.")
      }
      onProgress("Fetching Humble order list...")
      val keysJson = httpClient.fetchHumbleUserOrderList(cookieHeader, userAgent)
      val gamekeys = HumbleOrdersParser.parseGamekeys(keysJson)
      if (gamekeys.isEmpty()) {
        if (saveSession) syncPreferences.saveHumbleSession(cookieHeader, userAgent)
        dao.replaceHumbleAccountSnapshot(emptyList())
        syncPreferences.recordHumbleSyncResult("0 orders found")
        return@withContext HumbleSyncSummary(0, 0, 0)
      }

      val batches = mutableListOf<String>()
      val chunks = gamekeys.chunked(40)
      chunks.forEachIndexed { idx, chunk ->
        val done = (idx * 40).coerceAtMost(gamekeys.size)
        onProgress("Fetching orders $done / ${gamekeys.size}...")
        batches.add(httpClient.fetchHumbleOrdersBatch(chunk, cookieHeader, userAgent))
      }

      saveHumbleSyncFromBatches(
        orderBatchesJson = batches,
        cookieHeader = if (saveSession) cookieHeader else null,
        userAgent = userAgent,
      )
    }

  suspend fun syncHumbleAccountFromSavedSession(
    onProgress: (String) -> Unit = {},
  ): HumbleSyncSummary {
    val settings = syncPreferences.settings.first()
    val cookie = syncPreferences.getHumbleCookie()
    if (cookie.isBlank()) {
      throw IllegalStateException("No saved Humble session. Sign in to Humble first.")
    }
    return syncHumbleAccountWithCookie(
      rawCookieInput = cookie,
      userAgent = settings.humbleUserAgent,
      saveSession = false,
      onProgress = onProgress,
    )
  }

  suspend fun saveHumbleSyncFromBatches(
    orderBatchesJson: List<String>,
    cookieHeader: String?,
    userAgent: String?,
  ): HumbleSyncSummary =
    withContext(Dispatchers.IO) {
      var ordersScanned = 0
      var skippedNonEbooks = 0
      val rawBooks = mutableListOf<ImportedBookRecord>()

      for (batchJson in orderBatchesJson) {
        val parsed = HumbleOrdersParser.parseOrdersBatch(batchJson)
        ordersScanned += parsed.ordersScanned
        skippedNonEbooks += parsed.skippedNonEbooks
        rawBooks.addAll(parsed.ebooks)
      }

      val deduped = HumbleOrdersParser.deduplicateEbooks(rawBooks)
      val entities =
        deduped.map { r ->
          OwnedBookEntity(
            source = BookSource.HUMBLE_ACCOUNT.name,
            externalId = r.externalId,
            title = r.title,
            authorsJoined = OwnedBookEntity.joinAuthors(r.authors),
            pubDate = r.pubDate,
            bundleName = r.bundleName,
            formatsJoined = OwnedBookEntity.joinFormats(r.formats),
          )
        }
      dao.replaceHumbleAccountSnapshot(entities)

      if (!cookieHeader.isNullOrBlank()) {
        syncPreferences.saveHumbleSession(cookieHeader, userAgent)
      }
      val msg = "Synced ${deduped.size} ebooks from $ordersScanned orders"
      syncPreferences.recordHumbleSyncResult(msg)

      HumbleSyncSummary(
        ordersScanned = ordersScanned,
        ebooksImported = deduped.size,
        skippedNonEbooks = skippedNonEbooks,
      )
    }

  suspend fun signOutHumbleAccount(clearCachedBooks: Boolean) {
    syncPreferences.clearHumbleSession()
    if (clearCachedBooks) {
      dao.deleteBooksBySource(BookSource.HUMBLE_ACCOUNT.name)
      syncPreferences.recordHumbleSyncResult("Signed out & cleared cached books")
    }
  }

  // --- Sync Operations ---

  suspend fun importFromSafUri(uri: Uri, persistPermission: Boolean = true): Int =
    withContext(Dispatchers.IO) {
      if (persistPermission) {
        runCatching {
          context.contentResolver.takePersistableUriPermission(
            uri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION,
          )
        }
      }
      val displayName = queryDisplayName(uri)
      val records =
        context.contentResolver.openInputStream(uri)?.use { stream ->
          CalibreCatalogLoader.loadFromStream(context, stream, displayName)
        } ?: throw IllegalStateException("Unable to open selected file.")

      applyCalibreSnapshot(records)
      syncPreferences.saveSafSource(uri.toString(), displayName)
      val label = displayName ?: "Local file"
      syncPreferences.recordSyncResult(
        source = "File ($label)",
        message = "Imported ${records.size} books",
      )
      records.size
    }

  suspend fun syncFromSavedSafFile(): Int {
    val settings = syncPreferences.settings.first()
    val uriStr = settings.safUri ?: throw IllegalStateException("No local catalog file configured.")
    return importFromSafUri(Uri.parse(uriStr), persistPermission = false)
  }

  suspend fun syncFromWebDav(): Int =
    withContext(Dispatchers.IO) {
      val settings = syncPreferences.settings.first()
      val url = settings.webDavUrl.trim()
      if (url.isBlank()) throw IllegalStateException("No WebDAV / Nextcloud URL configured.")
      val password = syncPreferences.getWebDavPassword()
      val fileHint = Uri.parse(url).lastPathSegment
      val records =
        httpClient.downloadCatalog(url, settings.webDavUsername, password) { stream ->
          CalibreCatalogLoader.loadFromStream(context, stream, fileHint)
        }
      applyCalibreSnapshot(records)
      syncPreferences.recordSyncResult(
        source = "WebDAV / URL",
        message = "Synced ${records.size} books",
      )
      records.size
    }

  private suspend fun applyCalibreSnapshot(records: List<ImportedBookRecord>) {
    val entities =
      records.map { r ->
        OwnedBookEntity(
          source = BookSource.CALIBRE_SNAPSHOT.name,
          externalId = r.externalId,
          title = r.title,
          authorsJoined = OwnedBookEntity.joinAuthors(r.authors),
          pubDate = r.pubDate,
          formatsJoined = OwnedBookEntity.joinFormats(r.formats),
        )
      }
    dao.replaceCalibreSnapshot(entities)
  }

  private fun queryDisplayName(uri: Uri): String? =
    runCatching {
      context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) c.getString(0) else null
      }
    }.getOrNull()

  private fun decodeSkippedMap(raw: String): Map<String, Int> =
    runCatching { json.decodeFromString<Map<String, Int>>(raw) }.getOrDefault(emptyMap())

  private fun decodeLongList(raw: String): List<Long> =
    runCatching { json.decodeFromString<List<Long>>(raw) }.getOrDefault(emptyList())

  companion object {
    private val URL_REGEX = Regex("""https?://\S+""")

    fun extractFirstUrl(text: String): String? =
      URL_REGEX.find(text)?.value?.trimEnd('.', ',', ')', ']', '"', '\'')
  }
}
