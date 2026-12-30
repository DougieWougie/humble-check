package me.dougals.humblecheck.ui.check

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import me.dougals.humblecheck.HumbleCheckApp
import me.dougals.humblecheck.UiMessage
import me.dougals.humblecheck.core.LibraryDeduplicator
import me.dougals.humblecheck.data.HumbleCheckRepository
import me.dougals.humblecheck.data.db.CheckedBundleEntity

data class CheckUiState(
  val urlInput: String = "",
  val ebooksOnly: Boolean = true,
  val isChecking: Boolean = false,
  val errorMessage: String? = null,
  val bookCount: Int = 0,
  val recentBundles: List<CheckedBundleEntity> = emptyList(),
)

class CheckViewModel(application: Application) : AndroidViewModel(application) {
  private val app = application as HumbleCheckApp
  private val repository: HumbleCheckRepository = app.repository

  private val inputState = MutableStateFlow(InputState())

  private data class InputState(
    val urlInput: String = "",
    val ebooksOnly: Boolean = true,
    val isChecking: Boolean = false,
    val errorMessage: String? = null,
  )

  private val _openBundleEvent = MutableStateFlow<Long?>(null)
  val openBundleEvent: StateFlow<Long?> = _openBundleEvent.asStateFlow()

  val uiState: StateFlow<CheckUiState> =
    combine(
        inputState,
        repository.ownedBooks
          .map { LibraryDeduplicator.unifyForDisplay(it).size }
          .flowOn(Dispatchers.Default),
        repository.checkedBundles,
      ) { input, bookCount, bundles ->
        CheckUiState(
          urlInput = input.urlInput,
          ebooksOnly = input.ebooksOnly,
          isChecking = input.isChecking,
          errorMessage = input.errorMessage,
          bookCount = bookCount,
          recentBundles = bundles,
        )
      }
      .stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = CheckUiState(),
      )

  fun onUrlChanged(value: String) {
    inputState.update { it.copy(urlInput = value, errorMessage = null) }
  }

  fun onEbooksOnlyChanged(enabled: Boolean) {
    inputState.update { it.copy(ebooksOnly = enabled) }
  }

  fun clearError() {
    inputState.update { it.copy(errorMessage = null) }
  }

  fun consumeOpenBundleEvent() {
    _openBundleEvent.value = null
  }

  fun handleSharedText(sharedText: String) {
    val url = HumbleCheckRepository.extractFirstUrl(sharedText)
    if (url != null) {
      inputState.update { it.copy(urlInput = url, errorMessage = null) }
      checkBundleUrl()
    } else {
      inputState.update { it.copy(urlInput = sharedText.trim()) }
    }
  }

  fun checkBundleUrl() {
    val url = inputState.value.urlInput.trim()
    if (url.isEmpty()) {
      inputState.update { it.copy(errorMessage = "Enter a Humble Bundle URL first.") }
      return
    }
    if (inputState.value.isChecking) return

    viewModelScope.launch {
      inputState.update { it.copy(isChecking = true, errorMessage = null) }
      runCatching { repository.checkBundleUrl(url, inputState.value.ebooksOnly) }
        .onSuccess { bundleId ->
          inputState.update { it.copy(isChecking = false, urlInput = "") }
          _openBundleEvent.value = bundleId
        }
        .onFailure { err ->
          inputState.update {
            it.copy(
              isChecking = false,
              errorMessage = err.message ?: "Failed to fetch or parse the bundle page.",
            )
          }
        }
    }
  }

  fun checkTitleList(bundleName: String, titlesText: String) {
    if (inputState.value.isChecking) return
    viewModelScope.launch {
      inputState.update { it.copy(isChecking = true, errorMessage = null) }
      runCatching { repository.checkTitleList(bundleName, titlesText) }
        .onSuccess { bundleId ->
          inputState.update { it.copy(isChecking = false) }
          _openBundleEvent.value = bundleId
        }
        .onFailure { err ->
          inputState.update {
            it.copy(
              isChecking = false,
              errorMessage = err.message ?: "Failed to parse title list.",
            )
          }
        }
    }
  }

  fun deleteBundle(bundleId: Long) {
    viewModelScope.launch {
      repository.deleteBundle(bundleId)?.let {
        app.messages.trySend(UiMessage("Check removed.", it))
      }
    }
  }
}
