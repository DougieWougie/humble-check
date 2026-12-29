package me.dougals.humblecheck.ui.reading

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
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircleOutline
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.dougals.humblecheck.core.BookSource
import me.dougals.humblecheck.core.ReadingStatus
import me.dougals.humblecheck.core.ReadingTracker

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ReadingScreen(
  viewModel: ReadingViewModel,
  onGoToLibrary: () -> Unit,
) {
  val state by viewModel.uiState.collectAsState()
  val snackbarHostState = remember { SnackbarHostState() }

  LaunchedEffect(state.undoEvent) {
    val event = state.undoEvent ?: return@LaunchedEffect
    val result =
      snackbarHostState.showSnackbar(
        message = event.message,
        actionLabel = "Undo",
        duration = SnackbarDuration.Short,
      )
    if (result == SnackbarResult.ActionPerformed) {
      viewModel.undoLastChange()
    } else {
      viewModel.clearUndoEvent()
    }
  }

  Scaffold(
    topBar = {
      TopAppBar(title = { Text("Reading") })
    },
    snackbarHost = { SnackbarHost(snackbarHostState) },
  ) { innerPadding ->
    LazyColumn(
      modifier = Modifier.fillMaxSize().padding(innerPadding),
      contentPadding = PaddingValues(16.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      if (state.totalTrackedCount > 0) {
        item {
          OutlinedTextField(
            value = state.searchQuery,
            onValueChange = viewModel::onSearchChanged,
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Search ${state.totalTrackedCount} tracked books") },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            singleLine = true,
          )
        }
      }

      item {
        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
          FilterChip(
            selected = state.filter == ReadingListFilter.PLAN_TO_READ,
            onClick = { viewModel.onFilterChanged(ReadingListFilter.PLAN_TO_READ) },
            label = { Text("Plan to Read (${state.planToReadCount})") },
          )
          FilterChip(
            selected = state.filter == ReadingListFilter.READ,
            onClick = { viewModel.onFilterChanged(ReadingListFilter.READ) },
            label = { Text("Read (${state.readCount})") },
          )
          FilterChip(
            selected = state.filter == ReadingListFilter.ALL,
            onClick = { viewModel.onFilterChanged(ReadingListFilter.ALL) },
            label = { Text("All (${state.totalTrackedCount})") },
          )
          if (state.totalTrackedCount > 0) {
            FilterChip(
              selected = state.humbleOnly,
              onClick = { viewModel.onHumbleOnlyChanged(!state.humbleOnly) },
              label = { Text("Humble only") },
              leadingIcon =
                if (state.humbleOnly) {
                  { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                } else null,
            )
          }
        }
      }

      if (state.items.isEmpty()) {
        item {
          EmptyReadingState(
            totalTrackedCount = state.totalTrackedCount,
            filter = state.filter,
            hasSearchOrSourceFilter = state.searchQuery.isNotBlank() || state.humbleOnly,
            onGoToLibrary = onGoToLibrary,
          )
        }
      } else {
        items(state.items, key = { it.record.bookKey }) { item ->
          ReadingBookCard(
            item = item,
            showStatusBadge = state.filter == ReadingListFilter.ALL,
            onMarkRead = { viewModel.setStatus(item, ReadingStatus.READ) },
            onMoveToPlanToRead = { viewModel.setStatus(item, ReadingStatus.PLAN_TO_READ) },
            onRemove = { viewModel.setStatus(item, ReadingStatus.NONE) },
          )
        }
      }
    }
  }
}

@Composable
private fun EmptyReadingState(
  totalTrackedCount: Int,
  filter: ReadingListFilter,
  hasSearchOrSourceFilter: Boolean,
  onGoToLibrary: () -> Unit,
) {
  Card(
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Column(modifier = Modifier.padding(16.dp)) {
      val heading =
        when {
          totalTrackedCount == 0 -> "No books tracked yet"
          hasSearchOrSourceFilter -> "No matching books"
          filter == ReadingListFilter.PLAN_TO_READ -> "Nothing in Plan to Read"
          filter == ReadingListFilter.READ -> "No books marked as read yet"
          else -> "No books tracked"
        }
      val body =
        when {
          totalTrackedCount == 0 ->
            "Mark books as Plan to Read or Read from your Library, or flag interesting titles straight from a checked Humble Bundle."
          hasSearchOrSourceFilter ->
            "Try clearing the search query or turning off the Humble only filter."
          filter == ReadingListFilter.PLAN_TO_READ ->
            "Flag books from your Library or from a bundle check to build your reading queue."
          filter == ReadingListFilter.READ ->
            "When you finish a book, tap Mark Read to keep track of it here."
          else -> "Start tracking books from your Library."
        }
      Text(text = heading, style = MaterialTheme.typography.titleMedium)
      Spacer(Modifier.height(4.dp))
      Text(
        text = body,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      if (totalTrackedCount == 0 || (filter == ReadingListFilter.PLAN_TO_READ && !hasSearchOrSourceFilter)) {
        Spacer(Modifier.height(12.dp))
        Button(onClick = onGoToLibrary) {
          Text("Browse Library")
        }
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReadingBookCard(
  item: ReadingTracker.TrackedBookItem,
  showStatusBadge: Boolean,
  onMarkRead: () -> Unit,
  onMoveToPlanToRead: () -> Unit,
  onRemove: () -> Unit,
) {
  val sourceBadges =
    if (item.isOwned) {
      item.sources.map { src ->
        when (src) {
          BookSource.CALIBRE_SNAPSHOT -> "Calibre"
          BookSource.HUMBLE_ACCOUNT -> "Humble"
          BookSource.BUNDLE_PURCHASE -> "Purchased"
          BookSource.MANUAL -> "Manual"
        }
      }
    } else {
      listOf("Bundle wishlist")
    }

  Card(
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Column(modifier = Modifier.fillMaxWidth().padding(14.dp)) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = item.title,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Medium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
          )
          val sub = buildList {
            if (item.authors.isNotEmpty()) add(item.authors.joinToString(", "))
            if (!item.pubDate.isNullOrBlank()) {
              add(item.pubDate.orEmpty())
            } else if (item.record.editionNumber != null) {
              add("Ed. ${item.record.editionNumber}")
            }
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
        IconButton(onClick = onRemove) {
          Icon(
            Icons.Filled.Close,
            contentDescription = "Remove from reading list",
            modifier = Modifier.size(18.dp),
          )
        }
      }

      Spacer(Modifier.height(8.dp))

      FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
      ) {
        if (showStatusBadge) {
          val isRead = item.record.status == ReadingStatus.READ
          Surface(
            color =
              if (isRead) MaterialTheme.colorScheme.secondaryContainer
              else MaterialTheme.colorScheme.tertiaryContainer,
            shape = MaterialTheme.shapes.small,
          ) {
            Text(
              text = if (isRead) "Read" else "Plan to Read",
              style = MaterialTheme.typography.labelSmall,
              color =
                if (isRead) MaterialTheme.colorScheme.onSecondaryContainer
                else MaterialTheme.colorScheme.onTertiaryContainer,
              modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            )
          }
        }
        for (label in sourceBadges) {
          Surface(
            color = MaterialTheme.colorScheme.surfaceContainerHighest,
            shape = MaterialTheme.shapes.small,
          ) {
            Text(
              text = label,
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            )
          }
        }
        for (format in item.ownedBook?.formats.orEmpty()) {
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

      Spacer(Modifier.height(4.dp))

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End,
      ) {
        if (item.record.status == ReadingStatus.PLAN_TO_READ) {
          TextButton(onClick = onMarkRead) {
            Icon(
              Icons.Filled.CheckCircleOutline,
              contentDescription = null,
              modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text("Mark Read")
          }
        } else {
          TextButton(onClick = onMoveToPlanToRead) {
            Icon(
              Icons.Filled.BookmarkBorder,
              contentDescription = null,
              modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text("Plan to Read")
          }
        }
      }
    }
  }
}
