package com.opendroid.ai.ui.viewmodel

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.opendroid.ai.core.agent.AgentState
import com.opendroid.ai.core.agent.ChatAgent
import com.opendroid.ai.core.agent.ChatErrorPrimaryAction
import com.opendroid.ai.core.agent.ChatErrorUiState
import com.opendroid.ai.core.agent.isHerCommandRow
import com.opendroid.ai.core.agent.ownerRowBadge
import com.opendroid.ai.core.agent.primaryAction
import com.opendroid.ai.data.models.AutoMode
import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.resolvedAutoMode
import com.opendroid.ai.data.repository.ChatSession
import com.opendroid.ai.data.repository.ConversationRepository
import com.opendroid.ai.data.repository.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class ChatViewModel @Inject constructor(
    private val agentLoop: ChatAgent,
    private val conversationRepository: ConversationRepository,
    private val settingsRepository: SettingsRepository
) : ViewModel() {

    val llmConfig: StateFlow<LLMConfig> = settingsRepository.llmConfig
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), LLMConfig())

    // Scoped to whichever session is current; re-collects automatically when the
    // user switches chats since the repository's flow is driven off the same
    // reactive "current session" pointer that switchToSession() flips.
    val conversationHistory: StateFlow<List<ChatMessage>> = conversationRepository.conversations
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    /** Every chat session, most recently active first. */
    val sessions: StateFlow<List<ChatSession>> = conversationRepository.sessions
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    /** Id of whichever session is current; null only before the very first session exists. */
    val currentSessionId: StateFlow<String?> = conversationRepository.currentSessionId
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = null
        )

    val agentState: StateFlow<AgentState> = agentLoop.agentState

    /**
     * [AgentLoop.chatError], but scoped to whichever chat is on screen - the same rule
     * [visibleAgentState] applies to the shared agent state. An error raised by a task
     * in chat A must never render its recovery card inside chat B; the underlying error
     * stays published so switching back to its own chat shows it again.
     */
    val chatError: StateFlow<ChatErrorUiState?> = combine(
        agentLoop.chatError, sessions
    ) { error, sessionList ->
        val current = sessionList.firstOrNull { it.isCurrent }?.id
        error?.takeIf { it.sessionId == current }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = null
    )

    fun dismissChatError() {
        agentLoop.dismissChatError()
    }

    fun retryAfterChatError(context: Context) {
        val error = agentLoop.chatError.value ?: return
        when (error.primaryAction()) {
            ChatErrorPrimaryAction.RETRY -> {
                val pausedPlanId = error.resumePlanId
                if (pausedPlanId != null) {
                    // The model failed mid-plan. Carry on with the steps not yet run:
                    // re-sending the request would plan it again and repeat steps that
                    // already happened. resumePlan clears the card itself, since
                    // dismissing it would fail the plan.
                    agentLoop.resumePlan(pausedPlanId, error.sessionId, context)
                    return
                }
                agentLoop.dismissChatError()
                // Re-execute the request the error actually describes, in ITS session -
                // never re-send the visible chat's last message, and never insert a
                // duplicate user bubble: the original message is already persisted.
                agentLoop.retryRequest(error.requestId, error.sessionId, context)
            }
            else -> agentLoop.dismissChatError()
        }
    }

    // The chat [state], a single field shared by every chat, belongs to. A proposal
    // carries its own pin; anything else belongs to the task AgentLoop pinned last. Comes
    // from AgentLoop rather than tracking our own copy, since a voice or bubble task
    // starts without going through this ViewModel.
    private fun sessionOf(state: AgentState, activeTaskSessionId: String?, proposedPlanSessionId: String?): String? =
        if (state is AgentState.PlanProposed) proposedPlanSessionId ?: activeTaskSessionId else activeTaskSessionId

    /**
     * [agentState], but forced to [AgentState.Idle] whenever it actually describes a
     * task pinned to a DIFFERENT chat than whichever one is current. Since a task now
     * keeps running (and writing) in the chat it started in even after the user
     * switches away, the shared [agentState] alone can't distinguish "busy in this
     * chat" from "busy in some other chat" - this is what any UI representing the
     * CURRENTLY VIEWED chat (thinking bubble, plan-approval prompt, orb pulse, status
     * text) must read instead of [agentState] directly, or it would misattribute a
     * background chat's activity to whatever the user happens to be looking at.
     */
    val visibleAgentState: StateFlow<AgentState> = combine(
        agentState, agentLoop.activeTaskSessionId, agentLoop.proposedPlanSessionId, sessions
    ) { state, activeTaskSessionId, proposedPlanSessionId, sessionList ->
        val taskSessionId = sessionOf(state, activeTaskSessionId, proposedPlanSessionId)
        val current = sessionList.firstOrNull { it.isCurrent }?.id
        if (taskSessionId == null || taskSessionId == current) state else AgentState.Idle
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = AgentState.Idle
    )

    /**
     * Id of whichever chat has an actively in-flight task (thinking or executing a plan
     * step), or null when nothing is running anywhere. Unlike [visibleAgentState] this
     * is NOT scoped to the currently viewed chat - it drives the chat-picker's "still
     * running" indicator, which must stay visible for that chat even while the user has
     * switched away from it.
     */
    val runningSessionId: StateFlow<String?> = combine(
        agentState, agentLoop.activeTaskSessionId, agentLoop.proposedPlanSessionId, llmConfig
    ) { state, activeTaskSessionId, proposedPlanSessionId, config ->
        // With her on only the phone's own work marks a chat as running: never a reply of hers.
        if (com.opendroid.ai.core.agent.PhoneSignals.running(state, hers = config.personaEnabled)) {
            sessionOf(state, activeTaskSessionId, proposedPlanSessionId)
        } else {
            null
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = null
    )

    fun sendMessage(query: String, context: Context) {
        if (query.isBlank()) return
        // Reads the live-collected [sessions] snapshot for the same reason
        // [isCurrentSession] does - [sessions] is guaranteed to be actively collected by
        // ChatScreen, [currentSessionId] is not. Passed straight through so AgentLoop pins
        // this chat instead of re-resolving "current" itself at an arbitrary later moment.
        val sessionId = sessions.value.firstOrNull { it.isCurrent }?.id
        agentLoop.processQuery(query, context, sessionId)
    }

    /**
     * His message with a picture he picked for her ([uri]): the picture is read and made ready
     * on the phone ([com.opendroid.ai.core.life.eyes.EyesImage]: scaled down, JPEG again, its
     * metadata gone), in memory only, and goes with his words to her reply after the age check.
     * Nothing of it is stored (I6). [problem] is told why when the picture cannot be taken.
     */
    fun sendPicture(query: String, uri: android.net.Uri, context: Context, problem: (String) -> Unit) {
        val sessionId = sessions.value.firstOrNull { it.isCurrent }?.id
        viewModelScope.launch {
            val picture = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { pictureFrom(context, uri) }
            if (picture == null) {
                problem(PICTURE_NOT_TAKEN)
                return@launch
            }
            agentLoop.processPicture(query, picture, context, sessionId)
        }
    }

    /** The picture at [uri], made ready and as base64, or null when it cannot be read or is no picture. */
    private fun pictureFrom(context: Context, uri: android.net.Uri): String? {
        val bytes = try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(64 * 1024)
                var total = 0
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > MAX_PICTURE_BYTES) return null
                    out.write(buffer, 0, read)
                }
                buffer.fill(0)
                out.toByteArray()
            }
        } catch (e: Exception) {
            null
        } ?: return null
        return try {
            when (val prepared = com.opendroid.ai.core.life.eyes.EyesImage.prepare(bytes)) {
                is com.opendroid.ai.core.life.eyes.EyesImage.Prepared.Jpeg -> try {
                    java.util.Base64.getEncoder().encodeToString(prepared.bytes)
                } finally {
                    prepared.bytes.fill(0)
                }
                is com.opendroid.ai.core.life.eyes.EyesImage.Prepared.Skipped -> null
            }
        } finally {
            bytes.fill(0)
        }
    }

    /** Id of the contact picker message the agent is waiting on; only its card is active. */
    val pendingContactPickerMessageId: StateFlow<String?> = agentLoop.pendingContactPickerMessageId

    /**
     * True while the app is waiting, in the chat on screen, for the answer to a question
     * it asked in the middle of a plan. The next message sent here is taken as that
     * answer, so the input says so.
     */
    val waitingForAnswer: StateFlow<Boolean> = combine(
        agentLoop.waitingForAnswerSessionId, sessions
    ) { waitingSessionId, sessionList ->
        waitingSessionId != null && waitingSessionId == sessionList.firstOrNull { it.isCurrent }?.id
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = false
    )

    fun selectContact(pickerMessageId: String, contact: Map<String, String>, context: Context) {
        val sessionId = sessions.value.firstOrNull { it.isCurrent }?.id
        agentLoop.answerContactPicker(pickerMessageId, contact, context, sessionId)
    }

    /**
     * Edits a previously sent user message and resends it, DeepSeek-style: cancels any
     * in-flight agent task first (so a running/awaiting-input task can never race with
     * or swallow the resend), deletes that message and every message after it in the
     * current session so the conversation visibly rewinds, then sends the edited text
     * as a fresh query.
     *
     * One task is not cancelled first ([EditStop.AFTER_THE_REWIND]): the plan whose
     * question the edited message had answered. Its command and its trace stand before
     * the rewind and stay, so it must leave the row that says it was stopped, and that
     * row belongs after the rewind and before the re-sent message. The loop writes the
     * row of a task cancelled here only once the task has unwound: asked for before the
     * rewind it can be written first and deleted with the rows it follows, and asked for
     * after it the row can land behind the re-sent message. So the plan is left to the
     * re-sent message, which stops it the way any new message stops a plan: the loop
     * then puts the plan on record before it stores the message. Only a plan that is
     * waiting for another answer of his is cancelled by hand, once the rewind is over:
     * the re-sent text would otherwise be taken for that answer.
     */
    fun editAndResend(messageId: String, newText: String, context: Context) {
        if (newText.isBlank()) return
        val stop = editStop(messageId)
        if (stop != EditStop.AFTER_THE_REWIND) agentLoop.cancelCurrentTask(record = stop == EditStop.WITH_A_ROW)
        viewModelScope.launch {
            val sessionId = conversationRepository.ensureCurrentSessionId()
            conversationRepository.deleteMessageAndAfter(sessionId, messageId)
            if (stop == EditStop.AFTER_THE_REWIND && agentLoop.waitingForAnswerSessionId.value == sessionId) {
                agentLoop.cancelCurrentTask(record = true)
            }
            agentLoop.processQuery(newText, context, sessionId)
        }
    }

    /** How the edit of [messageId] stops the task in flight, as things stand right now. */
    private fun editStop(messageId: String): EditStop = editStop(
        taskSessionId = sessionOf(
            agentLoop.agentState.value,
            agentLoop.activeTaskSessionId.value,
            agentLoop.proposedPlanSessionId.value
        ),
        currentSessionId = sessions.value.firstOrNull { it.isCurrent }?.id,
        rows = conversationHistory.value,
        messageId = messageId
    )

    fun approvePlan(context: Context, planId: String, grants: Set<String> = emptySet()) {
        agentLoop.approveProposedPlan(context, planId, grants)
    }

    /** Chip tap: Off <-> Auto only. YOLO is entered solely from Settings behind
     *  its warning dialog and exits to OFF from here (tapping the red chip is
     *  an explicit "get me out of YOLO", which is always safe). */
    fun cycleAutoMode() {
        viewModelScope.launch {
            settingsRepository.updateConfig { current ->
                val next = when (current.resolvedAutoMode()) {
                    AutoMode.OFF -> AutoMode.AUTO
                    AutoMode.AUTO -> AutoMode.OFF
                    AutoMode.YOLO -> AutoMode.OFF
                }
                current.copy(autoMode = next, autoConfirmPlans = next == AutoMode.YOLO)
            }
        }
    }

    fun rejectPlan() {
        agentLoop.rejectProposedPlan()
    }

    /** Clears the messages of the CURRENT chat only - other chats are untouched. */
    fun clearChat() {
        val current = sessions.value.firstOrNull { it.isCurrent }?.id
        if (current != null) cancelTaskIn(current)
        viewModelScope.launch {
            conversationRepository.clearCurrentSession()
        }
    }

    /**
     * Starts a brand-new, empty chat and switches to it. Deliberately does NOT cancel
     * whatever the agent is currently doing: since a task's session is pinned once at
     * its start and threaded through explicitly, it keeps running - and keeps writing
     * its replies - in the chat it was launched from, not wherever the user navigates
     * to afterwards. [runningSessionId] / [visibleAgentState] are how the UI stays
     * truthful about that chat still being busy while this one is not.
     */
    fun newChat() {
        viewModelScope.launch {
            conversationRepository.createSession()
        }
    }

    /**
     * Switches the active chat; [conversationHistory] re-collects for the new session.
     * Deliberately does NOT cancel an in-flight task for the same reason [newChat] does
     * not - see its doc comment.
     */
    fun switchToSession(sessionId: String) {
        if (isCurrentSession(sessionId)) return
        viewModelScope.launch {
            conversationRepository.switchToSession(sessionId)
        }
    }

    /** Renames a chat without changing which one is current. */
    fun renameSession(sessionId: String, title: String) {
        if (title.isBlank()) return
        viewModelScope.launch {
            conversationRepository.renameSession(sessionId, title.trim())
        }
    }

    /**
     * Deletes a chat and its messages. A task or plan proposal pinned to that chat is
     * cancelled first - deleting it out from under a still-running task would otherwise
     * leave that task writing into a session that no longer exists - while one pinned to
     * any other chat keeps going. The repository guarantees another session becomes
     * current - the user is never left with no chat selected.
     */
    fun deleteChat(sessionId: String) {
        cancelTaskIn(sessionId)
        agentLoop.forgetSession(sessionId)
        viewModelScope.launch {
            conversationRepository.deleteSession(sessionId)
            conversationRepository.ensureCurrentSessionId()
        }
    }

    // Reads the live-collected [sessions] snapshot rather than [currentSessionId].value:
    // currentSessionId is exposed for callers that actually collect it, but nothing in
    // this ViewModel guarantees it is being collected, and an un-collected
    // WhileSubscribed StateFlow never advances past its initial value. [sessions] is
    // always actively collected by ChatScreen (it drives the chat picker itself), so by
    // the time a user can tap switch/delete on a session row, its value is current.
    private fun isCurrentSession(sessionId: String): Boolean =
        sessions.value.any { it.id == sessionId && it.isCurrent }

    private fun cancelTaskIn(sessionId: String) {
        val owner = sessionOf(
            agentLoop.agentState.value,
            agentLoop.activeTaskSessionId.value,
            agentLoop.proposedPlanSessionId.value
        )
        if (owner == sessionId) {
            // The chat is being emptied or deleted. A row saying that its plan was
            // stopped is written only once the cancelled task has unwound, which is
            // after the clear: it would be the one row left in an emptied chat, or a row
            // under a chat that no longer exists.
            agentLoop.cancelCurrentTask(record = false)
        }
    }

    /**
     * Cancels whatever the agent is currently doing without touching the
     * conversation history. Shared by the Plan tab and the chat UI's stop control.
     */
    fun stopTask() {
        agentLoop.cancelCurrentTask()
    }
}

