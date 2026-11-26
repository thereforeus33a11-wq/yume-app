package com.opendroid.ai.social.core

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.opendroid.ai.core.security.SocialCredentialStore
import com.opendroid.ai.data.db.MigrationTestApplication
import com.opendroid.ai.data.db.OpenDroidDatabase
import com.opendroid.ai.data.repository.MemoryRepository
import com.opendroid.ai.data.repository.SocialRepository
import com.opendroid.ai.social.core.adapter.*
import com.opendroid.ai.social.core.ai.SocialInsightsEngine
import com.opendroid.ai.social.core.analytics.SocialAnalyticsEngine
import com.opendroid.ai.social.core.audit.SocialActor
import com.opendroid.ai.social.core.audit.SocialAuditLogger
import com.opendroid.ai.social.core.worker.PostReminder
import com.opendroid.ai.social.core.worker.SocialPostReminders
import com.opendroid.ai.social.domain.model.*
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Locale
import java.util.TimeZone

/**
 * A scheduled post is a reminder at its time and publishing stays his tap (plan rule 5); a draft
 * is credited to whoever wrote it; the weekly report holds only counted numbers.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = MigrationTestApplication::class)
class SocialSchedulingAndReportTest {

    private lateinit var database: OpenDroidDatabase
    private lateinit var repository: SocialRepository
    private lateinit var manager: SocialManager
    private val reminders = RecordingReminders()

    private val fakePlatform = Interceptor { chain ->
        Response.Builder()
            .request(chain.request())
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("stub")
            .body("""{"ok":true,"result":{"message_id":7}}""".toResponseBody())
            .build()
    }

    private object Credentials : SocialCredentialStore {
        override fun getCredentials(accountId: String, platform: SocialPlatform) = SocialCredentials(
            accountId = accountId,
            platform = platform,
            accessToken = "real-token",
            botToken = "123:$accountId",
            channelOrTargetId = "@channel"
        )
        override fun saveCredentials(credentials: SocialCredentials) = true
        override fun removeCredentials(accountId: String, platform: SocialPlatform) = true
        override fun hasCredentials(accountId: String, platform: SocialPlatform) = true
        override fun clearAll() = true
    }

    private class RecordingReminders : SocialPostReminders {
        val armed = mutableMapOf<String, Long>()
        val disarmed = mutableListOf<String>()
        var notificationsOn = true
        override fun arm(postId: String, atMillis: Long) { armed[postId] = atMillis }
        override fun ensureArmed(postId: String, atMillis: Long) { armed.putIfAbsent(postId, atMillis) }
        override fun disarm(postId: String) { armed.remove(postId); disarmed += postId }
        override fun canShow(): Boolean = notificationsOn
    }

    @Before
    fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, OpenDroidDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = SocialRepository(
            database.socialAccountDao(),
            database.socialPostDao(),
            database.socialCommentDao(),
            database.socialInteractionDao(),
            database.socialAnalyticsDao(),
            database.socialCampaignDao(),
            database.socialAuditLogDao()
        )
        val client = OkHttpClient.Builder().addInterceptor(fakePlatform).build()
        manager = SocialManager(
            context = context,
            socialRepository = repository,
            credentialStore = Credentials,
            auditLogger = SocialAuditLogger(repository),
            memoryRepository = MemoryRepository(database.memoryDao(), database.taskHistoryDao(), database.macroDao()),
            telegramAdapter = TelegramAdapter(client),
            discordAdapter = DiscordAdapter(client),
            xAdapter = XAdapter(client),
            linkedInAdapter = LinkedInAdapter(client),
            youTubeAdapter = YouTubeAdapter(client),
            instagramAdapter = InstagramAdapter(client),
            facebookAdapter = FacebookAdapter(client),
            reminders = reminders
        )
        runBlocking {
            repository.saveAccount(
                SocialAccount(
                    "tg", SocialPlatform.TELEGRAM, "bot", "Bot", status = AccountStatus.CONNECTED,
                    permissions = listOf(SocialPermission.PUBLISH_POSTS, SocialPermission.REPLY_TO_COMMENTS)
                )
            )
        }
    }

    @After
    fun tearDown() {
        database.close()
    }

    private suspend fun draft(actor: String = SocialActor.USER, at: Long? = null): SocialPost =
        manager.createDraft("tg", SocialPlatform.TELEGRAM, "hello", scheduledPublishTime = at, actor = actor)

    // ── SCHEDULING IS A REMINDER ─────────────────────────────────────────────

    @Test
    fun `scheduling a post arms its reminder and marks it scheduled, even when it awaits approval`() = runBlocking {
        val post = draft()
        assertTrue(post.requiresApproval)

        val result = manager.schedulePost(post.id, 5_000_000L)

        assertTrue(result.isSuccess)
        assertEquals(PostStatus.SCHEDULED, repository.getPostById(post.id)!!.status)
        assertEquals(5_000_000L, reminders.armed[post.id])
    }

    @Test
    fun `a draft made with a time is scheduled and reminded, and moving it moves the reminder`() = runBlocking {
        val post = draft(at = 1_000L)
        assertEquals(PostStatus.SCHEDULED, post.status)
        assertEquals(1_000L, reminders.armed[post.id])

        manager.schedulePost(post.id, 9_000L)

        assertEquals(9_000L, reminders.armed[post.id])
    }

    @Test
    fun `cancelling, deleting or publishing a post takes its reminder away`() = runBlocking {
        val cancelled = draft(at = 1_000L)
        val deleted = draft(at = 2_000L)
        val published = draft(at = 3_000L)

        manager.cancelPost(cancelled.id)
        manager.deletePost(deleted.id)
        assertTrue(manager.publishPost(published.id, SocialActor.USER).isSuccess)

        assertEquals(PostStatus.CANCELLED, repository.getPostById(cancelled.id)!!.status)
        assertNull(repository.getPostById(deleted.id))
        assertTrue(reminders.armed.isEmpty())
        assertEquals(listOf(cancelled.id, deleted.id, published.id), reminders.disarmed)
    }

    @Test
    fun `nothing publishes a scheduled post, its reminder only says it is due`() = runBlocking {
        val post = draft(at = 1_000L)
        val stored = repository.getPostById(post.id)

        assertEquals(PostReminder.Due.NOW, PostReminder.due(stored, now = 1_000L))
        assertEquals(PostReminder.Due.LATER, PostReminder.due(stored, now = 1_000L - PostReminder.EARLY_MILLIS - 1))
        assertEquals(PostStatus.SCHEDULED, repository.getPostById(post.id)!!.status)

        manager.cancelPost(post.id)
        assertEquals(PostReminder.Due.NO_LONGER, PostReminder.due(repository.getPostById(post.id), now = 1_000L))
        assertEquals(PostReminder.Due.NO_LONGER, PostReminder.due(null, now = 1_000L))
    }

    @Test
    fun `the reminder names the platform, not the words, and says nothing goes out by itself`() {
        assertEquals("Your Telegram post is due", PostReminder.title(SocialPlatform.TELEGRAM))
        assertTrue(PostReminder.TEXT.contains("Nothing is posted until you tap Publish."))

        val utc = TimeZone.getTimeZone("UTC")
        val shown = PostReminder.setText(0L, canShow = true, locale = Locale.UK, zone = utc)
        assertTrue(shown, shown.startsWith("Reminder set for 1 Jan 1970"))
        assertTrue(shown.endsWith("Nothing is posted until you tap Publish."))
        val off = PostReminder.setText(0L, canShow = false, locale = Locale.UK, zone = utc)
        assertTrue(off.endsWith(PostReminder.CANNOT_SHOW))
    }

    @Test
    fun `approving a draft with a time arms its reminder`() = runBlocking {
        val post = draft()
        repository.savePost(repository.getPostById(post.id)!!.copy(scheduledPublishTime = 7_000L))

        assertTrue(manager.approvePost(post.id).isSuccess)

        assertEquals(PostStatus.SCHEDULED, repository.getPostById(post.id)!!.status)
        assertEquals(7_000L, reminders.armed[post.id])
    }

    @Test
    fun `at start-up only scheduled posts still to come get a reminder, so none goes off twice`() = runBlocking {
        val past = draft(at = 1_000L)
        val future = draft(at = 9_000_000L)
        reminders.armed.clear()

        com.opendroid.ai.social.core.worker.SocialReminderStartup(repository, reminders).armMissing(now = 5_000L)

        assertEquals(mapOf(future.id to 9_000_000L), reminders.armed)
        assertFalse(past.id in reminders.armed)
    }

    // ── WHO DRAFTED IT ───────────────────────────────────────────────────────

    @Test
    fun `a draft is credited to whoever wrote it, never to an AI writer`() = runBlocking {
        draft(actor = SocialActor.USER)
        draft(actor = SocialActor.YUME)
        draft(actor = SocialActor.COMPOSER)

        val actors = repository.getRecentAuditLogs().filter { it.action == "DRAFTED_POST" }.map { it.actor }.sorted()

        assertEquals(listOf("COMPOSER", "USER", "YUME"), actors)
        assertEquals("you", SocialActor.label("USER"))
        assertEquals("her", SocialActor.label("YUME"))
    }

    // ── THE REPORT IS COUNTED ────────────────────────────────────────────────

    @Test
    fun `with nothing published the report counts zeros and invents no platform, post, summary or advice`() = runBlocking {
        val engine = SocialAnalyticsEngine(repository)
        val report = engine.generateWeeklyReport()

        assertNull(report.topPlatform)
        assertNull(report.topPostSummary)
        val lines = SocialAnalyticsEngine.reportLines(report, Locale.UK)
        assertTrue(lines.contains("Top post: no published posts yet"))
        assertTrue(lines.contains("Follower change: 0"))
        assertFalse(lines.joinToString().contains("OpenDroid"))
        assertTrue(SocialInsightsEngine(repository).generateInsights().isEmpty())
    }

    @Test
    fun `a published post is the report's top post and the insight holds only its numbers`() = runBlocking {
        val post = draft()
        assertTrue(manager.publishPost(post.id, SocialActor.USER).isSuccess)

        val report = SocialAnalyticsEngine(repository).generateWeeklyReport()
        val insights = SocialInsightsEngine(repository).generateInsights()

        assertEquals(SocialPlatform.TELEGRAM, report.topPlatform)
        assertEquals("hello", report.topPostSummary)
        assertEquals(1, insights.size)
        assertNull(insights.single().calculatedInsight)
        assertTrue(insights.single().observedData.startsWith("Top post 'hello"))
    }

    // ── WHAT IS GONE ─────────────────────────────────────────────────────────

    private fun main(path: String) = File("src/main/java/com/opendroid/ai/$path").readText()

    @Test
    fun `no level, rule or worker publishes or replies by itself`() {
        val all = File("src/main/java/com/opendroid/ai").walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .joinToString("\n") { it.readText() }
        for (gone in listOf("AutomationLevel", "SocialRuleEngine", "SocialInboxClassifier", "SocialScheduleWorker", "getDueScheduledPosts")) {
            assertFalse(gone, all.contains(gone))
        }
        val settings = main("ui/screens/social/SocialSettingsTab.kt")
        for (untrue in listOf("Custom Automation Rules", "Autonomous", "publish automatically", "AUTO_REPLY")) {
            assertFalse(untrue, settings.contains(untrue))
        }
        assertTrue(settings.contains("Text(PUBLISHING_LINE"))
        val calendar = main("ui/screens/social/SocialCalendarTab.kt")
        assertFalse(calendar.contains("AUTO PUBLISH"))
        assertFalse(calendar.contains("total queued"))
        assertFalse(main("ui/screens/social/SocialContentTab.kt").contains("automatically published"))
        assertFalse(main("actions/SocialActions.kt").contains("scheduled for publication"))
    }

    @Test
    fun `the report screen and step say only what was counted`() {
        for (path in listOf("ui/screens/social/SocialReportsTab.kt", "actions/SocialActions.kt", "social/core/analytics/SocialAnalyticsEngine.kt")) {
            val text = main(path)
            for (invented in listOf("aiSummary", "recommendations", "OpenDroid v1.1 milestone", "OPENDROID SOCIAL", "OpenDroid Social Report")) {
                assertFalse("$path: $invented", text.contains(invented))
            }
        }
        assertFalse(main("social/core/ai/SocialInsightsEngine.kt").contains("aiRecommendation"))
        assertFalse(main("social/core/ai/SocialInsightsEngine.kt").contains("OpenDroid AI Social Media Center"))
    }

    @Test
    fun `sandbox accounts exist only in debug builds`() {
        assertTrue(main("social/core/adapter/BaseSocialAdapter.kt").contains("com.opendroid.ai.BuildConfig.DEBUG &&"))
        val accounts = main("ui/screens/social/SocialAccountsTab.kt")
        assertTrue(accounts.contains("internal val SANDBOX_OFFERED: Boolean = com.opendroid.ai.BuildConfig.DEBUG"))
        assertTrue(accounts.contains("if (SANDBOX_OFFERED) {"))
        assertTrue(accounts.contains("if (useSandbox && SANDBOX_OFFERED)"))
        // The build he installs is not debuggable, so BuildConfig.DEBUG is false there.
        val gradle = File("build.gradle").readText()
        assertTrue(Regex("""personal \{\s*initWith debug\s*debuggable false""").containsMatchIn(gradle))
    }
}
