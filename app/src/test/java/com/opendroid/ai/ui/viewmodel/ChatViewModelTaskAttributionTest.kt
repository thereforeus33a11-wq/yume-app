package com.opendroid.ai.ui.viewmodel

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.opendroid.ai.core.agent.AgentState
import com.opendroid.ai.core.agent.ChatAgent
import com.opendroid.ai.core.agent.ChatErrorUiState
import com.opendroid.ai.core.llm.error.LLMError
import com.opendroid.ai.core.security.CredentialStoreResult
import com.opendroid.ai.core.security.ProviderCredentialId
import com.opendroid.ai.core.security.ProviderCredentialRecoveryState
import com.opendroid.ai.core.security.ProviderCredentialStore
import com.opendroid.ai.core.persona.PersonaActionRows
import com.opendroid.ai.core.persona.PersonaActions
import com.opendroid.ai.core.persona.PersonaPrompts
import com.opendroid.ai.data.db.OpenDroidDatabase
import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.data.models.Plan
import com.opendroid.ai.data.models.PlanStatus
import com.opendroid.ai.data.repository.ConversationRepository
import com.opendroid.ai.data.repository.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.nio.file.Files

/**
 * Attribution of the single shared agent state to chats, read from the session the agent
 * itself pinned. Chat A is where the user last typed, B is the chat on screen (the last
 * one created), C is a third chat.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ChatViewModelTaskAttributionTest {

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val agent = FakeChatAgent()
    private val collectors = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var database: OpenDroidDatabase
    private lateinit var repository: ConversationRepository
    private lateinit var viewModel: ChatViewModel
    private lateinit var chatA: String
    private lateinit var chatB: String
    private lateinit var chatC: String

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(context, OpenDroidDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = ConversationRepository(database, database.conversationDao(), database.chatSessionDao())
        runBlocking {
            chatC = repository.createSession("C")
            chatA = repository.createSession("A")
            chatB = repository.createSession("B")
        }
        viewModel = ChatViewModel(agent, repository, newSettingsRepository())
        // ChatScreen keeps these collected; WhileSubscribed flows stand still without it.
        collectors.launch { viewModel.sessions.collect {} }
        collectors.launch { viewModel.visibleAgentState.collect {} }
        collectors.launch { viewModel.runningSessionId.collect {} }
        awaitOnScreen(chatB)
    }

    @After
    fun tearDown() {
        collectors.cancel()
        database.close()
    }

    @Test
    fun `clearing a chat leaves a task running in another chat alone`() {
        agent.runTask(chatA)

        viewModel.clearChat()

        assertEquals(0, agent.cancelCalls)
    }

    @Test
    fun `clearing a chat cancels its own running task`() {
        agent.runTask(chatB)

        viewModel.clearChat()

        assertEquals(1, agent.cancelCalls)
    }

    @Test
    fun `clearing a chat cancels the plan waiting for approval in it`() {
        agent.proposePlan(chatB)

        viewModel.clearChat()

        assertEquals(1, agent.cancelCalls)
    }

    @Test
    fun `clearing a chat leaves a plan waiting for approval in another chat alone`() {
        agent.proposePlan(chatA)

        viewModel.clearChat()

        assertEquals(0, agent.cancelCalls)
    }

    @Test
    fun `deleting the chat on screen leaves a task running in another chat alone`() {
        agent.runTask(chatA)

        viewModel.deleteChat(chatB)

        assertEquals(0, agent.cancelCalls)
    }

    @Test
    fun `deleting a chat from elsewhere cancels the task running in it`() {
        typeMessageIn(chatA)
        agent.runTask(chatB)
        switchTo(chatC)

        viewModel.deleteChat(chatB)

        assertEquals(1, agent.cancelCalls)
    }

    @Test
    fun `deleting a chat from elsewhere cancels the plan waiting for approval in it`() {
        agent.proposePlan(chatA)

        viewModel.deleteChat(chatA)

        assertEquals(1, agent.cancelCalls)
    }

    @Test
    fun `clearing, deleting or rewinding a chat asks for no row about the plan it stops`() {
        // The row would be written after the chat was emptied and be the one thing left in
        // it, or stay in the table under a chat that no longer exists.
        agent.runTask(chatB)
        viewModel.clearChat()
        agent.proposePlan(chatB)
        viewModel.clearChat()
        agent.runTask(chatB)
        viewModel.editAndResend("no-such-message", "set an alarm for 8", context)
        agent.runTask(chatB)
        viewModel.deleteChat(chatB)

        assertEquals(listOf(false, false, false, false), agent.cancelRecords)
    }

    @Test
    fun `an edit in one chat leaves a row about the plan it stops in another`() {
        // The plan's rows are in chat A, which the edit in chat B does not rewind: without
        // a row, chat A would show a plan that started and nothing after it.
        agent.runTask(chatA)
        viewModel.editAndResend("no-such-message", "set an alarm for 8", context)
        agent.proposePlan(chatA)
        viewModel.editAndResend("no-such-message", "set an alarm for 8", context)

        assertEquals(listOf(true, true), agent.cancelRecords)
    }

    /** A plan that asked "Which number?" and was answered: its command m1, its question m2, his answer m3. */
    private fun askedAndAnswered(): List<ChatMessage> {
        collectors.launch { viewModel.conversationHistory.collect {} }
        agent.rowsNow = {
            runBlocking { database.conversationDao().getLastMessagesForSession(chatB, 50) }.map { it.id }.reversed()
        }
        val rows = listOf(
            his("m1", "text the beekeeper that the hives are ready", PersonaPrompts.OWNER_COMMAND_BADGE),
            app("m2", "Which number?"),
            his("m3", "the mobile one", PersonaPrompts.OWNER_ANSWER_BADGE)
        )
        runBlocking { rows.forEach { repository.insertMessage(chatB, it) } }
        await("the chat's rows on screen") { viewModel.conversationHistory.value.size == rows.size }
        return rows
    }

    private fun awaitResent(times: Int = 1) =
        await("the edited message re-sent") { agent.events.count { it.startsWith("send") } == times }

    @Test
    fun `an edit of his answer to a question the running plan asked leaves that plan to the re-sent message`() {
        askedAndAnswered()
        agent.runTask(chatB)

        viewModel.editAndResend("m3", "the landline", context)
        awaitResent()

        // Not cancelled by hand, with or without a row: a row asked for before the rewind
        // can be written first and deleted with the answer it follows. The re-sent message
        // stops the plan, and the loop puts it on record before it stores the message.
        assertEquals(emptyList<Boolean>(), agent.cancelRecords)
        // By then the rewind is over, and the command and the question still stand.
        assertEquals(listOf("send over [m1, m2]"), agent.events)
    }

    @Test
    fun `when that plan waits for another answer it is stopped by hand, after the rewind and with its row`() {
        askedAndAnswered()
        agent.runTask(chatB)
        agent.waitingForAnswerSessionId.value = chatB

        viewModel.editAndResend("m3", "the landline", context)
        awaitResent()

        // Left to the re-sent message, the plan would take the new text for the answer it
        // waits for. Stopped before the rewind, its row could be rewound with the answer.
        assertEquals(listOf("stop with a row over [m1, m2]", "send over [m1, m2]"), agent.events)
    }

    @Test
    fun `an edit of the command itself stops the plan at once and asks for no row`() {
        askedAndAnswered()
        agent.runTask(chatB)
        agent.waitingForAnswerSessionId.value = chatB

        // Everything of the plan stands after its command and goes with it.
        viewModel.editAndResend("m1", "call the beekeeper", context)
        awaitResent()

        assertEquals(listOf("stop without a row over [m1, m2, m3]", "send over []"), agent.events)
    }

    @Test
    fun `an edit of an old answer does not take a plan she started since for the plan that asked`() {
        // The plan that asked has long finished. She wrote first and ended in a command;
        // its plan waits for approval in the same chat. Her line and her command stand
        // after the edited answer and are rewound with it: a row about her plan written
        // behind the rewind would be about nothing the chat still shows.
        val rows = askedAndAnswered()
        val hers = listOf(
            ChatMessage(id = "m4", text = "the hives need a look", sender = ChatMessage.Sender.AGENT, timestamp = rowTime++, modelBadge = PersonaPrompts.BADGE),
            ChatMessage(
                id = "m5",
                text = PersonaActions.commandRecord(PersonaPrompts.BADGE, "remind him to look at the hives"),
                sender = ChatMessage.Sender.AGENT,
                timestamp = rowTime++,
                modelBadge = PersonaActions.COMMAND_BADGE
            )
        )
        runBlocking { hers.forEach { repository.insertMessage(chatB, it) } }
        await("her rows on screen") { viewModel.conversationHistory.value.size == rows.size + hers.size }
        agent.proposePlan(chatB)

        viewModel.editAndResend("m3", "the landline", context)
        awaitResent()

        assertEquals(listOf("stop without a row over [m1, m2, m3, m4, m5]", "send over [m1, m2]"), agent.events)
    }

    @Test
    fun `how an edit stops the task follows from where the rows of its plan stand`() {
        val rows = listOf(
            his("m1", "text the beekeeper that the hives are ready", PersonaPrompts.OWNER_COMMAND_BADGE),
            app("m2", "Which number?"),
            his("m3", "the mobile one", PersonaPrompts.OWNER_ANSWER_BADGE)
        )
        // In another chat nothing is rewound, whatever is edited here.
        assertEquals(EditStop.WITH_A_ROW, editStop("chat-a", "chat-b", rows, "m1"))
        assertEquals(EditStop.WITH_A_ROW, editStop("chat-a", "chat-b", rows, "m3"))
        assertEquals(EditStop.WITH_A_ROW, editStop("chat-a", "chat-b", rows, "no-such-message"))
        // In this chat: his answer to the plan in flight keeps the plan's rows, anything else rewinds them.
        assertEquals(EditStop.AFTER_THE_REWIND, editStop("chat-b", "chat-b", rows, "m3"))
        assertEquals(EditStop.WITHOUT_A_ROW, editStop("chat-b", "chat-b", rows, "m1"))
        assertEquals(EditStop.WITHOUT_A_ROW, editStop("chat-b", "chat-b", rows, "no-such-message"))
        // Before any task was ever pinned there is nothing to stop elsewhere.
        assertEquals(EditStop.WITHOUT_A_ROW, editStop(null, "chat-b", rows, "m1"))
        assertEquals(EditStop.AFTER_THE_REWIND, editStop(null, "chat-b", rows, "m3"))
    }

    @Test
    fun `only an answer with nothing of his behind it belongs to the plan in flight`() {
        val command = his("m1", "text the beekeeper that the hives are ready", PersonaPrompts.OWNER_COMMAND_BADGE)
        val question = app("m2", "Which number?")
        for (badge in listOf(
            PersonaPrompts.OWNER_ANSWER_BADGE, PersonaPrompts.OWNER_PICK_BADGE, PersonaPrompts.OWNER_SECRET_BADGE
        )) {
            val answer = his("m3", "the mobile one", badge)
            assertTrue(badge, answersThePlanInFlight(listOf(command, question, answer), "m3"))
            // A second answer of his to the same plan is still the same plan.
            assertTrue(badge, answersThePlanInFlight(listOf(command, question, answer, app("m4", "Sure?"), his("m5", "yes", badge)), "m3"))
            // Something he said or ordered afterwards started another task: its rows are rewound.
            assertEquals(
                false,
                answersThePlanInFlight(listOf(command, question, answer, his("m4", "open maps", PersonaPrompts.OWNER_COMMAND_BADGE)), "m3")
            )
            assertEquals(
                false,
                answersThePlanInFlight(listOf(command, question, answer, his("m4", "never mind", PersonaPrompts.OWNER_TALK_BADGE)), "m3")
            )
        }
        // A command of hers afterwards started another task as well, and she can give one
        // without his writing first. Each badge the app keeps such a command under counts.
        val answer = his("m3", "the mobile one", PersonaPrompts.OWNER_ANSWER_BADGE)
        for (badge in listOf(PersonaActions.COMMAND_BADGE, PersonaActions.BORROWED_BADGE, PersonaActions.REIN_BADGE)) {
            val herCommand = ChatMessage(
                id = "m5", text = "remind him to look at the hives", sender = ChatMessage.Sender.AGENT,
                timestamp = rowTime++, modelBadge = badge
            )
            assertEquals(badge, false, answersThePlanInFlight(listOf(command, question, answer, app("m4", "Done."), herCommand), "m3"))
        }
        // Her talk, and a row about what became of a plan of hers, start nothing.
        val herLine = ChatMessage(
            id = "m4", text = "took you long enough", sender = ChatMessage.Sender.AGENT,
            timestamp = rowTime++, modelBadge = PersonaPrompts.BADGE
        )
        val herPlanRow = ChatMessage(
            id = "m5", text = "Not run: he turned it down.", sender = ChatMessage.Sender.AGENT,
            timestamp = rowTime++, modelBadge = PersonaActionRows.PLAN_BADGE
        )
        assertTrue(answersThePlanInFlight(listOf(command, question, answer, herLine, herPlanRow), "m3"))
        // A message that is no answer, a row of the app's, a row stored before badges, and one that is not there.
        val rows = listOf(command, question, his("m3", "the mobile one", PersonaPrompts.OWNER_ANSWER_BADGE))
        assertEquals(false, answersThePlanInFlight(rows, "m1"))
        assertEquals(false, answersThePlanInFlight(rows, "m2"))
        assertEquals(false, answersThePlanInFlight(listOf(command, question, his("m3", "the mobile one", null)), "m3"))
        assertEquals(false, answersThePlanInFlight(rows, "no-such-message"))
    }

    private var rowTime = 1_000L

    private fun his(id: String, text: String, badge: String?) =
        ChatMessage(id = id, text = text, sender = ChatMessage.Sender.USER, timestamp = rowTime++, modelBadge = badge)

    private fun app(id: String, text: String) =
        ChatMessage(id = id, text = text, sender = ChatMessage.Sender.AGENT, timestamp = rowTime++)

    @Test
    fun `stop leaves the row that says what the stopped plan had done`() {
        agent.runTask(chatB)

        viewModel.stopTask()

        assertEquals(listOf(true), agent.cancelRecords)
    }

    @Test
    fun `deleting the last typed chat leaves a voice task in another chat alone`() {
        typeMessageIn(chatA)
        switchTo(chatB)
        agent.runTask(chatB)
        switchTo(chatC)

        viewModel.deleteChat(chatA)

        assertEquals(0, agent.cancelCalls)
    }

    @Test
    fun `a voice proposal shows in the chat it was pinned to, not the last typed one`() {
        typeMessageIn(chatA)
        switchTo(chatB)

        agent.proposePlan(chatB)
        awaitVisibleState { it is AgentState.PlanProposed }

        switchTo(chatA)
        awaitVisibleState { it === AgentState.Idle }
    }

    @Test
    fun `a voice task shows as running in the chat it was pinned to`() {
        typeMessageIn(chatA)
        switchTo(chatB)

        agent.runTask(chatB)

        await("runningSessionId == chat B") { viewModel.runningSessionId.value == chatB }
        awaitVisibleState { it is AgentState.Thinking }
    }

    @Test
    fun `a typed task only shows in its own chat`() {
        typeMessageIn(chatA)
        agent.agentState.value = AgentState.Thinking(com.opendroid.ai.core.agent.PhoneWork.PLANNING_HIS)
        await("runningSessionId == chat A") { viewModel.runningSessionId.value == chatA }

        switchTo(chatB)

        awaitVisibleState { it === AgentState.Idle }
    }

    @Test
    fun `waiting for his answer shows only in the chat the question was asked in`() {
        collectors.launch { viewModel.waitingForAnswer.collect {} }
        assertEquals(false, viewModel.waitingForAnswer.value)

        agent.waitingForAnswerSessionId.value = chatA
        switchTo(chatA)
        await("waiting shown in chat A") { viewModel.waitingForAnswer.value }

        switchTo(chatB)
        await("waiting not shown in chat B") { !viewModel.waitingForAnswer.value }

        switchTo(chatA)
        await("waiting shown again in chat A") { viewModel.waitingForAnswer.value }
        agent.waitingForAnswerSessionId.value = null
        await("no longer waiting once he has answered") { !viewModel.waitingForAnswer.value }
    }

    @Test
    fun `approving a plan keeps its task in the chat it was proposed in`() {
        agent.proposePlan(chatA)

        viewModel.approvePlan(context, "p1")

        await("runningSessionId == chat A") { viewModel.runningSessionId.value == chatA }
        assertEquals(chatB, viewModel.sessions.value.single { it.isCurrent }.id)
    }

    @Test
    fun `retry on a mid-plan error card resumes the plan instead of re-sending the request`() {
        // s1 sent an SMS, then the re-evaluation call got a 503 before s2 ran.
        agent.chatError.value = serverError(chatA, requestId = "plan-1", resumePlanId = "plan-1")

        viewModel.retryAfterChatError(context)

        assertEquals(listOf("plan-1" to chatA), agent.resumed)
        assertEquals(emptyList<Pair<String, String>>(), agent.retried)
        // Dismissing would fail the plan before it could resume.
        assertEquals(0, agent.dismissCalls)
    }

    @Test
    fun `retry on any other error card re-sends the request it describes`() {
        agent.chatError.value = serverError(chatA, requestId = "msg-1", resumePlanId = null)

        viewModel.retryAfterChatError(context)

        assertEquals(listOf("msg-1" to chatA), agent.retried)
        assertEquals(emptyList<Pair<String, String>>(), agent.resumed)
    }

    private fun serverError(sessionId: String, requestId: String, resumePlanId: String?) = ChatErrorUiState(
        sessionId = sessionId,
        requestId = requestId,
        runId = "run",
        category = LLMError.ServerError,
        provider = "OpenAI",
        model = "gpt-4o",
        httpStatus = 503,
        retryable = true,
        resumePlanId = resumePlanId
    )

    private fun typeMessageIn(sessionId: String) {
        switchTo(sessionId)
        viewModel.sendMessage("hello", context)
        assertEquals(sessionId, agent.lastExplicitSessionId)
    }

    private fun switchTo(sessionId: String) {
        runBlocking { repository.switchToSession(sessionId) }
        awaitOnScreen(sessionId)
    }

    private fun awaitOnScreen(sessionId: String) {
        await("chat $sessionId on screen") {
            viewModel.sessions.value.singleOrNull { it.isCurrent }?.id == sessionId
        }
    }

    private fun awaitVisibleState(matches: (AgentState) -> Boolean) {
        await("visible state match, last ${viewModel.visibleAgentState.value}") {
            matches(viewModel.visibleAgentState.value)
        }
    }

    // Room delivers on its own threads and the collectors resume on the paused main looper.
    private fun await(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            assertTrue("Timed out waiting for $what", System.currentTimeMillis() < deadline)
            Thread.sleep(5)
        }
    }

    private fun newSettingsRepository() = SettingsRepository(
        dataStore = PreferenceDataStoreFactory.create(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            produceFile = {
                Files.createTempDirectory("opendroid-chat-viewmodel-test")
                    .resolve("settings.preferences_pb")
                    .toFile()
            }
        ),
        providerCredentialStore = EmptyCredentialStore(),
        runStartupMigration = false
    )

    /** Stands in for AgentLoop: tests pin sessions directly and record what the view model cancels. */
    private class FakeChatAgent : ChatAgent {
        override val agentState = MutableStateFlow<AgentState>(AgentState.Idle)
        override val chatError = MutableStateFlow<ChatErrorUiState?>(null)
        override val activeTaskSessionId = MutableStateFlow<String?>(null)
        override val proposedPlanSessionId = MutableStateFlow<String?>(null)
        override val waitingForAnswerSessionId = MutableStateFlow<String?>(null)

        var cancelCalls = 0

        /** For each cancel, whether the view model asked for a row about the stopped plan. */
        val cancelRecords = mutableListOf<Boolean>()
        var lastExplicitSessionId: String? = null

        /** The ids of the rows a chat holds at this moment; set by a test that looks at the order of things. */
        var rowsNow: () -> List<String> = { emptyList() }

        /** Each stop and each message sent, in order, with the rows the chat held when it happened. */
        val events = mutableListOf<String>()

        fun runTask(sessionId: String) {
            activeTaskSessionId.value = sessionId
            // A task is the phone's work: its planning marks the chat as running, with her on or off.
            agentState.value = AgentState.Thinking(com.opendroid.ai.core.agent.PhoneWork.PLANNING_HIS)
        }

        fun proposePlan(sessionId: String) {
            activeTaskSessionId.value = sessionId
            proposedPlanSessionId.value = sessionId
            agentState.value = AgentState.PlanProposed(plan())
        }

        override fun processQuery(query: String, context: Context, explicitSessionId: String?) {
            events += "send over ${rowsNow()}"
            lastExplicitSessionId = explicitSessionId
            activeTaskSessionId.value = explicitSessionId
        }

        override fun approveProposedPlan(context: Context, planId: String, grantActions: Set<String>) {
            proposedPlanSessionId.value = null
            agentState.value = AgentState.Thinking(com.opendroid.ai.core.agent.PhoneWork.STARTING_APPROVED)
        }

        override fun cancelCurrentTask(record: Boolean) {
            events += "stop ${if (record) "with" else "without"} a row over ${rowsNow()}"
            cancelCalls++
            cancelRecords += record
            proposedPlanSessionId.value = null
            waitingForAnswerSessionId.value = null
            agentState.value = AgentState.Idle
        }

        val retried = mutableListOf<Pair<String, String>>()
        val resumed = mutableListOf<Pair<String, String>>()
        var dismissCalls = 0

        override fun retryRequest(requestId: String, sessionId: String, context: Context) {
            retried += requestId to sessionId
        }

        override fun resumePlan(planId: String, sessionId: String, context: Context) {
            resumed += planId to sessionId
        }

        override fun dismissChatError() {
            dismissCalls++
        }
        override fun rejectProposedPlan() = Unit
        override fun forgetSession(sessionId: String) = Unit
        override val pendingContactPickerMessageId = MutableStateFlow<String?>(null)
        override fun answerContactPicker(
            pickerMessageId: String,
            contact: Map<String, String>,
            context: Context,
            explicitSessionId: String?
        ): Boolean = false

        private fun plan() = Plan(
            planId = "p1",
            goal = "test goal",
            estimatedDuration = "1m",
            estimatedSteps = 0,
            steps = emptyList(),
            status = PlanStatus.PROPOSED
        )
    }

    private class EmptyCredentialStore : ProviderCredentialStore {
        override val recoveryState: StateFlow<ProviderCredentialRecoveryState> =
            MutableStateFlow(ProviderCredentialRecoveryState.Ready)

        override fun read(credential: ProviderCredentialId): CredentialStoreResult<String?> =
            CredentialStoreResult.Success(null)

        override fun readProviderApiKeys(): CredentialStoreResult<Map<String, String>> =
            CredentialStoreResult.Success(emptyMap())

        override fun write(credential: ProviderCredentialId, value: String): CredentialStoreResult<Unit> =
            CredentialStoreResult.Success(Unit)

        override fun remove(credential: ProviderCredentialId): CredentialStoreResult<Unit> =
            CredentialStoreResult.Success(Unit)

        override fun migrateLegacyCredentials(): CredentialStoreResult<Unit> =
            CredentialStoreResult.Success(Unit)

        override fun resetForReentry(): CredentialStoreResult<Unit> =
            CredentialStoreResult.Success(Unit)
    }
}
