package me.dougals.humblecheck.ui.library

import android.app.Application
import android.net.Uri
import android.webkit.CookieManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import me.dougals.humblecheck.HumbleCheckApp
import me.dougals.humblecheck.core.BookSource
import me.dougals.humblecheck.core.LibraryDeduplicator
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

data class LibraryUiState(
  val displayedBooks: List<LibraryDeduplicator.UnifiedBook> = emptyList(),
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
  val statusMessage: String? = null,
  val errorMessage: String? = null,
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
    val isSyncing: Boolean = false,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
  )

  private val local = MutableStateFlow(LocalState())

  val uiState: StateFlow<LibraryUiState> =
    combine(repository.ownedBooks, syncPrefs.settings, local) { allBooks, settings, st ->
        val query = st.searchQuery.trim().lowercase()
        val unifiedAll = LibraryDeduplicator.unifyForDisplay(allBooks)
        val humbleOnly = LibraryDeduplicator.humbleOnlyBooks(allBooks)
        val dedupePlan = LibraryDeduplicator.buildDedupePlan(allBooks)

        val baseList: List<LibraryDeduplicator.UnifiedBook> =
          when (st.filter) {
            LibraryFilter.ALL -> unifiedAll
            LibraryFilter.CALIBRE ->
              allBooks
                .filter { it.source == BookSource.CALIBRE_SNAPSHOT }
                .map { LibraryDeduplicator.UnifiedBook(it, setOf(it.source), listOf(it.id)) }
            LibraryFilter.HUMBLE ->
              allBooks
                .filter { it.source == BookSource.HUMBLE_ACCOUNT }
                .map { LibraryDeduplicator.UnifiedBook(it, setOf(it.source), listOf(it.id)) }
            LibraryFilter.HUMBLE_ONLY ->
              humbleOnly.map { LibraryDeduplicator.UnifiedBook(it, setOf(it.source), listOf(it.id)) }
            LibraryFilter.PURCHASED ->
              allBooks
                .filter { it.source == BookSource.BUNDLE_PURCHASE }
                .map { LibraryDeduplicator.UnifiedBook(it, setOf(it.source), listOf(it.id)) }
            LibraryFilter.MANUAL ->
              allBooks
                .filter { it.source == BookSource.MANUAL }
                .map { LibraryDeduplicator.UnifiedBook(it, setOf(it.source), listOf(it.id)) }
          }

        val filtered =
          if (query.isEmpty()) {
            baseList
          } else {
            baseList.filter { item ->
              item.primary.title.lowercase().contains(query) ||
                item.primary.authors.any { it.lowercase().contains(query) }
            }
          }

        LibraryUiState(
          displayedBooks = filtered,
          uniqueCount = unifiedAll.size,
          calibreCount = allBooks.count { it.source == BookSource.CALIBRE_SNAPSHOT },
          humbleCount = allBooks.count { it.source == BookSource.HUMBLE_ACCOUNT },
          humbleOnlyCount = humbleOnly.size,
          purchasedCount = allBooks.count { it.source == BookSource.BUNDLE_PURCHASE },
          manualCount = allBooks.count { it.source == BookSource.MANUAL },
          searchQuery = st.searchQuery,
          filter = st.filter,
          syncSettings = settings,
          isSyncing = st.isSyncing,
          statusMessage = st.statusMessage,
          errorMessage = st.errorMessage,
          duplicateCount = dedupePlan.duplicateIdsToRemove.size,
          differentEditionOverlapCount = dedupePlan.keptDifferentEditionCount,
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

  fun clearMessages() {
    local.update { it.copy(statusMessage = null, errorMessage = null) }
  }

  fun importSafUri(uri: Uri) {
    runSync("Importing catalog...") {
      val count = repository.importFromSafUri(uri)
      "Imported $count books from local file."
    }
  }

  fun resyncSavedSafFile() {
    runSync("Re-syncing local file...") {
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
        local.update { it.copy(statusMessage = "WebDAV settings saved.", errorMessage = null) }
      }
    }
  }

  fun syncWebDav() {
    runSync("Syncing from WebDAV...") {
      val count = repository.syncFromWebDav()
      "Synced $count books from WebDAV / URL."
    }
  }

  fun applyPastedCookieForWebView(rawCookie: String, saveSession: Boolean, onReady: () -> Unit) {
    viewModelScope.launch {
      val normalized = me.dougals.humblecheck.core.HumbleOrdersParser.normalizeCookieHeader(rawCookie)
      if (normalized.isBlank()) {
        local.update { it.copy(errorMessage = "Session cookie cannot be empty.") }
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
      if (saveSession) {
        syncPrefs.saveHumbleSession(normalized, null)
      }
      onReady()
    }
  }

  fun onHumbleWebViewSynced(summary: HumbleCheckRepository.HumbleSyncSummary) {
    local.update {
      it.copy(
        errorMessage = null,
        statusMessage =
          "Synced ${summary.ebooksImported} Humble ebooks (${summary.skippedNonEbooks} non-ebooks skipped).",
      )
    }
  }

  fun signOutHumble(clearCachedBooks: Boolean) {
    viewModelScope.launch {
      runCatching { CookieManager.getInstance().removeAllCookies(null) }
      repository.signOutHumbleAccount(clearCachedBooks)
      local.update {
        it.copy(
          statusMessage =
            if (clearCachedBooks) "Signed out of Humble and cleared cached ebooks."
            else "Signed out of Humble (cached ebooks kept offline).",
          errorMessage = null,
        )
      }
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
      local.update { it.copy(statusMessage = "Added \"$title\" to library.") }
    }
  }

  fun deleteBook(bookId: Long) {
    viewModelScope.launch {
      repository.deleteBook(bookId)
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
      local.update {
        it.copy(
          statusMessage = "Removed $removed duplicate Humble/Purchased entries already in Calibre.$keptMsg",
          errorMessage = null,
        )
      }
    }
  }

  private fun runSync(pendingMessage: String, block: suspend () -> String) {
    if (local.value.isSyncing) return
    viewModelScope.launch {
      local.update { it.copy(isSyncing = true, statusMessage = pendingMessage, errorMessage = null) }
      runCatching { block() }
        .onSuccess { msg ->
          local.update {
            it.copy(
              isSyncing = false,
              statusMessage = msg,
              errorMessage = null,
            )
          }
        }
        .onFailure { err ->
          local.update {
            it.copy(
              isSyncing = false,
              statusMessage = null,
              errorMessage = err.message ?: "Sync failed.",
            )
          }
        }
    }
  }
}
