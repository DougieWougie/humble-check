package me.dougals.humblecheck.ui.detail

import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.ShoppingBag
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.dougals.humblecheck.core.BookSource
import me.dougals.humblecheck.core.BundleCheckSummary
import me.dougals.humblecheck.core.ItemVerdict
import me.dougals.humblecheck.core.MatchBucket
import me.dougals.humblecheck.core.ReadingStatus
import me.dougals.humblecheck.data.BundleItemUiModel
import me.dougals.humblecheck.ui.theme.bucketColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BundleDetailScreen(
  viewModel: BundleDetailViewModel,
  onBack: () -> Unit,
) {
  val state by viewModel.state.collectAsState()
  val detail = (state as? BundleDetailState.Loaded)?.detail
  var onlyUnjudged by rememberSaveable { mutableStateOf(false) }
  var showOwned by rememberSaveable { mutableStateOf(true) }
  var showNear by rememberSaveable { mutableStateOf(true) }
  var showMissing by rememberSaveable { mutableStateOf(true) }
  val statusMessage by viewModel.statusMessage.collectAsState()
  val snackbarHostState = remember { SnackbarHostState() }
  var showPurchaseDialog by remember { mutableStateOf(false) }

  LaunchedEffect(statusMessage) {
    statusMessage?.let {
      snackbarHostState.showSnackbar(it)
      viewModel.clearStatusMessage()
    }
  }

  Scaffold(
    topBar = {
      TopAppBar(
        title = {
          Text(
            text = detail?.bundle?.name ?: "Bundle Results",
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        },
        navigationIcon = {
          IconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
          }
        },
      )
    },
    snackbarHost = { SnackbarHost(snackbarHostState) },
    floatingActionButton = {
      if (detail != null) {
        ExtendedFloatingActionButton(
          onClick = { showPurchaseDialog = true },
          icon = { Icon(Icons.Filled.ShoppingBag, contentDescription = null) },
          text = { Text(if (detail?.bundle?.purchased == true) "Update Purchased" else "Mark Purchased") },
        )
      }
    },
  ) { padding ->
    val current = detail
    if (current == null) {
      Column(
        modifier = Modifier.fillMaxSize().padding(padding).padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
      ) {
        if (state == BundleDetailState.Loading) {
          CircularProgressIndicator()
        } else {
          Text("This check no longer exists.")
          Spacer(Modifier.height(12.dp))
          Button(onClick = onBack) { Text("Go back") }
        }
      }
      return@Scaffold
    }

    val toJudge = current.summary.unjudgedCandidateCount
    // The filter switches itself off once nothing is left to judge.
    val triaging = onlyUnjudged && toJudge > 0
    fun inBucket(bucket: MatchBucket) =
      current.items.filter {
        it.matched.bucket == bucket && (!triaging || it.matched.verdict == ItemVerdict.UNJUDGED)
      }
    val ownedCandidates = inBucket(MatchBucket.OWNED_CANDIDATE)
    val nearItems = inBucket(MatchBucket.NEAR)
    val missingItems = if (triaging) emptyList() else inBucket(MatchBucket.NOT_IN_LIBRARY)

    LazyColumn(
      modifier = Modifier.fillMaxSize().padding(padding),
      contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 88.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      item {
        SummaryCard(
          summary = current.summary,
          warning = current.bundle.warning,
          purchased = current.bundle.purchased,
        )
      }

      if (toJudge > 0) {
        item {
          FilterChip(
            selected = triaging,
            onClick = { onlyUnjudged = !triaging },
            label = { Text("Still to judge ($toJudge)") },
          )
        }
      }

      if (ownedCandidates.isNotEmpty()) {
        item {
          SectionHeader(
            title = "OWNED? (${ownedCandidates.size})",
            subtitle = "Title match — judge whether you already own this edition",
            expanded = showOwned,
            onToggle = { showOwned = !showOwned },
          )
        }
        items(if (showOwned) ownedCandidates else emptyList(), key = { it.entityId }) { item ->
          CandidateItemCard(
            item = item,
            isNear = false,
            onSetVerdict = { verdict -> viewModel.setVerdict(item.entityId, verdict) },
            onTogglePlanToRead = { viewModel.togglePlanToRead(item.matched.item, item.readingStatus) },
          )
        }
      }

      if (nearItems.isNotEmpty()) {
        item {
          SectionHeader(
            title = "NEAR (${nearItems.size})",
            subtitle = "Token overlap only — usually distinct books that share words",
            expanded = showNear,
            onToggle = { showNear = !showNear },
          )
        }
        items(if (showNear) nearItems else emptyList(), key = { it.entityId }) { item ->
          CandidateItemCard(
            item = item,
            isNear = true,
            onSetVerdict = { verdict -> viewModel.setVerdict(item.entityId, verdict) },
            onTogglePlanToRead = { viewModel.togglePlanToRead(item.matched.item, item.readingStatus) },
          )
        }
      }

      if (missingItems.isNotEmpty()) {
        item {
          SectionHeader(
            title = "NOT IN LIBRARY (${missingItems.size})",
            subtitle = "No match — definitely new",
            expanded = showMissing,
            onToggle = { showMissing = !showMissing },
          )
        }
        items(if (showMissing) missingItems else emptyList(), key = { it.entityId }) { item ->
          MissingItemCard(
            item = item,
            onTogglePlanToRead = { viewModel.togglePlanToRead(item.matched.item, item.readingStatus) },
          )
        }
      }
    }

    if (showPurchaseDialog) {
      MarkPurchasedDialog(
        items = current.items,
        onDismiss = { showPurchaseDialog = false },
        onConfirm = { selectedIds ->
          showPurchaseDialog = false
          viewModel.markItemsPurchased(selectedIds)
        },
      )
    }
  }
}

