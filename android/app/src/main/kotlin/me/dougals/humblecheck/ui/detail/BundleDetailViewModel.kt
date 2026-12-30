package me.dougals.humblecheck.ui.detail

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import me.dougals.humblecheck.HumbleCheckApp
import me.dougals.humblecheck.core.BundleItem
import me.dougals.humblecheck.core.ItemVerdict
import me.dougals.humblecheck.core.ReadingStatus
import me.dougals.humblecheck.data.CheckedBundleDetail

sealed interface BundleDetailState {
  data object Loading : BundleDetailState

  data object Missing : BundleDetailState

  data class Loaded(val detail: CheckedBundleDetail) : BundleDetailState
}

class BundleDetailViewModel(
  application: Application,
  private val bundleId: Long,
) : AndroidViewModel(application) {
  private val repository = (application as HumbleCheckApp).repository

  val state: StateFlow<BundleDetailState> =
    repository
      .observeBundleDetail(bundleId)
      .map { if (it == null) BundleDetailState.Missing else BundleDetailState.Loaded(it) }
      .stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = BundleDetailState.Loading,
      )

  private val _statusMessage = MutableStateFlow<String?>(null)
  val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

  fun clearStatusMessage() {
    _statusMessage.value = null
  }

  fun setVerdict(itemEntityId: Long, verdict: ItemVerdict) {
    viewModelScope.launch {
      repository.setItemVerdict(itemEntityId, verdict)
    }
  }

  fun togglePlanToRead(item: BundleItem, currentStatus: ReadingStatus) {
    val nextStatus =
      if (currentStatus == ReadingStatus.PLAN_TO_READ) ReadingStatus.NONE
      else ReadingStatus.PLAN_TO_READ
    viewModelScope.launch {
      repository.setBundleItemReadingStatus(item, nextStatus)
    }
  }

  fun markItemsPurchased(itemEntityIds: List<Long>) {
    viewModelScope.launch {
      val added = repository.markItemsPurchased(bundleId, itemEntityIds)
      _statusMessage.value =
        if (added > 0) {
          "Added $added title(s) to your purchased library."
        } else {
          "Marked purchased (titles already in purchased overlay)."
        }
    }
  }

  class Factory(
    private val application: Application,
    private val bundleId: Long,
  ) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
      return BundleDetailViewModel(application, bundleId) as T
    }
  }
}
