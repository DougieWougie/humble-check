package me.dougals.humblecheck.ui.library

import android.app.Application
import android.net.Uri
import android.webkit.CookieManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import me.dougals.humblecheck.HumbleCheckApp
import me.dougals.humblecheck.UiMessage
import me.dougals.humblecheck.core.BookSource
import me.dougals.humblecheck.core.BundleGrouper
import me.dougals.humblecheck.core.LibraryDeduplicator
import me.dougals.humblecheck.core.ReadingStatus
import me.dougals.humblecheck.core.ReadingTracker
import me.dougals.humblecheck.data.HumbleCheckRepository
import me.dougals.humblecheck.data.sync.CatalogSyncWorker
import me.dougals.humblecheck.data.sync.SyncSettings

enum class LibraryFilter {
  ALL,
  CALIBRE,
  HUMBLE,
  HUMBLE_ONLY,
  PURCHASED,
  MANUAL,
}

data class LibraryBookItem(
  val unified: LibraryDeduplicator.UnifiedBook,
  val readingStatus: ReadingStatus = ReadingStatus.NONE,
)

data class LibraryUiState(
  val displayedBooks: List<LibraryBookItem> = emptyList(),
  val groupedBooks: List<BundleGrouper.BundleGroup> = emptyList(),
  val groupByBundle: Boolean = false,
  val expandedBundleKeys: Set<String> = emptySet(),
  val uniqueCount: Int = 0,
  val calibreCount: Int = 0,
  val humbleCount: Int = 0,
  val humbleOnlyCount: Int = 0,
  val purchasedCount: Int = 0,
  val manualCount: Int = 0,
  val searchQuery: String = "",
  val filter: LibraryFilter = LibraryFilter.ALL,
  val syncSettings: SyncSettings = SyncSettings(),
  val isSyncing: Boolean = false,
  val duplicateCount: Int = 0,
  val differentEditionOverlapCount: Int = 0,
)

class LibraryViewModel(application: Application) : AndroidViewModel(application) {
  private val app = application as HumbleCheckApp
  private val repository = app.repository
  private val syncPrefs = app.syncPreferences

  private data class LocalState(
    val searchQuery: String = "",
    val filter: LibraryFilter = LibraryFilter.ALL,
    val groupByBundle: Boolean = false,
    val expandedBundleKeys: Set<String> = emptySet(),
    val isSyncing: Boolean = false,
  )

  /** Everything derived from the books alone, so typing and filtering don't recompute it. */
  private data class Catalog(
    val byFilter: Map<LibraryFilter, List<LibraryDeduplicator.UnifiedBook>>,
    val statuses: Map<LibraryDeduplicator.UnifiedBook, ReadingStatus>,
    val dedupePlan: LibraryDeduplicator.DedupePlan,
  )

  private val local = MutableStateFlow(LocalState())

  private val catalog =
    combine(repository.ownedBooks, repository.readingRecords) { allBooks, readingRecords ->
        fun unified(source: BookSource) =
          LibraryDeduplicator.unifyForDisplay(allBooks.filter { it.source == source })

        val byFilter =
          mapOf(
            LibraryFilter.ALL to LibraryDeduplicator.unifyForDisplay(allBooks),
            LibraryFilter.CALIBRE to unified(BookSource.CALIBRE_SNAPSHOT),
            LibraryFilter.HUMBLE to unified(BookSource.HUMBLE_ACCOUNT),
            LibraryFilter.HUMBLE_ONLY to
              LibraryDeduplicator.unifyForDisplay(LibraryDeduplicator.humbleOnlyBooks(allBooks)),
            LibraryFilter.PURCHASED to unified(BookSource.BUNDLE_PURCHASE),
            LibraryFilter.MANUAL to unified(BookSource.MANUAL),
          )
        Catalog(
          byFilter = byFilter,
          statuses =
            byFilter.values.flatten().distinct().associateWith {
              ReadingTracker.resolveForOwnedBook(it, readingRecords)?.status ?: ReadingStatus.NONE
            },
          dedupePlan = LibraryDeduplicator.buildDedupePlan(allBooks),
        )
      }
      .flowOn(Dispatchers.Default)

