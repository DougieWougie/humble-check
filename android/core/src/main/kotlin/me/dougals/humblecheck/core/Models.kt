package me.dougals.humblecheck.core

import kotlinx.serialization.Serializable

@Serializable
enum class BookSource {
  CALIBRE_SNAPSHOT,
  HUMBLE_ACCOUNT,
  BUNDLE_PURCHASE,
  MANUAL,
}

@Serializable
data class OwnedBook(
  val id: Long,
  val title: String,
  val authors: List<String> = emptyList(),
  val pubDate: String? = null,
  val source: BookSource = BookSource.CALIBRE_SNAPSHOT,
  val externalId: String? = null,
  val bundleName: String? = null,
  val formats: List<String> = emptyList(),
)

@Serializable
data class BundleItem(
  val title: String,
  val itemKey: String? = null,
  val contentType: String? = null,
  val edition: String? = null,
  val authors: String? = null,
)

data class ParsedBundle(
  val name: String?,
  val items: List<BundleItem>,
  val expectedTotalItems: Int? = null,
  val warning: String? = null,
)

@Serializable
enum class MatchBucket {
  NOT_IN_LIBRARY,
  OWNED_CANDIDATE,
  NEAR,
}

@Serializable
enum class ItemVerdict {
  UNJUDGED,
  OWNED,
  NEWER_EDITION,
  DISTINCT,
}

@Serializable
enum class ReadingStatus {
  NONE,
  PLAN_TO_READ,
  READ,
}

@Serializable
data class ReadingRecord(
  val bookKey: String,
  val baseTitle: String,
  val title: String,
  val authors: List<String> = emptyList(),
  val editionNumber: Int? = null,
  val status: ReadingStatus,
  val updatedAt: Long = 0L,
)

data class MatchedBookInfo(
  val book: OwnedBook,
  val titlesDiffer: Boolean,
)

data class MatchedBundleItem(
  val item: BundleItem,
  val bucket: MatchBucket,
  val matches: List<MatchedBookInfo>,
  val verdict: ItemVerdict = ItemVerdict.UNJUDGED,
)

data class BundleCheckSummary(
  val totalCompared: Int,
  val skippedByType: Map<String, Int>,
  val notInLibraryCount: Int,
  val ownedCandidateCount: Int,
  val nearCount: Int,
  val confirmedNewCount: Int,
  val confirmedOwnedCount: Int,
  val unjudgedCandidateCount: Int,
  val floorNewPercent: Int,
  val ceilingNewPercent: Int,
) {
  val allJudged: Boolean
    get() = unjudgedCandidateCount == 0
}

data class BundleCheckResult(
  val bundleName: String,
  val items: List<MatchedBundleItem>,
  val skippedByType: Map<String, Int>,
  val summary: BundleCheckSummary,
)
