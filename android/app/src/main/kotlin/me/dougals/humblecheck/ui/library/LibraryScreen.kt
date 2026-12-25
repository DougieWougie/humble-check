package me.dougals.humblecheck.ui.library

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Login
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date
import me.dougals.humblecheck.core.BookSource
import me.dougals.humblecheck.core.LibraryDeduplicator
import me.dougals.humblecheck.data.sync.SyncSettings

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun LibraryScreen(
  viewModel: LibraryViewModel,
  onOpenHumbleLogin: () -> Unit,
  onQuickSyncHumble: () -> Unit,
) {
  val state by viewModel.uiState.collectAsState()
  var showWebDavDialog by remember { mutableStateOf(false) }
  var showPasteCookieDialog by remember { mutableStateOf(false) }
  var showSignOutHumbleDialog by remember { mutableStateOf(false) }
  var showAddBookDialog by remember { mutableStateOf(false) }

  val filePicker =
    rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
      if (uri != null) {
        viewModel.importSafUri(uri)
      }
    }

  Column(modifier = Modifier.fillMaxSize()) {
    TopAppBar(
      title = { Text("Library & Sync") },
      actions = {
        IconButton(onClick = { showAddBookDialog = true }) {
          Icon(Icons.Filled.Add, contentDescription = "Add manual book")
        }
      },
    )

    LazyColumn(
      modifier = Modifier.fillMaxSize(),
      contentPadding = PaddingValues(16.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      item {
        SyncOverviewCard(
          state = state,
          onPickFile = { filePicker.launch(arrayOf("*/*")) },
          onResyncFile = viewModel::resyncSavedSafFile,
          onConfigureWebDav = { showWebDavDialog = true },
          onSyncWebDav = viewModel::syncWebDav,
          onToggleAutoSync = viewModel::setAutoSyncWifi,
          onDismissMessages = viewModel::clearMessages,
        )
      }

      item {
        HumbleAccountCard(
          state = state,
          onSignInWebView = onOpenHumbleLogin,
          onSyncSavedSession = onQuickSyncHumble,
          onPasteCookie = { showPasteCookieDialog = true },
          onSignOut = { showSignOutHumbleDialog = true },
        )
      }

      if (state.duplicateCount > 0) {
        item {
          Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Row(
              modifier = Modifier.fillMaxWidth().padding(14.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text = "${state.duplicateCount} duplicate book(s) across Calibre & Humble",
                  style = MaterialTheme.typography.titleSmall,
                  color = MaterialTheme.colorScheme.onTertiaryContainer,
                )
                val detail =
                  if (state.differentEditionOverlapCount > 0) {
                    "Remove Humble/Purchased duplicates already in Calibre (${state.differentEditionOverlapCount} different-edition book(s) will be kept)."
                  } else {
                    "Remove Humble/Purchased duplicates already held in your Calibre library."
                  }
                Text(
                  text = detail,
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onTertiaryContainer,
                )
              }
              Spacer(Modifier.width(8.dp))
              Button(onClick = viewModel::deduplicateSources) {
                Text("Deduplicate")
              }
            }
          }
        }
      }

      item {
        OutlinedTextField(
          value = state.searchQuery,
          onValueChange = viewModel::onSearchChanged,
          modifier = Modifier.fillMaxWidth(),
          label = { Text("Search ${state.uniqueCount} unique books") },
          leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
          singleLine = true,
        )
      }

      item {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          FilterChip(
            selected = state.filter == LibraryFilter.ALL,
            onClick = { viewModel.onFilterChanged(LibraryFilter.ALL) },
            label = { Text("All (${state.uniqueCount})") },
          )
          FilterChip(
            selected = state.filter == LibraryFilter.CALIBRE,
            onClick = { viewModel.onFilterChanged(LibraryFilter.CALIBRE) },
            label = { Text("Calibre (${state.calibreCount})") },
          )
          FilterChip(
            selected = state.filter == LibraryFilter.HUMBLE,
            onClick = { viewModel.onFilterChanged(LibraryFilter.HUMBLE) },
            label = { Text("Humble (${state.humbleCount})") },
          )
          if (state.humbleOnlyCount > 0 && state.calibreCount > 0) {
            FilterChip(
              selected = state.filter == LibraryFilter.HUMBLE_ONLY,
              onClick = { viewModel.onFilterChanged(LibraryFilter.HUMBLE_ONLY) },
              label = { Text("Not in Calibre (${state.humbleOnlyCount})") },
            )
          }
          if (state.purchasedCount > 0 || state.filter == LibraryFilter.PURCHASED) {
            FilterChip(
              selected = state.filter == LibraryFilter.PURCHASED,
              onClick = { viewModel.onFilterChanged(LibraryFilter.PURCHASED) },
              label = { Text("Purchased (${state.purchasedCount})") },
            )
          }
          if (state.manualCount > 0 || state.filter == LibraryFilter.MANUAL) {
            FilterChip(
              selected = state.filter == LibraryFilter.MANUAL,
              onClick = { viewModel.onFilterChanged(LibraryFilter.MANUAL) },
              label = { Text("Manual (${state.manualCount})") },
            )
          }
        }
      }

      if (state.displayedBooks.isEmpty()) {
        item {
          Text(
            text =
              if (state.uniqueCount == 0) {
                "No books tracked yet. Import metadata.db, a JSON/CSV export, sync via Nextcloud/WebDAV, sign in to Humble Bundle, or tap + to add manually."
              } else {
                "No books match the current filter."
              },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(vertical = 16.dp),
          )
        }
      } else {
        items(state.displayedBooks, key = { it.primary.id }) { unified ->
          OwnedBookRow(
            unified = unified,
            onDelete =
              if (
                unified.sources.size == 1 &&
                  unified.primary.source != BookSource.CALIBRE_SNAPSHOT &&
                  unified.primary.source != BookSource.HUMBLE_ACCOUNT
              ) {
                { viewModel.deleteBook(unified.primary.id) }
              } else null,
          )
        }
      }
    }
  }

  if (showWebDavDialog) {
    WebDavConfigDialog(
      settings = state.syncSettings,
      onDismiss = { showWebDavDialog = false },
      onSave = { url, user, pass, syncNow ->
        showWebDavDialog = false
        viewModel.saveAndSyncWebDav(url, user, pass, syncNow)
      },
    )
  }

  if (showPasteCookieDialog) {
    PasteHumbleCookieDialog(
      onDismiss = { showPasteCookieDialog = false },
      onSync = { rawCookie, saveSession ->
        showPasteCookieDialog = false
        viewModel.applyPastedCookieForWebView(rawCookie, saveSession, onReady = onQuickSyncHumble)
      },
    )
  }

  if (showSignOutHumbleDialog) {
    AlertDialog(
      onDismissRequest = { showSignOutHumbleDialog = false },
      title = { Text("Sign Out of Humble") },
      text = {
        Text("Clear your saved Humble session cookie? You can keep your synced Humble ebooks cached offline or remove them too.")
      },
      confirmButton = {
        Button(
          onClick = {
            showSignOutHumbleDialog = false
            viewModel.signOutHumble(clearCachedBooks = false)
          }
        ) {
          Text("Keep Cached Books")
        }
      },
      dismissButton = {
        Row {
          TextButton(onClick = { showSignOutHumbleDialog = false }) { Text("Cancel") }
          TextButton(
            onClick = {
              showSignOutHumbleDialog = false
              viewModel.signOutHumble(clearCachedBooks = true)
            }
          ) {
            Text("Clear Books Too")
          }
        }
      },
    )
  }

  if (showAddBookDialog) {
    AddManualBookDialog(
      onDismiss = { showAddBookDialog = false },
      onAdd = { title, authors, pubDate ->
        showAddBookDialog = false
        viewModel.addManualBook(title, authors, pubDate)
      },
    )
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HumbleAccountCard(
  state: LibraryUiState,
  onSignInWebView: () -> Unit,
  onSyncSavedSession: () -> Unit,
  onPasteCookie: () -> Unit,
  onSignOut: () -> Unit,
) {
  val settings = state.syncSettings
  Card(modifier = Modifier.fillMaxWidth()) {
    Column(modifier = Modifier.padding(16.dp)) {
      Text("Humble Bundle Account", style = MaterialTheme.typography.titleMedium)
      Spacer(Modifier.height(4.dp))
      val subtitle =
        if (settings.humbleLastSyncEpochMs != null) {
          val dt =
            DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
              .format(Date(settings.humbleLastSyncEpochMs))
          "${settings.humbleLastSyncMessage.orEmpty()} ($dt)"
        } else {
          "Import ebooks only from your past Humble orders — skipping games, mobile bundles, software, and soundtracks."
        }
      Text(
        text = subtitle,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )

      Spacer(Modifier.height(12.dp))

      FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Button(onClick = onSignInWebView, enabled = !state.isSyncing) {
          Icon(Icons.AutoMirrored.Filled.Login, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(Modifier.width(6.dp))
          Text(if (settings.hasHumbleSession) "Sign In / Refresh" else "Sign in to Humble")
        }

        if (settings.hasHumbleSession) {
          OutlinedButton(onClick = onSyncSavedSession, enabled = !state.isSyncing) {
            Icon(Icons.Filled.Sync, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Sync Humble")
          }
        }

        OutlinedButton(onClick = onPasteCookie, enabled = !state.isSyncing) {
          Icon(Icons.Filled.Key, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(Modifier.width(6.dp))
          Text("Paste Cookie")
        }

        if (settings.hasHumbleSession || state.humbleCount > 0) {
          TextButton(onClick = onSignOut, enabled = !state.isSyncing) {
            Icon(Icons.AutoMirrored.Filled.Logout, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(4.dp))
            Text("Sign Out")
          }
        }
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SyncOverviewCard(
  state: LibraryUiState,
  onPickFile: () -> Unit,
  onResyncFile: () -> Unit,
  onConfigureWebDav: () -> Unit,
  onSyncWebDav: () -> Unit,
  onToggleAutoSync: (Boolean) -> Unit,
  onDismissMessages: () -> Unit,
) {
  val settings = state.syncSettings
  Card(modifier = Modifier.fillMaxWidth()) {
    Column(modifier = Modifier.padding(16.dp)) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Text("Calibre Snapshot Sync", style = MaterialTheme.typography.titleMedium)
        if (state.isSyncing) {
          CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
        }
      }

      Spacer(Modifier.height(4.dp))
      val lastSyncLine =
        if (settings.lastSyncEpochMs != null) {
          val dt =
            DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
              .format(Date(settings.lastSyncEpochMs))
          "${settings.lastSyncMessage.orEmpty()} · ${settings.lastSyncSource.orEmpty()} ($dt)"
        } else {
          "Syncs metadata.db, calibredb JSON, or CSV into offline storage without touching your Purchased overlay."
        }
      Text(
        text = lastSyncLine,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )

      Spacer(Modifier.height(12.dp))

      FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Button(onClick = onPickFile, enabled = !state.isSyncing) {
          Icon(Icons.Filled.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(Modifier.width(6.dp))
          Text("Pick File")
        }

        if (!settings.safUri.isNullOrBlank()) {
          OutlinedButton(onClick = onResyncFile, enabled = !state.isSyncing) {
            Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Refresh ${settings.safDisplayName ?: "File"}")
          }
        }

        OutlinedButton(onClick = onConfigureWebDav, enabled = !state.isSyncing) {
          Icon(Icons.Filled.CloudSync, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(Modifier.width(6.dp))
          Text(if (settings.webDavUrl.isBlank()) "WebDAV / Nextcloud" else "Edit WebDAV")
        }

        if (settings.webDavUrl.isNotBlank()) {
          Button(onClick = onSyncWebDav, enabled = !state.isSyncing) {
            Icon(Icons.Filled.Sync, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Sync WebDAV")
          }
        }
      }

      if (settings.webDavUrl.isNotBlank() || !settings.safUri.isNullOrBlank()) {
        Spacer(Modifier.height(10.dp))
        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Column(modifier = Modifier.weight(1f)) {
            Text("Daily background sync on Wi-Fi", style = MaterialTheme.typography.bodyMedium)
            Text(
              "Automatically refreshes your Calibre snapshot",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
          Switch(checked = settings.autoSyncWifi, onCheckedChange = onToggleAutoSync)
        }
      }

      if (state.statusMessage != null) {
        Spacer(Modifier.height(8.dp))
        Text(
          text = state.statusMessage,
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.secondary,
        )
      }

      if (state.errorMessage != null) {
        Spacer(Modifier.height(8.dp))
        Card(
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
          modifier = Modifier.fillMaxWidth(),
        ) {
          Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(
              text = state.errorMessage,
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onErrorContainer,
              modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onDismissMessages) { Text("OK") }
          }
        }
      }
    }
  }
}

@Composable
private fun OwnedBookRow(
  unified: LibraryDeduplicator.UnifiedBook,
  onDelete: (() -> Unit)?,
) {
  val book = unified.primary
  val sourceBadges =
    unified.sources.map { src ->
      when (src) {
        BookSource.CALIBRE_SNAPSHOT -> "Calibre"
        BookSource.HUMBLE_ACCOUNT -> "Humble"
        BookSource.BUNDLE_PURCHASE -> "Purchased"
        BookSource.MANUAL -> "Manual"
      }
    }

  Card(
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(12.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Column(modifier = Modifier.weight(1f)) {
        Text(
          text = book.title,
          style = MaterialTheme.typography.bodyMedium,
          fontWeight = FontWeight.Medium,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )
        val sub = buildList {
          if (book.authors.isNotEmpty()) add(book.authors.joinToString(", "))
          if (!book.pubDate.isNullOrBlank()) add(book.pubDate.orEmpty())
        }
        if (sub.isNotEmpty()) {
          Text(
            text = sub.joinToString(" · "),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
      }
      Spacer(Modifier.width(8.dp))
      Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (label in sourceBadges) {
          Surface(
            color = MaterialTheme.colorScheme.secondaryContainer,
            shape = MaterialTheme.shapes.small,
          ) {
            Text(
              text = label,
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSecondaryContainer,
              modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            )
          }
        }
      }
      if (onDelete != null) {
        IconButton(onClick = onDelete) {
          Icon(Icons.Filled.DeleteOutline, contentDescription = "Remove book")
        }
      }
    }
  }
}

@Composable
private fun PasteHumbleCookieDialog(
  onDismiss: () -> Unit,
  onSync: (rawCookie: String, saveSession: Boolean) -> Unit,
) {
  var cookie by remember { mutableStateOf("") }
  var saveSession by remember { mutableStateOf(true) }

  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Paste Humble Session Cookie") },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
          "Paste a full Cookie header (or session cookie) from a signed-in browser session on humblebundle.com. Stored encrypted on-device only.",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
          value = cookie,
          onValueChange = { cookie = it },
          label = { Text("Cookie header or session token") },
          visualTransformation = PasswordVisualTransformation(),
          minLines = 2,
          maxLines = 4,
          modifier = Modifier.fillMaxWidth(),
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
          Checkbox(checked = saveSession, onCheckedChange = { saveSession = it })
          Text(
            "Save encrypted for 1-tap re-sync",
            style = MaterialTheme.typography.bodySmall,
          )
        }
      }
    },
    confirmButton = {
      Button(
        onClick = { onSync(cookie, saveSession) },
        enabled = cookie.isNotBlank(),
      ) {
        Text("Sync Now")
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) { Text("Cancel") }
    },
  )
}

@Composable
private fun WebDavConfigDialog(
  settings: SyncSettings,
  onDismiss: () -> Unit,
  onSave: (url: String, username: String, password: String?, syncNow: Boolean) -> Unit,
) {
  var url by remember { mutableStateOf(settings.webDavUrl) }
  var username by remember { mutableStateOf(settings.webDavUsername) }
  var password by remember { mutableStateOf("") }

  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("WebDAV / Nextcloud Sync") },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
          "Point to a hosted calibre-catalog.json, CSV, or metadata.db file (e.g. Nextcloud WebDAV URL with an App Password).",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
          value = url,
          onValueChange = { url = it },
          label = { Text("Catalog URL") },
          placeholder = { Text("https://cloud.example.com/remote.php/dav/files/user/calibre-catalog.json") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
          value = username,
          onValueChange = { username = it },
          label = { Text("Username (optional)") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
          value = password,
          onValueChange = { password = it },
          label = {
            Text(
              if (settings.hasWebDavPassword) "App Password (leave blank to keep saved)"
              else "App Password (optional)"
            )
          },
          visualTransformation = PasswordVisualTransformation(),
          singleLine = true,
          modifier = Modifier.fillMaxWidth(),
        )
      }
    },
    confirmButton = {
      Button(
        onClick = {
          val passToSave = if (password.isNotEmpty()) password else null
          onSave(url, username, passToSave, true)
        },
        enabled = url.isNotBlank(),
      ) {
        Text("Save & Sync")
      }
    },
    dismissButton = {
      Row {
        TextButton(onClick = onDismiss) { Text("Cancel") }
        TextButton(
          onClick = {
            val passToSave = if (password.isNotEmpty()) password else null
            onSave(url, username, passToSave, false)
          },
          enabled = url.isNotBlank(),
        ) {
          Text("Save")
        }
      }
    },
  )
}

@Composable
private fun AddManualBookDialog(
  onDismiss: () -> Unit,
  onAdd: (title: String, authors: String, pubDate: String?) -> Unit,
) {
  var title by remember { mutableStateOf("") }
  var authors by remember { mutableStateOf("") }
  var pubDate by remember { mutableStateOf("") }

  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Add Owned Book") },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
          value = title,
          onValueChange = { title = it },
          label = { Text("Title") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
          value = authors,
          onValueChange = { authors = it },
          label = { Text("Authors (comma-separated)") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
          value = pubDate,
          onValueChange = { pubDate = it },
          label = { Text("Publication date or edition (optional)") },
          placeholder = { Text("e.g. 2024 or 2nd edition") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth(),
        )
      }
    },
    confirmButton = {
      Button(
        onClick = { onAdd(title, authors, pubDate.ifBlank { null }) },
        enabled = title.isNotBlank(),
      ) {
        Text("Add")
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) { Text("Cancel") }
    },
  )
}