  val uiState: StateFlow<LibraryUiState> =
    combine(catalog, syncPrefs.settings, local) { books, settings, st ->
        val query = st.searchQuery.trim().lowercase()
        val baseList = books.byFilter.getValue(st.filter)
        val matching =
          if (query.isEmpty()) {
            baseList
          } else {
            baseList.filter { item ->
              item.primary.title.lowercase().contains(query) ||
                item.primary.authors.any { it.lowercase().contains(query) } ||
                item.bundleName?.lowercase()?.contains(query) == true ||
                item.formats.any { it.lowercase().contains(query) }
            }
          }
        val filtered =
          matching.map { LibraryBookItem(it, books.statuses[it] ?: ReadingStatus.NONE) }

        val grouped =
          if (st.groupByBundle) {
            BundleGrouper.group(
              filtered.map { BundleGrouper.BookWithStatus(it.unified, it.readingStatus) }
            )
          } else {
            emptyList()
          }

        fun count(filter: LibraryFilter) = books.byFilter.getValue(filter).size

        LibraryUiState(
          displayedBooks = filtered,
          groupedBooks = grouped,
          groupByBundle = st.groupByBundle,
          expandedBundleKeys = st.expandedBundleKeys,
          uniqueCount = count(LibraryFilter.ALL),
          calibreCount = count(LibraryFilter.CALIBRE),
          humbleCount = count(LibraryFilter.HUMBLE),
          humbleOnlyCount = count(LibraryFilter.HUMBLE_ONLY),
          purchasedCount = count(LibraryFilter.PURCHASED),
          manualCount = count(LibraryFilter.MANUAL),
          searchQuery = st.searchQuery,
          filter = st.filter,
          syncSettings = settings,
          isSyncing = st.isSyncing,
          duplicateCount = books.dedupePlan.duplicateIdsToRemove.size,
          differentEditionOverlapCount = books.dedupePlan.keptDifferentEditionCount,
        )
      }
      .stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = LibraryUiState(),
      )

  fun onSearchChanged(query: String) {
    local.update { it.copy(searchQuery = query) }
  }

  fun onFilterChanged(filter: LibraryFilter) {
    local.update { it.copy(filter = filter) }
  }

  fun setGroupByBundle(enabled: Boolean) {
    local.update { it.copy(groupByBundle = enabled) }
  }

  fun toggleBundleExpanded(groupKey: String) {
    local.update { st ->
      val next =
        if (groupKey in st.expandedBundleKeys) st.expandedBundleKeys - groupKey
        else st.expandedBundleKeys + groupKey
      st.copy(expandedBundleKeys = next)
    }
  }

  private fun notify(text: String, undo: (suspend () -> Unit)? = null) {
    app.messages.trySend(UiMessage(text, undo))
  }

  fun importSafUri(uri: Uri) {
    runSync {
      val count = repository.importFromSafUri(uri)
      "Imported $count books from local file."
    }
  }

  fun resyncSavedSafFile() {
    runSync {
      val count = repository.syncFromSavedSafFile()
      "Refreshed $count books from saved file."
    }
  }

  fun saveAndSyncWebDav(url: String, username: String, password: String?, syncNow: Boolean) {
    viewModelScope.launch {
      syncPrefs.saveWebDavConfig(url, username, password)
      if (syncNow) {
        syncWebDav()
      } else {
        notify("WebDAV settings saved.")
      }
    }
  }

  fun syncWebDav() {
    runSync {
      val count = repository.syncFromWebDav()
      "Synced $count books from WebDAV / URL."
    }
  }

  fun applyPastedCookieForWebView(rawCookie: String, saveSession: Boolean, onReady: () -> Unit) {
    viewModelScope.launch {
      val normalized = me.dougals.humblecheck.core.HumbleOrdersParser.normalizeCookieHeader(rawCookie)
      if (normalized.isBlank()) {
        notify("Session cookie cannot be empty.")
        return@launch
      }
      val cm = CookieManager.getInstance()
      cm.setAcceptCookie(true)
      for (part in normalized.split(";")) {
        val trimmed = part.trim()
        if (trimmed.contains("=")) {
          cm.setCookie("https://www.humblebundle.com", "$trimmed; Path=/; Secure")
        }
      }
      cm.flush()
      // The WebView now holds the cookie; unticked, the sync screen removes it again on leaving.
      syncPrefs.setHumbleSignedIn(saveSession)
      onReady()
    }
  }

  fun onHumbleWebViewSynced(summary: HumbleCheckRepository.HumbleSyncSummary) {
    notify(
      "Synced ${summary.ebooksImported} Humble ebooks (${summary.skippedNonEbooks} non-ebooks skipped)."
    )
  }

  fun signOutHumble(clearCachedBooks: Boolean) {
    viewModelScope.launch {
      runCatching { CookieManager.getInstance().removeAllCookies(null) }
      repository.signOutHumbleAccount(clearCachedBooks)
      notify(
        if (clearCachedBooks) "Signed out of Humble and cleared cached ebooks."
        else "Signed out of Humble (cached ebooks kept offline)."
      )
    }
  }

  fun setAutoSyncWifi(enabled: Boolean) {
    viewModelScope.launch {
      syncPrefs.setAutoSyncWifi(enabled)
      CatalogSyncWorker.schedule(app, enabled)
    }
  }

  fun addManualBook(title: String, authors: String, pubDate: String?) {
    viewModelScope.launch {
      repository.addManualBook(title, authors, pubDate)
      notify("Added \"$title\" to library.")
    }
  }

  fun deleteBook(bookId: Long) {
    viewModelScope.launch {
      repository.deleteBook(bookId)?.let { notify("Book removed.", it) }
    }
  }

  fun setReadingStatus(unified: LibraryDeduplicator.UnifiedBook, status: ReadingStatus) {
    viewModelScope.launch {
      repository.setOwnedBookReadingStatus(unified, status)
    }
  }

  fun deduplicateSources() {
    viewModelScope.launch {
      val plan = repository.deduplicateSources()
      val removed = plan.duplicateIdsToRemove.size
      val keptMsg =
        if (plan.keptDifferentEditionCount > 0) {
          " Kept ${plan.keptDifferentEditionCount} title(s) with different editions."
        } else {
          ""
        }
      notify("Removed $removed redundant Purchased entry(s) already synced in Calibre/Humble.$keptMsg")
    }
  }

  private fun runSync(block: suspend () -> String) {
    if (local.value.isSyncing) return
    local.update { it.copy(isSyncing = true) }
    viewModelScope.launch {
      runCatching { block() }
        .onSuccess { notify(it) }
        .onFailure { notify(it.message ?: "Sync failed.") }
      local.update { it.copy(isSyncing = false) }
    }
  }
}
