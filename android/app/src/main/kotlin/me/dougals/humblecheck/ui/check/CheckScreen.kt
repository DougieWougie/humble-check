package me.dougals.humblecheck.ui.check

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.LibraryBooks
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date
import me.dougals.humblecheck.data.db.CheckedBundleEntity

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CheckScreen(
  viewModel: CheckViewModel,
  onOpenBundle: (Long) -> Unit,
  onGoToLibrary: () -> Unit,
  onOpenSettings: () -> Unit,
) {
  val state by viewModel.uiState.collectAsState()
  val clipboard = LocalClipboardManager.current
  var showPasteTitlesDialog by remember { mutableStateOf(false) }

  Column(modifier = Modifier.fillMaxSize()) {
    TopAppBar(
      title = { Text("HumbleCheck") },
      actions = {
        AssistChip(
          onClick = onGoToLibrary,
          label = { Text("${state.bookCount} books") },
          leadingIcon = {
            Icon(
              Icons.Filled.LibraryBooks,
              contentDescription = null,
              modifier = Modifier.size(16.dp),
            )
          },
          modifier = Modifier.padding(end = 12.dp),
        )
      },
    )

    LazyColumn(
      modifier = Modifier.fillMaxSize(),
      contentPadding = PaddingValues(16.dp),
      verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
      if (state.bookCount == 0) {
        item {
          Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Column(modifier = Modifier.padding(16.dp)) {
              Text(
                text = "Your local library is empty",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
              )
              Spacer(Modifier.height(4.dp))
              Text(
                text = "Import a Calibre metadata.db, JSON/CSV export, or connect a Nextcloud/WebDAV catalog so HumbleCheck can tell you what's new.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
              )
              Spacer(Modifier.height(12.dp))
              Button(onClick = onOpenSettings) {
                Text("Set Up Sync & Settings")
              }
            }
          }
        }
      }

      item {
        Card(modifier = Modifier.fillMaxWidth()) {
          Column(modifier = Modifier.padding(16.dp)) {
            Text(
              text = "Check a Humble Bundle",
              style = MaterialTheme.typography.titleMedium,
            )
            Spacer(Modifier.height(4.dp))
            Text(
              text = "Paste a bundle URL below, or share any Humble Bundle link from your browser straight into HumbleCheck.",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))

            OutlinedTextField(
              value = state.urlInput,
              onValueChange = viewModel::onUrlChanged,
              modifier = Modifier.fillMaxWidth(),
              label = { Text("Humble Bundle URL") },
              placeholder = { Text("https://www.humblebundle.com/books/...") },
              singleLine = true,
              trailingIcon = {
                if (state.urlInput.isNotEmpty()) {
                  IconButton(onClick = { viewModel.onUrlChanged("") }) {
                    Icon(Icons.Filled.Clear, contentDescription = "Clear URL")
                  }
                } else {
                  IconButton(
                    onClick = {
                      clipboard.getText()?.text?.let { viewModel.onUrlChanged(it) }
                    }
                  ) {
                    Icon(Icons.Filled.ContentPaste, contentDescription = "Paste URL")
                  }
                }
              },
            )

            Spacer(Modifier.height(8.dp))

            Row(
              modifier = Modifier.fillMaxWidth(),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween,
            ) {
              Column(modifier = Modifier.weight(1f)) {
                Text("Ebooks only", style = MaterialTheme.typography.bodyMedium)
                Text(
                  "Skip audiobooks, software, and videos in mixed bundles",
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
              Switch(
                checked = state.ebooksOnly,
                onCheckedChange = viewModel::onEbooksOnlyChanged,
              )
            }

            Spacer(Modifier.height(12.dp))

            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Button(
                onClick = viewModel::checkBundleUrl,
                enabled = !state.isChecking && state.urlInput.isNotBlank(),
                modifier = Modifier.weight(1f),
              ) {
                if (state.isChecking) {
                  CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary,
                  )
                  Spacer(Modifier.width(8.dp))
                  Text("Checking...")
                } else {
                  Icon(Icons.Filled.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                  Spacer(Modifier.width(8.dp))
                  Text("Check Bundle")
                }
              }

              OutlinedButton(
                onClick = { showPasteTitlesDialog = true },
                enabled = !state.isChecking,
              ) {
                Icon(Icons.Filled.EditNote, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("Titles")
              }
            }

            if (state.errorMessage != null) {
              Spacer(Modifier.height(12.dp))
              Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                modifier = Modifier.fillMaxWidth(),
              ) {
                Column(modifier = Modifier.padding(12.dp)) {
                  Text(
                    text = state.errorMessage.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                  )
                  Spacer(Modifier.height(6.dp))
                  Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { showPasteTitlesDialog = true }) {
                      Text("Use Paste Titles fallback")
                    }
                    TextButton(onClick = viewModel::clearError) {
                      Text("Dismiss")
                    }
                  }
                }
              }
            }
          }
        }
      }

      if (state.recentBundles.isNotEmpty()) {
        item {
          Text(
            text = "Recent Checks",
            style = MaterialTheme.typography.titleMedium,
          )
        }
        items(state.recentBundles, key = { it.id }) { bundle ->
          RecentBundleCard(
            bundle = bundle,
            onClick = { onOpenBundle(bundle.id) },
            onDelete = { viewModel.deleteBundle(bundle.id) },
          )
        }
      }
    }
  }

  if (showPasteTitlesDialog) {
    PasteTitlesDialog(
      onDismiss = { showPasteTitlesDialog = false },
      onSubmit = { name, text ->
        showPasteTitlesDialog = false
        viewModel.checkTitleList(name, text)
      },
    )
  }
}

@Composable
private fun RecentBundleCard(
  bundle: CheckedBundleEntity,
  onClick: () -> Unit,
  onDelete: () -> Unit,
) {
  val dateStr = remember(bundle.checkedAt) {
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(bundle.checkedAt))
  }
  Card(
    modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(14.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Column(modifier = Modifier.weight(1f)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
          Text(
            text = bundle.name,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
          )
          if (bundle.purchased) {
            Spacer(Modifier.width(8.dp))
            Icon(
              Icons.Filled.CheckCircle,
              contentDescription = "Purchased",
              tint = MaterialTheme.colorScheme.secondary,
              modifier = Modifier.size(16.dp),
            )
          }
        }
        Spacer(Modifier.height(4.dp))
        Text(
          text = if (bundle.purchased) "$dateStr · Marked purchased" else dateStr,
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
      IconButton(onClick = onDelete) {
        Icon(Icons.Filled.DeleteOutline, contentDescription = "Delete check")
      }
    }
  }
}

@Composable
private fun PasteTitlesDialog(
  onDismiss: () -> Unit,
  onSubmit: (name: String, titles: String) -> Unit,
) {
  var name by remember { mutableStateOf("") }
  var titles by remember { mutableStateOf("") }

  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Check Title List") },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
          "Enter one book title per line (lines starting with # are ignored).",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
          value = name,
          onValueChange = { name = it },
          label = { Text("Bundle name (optional)") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
          value = titles,
          onValueChange = { titles = it },
          label = { Text("Titles (one per line)") },
          minLines = 5,
          maxLines = 10,
          modifier = Modifier.fillMaxWidth(),
        )
      }
    },
    confirmButton = {
      Button(
        onClick = { onSubmit(name, titles) },
        enabled = titles.isNotBlank(),
      ) {
        Text("Compare")
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) { Text("Cancel") }
    },
  )
}