// The badges a message of his is stored under when it answers a question the app asked:
// a plain answer, a secret, a contact he tapped. Asked of the function that stamps them.
private val OWNER_ANSWER_BADGES = setOf(
    ownerRowBadge(answersPendingQuestion = true, secret = false, tapped = false),
    ownerRowBadge(answersPendingQuestion = true, secret = true, tapped = false),
    ownerRowBadge(answersPendingQuestion = true, secret = false, tapped = true)
)

private fun ChatMessage.isOwnersAnswer(): Boolean =
    sender == ChatMessage.Sender.USER && modelBadge in OWNER_ANSWER_BADGES

/**
 * True when the row [messageId] in [rows] is an answer of his to a question a plan asked
 * and nothing after it could have started another task: no message of his that is not
 * an answer, and no command of hers, which she can give without his writing first. The
 * plan in flight is then the one that asked, and its command and its trace stand before
 * that answer.
 */
internal fun answersThePlanInFlight(rows: List<ChatMessage>, messageId: String): Boolean {
    val at = rows.indexOfFirst { it.id == messageId }
    if (at < 0 || !rows[at].isOwnersAnswer()) return false
    return rows.drop(at + 1).none {
        (it.sender == ChatMessage.Sender.USER && !it.isOwnersAnswer()) || isHerCommandRow(it.modelBadge)
    }
}