@Composable
private fun SummaryCard(
  summary: BundleCheckSummary,
  warning: String?,
  purchased: Boolean,
) {
  Card(
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Column(modifier = Modifier.padding(16.dp)) {
      val headline =
        when {
          summary.totalCompared == 0 -> "Nothing to compare"
          summary.allJudged -> "${summary.floorNewPercent}% new (${summary.confirmedNewCount} of ${summary.totalCompared})"
          else -> "${summary.floorNewPercent}% – ${summary.ceilingNewPercent}% new"
        }

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          text = headline,
          style = MaterialTheme.typography.headlineSmall,
          fontWeight = FontWeight.Bold,
          color = MaterialTheme.colorScheme.onPrimaryContainer,
        )
        if (purchased) {
          Surface(
            color = MaterialTheme.colorScheme.secondary,
            shape = MaterialTheme.shapes.small,
          ) {
            Text(
              text = "PURCHASED",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSecondary,
              modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            )
          }
        }
      }

      Spacer(Modifier.height(6.dp))

      val breakdown = buildString {
        append("${summary.confirmedNewCount} confirmed new")
        if (summary.confirmedOwnedCount > 0) append(" · ${summary.confirmedOwnedCount} owned")
        if (summary.unjudgedCandidateCount > 0) append(" · ${summary.unjudgedCandidateCount} to judge")
      }
      Text(
        text = breakdown,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onPrimaryContainer,
      )

      if (summary.skippedByType.isNotEmpty()) {
        Spacer(Modifier.height(4.dp))
        val skippedStr =
          summary.skippedByType.entries.sortedBy { it.key }.joinToString(", ") { (k, v) -> "$v $k" }
        Text(
          text = "Skipped non-ebooks: $skippedStr",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f),
        )
      }

      if (!warning.isNullOrBlank()) {
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
          Icon(
            Icons.Filled.WarningAmber,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.size(16.dp),
          )
          Spacer(Modifier.width(6.dp))
          Text(
            text = warning,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
          )
        }
      }
    }
  }
}

