package me.dougals.humblecheck.ui.library

import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CheckCircleOutline
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.dougals.humblecheck.core.BookSource
import me.dougals.humblecheck.core.BundleGrouper
import me.dougals.humblecheck.core.LibraryDeduplicator
import me.dougals.humblecheck.core.ReadingStatus

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun LibraryScreen(
  viewModel: LibraryViewModel,
  onOpenSettings: () -> Unit,
) {
  val state by viewModel.uiState.collectAsState()
  var showAddBookDialog by remember { mutableStateOf(false) }

  Column(modifier = Modifier.fillMaxSize()) {
    TopAppBar(
      title = { Text("Library") },
      actions = {
        IconButton(onClick = { showAddBookDialog = true }) {
          Icon(Icons.Filled.Add, contentDescription = "Add manual book")
        }
        IconButton(onClick = onOpenSettings) {
          Icon(Icons.Filled.Settings, contentDescription = "Sync & Settings")
        }
      },
    )

    LazyColumn(
      modifier = Modifier.fillMaxSize(),
      contentPadding = PaddingValues(16.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      if (state.uniqueCount == 0) {
        item {
          Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Column(modifier = Modifier.padding(16.dp)) {
              Text(
                text = "Your library is empty",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
              )
              Spacer(Modifier.height(4.dp))
              Text(
                text = "Import metadata.db, a JSON/CSV export, sync via Nextcloud/WebDAV, sign in to Humble Bundle, or tap + to add a book manually.",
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
        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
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
          FilterChip(
            selected = state.groupByBundle,
            onClick = { viewModel.setGroupByBundle(!state.groupByBundle) },
            label = { Text("Group by bundle") },
            leadingIcon = {
              Icon(
                imageVector = Icons.Filled.Layers,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
              )
            },
          )
        }
      }

      if (state.displayedBooks.isEmpty()) {
        item {
          Text(
            text =
              if (state.uniqueCount == 0) {
                "No books tracked yet."
              } else {
                "No books match the current filter."
              },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(vertical = 16.dp),
          )
        }
      } else if (!state.groupByBundle) {
        items(state.displayedBooks, key = { it.unified.primary.id }) { item ->
          val unified = item.unified
          OwnedBookRow(
            unified = unified,
            readingStatus = item.readingStatus,
            showBundleSubtitle = true,
            onSetReadingStatus = { status -> viewModel.setReadingStatus(unified, status) },
            onDelete = deletableCallback(unified, viewModel),
          )
        }
      } else {
        for (group in state.groupedBooks) {
          val isExpanded = group.key in state.expandedBundleKeys || state.searchQuery.isNotBlank()
          item(key = "group_${group.key}") {
            BundleGroupHeaderCard(
              group = group,
              expanded = isExpanded,
              onClick = { viewModel.toggleBundleExpanded(group.key) },
            )
          }
          if (isExpanded) {
            items(group.books, key = { "${group.key}_${it.book.primary.id}" }) { entry ->
              val unified = entry.book
              OwnedBookRow(
                unified = unified,
                readingStatus = entry.readingStatus,
                showBundleSubtitle = false,
                onSetReadingStatus = { status -> viewModel.setReadingStatus(unified, status) },
                onDelete = deletableCallback(unified, viewModel),
                modifier = Modifier.padding(start = 8.dp),
              )
            }
          }
        }
      }
    }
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

private fun deletableCallback(
  unified: LibraryDeduplicator.UnifiedBook,
  viewModel: LibraryViewModel,
): (() -> Unit)? =
  if (
    unified.sources.size == 1 &&
      unified.primary.source != BookSource.CALIBRE_SNAPSHOT &&
      unified.primary.source != BookSource.HUMBLE_ACCOUNT
  ) {
    { viewModel.deleteBook(unified.primary.id) }
  } else {
    null
  }

@Composable
private fun BundleGroupHeaderCard(
  group: BundleGrouper.BundleGroup,
  expanded: Boolean,
  onClick: () -> Unit,
) {
  val containerColor =
    if (group.isOtherGroup) MaterialTheme.colorScheme.surfaceContainerHigh
    else MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f)
  val contentColor =
    if (group.isOtherGroup) MaterialTheme.colorScheme.onSurface
    else MaterialTheme.colorScheme.onSecondaryContainer

  Card(
    colors = CardDefaults.cardColors(containerColor = containerColor),
    modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Column(modifier = Modifier.weight(1f)) {
        Text(
          text = group.name,
          style = MaterialTheme.typography.titleSmall,
          fontWeight = FontWeight.SemiBold,
          color = contentColor,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(2.dp))
        val counts = buildString {
          append(if (group.totalCount == 1) "1 book" else "${group.totalCount} books")
          if (group.planToReadCount > 0) append(" · ${group.planToReadCount} plan to read")
          if (group.readCount > 0) append(" · ${group.readCount} read")
        }
        Text(
          text = counts,
          style = MaterialTheme.typography.bodySmall,
          color = contentColor.copy(alpha = 0.85f),
        )
      }
      Spacer(Modifier.width(8.dp))
      Icon(
        imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
        contentDescription = if (expanded) "Collapse bundle" else "Expand bundle",
        tint = contentColor,
      )
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OwnedBookRow(
  unified: LibraryDeduplicator.UnifiedBook,
  readingStatus: ReadingStatus,
  showBundleSubtitle: Boolean,
  onSetReadingStatus: (ReadingStatus) -> Unit,
  onDelete: (() -> Unit)?,
  modifier: Modifier = Modifier,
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
    modifier = modifier.fillMaxWidth(),
  ) {
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = book.title,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
          )
          val sub = buildList {
            if (book.authors.isNotEmpty()) add(book.authors.joinToString(", "))
            val bundle = unified.bundleName?.trim()?.takeIf { it.isNotEmpty() }
            if (
              showBundleSubtitle &&
                bundle != null &&
                book.authors.none { it.equals(bundle, ignoreCase = true) }
            ) {
              add(bundle)
            }
            if (!book.pubDate.isNullOrBlank()) add(book.pubDate.orEmpty())
          }
          if (sub.isNotEmpty()) {
            Spacer(Modifier.height(2.dp))
            Text(
              text = sub.joinToString(" · "),
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
        }
        if (onDelete != null) {
          IconButton(onClick = onDelete) {
            Icon(Icons.Filled.DeleteOutline, contentDescription = "Remove book")
          }
        }
      }

      if (sourceBadges.isNotEmpty() || unified.formats.isNotEmpty()) {
        Spacer(Modifier.height(6.dp))
        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(4.dp),
          verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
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
          for (format in unified.formats) {
            Surface(
              color = MaterialTheme.colorScheme.tertiaryContainer,
              shape = MaterialTheme.shapes.small,
            ) {
              Text(
                text = format,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
              )
            }
          }
        }
      }

      Spacer(Modifier.height(6.dp))

      FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
      ) {
        val isPlanToRead = readingStatus == ReadingStatus.PLAN_TO_READ
        FilterChip(
          selected = isPlanToRead,
          onClick = {
            onSetReadingStatus(if (isPlanToRead) ReadingStatus.NONE else ReadingStatus.PLAN_TO_READ)
          },
          label = { Text("Plan to Read") },
          leadingIcon = {
            Icon(
              imageVector =
                if (isPlanToRead) Icons.Filled.Bookmark else Icons.Filled.BookmarkBorder,
              contentDescription = null,
              modifier = Modifier.size(16.dp),
            )
          },
        )
        val isRead = readingStatus == ReadingStatus.READ
        FilterChip(
          selected = isRead,
          onClick = {
            onSetReadingStatus(if (isRead) ReadingStatus.NONE else ReadingStatus.READ)
          },
          label = { Text("Read") },
          leadingIcon = {
            Icon(
              imageVector =
                if (isRead) Icons.Filled.CheckCircle else Icons.Filled.CheckCircleOutline,
              contentDescription = null,
              modifier = Modifier.size(16.dp),
            )
          },
        )
      }
    }
  }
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