/** How an edit stops the task in flight, by what becomes of the rows of that task's plan. */
internal enum class EditStop {
    /** Its rows stand after the edited message and are rewound with it: stopped at once, and no row about it. */
    WITHOUT_A_ROW,

    /** It is in another chat, which the edit does not touch: stopped at once, with the row that says so. */
    WITH_A_ROW,

    /**
     * Its command and its trace stay in the chat that is rewound, before the edited
     * message: stopped only once the rewind is over, so that its row is not rewound too.
     */
    AFTER_THE_REWIND
}

/**
 * How the edit of the row [messageId] stops the task in flight. The plan it stops gets no
 * row when its rows stand after the edited message: they are rewound with it, and a row
 * written behind the rewind would be about nothing the chat still shows. It gets one when
 * they stay: the task is pinned to another chat ([taskSessionId] is not
 * [currentSessionId]), or the edited message is his answer to a question the plan asked
 * ([answersThePlanInFlight] over [rows], the rows of the chat on screen). Without the
 * row that chat would show a plan that started and nothing after it.
 */
internal fun editStop(
    taskSessionId: String?,
    currentSessionId: String?,
    rows: List<ChatMessage>,
    messageId: String
): EditStop = when {
    taskSessionId != null && taskSessionId != currentSessionId -> EditStop.WITH_A_ROW
    answersThePlanInFlight(rows, messageId) -> EditStop.AFTER_THE_REWIND
    else -> EditStop.WITHOUT_A_ROW
}

/** Said under the input when a picture he picked could not be read. */
internal const val PICTURE_NOT_TAKEN = "That picture could not be read on the phone, so nothing was sent."

/** The largest picture file the chat reads, before it is made smaller. */
private const val MAX_PICTURE_BYTES = 40 * 1024 * 1024