@Composable
private fun SectionHeader(title: String, subtitle: String, expanded: Boolean, onToggle: () -> Unit) {
  Row(
    modifier = Modifier.fillMaxWidth().clickable(onClick = onToggle).padding(top = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Column(modifier = Modifier.weight(1f)) {
      Text(text = title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
      Text(
        text = subtitle,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
    Icon(
      imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
      contentDescription = if (expanded) "Collapse section" else "Expand section",
    )
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CandidateItemCard(
  item: BundleItemUiModel,
  isNear: Boolean,
  onSetVerdict: (ItemVerdict) -> Unit,
  onTogglePlanToRead: () -> Unit,
) {
  val buckets = bucketColors(isSystemInDarkTheme())
  val tone = if (isNear) buckets.near else buckets.candidate

  Card(
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Column(modifier = Modifier.padding(14.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
          text = item.matched.item.title,
          style = MaterialTheme.typography.titleSmall,
          fontWeight = FontWeight.SemiBold,
          modifier = Modifier.weight(1f),
        )
        if (item.bought) {
          Icon(
            Icons.Filled.CheckCircle,
            contentDescription = "Purchased",
            tint = MaterialTheme.colorScheme.secondary,
            modifier = Modifier.size(18.dp),
          )
        }
      }

      val metaParts = listOfNotNull(item.matched.item.edition, item.matched.item.authors)
      if (metaParts.isNotEmpty()) {
        Spacer(Modifier.height(4.dp))
        Text(
          text = metaParts.joinToString(" · "),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }

      Spacer(Modifier.height(8.dp))
      Surface(
        color = tone.container,
        shape = MaterialTheme.shapes.small,
        modifier = Modifier.fillMaxWidth(),
      ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
          item.matched.matches.forEachIndexed { idx, match ->
            if (idx > 0) HorizontalDivider()
            val sourceLabel =
              when (match.book.source) {
                BookSource.CALIBRE_SNAPSHOT -> "Calibre"
                BookSource.HUMBLE_ACCOUNT -> "Humble"
                BookSource.BUNDLE_PURCHASE -> "Purchased"
                BookSource.MANUAL -> "Manual"
              }
            val matchStatus = item.matchedBookStatuses[match.book.id] ?: ReadingStatus.NONE
            Row(
              modifier = Modifier.fillMaxWidth(),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              Text(
                text = "${match.book.title}  [$sourceLabel]",
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                color = tone.text,
                modifier = Modifier.weight(1f, fill = false),
              )
              if (matchStatus != ReadingStatus.NONE) {
                ReadingStatusPill(status = matchStatus)
              }
            }
            val details = buildList {
              if (match.book.authors.isNotEmpty()) add(match.book.authors.joinToString(", "))
              if (!match.book.pubDate.isNullOrBlank()) add(match.book.pubDate.orEmpty())
            }
            if (details.isNotEmpty()) {
              Text(
                text = details.joinToString(" · "),
                style = MaterialTheme.typography.labelSmall,
                color = tone.text,
              )
            }
            if (match.titlesDiffer) {
              Text(
                text = "Titles differ — check the edition",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = tone.text,
              )
            }
          }
        }
      }

      Spacer(Modifier.height(10.dp))

      FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val currentVerdict = item.matched.verdict
        FilterChip(
          selected = currentVerdict == ItemVerdict.OWNED,
          onClick = {
            onSetVerdict(if (currentVerdict == ItemVerdict.OWNED) ItemVerdict.UNJUDGED else ItemVerdict.OWNED)
          },
          label = { Text("Owned") },
          leadingIcon =
            if (currentVerdict == ItemVerdict.OWNED) {
              { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
            } else null,
        )
        if (!isNear) {
          FilterChip(
            selected = currentVerdict == ItemVerdict.NEWER_EDITION,
            onClick = {
              onSetVerdict(
                if (currentVerdict == ItemVerdict.NEWER_EDITION) ItemVerdict.UNJUDGED
                else ItemVerdict.NEWER_EDITION
              )
            },
            label = { Text("Newer edition (want)") },
            leadingIcon =
              if (currentVerdict == ItemVerdict.NEWER_EDITION) {
                { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
              } else null,
          )
        }
        FilterChip(
          selected = currentVerdict == ItemVerdict.DISTINCT,
          onClick = {
            onSetVerdict(
              if (currentVerdict == ItemVerdict.DISTINCT) ItemVerdict.UNJUDGED else ItemVerdict.DISTINCT
            )
          },
          label = { Text("Distinct book") },
          leadingIcon =
            if (currentVerdict == ItemVerdict.DISTINCT) {
              { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
            } else null,
        )
        if (item.readingStatus == ReadingStatus.READ) {
          ReadingStatusPill(status = ReadingStatus.READ)
        } else {
          val isPlanToRead = item.readingStatus == ReadingStatus.PLAN_TO_READ
          FilterChip(
            selected = isPlanToRead,
            onClick = onTogglePlanToRead,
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
        }
      }
    }
  }
}

@Composable
private fun ReadingStatusPill(status: ReadingStatus) {
  val isRead = status == ReadingStatus.READ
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

@Composable
private fun MissingItemCard(
  item: BundleItemUiModel,
  onTogglePlanToRead: () -> Unit,
) {
  val tone = bucketColors(isSystemInDarkTheme()).new
  Card(
    colors = CardDefaults.cardColors(containerColor = tone.container),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(14.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Column(modifier = Modifier.weight(1f)) {
        Text(
          text = item.matched.item.title,
          style = MaterialTheme.typography.bodyMedium,
          fontWeight = FontWeight.Medium,
          color = tone.text,
        )
        val meta = listOfNotNull(item.matched.item.edition, item.matched.item.authors)
        if (meta.isNotEmpty()) {
          Spacer(Modifier.height(2.dp))
          Text(
            text = meta.joinToString(" · "),
            style = MaterialTheme.typography.bodySmall,
            color = tone.text,
          )
        }
      }
      if (item.readingStatus == ReadingStatus.READ) {
        ReadingStatusPill(status = ReadingStatus.READ)
      } else {
        val isPlanToRead = item.readingStatus == ReadingStatus.PLAN_TO_READ
        FilterChip(
          selected = isPlanToRead,
          onClick = onTogglePlanToRead,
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
      }
      if (item.bought) {
        Icon(
          Icons.Filled.CheckCircle,
          contentDescription = "Purchased",
          tint = tone.text,
          modifier = Modifier.size(18.dp),
        )
      }
    }
  }
}

@Composable
private fun MarkPurchasedDialog(
  items: List<BundleItemUiModel>,
  onDismiss: () -> Unit,
  onConfirm: (List<Long>) -> Unit,
) {
  val selected = remember(items) {
    mutableStateMapOf<Long, Boolean>().apply {
      items.forEach { item ->
        // Default-select items not marked OWNED
        put(item.entityId, item.matched.verdict != ItemVerdict.OWNED)
      }
    }
  }

  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Add to Owned Library") },
    text = {
      Column(modifier = Modifier.fillMaxWidth()) {
        Text(
          "Selected titles will be saved in your in-app Purchased overlay so future bundle checks treat them as owned even before syncing Calibre.",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
        LazyColumn(modifier = Modifier.height(280.dp)) {
          items(items, key = { it.entityId }) { item ->
            Row(
              modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Checkbox(
                checked = selected[item.entityId] == true,
                onCheckedChange = { checked -> selected[item.entityId] = checked },
              )
              Text(
                text = item.matched.item.title,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
              )
            }
          }
        }
      }
    },
    confirmButton = {
      val chosen = selected.filterValues { it }.keys.toList()
      Button(
        onClick = { onConfirm(chosen) },
        enabled = chosen.isNotEmpty(),
      ) {
        Text("Save ${chosen.size} Book(s)")
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) { Text("Cancel") }
    },
  )
}
