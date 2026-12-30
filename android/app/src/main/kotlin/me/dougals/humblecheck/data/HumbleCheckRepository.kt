package me.dougals.humblecheck.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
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
import me.dougals.humblecheck.core.HumbleUrls
import me.dougals.humblecheck.core.ImportedBookRecord
import me.dougals.humblecheck.core.ItemVerdict
import me.dougals.humblecheck.core.LibraryDeduplicator
import me.dougals.humblecheck.core.MatchedBundleItem
import me.dougals.humblecheck.core.OwnedBook
import me.dougals.humblecheck.core.ReadingRecord
import me.dougals.humblecheck.core.ReadingStatus
import me.dougals.humblecheck.core.ReadingTracker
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
      ) { bundle, items, books, readings ->
        bundle?.let { assembleBundleDetail(it, items, books, readings) }
      }
      .flowOn(Dispatchers.Default)

  suspend fun checkBundleUrl(rawUrl: String, ebooksOnly: Boolean): Long {
    val cleanUrl = extractFirstUrl(rawUrl) ?: rawUrl.trim()
    require(HumbleUrls.isHumbleUrl(cleanUrl)) {
      "Only https://www.humblebundle.com links can be checked."
    }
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
        .map { LibraryDeduplicator.purchaseKey(it.title, it.pubDate, it.externalId) }
        .toHashSet()

    val toInsert = mutableListOf<OwnedBookEntity>()
    for (item in items) {
      val key = LibraryDeduplicator.purchaseKey(item.title, item.edition, item.itemKey)
      if (key.isNotEmpty() && existingPurchaseKeys.add(key)) {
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

  /** Deletes a check and returns the action that restores it. */
  suspend fun deleteBundle(bundleId: Long): (suspend () -> Unit)? {
    val bundle = dao.getBundle(bundleId) ?: return null
    val items = dao.getBundleItems(bundleId)
    dao.deleteBundle(bundleId)
    return { dao.saveBundleWithItems(bundle, items) }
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

  /** Deletes a book and returns the action that restores it. */
  suspend fun deleteBook(bookId: Long): (suspend () -> Unit)? {
    val book = dao.getBook(bookId) ?: return null
    dao.deleteBookById(bookId)
    return { dao.insertBook(book) }
  }

  suspend fun deduplicateSources(): LibraryDeduplicator.DedupePlan {
    val allBooks = dao.getAllBooks().map { it.toDomain() }
    val plan = LibraryDeduplicator.buildDedupePlan(allBooks)
    if (plan.duplicateIdsToRemove.isNotEmpty()) {
      dao.deleteBooksByIds(plan.duplicateIdsToRemove)
    }
    return plan
  }

  // --- Humble Bundle Account Sync ---

  data class HumbleSyncSummary(
    val ordersScanned: Int,
    val ebooksImported: Int,
    val skippedNonEbooks: Int,
  )

  suspend fun saveHumbleSyncFromBatches(
    orderBatchesJson: List<String>,
    staySignedIn: Boolean,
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

      syncPreferences.setHumbleSignedIn(staySignedIn)
      val msg = "Synced ${deduped.size} ebooks from $ordersScanned orders"
      syncPreferences.recordHumbleSyncResult(msg)

      HumbleSyncSummary(
        ordersScanned = ordersScanned,
        ebooksImported = deduped.size,
        skippedNonEbooks = skippedNonEbooks,
      )
    }

  suspend fun signOutHumbleAccount(clearCachedBooks: Boolean) {
    syncPreferences.setHumbleSignedIn(false)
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
          CalibreCatalogLoader.loadFromStream(context.cacheDir, stream, displayName)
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
          CalibreCatalogLoader.loadFromStream(context.cacheDir, stream, fileHint)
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

  companion object {
    private val URL_REGEX = Regex("""https?://\S+""")

    fun extractFirstUrl(text: String): String? =
      URL_REGEX.find(text)?.value?.trimEnd('.', ',', ')', ']', '"', '\'')
  }
}
