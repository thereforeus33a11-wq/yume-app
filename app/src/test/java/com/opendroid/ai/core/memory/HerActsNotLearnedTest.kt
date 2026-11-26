package com.opendroid.ai.core.memory

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.opendroid.ai.core.agent.DeviceStateProvider
import com.opendroid.ai.core.memory.graph.PersonalGrowthEngine
import com.opendroid.ai.core.routine.FakeNotificationDao
import com.opendroid.ai.core.routine.FakeSensitiveMemoryStore
import com.opendroid.ai.core.security.ProfileStoreResult
import com.opendroid.ai.core.security.UserProfile
import com.opendroid.ai.core.security.UserProfileStore
import com.opendroid.ai.data.db.MigrationTestApplication
import com.opendroid.ai.data.db.OpenDroidDatabase
import com.opendroid.ai.data.repository.ConversationRepository
import com.opendroid.ai.data.repository.MemoryRepository
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Own-life rule 11: her acts are never learned as his. A step of a plan she started stays in
 * the task history, but what she opened, called or texted does not become a pattern of his in
 * the Personal Knowledge Graph, which his planner and her reply prompt are both given; and an
 * app her plan brings to the front is not noted as an app he opened.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = MigrationTestApplication::class)
class HerActsNotLearnedTest {

    private lateinit var database: OpenDroidDatabase
    private lateinit var memoryManager: MemoryManager
    private lateinit var growth: PersonalGrowthEngine

    @Before
    fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, OpenDroidDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val memoryRepository = MemoryRepository(database.memoryDao(), database.taskHistoryDao(), database.macroDao())
        val conversationRepository = ConversationRepository(database, database.conversationDao(), database.chatSessionDao())
        val workingMemory = WorkingMemory(context, DeviceStateProvider(context))
        val notificationIntelligence = NotificationIntelligence(FakeNotificationDao(), memoryRepository)
        val memoryExtractor = MemoryExtractor(memoryRepository)
        growth = PersonalGrowthEngine(
            memoryRepository = memoryRepository,
            sensitiveMemoryStore = FakeSensitiveMemoryStore(),
            workingMemory = workingMemory,
            notificationIntelligence = notificationIntelligence
        )
        memoryManager = MemoryManager(
            workingMemory = workingMemory,
            episodicMemory = EpisodicMemory(conversationRepository),
            semanticMemory = SemanticMemory(memoryRepository, memoryExtractor),
            proceduralMemory = ProceduralMemory(memoryRepository),
            personalGrowthEngine = growth,
            memoryExtractor = memoryExtractor,
            conversationRepository = conversationRepository,
            memoryRepository = memoryRepository,
            notificationIntelligence = notificationIntelligence,
            userProfileStore = NoProfileStore,
            context = context
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    private suspend fun log(planId: String, action: String, params: Map<String, String>, learn: Boolean) {
        memoryManager.logTaskExecution(
            stepId = "s1",
            planId = planId,
            description = action,
            actionType = action,
            params = params,
            success = true,
            resultData = null,
            errorMessage = null,
            learnFromIt = learn
        )
    }

    @Test
    fun `her steps go into the history but teach the graph nothing about him`() = runBlocking {
        val before = growth.generateSynthesizedContext("")
        repeat(3) { day ->
            log("her-$day", "OPEN_APP", mapOf("appName" to "TikTok"), learn = false)
            log("her-text-$day", "SEND_WHATSAPP", mapOf("contactName" to "Mika"), learn = false)
        }

        assertEquals(before, growth.generateSynthesizedContext(""))
        assertFalse(database.memoryDao().getAllMemories().any { it.key.startsWith("pkg_node_pattern_") })
        assertEquals(1, database.taskHistoryDao().getTaskHistoryForPlan("her-0").size)
    }

    @Test
    fun `his own steps are still learned`() = runBlocking {
        repeat(3) { day -> log("his-$day", "OPEN_APP", mapOf("appName" to "TikTok"), learn = true) }

        assertTrue(database.memoryDao().getAllMemories().any { it.key == "pkg_node_pattern_app_tiktok" })
    }

    @Test
    fun `the loop marks the steps and the screen time of a plan she started as hers`() {
        val loop = File("src/main/java/com/opendroid/ai/core/agent/AgentLoop.kt").readText()
        assertTrue(loop.contains("learnFromIt = !startedByHer(currentPlanState.planId)"))
        assertTrue(loop.contains("isPersonaPlan(planId) || planStarts.of(planId)?.who in HER_STARTERS"))
        assertTrue(loop.contains("if (hers) herPlanMark.herPlanStarted() else herPlanMark.hisPlanStarted()"))
        assertTrue(loop.contains("if (hers) herPlanMark.herPlanEnded()"))
        // Every way a plan runs goes through the loop that sets the mark.
        assertEquals(1, Regex("""runPlanSteps\(plan, context, sessionId, autoApproved\)""").findAll(loop).count())

        val service = File("src/main/java/com/opendroid/ai/accessibility/OpenDroidAccessibilityService.kt").readText()
        assertTrue(service.contains("!hisScreen.lent && !agentLoop.herPlanInFlight()"))
    }

    @Test
    fun `the mark holds while her plan runs and a moment after, and his plan clears it`() {
        val mark = com.opendroid.ai.core.agent.HerPlanMark()
        assertFalse(mark.inFlight(1_000L))

        mark.herPlanStarted()
        assertTrue(mark.inFlight(Long.MAX_VALUE - 1))

        mark.herPlanEnded(now = 10_000L)
        assertTrue(mark.inFlight(10_000L + com.opendroid.ai.core.agent.HerPlanMark.GRACE_MS - 1))
        assertFalse(mark.inFlight(10_000L + com.opendroid.ai.core.agent.HerPlanMark.GRACE_MS))

        mark.herPlanStarted()
        mark.hisPlanStarted()
        assertFalse(mark.inFlight(10_001L))
    }

    private object NoProfileStore : UserProfileStore {
        override fun read(): ProfileStoreResult<UserProfile?> = ProfileStoreResult.Success(null)
        override fun write(profile: UserProfile): ProfileStoreResult<Unit> = ProfileStoreResult.Success(Unit)
        override fun migrateLegacyProfile(): ProfileStoreResult<Unit> = ProfileStoreResult.Success(Unit)
        override fun resetForReentry(): ProfileStoreResult<Unit> = ProfileStoreResult.Success(Unit)
    }
}
