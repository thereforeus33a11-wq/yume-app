package com.opendroid.ai.social.core.analytics

import com.opendroid.ai.data.repository.SocialRepository
import com.opendroid.ai.social.domain.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.*
import javax.inject.Inject
import javax.inject.Singleton

data class AnalyticsSummary(
    val totalFollowers: Int,
    val totalReach: Int,
    val totalImpressions: Int,
    val averageEngagementRate: Float,
    val totalPosts: Int,
    val followersGrowthDelta: Int,
    val reachGrowthDelta: Int,
    val periodLabel: String
)

@Singleton
class SocialAnalyticsEngine @Inject constructor(
    private val socialRepository: SocialRepository
) {

    suspend fun getSummary(rangeDays: Int = 7): AnalyticsSummary = withContext(Dispatchers.Default) {
        val now = System.currentTimeMillis()
        val currentPeriodStart = now - (rangeDays * 86400_000L)
        val previousPeriodStart = currentPeriodStart - (rangeDays * 86400_000L)

        val currentSnapshots = socialRepository.getSnapshotsBetween(currentPeriodStart, now)
        val prevSnapshots = socialRepository.getSnapshotsBetween(previousPeriodStart, currentPeriodStart)
        val publishedPosts = socialRepository.getPostsByStatus(PostStatus.PUBLISHED)
            .filter { (it.publishedTime ?: it.createdAt) >= currentPeriodStart }

        val totalFollowers = currentSnapshots.groupBy { it.platform }
            .values.mapNotNull { list -> list.maxByOrNull { it.timestamp }?.followersCount }
            .sum()

        val prevFollowers = prevSnapshots.groupBy { it.platform }
            .values.mapNotNull { list -> list.maxByOrNull { it.timestamp }?.followersCount }
            .sum()

        val totalReach = currentSnapshots.sumOf { it.reach ?: 0 }
        val prevReach = prevSnapshots.sumOf { it.reach ?: 0 }
        val totalImpressions = currentSnapshots.sumOf { it.impressions ?: 0 }

        val nonZeroEngagements = currentSnapshots.mapNotNull { it.engagementRate }.filter { it > 0f }
        val avgEngagement = if (nonZeroEngagements.isNotEmpty()) nonZeroEngagements.average().toFloat() else 0f

        AnalyticsSummary(
            totalFollowers = totalFollowers,
            totalReach = totalReach,
            totalImpressions = totalImpressions,
            averageEngagementRate = avgEngagement,
            totalPosts = publishedPosts.size,
            followersGrowthDelta = totalFollowers - prevFollowers,
            reachGrowthDelta = totalReach - prevReach,
            periodLabel = "Last $rangeDays Days"
        )
    }

    /**
     * The last seven days, counted: posts published, reach, impressions, engagement, follower
     * change, comments received on published posts and replies sent. The top platform and post
     * are the best performing published post's, and null when nothing has been published.
     * Nothing in the report is written for him: there is no summary and no advice.
     */
    suspend fun generateWeeklyReport(): SocialReport = withContext(Dispatchers.Default) {
        val now = System.currentTimeMillis()
        val sevenDaysAgo = now - 7 * 86400_000L

        val summary = getSummary(7)
        val published = socialRepository.getPostsByStatus(PostStatus.PUBLISHED)
        val topPost = socialRepository.getTopPerformingPosts(1).firstOrNull()
        val repliesSent = socialRepository.getAllCommentsFlow().first().count { comment ->
            comment.replyStatus == CommentReplyStatus.REPLIED && (comment.replyTimestamp ?: 0L) >= sevenDaysAgo
        }

        val dateFormat = SimpleDateFormat("MMM d", Locale.getDefault())
        val periodTitle = "${dateFormat.format(Date(sevenDaysAgo))} – ${dateFormat.format(Date(now))}"

        SocialReport(
            id = UUID.randomUUID().toString(),
            periodTitle = periodTitle,
            startDate = sevenDaysAgo,
            endDate = now,
            totalFollowersDelta = summary.followersGrowthDelta,
            totalReach = summary.totalReach,
            totalImpressions = summary.totalImpressions,
            averageEngagementRate = summary.averageEngagementRate,
            totalPostsPublished = summary.totalPosts,
            totalCommentsReceived = published.sumOf { it.commentsCount },
            totalRepliesSent = repliesSent,
            topPlatform = topPost?.platform,
            topPostSummary = topPost?.content?.take(80),
            generatedAt = now
        )
    }

    companion object {
        /**
         * The report as lines of text, for the step that reads it to him and for Copy and Share.
         * Only counted numbers; "+" only where the number went up.
         */
        fun reportLines(report: SocialReport, locale: Locale = Locale.getDefault()): List<String> = buildList {
            add("Posts published: ${report.totalPostsPublished}")
            add("Reach: ${report.totalReach}")
            add("Impressions: ${report.totalImpressions}")
            add("Average engagement: ${String.format(locale, "%.1f", report.averageEngagementRate)}%")
            add("Follower change: ${signed(report.totalFollowersDelta)}")
            add("Comments on published posts: ${report.totalCommentsReceived}")
            add("Replies sent: ${report.totalRepliesSent}")
            val platform = report.topPlatform
            if (platform == null) {
                add("Top post: no published posts yet")
            } else {
                add("Top platform: ${platform.displayName}")
                report.topPostSummary?.let { add("Top post: \"$it\"") }
            }
        }

        private fun signed(n: Int): String = if (n > 0) "+$n" else n.toString()
    }
}
