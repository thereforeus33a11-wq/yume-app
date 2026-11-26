package com.opendroid.ai.social.core.ai

import com.opendroid.ai.data.repository.SocialRepository
import com.opendroid.ai.social.domain.model.PostStatus
import com.opendroid.ai.social.domain.model.SocialInsight
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What the counted numbers show: how announcements did against other posts, the best post, and
 * the platform with the most reach. Each insight holds only the numbers and what follows from
 * them; there is no advice, no guessed cause and no confidence score, and when there is nothing
 * to count there is no insight at all.
 */
@Singleton
class SocialInsightsEngine @Inject constructor(
    private val socialRepository: SocialRepository
) {

    suspend fun generateInsights(): List<SocialInsight> = withContext(Dispatchers.Default) {
        val posts = socialRepository.getPostsByStatus(PostStatus.PUBLISHED)
        val now = System.currentTimeMillis()
        val sevenDaysAgo = now - 7 * 86400_000L
        val recentSnapshots = socialRepository.getSnapshotsSince(sevenDaysAgo)

        val insights = mutableListOf<SocialInsight>()
        val percent = { value: Float -> String.format(Locale.getDefault(), "%.1f", value) }

        // 1. Announcements against the other posts
        if (posts.size >= 2) {
            val announcementPosts = posts.filter { it.contentType.name == "ANNOUNCEMENT" || it.contentType.name == "PRODUCT_UPDATE" }
            val otherPosts = posts.filter { it.contentType.name != "ANNOUNCEMENT" && it.contentType.name != "PRODUCT_UPDATE" }

            val avgAnnouncementEngage = if (announcementPosts.isNotEmpty()) announcementPosts.map { it.engagementRate }.average().toFloat() else 0f
            val avgOtherEngage = if (otherPosts.isNotEmpty()) otherPosts.map { it.engagementRate }.average().toFloat() else 0f

            if (avgAnnouncementEngage > avgOtherEngage && avgOtherEngage > 0f) {
                val diffPercent = ((avgAnnouncementEngage - avgOtherEngage) / avgOtherEngage * 100).toInt()
                insights.add(
                    SocialInsight(
                        id = UUID.randomUUID().toString(),
                        observedData = "Announcement posts averaged ${percent(avgAnnouncementEngage)}% engagement vs ${percent(avgOtherEngage)}% for your other posts, across ${posts.size} published posts.",
                        calculatedInsight = "Announcements got $diffPercent% more engagement than your other posts.",
                        category = "CONTENT_STRATEGY"
                    )
                )
            }
        }

        // 2. The best post
        val top = socialRepository.getTopPerformingPosts(1).firstOrNull()
        if (top != null) {
            insights.add(
                SocialInsight(
                    id = UUID.randomUUID().toString(),
                    observedData = "Top post '${top.content.take(45)}...' on ${top.platform.displayName}: ${top.likesCount} likes, ${top.commentsCount} comments, ${top.reach} reach.",
                    calculatedInsight = null,
                    category = "TOP_POST"
                )
            )
        }

        // 3. The platform with the most reach this week
        if (recentSnapshots.isNotEmpty()) {
            val bestPlatform = recentSnapshots.groupBy { it.platform }
                .maxByOrNull { entry -> entry.value.sumOf { it.reach ?: 0 } }
            if (bestPlatform != null) {
                val totalReach = bestPlatform.value.sumOf { it.reach ?: 0 }
                insights.add(
                    SocialInsight(
                        id = UUID.randomUUID().toString(),
                        observedData = "${bestPlatform.key.displayName} had $totalReach reach in the last 7 days.",
                        calculatedInsight = "${bestPlatform.key.displayName} had the most reach of your platforms this week.",
                        category = "PLATFORM_AUDIENCE"
                    )
                )
            }
        }

        insights
    }
}
