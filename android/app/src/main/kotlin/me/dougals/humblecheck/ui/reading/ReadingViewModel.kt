package me.dougals.humblecheck.ui.reading

import android.app.Application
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
import me.dougals.humblecheck.core.ReadingRecord
import me.dougals.humblecheck.core.ReadingStatus
import me.dougals.humblecheck.core.ReadingTracker

enum class ReadingListFilter {
  PLAN_TO_READ,
  READ,
  ALL,
}

data class ReadingUndoEvent(
  val message: String,
  val previousRecord: ReadingRecord,
)

data class ReadingUiState(
  val items: List<ReadingTracker.TrackedBookItem> = emptyList(),
  val planToReadCount: Int = 0,
  val readCount: Int = 0,
  val totalTrackedCount: Int = 0,
  val filter: ReadingListFilter = ReadingListFilter.PLAN_TO_READ,
  val humbleOnly: Boolean = false,
  val searchQuery: String = "",
  val undoEvent: ReadingUndoEvent? = null,
)

class ReadingViewModel(application: Application) : AndroidViewModel(application) {
  private val repository = (application as HumbleCheckApp).repository

  private data class LocalState(
    val filter: ReadingListFilter = ReadingListFilter.PLAN_TO_READ,
    val humbleOnly: Boolean = false,
    val searchQuery: String = "",
    val undoEvent: ReadingUndoEvent? = null,
  )

  private val local = MutableStateFlow(LocalState())

  val uiState: StateFlow<ReadingUiState> =
    combine(
        combine(repository.readingRecords, repository.ownedBooks, ReadingTracker::buildReadingList)
          .flowOn(Dispatchers.Default),
        local,
      ) { allTracked, st ->
        val planToReadCount = allTracked.count { it.record.status == ReadingStatus.PLAN_TO_READ }
        val readCount = allTracked.count { it.record.status == ReadingStatus.READ }
        val query = st.searchQuery.trim().lowercase()

        val filtered =
          allTracked
            .filter { item ->
              when (st.filter) {
                ReadingListFilter.PLAN_TO_READ -> item.record.status == ReadingStatus.PLAN_TO_READ
                ReadingListFilter.READ -> item.record.status == ReadingStatus.READ
                ReadingListFilter.ALL -> true
              }
            }
            .filter { item -> !st.humbleOnly || item.isHumble }
            .filter { item ->
              query.isEmpty() ||
                item.title.lowercase().contains(query) ||
                item.authors.any { it.lowercase().contains(query) }
            }

        ReadingUiState(
          items = filtered,
          planToReadCount = planToReadCount,
          readCount = readCount,
          totalTrackedCount = allTracked.size,
          filter = st.filter,
          humbleOnly = st.humbleOnly,
          searchQuery = st.searchQuery,
          undoEvent = st.undoEvent,
        )
      }
      .stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ReadingUiState(),
      )

  fun onFilterChanged(filter: ReadingListFilter) {
    local.update { it.copy(filter = filter) }
  }

  fun onHumbleOnlyChanged(enabled: Boolean) {
    local.update { it.copy(humbleOnly = enabled) }
  }

  fun onSearchChanged(query: String) {
    local.update { it.copy(searchQuery = query) }
  }

  fun setStatus(item: ReadingTracker.TrackedBookItem, newStatus: ReadingStatus) {
    val previous = item.record
    if (previous.status == newStatus) return
    val message =
      when (newStatus) {
        ReadingStatus.READ -> "Marked \"${item.title}\" as read."
        ReadingStatus.PLAN_TO_READ -> "Moved \"${item.title}\" to Plan to Read."
        ReadingStatus.NONE -> "Removed \"${item.title}\" from reading list."
      }
    viewModelScope.launch {
      repository.setReadingRecordStatus(previous, newStatus)
      local.update { it.copy(undoEvent = ReadingUndoEvent(message, previous)) }
    }
  }

  fun undoLastChange() {
    val event = local.value.undoEvent ?: return
    local.update { it.copy(undoEvent = null) }
    viewModelScope.launch {
      repository.restoreReadingRecord(event.previousRecord)
    }
  }

  fun clearUndoEvent() {
    local.update { it.copy(undoEvent = null) }
  }
}
