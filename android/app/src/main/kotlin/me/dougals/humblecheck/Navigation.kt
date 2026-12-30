package me.dougals.humblecheck

import android.app.Application
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import me.dougals.humblecheck.ui.check.CheckScreen
import me.dougals.humblecheck.ui.check.CheckViewModel
import me.dougals.humblecheck.ui.detail.BundleDetailScreen
import me.dougals.humblecheck.ui.detail.BundleDetailViewModel
import me.dougals.humblecheck.ui.humble.HumbleLoginScreen
import me.dougals.humblecheck.ui.library.LibraryScreen
import me.dougals.humblecheck.ui.library.LibraryViewModel
import me.dougals.humblecheck.ui.library.SyncSettingsScreen
import me.dougals.humblecheck.ui.reading.ReadingScreen
import me.dougals.humblecheck.ui.reading.ReadingViewModel

@Composable
fun MainNavigation(
  incomingSharedText: String?,
  onSharedTextConsumed: () -> Unit,
) {
  val backStack = rememberNavBackStack(CheckHome)
  val checkViewModel: CheckViewModel = viewModel()
  val readingViewModel: ReadingViewModel = viewModel()
  val libraryViewModel: LibraryViewModel = viewModel()

  val openBundleId by checkViewModel.openBundleEvent.collectAsState()
  val app = LocalContext.current.applicationContext as HumbleCheckApp
  val snackbarHostState = remember { SnackbarHostState() }

  LaunchedEffect(Unit) {
    for (message in app.messages) {
      val result =
        snackbarHostState.showSnackbar(
          message = message.text,
          actionLabel = message.undo?.let { "Undo" },
          duration = SnackbarDuration.Long,
        )
      if (result == SnackbarResult.ActionPerformed) message.undo?.invoke()
    }
  }

  LaunchedEffect(incomingSharedText) {
    if (!incomingSharedText.isNullOrBlank()) {
      while (backStack.size > 1) backStack.removeLastOrNull()
      if (backStack.lastOrNull() != CheckHome) {
        backStack.add(CheckHome)
      }
      checkViewModel.handleSharedText(incomingSharedText)
      onSharedTextConsumed()
    }
  }

  LaunchedEffect(openBundleId) {
    val id = openBundleId
    if (id != null) {
      checkViewModel.consumeOpenBundleEvent()
      backStack.add(BundleDetail(id))
    }
  }

  val currentKey = backStack.lastOrNull()
  val showBottomBar =
    currentKey is CheckHome || currentKey is ReadingList || currentKey is LibrarySync

  Scaffold(
    snackbarHost = { SnackbarHost(snackbarHostState) },
    bottomBar = {
      if (showBottomBar) {
        NavigationBar {
          NavigationBarItem(
            selected = currentKey is CheckHome,
            onClick = {
              if (currentKey !is CheckHome) {
                backStack.switchTab(CheckHome)
              }
            },
            icon = { Icon(Icons.Filled.Search, contentDescription = "Check") },
            label = { Text("Check") },
          )
          NavigationBarItem(
            selected = currentKey is ReadingList,
            onClick = {
              if (currentKey !is ReadingList) {
                backStack.switchTab(ReadingList)
              }
            },
            icon = { Icon(Icons.Filled.Bookmarks, contentDescription = "Reading") },
            label = { Text("Reading") },
          )
          NavigationBarItem(
            selected = currentKey is LibrarySync,
            onClick = {
              if (currentKey !is LibrarySync) {
                backStack.switchTab(LibrarySync)
              }
            },
            icon = { Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = "Library") },
            label = { Text("Library") },
          )
        }
      }
    }
  ) { innerPadding ->
    val context = LocalContext.current
    val application = context.applicationContext as Application

    NavDisplay(
      modifier = Modifier.padding(innerPadding),
      backStack = backStack,
      onBack = {
        if (backStack.size > 1) {
          backStack.removeLastOrNull()
        }
      },
      entryProvider =
        entryProvider {
          entry<CheckHome> {
            CheckScreen(
              viewModel = checkViewModel,
              onOpenBundle = { id -> backStack.add(BundleDetail(id)) },
              onGoToLibrary = {
                backStack.switchTab(LibrarySync)
              },
              onOpenSettings = { backStack.add(SyncSettingsRoute) },
            )
          }
          entry<ReadingList> {
            ReadingScreen(
              viewModel = readingViewModel,
              onGoToLibrary = {
                backStack.switchTab(LibrarySync)
              },
            )
          }
          entry<LibrarySync> {
            LibraryScreen(
              viewModel = libraryViewModel,
              onOpenSettings = { backStack.add(SyncSettingsRoute) },
            )
          }
          entry<SyncSettingsRoute> {
            SyncSettingsScreen(
              viewModel = libraryViewModel,
              onBack = { backStack.removeLastOrNull() },
              onOpenHumbleLogin = { backStack.add(HumbleLogin(autoSync = false)) },
              onQuickSyncHumble = { saveSession ->
                backStack.add(HumbleLogin(autoSync = true, saveSession = saveSession))
              },
            )
          }
          entry<HumbleLogin> { key ->
            HumbleLoginScreen(
              autoSync = key.autoSync,
              saveSession = key.saveSession,
              onBack = { backStack.removeLastOrNull() },
              onSynced = { summary ->
                libraryViewModel.onHumbleWebViewSynced(summary)
                backStack.removeLastOrNull()
              },
            )
          }
          entry<BundleDetail> { key ->
            val detailVm: BundleDetailViewModel =
              viewModel(
                key = "bundle_${key.bundleId}",
                factory = BundleDetailViewModel.Factory(application, key.bundleId),
              )
            BundleDetailScreen(
              viewModel = detailVm,
              onBack = { backStack.removeLastOrNull() },
            )
          }
        },
    )
  }
}

/** Keeps Check at the bottom of the stack, so Back from another tab returns to it. */
internal fun MutableList<NavKey>.switchTab(tab: NavKey) {
  clear()
  add(CheckHome)
  if (tab != CheckHome) add(tab)
}
