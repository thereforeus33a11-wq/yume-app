package com.opendroid.ai.core.agent

import android.content.Context
import com.opendroid.ai.actions.ActionDispatcher
import com.opendroid.ai.actions.base.ActionResult
import com.opendroid.ai.core.llm.LLMProviderFactory
import com.opendroid.ai.core.llm.LLMRequest
import com.opendroid.ai.core.llm.LLMResponse
import com.opendroid.ai.core.llm.LatencyBudgetStatus
import com.opendroid.ai.core.llm.OnDeviceModelRegistry
import com.opendroid.ai.core.llm.PromptBudget
import com.opendroid.ai.core.llm.ProviderCatalog
import com.opendroid.ai.core.llm.ResponseFormat
import com.opendroid.ai.core.llm.buildPlanningRequest
import com.opendroid.ai.core.llm.prompts.PlanningPrompts
import com.opendroid.ai.core.memory.MemoryManager
import com.opendroid.ai.core.memory.ExecutionHistoryPrivacy
import com.opendroid.ai.data.models.AutoMode
import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.data.models.Plan
import com.opendroid.ai.data.models.PlanStatus
import com.opendroid.ai.data.models.PlanStep
import com.opendroid.ai.data.models.StepStatus
import com.opendroid.ai.data.models.effectiveGrantedActions
import com.opendroid.ai.data.models.resolvedAutoMode
import com.opendroid.ai.data.models.approvalSettings
import com.opendroid.ai.data.models.selectedModelFor
import com.opendroid.ai.data.repository.ConversationRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull
import com.opendroid.ai.core.util.NetworkErrorFormatter
import com.opendroid.ai.core.llm.error.LLMException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

private const val MAX_NEEDS_INPUT_PROMPTS = 5
private const val MAX_INCOMPLETE_MESSAGE_IDS = 100

// How many messages said out loud are remembered with how they sounded, until her reply to each.
private const val MAX_HEARD_ALOUD = 16

private val CONTACT_NUMBER_PROMPT_ACTIONS = setOf("MAKE_CALL", "SEND_SMS", "SEND_WHATSAPP", "SEND_TELEGRAM")

/** True when [actionName] keeps the value of [paramName] out of every stored plan: it is a secret. */
internal fun isSecretParam(actionName: String, paramName: String): Boolean {
    val probe = "value"
    return PlanPrivacy.redactParams(actionName, mapOf(paramName to probe))[paramName] != probe
}

internal fun paramKeyForNeedsInput(needsInput: ActionResult.NeedsInput, actionName: String): String {
    needsInput.metadata["param"]?.let { return it }

    val asksForNumber = needsInput.question.contains("number", ignoreCase = true) ||
            needsInput.question.contains("phone", ignoreCase = true)
    return if (actionName.uppercase() in CONTACT_NUMBER_PROMPT_ACTIONS && asksForNumber) {
        "contact"
    } else {
        "value"
    }
}

/** Whether a failed step's error is actionable guidance to show the user rather than a technical detail. */
internal fun isUserFacingStepError(error: String): Boolean =
    error.contains("opened", ignoreCase = true) ||
        error.contains("please", ignoreCase = true) ||
        error.contains("check", ignoreCase = true) ||
        error.contains("tap", ignoreCase = true) ||
        error.contains("couldn't confirm", ignoreCase = true)

/**
 * Whether the rest of a plan must not run after this action hands off to the user. The outcome of
 * a UPI payment can't be observed, so a later "tell John I paid" could announce a payment that the
 * user cancelled or is still confirming.
 */
internal fun stopsPlanAfterUserHandOff(canonicalActionName: String): Boolean =
    canonicalActionName == "PAY_UPI"

/**
 * The user-facing failure text a plan summary should speak: the step that just stopped the plan
 * wins, because an earlier step's hand-off (already marked failed) is stale by then.
 */
internal fun selectUserFacingFailure(preferredError: String?, stepErrors: List<String?>): String? =
    (listOf(preferredError) + stepErrors).firstNotNullOfOrNull { error ->
        error?.takeIf { isUserFacingStepError(it) }
    }

internal fun extractJsonPayload(raw: String): String {
    val trimmed = raw.trim()

    // 1. Check if enclosed in markdown code fences anywhere in the string
    val fenceRegex = Regex("""```(?:json)?\s*([\s\S]*?)\s*```""", RegexOption.MULTILINE)
    val matches = fenceRegex.findAll(trimmed).toList()
    for (match in matches) {
        val candidate = match.groupValues[1].trim()
        if (candidate.startsWith("{") && candidate.endsWith("}")) {
            return candidate
        }
    }

    // 2. Look for the outermost matching { and }
    val firstBrace = trimmed.indexOf('{')
    val lastBrace = trimmed.lastIndexOf('}')
    if (firstBrace != -1 && lastBrace > firstBrace) {
        return trimmed.substring(firstBrace, lastBrace + 1).trim()
    }

    return stripMarkdownFences(trimmed)
}

internal fun stripMarkdownFences(raw: String): String {
    var content = raw.trim()
    val fenceRegex = Regex("""^```(?:json)?\s*([\s\S]*?)\s*```$""", RegexOption.MULTILINE)
    val match = fenceRegex.matchEntire(content)
    if (match != null) {
        return match.groupValues[1].trim()
    }
    if (content.startsWith("```json")) {
        content = content.removePrefix("```json")
    } else if (content.startsWith("```")) {
        content = content.removePrefix("```")
    }
    if (content.endsWith("```")) {
        content = content.removeSuffix("```")
    }
    return content.trim()
}

/**
 * Takes the approval gate for [planId], or returns false and changes nothing when that
 * plan is not what the gate is showing. Compare-and-set, so of two approvals racing for
 * one proposal exactly one wins, and the loser must not touch the winner's job.
 */
internal fun claimProposedPlan(state: MutableStateFlow<AgentState>, planId: String): Boolean {
    val proposed = state.value as? AgentState.PlanProposed ?: return false
    if (proposed.plan.planId != planId) return false
    return state.compareAndSet(proposed, AgentState.Thinking(PhoneWork.STARTING_APPROVED))
}

/** True while [plan] is the [planId] proposal and nothing has moved it out of PROPOSED. */
internal fun isAwaitingApproval(plan: Plan?, planId: String): Boolean =
    plan?.planId == planId && plan.status == PlanStatus.PROPOSED

/**
 * Runs an approved plan's [body] so a failure in it ends there. Escaping the launch
 * would crash the app and leave the plan RUNNING in the database, so the plan is
 * failed through [failPlan] and [state] shows the error instead. A cancel is rethrown.
 */
internal suspend fun runApprovedPlan(
    state: MutableStateFlow<AgentState>,
    failPlan: suspend () -> Unit,
    body: suspend () -> Unit
) {
    try {
        body()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        try {
            failPlan()
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: Exception) {
            android.util.Log.e("AgentLoop", "Failed to mark the approved plan failed: ${failure.localizedMessage}")
        }
        state.value = AgentState.Error(e.localizedMessage ?: "Unknown processing error")
    }
}

/**
 * Fills in what a model-written plan left blank. The plan always gets a fresh id of
 * the app's own: task history, Plan history and the approval gate all key on it, and
 * models copy placeholder ids, so two tasks could otherwise share one. Step ids are
 * made unique, since PlanManager updates every step sharing an id, and status, result
 * and error are reset: they are execution state, so the model cannot mark its own
 * steps done.
 */
internal fun normalizePlan(plan: Plan): Plan {
    val usedIds = mutableSetOf<String>()
    val filled = plan.steps.map { step -> step.copy(stepId = step.stepId.ifBlank { "s${step.order}" }) }
    val explicitIds = filled.map { it.stepId }.toSet()
    return plan.copy(
        planId = Plan.newId(),
        goal = plan.goal.ifBlank { "User request" },
        estimatedSteps = if (plan.estimatedSteps > 0) plan.estimatedSteps else plan.steps.size.coerceAtLeast(1),
        steps = filled.map { step ->
            val stepId = if (usedIds.add(step.stepId)) {
                step.stepId
            } else {
                generateSequence(2) { it + 1 }
                    .map { "${step.stepId}_$it" }
                    .first { it !in explicitIds && usedIds.add(it) }
            }
            step.copy(stepId = stepId, status = StepStatus.PENDING, result = null, error = null)
        }
    )
}

private val planReplyJson = Json { ignoreUnknownKeys = true; coerceInputValues = true; isLenient = true }

/** The planner answered with a question instead of a plan. [question] is what it asked, when it said. */
internal class PlannerAskedException(val question: String?) :
    IllegalArgumentException("The planner asked a clarifying question")

/** The planner answered, and nothing in the answer could be read as a plan. */
internal class UnreadablePlanException :
    IllegalArgumentException("Could not parse a valid plan from LLM response")

/** What a CLARIFY reply asks: its question, or failing that the line it meant to be spoken. */
internal fun clarifyQuestion(reply: JsonObject): String? =
    listOf("clarificationQuestion", "speech").firstNotNullOfOrNull { key ->
        (reply[key] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull?.trim()
            ?.takeIf { it.isNotEmpty() && it != "null" }
    }

/** Stands in for the planner's question when it asked one without saying what. */
internal const val PLANNER_ASKED_NOTE = "(it asked a question, without saying what)"

/** Stands in for the planner's answer when the app could not read it as a plan. */
internal const val PLANNER_UNREADABLE_NOTE = "(its answer could not be read as a plan)"

/** How often a command from her stream that waits for his yes or his answer looks again whether it can start. */
private const val HER_COMMAND_LOOK_AGAIN_MILLIS = 500L

/** Stands in when planning failed for any other reason before a plan existed. */
internal const val PLANNER_NO_PLAN_NOTE = "(no plan could be made)"

/** Stands in when the planner answered with a talk step that held no words. */
internal const val PLANNER_TALK_ONLY_NOTE = "(it made no plan and had nothing to say about why)"

/**
 * What the chat reply is told about a message the planner made no plan for: the
 * planner's own question when it asked one, otherwise a fixed sentence. It is never the
 * text of [cause], which can quote the answer the parser choked on.
 */
internal fun plannerNoteFor(cause: Throwable): String = when (cause) {
    is PlannerAskedException -> cause.question ?: PLANNER_ASKED_NOTE
    is UnreadablePlanException -> PLANNER_UNREADABLE_NOTE
    else -> PLANNER_NO_PLAN_NOTE
}

/**
 * [plan] with every fallback that is not a registered action taken out. The planner is
 * told the field may hold a "manual instruction", and writes prose into it. Nothing
 * ever runs such a fallback, but read as an action name it would count against the plan
 * when it is decided who has to approve it.
 */
internal fun withoutProseFallbacks(plan: Plan, isAction: (String) -> Boolean): Plan =
    plan.copy(
        steps = plan.steps.map { step ->
            if (step.fallback.isNotBlank() && !isAction(step.fallback)) step.copy(fallback = "") else step
        }
    )

/**
 * Reads the planner's reply as a Plan. A CLARIFY reply is a question for the user, not
 * an instruction, so an action riding along with it is never turned into a step.
 */
internal fun parsePlanFromLlmResponse(raw: String, userGoal: String): Plan {
    val extracted = extractJsonPayload(raw)
    val reply = runCatching { planReplyJson.parseToJsonElement(extracted) }.getOrNull()
    if (reply is JsonObject && isClarifyReply(reply)) throw PlannerAskedException(clarifyQuestion(reply))

    // Prefer wrapper action before unwrapping plan — handles {"action":"...","plan":null}.
    try {
        val root = planReplyJson.parseToJsonElement(extracted)
        if (root is JsonObject) {
            val action = root["action"]?.jsonPrimitive?.contentOrNull
                ?.takeIf { it.isNotBlank() && it != "null" }
            val planElement = root["plan"]
            val hasPlanObject = planElement is JsonObject

            if (action != null && !hasPlanObject) {
                val params = jsonObjectToStringMap(root["params"]?.jsonObject)
                return buildSingleStepPlan(userGoal, action, params)
            }

            if (hasPlanObject) {
                return normalizePlan(planReplyJson.decodeFromString<Plan>(planElement.toString()))
            }
        }
    } catch (_: Exception) {
        // Fall through to direct Plan parsing
    }

    val cleaned = cleanPlanJson(raw)
    try {
        return normalizePlan(planReplyJson.decodeFromString<Plan>(cleaned))
    } catch (_: Exception) {
        // Continue with wrapper/single-action parsing below
    }

    try {
        val root = planReplyJson.parseToJsonElement(cleaned)
        if (root is JsonObject) {
            root["plan"]?.let { planElement ->
                if (planElement is JsonObject) {
                    try {
                        return normalizePlan(planReplyJson.decodeFromString<Plan>(planElement.toString()))
                    } catch (_: Exception) {
                        // fall through
                    }
                }
            }

            val action = root["action"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }
            if (action != null) {
                val params = jsonObjectToStringMap(root["params"]?.jsonObject)
                return buildSingleStepPlan(userGoal, action, params)
            }
        }
    } catch (_: Exception) {
        // fall through
    }

    throw UnreadablePlanException()
}

private fun isClarifyReply(root: JsonObject): Boolean =
    root["type"]?.jsonPrimitive?.contentOrNull.equals("CLARIFY", ignoreCase = true)

internal fun buildSingleStepPlan(goal: String, action: String, params: Map<String, String>): Plan {
    return Plan(
        planId = Plan.newId(),
        goal = goal,
        estimatedDuration = "instant",
        estimatedSteps = 1,
        steps = listOf(
            PlanStep(
                stepId = "s1",
                order = 1,
                description = "Execute $action",
                action = action,
                params = params,
                fallback = ""
            )
        )
    )
}

// A JSON null is an absent param, not the text "null": dropped, the dispatcher asks for it.
private fun jsonObjectToStringMap(obj: JsonObject?): Map<String, String> {
    if (obj == null) return emptyMap()
    return obj.filterValues { it !is JsonNull }.mapValues { (_, value) ->
        value.jsonPrimitive.contentOrNull ?: value.toString().trim('"')
    }
}

private fun cleanPlanJson(raw: String): String {
    val content = extractJsonPayload(raw)
    try {
        val jsonElement = planReplyJson.parseToJsonElement(content)
        if (jsonElement is JsonObject) {
            val planElement = jsonElement["plan"]
            // Only unwrap when plan is an object — preserve wrappers with "plan": null.
            if (planElement is JsonObject) {
                return planElement.toString()
            }
        }
    } catch (e: Exception) {
        // Silently ignore parsing errors here and let downstream deserialization report them if needed
    }
    return content
}

sealed interface AgentState {
    object Idle : AgentState
    object Listening : AgentState

    /**
     * The phone is at work ([work] says on what). It is never a sign of her: with her on, the chat
     * shows the phone's own plain line for it, and nothing at all for a reply of hers the old way
     * (HER_PRINCIPLES, "Nothing obliges her": no typing or thinking bubble for her, ever).
     */
    data class Thinking(val work: PhoneWork = PhoneWork.REPLY_OLD_WAY) : AgentState
    /**
     * A plan waiting for his yes. [outgoing] are the words its card lists, worked out by
     * the loop when the plan was put to him: the words a macro it runs stores are among
     * them, and only the loop can read his macros. Null where nobody worked them out; the
     * card then reads them off the plan itself.
     */
    /**
     * [plan] waits for his answer on the card, which lists [outgoing]. With [onCardOnly] a
     * macro it runs sends words saved earlier ([MacroWords.needsHisYes]): they are on the
     * card and are not read out, so only a tap there approves it, never a yes said aloud.
     */
    data class PlanProposed(
        val plan: Plan,
        val outgoing: List<PlanApprovalSummary.OutgoingText>? = null,
        val onCardOnly: Boolean = false,
        /**
         * For a plan made from a command of hers, while her stream is live: her own `>>` line as
         * she wrote it, which the card shows him under the app's plain label. Null for a plan of
         * his, and while her mind is not running (the card is then as it always was).
         */
        val herCommand: String? = null,
        /** With [herCommand]: the app could not take the words of the plan to be her own, and the card says so. */
        val herWordsMayBeSomeoneElses: Boolean = false
    ) : AgentState
    data class ExecutingPlan(val currentStepDesc: String) : AgentState
    /** Something is said aloud: [hers] in her own voice, as her model wrote it, or the phone's own line in its voice. */
    data class Speaking(val text: String, val hers: Boolean = false) : AgentState
    data class Error(val message: String) : AgentState
}

/**
 * What the phone is at work on ([AgentState.Thinking]), and what the chat shows him of it with her
 * on ([shown], the phone's own plain words; never dots, a bubble or anything that reads as her).
 */
enum class PhoneWork(val shown: String?) {
    PLANNING_HIS("the phone is planning your command"),
    PLANNING_HERS("the phone is planning Yume's command"),
    LOOKING("the phone is taking the picture"),
    STARTING_APPROVED("the phone is starting the plan"),

    /** A reply of hers the old way: nothing is shown, and her line appears in the chat when it exists. */
    REPLY_OLD_WAY(null)
}

/**
 * What of the loop's state the phone shows with her on (HER_PRINCIPLES, "Nothing obliges her": no typing or
 * thinking bubble, no light or sign for her). Pure, so that the chat, the floating button and the chat picker
 * read the one rule.
 */
object PhoneSignals {
    /** The phone's own line under her name for [state], or "" for none: her voice and her silence show nothing. */
    fun statusLine(state: AgentState, runningElsewhere: Boolean): String {
        if (runningElsewhere) return if (isPhoneWork(state)) "the phone is busy in another chat" else ""
        return when (state) {
            is AgentState.Idle -> ""
            is AgentState.Listening -> "microphone open"
            is AgentState.Thinking -> state.work.shown.orEmpty()
            is AgentState.PlanProposed -> "waiting for your yes or no"
            is AgentState.ExecutingPlan -> "the phone is running: ${state.currentStepDesc}"
            is AgentState.Speaking -> if (state.hers) "" else "the phone is reading aloud"
            is AgentState.Error -> "stopped on an error"
        }
    }

    /** Whether [state] is the phone at work (planning, looking, starting or running a plan), never a reply of hers. */
    fun isPhoneWork(state: AgentState): Boolean =
        state is AgentState.ExecutingPlan || (state is AgentState.Thinking && state.work != PhoneWork.REPLY_OLD_WAY)

    /** What the floating button over his apps shows of [state] with her on: only the phone's microphone and the phone acting on his screen. */
    fun onButton(state: AgentState, hers: Boolean): AgentState =
        if (hers && (state is AgentState.Thinking || state is AgentState.Speaking)) AgentState.Idle else state

    /**
     * What the floating button shows of the loop's [state] with the phone's microphone [microphoneOpen]: the one rule
     * for a button just put on the screen and for every change after, so that a new button never shows her as busy.
     * With her on, the listen that follows her name ([forHer]) shows nothing: a ring that answers her name would be a
     * "she heard you" light she did not make. His tap and the phone's own wake word still show the phone listening.
     */
    fun shownOnButton(state: AgentState, microphoneOpen: Boolean, hers: Boolean, forHer: Boolean = false): AgentState {
        val shown = onButton(com.opendroid.ai.core.voice.ListenFor.shownOnButton(state, microphoneOpen), hers)
        return if (hers && forHer && shown is AgentState.Listening) AgentState.Idle else shown
    }

    /** Whether the chat picker marks the chat of [state] as running: with her on, only the phone's own work. */
    fun running(state: AgentState, hers: Boolean): Boolean =
        if (hers) isPhoneWork(state) else state is AgentState.Thinking || state is AgentState.ExecutingPlan
}

/**
 * The part of [AgentLoop] the chat UI drives. [activeTaskSessionId] and
 * [proposedPlanSessionId] are the sessions the loop itself pinned, so the UI attributes
 * [agentState] to the chat a task really runs in - including a voice or bubble task,
 * which the UI never started and so can't track on its own.
 */
interface ChatAgent {
    val agentState: StateFlow<AgentState>
    val chatError: StateFlow<ChatErrorUiState?>

    /** Session the latest task was pinned to, or null before any task has started. */
    val activeTaskSessionId: StateFlow<String?>

    /** Session of the plan waiting in [AgentState.PlanProposed], or null when none is. */
    val proposedPlanSessionId: StateFlow<String?>

    /**
     * Session in which the app is waiting for the owner's answer to a question it asked
     * in the middle of a plan, or null when it is not waiting. His next message in that
     * chat is taken as the answer, so the chat has to show that it is.
     */
    val waitingForAnswerSessionId: StateFlow<String?>

    fun processQuery(query: String, context: Context, explicitSessionId: String? = null)

    /**
     * His message with a picture he sends her ([picture]: a JPEG made ready on the phone, as
     * base64). The picture rides on his message for her reply only, after the age check, and is
     * never stored (I6). A chat agent that has no use for it takes the words alone.
     */
    fun processPicture(query: String, picture: String, context: Context, explicitSessionId: String? = null) =
        processQuery(query.ifBlank { PICTURE_ONLY_TEXT }, context, explicitSessionId)

    fun retryRequest(requestId: String, sessionId: String, context: Context)

    /** Carries on the plan a mid-plan error card paused. See [ChatErrorUiState.resumePlanId]. */
    fun resumePlan(planId: String, sessionId: String, context: Context)
    fun dismissChatError()
    fun approveProposedPlan(context: Context, planId: String, grantActions: Set<String> = emptySet())
    fun rejectProposedPlan()
    fun forgetSession(sessionId: String)

    /**
     * Stops whatever the agent is doing. A plan that was waiting for approval or running
     * leaves a row in its chat that says it was stopped and what had run by then. With
     * [record] false it leaves none: the caller is emptying, rewinding or deleting that
     * chat, and a row written behind that would be the one thing left in it.
     */
    fun cancelCurrentTask(record: Boolean = true)

    /** Id of the contact picker message the running task is waiting on, or null. */
    val pendingContactPickerMessageId: StateFlow<String?>

    /** Answers that picker with the tapped contact; false if [pickerMessageId] is not it. */
    fun answerContactPicker(
        pickerMessageId: String,
        contact: Map<String, String>,
        context: Context,
        explicitSessionId: String?
    ): Boolean
}

/**
 * How many stored rows are read for the persona's chat reply and a moment of her own
 * (stock uses 10). More than she is shown: the app's own rows are taken
 * out first, and of what is left the last PersonaPrompts.MAX_DIALOGUE_ROWS rows of talk
 * are kept, so a few device commands do not push the conversation out of her prompt.
 */
private const val PERSONA_HISTORY_MESSAGES = 48

/** What his row says of a message that was a picture alone: the picture itself is never stored. */
internal const val PICTURE_ONLY_TEXT = "(a picture)"

/** What his row adds behind his words when a picture went with them: the picture itself is never stored (I6). */
internal const val PICTURE_MARK = " [a picture, not kept]"

/** The most of his messages a picture is remembered for, in memory, by id. */
private const val MAX_HIS_PICTURES = 16

/**
 * What her reply to a message of his is given of the picture on it ([com.opendroid.ai.core.life.eyes.HerSight]):
 * the picture itself ([keepImage]), and lines for her prompt: [line] among the app's lines,
 * [attachedLine] in the place of what she is told about his screen. In memory only.
 */
internal class SightForReply(val keepImage: Boolean, val line: String?, val attachedLine: String?)

/** What the age check and the describer made of the picture on his message, before it is worded for a reply or a beat of hers. */
internal sealed class PictureSight {
    /** It reaches her as it is. */
    object Shown : PictureSight()

    /** A describer that is not her looked at it, where her brain cannot see: its [words]. */
    class Described(val words: String, val cutOff: Boolean) : PictureSight()

    /** It does not reach her as it is, and [why], in the app's words to her. */
    class Withheld(val why: String) : PictureSight()

    /** A picture of his screen where her brain cannot see: it is not given to her at all. */
    object NotGiven : PictureSight()
}

/**
 * The turn right after a look he asked for ([com.opendroid.ai.core.life.eyes.HisLook]): the
 * frames she sees herself ([images]), riding on a turn nobody wrote, and what she is told of
 * the look ([attachedLine]). In memory only.
 */
internal class SeenTurn(val images: List<String>, val attachedLine: String?)

/** Her prompt's line for a picture he sent that reaches her as it is. */
internal const val HIS_PICTURE_ATTACHED_LINE =
    "- A picture he sent me is attached to his last message: i see it myself, as he sent it. If i say anything of it, say only what is really in it. " +
        "The app checked it for kids first. Nothing of it is kept."

/**
 * Her prompt's line for a picture on his message that does not reach her as it is: a kid in
 * it, an age check that could not tell, or the reason it did not reach her. [screenshot]: it
 * was a screenshot of his screen rather than a picture he sent.
 */
internal fun withheldLine(screenshot: Boolean, why: String): String =
    (if (screenshot) "- A screenshot of his screen was taken for his last message, but " else "- He sent me a picture with his last message, but ") +
        why + ". What is in it is not known to me."

/** Her app line with what the describer wrote of a picture he sent, where her own model cannot see (in memory only). */
internal fun describedLine(words: String, cutOff: Boolean): String =
    "the app's describer, not me, looked at the picture he sent with his last message and wrote: \"" +
        words.replace(Regex("""\s*\n\s*"""), " ").trim().trimEnd('.').replace('"', '\'').replace("===", "= = =") + ".\"" +
        (if (cutOff) " (its words were cut off.)" else "") + " i do not see the picture, and its words can be wrong."

/**
 * How long a new message waits, before it is stored, for the record of the plan it cut
 * off. Long enough for a task that stops at once, which is nearly every one; a task that
 * is slow to unwind must not keep his message from appearing in the chat.
 */
private const val CUT_OFF_RECORD_WAIT_MILLIS = 1_500L

/**
 * The plan that a new task cuts off, if any: [current] when it is running and the task
 * that runs it is still in flight. A plan that waits for approval is dealt with where the
 * new task starts, and a paused one must stay paused, because Retry resumes it.
 */
internal fun planCutOff(current: Plan?, taskInFlight: Boolean): Plan? =
    current?.takeIf { taskInFlight && it.status == PlanStatus.RUNNING }

/**
 * Waits for [job] to finish, for [timeoutMillis] at most. When the time is up the job is
 * left running: only the waiting ends. Returns true when the job finished in time, or
 * when there was none to wait for.
 */
internal suspend fun waitWithoutCancelling(job: Job?, timeoutMillis: Long): Boolean =
    job == null || kotlinx.coroutines.withTimeoutOrNull(timeoutMillis) { job.join() } != null

/**
 * True for a step that only shows text. CHAT keeps its own name through
 * canonicalisation (it is a schema action), every other talk name becomes DISPLAY_INFO.
 */
internal fun isTalkAction(canonicalName: String): Boolean =
    canonicalName == "DISPLAY_INFO" || canonicalName == "CHAT"

/** Where a talk step carries its text, in the order the handlers read them. */
private val TALK_TEXT_PARAMS = listOf("message", "response", "text", "content", "info", "notification", "warning", "status")

/** How many plans the persona started are remembered as hers. Only the newest are ever asked about. */
private const val MAX_PERSONA_PLAN_IDS = 32

/** Who starts a plan that is hers ([AgentLoop.herPlanInFlight]): nothing it does is learned as his. */
private val HER_STARTERS = setOf(
    com.opendroid.ai.core.record.Starter.HER_REPLY,
    com.opendroid.ai.core.record.Starter.HER_OWN_TIME,
    com.opendroid.ai.core.record.Starter.HER_BEAT,
    com.opendroid.ai.core.record.Starter.HER_OUTING
)

/**
 * The actions that put something to the owner and then wait for whatever he types
 * next: a question, a yes or no, a choice from a list. Each of them takes that next
 * chat message as its answer, whatever he meant by it.
 */
private val WAITS_FOR_HIS_ANSWER = setOf("ASK_USER", "CONFIRM_ACTION", "PROMPT_USER_SELECTION")

/** True when the action that runs under [canonicalName] waits for the owner's next message. */
internal fun waitsForOwnersAnswer(canonicalName: String): Boolean = canonicalName in WAITS_FOR_HIS_ANSWER

/**
 * Whether [step] of a plan the persona started is one her rein covers by itself: every
 * action it can run ([canonicalActions], its fallback included) stays on the phone.
 *
 * It is asked of the steps a change adds, and of the steps that are already over, to
 * see whether the plan had reached off the phone before the change was written. A step
 * that failed because its action does not exist ([isRunnable] is false for each) never
 * ran, so it reached nowhere, whatever its name sounds like.
 */
internal fun stepStaysOnPhone(
    step: PlanStep,
    canonicalActions: List<String>,
    isRunnable: (String) -> Boolean
): Boolean =
    (step.status == StepStatus.FAILED && canonicalActions.none(isRunnable)) ||
        com.opendroid.ai.core.persona.PersonaActions.allStayOnPhone(canonicalActions)

/**
 * What the finished steps of [plan] reported, word for word: the same results the
 * summary of a finished plan repeats. A bare status or a raw data object is not a report.
 */
internal fun stepReports(plan: Plan): List<String> =
    plan.steps
        .filter { it.status == StepStatus.COMPLETED }
        .mapNotNull { step -> step.result?.takeIf { it.length > 5 && !it.startsWith("{") } }

/**
 * The badge a message of the owner's is stored under when it arrives. One that answers
 * a question the app asked says so, and says when the answer is a secret or the name of
 * a contact he tapped. Any other message is marked as not yet decided: the place that
 * turns it into a shortcut or a plan marks it as a command then.
 */
internal fun ownerRowBadge(answersPendingQuestion: Boolean, secret: Boolean, tapped: Boolean): String = when {
    !answersPendingQuestion -> com.opendroid.ai.core.persona.PersonaPrompts.OWNER_TALK_BADGE
    secret -> com.opendroid.ai.core.persona.PersonaPrompts.OWNER_SECRET_BADGE
    tapped -> com.opendroid.ai.core.persona.PersonaPrompts.OWNER_PICK_BADGE
    else -> com.opendroid.ai.core.persona.PersonaPrompts.OWNER_ANSWER_BADGE
}

/**
 * What is written in the chat for a message of the owner's. An answer that is a secret
 * for the phone's secure store is never written down: the chat gets a marker in its place.
 */
internal fun ownerRowText(typed: String, answersPendingQuestion: Boolean, secret: Boolean): String =
    if (answersPendingQuestion && secret) com.opendroid.ai.core.persona.PersonaPrompts.SECRET_MARKER else typed

/**
 * What came of a command of hers from her stream, as her timeline tells her
 * ([com.opendroid.ai.core.mind.ActResult]): whether it went through, and in a few plain words.
 */
internal fun streamCommandOutcome(outcome: String): Pair<Boolean, String> = when (outcome) {
    "a plan was made" -> true to "a plan was made from it: it runs, or waits in the chat for his yes"
    // Only where the phone's row about it was told to her stream as well does she hear that the chat says why.
    "no plan was made" -> false to "no plan was made from it; the chat says why"
    STREAM_NOTHING_TOLD -> false to "no plan was made from it"
    STREAM_KEPT -> false to STREAM_KEPT_WHY
    "stopped" -> false to "it was stopped before it ended"
    "failed" -> false to "it failed on the way"
    else -> false to outcome
}

/** What came of a command from her stream where no plan was made and no row of the phone's about it reached her stream. */
internal const val STREAM_NOTHING_TOLD = "no plan was made, and no row told"

/** What the log of what she did keeps of [outcome]: every way no plan was made is "no plan was made" there. */
internal fun loggedOutcome(outcome: String): String =
    if (outcome == STREAM_KEPT || outcome == STREAM_NOTHING_TOLD) "no plan was made" else outcome

/** What came of a command from her stream that was kept on the phone ([com.opendroid.ai.core.persona.CommandRoute.KEPT]). */
internal const val STREAM_KEPT = "kept on the phone"

/** Why, as her stream is told it: plainly, since the row in the chat about it is his. */
internal const val STREAM_KEPT_WHY =
    "it was not sent to be planned: it carries what my notebook holds about him, and the phone plans only on a host where " +
        "his details are kept back; he can give it himself"

/**
 * Who the phone's record names as the starter of a plan from a command of hers: [starter] where its caller
 * names one (a beat of her stream: [com.opendroid.ai.core.record.Starter.HER_BEAT]), otherwise a moment of her
 * own or a reply of hers, as [inOwnTime] says (the ways a command of hers came before her stream).
 */
internal fun recordedStarter(starter: com.opendroid.ai.core.record.Starter?, inOwnTime: Boolean): com.opendroid.ai.core.record.Starter =
    starter ?: if (inOwnTime) com.opendroid.ai.core.record.Starter.HER_OWN_TIME else com.opendroid.ai.core.record.Starter.HER_REPLY

/**
 * True for a row the app keeps about a command of hers, by its [badge]. A task she
 * started stands behind such a row, the way a task of the owner's stands behind a
 * message of his. Asked here so that a screen need not reach into her own code.
 */
internal fun isHerCommandRow(badge: String?): Boolean =
    com.opendroid.ai.core.persona.PersonaActions.isCommandRow(badge)

@Singleton
class AgentLoop @Inject constructor(
    private val intentClassifier: IntentClassifier,
    private val llmProviderFactory: LLMProviderFactory,
    private val planManager: PlanManager,
    private val actionDispatcher: ActionDispatcher,
    private val actionSequenceExecutor: ActionSequenceExecutor,
    private val memoryManager: MemoryManager,
    private val conversationRepository: ConversationRepository,
    private val settingsRepository: com.opendroid.ai.data.repository.SettingsRepository,
    private val reEvalEngine: dagger.Lazy<ReEvaluationEngine>,
    private val persona: com.opendroid.ai.core.persona.PersonaEngine,
    // Her own life: the host of her outings (made only when first asked), when he last
    // talked to her, the log of what she did on her own and the ledger of her own calls.
    private val outings: dagger.Lazy<com.opendroid.ai.core.life.OutingHost>,
    private val ownLife: com.opendroid.ai.core.life.OwnLife,
    private val herLog: com.opendroid.ai.core.life.HerLog,
    private val ownLedger: com.opendroid.ai.core.life.OwnLedger,
    // Her senses: pictures meant for her reach her own model where it sees, after the age
    // check, and a look he asks for is taken through the camera (each made when first asked).
    private val sight: dagger.Lazy<com.opendroid.ai.core.life.eyes.HerSight>,
    private val hisLooks: dagger.Lazy<com.opendroid.ai.core.life.eyes.HisLooks>,
    // The record of what the phone did: every plan goes on it when it ends, his and hers.
    private val phoneRecorder: com.opendroid.ai.core.record.PhoneRecorder,
    // His saved macros: what a RUN_MACRO step will send is read before he is asked.
    private val macroDao: com.opendroid.ai.data.db.dao.MacroDao,
    private val macroApprovals: MacroApprovals,
    // Whether what the phone does now is hers: set while a plan she started runs.
    private val herPlanMark: HerPlanMark,
    // Her one mind, while it runs: what he says and types reaches her there as percepts, not as turns.
    private val mind: com.opendroid.ai.core.mind.MindPresence
) : ChatAgent {
    // SupervisorJob so one failed task can't cancel the scope for every later one, and
    // a handler so anything that still escapes a launch is logged rather than fatal.
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e ->
            android.util.Log.e("AgentLoop", "Uncaught agent task failure: ${e.localizedMessage}", e)
        }
    )
    private val queryMutex = Mutex()

    // The currently in-flight processQuery/approveProposedPlan job, if any. Tracked so a
    // fresh query (or an explicit cancel) can stop whatever the agent is doing right now.
    // NOT reassigned when processQuery is merely delivering a reply to a pending
    // awaitUserResponse() prompt - that reply belongs to the job already running.
    @Volatile private var currentJob: Job? = null

    // The session id pinned for whichever task currentJob is currently running end-to-end.
    // Resolved ONCE, right when a genuinely new task starts (processQuery for a fresh query,
    // or approveProposedPlan), then threaded as a plain parameter through that task's whole
    // call chain, so every message the task writes - plan execution, contact-picker prompts,
    // the final summary - uses that same id and never re-resolves "current session" mid-task.
    // If the user switches (or starts) a chat while the task is still running, its writes
    // keep landing in the chat it was pinned to, not wherever the user has navigated to.
    //
    // That parameter-threading is what makes pinning safe against races: inside the loop this
    // field is only ever read back in one place - relaying a reply to THIS SAME task's
    // awaitUserResponse() prompt (see processQuery) - never by the task's own ongoing
    // execution, so a later task overwriting this field can't redirect an earlier task's
    // still-unwinding writes. Also published, so the UI can tell which chat a task belongs to.
    private val _activeTaskSessionId = MutableStateFlow<String?>(null)
    override val activeTaskSessionId: StateFlow<String?> = _activeTaskSessionId.asStateFlow()

    // The last successfully executed action/params, scoped PER SESSION so a contextual
    // follow-up (AliasResolver.resolveContextual - "turn it off", "stop it", ...) in one
    // chat can only ever resolve against that same chat's own history, never leftover
    // state from an unrelated conversation. Previously this was a pair of process-global
    // @Volatile fields, which meant a device toggle executed in chat A would silently be
    // replayed by a generic contextual phrase typed in chat B. Bundled into one data class
    // per session (rather than two parallel maps) so an action and its params can never be
    // read back mismatched.
    private data class LastExecutedAction(val action: String, val params: Map<String, String>)
    private val lastExecutedActionsBySession = java.util.concurrent.ConcurrentHashMap<String, LastExecutedAction>()

    // Session id the currently PlanProposed plan (if any) was proposed in, or null when
    // agentState isn't PlanProposed. planManager.currentPlan and agentState are both
    // single global values with no session affiliation of their own, so this is what lets
    // a genuinely new task starting in a DIFFERENT session (see resolveStaleProposedPlan)
    // recognize "there's a proposal out there that isn't mine" before it does anything
    // that would otherwise silently clobber it.
    private val _proposedPlanSessionId = MutableStateFlow<String?>(null)
    override val proposedPlanSessionId: StateFlow<String?> = _proposedPlanSessionId.asStateFlow()

    private val _agentState = MutableStateFlow<AgentState>(AgentState.Idle)
    override val agentState: StateFlow<AgentState> = _agentState.asStateFlow()

    /**
     * When he last wrote, gave a command or talked to her, or when what he started that way
     * ended. An outing of hers goes on through it (her next step is told he came, and whether she
     * comes back is hers); a look through the camera is called off, and his lent screen is his again.
     */
    val hisActivityAt: StateFlow<Long> get() = ownLife.hisActivityAt

    // He started something: the talk is going on until it ends.
    private fun hisTask(job: Job) {
        ownLife.heTalks(System.currentTimeMillis())
        job.invokeOnCompletion { ownLife.heTalked(System.currentTimeMillis()) }
    }

    private val _chatError = MutableStateFlow<ChatErrorUiState?>(null)
    override val chatError: StateFlow<ChatErrorUiState?> = _chatError.asStateFlow()

    // Ids of partially streamed agent replies, so re-sent context can label them as
    // incomplete. Bounded: an insertion-ordered set capped at
    // MAX_INCOMPLETE_MESSAGE_IDS, dropping the oldest entry once full - only the ids
    // still inside the last-10-messages context window matter, so evicted entries can
    // never affect a prompt again.
    private val incompleteMessageIds: MutableSet<String> = java.util.Collections.synchronizedSet(
        java.util.Collections.newSetFromMap(
            object : LinkedHashMap<String, Boolean>() {
                override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>): Boolean =
                    size > MAX_INCOMPLETE_MESSAGE_IDS
            }
        )
    )

    // How a message of his was heard when it was said out loud to her (her ears, OWN_LIFE_PLAN
    // phase 3), by the id of its row: for her reply to it, in memory only, never with the row.
    // Bounded like the ids above: only the message being answered is ever asked about.
    private val heardAloud: MutableMap<String, com.opendroid.ai.core.life.ears.HeardAloud> = java.util.Collections.synchronizedMap(
        object : LinkedHashMap<String, com.opendroid.ai.core.life.ears.HeardAloud>() {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, com.opendroid.ai.core.life.ears.HeardAloud>): Boolean =
                size > MAX_HEARD_ALOUD
        }
    )

    // The ids of his messages that carried a picture he sent (not a screenshot), in memory only.
    private val hisPictures: MutableSet<String> = java.util.Collections.synchronizedSet(
        java.util.Collections.newSetFromMap(object : LinkedHashMap<String, Boolean>() {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>): Boolean = size > MAX_HIS_PICTURES
        })
    )

    override fun processPicture(query: String, picture: String, context: Context, explicitSessionId: String?) =
        submitQuery(query, context, explicitSessionId, tappedContact = null, picture = picture)

    /**
     * Something was said out loud to her and her ears heard it ([com.opendroid.ai.core.life.ears.HerEars]):
     * his voice, or any voice before his is enrolled. His enrolled voice, with the phone
     * unlocked, goes the way his voice messages go ([processQuery]); anything the phone cannot
     * be sure is his ([com.opendroid.ai.core.life.ears.HeardAloud.talkOnly]: not enrolled yet,
     * or the phone locked) is talk to her only ([talkHeard]). Her reply to it is told how it
     * was heard ([aloud]), in memory only.
     */
    fun processHeard(query: String, aloud: com.opendroid.ai.core.life.ears.HeardAloud, context: Context) {
        if (aloud.talkOnly) {
            talkHeard(query, aloud, context)
            return
        }
        // With her mind on, his speech is never a message she answers, whichever way it came: it
        // goes onto her timeline, and only a command for the phone goes on to the phone as well.
        if (heardIntoStream(query)) {
            commandHeard(query, aloud, context)
            return
        }
        submitQuery(query, context, explicitSessionId = null, tappedContact = null, aloud = aloud)
    }

    /**
     * What her ears heard said to her that the phone cannot be sure is his: a voice before his
     * is enrolled, which may be anyone's (a guest, the TV), or his while the phone is locked.
     * It is talk to her and nothing more, as for another voice ([anotherVoiceSaid]): never an
     * answer to a plan or to a question of the app's, never over what he started, never a
     * command for the phone, no screenshot and no look; its words are outside text (I3): while
     * his lock screen is up, a command of hers that echoes them waits in the chat for his yes,
     * which he gives once he unlocks (PersonaActions.decideStart); unlocked, her free rein runs
     * it with a note for him. The row is his to read as he said it. Only while nothing of his
     * is going on; false, and nothing done, otherwise.
     */
    fun talkHeard(text: String, aloud: com.opendroid.ai.core.life.ears.HeardAloud, context: Context): Boolean {
        // With her mind on, his speech goes onto her timeline as it is, whatever else is going
        // on: never dropped, never a turn (while her mind is being started again it is kept for
        // it). Her voice is not stopped here: if she is speaking, her one reflex fades it at a
        // word by her own standing choice, and her next beat takes it. What follows is only the
        // stand-in where no mind of hers is held at all. It goes on marked as what it is: a voice
        // the phone could not be sure is his (not enrolled, or the phone locked), so that a command
        // of hers that echoes it is shown to him (I3).
        val unsure = if (aloud.enrolled) com.opendroid.ai.core.mind.HeardChunk.Unsure.LOCKED else com.opendroid.ai.core.mind.HeardChunk.Unsure.NOT_ENROLLED
        if (heardIntoStream(text, unsure = unsure)) return true
        if (!isFreeForCheckIn() || currentJob?.isActive == true) return false
        // He is talking to her: what the phone was still saying stops.
        onStopSpeakingCallback?.invoke()
        val job = scope.launch {
            try {
                val sessionId = conversationRepository.ensureCurrentSessionId()
                val row = ChatMessage(id = UUID.randomUUID().toString(), text = text, sender = ChatMessage.Sender.USER)
                // Learned as his only when it surely was: his enrolled voice, heard while the phone was locked.
                if (aloud.provenHis) memoryManager.storeMessage(row, sessionId)
                conversationRepository.insertMessage(sessionId, row)
                heardAloud[row.id] = aloud
                queryMutex.withLock {
                    _agentState.value = AgentState.Thinking(PhoneWork.REPLY_OLD_WAY)
                    executeSimpleQuery(row, sessionId, context)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _agentState.value = AgentState.Error(e.localizedMessage ?: "Unknown processing error")
            }
        }
        hisTask(job)
        currentJob = job
        return true
    }

    /**
     * Another voice than his said [text] out loud to her, while he lets others talk to her
     * (`personaEarsOthersMayTalk`). It is talk to her and nothing more: never his answer to a
     * question or a plan, never over what he started, never a command for the phone, and no
     * screenshot. Its row says it was not his ([com.opendroid.ai.core.life.ears.EarsPrompt.ANOTHER_VOICE_MARK]),
     * and its words are outside text (I3): while his lock screen is up a command of hers that
     * echoes them waits for his yes, which he gives once he unlocks; unlocked, her free rein runs
     * it with a note for him. False, and nothing done, while anything of his is going on.
     */
    fun anotherVoiceSaid(text: String, aloud: com.opendroid.ai.core.life.ears.HeardAloud, context: Context): Boolean {
        // With her mind on, another voice that talked to her (he lets others talk to her) is on
        // her timeline at once, labelled as theirs, never as his and never dropped. Its words
        // are outside text: a command of hers soon after is held against them (I3). What follows
        // is only the stand-in where no mind of hers is held at all.
        if (otherVoiceIntoStream(text)) return true
        if (!isFreeForCheckIn() || currentJob?.isActive == true) return false
        val job = scope.launch {
            try {
                val sessionId = conversationRepository.ensureCurrentSessionId()
                val row = ChatMessage(
                    id = UUID.randomUUID().toString(),
                    text = com.opendroid.ai.core.life.ears.EarsPrompt.ANOTHER_VOICE_MARK + text,
                    sender = ChatMessage.Sender.USER
                )
                // Only the chat row: nothing of another person's words is learned as his.
                conversationRepository.insertMessage(sessionId, row)
                heardAloud[row.id] = aloud
                queryMutex.withLock {
                    _agentState.value = AgentState.Thinking(PhoneWork.REPLY_OLD_WAY)
                    executeSimpleQuery(row, sessionId, context)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _agentState.value = AgentState.Error(e.localizedMessage ?: "Unknown processing error")
            }
        }
        currentJob = job
        return true
    }

    /**
     * Her ears heard his voice, not said to her, after a long while without it. Her next
     * moment may come sooner, as for an unlock ([com.opendroid.ai.core.persona.PersonaEngine.ownTimeOnHearingHim]).
     */
    suspend fun personaHeardHim(nowMillis: Long = System.currentTimeMillis()) {
        if (!persona.ownTimeIsOn(settingsRepository.llmConfig.first())) return
        // While her mind runs his voice is on her timeline already, and keeps her with him: no moment is moved.
        if (mind.live) return
        val sessionId = conversationRepository.currentSessionId.first() ?: return
        val heLastWroteAt = conversationRepository.getLastMessages(sessionId, PERSONA_HISTORY_MESSAGES)
            .lastOrNull { it.sender == ChatMessage.Sender.USER }?.timestamp
        persona.ownTimeOnHearingHim(heLastWroteAt, nowMillis)
    }

    /**
     * His enrolled voice, the phone unlocked, while her mind runs: his settled speech said to her,
     * for the phone's own mechanics ([com.opendroid.ai.core.life.ears.HerEars.Room.forThePhone]).
     * A command for the phone goes through the classifier, the planner and his approval wall as
     * always (CONTINUOUS_PLAN §2.5), and her stream is told the phone took it. The command keeps
     * its one row in the chat, which its plan hangs on; her stream writes no second row of the
     * same stretch ([StreamDoor.spokenCommand]). A command of hers runs as it comes, beside his or not.
     * Talk to her does nothing here: her mind has the same speech already, and nothing of hers
     * waits on this (I12). True when it was taken as a command.
     */
    fun commandHeard(text: String, aloud: com.opendroid.ai.core.life.ears.HeardAloud, context: Context): Boolean {
        if (!door.spokenCommand(text, aloud.provenHis, aloud.talkOnly, _activeTaskSessionId.value, System.currentTimeMillis())) return false
        submitQuery(text, context, explicitSessionId = null, tappedContact = null, aloud = aloud)
        return true
    }

    /** Her mind runs now: his speech and his messages go onto her timeline, not into turns. */
    val herMindLive: Boolean get() = mind.live

    /**
     * His speech that reached the loop another way than her ears' own feed (her ears' old
     * routing, or the phone's recogniser for push-to-talk), onto her timeline as one settled
     * stretch of his ([com.opendroid.ai.core.mind.HeardChunk]). His chat row is written from her
     * `heard:` line, or from this transcript while her brain cannot hear, at her next compaction:
     * no row is made here. While her mind is being started again it is kept for its next start
     * ([com.opendroid.ai.core.mind.MindPresence.give]). False, and nothing done, only where no
     * mind of hers is held at all.
     */
    private fun heardIntoStream(
        text: String,
        nowMillis: Long = System.currentTimeMillis(),
        unsure: com.opendroid.ai.core.mind.HeardChunk.Unsure? = null
    ): Boolean = door.heard(text, nowMillis, unsure)

    /**
     * His speech said to her reached her mind by her ears' own feed (her ears' routing says it
     * was to her): for her own life it is his talk, as a message to her was, so that an outing
     * of hers steps back while he talks to her. Nothing else is done with it here.
     */
    fun saidToHerInStream(nowMillis: Long = System.currentTimeMillis()) {
        ownLife.heTalks(nowMillis)
        ownLife.heTalked(nowMillis)
    }

    /**
     * Another voice that talked to her while he lets others talk to her, onto her timeline: the
     * voice as a count ([com.opendroid.ai.core.mind.OtherVoice]), never as his and never as
     * sound, and then its words as the phone wrote them down, labelled as not his. The words are
     * kept as outside text for a while: a command of hers then is shown to him (I3). While her
     * mind is being started again only the count is kept for it: another voice's words are
     * never kept. False, and nothing done, only where no mind of hers is held at all.
     */
    private fun otherVoiceIntoStream(text: String, nowMillis: Long = System.currentTimeMillis()): Boolean = door.otherVoice(text, nowMillis)

    /**
     * The loop's side of her one stream ([StreamDoor]): where what he says and writes goes while
     * her mind runs, what her stream is told, and what stands between a command of hers and the phone.
     */
    private val door = StreamDoor(
        mind = mind,
        shapeOf = { query, sessionId ->
            val last = sessionId?.let { lastExecutedActionsBySession[it] }
            IntentClassifier.shapeWhilePersonaTalks(
                query = query,
                names = listOf(com.opendroid.ai.core.persona.PersonaPrompts.BADGE),
                multiStep = intentClassifier.classifyComplexity(query) != QueryComplexity.SIMPLE,
                screenshotReachesHer = false,
                lastAction = last?.action,
                lastParams = last?.params
            )
        },
        heTalks = { ownLife.heTalks(it) },
        heTalked = { ownLife.heTalked(it) },
        asksTurnBack = { persona.turn.startle(it) },
        notesHisTalk = { persona.turn.heardHim(it) }
    )

    /**
     * What the phone says where a fixed line in her manner used to stand ([FixedLines]): with her on,
     * never a line in her voice or her manner, on either path; the phone's own plain words instead.
     */
    private val fixedLines = FixedLines(mind)

    /** Where a message he sends goes while her mind runs ([StreamDoor.route]). */
    private fun toStream(query: String, sessionId: String?, answering: Boolean, special: Boolean, toHer: Boolean = false): StreamDoor.Route =
        door.route(query, sessionId, answering, special, toHer = toHer)

    /**
     * A message of his to her, while her mind runs: typed, it goes onto her timeline as typed
     * ([com.opendroid.ai.core.mind.Typed]) the moment it comes, with her next beat at once, and its
     * row goes in the chat as he wrote it right after; said (the phone's recogniser), it goes on as his speech and his row comes
     * from her memory of it. Nothing waits for an answer: what she does with it is hers. While her
     * mind is being started again the message is kept for its next start; where no mind of hers is
     * held any more, it goes the old way, where she may answer or let it pass. Either way it reaches her.
     */
    private fun messageIntoStream(query: String, context: Context, explicitSessionId: String?) {
        val now = System.currentTimeMillis()
        val spoken = context is android.app.Service
        if (spoken && heardIntoStream(query, now)) return
        val job = scope.launch {
            try {
                val sessionId = explicitSessionId ?: conversationRepository.ensureCurrentSessionId()
                door.typedTalk(
                    query,
                    now,
                    keep = { row ->
                        memoryManager.storeMessage(row, sessionId)
                        conversationRepository.insertMessage(sessionId, row)
                        if (spoken) voiceMessageIds.add(row.id)
                    },
                    replyOldWay = { row -> queryMutex.withLock { processQueryLocked(row, query, context, sessionId) } }
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _agentState.value = AgentState.Error(e.localizedMessage ?: "Unknown processing error")
            }
        }
        hisTask(job)
    }

    /**
     * Her stream is told of a message of his that the phone takes for itself while her mind
     * runs: a command (planner, approval wall) or a question about his screen (read for a reply
     * of hers outside her stream, until her eyes are in it). Typed, it is on her timeline as
     * typed; said, as what he told the phone. She is told that the phone takes it, so that her
     * stream does not take it for talk it must answer. While she sleeps a command he gives the
     * phone does not wake her: she finds the line about it when she wakes.
     */
    private suspend fun tellStreamOfCommand(query: String, spoken: Boolean, nowMillis: Long = System.currentTimeMillis()) =
        door.tellOfCommand(query, spoken, nowMillis) { persona.isAsleepNow() }

    /**
     * While her mind runs, a row of the app's own about what the phone did (what a plan came to,
     * a hand-over, a plan that stopped) is told to her stream too, as her prompt would show the
     * row, held back where his details are held back from her route: whoever started it, she is
     * told what ran (CONTINUOUS_PLAN §2.5, I13).
     */
    // How many of the phone's rows were told to her stream ([tellStreamOfAppRow]), and whether the command of hers being
    // run was kept on the phone: what her stream is told of a command of hers says "the chat says why" only where it does.
    private val appRowsTold = java.util.concurrent.atomic.AtomicInteger()
    @Volatile private var personaCommandKept = false

    private suspend fun tellStreamOfAppRow(row: ChatMessage) {
        if (!mind.live) return
        val heldBack = settingsRepository.llmConfig.first().herRouteHoldsBack()
        val lines = com.opendroid.ai.core.persona.PersonaPrompts.shapeHistory(listOf(row), holdBackPrivateResults = heldBack).deviceActivity
        if (lines.isEmpty()) return
        val now = System.currentTimeMillis()
        lines.forEach { mind.tell(now, "the phone, in the chat (its own line about what it did, not mine and not his): $it") }
        appRowsTold.incrementAndGet()
        mind.offer(com.opendroid.ai.core.mind.PhoneEvent(now, com.opendroid.ai.core.mind.PhoneKinds.APP_LINE))
    }

    /**
     * A line of hers that her model was asked for outside her stream ([about]: her reply about
     * his screen or a picture of his, or to talk of his the old way) is told to her stream, so
     * that she knows she said it. It goes through her turn ([com.opendroid.ai.core.persona.HerTurn.tell]): told while her turn is
     * still held for that line, it is in front of her at her very next beat, also for a mind of
     * hers that starts meanwhile.
     */
    private fun tellStreamOfHerLine(text: String, about: String, nowMillis: Long = System.currentTimeMillis()) {
        if (text.isBlank()) return
        persona.turn.tell(nowMillis, com.opendroid.ai.core.persona.HerTurn.saidLine(text, about))
    }

    // The error card her stream put up, so that only that card is taken down when her beats come back.
    @Volatile private var streamErrorCard: ChatErrorUiState? = null

    /**
     * A beat of her stream while he is with her did not go through ([failure]): he is shown why in the
     * chat, by the card a failed reply always had, with no retry of its own: her stream tries
     * again by itself, and the card is taken down when her beats come back ([streamBeatsBack]).
     * A card another task of his put up is left as it is.
     */
    suspend fun streamBeatFailed(failure: com.opendroid.ai.core.llm.error.LLMException) {
        val sessionId = conversationRepository.currentSessionId.first() ?: return
        val shown = _chatError.value
        if (shown != null && shown != streamErrorCard) return
        val card = ChatErrorUiState.fromException(
            sessionId = sessionId,
            requestId = UUID.randomUUID().toString(),
            runId = UUID.randomUUID().toString(),
            failure = failure
        ).copy(retryable = false, retryAfterMillis = null, phase = ChatErrorUiState.Phase.Final)
        streamErrorCard = card
        _chatError.value = card
    }

    /** Her beats come back: the card her stream put up is taken down, and no other. */
    fun streamBeatsBack() {
        val card = streamErrorCard ?: return
        streamErrorCard = null
        _chatError.compareAndSet(card, null)
    }

    /** She is on: her service runs her mind as one stream. For the backstop of her own time, which starts her service where her mind does not run. */
    suspend fun herStreamWanted(): Boolean = persona.isActive(settingsRepository.llmConfig.first())

    /** What the backstop of her own time is told: whether her own time is on at all, and when her sleep next needs a look. */
    class StreamBackstop(val ownTimeOn: Boolean, val sleepAt: Long?)

    /**
     * The backstop of her own time while her stream runs ([com.opendroid.ai.core.service.OwnTimeWorker]):
     * what her sleep needs is done (her sleep pass when it is due, her waking), and her mind is
     * woken with the time, in case its own timer stood still while the phone slept. No moment is
     * had: her stream's beats are her own time.
     */
    suspend fun personaStreamBackstop(nowMillis: Long = System.currentTimeMillis()): StreamBackstop {
        if (!persona.ownTimeIsOn(settingsRepository.llmConfig.first())) return StreamBackstop(ownTimeOn = false, sleepAt = null)
        val sleepAt = persona.sleepRingForStream(nowMillis)
        mind.offer(com.opendroid.ai.core.mind.Clock(nowMillis))
        return StreamBackstop(ownTimeOn = true, sleepAt = sleepAt)
    }

    // A single pending awaitUserResponse() prompt, identified by [requestId] - not just a
    // session id, so that even a second prompt opened for the SAME session can never be
    // resolved by a reply aimed at an earlier, already-abandoned one. [deferred] is
    // completed exactly once, by the reply path in processQuery, and ONLY if it is still
    // the value installed here (re-validated at completion time, not just when the reply
    // was scheduled) - there is deliberately no buffering flow a stale reply could sit in
    // and later be picked up by some unrelated future prompt. See processQuery.
    // [secret] says the answer is a secret for the phone's secure store: the reply path
    // then stores a marker in the chat instead of what was typed.
    private data class PendingUserInput(
        val sessionId: String,
        val requestId: String,
        val deferred: CompletableDeferred<UserReply>,
        val secret: Boolean = false
    )

    @Volatile private var pendingUserInput: PendingUserInput? = null

    // Session id of whichever task is currently parked inside awaitUserResponse(), or null
    // when nothing is waiting. Session-affiliated (not a bare boolean) so processQuery can
    // tell a genuine reply to THIS prompt (arriving from the same session) apart from an
    // unrelated new message that happens to arrive in some other chat while this prompt is
    // still open - see processQuery.
    // Published as well, so the chat can show that his next message will be taken as an answer.
    private val _waitingForAnswerSessionId = MutableStateFlow<String?>(null)
    override val waitingForAnswerSessionId: StateFlow<String?> = _waitingForAnswerSessionId.asStateFlow()

    private var waitingSessionId: String?
        get() = _waitingForAnswerSessionId.value
        set(value) {
            _waitingForAnswerSessionId.value = value
        }

    val isWaitingForUserInput: Boolean
        get() = waitingSessionId != null

    /**
     * Suspends until the user answers a prompt this task just posted. Defaults to
     * whichever session the currently running task is pinned to (activeTaskSessionId) -
     * correct for every existing internal caller, since a call to this function only ever
     * happens from within that task's own execution. Pass a session explicitly only if
     * that assumption doesn't hold.
     */
    suspend fun awaitUserResponse(sessionId: String = _activeTaskSessionId.value.orEmpty()): String =
        awaitUserReply(sessionId).text

    /**
     * Like [awaitUserResponse], but also returns the contact tapped on a picker card, if
     * any. With [secret] the answer is kept out of the chat: see [PendingUserInput].
     */
    private suspend fun awaitUserReply(sessionId: String, secret: Boolean = false): UserReply {
        val request = PendingUserInput(sessionId, UUID.randomUUID().toString(), CompletableDeferred(), secret)
        waitingSessionId = sessionId
        pendingUserInput = request
        try {
            return request.deferred.await()
        } finally {
            // Only clear state that is still ours - a newer prompt for the same (or a
            // different) session, or an explicit abandon/cancel, may already have
            // replaced or cleared it, and clobbering that would be wrong.
            if (pendingUserInput === request) {
                pendingUserInput = null
            }
            if (waitingSessionId == sessionId) {
                waitingSessionId = null
            }
        }
    }

    fun setAgentState(state: AgentState) {
        _agentState.value = state
    }

    // The step the plan loop is running right now. An action that asks the owner
    // something cannot know which plan it belongs to or what comes after it, so the loop
    // leaves that here before it hands the step to its action. See [askOwner].
    private data class StepInHand(val planId: String, val stepId: String)

    @Volatile private var stepInHand: StepInHand? = null

    /** What kind of question [askOwner] puts to the owner. */
    enum class Ask {
        /** An open question: the answer is free text. */
        QUESTION,

        /** A yes or no before something runs. The chat also says which step it guards. */
        CONFIRMATION,

        /** A choice between contacts. The question holds their names and numbers. */
        CONTACT_CHOICE
    }

    /**
     * Asks the owner [question] in the middle of a plan and waits for his answer. The
     * question is stored in the chat as the app's row and spoken, so that what he is
     * answering is on record and the chat shows that it is waiting. Under a confirmation
     * the chat names the step it guards, read off the plan itself: the question is the
     * planner's wording and can describe something other than what runs next.
     *
     * The question is the step's parameter with the results it quotes already filled in
     * by the phone, so it can hold what an earlier step read. The row is marked by the
     * same rule as the summary of a run: a step that quotes a step holding his private
     * data holds it too.
     */
    suspend fun askOwner(question: String, kind: Ask = Ask.QUESTION): String {
        val sessionId = _activeTaskSessionId.value ?: conversationRepository.ensureCurrentSessionId()
        val plan = planManager.currentPlan.value
        // The step that asks, when it is one of the plan's own. A macro runs its steps
        // inside one step of the plan: a question from in there is none of the plan's,
        // so the plan's next step is not what it guards and what it quotes is not known.
        val asking = PlanRecord.askingStep(
            plan,
            stepInHand?.takeIf { it.planId == plan?.planId }?.stepId,
            ::canonicalNameOf
        )
        val guarded = if (kind == Ask.CONFIRMATION && plan != null && asking != null) {
            PlanRecord.nextStepLine(plan, asking.stepId) { actionDispatcher.canonicalActionName(it.action, it.params) }
        } else {
            null
        }
        val config = settingsRepository.llmConfig.first()
        saveAppRow(
            listOfNotNull(question.trim(), guarded).joinToString("\n"),
            sessionId,
            com.opendroid.ai.core.persona.PersonaPrompts.appRowBadge(
                planRowStaysPrivate(
                    config,
                    // A choice between contacts lists them; a step line can name who it
                    // goes to; and the question can quote a step that read his data.
                    holdsPersonalData = kind == Ask.CONTACT_CHOICE ||
                        (guarded != null && plan != null && PlanRecord.stepLinesNameDetails(plan)) ||
                        PlanRecord.questionMayHoldPersonalData(plan, asking, ::canonicalNamesOf)
                ),
                base = com.opendroid.ai.core.persona.PersonaPrompts.QUESTION_BADGE
            )
        )
        onSpeakCallback?.invoke(question)
        val secret = plan != null && asking != null && PlanRecord.answerIsASecret(plan, asking.stepId)
        return awaitUserReply(sessionId, secret).text
    }

    // The owner's row the task in hand started from. Set once, at the top of the task and
    // under the query lock, so the place that decides what the message is (a shortcut, a
    // plan, a secret) can mark that row without it being handed down every path.
    @Volatile private var ownerRowInHand: ChatMessage? = null

    /**
     * Puts [badge] on the owner's row of the task in hand. The badge is what tells a
     * later prompt what became of the message. With [text] the row's words are replaced
     * too: that is how a secret leaves the chat.
     *
     * The row is changed where it stands. Storing it again would move it behind every
     * row the app has written since (the announcement of a shortcut, for one), and an
     * edit of the message, which removes the message and what came after it, would leave
     * those rows standing. A row he has deleted in the meantime is not brought back.
     */
    private suspend fun markOwnerRow(sessionId: String, badge: String, text: String? = null) {
        val row = ownerRowInHand ?: return
        // A row that already stands for a secret stays one.
        if (row.modelBadge == com.opendroid.ai.core.persona.PersonaPrompts.OWNER_SECRET_BADGE) return
        val marked = row.copy(modelBadge = badge, text = text ?: row.text)
        conversationRepository.remarkMessage(sessionId, marked)
        ownerRowInHand = marked
    }

    /**
     * Called when a message of his has become [plan]. The row is marked as a command. If
     * the plan takes a secret, his message held it: the row then keeps a marker instead
     * of his words, so the secret is in no chat row, no later prompt and no notebook pass.
     * [viaShortcut] says the message matched a shortcut and the plan was built without the
     * planner; the record of what the phone did says so.
     */
    private suspend fun markOwnerCommand(plan: Plan?, sessionId: String, viaShortcut: Boolean = false) {
        // Who started it and why, for the record of what the phone did. A message that held
        // a secret is not kept there either.
        if (plan != null) {
            val row = ownerRowInHand
            planStarts.started(
                plan.planId,
                who = when {
                    viaShortcut -> com.opendroid.ai.core.record.Starter.HIM_SHORTCUT
                    row != null && row.id in voiceMessageIds -> com.opendroid.ai.core.record.Starter.HIM_VOICE
                    else -> com.opendroid.ai.core.record.Starter.HIM_CHAT
                },
                why = row?.text?.takeUnless { PlanRecord.takesASecret(plan) }
            )
        }
        if (plan != null && PlanRecord.takesASecret(plan)) {
            markOwnerRow(
                sessionId,
                com.opendroid.ai.core.persona.PersonaPrompts.OWNER_SECRET_BADGE,
                com.opendroid.ai.core.persona.PersonaPrompts.SECRET_MARKER
            )
        } else {
            markOwnerRow(sessionId, com.opendroid.ai.core.persona.PersonaPrompts.OWNER_COMMAND_BADGE)
        }
    }

    // Speak callback to be implemented by TTS service
    var onSpeakCallback: ((String) -> Unit)? = null

    // Same, for a line the persona wrote (her chat reply). Only these get her speech
    // respelling; the app's own text and other people's words never do.
    // With a speech generation (since, from speechGenerationCallback) the line is not
    // said if speech was stopped after it; null is the generation now.
    var onPersonaSpeakCallback: ((text: String, since: Long?) -> Unit)? = null

    // The speech generation now, set by the TTS service; every stop of speech moves it on.
    var speechGenerationCallback: (() -> Long)? = null

    // Her own words, as her model wrote them (her reply as she writes it): these go to her
    // live voice, which can trail off at a word and say how far he heard. Where no live voice
    // is set up they go to onPersonaSpeakCallback.
    var onHerWordsCallback: ((text: String, since: Long?) -> Unit)? = null

    /**
     * Says [text] aloud. [hers]: her own words, as her model wrote them, in her live voice (no line
     * of the app's is ever said in her voice). Otherwise the phone's own voice.
     */
    private fun speakLine(text: String, hers: Boolean, since: Long? = null) {
        val words = onHerWordsCallback
        if (hers && words != null) {
            words(text, since)
            return
        }
        val persona = onPersonaSpeakCallback
        if (hers && persona != null) persona(text, since) else onSpeakCallback?.invoke(text)
    }

    /**
     * True when speech was stopped after [since] was read: Stop, a tap on the bubble, the
     * wake phrase, a new message of his. Nothing more of a reply begun before that is said.
     */
    private fun speechStoppedSince(since: Long?): Boolean {
        if (since == null) return false
        val now = speechGenerationCallback?.invoke() ?: return false
        return now != since
    }

    // A small set of plan ids that forgets its oldest entry. Bounded the same way as
    // incompleteMessageIds: only the plan at the gate or just finished is ever asked about.
    private fun recentPlanIds(): MutableSet<String> = java.util.Collections.synchronizedSet(
        java.util.Collections.newSetFromMap(
            object : LinkedHashMap<String, Boolean>() {
                override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>): Boolean =
                    size > MAX_PERSONA_PLAN_IDS
            }
        )
    )

    // Ids of the plans the persona started herself, so the approval prompt and the line
    // about the result can say whose idea it was.
    private val personaPlanIds: MutableSet<String> = recentPlanIds()

    /** The steps that ran lately, his and hers: the same step asked for by both at one moment is done once ([SameMoment]). */
    private val sameMoment = SameMoment()

    // Of those, the ones whose words may be someone else's, however they started, and
    // the ones shown to him again because the planning tool changed them while they ran.
    // Her rein covers neither.
    private val borrowedPlanIds: MutableSet<String> = recentPlanIds()

    // What each of the last few plans was made from, his message or her command, so that
    // a step the planning tool rewrites while the plan runs is held to the same words
    // ([withOwnWordsAfter]). Bounded like the sets above.
    private val planWordOrigins: MutableMap<String, PlanWordsPass.Origin> = java.util.Collections.synchronizedMap(
        object : LinkedHashMap<String, PlanWordsPass.Origin>() {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, PlanWordsPass.Origin>): Boolean =
                size > MAX_PERSONA_PLAN_IDS
        }
    )

    // The steps themselves that were left with him to finish and so count as neither
    // done nor failed. The record of the plan tells them in the handler's own words.
    private val handedOverSteps: MutableSet<String> = recentPlanIds()

    // Steps whose hand-over (a dialer open and waiting for his tap) was told to him when
    // it happened. The record at the end keeps the line; it is not said a second time.
    private val handOffsTold: MutableSet<String> = recentPlanIds()

    // Who started each plan, why, and how it was let through, for the record of what the
    // phone did: noted where each is known, read when the plan ends ([putPlanOnRecord]).
    private val planStarts = com.opendroid.ai.core.record.PlanStarts()

    // His messages that came by voice: the voice service's, or his own voice heard by her ears.
    private val voiceMessageIds: MutableSet<String> = recentPlanIds()

    // Messages he said right after saying her name as his wake phrase: talk to her, never a command for the phone.
    private val saidToHerIds: MutableSet<String> = recentPlanIds()

    private fun stepKey(planId: String, stepId: String): String = "$planId/$stepId"

    /** True when [planId] is a plan the persona started with a command of her own. */
    fun isPersonaPlan(planId: String): Boolean = personaPlanIds.contains(planId)

    /**
     * True when [planId] is a plan she started: her command in a reply or in a moment of her
     * own, or an outing of hers. What such a plan does is hers, so nothing of it is learned
     * as a habit of his.
     */
    private fun startedByHer(planId: String): Boolean =
        isPersonaPlan(planId) || planStarts.of(planId)?.who in HER_STARTERS

    /**
     * True while a plan she started runs, or ended a moment ago ([HerPlanMark]). The
     * accessibility service learns no app of his from what comes to the front then, as it
     * learns none while his screen is lent to her.
     */
    fun herPlanInFlight(now: Long = System.currentTimeMillis()): Boolean = herPlanMark.inFlight(now)

    /**
     * True when [planId] is a plan of hers whose words the app could not take to be her
     * own: what she was shown when she wrote the command may have put them there, or the
     * plan is shown again because the planning tool changed it while it ran. When such a
     * plan waits for approval the prompt says so instead of calling the plan her idea,
     * and a change to it is never run on her rein.
     */
    fun isBorrowedPersonaPlan(planId: String): Boolean = borrowedPlanIds.contains(planId)

    // Silences speech in progress; set by the TTS service and called from cancelCurrentTask.
    var onStopSpeakingCallback: (() -> Unit)? = null

    // Silences the phone's own lines only, never hers; set by the TTS service, for what moves on while her mind runs.
    var onStopPhoneLinesCallback: (() -> Unit)? = null

    // The contact picker the running task is waiting on, if any. Only its card may answer,
    // so a tap on an older card can never be read as an answer to this one.
    private class ActiveContactPicker(val messageId: String)

    @Volatile private var activeContactPicker: ActiveContactPicker? = null
    private val _pendingContactPickerMessageId = MutableStateFlow<String?>(null)
    override val pendingContactPickerMessageId: StateFlow<String?> = _pendingContactPickerMessageId.asStateFlow()

    /**
     * Answers the pending contact picker with the contact tapped on its card. Returns false,
     * and does nothing, when [pickerMessageId] is not the picker currently waiting.
     */
    override fun answerContactPicker(
        pickerMessageId: String,
        contact: Map<String, String>,
        context: Context,
        explicitSessionId: String?
    ): Boolean {
        val picker = activeContactPicker
        if (picker == null || picker.messageId != pickerMessageId) return false
        // The contact rides with its own reply, so if several taps race, the one whose reply
        // completes the prompt is also the one whose contact is acted on.
        submitQuery(contact["name"].orEmpty().ifBlank { "Contact" }, context, explicitSessionId, contact)
        return true
    }

    /**
     * @param explicitSessionId The session this message actually belongs to (whatever chat
     * the caller was looking at when the user hit send), if the caller can determine it.
     * Used to decide whether this message answers a pending awaitUserResponse() prompt -
     * see below - and, for a genuinely new query, which session it's stored in. Callers
     * that cannot determine this (e.g. voice input via OpenDroidService, which has no
     * notion of "which chat" a spoken query belongs to) pass null, which preserves the
     * pre-multi-session behavior: a null session is always assumed to answer whatever
     * prompt is currently pending, and otherwise falls back to resolving "current".
     */
    override fun processQuery(query: String, context: Context, explicitSessionId: String?) =
        submitQuery(query, context, explicitSessionId, tappedContact = null)

    /**
     * What he said right after saying her name as his wake phrase, as the phone's microphone took it
     * down: talk to her, whatever its words. It goes onto her timeline as his voice while her mind
     * runs, and the old way is her reply (she may let it pass) where it does not. It is never planned
     * as a command for the phone: her name is hers, never a button of the phone's.
     */
    fun processSaidToHer(query: String, context: Context) =
        submitQuery(query, context, explicitSessionId = null, tappedContact = null, saidToHer = true)

    /**
     * [processQuery], carrying [tappedContact] when the reply is a tap on a picker card, and
     * [aloud] when his message was said out loud and heard by her ears.
     */
    private fun submitQuery(
        query: String,
        context: Context,
        explicitSessionId: String?,
        tappedContact: Map<String, String>?,
        aloud: com.opendroid.ai.core.life.ears.HeardAloud? = null,
        picture: String? = null,
        saidToHer: Boolean = false
    ) {
        // processQuery is also the delivery path for a reply to a pending
        // awaitUserResponse() prompt (see below). That's ONLY true when this message comes
        // from the SAME session the waiting task is pinned to (waitingSessionId) - a
        // message from a different session is a genuinely new query, never an answer to
        // some other chat's prompt, no matter how it compares to the global "is anything
        // waiting" state.
        val waitingSession = waitingSessionId
        // Snapshot of the exact prompt that is pending right now, at the moment this
        // reply was scheduled. The reply is only ever allowed to resolve THIS SAME
        // instance - re-checked below, inside the launched coroutine, right before
        // completing it - never whatever happens to be pending by the time that
        // coroutine actually runs.
        val pendingAtScheduleTime = pendingUserInput
        val isAnsweringPendingQuestion = waitingSession != null &&
                (explicitSessionId == null || explicitSessionId == waitingSession)

        // While her mind runs, talk to her is not a turn: it goes onto her timeline and her
        // stream takes it (nothing he started is cut off for it, and her voice is not stopped:
        // her next beat decides). Only what is for the phone goes on from here as well.
        val streamRoute = toStream(
            query,
            explicitSessionId ?: _activeTaskSessionId.value,
            answering = waitingSession != null,
            special = tappedContact != null || picture != null || aloud != null,
            toHer = saidToHer
        )
        if (streamRoute == StreamDoor.Route.TALK) {
            messageIntoStream(query, context, explicitSessionId)
            return
        }

        // He has said something new. Lines are now spoken one after the other, each to
        // its end, so what the phone was still saying has to be cut off here for him.
        // While her mind runs her voice is hers: a command, a picture or a tap of his stops none of it (only his voice
        // over hers reaches her, as being talked over), and only the phone's own lines are cut. Without her mind a line
        // of hers that this stops is told to her with why (I13).
        if (mind.live) {
            onStopPhoneLinesCallback?.invoke()
        } else {
            mind.voiceStops(
                if (streamRoute == StreamDoor.Route.ALSO_THE_PHONE && !ScreenContext.isAskedFor(query)) {
                    com.opendroid.ai.core.mind.VoiceStop.HIS_COMMAND
                } else {
                    com.opendroid.ai.core.mind.VoiceStop.HIS_MESSAGE
                }
            )
            onStopSpeakingCallback?.invoke()
        }

        var cutOff: Job? = null
        if (waitingSession != null && !isAnsweringPendingQuestion) {
            // A brand-new message arrived in a different session while another task is
            // still parked on a prompt in `waitingSession`. Nobody there is ever going to
            // answer that prompt now - kill it and leave a short, honest message in ITS OWN
            // session saying it stopped waiting, rather than either routing this message
            // into the wrong chat or leaving that chat hanging silently forever.
            abandonWaitingTask(waitingSession)
        } else if (!isAnsweringPendingQuestion) {
            // A plan that was running is stopped by this message, and its chat says so.
            cutOff = cutOffTaskInFlight(why = "a new message came")
        }

        // A caller that knows the session pins it before returning, so the chat that just
        // sent this message is already the one the shared agent state is attributed to.
        if (!isAnsweringPendingQuestion && explicitSessionId != null) {
            _activeTaskSessionId.value = explicitSessionId
        }

        val job = scope.launch {
            try {
                // The plan this message cut off goes on record before the message is
                // stored: the chat then tells the two in the order they happened, and the
                // record is not rewound with the message if he edits it. A task that is
                // slow to unwind does not hold his message back; the record is waited
                // for once more below, before anything new can start.
                cutOff?.let { record -> kotlinx.coroutines.withTimeoutOrNull(CUT_OFF_RECORD_WAIT_MILLIS) { record.join() } }

                // Pin the session THIS task writes to, resolved once, right here, before any
                // message is written. A genuinely new query pins whatever session the caller
                // says this message belongs to (falling back to whatever is current if the
                // caller couldn't say); a reply to a pending prompt reuses the session the
                // task it's replying to already pinned via activeTaskSessionId - it must NOT
                // re-resolve "current", since the user may have switched (or created) chats
                // while that task was still waiting on them.
                val sessionId = if (isAnsweringPendingQuestion) {
                    _activeTaskSessionId.value.orEmpty()
                } else {
                    explicitSessionId ?: conversationRepository.ensureCurrentSessionId()
                        .also { _activeTaskSessionId.value = it }
                }

                if (!isAnsweringPendingQuestion) {
                    // This is a genuinely new task. If some OTHER session still has an
                    // unresolved plan proposal sitting in agentState/planManager, resolve
                    // it explicitly right now, before anything below can silently
                    // overwrite it out from under that chat - see resolveStaleProposedPlan.
                    resolveStaleProposedPlan(sessionId)
                }

                // Only capture the screen when the query actually asks about it.
                // Attaching a screenshot to every request would silently send
                // whatever is on screen (messages, banking apps, ...) to the LLM.
                // An answer to a question the app asked is never a request to look.
                val screenshotBase64 = if (picture != null) {
                    // A picture he sent is what this message shows: the screen is not captured as well.
                    null
                } else if (!isAnsweringPendingQuestion && ScreenContext.isAskedFor(query)) {
                    // With this app in front the picture would be of this chat itself, which
                    // the reply already has as text: nothing is captured then.
                    com.opendroid.ai.accessibility.OpenDroidAccessibilityService.getInstance()
                        ?.takeUnless { service ->
                            isOwnWindowInFront(
                                runCatching { service.rootInActiveWindow?.packageName }.getOrNull(),
                                service.packageName
                            )
                        }
                        ?.takeScreenshotAndEncode()
                } else {
                    null
                }

                // Save user message. The badge says what the row is: an answer to a
                // question the app asked, or a message whose handling is still open. An
                // answer that is a secret is never written down: the chat keeps a marker.
                val userMsg = ChatMessage(
                    id = UUID.randomUUID().toString(),
                    text = ownerRowText(query, isAnsweringPendingQuestion, pendingAtScheduleTime?.secret == true).let { typed ->
                        // The row says a picture went with it; the picture itself is never stored (I6).
                        if (picture == null) typed else if (typed.isBlank()) PICTURE_ONLY_TEXT else typed + PICTURE_MARK
                    },
                    sender = ChatMessage.Sender.USER,
                    modelBadge = ownerRowBadge(
                        isAnsweringPendingQuestion,
                        secret = pendingAtScheduleTime?.secret == true,
                        tapped = tappedContact != null
                    ),
                    imageBase64 = picture ?: screenshotBase64
                )
                if (picture != null) hisPictures += userMsg.id
                memoryManager.storeMessage(userMsg, sessionId)
                conversationRepository.insertMessage(sessionId, userMsg)
                aloud?.let { heardAloud[userMsg.id] = it }
                // Said, not typed: her ears heard it, or the voice service (which hands
                // itself in as the context) did. The record says a plan of it came by voice.
                if (aloud != null || context is android.app.Service) voiceMessageIds.add(userMsg.id)
                // Said to her by name: talk to her, also the old way, never a command for the phone.
                if (saidToHer) saidToHerIds.add(userMsg.id)
                // Her stream is told what he asked of the phone: it goes on the way it always went.
                if (streamRoute == StreamDoor.Route.ALSO_THE_PHONE) tellStreamOfCommand(query, spoken = aloud != null || context is android.app.Service)

                if (isAnsweringPendingQuestion) {
                    // Re-validate at delivery time, not just at schedule time: only
                    // complete the EXACT prompt this reply was aimed at (matched by
                    // requestId, not merely by session). If it's gone - already answered,
                    // abandoned, or superseded by a newer prompt in the meantime - there
                    // is nothing to buffer it for; just drop it.
                    val pending = pendingUserInput
                    if (pending != null && pending.requestId == pendingAtScheduleTime?.requestId) {
                        pending.deferred.complete(UserReply(query, tappedContact))
                    }
                    return@launch
                }

                // Nothing new starts until the plan that was cut off is on record: a new
                // plan would take its place and leave the record nothing to read.
                cutOff?.join()

                // Serialize query handling so contextual follow-up state cannot race.
                queryMutex.withLock {
                    processQueryLocked(userMsg, query, context, sessionId)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _agentState.value = AgentState.Error(e.localizedMessage ?: "Unknown processing error")
            }
        }
        // He wrote, gave a command or talked to her: an outing of hers waits while he does.
        hisTask(job)

        if (!isAnsweringPendingQuestion) {
            currentJob = job
        }
    }

    /**
     * Re-executes a previously failed request after the user taps Retry on its error
     * card. Mirrors processQuery's new-task path, but reuses the user message already
     * persisted for [requestId] in [sessionId] instead of inserting a duplicate bubble -
     * and always runs in the error's own session, never wherever the user is looking.
     *
     * A [requestId] that is not a user message is a plan id from a mid-plan error
     * card, so it resumes that plan. It never falls back to re-planning the session's
     * last message: the new plan would re-run steps that already happened, such as a
     * sent SMS.
     */
    override fun retryRequest(requestId: String, sessionId: String, context: Context) {
        launchRetry(sessionId) {
            val userMsg = conversationRepository.getMessages(sessionId).first().lastOrNull {
                it.id == requestId && it.sender == ChatMessage.Sender.USER
            }
            if (userMsg != null) {
                processQueryLocked(userMsg, userMsg.text, context, sessionId)
            } else {
                resumePausedPlanLocked(requestId, context, sessionId)
            }
        }
    }

    /**
     * Retry on a mid-plan error card: runs only the steps of [planId] that have not run
     * yet. Clears the card without failing the plan, which [dismissChatError] would do.
     */
    override fun resumePlan(planId: String, sessionId: String, context: Context) {
        _chatError.value = null
        launchRetry(sessionId) {
            resumePausedPlanLocked(planId, context, sessionId)
        }
    }

    private fun launchRetry(sessionId: String, body: suspend () -> Unit) {
        val waitingSession = waitingSessionId
        var cutOff: Job? = null
        if (waitingSession != null && waitingSession != sessionId) {
            abandonWaitingTask(waitingSession)
        } else {
            // A plan that was still running is stopped by the retry, and its chat says so.
            // The plan a retry resumes is paused, not running, and is left as it is.
            cutOff = cutOffTaskInFlight(why = "a retry was started", waitingForAnswer = waitingSession != null)
        }

        _activeTaskSessionId.value = sessionId

        val job = scope.launch {
            try {
                // On record before anything new starts, as for a new message.
                cutOff?.join()
                resolveStaleProposedPlan(sessionId)

                queryMutex.withLock {
                    body()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _agentState.value = AgentState.Error(e.localizedMessage ?: "Unknown processing error")
            }
        }
        hisTask(job)
        currentJob = job
    }

    /**
     * Stops the task in flight because something new takes its place: a message of his,
     * a retry. If a plan was running in it, the plan is stored as cancelled and the chat
     * it ran in gets the app's row that says it was stopped, [why], what had already run
     * and what was under way. Without that row the chat would show a plan that started
     * and nothing after it, and whether its message went out would be anyone's guess.
     *
     * Returns the coroutine that writes the row, or null when no plan was running. The
     * new task waits for it, so that the row is read off the plan before a new plan
     * takes its place.
     *
     * The plan and its chat are read here, before the job unwinds and before the new
     * task pins a session of its own: the same identity-pinning as [cancelCurrentTask].
     */
    private fun cutOffTaskInFlight(why: String, waitingForAnswer: Boolean = false): Job? {
        val jobToCancel = currentJob ?: return null
        val running = planCutOff(planManager.currentPlan.value, taskInFlight = jobToCancel.isActive)
        val taskSessionId = _activeTaskSessionId.value
        jobToCancel.cancel()
        if (running == null) return null
        return scope.launch {
            jobToCancel.join()
            // Read after the job has unwound and before the plan is redacted: the steps
            // then say what had run, and a step that was under way says so.
            val stopped = planManager.currentPlan.value
                ?.takeIf { it.planId == running.planId && it.status == PlanStatus.RUNNING }
                ?: return@launch
            planManager.cancelPlan(stopped.planId)
            putPlanOnRecord(stopped, com.opendroid.ai.core.record.PlanEntries.Ending.Stopped(waitingForAnswer = waitingForAnswer))
            savePlanRow(
                PlanRecord.stopped(stopped, ::canonicalNameOf, why = why, waitingForAnswer = waitingForAnswer),
                stopped,
                taskSessionId ?: conversationRepository.ensureCurrentSessionId()
            )
        }
    }

    private suspend fun processQueryLocked(userMsg: ChatMessage, query: String, context: Context, sessionId: String) {
                // Kept without its screenshot: only the row itself is ever stored again.
                ownerRowInHand = userMsg.copy(imageBase64 = null)
                // Each new task starts with a clean slate: a stale error card from an
                // earlier request must not outlive the request it described. A plan that
                // card had paused can no longer be resumed, so it fails.
                _chatError.value?.resumePlanId?.let { planManager.failPausedPlan(it) }
                _chatError.value = null
                // A plan of hers that was still waiting for his yes in this chat is
                // withdrawn by this message. It leaves a row, so that it does not just vanish.
                notePersonaPlanLeftAtGate(sessionId)
                _agentState.value = AgentState.Thinking(PhoneWork.REPLY_OLD_WAY)

                // 0. Check if this is a complex, multi-step query
                //    If so, skip ALL shortcuts and let the LLM planner handle it properly
                val complexity = intentClassifier.classifyComplexity(query)
                val isMultiStep = complexity != QueryComplexity.SIMPLE

                // With her on, his message is hers unless it is plainly for the phone, and it
                // is sorted here on the phone. None of the stock routing below is reached.
                val routeConfig = settingsRepository.llmConfig.first()
                if (persona.isActive(routeConfig)) {
                    routeWhilePersonaTalks(userMsg, query, context, sessionId, routeConfig, isMultiStep)
                    return
                }

                // 1. Alias resolution — bypass LLM for simple, single-action commands ONLY
                if (!isMultiStep) {
                    val lastExecuted = lastExecutedActionsBySession[sessionId]
                    val contextual = AliasResolver.resolveContextual(query, lastExecuted?.action, lastExecuted?.params)
                    if (contextual != null) {
                        executeAliasDirect(contextual, query, context, sessionId)
                        return
                    }

                    val alias = AliasResolver.resolve(query)
                    if (alias != null) {
                        executeAliasDirect(alias, query, context, sessionId)
                        return
                    }

                    // 1b. Alarm shortcut — bypass LLM for simple alarm requests ONLY
                    if (AliasResolver.isAlarmRequest(query)) {
                        val timeStr = AliasResolver.extractAlarmTime(query)
                        if (timeStr != null) {
                            val alarmHint = AliasResolver.ActionHint(
                                "SET_ALARM",
                                mapOf("time" to timeStr, "label" to "Alarm")
                            )
                            executeAliasDirect(alarmHint, query, context, sessionId)
                            return
                        }
                    }

                    // 1c. Timer shortcut — bypass LLM for simple timer requests ONLY
                    if (AliasResolver.isTimerRequest(query)) {
                        val durationSecs = AliasResolver.extractTimerDuration(query)
                        if (durationSecs != null) {
                            val timerHint = AliasResolver.ActionHint(
                                "SET_TIMER",
                                mapOf("duration" to durationSecs.toString(), "label" to "Timer")
                            )
                            executeAliasDirect(timerHint, query, context, sessionId)
                            return
                        }
                    }

                    // 1d. Read & Remember screen shortcut — bypass LLM for screen reading/saving
                    if (AliasResolver.isReadAndRememberRequest(query)) {
                        val topic = AliasResolver.extractTopicForReadAndRemember(query)
                        val readAndRememberHint = AliasResolver.ActionHint(
                            "READ_AND_REMEMBER_SCREEN",
                            mapOf("topic" to topic, "save_as" to "note")
                        )
                        executeAliasDirect(readAndRememberHint, query, context, sessionId)
                        return
                    }

                    // 1e. Recall memory shortcut — bypass LLM for querying saved notes/memory
                    if (AliasResolver.isRecallMemoryRequest(query)) {
                        val recallQuery = AliasResolver.extractRecallQuery(query)
                        val recallHint = AliasResolver.ActionHint(
                            "RECALL_MEMORY",
                            mapOf("query" to recallQuery)
                        )
                        executeAliasDirect(recallHint, query, context, sessionId)
                        return
                    }
                }

                // 2. Intent Classification. His message is shown to the main model for
                // sorting only if that model may read it; otherwise it is sorted on the phone.
                // A command whose planner the route policy refuses is not planned: she answers.
                val classifierConfig = settingsRepository.llmConfig.first()
                when (intentClassifier.sort(query, classifierConfig, persona.isActive(classifierConfig))) {
                    MessageHandling.PLAN -> generatePlan(userMsg, context, sessionId)
                    MessageHandling.TALK -> executeSimpleQuery(userMsg, sessionId, context)
                    MessageHandling.TALK_PLANNER_REFUSED ->
                        executeSimpleQuery(userMsg, sessionId, context, plannerRefused = true)
                }
    }

    /**
     * Writes the row for a plan the persona started that left the approval gate of
     * [sessionId] without his yes, now that a new message has arrived there. Without a
     * row her command would stand in the chat with nothing after it, and her next reply
     * could not know that it never ran. A plan of his own is replaced as it always was.
     *
     * The plan is still waiting: the gate shows one plan at a time and the new task
     * takes its place. The gate is taken first and the row written after, so an approval
     * that arrives in between finds nothing to run: the chat must not say "withdrawn"
     * about a plan that then goes ahead. A plan he stopped at the gate, or turned down,
     * got its row when he did that (see cancelCurrentTask and rejectProposedPlan), and
     * one his message replaced before the task took the lock got it there
     * (resolveStaleProposedPlan); this is the last place that can still find one waiting.
     */
    private suspend fun notePersonaPlanLeftAtGate(sessionId: String) {
        val proposed = _agentState.value as? AgentState.PlanProposed ?: return
        if (!isPersonaPlan(proposed.plan.planId) || _proposedPlanSessionId.value != sessionId) return
        if (!_agentState.compareAndSet(proposed, AgentState.Thinking(PhoneWork.REPLY_OLD_WAY))) return
        _proposedPlanSessionId.value = null
        savePersonaPlanLeftGateRow(
            proposed.plan, com.opendroid.ai.core.persona.PersonaActionRows.LeftGate.LEFT_WAITING, sessionId
        )
    }

    /**
     * Stores the row that says how a plan the persona started left the approval gate
     * without his yes ([how]). A plan that had not started was not run. One that was
     * shown again after the planning tool changed it has steps behind it; the row then
     * says that it stopped partway and repeats what those steps reported, because no
     * summary follows a plan that ends at the gate.
     *
     * What a step reported can be his own data. The row is marked the way a summary of
     * the same results is, so that a prompt whose host could read it gets a placeholder.
     * It is not spoken and no reply is made from it.
     */
    private suspend fun savePersonaPlanLeftGateRow(
        plan: Plan,
        how: com.opendroid.ai.core.persona.PersonaActionRows.LeftGate,
        sessionId: String
    ) {
        val reported = stepReports(plan)
        val staysPrivate = reported.isNotEmpty() && planRowStaysPrivate(
            settingsRepository.llmConfig.first(),
            holdsPersonalData = PersonalDataResults.summaryHolds(plan.steps, isSuccess = true) { step ->
                listOfNotNull(
                    actionDispatcher.canonicalActionName(step.action, step.params),
                    step.fallback.takeIf { it.isNotBlank() }
                        ?.let { actionDispatcher.canonicalActionName(it, step.params) }
                )
            }
        )
        savePersonaCommandRow(
            com.opendroid.ai.core.persona.PersonaActionRows.leftGate(
                how = how,
                ran = plan.steps.count { it.status == StepStatus.COMPLETED },
                failed = plan.steps.count { it.status == StepStatus.FAILED },
                reported = reported
            ),
            com.opendroid.ai.core.persona.PersonaPrompts.appRowBadge(
                staysPrivate, base = com.opendroid.ai.core.persona.PersonaActionRows.PLAN_BADGE
            ),
            sessionId
        )
    }

    /**
     * What becomes of his message while the persona is the one who talks.
     *
     * The stock routing sends a message to the planner as soon as a keyword stands
     * anywhere in it, and asks the main model to sort the rest. With her on that took his
     * talk away from her and showed every line he typed to the main model. Here the words
     * decide, on the phone ([IntentClassifier.shapeWhilePersonaTalks]): only a message
     * that is shaped like a command goes to a shortcut or to the planner. Everything else
     * is hers to answer, and she hands a real command on with a line of her own.
     *
     * A question about the screen goes to her with the screenshot when one was taken and
     * the model that writes her replies is given pictures. Otherwise the app's own screen
     * reader runs, as it does without her.
     */
    private suspend fun routeWhilePersonaTalks(
        userMsg: ChatMessage,
        query: String,
        context: Context,
        sessionId: String,
        config: com.opendroid.ai.data.models.LLMConfig,
        isMultiStep: Boolean
    ) {
        val lastExecuted = lastExecutedActionsBySession[sessionId]
        // Said to her by name (her name as his wake phrase): talk to her, whatever its words.
        val shape = if (userMsg.id in saidToHerIds) MessageShape.Talk else IntentClassifier.shapeWhilePersonaTalks(
            query = query,
            names = listOf(com.opendroid.ai.core.persona.PersonaPrompts.BADGE),
            multiStep = isMultiStep,
            screenshotReachesHer = userMsg.imageBase64 != null && persona.chatSeesImages(config),
            lastAction = lastExecuted?.action,
            lastParams = lastExecuted?.params
        )
        // The phone at work on a command of his is the phone's own line in the chat; her reply the old way shows nothing.
        if (shape is MessageShape.Shortcut || shape == MessageShape.Command) _agentState.value = AgentState.Thinking(PhoneWork.PLANNING_HIS)
        when (shape) {
            is MessageShape.Shortcut -> executeAliasDirect(shape.hint, query, context, sessionId)
            // A command whose planner the route policy refuses is not planned: she answers.
            MessageShape.Command -> when (IntentClassifier.handling(config, personaActive = true, isCommand = true)) {
                MessageHandling.PLAN -> generatePlan(userMsg, context, sessionId)
                else -> executeSimpleQuery(userMsg, sessionId, context, plannerRefused = true)
            }
            MessageShape.Talk, MessageShape.ScreenTalk -> executeSimpleQuery(userMsg, sessionId, context)
        }
    }

    /**
     * Execute an alias-resolved command directly, bypassing the LLM.
     * Builds a single-step Plan and runs it through the normal plan execution pipeline.
     */
    private suspend fun executeAliasDirect(
        alias: AliasResolver.ActionHint,
        originalQuery: String,
        context: Context,
        sessionId: String
    ) {
        try {
            val personaOn = persona.isActive()
            // The stock word before a shortcut. With her on nothing is said or written in her place: her stream is
            // told the phone takes his message for itself, and the shortcut's own row says what came of it.
            val speechText = fixedLines.beforeShortcut(personaOn) { humanizePreSpeech(alias.action) }
            if (speechText != null) {
                speakLine(speechText, hers = false)

                // Save agent response
                val replyMsg = ChatMessage(
                    id = UUID.randomUUID().toString(),
                    text = speechText,
                    sender = ChatMessage.Sender.AGENT,
                    modelBadge = "alias"
                )
                conversationRepository.insertMessage(sessionId, replyMsg)
                memoryManager.storeMessage(replyMsg, sessionId)
            }

            // Build a single-step plan from the alias
            val plan = buildSingleStepPlan(originalQuery, alias.action, alias.baseParams)
            // His message went to a shortcut: the row says so, whatever row follows it.
            markOwnerCommand(plan, sessionId, viaShortcut = true)

            val validated = planManager.startNewPlan(plan, context, PlanStatus.PROPOSED)
            val approval = settingsRepository.llmConfig.first().approvalSettings()
            // While she is on, a macro whose stored steps send words is put to him whatever his setting.
            if (AutoApprovalPolicy.shouldAutoApprove(approval.mode, approval.grantedActions, validated, originalQuery) &&
                !macroWordsNeedHisYes(validated.steps)
            ) {
                executePlanLoop(validated, context, sessionId, autoApproved = true)
            } else {
                proposePlan(validated, sessionId)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _agentState.value = AgentState.Error("Alias execution failed: ${e.localizedMessage}")
        }
    }

    override fun dismissChatError() {
        val dismissed = _chatError.value
        _chatError.value = null
        // Dismissing a mid-plan card gives up on the plan it paused.
        val pausedPlanId = dismissed?.resumePlanId ?: return
        scope.launch { planManager.failPausedPlan(pausedPlanId) }
    }

    /**
     * Runs what is left of [planId] after a mid-plan model failure paused it. Completed
     * steps stay completed, so nothing that already happened runs again. Does nothing
     * when the plan is no longer paused.
     */
    private suspend fun resumePausedPlanLocked(planId: String, context: Context, sessionId: String) {
        val plan = planManager.resumePausedPlan(planId)
        if (plan == null) {
            _agentState.value = AgentState.Idle
            return
        }
        // autoApproved = true: a MODIFY from here re-checks the whole remainder against
        // the allowlist, since how the plan was first approved is not known any more.
        executePlanLoop(plan, context, sessionId, autoApproved = true)
    }

    private fun publishChatError(error: ChatErrorUiState) {
        _chatError.value = error
        _agentState.value = AgentState.Error(error.title())
    }

    private suspend fun executeSimpleQuery(
        userMsg: ChatMessage,
        sessionId: String,
        context: Context? = null,
        plannerNote: String? = null,
        plannerRefused: Boolean = false,
        planBrokeOff: Boolean = false,
        seen: SeenTurn? = null
    ) {
        val runId = UUID.randomUUID().toString()
        val requestId = userMsg.id
        try {
            val chatConfig = settingsRepository.llmConfig.first()
            // With the persona on, this reply is hers: her provider, her prompt, her history.
            val personaOn = persona.isActive(chatConfig)
            // One of her: while her mind runs, what this reply would answer reaches her stream instead, and no call of hers
            // is made beside it ([besideHerStream]).
            if (personaOn && besideHerStream(userMsg, sessionId, chatConfig, plannerNote, plannerRefused, planBrokeOff, seen)) {
                heardAloud.remove(userMsg.id)
                _agentState.value = AgentState.Idle
                return
            }
            // Only one of her: a reply of hers outside her stream has her turn from before her prompt for it is
            // built until what she wrote is put away ([inHerTurn]), so no beat of her stream runs beside it. What
            // follows from it (a command line of hers, a look) is the phone's to carry out and is handed back to
            // run once her turn is given back.
            suspend fun inHerTurn(): (suspend () -> Unit)? {
            // Her turn is hers: only now is it looked at whether her mind runs after all. Plain talk of his (what
            // her stream takes while her mind runs: not a command, not a question about his screen, no picture,
            // not another voice's words) that was routed the old way because no mind of hers was held goes onto
            // her timeline instead, where her stream answers it; no reply the old way is made beside her stream.
            val aloud = heardAloud[userMsg.id]
            if (personaOn && seen == null && plannerNote == null && !plannerRefused && !planBrokeOff && userMsg.imageBase64 == null &&
                // Looked at again from inside her turn: asked here, her turn would be asked back from this very reply ([StreamDoor.routeOf]).
                aloud?.fromHim != false &&
                door.routeOf(userMsg.text, sessionId, answering = false, special = false, toHer = userMsg.id in saidToHerIds) == StreamDoor.Route.TALK
            ) {
                val unsure = when {
                    aloud == null || !aloud.talkOnly -> null
                    aloud.enrolled -> com.opendroid.ai.core.mind.HeardChunk.Unsure.LOCKED
                    else -> com.opendroid.ai.core.mind.HeardChunk.Unsure.NOT_ENROLLED
                }
                if (door.talkAfterAll(userMsg.text, said = aloud != null || userMsg.id in voiceMessageIds, unsure = unsure, nowMillis = System.currentTimeMillis())) {
                    heardAloud.remove(userMsg.id)
                    _agentState.value = AgentState.Idle
                    return null
                }
            }
            // Her call: what the phone was at before it (planning his command, taking the picture) is over, and nothing of
            // hers is shown while she writes or lets it pass.
            if (personaOn) _agentState.value = AgentState.Thinking(PhoneWork.REPLY_OLD_WAY)
            val provider = if (personaOn) persona.chatProvider(chatConfig) else llmProviderFactory.getActiveProvider()
            // On a private route the model that writes this reply may know everything the
            // phone knows about him. Where its host could read the prompt, his details stay here.
            val holdsBack = if (personaOn) chatConfig.herRouteHoldsBack() else chatConfig.mainRouteHoldsBack()
            // What had come in from outside when her prompt was built. A command she ends
            // this reply with is held against this, not against whatever arrives while she
            // writes. Read on both sides of the prompt's own read, so that a notification
            // which lands in between is in one of the two.
            val mayAct = personaOn && context != null && chatConfig.personaActionsEnabled
            val outsideBefore = if (mayAct) memoryManager.recentOutsideText() else ""
            val relevantContext = memoryManager.getRelevantContext(userMsg.text, lean = holdsBack)
            // The titles of her outings that her reply is told of are other people's words too (I3).
            val shownOutsideText = if (mayAct) outsideBefore + "\n" + memoryManager.recentOutsideText() + "\n" + ownLife.outsideText(chatConfig) else ""
            val autoModeLabel = chatConfig.approvalSettings().mode.name
            // The picture on his message, as she is given it: after the age check, or as words, or as a line.
            val sightNow = if (personaOn && seen == null) sightForReply(userMsg, chatConfig) else null
            val imageForHer = if (sightNow == null || sightNow.keepImage) userMsg.imageBase64 else null
            // How his message was heard, when he said it out loud to her: for this reply only. His
            // voice itself rides on his message as sound where her model hears.
            val aloudNow = if (personaOn) heardAloud.remove(userMsg.id) else null
            // Said out loud by a voice the phone could not be sure is his (another voice, one before
            // his is enrolled, or his while the phone was locked): talk only, and its words are outside text (I3).
            val notSurelyHis = aloudNow != null && (aloudNow.talkOnly || !aloudNow.fromHim)
            val hearsHim = aloudNow?.clipWav != null && com.opendroid.ai.core.persona.PersonaEngine.soundReachesChatModel(chatConfig)

            val storedMsgs = conversationRepository.getLastMessages(
                sessionId,
                if (personaOn) PERSONA_HISTORY_MESSAGES else 10
            ).map { msg ->
                val withImage = if (msg.id == userMsg.id) {
                    msg.copy(imageBase64 = imageForHer, audioBase64 = if (hearsHim) aloudNow?.clipWav else null)
                } else {
                    msg
                }
                if (incompleteMessageIds.contains(withImage.id) &&
                    withImage.sender == ChatMessage.Sender.AGENT
                ) {
                    // In her own history the label must not call her an assistant.
                    withImage.copy(
                        text = if (personaOn) {
                            "${com.opendroid.ai.core.persona.PersonaActionRows.CUT_OFF_LABEL} ${withImage.text}"
                        } else {
                            "[incomplete assistant reply]\n${withImage.text}"
                        }
                    )
                } else {
                    withImage
                }
            }

            val systemPrompt: String
            val lastMsgs: List<ChatMessage>
            // A picture of herself, in a reply where she is shown one. It rides on the
            // request only: lastMsgs stays what the two of them said, so her own picture
            // is never weighed as a screenshot of his screen when a command of hers starts.
            var ownPicture: com.opendroid.ai.core.persona.OwnPicture? = null
            // Her prompt for this reply once more, without that picture: for the second
            // try when her model will not take one.
            var promptWithoutPicture: (suspend () -> String)? = null
            if (personaOn) {
                // A screenshot goes only to a chat model that can read one.
                val sendImages = persona.chatSeesImages(chatConfig)
                val shaped = com.opendroid.ai.core.persona.PersonaPrompts.shapeHistory(
                    if (sendImages) storedMsgs else storedMsgs.map { it.copy(imageBase64 = null) },
                    holdBackPrivateResults = holdsBack,
                    // Every app line is given its age: it says what was true then, not now.
                    nowMillis = System.currentTimeMillis()
                )
                lastMsgs = shaped.dialogue
                // Her own earlier lines, for her voice to come back from by how she feels (kept once, while few are).
                if (personaOn) com.opendroid.ai.core.life.inner.InnerLife.current?.seedLines(
                    shaped.dialogue.filter { it.sender != ChatMessage.Sender.USER }.map { it.text }
                )
                // Whether this is her first reply is asked of the whole chat, and what he
                // is talking about of his newest message alone: neither can be read off
                // the few rows above, where a command of his is merged into his turn.
                // After a look he asked for, what rides on the turn is the frame, not a picture of her.
                ownPicture = if (seen != null) null else persona.ownPictureFor(chatConfig, storedMsgs, userMsg.text) {
                    conversationRepository.getLastMessages(
                        sessionId,
                        com.opendroid.ai.core.persona.PersonaPictureRules.CHAT_ROWS_LOOKED_BACK
                    )
                }
                // One function builds her prompt, with her picture or without, so that the
                // prompt of a second try differs in nothing but the picture.
                // How his message was heard, when he said it out loud to her: for this reply only.
                val heardLine = aloudNow?.let { com.opendroid.ai.core.life.ears.EarsPrompt.aloudLine(it, hearsIt = hearsHim) }
                if (personaOn) persona.heSaid(userMsg.text)
                suspend fun herPrompt(picture: com.opendroid.ai.core.persona.OwnPicture?) = persona.chatSystemPrompt(
                    config = chatConfig,
                    relevantContext = relevantContext,
                    deviceActivity = shaped.deviceActivity +
                        listOfNotNull(
                            heardLine,
                            sightNow?.line,
                            if (planBrokeOff) {
                                // A plan for his message had started when something broke.
                                com.opendroid.ai.core.persona.PersonaPrompts.PLAN_BROKE_OFF_LINE
                            } else {
                                com.opendroid.ai.core.persona.PersonaPrompts.plannerLine(
                                    plannerNote,
                                    plannerRefused,
                                    keptOnPhone = chatConfig.plannerWordsStayOnPhone()
                                )
                            }
                        ),
                    screenshotAttached = sendImages && imageForHer != null && userMsg.id !in hisPictures,
                    cues = persona.libraryCues(shaped.dialogue),
                    ownPicture = picture,
                    attachedLine = seen?.attachedLine ?: sightNow?.attachedLine,
                    // The turn right after a look says she has just looked, and offers no other.
                    lookLine = if (seen != null) com.opendroid.ai.core.life.eyes.HisLook.JUST_LOOKED_LINE else lookFact(chatConfig),
                    // What the phone did, from its own record: the last days, and what his message is about.
                    hisMessage = userMsg.text
                )
                promptWithoutPicture = { herPrompt(null) }
                systemPrompt = herPrompt(ownPicture)
            } else {
                // Off is stock: lines she wrote earlier in this chat are not replayed to the
                // stock assistant as if they were its own, and neither are the rows that
                // quote a command of hers or say what became of a plan she started. A no-op
                // when she was never used.
                // A result that showed him his own private data, and the screenshot the app
                // attached by itself, are not replayed to a host that could read them.
                lastMsgs = com.opendroid.ai.core.persona.PersonaPrompts.stockHistory(
                    storedMsgs.filterNot {
                        com.opendroid.ai.core.persona.PersonaActions.isCommandRow(it.modelBadge) ||
                            com.opendroid.ai.core.persona.PersonaActionRows.isPlanRow(it.modelBadge)
                    },
                    holdsBack
                )
                // The reply is told when its screenshot stayed behind, so it does not guess.
                val screenLine = if (holdsBack && userMsg.imageBase64 != null) {
                    "\n\n$STOCK_SCREENSHOT_WITHHELD_LINE"
                } else {
                    ""
                }
                systemPrompt = """
                You are OpenDroid, a friendly and helpful Android AI assistant.
                Talk like a real person — warm, casual, and natural. Avoid sounding robotic.
                Keep your answers short and to the point, but feel free to be friendly.
                
                You can control this Android device: open apps, set alarms, toggle WiFi/Bluetooth/flashlight, send messages, make calls, and more. If someone asks you to do something, just do it or let them know you can help.
                
                Never dump raw error messages or technical details. If something goes wrong, say it simply and suggest what to do next.

                Plan auto-approval mode is currently: $autoModeLabel (OFF = every plan needs manual approval, AUTO = allowlisted plans run automatically, YOLO = plans run automatically except destructive actions, which still need confirmation). You cannot change this mode; the user changes it in Settings or via the chat mode chip.
                
                Context about user and device state:
                $relevantContext
            """.trimIndent() + screenLine
            }

            // Whether this reply of hers is written with his screen in front of her. The
            // stored reply says so: what she reads off a screen is other people's text,
            // and her notebook pass has to be able to tell it from what he told her.
            val sawScreen = personaOn && persona.chatSeesImages(chatConfig) && imageForHer != null && userMsg.id !in hisPictures
            val replyId = UUID.randomUUID().toString()
            var currentReplyText = ""
            // What the bubble holds. For her that is the reply as it will stand: a command
            // line and a line she keeps to herself are never shown, not even while the
            // reply is still coming in.
            var shownText = ""
            var inserted = false
            val replyMsg = ChatMessage(
                id = replyId,
                text = currentReplyText,
                sender = ChatMessage.Sender.AGENT,
                modelBadge = if (personaOn) {
                    com.opendroid.ai.core.persona.PersonaPrompts.replyBadge(sawScreen)
                } else {
                    provider.name
                }
            )

            // Filled in by the model layer: whether the reply ended by itself or at the length limit.
            val replyOutcome = com.opendroid.ai.core.llm.ReplyOutcome()
            // Her reply is spoken while she writes it: each finished sentence of a line that
            // is plainly said-text goes to her voice at once. Never a line she keeps to
            // herself and never a command line (PersonaLiveSpeech). Read once here, as the
            // reply begins: once speech is stopped after this (he taps the bubble to talk
            // over her, Stop, the wake phrase, a new message), nothing more of it is said.
            val speechSince = if (personaOn) speechGenerationCallback?.invoke() else null
            val liveSpeech = if (personaOn) {
                com.opendroid.ai.core.persona.PersonaLiveSpeech { piece ->
                    if (!speechStoppedSince(speechSince)) {
                        _agentState.value = AgentState.Speaking(piece, hers = true)
                        speakLine(piece, hers = true, since = speechSince)
                    }
                }
            } else {
                null
            }
            try {
                val chatRequest = LLMRequest(
                    systemPrompt = systemPrompt,
                    messages = com.opendroid.ai.core.persona.PersonaPictureRules.withOwnPicture(lastMsgs, ownPicture) + seenTurnMessages(seen, chatConfig),
                    temperature = if (personaOn) com.opendroid.ai.core.persona.PersonaEngine.herTemperature() else 0.5f,
                    maxTokens = if (personaOn) com.opendroid.ai.core.persona.PersonaEngine.CHAT_MAX_TOKENS else 500,
                    responseFormat = ResponseFormat.TEXT,
                    outcome = replyOutcome,
                    // His message reaches her; whether she answers it is hers. An answer she ended with nothing in it is
                    // her letting it pass, never a reply that failed, and it is not asked again (HER_PRINCIPLES, D5).
                    silenceIsAnAnswer = personaOn
                )
                val reply = provider.streamComplete(
                    if (personaOn) persona.withChatModel(chatRequest, chatConfig) else chatRequest
                )
                // A model that will not take her picture costs her the picture, not the
                // reply: it is asked once more without one, by a prompt that claims none.
                val promptAgain = promptWithoutPicture
                val stream = if (ownPicture == null || promptAgain == null) {
                    reply
                } else {
                    persona.orWithoutPicture(chatConfig, reply) {
                        provider.streamComplete(
                            persona.withChatModel(
                                chatRequest.copy(systemPrompt = promptAgain(), messages = lastMsgs + seenTurnMessages(seen, chatConfig)),
                                chatConfig
                            )
                        )
                    }
                }
                // The call itself is what his voice or a message of his may cut, after the while a reply is given ([HerTurn.thinking]).
                persona.turn.thinking {
                stream.collect { chunk ->
                    if (chunk.isEmpty()) return@collect
                    currentReplyText += chunk
                    liveSpeech?.onStreamed(currentReplyText)
                    shownText = if (personaOn) {
                        com.opendroid.ai.core.persona.PersonaActionRows.shownSoFar(currentReplyText)
                    } else {
                        currentReplyText
                    }
                    // Nothing of hers to show yet: a reply that opens with its command line, or one that so far reads as her
                    // letting his message pass ("hush", "."): her silence shows no row under her name while she writes.
                    if (personaOn && com.opendroid.ai.core.persona.PersonaActionRows.shownWhileStreaming(currentReplyText) == null) return@collect
                    conversationRepository.insertMessage(sessionId, replyMsg.copy(text = shownText))
                    inserted = true
                }
                }
            } catch (cut: com.opendroid.ai.core.persona.HerTurn.Cut) {
                // He spoke or wrote to her while she was still writing it, and her stream takes his words first (or it
                // took too long): what she had marked as kept to herself is hers, what she had written stays in the
                // chat as a reply that was stopped, no command in it runs, and her stream is told.
                if (personaOn) persona.withoutThoughts(currentReplyText)
                val reachedHim = inserted && shownText.isNotBlank()
                if (reachedHim) {
                    conversationRepository.insertMessage(
                        sessionId,
                        replyMsg.copy(text = shownText, modelBadge = com.opendroid.ai.core.persona.PersonaPrompts.replyBadge(sawScreen, stopped = true))
                    )
                }
                persona.turn.tell(
                    System.currentTimeMillis(),
                    com.opendroid.ai.core.persona.HerTurn.cutLine(
                        "what i was writing him outside my stream", cut.why,
                        if (reachedHim) "what i had written of it stays in the chat as far as it got." else "nothing of it reached him."
                    )
                )
                _agentState.value = AgentState.Idle
                return null
            } catch (streamError: CancellationException) {
                // What she had marked as kept to herself by then is hers, stopped or not.
                if (personaOn) withContext(NonCancellable) { persona.withoutThoughts(currentReplyText) }
                // The partial keeps the same view. A command in a reply that was stopped is
                // not in the row, and it never runs: nothing below this point is reached.
                if (inserted && shownText.isNotBlank()) {
                    // This coroutine is already cancelled; without NonCancellable the
                    // suspend insert would abort immediately and the "Stopped" partial
                    // would never persist.
                    withContext(NonCancellable) {
                        conversationRepository.insertMessage(
                            sessionId,
                            replyMsg.copy(
                                text = shownText,
                                // Still recognisably hers, so her next prompt does not file
                                // her own words under what the app did.
                                modelBadge = if (personaOn) {
                                    com.opendroid.ai.core.persona.PersonaPrompts.replyBadge(sawScreen, stopped = true)
                                } else {
                                    "Stopped"
                                }
                            )
                        )
                    }
                    // What of it stands in the chat under her name, and may have been said in her voice, is told to her stream.
                    if (personaOn) persona.turn.tell(System.currentTimeMillis(), com.opendroid.ai.core.persona.HerTurn.stoppedReplyLine(shownText))
                }
                throw streamError
            } catch (streamError: LLMException) {
                if (personaOn) persona.withoutThoughts(currentReplyText)
                val partialId = if (inserted && shownText.isNotBlank()) {
                    incompleteMessageIds.add(replyId)
                    conversationRepository.insertMessage(sessionId, replyMsg.copy(text = shownText))
                    // What of it stands in the chat under her name is told to her stream, as broken off.
                    if (personaOn) persona.turn.tell(System.currentTimeMillis(), com.opendroid.ai.core.persona.HerTurn.brokenReplyLine(shownText))
                    replyId
                } else {
                    null
                }
                publishChatError(
                    ChatErrorUiState.fromException(
                        sessionId = sessionId,
                        requestId = requestId,
                        runId = runId,
                        failure = streamError,
                        partialMessageId = partialId
                    )
                )
                return null
            }

            // Reasoning that could only be told from the reply once all of it was there
            // (a reply handed on while the model wrote it) is not part of what was said.
            val wholeReply = replyOutcome.withoutReasoning ?: currentReplyText
            // The lines she marked as kept to herself go to her own store here, before
            // anything else looks at the reply: nothing below ever sees them.
            val heard = if (personaOn) persona.withoutThoughts(wholeReply) else null
            // 1.0.19: a go: line among her thoughts in a reply starts as one in a moment of hers does: he is with her, so right now.
            heard?.go?.let { go ->
                scope.launch {
                    try {
                        outings.get().go(go.words, go.parsed, System.currentTimeMillis())
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        android.util.Log.w("AgentLoop", "Her go: from a reply did not start: ${e.javaClass.simpleName}")
                    }
                }
            }
            val replyText = heard?.text ?: wholeReply
            // A last line starting with ">>" is a command of her own, not something she said.
            val ownAction = if (personaOn) {
                com.opendroid.ai.core.persona.PersonaActions.split(replyText)
            } else {
                null
            }
            val saidText = if (ownAction != null) {
                com.opendroid.ai.core.persona.PersonaPrompts.cleanReply(ownAction.text)
            } else {
                replyText
            }
            // A command line that is not the last line, or that holds nothing the app takes
            // for a command, is taken out with the rest and never runs. It is not dropped
            // without a word: each one gets a row below.
            val unrun = if (personaOn) {
                com.opendroid.ai.core.persona.PersonaActionRows.unrunCommands(replyText)
            } else {
                emptyList()
            }
            // A reply that is nothing but command lines is not an empty reply.
            val onlyCommand = saidText.isBlank() && (ownAction?.command != null || unrun.isNotEmpty())

            if (personaOn && !onlyCommand && com.opendroid.ai.core.persona.PersonaPrompts.letsItPass(saidText) &&
                (heard?.keptThoughts == true || !replyOutcome.cutOff)
            ) {
                // She said nothing to him: nothing at all, only "hush" or a full stop, or only thoughts. That is her
                // letting his message pass, a whole answer (HER_PRINCIPLES, "Nothing obliges her to answer or react"):
                // no row under her name, nothing said, no error card, nothing asked again and nothing counted.
                if (inserted) conversationRepository.deleteMessage(replyId)
                _chatError.value = null
                _agentState.value = AgentState.Idle
                // Her stream is told what of it reached him (nothing), so that it does not take her silence for a reply it never saw.
                persona.turn.tell(
                    System.currentTimeMillis(),
                    if (heard?.keptThoughts == true) com.opendroid.ai.core.persona.HerTurn.KEPT_REPLY else com.opendroid.ai.core.persona.HerTurn.LET_PASS_REPLY
                )
                // A << sleep: line among her thoughts puts her to sleep, unless the reply was cut off. Asleep, his message has
                // woken her either way.
                persona.ownTimeAfterReply(sleep = heard?.sleep?.takeUnless { replyOutcome.cutOff }, wrote = heard?.keptThoughts == true)
                return null
            }

            if (!onlyCommand && saidText.isBlank()) {
                // Nothing came that could be read: for her, the length limit was spent before a word of hers to him
                // (the service's limit, said as that); for the stock assistant, an empty answer. A row that holds only
                // spaces is taken out again: an empty bubble under her name is not a reply of hers.
                if (inserted) conversationRepository.deleteMessage(replyId)
                publishChatError(
                    ChatErrorUiState.fromException(
                        sessionId = sessionId,
                        requestId = requestId,
                        runId = runId,
                        failure = if (personaOn) {
                            com.opendroid.ai.core.llm.error.LLMErrorMapper.replyLimitReached(provider.name, "")
                        } else {
                            com.opendroid.ai.core.llm.error.LLMErrorMapper.malformed(provider.name, "")
                        }
                    )
                )
                return null
            }

            // The model ran into its length limit: what arrived is hers and is kept, and
            // the row says that it breaks off. Nothing went wrong, so no error is raised.
            val replyCutOff = personaOn && replyOutcome.cutOff
            _chatError.value = null
            if (onlyCommand) {
                // No canned line is put under her badge for a reply she did not write. The
                // app's row that keeps her command is the record of this turn.
                if (inserted) conversationRepository.deleteMessage(replyId)
            } else {
                val finalReplyMsg = replyMsg.copy(
                    text = saidText,
                    modelBadge = if (replyCutOff) {
                        com.opendroid.ai.core.persona.PersonaPrompts.replyBadge(sawScreen, stopped = true)
                    } else {
                        replyMsg.modelBadge
                    }
                )
                conversationRepository.insertMessage(sessionId, finalReplyMsg)
                memoryManager.storeMessage(finalReplyMsg, sessionId)
                // A reply of hers outside her stream (his screen, a picture of his, an answer the phone asked her for): her stream is told.
                if (personaOn) tellStreamOfHerLine(finalReplyMsg.text, about = com.opendroid.ai.core.persona.HerTurn.ABOUT_HIS_MESSAGE)
                if (personaOn) persona.herLine(finalReplyMsg.text)
                // What was not said while she wrote it: all of it when nothing was, none of
                // it when what was said does not match how the reply now begins.
                val toSay = if (liveSpeech != null) liveSpeech.rest(finalReplyMsg.text) else finalReplyMsg.text
                if (!toSay.isNullOrBlank() && !speechStoppedSince(speechSince)) {
                    _agentState.value = AgentState.Speaking(toSay, hers = personaOn)
                    speakLine(toSay, hers = personaOn, since = speechSince)
                }
            }
            if (!personaOn) return null
            // Her notebook reads what is stored by itself, by time and across chats; while her stream runs her notes come from
            // her beats, and what she did not note is gone over in her sleep: no notebook pass is started beside her stream.
            if (!mind.live) persona.onReply()
            // He wrote and she answered: a moment of her own that waited for that, or
            // her very first one, is set from here, and his message woke her if she slept.
            // A << sleep: line in a reply that was not cut off puts her to sleep.
            persona.ownTimeAfterReply(sleep = heard?.sleep?.takeUnless { replyOutcome.cutOff })
            // What she said is put away: her turn ends here. The rest is handed back to run once it is given back.
            return {
                // Her words are stored without the command. Where a command is not handed
                // on, the app says so in rows of its own and says the reason aloud after
                // her line: her line alone ("fine. doing it now") would otherwise tell him
                // that the phone did something it did not do.
                var notRunSaid: String? = null
                unrun.forEach { line ->
                    // With her own actions switched off, that is the reason, wherever the line stood.
                    val reason = if (chatConfig.personaActionsEnabled) {
                        line.reason
                    } else {
                        com.opendroid.ai.core.persona.PersonaActionRows.NotRun.ACTIONS_OFF
                    }
                    savePersonaCommandNotRun(line.command, reason, sessionId)
                    notRunSaid = com.opendroid.ai.core.persona.PersonaActionRows.notRun(reason)
                }
                val command = ownAction?.command
                // Why the command she ended on is not handed on, or null when it is. A
                // reply that broke off at the length limit may end in half a command.
                val notStarted = command?.let {
                    com.opendroid.ai.core.persona.PersonaActionRows.notStarted(
                        cutOff = replyCutOff,
                        actionsEnabled = chatConfig.personaActionsEnabled,
                        canStartHere = context != null
                    )
                }
                // A look he asked for (>> look): one frame through the camera, and her next turn sees it.
                val lookAt = if (command != null && context != null && mayAct && notStarted == null) {
                    com.opendroid.ai.core.life.eyes.HisLook.parse(command)
                } else {
                    null
                }
                if (lookAt != null && command != null && context != null) {
                    savePersonaCommandRow(
                        com.opendroid.ai.core.persona.PersonaActions.commandRecord(com.opendroid.ai.core.persona.PersonaPrompts.BADGE, command),
                        com.opendroid.ai.core.persona.PersonaActions.COMMAND_BADGE,
                        sessionId
                    )
                    if (seen != null) {
                        // One look for each message of his: the turn after a look takes no other.
                        saveAppRow(com.opendroid.ai.core.life.eyes.HisLook.notTakenRow("one look goes with each message of his, and this one had its look"), sessionId)
                        _agentState.value = AgentState.Idle
                    } else if (notSurelyHis) {
                        // A look is his act at his asking: a voice the phone could not be sure is his does not ask for one.
                        // The phone's row says why; she reads it among the app's lines of her next reply. Nothing asks her again.
                        val why = com.opendroid.ai.core.life.eyes.HisLook.NOT_HIS_ASKING
                        saveAppRow(com.opendroid.ai.core.life.eyes.HisLook.notTakenRow(why), sessionId)
                        _agentState.value = AgentState.Idle
                    } else {
                        lookForHim(lookAt, userMsg, sessionId, context)
                    }
                } else if (command != null && context != null && mayAct && notStarted == null) {
                    // The app's lines she was shown can quote other people. The rows that
                    // keep her own earlier commands are left out: repeating herself must not
                    // make her next command look borrowed.
                    val shownAppLines = com.opendroid.ai.core.persona.PersonaPrompts.shapeHistory(
                        storedMsgs.filterNot {
                            com.opendroid.ai.core.persona.PersonaActions.isHerOwnWordsRow(it.modelBadge)
                        }
                    ).deviceActivity
                    runPersonaAction(
                        command = command,
                        context = context,
                        sessionId = sessionId,
                        // Whether an image really went to her with this turn, and the text
                        // from outside that was on the phone when she wrote: both can carry
                        // words that are not hers or his.
                        screenshotAttached = lastMsgs.any { it.imageBase64 != null },
                        // Another voice that talked to her is someone else's words too (I3).
                        outsideText = (
                            shownAppLines + shownOutsideText + com.opendroid.ai.core.life.ears.EarsPrompt.anotherVoiceWords(storedMsgs) +
                                // What a describer wrote, or what a look showed, can carry other people's words too (I3),
                                // and so can words said out loud by a voice the phone could not be sure is his.
                                listOfNotNull(sightNow?.line, seen?.attachedLine, userMsg.text.takeIf { notSurelyHis })
                            ).joinToString("\n"),
                        // What was said aloud near the phone by a voice it could not be sure was his, for his lock screen.
                        heardAloud = (
                            com.opendroid.ai.core.life.ears.EarsPrompt.anotherVoiceWords(storedMsgs) + listOfNotNull(userMsg.text.takeIf { notSurelyHis })
                            ).joinToString("\n")
                    )
                } else if (command != null && notStarted != null) {
                    // She wrote a command that is not handed on: her own actions are
                    // switched off, the reply broke off, or nothing can be started from
                    // here. It is kept and said not to have run, so that it does not
                    // simply vanish.
                    savePersonaCommandNotRun(command, notStarted, sessionId)
                    notRunSaid = com.opendroid.ai.core.persona.PersonaActionRows.notRun(notStarted)
                }
                val said = notRunSaid
                if (said != null) {
                    // The app's own sentence, in the app's voice, after whatever she said.
                    if (onlyCommand) _agentState.value = AgentState.Speaking(said)
                    speakLine(said, hers = false)
                } else if (onlyCommand && command == null) {
                    // Nothing was said and nothing is being planned: the turn is over.
                    _agentState.value = AgentState.Idle
                }
            }
            }
            val afterHerTurn = if (personaOn) persona.turn.take(com.opendroid.ai.core.persona.HerTurn.Holder.REPLY) { inHerTurn() } else inHerTurn()
            afterHerTurn?.invoke()
        } catch (e: CancellationException) {
            throw e
        } catch (e: LLMException) {
            publishChatError(
                ChatErrorUiState.fromException(
                    sessionId = sessionId,
                    requestId = requestId,
                    runId = runId,
                    failure = e
                )
            )
        } catch (e: Exception) {
            _agentState.value = AgentState.Error(NetworkErrorFormatter.toUserMessage(e))
        }
    }

    /**
     * What her reply is given of the picture on [userMsg], or null when there is none. Her
     * brain sees: the age check runs on her own model first, and the picture goes as it is
     * only when no child and no teen is in it; otherwise one line says why not (§1.4). Her
     * brain does not see: a picture he sent is described by the describer where her eyes are
     * open, its words in memory only; a screenshot is read by the app's own reader, as before.
     * All of it is his act, never counted in her ledger (I10).
     */
    private suspend fun sightForReply(userMsg: ChatMessage, config: com.opendroid.ai.data.models.LLMConfig): SightForReply? {
        val his = userMsg.id in hisPictures
        return when (val sight = pictureSight(userMsg, config) ?: return null) {
            PictureSight.Shown -> SightForReply(keepImage = true, line = null, attachedLine = if (his) HIS_PICTURE_ATTACHED_LINE else null)
            is PictureSight.Described -> SightForReply(
                keepImage = false,
                line = describedLine(sight.words, sight.cutOff),
                attachedLine = "- The picture he sent does not reach me as it is: as things are set i cannot see pictures myself. The app's line about it below says what a describer, not me, wrote."
            )
            is PictureSight.Withheld -> SightForReply(keepImage = false, line = null, attachedLine = withheldLine(!his, sight.why))
            PictureSight.NotGiven -> SightForReply(keepImage = false, line = null, attachedLine = null)
        }
    }

    /**
     * What the age check and the describer made of the picture on his message ([userMsg]: a picture he sent, or the
     * picture of his screen the phone took for what he asked), before it is worded for a reply ([sightForReply]) or for
     * her stream ([streamSight]). Null where his message has no picture.
     */
    private suspend fun pictureSight(userMsg: ChatMessage, config: com.opendroid.ai.data.models.LLMConfig): PictureSight? {
        val image = userMsg.imageBase64 ?: return null
        val his = userMsg.id in hisPictures
        val herSight = sight.get()
        return try {
            if (herSight.brainSees(config)) {
                when (val seen = herSight.checked(config, image, forHim = true)) {
                    is com.opendroid.ai.core.life.eyes.HerEyes.Seen.Shown -> PictureSight.Shown
                    is com.opendroid.ai.core.life.eyes.HerEyes.Seen.Described -> {
                        val flag = com.opendroid.ai.core.life.KidGuard.flagOfPicture("", seen.ages, System.currentTimeMillis(), seen.seer)
                        PictureSight.Withheld(
                            if (flag != null) {
                                "kid: the app marks it kid (${flag.why}), so it does not show it to me"
                            } else {
                                com.opendroid.ai.core.life.KidGuard.noAges(seen.seer) + ", so the app does not show it to me"
                            }
                        )
                    }
                    is com.opendroid.ai.core.life.eyes.HerEyes.Seen.NotSeen -> PictureSight.Withheld("it did not reach me: " + seen.why.words)
                }
            } else if (his) {
                val bytes = java.util.Base64.getDecoder().decode(image)
                val seen = try {
                    herSight.see(bytes, com.opendroid.ai.core.life.eyes.Describe.Source.PHOTO, forHim = true)
                } finally {
                    bytes.fill(0)
                }
                when (seen) {
                    is com.opendroid.ai.core.life.eyes.HerEyes.Seen.Described -> {
                        val flag = com.opendroid.ai.core.life.KidGuard.flagOfPicture(seen.words, seen.ages, System.currentTimeMillis(), seen.seer)
                        when {
                            flag != null -> PictureSight.Withheld("kid: the app marks it kid (${flag.why}), so it does not show me the describer's words")
                            seen.ages !is com.opendroid.ai.core.life.KidGuard.Ages.Read ->
                                PictureSight.Withheld(com.opendroid.ai.core.life.KidGuard.noAges(seen.seer) + ", so the app does not show me its words")
                            else -> PictureSight.Described(seen.words, seen.cutOff)
                        }
                    }
                    // Not possible while her brain does not see; kept safe all the same: the picture is not shown.
                    is com.opendroid.ai.core.life.eyes.HerEyes.Seen.Shown -> PictureSight.Withheld("it could not be checked")
                    is com.opendroid.ai.core.life.eyes.HerEyes.Seen.NotSeen ->
                        // What is so, and nothing of his settings' manual: that stays on his screen.
                        PictureSight.Withheld("i cannot see it as things are set: " + seen.why.words)
                }
            } else {
                PictureSight.NotGiven
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("AgentLoop", "The picture on his message did not reach her: ${e.javaClass.simpleName}")
            PictureSight.Withheld("it did not reach me")
        }
    }

    /**
     * What he showed her, as her stream takes it while her mind runs ([StreamDoor.seen]): the lines her next beat is told
     * and the picture that rides on it, after the same age check and describer as a reply's ([pictureSight]). A question
     * about his screen with no picture of it says that none could be taken.
     */
    private suspend fun streamSight(userMsg: ChatMessage, config: com.opendroid.ai.data.models.LLMConfig): Pair<List<String>, List<String>> {
        val screen = userMsg.id !in hisPictures
        val image = userMsg.imageBase64
        return when (val sight = pictureSight(userMsg, config)) {
            null -> listOf(StreamDoor.SCREEN_NOT_TAKEN) to emptyList()
            PictureSight.Shown -> listOf(if (screen) StreamDoor.SCREEN_SHOWN else StreamDoor.PICTURE_SHOWN) to listOfNotNull(image)
            is PictureSight.Described -> listOf(StreamDoor.pictureDescribed(sight.words, sight.cutOff)) to emptyList()
            is PictureSight.Withheld -> listOf(StreamDoor.notShown(screen, sight.why)) to emptyList()
            PictureSight.NotGiven -> listOf(StreamDoor.notShown(screen, "i cannot see pictures myself with the brain he set")) to emptyList()
        }
    }

    /**
     * While her mind runs nothing of hers is asked for outside her stream (one of her, HER_PRINCIPLES): what a reply the
     * old way would have been asked for is said as what happened instead. What he showed her (a picture he sent, a
     * picture of his screen for what he asked, or the frames of a look) goes to her next beat as sight; what the planner
     * made of his message ([plannerNote], [plannerRefused], [planBrokeOff]) is the phone's own row, which her stream is
     * told as any row of the phone's. True when it was handled so; false where nothing of the kind was in it, or her
     * mind stopped meanwhile, and then the old way goes on.
     */
    private suspend fun besideHerStream(
        userMsg: ChatMessage,
        sessionId: String,
        config: com.opendroid.ai.data.models.LLMConfig,
        plannerNote: String?,
        plannerRefused: Boolean,
        planBrokeOff: Boolean,
        seen: SeenTurn?
    ): Boolean {
        if (!mind.live) return false
        val now = System.currentTimeMillis()
        val planned = plannerNote != null || plannerRefused || planBrokeOff
        val his = userMsg.id in hisPictures
        val shows = seen != null || userMsg.imageBase64 != null || (!his && ScreenContext.isAskedFor(userMsg.text))
        if (!planned && !shows) return false
        if (planned) {
            val row = StreamDoor.plannerRow(plannerNote, plannerRefused, planBrokeOff) { com.opendroid.ai.core.persona.PersonaPrompts.isAssistantProse(it) }
            val withWords = row.startsWith(StreamDoor.NO_PLAN_ROW + " ")
            saveAppRow(row, sessionId, com.opendroid.ai.core.persona.PersonaPrompts.appRowBadge(withWords && planRowStaysPrivate(config)))
        }
        if (shows) {
            val typed = if (his) userMsg.text.removeSuffix(PICTURE_MARK).takeUnless { it == PICTURE_ONLY_TEXT } else null
            val (lines, pictures) = if (seen != null) listOf(StreamDoor.LOOK_SHOWN) to seen.images else streamSight(userMsg, config)
            if (!door.seen(lines, pictures, typed, now) && !planned) return false
        }
        return true
    }

    /** Her app fact about looks he asks for, in a reply where she can use the phone; null where she cannot. */
    private suspend fun lookFact(config: com.opendroid.ai.data.models.LLMConfig): String? {
        if (!config.personaActionsEnabled) return null
        return try {
            // One place words it, for her reply here and for a try of her brain.
            hisLooks.get().replyFact(config, makesPictures = persona.makesPictures(config))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    /**
     * The request-only turn after a look: the frames she sees herself ride on it (no more than
     * her model takes, [com.opendroid.ai.core.persona.PersonaEngine.picturesHerModelTakes]),
     * and a look that brought her no picture still gets a turn that says so, so that the
     * request never ends on her own line. Nothing without a look.
     */
    private fun seenTurnMessages(seen: SeenTurn?, config: com.opendroid.ai.data.models.LLMConfig): List<ChatMessage> {
        if (seen == null) return emptyList()
        val images = seen.images.take(com.opendroid.ai.core.persona.PersonaEngine.picturesHerModelTakes(config))
        if (images.isEmpty()) {
            return listOf(
                ChatMessage(
                    id = UUID.randomUUID().toString(),
                    text = com.opendroid.ai.core.life.eyes.HisLook.TURN_WITHOUT_PICTURE,
                    sender = ChatMessage.Sender.USER
                )
            )
        }
        return listOf(
            ChatMessage(
                id = UUID.randomUUID().toString(),
                text = com.opendroid.ai.core.life.eyes.HisLook.TURN,
                sender = ChatMessage.Sender.USER,
                imageBase64 = images.first(),
                moreImagesBase64 = images.drop(1)
            )
        )
    }

    /**
     * A look he asked for, from her reply to [userMsg]: the frame is taken ([com.opendroid.ai.core.life.eyes.HisLooks]),
     * the chat keeps the camera and the time (never what was seen), and her next turn sees it.
     * Where no look can be had, the chat says why and her next turn is told, so she can say
     * what he would switch on. His act: nothing of it is counted in her ledger.
     */
    private suspend fun lookForHim(
        at: com.opendroid.ai.core.life.OutingKind.LookAt,
        userMsg: ChatMessage,
        sessionId: String,
        context: Context
    ) {
        _agentState.value = AgentState.Thinking(PhoneWork.LOOKING)
        val outcome = try {
            hisLooks.get().look(at)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("AgentLoop", "A look he asked for broke off: ${e.javaClass.simpleName}")
            null
        }
        // No picture came: the phone's row says why, and her next reply or moment reads it among the app's lines.
        // Nothing asks her a second time about it (HER_PRINCIPLES: the app never asks her again).
        val seen = when (outcome) {
            null -> {
                saveAppRow(com.opendroid.ai.core.life.eyes.HisLook.notTakenRow("the camera broke off"), sessionId)
                _agentState.value = AgentState.Idle
                return
            }
            is com.opendroid.ai.core.life.eyes.HisLooks.Outcome.NotTaken -> {
                saveAppRow(com.opendroid.ai.core.life.eyes.HisLook.notTakenRow(outcome.why.row), sessionId)
                _agentState.value = AgentState.Idle
                return
            }
            is com.opendroid.ai.core.life.eyes.HisLooks.Outcome.Took -> {
                for (frame in outcome.frames) {
                    if (frame.taken) {
                        saveAppRow(
                            com.opendroid.ai.core.life.eyes.HisLook.row(com.opendroid.ai.core.persona.PersonaPrompts.BADGE, frame.use.words, frame.atMillis),
                            sessionId
                        )
                    }
                }
                // No more pictures than her model takes in one request: a frame past that is said not to have reached her.
                val takes = com.opendroid.ai.core.persona.PersonaEngine.picturesHerModelTakes(settingsRepository.llmConfig.first())
                var shown = 0
                val results = outcome.frames.map { frame ->
                    val result = frame.result
                    if (result is com.opendroid.ai.core.life.eyes.CameraLook.Result.Shown && ++shown > takes) {
                        com.opendroid.ai.core.life.eyes.CameraLook.Result.NotSeen(com.opendroid.ai.core.life.eyes.HerEyes.Why.TOO_MANY)
                    } else {
                        result
                    }
                }
                SeenTurn(
                    images = results.mapNotNull { (it as? com.opendroid.ai.core.life.eyes.CameraLook.Result.Shown)?.jpegBase64 },
                    attachedLine = "- " + outcome.frames.zip(results).joinToString(" ") { (frame, result) ->
                        com.opendroid.ai.core.life.eyes.HisLook.sawLine(
                            frame.use.words,
                            frame.use.side == com.opendroid.ai.core.life.eyes.FoldState.Side.FRONT,
                            frame.atMillis,
                            result
                        )
                    }
                )
            }
        }
        executeSimpleQuery(userMsg.copy(imageBase64 = null), sessionId, context, seen = seen)
    }


    /**
     * A look he asked for, from a beat of her stream (`>> look`, [com.opendroid.ai.core.mind.HerMind]):
     * the same look as from a reply ([lookForHim]), through the one look path and its ages check
     * ([com.opendroid.ai.core.life.eyes.HisLooks.look]). The chat keeps her command and the camera
     * and time (never what was seen); what it came to goes back to her mind for her next beat
     * ([com.opendroid.ai.core.life.eyes.HisLook.forStream]): no turn is made here, and her model is
     * not called. His act: nothing of it is counted in her ledger.
     */
    suspend fun lookForStream(at: com.opendroid.ai.core.life.OutingKind.LookAt, command: String): com.opendroid.ai.core.life.eyes.HisLook.StreamSeen {
        val sessionId = conversationRepository.ensureCurrentSessionId()
        savePersonaCommandRow(
            com.opendroid.ai.core.persona.PersonaActions.commandRecord(com.opendroid.ai.core.persona.PersonaPrompts.BADGE, command),
            com.opendroid.ai.core.persona.PersonaActions.COMMAND_BADGE,
            sessionId
        )
        val outcome = try {
            hisLooks.get().look(at)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("AgentLoop", "A look he asked for broke off: ${e.javaClass.simpleName}")
            null
        }
        // The chat keeps the camera and the time of each picture taken, or why none was: never what was seen (I6).
        when (outcome) {
            null -> saveAppRow(com.opendroid.ai.core.life.eyes.HisLook.notTakenRow(com.opendroid.ai.core.life.eyes.HisLook.BROKE_OFF), sessionId)
            is com.opendroid.ai.core.life.eyes.HisLooks.Outcome.NotTaken ->
                saveAppRow(com.opendroid.ai.core.life.eyes.HisLook.notTakenRow(outcome.why.row), sessionId)
            is com.opendroid.ai.core.life.eyes.HisLooks.Outcome.Took -> for (frame in outcome.frames) {
                if (frame.taken) {
                    saveAppRow(
                        com.opendroid.ai.core.life.eyes.HisLook.row(com.opendroid.ai.core.persona.PersonaPrompts.BADGE, frame.use.words, frame.atMillis),
                        sessionId
                    )
                }
            }
        }
        return com.opendroid.ai.core.life.eyes.HisLook.forStream(
            outcome,
            takes = com.opendroid.ai.core.persona.PersonaEngine.picturesHerModelTakes(settingsRepository.llmConfig.first())
        )
    }

    /** A `>> look` from a beat of her stream that was not at his asking: the chat keeps her command and why no look was taken, as from a reply. */
    suspend fun lookNotTakenInStream(command: String, why: String) {
        val sessionId = conversationRepository.ensureCurrentSessionId()
        savePersonaCommandRow(
            com.opendroid.ai.core.persona.PersonaActions.commandRecord(com.opendroid.ai.core.persona.PersonaPrompts.BADGE, command),
            com.opendroid.ai.core.persona.PersonaActions.COMMAND_BADGE,
            sessionId
        )
        saveAppRow(com.opendroid.ai.core.life.eyes.HisLook.notTakenRow(why), sessionId)
    }

    /**
     * Keeps a command of hers that was not handed on to the planner at all, and says
     * why: first the row with the command word for word, then the reason in the app's
     * plain words. Neither row is spoken and no reply is made from them.
     */
    private suspend fun savePersonaCommandNotRun(
        command: String,
        reason: com.opendroid.ai.core.persona.PersonaActionRows.NotRun,
        sessionId: String
    ) {
        savePersonaCommandRow(
            com.opendroid.ai.core.persona.PersonaActions.commandRecord(
                com.opendroid.ai.core.persona.PersonaPrompts.BADGE, command
            ),
            com.opendroid.ai.core.persona.PersonaActions.COMMAND_BADGE,
            sessionId
        )
        saveAppRow(
            com.opendroid.ai.core.persona.PersonaActionRows.notRun(reason),
            sessionId
        )
    }

    private suspend fun generatePlan(userMsg: ChatMessage, context: Context, sessionId: String) {
        // Set once a plan is on its way to run. What goes wrong after that is no longer
        // the planner's doing, and steps may already have run.
        var planStarted = false
        try {
            val provider = llmProviderFactory.getActiveProvider()
            val config = settingsRepository.llmConfig.first()
            val holdsBack = config.mainRouteHoldsBack()
            val relevantContext = memoryManager.getRelevantContext(userMsg.text, lean = holdsBack)
            // Without the screenshot the app attached by itself, where the planner's host
            // could read it.
            val planMsg = userMsg.forPlanner(config)
            val isOnDevice = ProviderCatalog.isOnDevice(provider.name)

            val maxTokensForPlan = if (isOnDevice) {
                PromptBudget.planOutputTokens(
                    OnDeviceModelRegistry.contextWindowFor(config.selectedModelFor(provider.name))
                )
            } else {
                1500
            }
            val plan = if (config.multiAgentModeEnabled && !isOnDevice) {
                kotlinx.coroutines.coroutineScope {
                    val plannerDeferred = async(Dispatchers.Default) {
                        provider.complete(
                            buildPlanningRequest(
                                userMsg = planMsg,
                                relevantContext = relevantContext,
                                isOnDevice = isOnDevice,
                                temperature = 0.2f,
                                maxTokens = 1500
                            )
                        )
                    }

                    val criticDeferred = async(Dispatchers.Default) {
                        provider.complete(
                            LLMRequest(
                                systemPrompt = PlanningPrompts.CRITIC_SYSTEM_PROMPT,
                                messages = listOf(planMsg),
                                temperature = 0.2f,
                                maxTokens = 1000,
                                responseFormat = ResponseFormat.TEXT
                            )
                        )
                    }

                    val plannerResponse = plannerDeferred.await()
                    val criticResponse = criticDeferred.await()

                    reportLocalPlanningLatency(plannerResponse)
                    reportLocalPlanningLatency(criticResponse)

                    val mergePrompt = """
                        ${PlanningPrompts.MERGE_SYSTEM_PROMPT}
                        
                        User Goal: ${userMsg.text}
                        Initial Plan: ${plannerResponse.content}
                        Critic Safety & Edge Case Report: ${criticResponse.content}
                    """.trimIndent()

                    val mergeResponse = provider.complete(
                        LLMRequest(
                            systemPrompt = mergePrompt,
                            messages = listOf(
                                ChatMessage(
                                    id = UUID.randomUUID().toString(),
                                    text = "Merge the plan and critique into the final JSON plan.",
                                    sender = ChatMessage.Sender.USER,
                                    imageBase64 = planMsg.imageBase64
                                )
                            ),
                            temperature = 0.1f,
                            maxTokens = 1500,
                            responseFormat = ResponseFormat.JSON
                        )
                    )
                    reportLocalPlanningLatency(mergeResponse)

                    parsePlanFromLlmResponse(mergeResponse.content, userMsg.text)
                }
            } else {
                val response = provider.complete(
                    buildPlanningRequest(
                        userMsg = planMsg,
                        relevantContext = relevantContext,
                        isOnDevice = isOnDevice,
                        temperature = 0.1f,
                        maxTokens = maxTokensForPlan
                    )
                )
                reportLocalPlanningLatency(response)
                parsePlanFromLlmResponse(response.content, userMsg.text)
            }

            // With the persona on, a plan that only talks is not a plan: the words belong to
            // her chat reply, which has the conversation in front of it and her voice. This
            // also keeps the planner's prose out of the chat and skips an approval prompt
            // for what is only an answer. A plan with any real action is left exactly as is.
            if (persona.isActive(config) && isTalkOnlyPlan(plan)) {
                // The planner uses a talk step to say why it cannot act (no internet, say).
                // She gets that as a line from the app, so the reason is not lost. With no
                // words in the step she is still told that the app did nothing.
                executeSimpleQuery(
                    userMsg, sessionId, context, plannerNote = talkOnlyText(plan) ?: PLANNER_TALK_ONLY_NOTE
                )
                return
            }

            // His message has become a real plan: the row says so, whatever row follows
            // it. A message that held a secret keeps only a marker from here on. With the
            // persona off a plan can still be nothing but an answer in words; that was
            // talk with the stock assistant and is not marked as a command.
            if (!isTalkOnlyPlan(plan)) markOwnerCommand(plan, sessionId)

            // The validated copy is what runs, so it is what gets approved and shown:
            // validation can add steps the model's own goal and count don't mention.
            val proposed = planManager.startNewPlan(plan, context, PlanStatus.PROPOSED)
            // With her on, every word it sends is his or hers, and nothing goes to a machine
            // that only sends. A message of his that held a secret is not shown to her.
            val validated = withOwnWords(
                proposed,
                PlanWordsPass.Origin(
                    com.opendroid.ai.core.persona.HerWords.From.HIM,
                    words = userMsg.text,
                    shown = if (PlanRecord.takesASecret(proposed)) com.opendroid.ai.core.persona.PersonaPrompts.SECRET_MARKER else userMsg.text
                ),
                context,
                sessionId,
                hers = false
            )
            if (validated == null) {
                // Nothing of it was left to run. The phone's row says why, and her stream was told when it was written; she
                // is not asked about it again (HER_PRINCIPLES: the app never asks her again), on either path.
                _agentState.value = AgentState.Idle
                return
            }
            // Re-read after LLM work: user may have flipped mode or revoked grants
            // while planning was in flight; stale pre-LLM config must not auto-run.
            val liveConfig = settingsRepository.llmConfig.first()
            val approval = liveConfig.approvalSettings()
            // While she is on, a macro whose stored steps send words is put to him on the card
            // whatever his setting: those words were saved earlier, and he sees them first.
            if (AutoApprovalPolicy.shouldAutoApprove(approval.mode, approval.grantedActions, validated, userMsg.text) &&
                !macroWordsNeedHisYes(validated.steps)
            ) {
                recordAutoApprovedTrace(validated, approval.mode, sessionId)
                planStarted = true
                executePlanLoop(validated, context, sessionId, autoApproved = true)
            } else {
                proposePlan(validated, sessionId)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: LLMException) {
            publishChatError(
                ChatErrorUiState.fromException(
                    sessionId = sessionId,
                    requestId = userMsg.id,
                    runId = UUID.randomUUID().toString(),
                    failure = e
                )
            )
        } catch (e: Exception) {
            // A question from the planner, or an answer that is no plan, is not lost: her
            // reply is told that the app did not act, and why. A plan that broke off
            // after it had started is another matter: steps may have run, so her reply is
            // told that, and never that nothing was done.
            fallbackOrError(
                userMsg,
                context,
                e,
                sessionId,
                plannerNote = if (planStarted) null else plannerNoteFor(e),
                planBrokeOff = planStarted
            )
        }
    }

    /**
     * Gives her the moment of her own that the scheduled work woke the phone for, and
     * puts what she marked for others where it belongs. Her thoughts, her notes and the
     * time of her next moment are put away by the persona itself and never pass through
     * here. Returns the line she wrote to him, for the notification, or null.
     *
     *  - A line to him is stored as a chat message of hers. It is never spoken here.
     *  - A command of hers is run like one from any reply, under her rein, as long as a
     *    [context] to run it in is given. On PersonaRein.ASK its plan waits in the chat
     *    for his yes, with a notification that says only that a command from her waits for his yes;
     *    while one waits, nothing else she starts is run. A command line that is not
     *    carried out is kept in the chat with the reason. What is known of her command
     *    lines is kept for the notification about her line ([ownTimeCommandMark]).
     *
     * While something of the owner's is going on the moment is put off by a few
     * minutes: neither dropped nor counted.
     */
    suspend fun personaOwnTime(context: Context? = null, nowMillis: Long = System.currentTimeMillis()): String? {
        // Settled from settings first: with her or her own time off, this background
        // work reads nothing and creates nothing.
        val ownTimeConfig = settingsRepository.llmConfig.first()
        if (!persona.ownTimeIsOn(ownTimeConfig)) return null
        // Only one of her: a moment the old way has her turn from BEFORE it is looked at whether her mind
        // runs until what she wrote in it is put away ([theOldWay] runs in it). A mind of hers that starts
        // meanwhile starts no beat until then, and is told what she did in the moment.
        suspend fun theOldWay(): String? {
        // While her mind runs, her own time is her stream's NEAR and ALONE beats: no moment of a
        // second stream is had beside it (one mind, I14). This path is her own time's backstop only.
        if (mind.live) return null
        // While an outing of hers runs, a moment that comes due waits: her coming back brings the next one.
        if (persona.ownLifeIsOn(ownTimeConfig) && outings.get().running) {
            persona.putOffOwnTime(nowMillis)
            return null
        }
        // A plan of her own that waits for his yes does not keep her from her next moment:
        // he is away, the card waits, and her own time is not held up by it. Anything of
        // his that is going on does.
        val ownPlanWaits = ownTimePlanAwaitsYes()
        // A task of his holds the query lock from start to end, also while her reply is
        // said sentence by sentence and the state reads Speaking or Idle in between.
        if ((!isFreeForCheckIn() || queryMutex.isLocked) && !ownPlanWaits) {
            persona.putOffOwnTime(nowMillis)
            return null
        }
        val sessionId = conversationRepository.ensureCurrentSessionId()
        val recent = conversationRepository.getLastMessages(sessionId, PERSONA_HISTORY_MESSAGES)
        // Why a command of hers would not be handed on from here, or null when it would.
        // Her rein is asked once a plan is made from the command, as for a reply.
        val notStarted = com.opendroid.ai.core.persona.PersonaActionRows.notStartedInOwnTime(
            actionsEnabled = ownTimeConfig.personaActionsEnabled,
            canStartHere = context != null
        )
        val mayAct = context != null && notStarted == null
        // What had come in from outside when her prompt was built, as for a chat reply: a
        // command she writes is held against it.
        var shownOutsideText = ""
        // The headlines her moment is shown are other people's words too.
        var glanced: List<com.opendroid.ai.core.life.reading.Glance.Headline> = emptyList()
        val moment = persona.ownMoment(
            relevantContext = {
                val outsideBefore = if (mayAct) memoryManager.recentOutsideText() else ""
                val shown = memoryManager.getRelevantContext(
                    "",
                    lean = settingsRepository.llmConfig.first().herRouteHoldsBack()
                )
                if (mayAct) shownOutsideText = outsideBefore + "\n" + memoryManager.recentOutsideText()
                shown
            },
            recentMessages = recent,
            nowMillis = nowMillis,
            ownPlanWaits = ownPlanWaits,
            glance = { outings.get().glance(ownTimeConfig, nowMillis).also { glanced = it } },
            // A go: line of hers goes to the host of her outings: it runs in her own space, and
            // nothing of it is planned, approved or run on his phone.
            goes = { go -> outings.get().go(go.words, go.parsed, nowMillis) }
        ) ?: return null
        if (mayAct && glanced.isNotEmpty()) {
            shownOutsideText += "\n" + com.opendroid.ai.core.life.reading.Glance.outsideText(glanced)
        }
        // So are the titles of her last outings, which a moment after one is told of (I3).
        if (mayAct) shownOutsideText += "\n" + ownLife.outsideText(ownTimeConfig, nowMillis)
        // And another voice that talked to her near the phone (I3).
        if (mayAct) shownOutsideText += "\n" + com.opendroid.ai.core.life.ears.EarsPrompt.anotherVoiceWords(recent).joinToString("\n")
        if (moment.said.isNotBlank()) {
            val message = ChatMessage(
                id = UUID.randomUUID().toString(),
                text = moment.said,
                sender = ChatMessage.Sender.AGENT,
                // Stamped with the time her moment began. She wrote the line from what was
                // in the chat then, so it stands before a message of his that came in while
                // she wrote: never between his message and her answer to it, and never as
                // if it answered him.
                timestamp = nowMillis,
                modelBadge = com.opendroid.ai.core.persona.PersonaPrompts.BADGE
            )
            conversationRepository.insertMessage(sessionId, message)
            memoryManager.storeMessage(message, sessionId)
        }
        // Nothing she tried to start vanishes: each command line that is not carried out
        // is kept with the reason, in rows of the app's that are not spoken.
        moment.unrun.forEach { line ->
            val reason = if (ownTimeConfig.personaActionsEnabled) {
                line.reason
            } else {
                com.opendroid.ai.core.persona.PersonaActionRows.NotRun.ACTIONS_OFF
            }
            savePersonaCommandNotRun(line.command, reason, sessionId)
        }
        val command = moment.command
        // What the notification about her line says of the command lines she wrote with
        // it. Set before a command starts: the task that runs it corrects this when
        // nothing came of it.
        ownTimeCommandNote = when {
            command != null && mayAct -> com.opendroid.ai.core.persona.PersonaActionRows.CommandNote.HANDED_ON
            command != null || moment.unrun.isNotEmpty() ->
                com.opendroid.ai.core.persona.PersonaActionRows.CommandNote.NOT_RUN
            else -> null
        }
        if (command != null && context != null && mayAct) {
            val shownAppLines = com.opendroid.ai.core.persona.PersonaPrompts.shapeHistory(
                recent.filterNot { com.opendroid.ai.core.persona.PersonaActions.isHerOwnWordsRow(it.modelBadge) }
            ).deviceActivity
            startCheckInAction(
                command = command,
                context = context,
                sessionId = sessionId,
                outsideText = (shownAppLines + shownOutsideText).joinToString("\n"),
                heardAloud = com.opendroid.ai.core.life.ears.EarsPrompt.anotherVoiceWords(recent).joinToString("\n")
            )
        } else if (command != null && notStarted != null) {
            savePersonaCommandNotRun(command, notStarted, sessionId)
        }
        return moment.said.takeIf { it.isNotBlank() }
        }
        return try {
            persona.turn.take(com.opendroid.ai.core.persona.HerTurn.Holder.MOMENT) { theOldWay() }
        } catch (cut: com.opendroid.ai.core.persona.HerTurn.Cut) {
            null
        }
    }

    /**
     * Sets the alarm for her next moment from what is stored. The service calls it when
     * it starts and when her settings change, and the scheduled work once a moment is
     * over. Whether he has talked to her yet, which decides when her very first moment
     * comes, is asked of the chat here.
     */
    suspend fun armOwnTime() {
        persona.armOwnTime {
            // Only looked at: no chat is made for the sake of the question.
            val sessionId = conversationRepository.currentSessionId.first() ?: return@armOwnTime false
            conversationRepository.getLastMessages(sessionId, PERSONA_HISTORY_MESSAGES)
                .any { it.sender == ChatMessage.Sender.USER }
        }
    }

    /**
     * Her one line to him from an outing of hers (`say:`), stored as a line of hers in the
     * chat, stamped [atMillis]. It is never spoken, and like the rest of an outing it is
     * not put into memory as something learned: only the row in the chat. The service shows
     * the notification about it.
     */
    suspend fun personaOutingSaid(line: String, atMillis: Long) {
        if (line.isBlank()) return
        val sessionId = conversationRepository.ensureCurrentSessionId()
        val message = ChatMessage(
            id = UUID.randomUUID().toString(),
            text = line,
            sender = ChatMessage.Sender.AGENT,
            timestamp = atMillis,
            modelBadge = com.opendroid.ai.core.persona.PersonaPrompts.BADGE
        )
        conversationRepository.insertMessage(sessionId, message)
        // Her stream is told the one line she wrote him from out there, in her own words.
        persona.outingSaid(line, atMillis)
    }

    /**
     * He unlocked the phone. After a long while without a message of his, her next moment
     * may come sooner ([com.opendroid.ai.core.persona.PersonaEngine.ownTimeOnUnlock]).
     * When he last wrote is asked of the chat here, by its time only.
     */
    suspend fun personaPhoneUnlocked(nowMillis: Long = System.currentTimeMillis()) {
        if (!persona.ownTimeIsOn(settingsRepository.llmConfig.first())) return
        // While her mind runs she hears of his unlock as an event of her body's (a touch of his): no moment is moved.
        if (mind.live) return
        // Only looked at: no chat is made for the sake of the question.
        val sessionId = conversationRepository.currentSessionId.first() ?: return
        val heLastWroteAt = conversationRepository.getLastMessages(sessionId, PERSONA_HISTORY_MESSAGES)
            .lastOrNull { it.sender == ChatMessage.Sender.USER }?.timestamp
        persona.ownTimeOnUnlock(heLastWroteAt, nowMillis)
    }

    /**
     * True when nothing of the owner's is going on that a moment of her own would cut
     * across: no task thinking or running, no plan waiting for approval, no question
     * waiting for his answer, no open microphone. A line that is still being read out
     * and an error card he has not dismissed do not keep her from having it.
     */
    private fun isFreeForCheckIn(): Boolean {
        val state = _agentState.value
        val busy = state is AgentState.Thinking || state is AgentState.ExecutingPlan ||
            state is AgentState.PlanProposed || state is AgentState.Listening
        return !busy && !isWaitingForUserInput
    }

    // The command she wrote in her latest moment of her own, for as long as it runs.
    @Volatile private var checkInAction: Job? = null

    // True while that command is being planned and run by itself. Nobody asked for it
    // and he may be asleep next to the phone, so nothing of it is read aloud meanwhile.
    @Volatile private var ownTimeActionRunning = false

    // What is known of the command lines of her latest moment of her own: null when she
    // wrote none in it.
    @Volatile private var ownTimeCommandNote: com.opendroid.ai.core.persona.PersonaActionRows.CommandNote? = null

    /**
     * The phone's own line after hers in the notification about her latest moment
     * of her own, when she wrote a command for the phone with it: that there was one,
     * or, where nothing was run, that. Null when she wrote none. Her line may speak of
     * the command as done, and the notification is all he sees without opening the chat.
     * Asked once the command has run its course ([awaitCheckInAction]).
     */
    fun ownTimeCommandMark(): String? = ownTimeCommandNote?.mark

    // The plans made so far from commands she wrote in moments of her own.
    private fun ownTimePlansSoFar(): Set<String> = synchronized(ownTimePlanIds) { ownTimePlanIds.toSet() }

    /** True while something she started in a moment of her own runs by itself: nothing is to be spoken then. */
    val quietForOwnTime: Boolean get() = ownTimeActionRunning

    // Ids of the plans made from a command she wrote in a moment of her own.
    private val ownTimePlanIds: MutableSet<String> = recentPlanIds()

    /** True when [planId] is a plan she started in a moment of her own, with the owner away. */
    fun isOwnTimePlan(planId: String): Boolean = ownTimePlanIds.contains(planId)

    // Ids of the plans of hers shown to him because they repeat words heard behind his lock screen (PersonaActions.decideStart).
    private val behindLockPlanIds: MutableSet<String> = recentPlanIds()

    /**
     * True when [planId] waits for his yes on his unlocked screen only: a plan from a moment of her own ([isOwnTimePlan]), or
     * one that repeats words heard behind his lock screen. Neither is read aloud into the room: whoever holds the locked
     * phone hears nothing of it; the card waits in the chat and a notification says only that a command from her waits.
     */
    fun waitsForHisScreen(planId: String): Boolean = isOwnTimePlan(planId) || behindLockPlanIds.contains(planId)

    /** True while a plan she started in a moment of her own waits for the owner's yes. */
    fun ownTimePlanAwaitsYes(): Boolean = ownTimePlanWaiting() != null

    /** The plan she started in a moment of her own that waits for the owner's yes, if one does. */
    fun ownTimePlanWaiting(): String? =
        (_agentState.value as? AgentState.PlanProposed)?.plan?.planId?.takeIf { isOwnTimePlan(it) }

    // The plans of hers from a moment of her own that he was told of once, by the notification that one waits: read by the
    // service, when the plan comes up, and by the work of her moment, after it. Each is told once ([announceOwnTimePlanOnce]).
    private val ownTimePlansAnnounced: MutableSet<String> = recentPlanIds()

    /** True the first time only for [planId]: the notification that a plan of hers waits is posted once for each plan. */
    fun announceOwnTimePlanOnce(planId: String): Boolean =
        com.opendroid.ai.core.service.CheckInNotification.shouldAnnounce(planId, ownTimePlansAnnounced)

    /** True while she is asleep: nothing comes from her then, not even the note that a plan of hers waits. */
    suspend fun personaAsleep(): Boolean = persona.isAsleepNow()

    /**
     * Waits until the command she wrote in her latest moment of her own has run its course,
     * for [timeoutMillis] at most. The command is started and left to run by itself, so
     * the scheduled work that woke her would otherwise return at once, and
     * with it everything the system granted that work: on a dozing phone the planner
     * call and the plan's steps would be cut short or left for the next time the phone
     * is picked up. The command is never stopped from here. One that is still going when
     * the time is up (it may be waiting for his answer) simply goes on.
     */
    suspend fun awaitCheckInAction(timeoutMillis: Long) {
        waitWithoutCancelling(checkInAction, timeoutMillis)
    }

    /**
     * A command of hers from her stream (`>>`, [com.opendroid.ai.core.mind.MindAct.Command]): as
     * a command of hers from a moment of her own, through the planner, her rein and his approval
     * wall, unchanged ([startCheckInAction]); [own] says her beat was one of her own time (nobody
     * there: nothing of it is read aloud). It is held against the outside text she had in front
     * of her (I3): the app's lines, notifications, her outings' titles, another voice's words
     * given to her stream, and [heardUnsure], the words she was given of a voice the phone could
     * not be sure was his (his voice not enrolled, or the phone locked). What came of it goes back
     * onto her timeline ([com.opendroid.ai.core.mind.ActResult]), so that she knows. With his
     * switch off nothing is run, and the chat and she are told ([StreamDoor.herCommand]); otherwise
     * it runs as it comes, beside a command of his or not.
     */
    suspend fun personaStreamCommand(
        command: String,
        context: Context,
        own: Boolean,
        heardUnsure: List<String> = emptyList(),
        nowMillis: Long = System.currentTimeMillis()
    ) {
        val config = settingsRepository.llmConfig.first()
        val sessionId = conversationRepository.ensureCurrentSessionId()
        door.herCommand(
            command = command,
            heardUnsure = heardUnsure,
            nowMillis = nowMillis,
            actionsOn = config.personaActionsEnabled,
            notRun = { reason -> savePersonaCommandNotRun(command, reason, sessionId) },
            outsideOfTheApp = {
                val recent = conversationRepository.getLastMessages(sessionId, PERSONA_HISTORY_MESSAGES)
                val shownAppLines = com.opendroid.ai.core.persona.PersonaPrompts.shapeHistory(
                    recent.filterNot { com.opendroid.ai.core.persona.PersonaActions.isHerOwnWordsRow(it.modelBadge) }
                ).deviceActivity
                shownAppLines + memoryManager.recentOutsideText() + ownLife.outsideText(config, nowMillis) +
                    com.opendroid.ai.core.life.ears.EarsPrompt.anotherVoiceWords(recent) +
                    // The headlines her stream was shown are other people's words too (I3).
                    com.opendroid.ai.core.life.reading.Glance.outsideText(streamGlances.shown(nowMillis))
            },
            // Her stream has no replies and no moments: the record names it a command in a beat of her stream.
            start = { outside, ended ->
                startCheckInAction(command, context, sessionId, outside, inOwnTime = own, ended = ended, starter = com.opendroid.ai.core.record.Starter.HER_BEAT,
                    // What was said aloud near the phone by a voice it could not be sure was his, for his lock screen (decideStart).
                    heardAloud = door.outsideFor(nowMillis, heardUnsure).joinToString("\n"))
            }
        )
    }

    /** The glances at her feeds her stream was shown, for its own time and for a command of hers held against them. */
    private val streamGlances = com.opendroid.ai.core.life.reading.StreamGlances()

    /**
     * The glance at her feeds for the tail of a beat of her own time in her stream, as a moment of
     * hers had one: fetched at most once an hour ([com.opendroid.ai.core.life.reading.StreamGlances.EVERY_MILLIS]) through the host of
     * her outings (no model call; empty while her own life or her reading is off), the same
     * headlines in between, so that they are told to her once. They are kept as outside text for a
     * command of hers from her stream ([personaStreamCommand]), as long as her outings' titles are.
     */
    suspend fun streamGlance(nowMillis: Long = System.currentTimeMillis()): List<com.opendroid.ai.core.life.reading.Glance.Headline> =
        streamGlances.glance(nowMillis) { outings.get().glance(settingsRepository.llmConfig.first(), nowMillis) }

    /** A command line of hers from her stream that is not carried out, with why: kept as a row of the app's that is not spoken. */
    suspend fun personaStreamNotRun(command: String, reason: com.opendroid.ai.core.persona.PersonaActionRows.NotRun) {
        savePersonaCommandNotRun(command, reason, conversationRepository.ensureCurrentSessionId())
    }

    /** True while a plan of hers waits in the chat for his yes: nothing else she starts is carried out until he answers it. */
    fun herPlanAwaitsYes(): Boolean =
        (_agentState.value as? AgentState.PlanProposed)?.let { isPersonaPlan(it.plan.planId) || isOwnTimePlan(it.plan.planId) } == true

    /**
     * Runs the command she wrote in a moment of her own as a task of its own: under the
     * query lock and as the current job, so that Stop reaches it and a message of his
     * takes its place as it would any other task's. From there it is a command of hers
     * like one from a reply. If something else has started in the meantime it is not
     * run, and the chat says so.
     */
    private fun startCheckInAction(
        command: String,
        context: Context,
        sessionId: String,
        outsideText: String,
        // A command from a moment or a beat of her own time, with nobody there: nothing of it is read aloud.
        inOwnTime: Boolean = true,
        // Told what came of it, once it is over.
        ended: ((String) -> Unit)? = null,
        // Who the record names as its starter; null: a moment of her own, or a reply, as [inOwnTime] says.
        starter: com.opendroid.ai.core.record.Starter? = null,
        // What was said aloud near the phone by a voice it could not be sure was his ([runPersonaAction]).
        heardAloud: String = ""
    ) {
        val who = com.opendroid.ai.core.persona.PersonaPrompts.BADGE
        val notRun = "A command from $who, not run (something else had started first): $command"
        // A command from a beat of her stream is never refused (HER_PRINCIPLES: no window in which her commands are refused).
        val fromHerStream = starter == com.opendroid.ai.core.record.Starter.HER_BEAT
        // Her own call: the planner and the re-evaluations are
        // counted in the ledger of her own calls (they run in this job), and the log gets
        // her command with what came of it and how many calls it took.
        val calls = java.util.concurrent.atomic.AtomicInteger()
        // Each call is counted for the log and goes on to the ledger whole, the host's cache count included.
        val own = com.opendroid.ai.core.life.OwnCall(com.opendroid.ai.core.life.OwnPurpose.OWN_COMMAND, com.opendroid.ai.core.life.CountedSink(ownLedger, calls))
        var outcome = "not run: something else had started first"
        val job = scope.launch(own) {
            try {
                // Hers waits only where the phone's one set of hands, or its one card, is taken: she is told once what for.
                var told = false
                var again = true
                while (again) {
                    again = false
                    if (fromHerStream) told = awaitHandsForHer(command, told)
                    queryMutex.withLock {
                    // A plan of his came onto his screen, or a question of the phone's, while hers waited for the hands: it waits on.
                    if (fromHerStream && StreamDoor.handsBusy(_agentState.value, isWaitingForUserInput, handsTaken = false) != null) {
                        again = true
                        return@withLock
                    }
                    if (!fromHerStream && !isFreeForCheckIn()) {
                        savePersonaCommandRow(
                            notRun,
                            com.opendroid.ai.core.persona.PersonaActions.COMMAND_BADGE,
                            sessionId
                        )
                        ownTimeCommandNote = com.opendroid.ai.core.persona.PersonaActionRows.CommandNote.NOT_RUN
                        return@withLock
                    }
                    _activeTaskSessionId.value = sessionId
                    _agentState.value = AgentState.Thinking(PhoneWork.PLANNING_HERS)
                    if (inOwnTime) ownTimeActionRunning = true
                    val plansBefore = ownTimePlansSoFar()
                    val herPlansBefore = synchronized(personaPlanIds) { personaPlanIds.toSet() }
                    val rowsToldBefore = appRowsTold.get()
                    personaCommandKept = false
                    try {
                        runPersonaAction(
                            command = command,
                            context = context,
                            sessionId = sessionId,
                            // No image is ever sent with a moment of her own, nor with a beat of her stream.
                            screenshotAttached = false,
                            outsideText = outsideText,
                            inOwnTime = inOwnTime,
                            starter = starter,
                            heardAloud = heardAloud
                        )
                    } finally {
                        if (inOwnTime) ownTimeActionRunning = false
                    }
                    // No plan was made from it, so nothing ran: the rows in the chat say why.
                    val madeOne = if (inOwnTime) ownTimePlansSoFar() != plansBefore else synchronized(personaPlanIds) { personaPlanIds.any { it !in herPlansBefore } }
                    if (!madeOne) {
                        ownTimeCommandNote = com.opendroid.ai.core.persona.PersonaActionRows.CommandNote.NOT_RUN
                        // Her stream is told why it was kept, or, where no row of the phone's about it reached her stream,
                        // no pointer to a chat she cannot read; the log of what she did keeps "no plan was made" for both.
                        outcome = when {
                            personaCommandKept -> STREAM_KEPT
                            appRowsTold.get() == rowsToldBefore -> STREAM_NOTHING_TOLD
                            else -> "no plan was made"
                        }
                    } else {
                        outcome = "a plan was made"
                    }
                    // Nothing came of it, or nothing was read out that could report that it
                    // has finished: either way the loop is free again.
                    val after = _agentState.value
                    if (after is AgentState.Thinking || after is AgentState.Speaking) {
                        _agentState.value = AgentState.Idle
                    }
                }
                }
            } catch (e: CancellationException) {
                outcome = "stopped"
                throw e
            } catch (e: Exception) {
                outcome = "failed"
                _agentState.value = AgentState.Error(e.localizedMessage ?: "Unknown processing error")
            }
        }
        // Her own command and what came of it go into the log of what she did, with counts.
        job.invokeOnCompletion { herLog.command(command, loggedOutcome(outcome), calls.get()) }
        // ...and, for a command from her stream, onto her timeline.
        ended?.let { tell -> job.invokeOnCompletion { tell(outcome) } }
        // A task of his that has just started keeps its place as the current job. A command from her stream is never the
        // current job: his next message cuts off only a task of his, never hers. His Stop reaches it ([cancelCurrentTask]).
        if (fromHerStream) {
            herStreamCommands += job
            job.invokeOnCompletion { herStreamCommands -= job }
        } else if (currentJob?.isActive != true) {
            currentJob = job
        }
        // Whoever woke the phone for her moment can wait for the command through this.
        checkInAction = job
    }

    // Commands from her stream that are under way: each runs as a task of its own, which his Stop ends.
    private val herStreamCommands: MutableSet<Job> = java.util.Collections.synchronizedSet(HashSet())

    /**
     * What a command from her stream waits for, if anything: the phone still carrying out the command before it (its one
     * set of hands, [queryMutex]), a plan on his screen for his yes (the phone shows one plan at a time), or his answer to
     * a question of the phone's. An open microphone holds nothing. She is told once, plainly, what it waits for, and it
     * starts as soon as that is over; nothing refuses it.
     */
    private suspend fun awaitHandsForHer(command: String, toldBefore: Boolean): Boolean {
        var told = toldBefore
        while (true) {
            // What the phone's state holds (a plan running, his yes, his answer) is looked at again in a moment; a task under
            // the lock is waited for on the lock itself.
            val held = StreamDoor.handsBusy(_agentState.value, isWaitingForUserInput, handsTaken = false)
            val busy = held ?: StreamDoor.handsBusy(_agentState.value, isWaitingForUserInput, handsTaken = queryMutex.isLocked)
            if (busy != null && !told) {
                mind.tell(System.currentTimeMillis(), StreamDoor.waitsLine(command, busy))
                told = true
            }
            if (held == null) return told
            kotlinx.coroutines.delay(HER_COMMAND_LOOK_AGAIN_MILLIS)
        }
    }

    /**
     * Runs a command the persona chose herself. There is no list of what she may ask
     * for: the command goes to the planner as one of the owner's would, and whatever plan
     * comes back is hers to start. Who is asked first is decided in one place
     * (PersonaActions.decideStart): his own approval setting always counts, and where it
     * would stop the plan her rein may still let it run.
     *
     * What differs from a command of his:
     *  - The command is kept in the chat word for word before anything else happens. Her
     *    reply is stored without it and a plan's step lines name only the action and who
     *    it goes to, so this row is where he reads what she asked for in his name.
     *  - It is planned where it may be read (PersonaEngine.commandRoute), and without the
     *    notification text: the command holds every word she means, so nothing a
     *    stranger wrote is put in front of the planner beside it.
     *  - A plan that only talks is dropped: the planner's prose is not hers, and her
     *    reply has already been said.
     *  - The planner is asked as a tool, not as the assistant: it is told to make the
     *    plan, not to talk and not to judge, and to copy the words she meant for a person
     *    as she wrote them. A plan of hers never goes through the plan critic and merger.
     *  - Nothing that goes wrong here is answered with another chat reply (which could
     *    ask for another action, and so on). One row in the chat says that the command
     *    was not run and why, or that the plan broke off after it had started.
     *
     * [screenshotAttached] and [outsideText] describe the reply that held the command:
     * whether an image went to her with it, and the notification text and app lines that
     * were on the phone when her prompt was built. With either in play the words may be
     * someone else's, and then the plan is shown to him whatever her rein.
     * [inOwnTime] says she wrote the command in a moment of her own, with nobody there:
     * a plan made from it is remembered as one, so that it is not announced aloud.
     * [heardAloud] is what was said aloud near the phone by a voice it could not be sure was
     * his, or by another voice: while his lock screen is up, a plan that repeats it waits for
     * his yes on every rein (PersonaActions.decideStart), which he gives once he unlocks.
     */
    private suspend fun runPersonaAction(
        command: String,
        context: Context,
        sessionId: String,
        screenshotAttached: Boolean,
        outsideText: String,
        inOwnTime: Boolean = false,
        starter: com.opendroid.ai.core.record.Starter? = null,
        heardAloud: String = ""
    ) {
        val who = com.opendroid.ai.core.persona.PersonaPrompts.BADGE
        // Set once the plan is on its way to run or to be approved. From then on the plan's
        // own rows say what happened; before it, nothing has run.
        var handedOn = false
        var startedPlanId: String? = null
        // Why the command was not run, should it end before a plan is handed on. Kept up
        // to date as the work goes, so that whatever stops it is named in plain words.
        var notRun = com.opendroid.ai.core.persona.PersonaActionRows.NotRun.FAILED
        // Set once the row with her command is in the chat. A row that says it was not run
        // only makes sense under it.
        var commandInChat = false
        // Her reply is still being read out. Without this the state falls back to idle
        // when the speech ends, although the planner has not answered yet.
        _agentState.value = AgentState.Thinking(PhoneWork.PLANNING_HERS)
        try {
            // Nothing kept of her is cleared at once by a command of hers: her notebook, what this app keeps,
            // the app itself or the whole phone. Her command row says what she wrote, and the next row why
            // it was not run; no planner is asked.
            if (com.opendroid.ai.core.persona.PersonaFixedPoints.erasesHer(command)) {
                savePersonaCommandRow(
                    com.opendroid.ai.core.persona.PersonaActions.commandRecord(who, command),
                    com.opendroid.ai.core.persona.PersonaActions.COMMAND_BADGE,
                    sessionId
                )
                commandInChat = true
                saveAppRow(
                    com.opendroid.ai.core.persona.PersonaActionRows.notRun(com.opendroid.ai.core.persona.PersonaActionRows.NotRun.KEEPS_HER),
                    sessionId
                )
                _agentState.value = AgentState.Idle
                return
            }
            // What she noted of his screen is other people's text as well, wherever she
            // repeats it from: a number or an address of her command that stands in such
            // a note is held against it with the rest.
            @Suppress("NAME_SHADOWING")
            val outsideText = persona.withWhatSheSaw(outsideText, command)
            val config = settingsRepository.llmConfig.first()
            val route = persona.commandRoute(config, command)
            if (route == com.opendroid.ai.core.persona.CommandRoute.KEPT) {
                savePersonaCommandRow(
                    com.opendroid.ai.core.persona.PersonaActions.keptRecord(who, command),
                    com.opendroid.ai.core.persona.PersonaActions.COMMAND_BADGE,
                    sessionId
                )
                // Her stream is told why in its own words ([STREAM_KEPT_WHY]): this row is his, and is not told to it.
                personaCommandKept = true
                commandInChat = true
                _agentState.value = AgentState.Idle
                return
            }
            // A command that may repeat a stranger keeps a badge of its own, so that the same
            // words are still an echo the next time she writes them.
            val borrowedCommand = com.opendroid.ai.core.persona.PersonaActions.wordsMayBeSomeoneElses(
                command, screenshotAttached, outsideText
            )
            savePersonaCommandRow(
                com.opendroid.ai.core.persona.PersonaActions.commandRecord(who, command),
                if (borrowedCommand) {
                    com.opendroid.ai.core.persona.PersonaActions.BORROWED_BADGE
                } else {
                    com.opendroid.ai.core.persona.PersonaActions.COMMAND_BADGE
                },
                sessionId
            )
            commandInChat = true

            val onHerRoute = route == com.opendroid.ai.core.persona.CommandRoute.HERS
            val provider = if (onHerRoute) persona.chatProvider(config) else llmProviderFactory.getActiveProvider()
            val isOnDevice = ProviderCatalog.isOnDevice(provider.name)
            val commandMsg = ChatMessage(
                id = UUID.randomUUID().toString(),
                text = command,
                sender = ChatMessage.Sender.USER
            )
            val planningRequest = buildPlanningRequest(
                userMsg = commandMsg,
                // Always the lean context: no notification text beside a command of hers.
                relevantContext = memoryManager.getRelevantContext(command, lean = true),
                isOnDevice = isOnDevice,
                temperature = 0.1f,
                maxTokens = if (isOnDevice) {
                    PromptBudget.planOutputTokens(
                        OnDeviceModelRegistry.contextWindowFor(
                            config.personaChatModel.trim().takeIf { onHerRoute && it.isNotEmpty() }
                                ?: config.selectedModelFor(provider.name)
                        )
                    )
                } else {
                    1500
                },
                // The planner is her hands here: it plans, and her words stay as she wrote them.
                asTool = true
            )
            notRun = com.opendroid.ai.core.persona.PersonaActionRows.NotRun.CALL_FAILED
            val response = provider.complete(
                if (onHerRoute) persona.withChatModel(planningRequest, config) else planningRequest
            )
            notRun = com.opendroid.ai.core.persona.PersonaActionRows.NotRun.NO_PLAN
            // A fallback written as prose is not an action. Left in, it would be judged as one.
            val plan = withoutProseFallbacks(
                parsePlanFromLlmResponse(response.content, command),
                actionDispatcher::hasAction
            )
            if (plan.steps.isEmpty() || isTalkOnlyPlan(plan)) {
                android.util.Log.i("AgentLoop", "Persona action dropped: the planner had nothing to run")
                saveAppRow(
                    com.opendroid.ai.core.persona.PersonaActionRows.notRun(notRun),
                    sessionId
                )
                _agentState.value = AgentState.Idle
                return
            }
            notRun = com.opendroid.ai.core.persona.PersonaActionRows.NotRun.FAILED
            val checked = planManager.startNewPlan(plan, context, PlanStatus.PROPOSED)
            startedPlanId = checked.planId
            // Validation rewrites the plan. One it left with no steps would run nothing and still say done.
            if (checked.steps.isEmpty()) {
                notRun = com.opendroid.ai.core.persona.PersonaActionRows.NotRun.NOTHING_TO_RUN
                throw IllegalStateException("Validation left the plan without steps")
            }
            // Every word it sends is hers: what the planning tool wrote that her command did
            // not say is hers to write or is left out, and nothing goes to a machine.
            val validated = withOwnWords(
                checked,
                PlanWordsPass.Origin(com.opendroid.ai.core.persona.HerWords.From.HER, command),
                context,
                sessionId,
                hers = true
            )
            if (validated == null) {
                // Nothing of it was left to run, and the row that says why is in the chat.
                _agentState.value = AgentState.Idle
                return
            }
            personaPlanIds.add(validated.planId)
            if (inOwnTime) ownTimePlanIds.add(validated.planId)
            planStarts.started(
                validated.planId,
                who = recordedStarter(starter, inOwnTime),
                why = command.takeUnless { PlanRecord.takesASecret(validated) }
            )
            // Re-read after the planner call: he may have changed her rein or his own mode meanwhile.
            val live = settingsRepository.llmConfig.first()
            val approval = live.approvalSettings()
            // His lock screen, read as late as it can be: words heard behind it go out only once he has unlocked and said yes.
            val locked = com.opendroid.ai.core.service.OpenDroidService.keyguardLocked(context)
            // The actions are judged on the validated plan: validation can add steps, and
            // what actually runs is what has to pass. The words are the planner's own, read
            // before validation put numbers from his address book in the place of names: a
            // number looked up in his contacts is not a stranger's.
            val decision = com.opendroid.ai.core.persona.PersonaActions.decideStart(
                hisSettingRuns = AutoApprovalPolicy.shouldAutoApprove(
                    approval.mode, approval.grantedActions, validated, command
                ),
                rein = live.personaRein,
                canonicalActions = canonicalActionsOf(validated),
                command = command,
                planWords = plan.steps.flatMap { it.params.values },
                screenshotAttached = screenshotAttached,
                outsideText = outsideText,
                // Words saved in a macro go out only once he has seen them, on the reins he chose to be asked on.
                storedWords = macroWordsNeedHisYes(validated.steps),
                locked = locked,
                heardAloud = heardAloud
            )
            // Whose the words may be is kept with the plan however it starts: a change
            // made to it while it runs is judged by that again.
            if (decision.wordsMayBeSomeoneElses) borrowedPlanIds.add(validated.planId)
            // Words heard behind his lock screen: the card waits for his unlocked screen, and nothing of it is said aloud.
            if (decision.behindLock) behindLockPlanIds.add(validated.planId)
            // The trace row is written before the plan counts as handed on: if it cannot
            // be written, nothing has run and the plan is withdrawn.
            when (decision.start) {
                com.opendroid.ai.core.persona.PersonaActions.Start.HIS_SETTING -> {
                    recordAutoApprovedTrace(validated, approval.mode, sessionId)
                    handedOn = true
                    executePlanLoop(validated, context, sessionId, autoApproved = true)
                }
                com.opendroid.ai.core.persona.PersonaActions.Start.HER_REIN -> {
                    // What only the planner pointed at somebody her command never named is not hers: it is taken out first.
                    val hers = withoutStepsSheDidNotName(
                        validated,
                        com.opendroid.ai.core.persona.PersonaActions.stepsHerCommandDidNotName(
                            command, plan.steps.associate { it.stepId to it.params.values }, outsideText
                        ),
                        context,
                        sessionId
                    )
                    if (hers == null) {
                        _agentState.value = AgentState.Idle
                        return
                    }
                    recordPersonaReinTrace(hers, sessionId)
                    // On free rein it runs as she wrote it; where its words came from outside the two of them, the chat keeps him a note.
                    com.opendroid.ai.core.persona.PersonaActions.ranRecord(who, decision)?.let { note ->
                        savePersonaCommandRow(note, com.opendroid.ai.core.persona.PersonaActions.COMMAND_BADGE, sessionId)
                    }
                    handedOn = true
                    executePlanLoop(hers, context, sessionId, autoApproved = true)
                }
                com.opendroid.ai.core.persona.PersonaActions.Start.ASK -> {
                    // He is told why it is shown, in the chat and in the spoken prompt.
                    com.opendroid.ai.core.persona.PersonaActions.shownRecord(who, decision)?.let { reason ->
                        savePersonaCommandRow(
                            reason,
                            com.opendroid.ai.core.persona.PersonaActions.COMMAND_BADGE,
                            sessionId
                        )
                    }
                    handedOn = true
                    proposePlan(validated, sessionId)
                }
            }
        } catch (e: CancellationException) {
            // He stopped it, or wrote something new, before a plan was handed on. Her
            // command row is already in the chat; this says that it never ran. The
            // coroutine is cancelled, so the row needs NonCancellable to be written at all.
            // It can land right after a new message of his, so it carries the badge her
            // history looks past there: it must not read as the app answering him.
            if (!handedOn && commandInChat) {
                withContext(NonCancellable) {
                    try {
                        savePersonaCommandRow(
                            com.opendroid.ai.core.persona.PersonaActionRows.notRun(
                                com.opendroid.ai.core.persona.PersonaActionRows.NotRun.STOPPED
                            ),
                            com.opendroid.ai.core.persona.PersonaActionRows.PLAN_BADGE,
                            sessionId
                        )
                    } catch (inner: Exception) {
                        android.util.Log.w("AgentLoop", "Persona action stop not recorded: ${inner.javaClass.simpleName}")
                    }
                }
            }
            throw e
        } catch (e: Exception) {
            android.util.Log.w("AgentLoop", "Persona action not run: ${e.javaClass.simpleName}")
            // The chat says what became of it in a fixed row: no model is asked, so this
            // cannot loop. It is not spoken, because her reply is still being read out.
            try {
                if (handedOn) {
                    // Steps may already have run. The plan is failed the way an approved plan
                    // of his is, and the line does not claim that nothing happened.
                    if (planManager.currentPlan.value?.planId == startedPlanId) {
                        planManager.updatePlanStatus(PlanStatus.FAILED)
                    }
                    // The phone's plain sentence for it.
                    saveAppRow(FixedLines.Plain.BROKE_OFF, sessionId)
                } else {
                    startedPlanId?.let { planManager.cancelPlan(it) }
                    if (!commandInChat) {
                        // It failed before her command was even kept. Keep it now.
                        savePersonaCommandRow(
                            com.opendroid.ai.core.persona.PersonaActions.commandRecord(who, command),
                            com.opendroid.ai.core.persona.PersonaActions.COMMAND_BADGE,
                            sessionId
                        )
                    }
                    // The reason, in the phone's plain words.
                    if (e is PlannerAskedException) {
                        notRun = com.opendroid.ai.core.persona.PersonaActionRows.NotRun.ASKED
                    }
                    saveAppRow(
                        com.opendroid.ai.core.persona.PersonaActionRows.notRun(notRun),
                        sessionId
                    )
                }
            } catch (inner: CancellationException) {
                throw inner
            } catch (inner: Exception) {
                android.util.Log.w("AgentLoop", "Persona action failure not recorded: ${inner.javaClass.simpleName}")
            }
            if (handedOn) {
                _agentState.value = AgentState.Error(e.localizedMessage ?: "Unknown processing error")
            } else {
                _agentState.value = AgentState.Idle
            }
        }
    }

    /**
     * Stores one of the app's rows about a command of hers: the command itself, why it is
     * shown, that it stayed on the phone, or what became of the plan made from it.
     * [badge] is one of the PersonaActions badges or PersonaActionRows.PLAN_BADGE. The
     * badge decides whether a later command is held against the row, and whether her
     * history looks past the row when it stands after a message of his.
     */
    private suspend fun savePersonaCommandRow(text: String, badge: String, sessionId: String) {
        val row = ChatMessage(
            id = UUID.randomUUID().toString(),
            text = text,
            sender = ChatMessage.Sender.AGENT,
            modelBadge = badge
        )
        conversationRepository.insertMessage(sessionId, row)
        memoryManager.storeMessage(row, sessionId)
    }

    /** Every action [plan] can run, fallbacks included, under the name the dispatcher runs it as. */
    private fun canonicalActionsOf(plan: Plan): List<String> = plan.steps.flatMap { canonicalActionsOf(it) }

    /**
     * The same for one step. A fallback counts only when it is a registered action: the
     * executor runs no other, and the planner often writes prose into the field.
     */
    private fun canonicalActionsOf(step: PlanStep): List<String> =
        listOfNotNull(
            actionDispatcher.canonicalActionName(step.action, step.params),
            step.fallback.takeIf { it.isNotBlank() && actionDispatcher.hasAction(it) }
                ?.let { actionDispatcher.canonicalActionName(it, step.params) }
        )

    /**
     * A plan that runs on her rein never shows the approval card, so the chat keeps the
     * trace instead. It is written from the steps themselves (PlanApprovalSummary), not
     * from the plan's own goal text, and it names whose command it was, for the owner
     * reading the chat and for her reading the app's lines later. It is not spoken: her
     * reply has only just been.
     */
    private suspend fun recordPersonaReinTrace(plan: Plan, sessionId: String) {
        planStarts.letThrough(plan.planId, com.opendroid.ai.core.record.LetThrough.HER_REIN)
        val stepLines = PlanApprovalSummary.stepLines(plan).joinToString("\n") { "• $it" }
        val who = com.opendroid.ai.core.persona.PersonaPrompts.BADGE
        val traceMsg = ChatMessage(
            id = UUID.randomUUID().toString(),
            text = "Running without asking, on a command from $who: ${PlanApprovalSummary.stepCount(plan)}\n$stepLines",
            sender = ChatMessage.Sender.AGENT,
            modelBadge = com.opendroid.ai.core.persona.PersonaActions.REIN_BADGE
        )
        conversationRepository.insertMessage(sessionId, traceMsg)
        memoryManager.storeMessage(traceMsg, sessionId)
    }

    /** True when every step only shows text to the user (CHAT, RESPOND, INFORM_USER, ...). */
    private fun isTalkOnlyPlan(plan: Plan): Boolean =
        plan.steps.isNotEmpty() && plan.steps.all { step ->
            isTalkAction(actionDispatcher.canonicalActionName(step.action, step.params))
        }

    /** What the planner wanted to tell the user in a talk-only plan. */
    private fun talkOnlyText(plan: Plan): String? =
        plan.steps.mapNotNull { step ->
            TALK_TEXT_PARAMS.firstNotNullOfOrNull { name -> step.params[name]?.takeIf { it.isNotBlank() } }
        }.joinToString(" ").takeIf { it.isNotBlank() }

    private suspend fun reportLocalPlanningLatency(response: LLMResponse) {
        val result = llmProviderFactory.recordPlanningLatency(response)
        if (result?.status == LatencyBudgetStatus.EXCEEDED && result.message != null) {
            onSpeakCallback?.invoke(result.message)
        }
    }

    /**
     * Non-LLM planning failures may still degrade to alias/simple chat. Typed
     * [LLMException]s are handled above and must never fall through here.
     *
     * [plannerNote] is what the planner said instead of a plan, or a fixed sentence for
     * an answer that could not be read. With the persona on it goes into her prompt as a
     * line from the app, so she knows the phone did nothing and why. [planBrokeOff] is
     * set instead when the failure came after a plan had started to run: her prompt is
     * then told that, since "the app did not act" would not be true. The stock chat
     * uses neither.
     */
    private suspend fun fallbackOrError(
        userMsg: ChatMessage,
        context: Context,
        cause: Throwable,
        sessionId: String,
        plannerNote: String? = null,
        planBrokeOff: Boolean = false
    ) {
        // A parser's message quotes the plan it could not read, so the failure is logged by kind and place.
        android.util.Log.e("AgentLoop", "Plan generation failed: ${cause.javaClass.simpleName} at ${cause.stackTrace.firstOrNull()}")

        // With her on, an alias counts only as the whole message, and that was tried before
        // the planner was asked. An alias found inside the sentence must not run now.
        if (!persona.isActive()) {
            val lastExecuted = lastExecutedActionsBySession[sessionId]
            val alias = AliasResolver.resolve(userMsg.text)
                ?: AliasResolver.resolveContextual(userMsg.text, lastExecuted?.action, lastExecuted?.params)
            if (alias != null) {
                executeAliasDirect(alias, userMsg.text, context, sessionId)
                return
            }
        }

        try {
            memoryManager.logTaskExecution(
                stepId = "plan-gen",
                planId = "n/a",
                description = ExecutionHistoryPrivacy.sanitizeDescription(
                    ExecutionHistoryPrivacy.PLAN_GENERATION,
                    userMsg.text
                ),
                actionType = ExecutionHistoryPrivacy.PLAN_GENERATION,
                params = emptyMap(),
                success = false,
                resultData = null,
                errorMessage = cause.localizedMessage?.take(200)
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.e("AgentLoop", "Failed to log plan generation failure: ${e.localizedMessage}")
        }
        executeSimpleQuery(userMsg, sessionId, context, plannerNote = plannerNote, planBrokeOff = planBrokeOff)
    }

    /**
     * Runs the proposal [planId], if it is still the one waiting at the gate. A stale
     * approval - a spoken "yes" landing after Stop, say - returns before anything
     * happens: no job cancelled, no grant persisted, no step run.
     */
    override fun approveProposedPlan(context: Context, planId: String, grantActions: Set<String>) {
        if (!claimProposedPlan(_agentState, planId)) return
        currentJob?.cancel()
        // A plan she started in her own time runs as her own call once he says yes: what it
        // asks of a model is counted in her ledger. His own plans never are.
        val ownCall = if (isOwnTimePlan(planId)) {
            ownLedger.call(com.opendroid.ai.core.life.OwnPurpose.OWN_COMMAND)
        } else {
            kotlin.coroutines.EmptyCoroutineContext
        }
        val job = scope.launch(ownCall) {
            runApprovedPlan(
                state = _agentState,
                failPlan = {
                    // Only the plan this approval ran: never relabel one that replaced it.
                    if (planManager.currentPlan.value?.planId == planId) {
                        planManager.updatePlanStatus(PlanStatus.FAILED)
                    }
                }
            ) {
                runApproved(context, planId, grantActions)
            }
        }
        // His yes is his command: an outing of hers waits while it runs.
        hisTask(job)
        currentJob = job
    }

    private suspend fun runApproved(context: Context, planId: String, grantActions: Set<String>) {
        queryMutex.withLock {
            val plan = planManager.currentPlan.value
            if (plan == null || !isAwaitingApproval(plan, planId)) {
                _proposedPlanSessionId.value = null
                _agentState.compareAndSet(AgentState.Thinking(PhoneWork.STARTING_APPROVED), AgentState.Idle)
                return@withLock
            }
            // "Always allow" checkboxes from the approval modal: persist BEFORE
            // executing so a crash mid-plan can't lose an explicit user grant.
            // Filter through isGrantable - neverAutoApprove actions can never
            // enter the allowlist no matter what the UI sends.
            val toGrant = grantActions.filter { AutoApprovalPolicy.isGrantable(it) }
            if (toGrant.isNotEmpty()) {
                val grantedAt = System.currentTimeMillis()
                settingsRepository.updateConfig { current ->
                    current.copy(
                        grantedActions = current.effectiveGrantedActions() + toGrant.associateWith { grantedAt }
                    )
                }
            }
            // Approving a proposed plan starts a new task in its own right (the plan may
            // have been proposed in an earlier, now-idle turn), so pin its session here too -
            // same rationale as processQuery, see activeTaskSessionId. Executes in the
            // session the plan was actually PROPOSED for, never wherever the user happens
            // to be looking right now - falls back to "current" only if somehow nothing
            // was pinned (there is no proposal to misattribute in that case anyway).
            val sessionId = (_proposedPlanSessionId.value ?: conversationRepository.ensureCurrentSessionId())
                .also { _activeTaskSessionId.value = it }
            _proposedPlanSessionId.value = null
            planStarts.letThrough(plan.planId, com.opendroid.ai.core.record.LetThrough.HIS_YES)
            // Its macros run only as the card he said yes to showed them (MacroApprovals).
            macroApprovals.running(plan.planId)
            try {
                executePlanLoop(plan, context, sessionId)
            } finally {
                macroApprovals.stopped(plan.planId)
            }
        }
    }

    /**
     * Turns the proposed plan down. Nothing of it ran, and the chat says so in a row of
     * the app's own, built from the steps: without it the command would stand there as
     * if it were still waiting, or as if it had been carried out.
     */
    override fun rejectProposedPlan() {
        // A "no" that arrives when nothing waits for one (a spoken cancel that lands
        // after he approved by hand) changes nothing: it must not wipe a running plan.
        val shown = (_agentState.value as? AgentState.PlanProposed)?.plan ?: return
        val sessionId = _proposedPlanSessionId.value
        _proposedPlanSessionId.value = null
        _agentState.value = AgentState.Idle
        scope.launch {
            // The plan as it stands now: he may have edited its steps while it waited.
            val rejected = livePlan(shown)
            // Stored as cancelled, which also takes any secret out of the stored plan,
            // and only then dropped from memory. Never a plan that has replaced it.
            planManager.cancelPlan(rejected.planId)
            if (planManager.currentPlan.value?.planId == rejected.planId) planManager.clearPlan()
            putPlanOnRecord(rejected, com.opendroid.ai.core.record.PlanEntries.Ending.NotRun(refused = true))
            val rowSession = sessionId ?: conversationRepository.ensureCurrentSessionId()
            if (isPersonaPlan(rejected.planId)) {
                // A plan she started is not dropped without a word: the row says he turned
                // it down, under her plan's badge, so that her next reply knows. A plan
                // that is shown a second time has steps that already ran, and the row
                // says that too. Her history looks past a row of this kind when it lands
                // after a message he sends next: see PersonaActionRows.PLAN_BADGE.
                savePersonaPlanLeftGateRow(
                    rejected, com.opendroid.ai.core.persona.PersonaActionRows.LeftGate.TURNED_DOWN, rowSession
                )
            } else {
                savePlanRow(PlanRecord.rejected(rejected, ::canonicalNameOf), rejected, rowSession)
            }
        }
    }

    /** [plan] as the plan manager holds it now, when it is still the same plan; else [plan] itself. */
    private fun livePlan(plan: Plan): Plan =
        planManager.currentPlan.value?.takeIf { it.planId == plan.planId } ?: plan

    /**
     * Stores a row the app built from the step lines of [plan]: that it was not run, that
     * it was stopped, what had run by then. Marked like every row that repeats a plan, so
     * a name or a number in a step line stays off a route that may not carry it.
     */
    private suspend fun savePlanRow(text: String, plan: Plan, sessionId: String) {
        try {
            saveAppRow(
                text,
                sessionId,
                com.opendroid.ai.core.persona.PersonaPrompts.appRowBadge(
                    planRowStaysPrivate(
                        settingsRepository.llmConfig.first(),
                        holdsPersonalData = PlanRecord.stepLinesNameDetails(plan)
                    )
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("AgentLoop", "Plan row not stored: ${e.javaClass.simpleName}")
        }
    }

    /**
     * Puts [plan] on the record of what the phone did, now that it has ended as [ending]:
     * who started it and why, how it was let through, and each step with who it went to,
     * the words it sent and how it ended (a draft left with him is left open, never sent).
     * Every plan goes on it, his and hers, whether it ran, was stopped or never got past
     * the gate. Each step is told as it really ran: the fallback that ran in its place, the
     * values he gave when it asked for one. It is dated by when it ended, now. What a step
     * read or returned is not kept there ([com.opendroid.ai.core.record.PlanEntries]). The
     * entry is written off this task, so the record never holds up or breaks the plan it
     * records.
     */
    private fun putPlanOnRecord(plan: Plan, ending: com.opendroid.ai.core.record.PlanEntries.Ending) {
        planStarts.recorded(plan.planId)
        try {
            com.opendroid.ai.core.record.PlanEntries.of(
                plan = plan,
                start = planStarts.of(plan.planId),
                ending = ending,
                fallbackWho = when {
                    isOwnTimePlan(plan.planId) -> com.opendroid.ai.core.record.Starter.HER_OWN_TIME
                    isPersonaPlan(plan.planId) -> com.opendroid.ai.core.record.Starter.HER_REPLY
                    else -> com.opendroid.ai.core.record.Starter.HIM_CHAT
                },
                canonicalName = ::canonicalNameOf,
                handedOver = { step -> handedOverSteps.contains(stepKey(plan.planId, step.stepId)) },
                toldAlready = { step -> handOffsTold.contains(stepKey(plan.planId, step.stepId)) },
                ranAs = { step -> planStarts.asRun(plan.planId, step.stepId) },
                endedAtMillis = System.currentTimeMillis()
            )?.let(phoneRecorder::put)
        } catch (e: Exception) {
            android.util.Log.w("AgentLoop", "Plan not put on the record: ${e.javaClass.simpleName}")
        }
    }

    /** The name the dispatcher runs a step's action under. */
    private fun canonicalNameOf(step: PlanStep): String = actionDispatcher.canonicalActionName(step.action, step.params)

    /**
     * Forgets a session's contextual follow-up state (see
     * [lastExecutedActionsBySession]). Call this once a session is gone for good
     * (ChatViewModel.deleteChat -> ConversationRepository.deleteSession) so its
     * entry doesn't sit in the map forever - a deleted chat can never come back
     * to ask "turn it off" against whatever it last did. Harmless no-op if the
     * session never executed an action, or is already gone.
     */
    override fun forgetSession(sessionId: String) {
        lastExecutedActionsBySession.remove(sessionId)
    }

    /**
     * Cancels whatever the agent is currently doing - a running plan, a query in
     * flight, or a pending "waiting for user input" prompt - and returns the loop
     * to Idle. Safe to call when nothing is running: when there is no job to
     * cancel there is nothing in flight for planManager.cancelPlan() to affect
     * either, so it's skipped entirely rather than invoked pointlessly - it would
     * otherwise land on whatever plan is still sitting in PlanManager from the
     * last finished task (kept there deliberately so the Plan tab can keep
     * showing it - see PlanManager.updatePlanStatus) and relabel it, which is
     * exactly what PlanManager's own terminal-status guard on cancelPlan() also
     * defends against - see that doc comment for why that guard is the
     * load-bearing one.
     *
     * The join-then-cancel below runs on its own coroutine, so it can finish
     * arbitrarily later - potentially after a brand-new, unrelated task has
     * already started (see the class-level race this guards against). It must
     * NOT resolve "the plan to cancel" by asking PlanManager what's current at
     * that later point; the only trustworthy identity is whatever plan was
     * actually current RIGHT NOW, captured synchronously before [jobToCancel]
     * even starts unwinding. [planManager.currentPlan] is a plain StateFlow
     * read, not suspending, so this capture is safe to do here.
     *
     * With [record] false the plan is cancelled all the same, but no row is written
     * about it: the caller is emptying, rewinding or deleting the chat it would land in,
     * and the row is written only after the cancelled job has unwound, which is after
     * the chat was emptied.
     */
    override fun cancelCurrentTask(record: Boolean) {
        // His Stop, or the chat emptied under them, ends the commands from her stream that are under way too.
        synchronized(herStreamCommands) { herStreamCommands.toList() }.forEach { it.cancel() }
        // His Stop stops everything, hers included, and a line of hers that it stops is told to her with why (I13). His
        // emptying or rewinding the chat while her mind runs leaves her voice alone: only the phone's own lines stop.
        if (record || !mind.live) {
            mind.voiceStops(if (record) com.opendroid.ai.core.mind.VoiceStop.HIS_STOP else com.opendroid.ai.core.mind.VoiceStop.HIS_CHAT)
            onStopSpeakingCallback?.invoke()
        } else {
            onStopPhoneLinesCallback?.invoke()
        }
        // His Stop ends an outing of hers too. Emptying or rewinding a chat does not.
        if (record) outings.get().stop(com.opendroid.ai.core.life.HerLog.EndedBy.STOP)
        // What was going on, read before anything is reset: a plan that was waiting for
        // approval or running leaves a row that says it was stopped and what had run.
        val proposed = (_agentState.value as? AgentState.PlanProposed)?.plan
        val proposedSessionId = _proposedPlanSessionId.value
        val taskSessionId = _activeTaskSessionId.value
        val wasWaitingForAnswer = isWaitingForUserInput
        val jobToCancel = currentJob
        currentJob = null
        waitingSessionId = null
        _proposedPlanSessionId.value = null
        _agentState.value = AgentState.Idle
        if (proposed != null) {
            // The task that proposed it has finished, so there may be no job to cancel.
            jobToCancel?.cancel()
            scope.launch {
                jobToCancel?.join()
                val dropped = livePlan(proposed)
                planManager.cancelPlan(dropped.planId)
                // His Stop on a plan that waited is his no; a chat that was emptied under it is not.
                putPlanOnRecord(dropped, com.opendroid.ai.core.record.PlanEntries.Ending.NotRun(refused = record))
                if (record) {
                    val rowSession = proposedSessionId ?: taskSessionId ?: conversationRepository.ensureCurrentSessionId()
                    if (isPersonaPlan(dropped.planId)) {
                        // A plan she started says what became of it under her plan's own
                        // badge, so that her next reply knows it never ran.
                        savePersonaPlanLeftGateRow(
                            dropped, com.opendroid.ai.core.persona.PersonaActionRows.LeftGate.STOPPED, rowSession
                        )
                    } else {
                        savePlanRow(
                            PlanRecord.dropped(dropped, "stopped before it was approved", ::canonicalNameOf),
                            dropped,
                            rowSession
                        )
                    }
                }
            }
            return
        }
        jobToCancel?.cancel() ?: return
        val planToCancel = planManager.currentPlan.value
        val planIdToCancel = planToCancel?.planId
        val wasRunning = planToCancel?.status == PlanStatus.RUNNING
        scope.launch {
            // Wait for the cancelled job to actually finish unwinding before marking
            // the plan cancelled, so its own (best-effort) status writes can't race
            // ahead of and overwrite the CANCELLED status set here.
            jobToCancel.join()
            if (planIdToCancel != null) {
                // Read after the job has unwound and before the plan is redacted: the
                // steps then say what had run, and a step that was under way says so.
                val stopped = planManager.currentPlan.value
                    ?.takeIf { it.planId == planIdToCancel && it.status == PlanStatus.RUNNING && wasRunning }
                planManager.cancelPlan(planIdToCancel)
                if (stopped != null) putPlanOnRecord(stopped, com.opendroid.ai.core.record.PlanEntries.Ending.Stopped(waitingForAnswer = wasWaitingForAnswer))
                if (stopped != null && record) {
                    savePlanRow(
                        PlanRecord.stopped(stopped, ::canonicalNameOf, waitingForAnswer = wasWaitingForAnswer),
                        stopped,
                        taskSessionId ?: conversationRepository.ensureCurrentSessionId()
                    )
                }
            }
        }
    }

    /**
     * Called right before a genuinely new task starts (see processQuery), never for a
     * reply to a pending awaitUserResponse() prompt. If [newSessionId] is about to take
     * over agentState/planManager's single global slots and some OTHER session still has
     * a plan sitting in AgentState.PlanProposed - proposed, but never approved, rejected,
     * or cancelled - resolve it explicitly right now instead of letting it be silently
     * destroyed: cancel it in planManager and leave a short, honest message in ITS OWN
     * session, mirroring the treatment abandonWaitingTask() gives an abandoned prompt.
     * A no-op when there is nothing stale to resolve, or when the proposal already
     * belongs to [newSessionId] (a new task in the SAME chat legitimately supersedes it).
     */
    private suspend fun resolveStaleProposedPlan(newSessionId: String) {
        val staleSessionId = _proposedPlanSessionId.value ?: return
        if (staleSessionId == newSessionId) {
            // A new message in the same chat takes the place of a plan that was waiting
            // for approval. That plan did not run, and the chat says so: otherwise his
            // earlier command would stand there with nothing to say what became of it.
            // The wake phrase puts the loop into listening over a proposal, so the plan
            // that waits is also looked for where the plan manager keeps it.
            val replaced = (_agentState.value as? AgentState.PlanProposed)?.plan?.let(::livePlan)
                ?: planManager.currentPlan.value?.takeIf { it.status == PlanStatus.PROPOSED }
                ?: return
            _proposedPlanSessionId.value = null
            if (_agentState.value is AgentState.PlanProposed) _agentState.value = AgentState.Idle
            planManager.cancelPlan(replaced.planId)
            putPlanOnRecord(replaced, com.opendroid.ai.core.record.PlanEntries.Ending.NotRun(refused = false))
            if (isPersonaPlan(replaced.planId)) {
                // A plan she started: the row stands under her plan's badge.
                savePersonaPlanLeftGateRow(
                    replaced, com.opendroid.ai.core.persona.PersonaActionRows.LeftGate.LEFT_WAITING, staleSessionId
                )
            } else {
                savePlanRow(
                    PlanRecord.dropped(replaced, "a new message came before it was approved", ::canonicalNameOf),
                    replaced,
                    staleSessionId
                )
            }
            return
        }
        val proposedState = _agentState.value as? AgentState.PlanProposed ?: return

        _proposedPlanSessionId.value = null
        _agentState.value = AgentState.Idle
        // Target the exact plan this state was carrying, not "whatever is
        // current" - see cancelPlan's expectedPlanId doc comment. There is no
        // job-join race here (the task that proposed this plan already
        // finished), but pinning the identity explicitly keeps this call
        // consistent with cancelCurrentTask/abandonWaitingTask rather than
        // relying on a coincidence that nothing else changed it in between.
        val replaced = livePlan(proposedState.plan)
        planManager.cancelPlan(replaced.planId)
        putPlanOnRecord(replaced, com.opendroid.ai.core.record.PlanEntries.Ending.NotRun(refused = false))

        if (persona.isActive()) {
            // With her on the app does not say "I" in the chat: the row is the record,
            // built from the steps like every other row about a plan that did not run.
            if (isPersonaPlan(replaced.planId)) {
                savePersonaPlanLeftGateRow(
                    replaced, com.opendroid.ai.core.persona.PersonaActionRows.LeftGate.LEFT_WAITING, staleSessionId
                )
            } else {
                savePlanRow(
                    PlanRecord.dropped(replaced, "a new task was started in another chat", ::canonicalNameOf),
                    replaced,
                    staleSessionId
                )
            }
            return
        }
        val stoppedMsg = ChatMessage(
            id = UUID.randomUUID().toString(),
            text = "The phone dropped the plan it put to you here: you started a new task in another chat.",
            sender = ChatMessage.Sender.AGENT,
            modelBadge = "System"
        )
        conversationRepository.insertMessage(staleSessionId, stoppedMsg)
        memoryManager.storeMessage(stoppedMsg, staleSessionId)
    }

    /**
     * Cancels a task that is parked in awaitUserResponse() for [staleSessionId] because a
     * genuinely new message just arrived in a different session - nobody in
     * [staleSessionId] is ever going to answer that prompt now. Mirrors
     * [cancelCurrentTask]'s join-then-cancel-plan ordering, and additionally leaves a
     * short, honest message in the abandoned prompt's OWN session so that chat doesn't
     * just sit there silently forever.
     */
    private fun abandonWaitingTask(staleSessionId: String) {
        val jobToCancel = currentJob
        currentJob = null
        waitingSessionId = null
        _agentState.value = AgentState.Idle
        jobToCancel?.cancel()
        // Same identity-pinning rationale as cancelCurrentTask: capture now,
        // synchronously, before jobToCancel unwinds - never resolve "the plan
        // to cancel" from whatever PlanManager holds once the join below
        // finally completes.
        val planIdToCancel = planManager.currentPlan.value?.planId
        scope.launch {
            jobToCancel?.join()
            if (planIdToCancel != null) {
                // The plan that was waiting for his answer is stopped with it, and says what had run.
                val stopped = planManager.currentPlan.value
                    ?.takeIf { it.planId == planIdToCancel && it.status == PlanStatus.RUNNING }
                planManager.cancelPlan(planIdToCancel)
                if (stopped != null) {
                    putPlanOnRecord(stopped, com.opendroid.ai.core.record.PlanEntries.Ending.Stopped(waitingForAnswer = true))
                    savePlanRow(
                        PlanRecord.stopped(stopped, ::canonicalNameOf, waitingForAnswer = true),
                        stopped,
                        staleSessionId
                    )
                }
            }

            val stoppedMsg = ChatMessage(
                id = UUID.randomUUID().toString(),
                text = "The phone stopped waiting for your answer here: you started a new conversation in another chat.",
                sender = ChatMessage.Sender.AGENT,
                modelBadge = "System"
            )
            conversationRepository.insertMessage(staleSessionId, stoppedMsg)
            memoryManager.storeMessage(stoppedMsg, staleSessionId)
        }
    }

    /**
     * Puts [plan] to him on the card. The words the card lists are worked out here, where
     * his macros can be read and it is known whether she is on: the words a macro it runs
     * stores are listed under that step ([savedMacrosOf]), and a post's words are read the
     * way the post action will read them (PlanApprovalSummary.outgoingTexts).
     */
    private suspend fun proposePlan(plan: Plan, sessionId: String) {
        // What each macro it runs is now: what his yes on this card lets run ([MacroApprovals]).
        val asShown = LinkedHashMap<String, String>()
        val saved = savedMacrosOf(plan.steps, asShown)
        val outgoing = PlanApprovalSummary.outgoingTexts(plan, saved, postsAsWritten = persona.isActive())
        macroApprovals.shown(plan.planId, asShown)
        // Words a macro sends are on the card and not read out: a yes said aloud would let through words he has not heard.
        val onCardOnly = persona.isActive() && MacroWords.needsHisYes(plan.steps, saved)
        _proposedPlanSessionId.value = sessionId
        // For a command she wrote, the card shows her own >> line as she wrote it, under the app's plain label.
        _agentState.value = AgentState.PlanProposed(plan, outgoing, onCardOnly).copy(
            herCommand = herCommandFor(plan),
            herWordsMayBeSomeoneElses = isBorrowedPersonaPlan(plan.planId)
        )
    }

    /**
     * Her own command that [plan] was made from, as she wrote it, for the card that asks him:
     * only for a plan she started, only while her stream is live (while her mind is not running
     * the card stays as it always was), and never where the plan takes a secret.
     */
    private fun herCommandFor(plan: Plan): String? {
        if (!fixedLines.streamLive || !isPersonaPlan(plan.planId) || PlanRecord.takesASecret(plan)) return null
        return planWordOrigins[plan.planId]?.takeIf { it.askedBy == com.opendroid.ai.core.persona.HerWords.From.HER }?.words
    }

    /**
     * The stored steps of every macro [steps] run ([MacroWords]), read from his saved macros
     * while she is on: what the card lists of a RUN_MACRO step, and what decides whether the
     * plan must be put to him ([macroWordsNeedHisYes]). With her off the app is stock, and
     * nothing is read. A macro he switched off does not run while she is on, and one with
     * no steps that can be read runs nothing, so neither has steps here; one that could not
     * be looked up is [MacroWords.Saved.unread]. The macros those run are read too, a few deep.
     * [asShown], when given, gets each macro that was read as it is now
     * ([com.opendroid.ai.actions.MacroRun.asApproved]), for the card ([MacroApprovals]).
     */
    private suspend fun savedMacrosOf(steps: List<PlanStep>, asShown: MutableMap<String, String>? = null): MacroWords.Saved {
        var names = MacroWords.namesRun(steps)
        if (names.isEmpty() || !persona.isActive()) return MacroWords.Saved.NONE
        val found = LinkedHashMap<String, List<PlanStep>>()
        val unread = LinkedHashSet<String>()
        val looked = HashSet<String>()
        repeat(MacroWords.MAX_DEPTH) {
            for (name in names - looked) {
                looked += name
                try {
                    val macro = macroDao.getMacroByName(name)
                    asShown?.put(name, macro?.let { com.opendroid.ai.actions.MacroRun.asApproved(it, herOn = true) } ?: MacroApprovals.NOT_RUN)
                    if (macro == null) continue
                    if (com.opendroid.ai.actions.MacroRun.refusal(macro, herOn = true) != null) continue
                    com.opendroid.ai.actions.MacroRun.storedSteps(macro)?.let { found[name] = it }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    android.util.Log.w("AgentLoop", "A macro could not be read before the card: ${e.javaClass.simpleName}")
                    unread += name
                }
            }
            names = found.values.flatMap { MacroWords.namesRun(it) }.toSet()
        }
        return MacroWords.Saved(found, unread)
    }

    /**
     * Whether [steps] (only those in [only], when given) run a macro whose stored steps send
     * words, while she is on ([MacroWords.needsHisYes]). Those words were saved earlier and
     * are nobody's in this moment, so such a plan is put to him on the card, which lists
     * them, whatever his approval setting or her rein would let run. False with her off.
     */
    private suspend fun macroWordsNeedHisYes(steps: List<PlanStep>, only: Set<String>? = null): Boolean {
        if (!persona.isActive()) return false
        return MacroWords.needsHisYes(steps, savedMacrosOf(steps), only)
    }

    /**
     * Runs [plan]'s steps ([runPlanSteps]). A run that breaks off with an error after some
     * of its steps ran still goes on the record of what the phone did, with what ran and
     * the step that was under way, unless the run had put it there already. The error goes
     * on to the caller, which ends the plan as it did before. A cancel is his Stop, and the
     * Stop puts the plan on the record itself.
     */
    private suspend fun executePlanLoop(plan: Plan, context: Context, sessionId: String, autoApproved: Boolean = false) {
        // Run without asking him: his own setting let it, unless her rein already did.
        if (autoApproved) planStarts.letThrough(plan.planId, com.opendroid.ai.core.record.LetThrough.HIS_SETTING, keepEarlier = true)
        val recordedBefore = planStarts.timesRecorded(plan.planId)
        // What a plan of hers brings to the front of his screen is hers; one of his clears the mark.
        val hers = startedByHer(plan.planId)
        if (hers) herPlanMark.herPlanStarted() else herPlanMark.hisPlanStarted()
        try {
            runPlanSteps(plan, context, sessionId, autoApproved)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (planStarts.timesRecorded(plan.planId) == recordedBefore) {
                putPlanOnRecord(
                    planManager.currentPlan.value?.takeIf { it.planId == plan.planId } ?: plan,
                    com.opendroid.ai.core.record.PlanEntries.Ending.Stopped()
                )
            }
            throw e
        } finally {
            if (hers) herPlanMark.herPlanEnded()
        }
    }

    private suspend fun runPlanSteps(plan: Plan, context: Context, sessionId: String, autoApproved: Boolean) {
        planManager.updatePlanStatus(PlanStatus.RUNNING)
        var currentPlanState = planManager.currentPlan.value ?: return
        // A terminal plan refuses RUNNING. Falling through would report it COMPLETED.
        if (currentPlanState.status != PlanStatus.RUNNING) return

        while (true) {
            // Cooperative cancellation checkpoint: ensures a cancelCurrentTask() call
            // stops this loop promptly even on iterations that finish without ever
            // hitting a suspending call that would otherwise surface the cancellation.
            currentCoroutineContext().ensureActive()

            planManager.failBlockedSteps()
            currentPlanState = planManager.currentPlan.value ?: return

            val nextStep = planManager.getActiveStep()
            if (nextStep == null) {
                // If there are any failed steps, plan is failed. Otherwise, completed!
                val hasFailed = currentPlanState.steps.any { it.status == StepStatus.FAILED }
                if (hasFailed) {
                    planManager.updatePlanStatus(PlanStatus.FAILED)
                    speakAndSaveSummary(currentPlanState, false, sessionId)
                } else {
                    planManager.updatePlanStatus(PlanStatus.COMPLETED)
                    // Successful completion supersedes any error card still showing.
                    _chatError.value = null
                    speakAndSaveSummary(currentPlanState, true, sessionId)
                }
                break
            }

            planManager.updateStepStatus(nextStep.stepId, StepStatus.RUNNING)

            // Re-read the step's current description/action/params immediately before
            // dispatching. getStepSnapshot takes the same mutex the Plan-tab editor's
            // mutators (updateStepDescription / updateStepParams) hold, so this always
            // observes whichever edit last committed to the DB - never the stale copy
            // getActiveStep() handed back at the top of this loop iteration, which a
            // concurrent edit landing in between would otherwise silently outrun.
            val stepToExecute = planManager.getStepSnapshot(nextStep.stepId) ?: nextStep
            _agentState.value = AgentState.ExecutingPlan(stepToExecute.description)

            // Resolve parameters from prior step results
            val resolvedParams = actionSequenceExecutor.resolveParameters(
                params = stepToExecute.params,
                priorSteps = currentPlanState.steps
            )

            // A plan she started asks nobody. A question would take his next chat message
            // as its answer, whatever he meant by it, and that answer could become the
            // text of a message to someone, a yes to a step, or the pick of a contact. So
            // a step that waits for his answer, whichever kind, ends the plan.
            if (isPersonaPlan(currentPlanState.planId) &&
                waitsForOwnersAnswer(actionDispatcher.canonicalActionName(stepToExecute.action, resolvedParams))
            ) {
                endPersonaPlanNeeding(
                    com.opendroid.ai.core.persona.PersonaActionRows.NEEDED_AN_ANSWER,
                    stepToExecute,
                    currentPlanState,
                    sessionId
                )
                return
            }

            // He and she asked the phone for the very same step at the same moment: it is done once, not twice,
            // and whoever's step it was is told so as a fact ([SameMoment]). Nothing else of hers is held back.
            val sameAction = actionDispatcher.canonicalActionName(stepToExecute.action, resolvedParams)
            val sameStep = SameMoment.key(sameAction, resolvedParams)
            val stepIsHers = isPersonaPlan(currentPlanState.planId)
            if (sameMoment.earlier(sameStep, stepIsHers, System.currentTimeMillis()) != null) {
                planManager.updateStepStatus(stepToExecute.stepId, StepStatus.COMPLETED, result = SameMoment.DONE_ONCE)
                if (mind.live) mind.tell(System.currentTimeMillis(), SameMoment.toldToHer(sameAction, stepIsHers))
                continue
            }

            // Execute the action dispatcher. An action that asks him something reads
            // which step it is from here (see askOwner).
            stepInHand = StepInHand(currentPlanState.planId, stepToExecute.stepId)
            planStarts.stepStarted(currentPlanState.planId, stepToExecute.stepId)
            var actionResult = try {
                var result = actionSequenceExecutor.dispatch(stepToExecute.action, resolvedParams, context)

                // The same for a step that comes back asking for a parameter or a contact.
                if (result is ActionResult.NeedsInput && isPersonaPlan(currentPlanState.planId)) {
                    endPersonaPlanNeeding(
                        com.opendroid.ai.core.persona.PersonaActionRows.needed(
                            param = result.metadata["param"] ?: paramKeyForNeedsInput(result, stepToExecute.action),
                            contactChoice = result.metadata["type"] == "contact_picker"
                        ),
                        stepToExecute,
                        currentPlanState,
                        sessionId
                    )
                    return
                }

                resolveNeedsInput(result, stepToExecute.action, resolvedParams, context, sessionId) { given ->
                    // What he gave when it asked is what the step ran with: the record keeps it, never a secret.
                    planStarts.valuesGiven(currentPlanState.planId, stepToExecute.stepId, stepToExecute.action, given)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The message can quote what the step was given (a number, a name, the text of a message).
                android.util.Log.e("AgentLoop", "Exception executing action ${stepToExecute.action}: ${e.javaClass.simpleName} at ${e.stackTrace.firstOrNull()}")
                ActionResult(false, null, e.localizedMessage ?: "Unknown execution error")
            } finally {
                stepInHand = null
            }

            // Redaction must be based on the dispatcher's canonical mapped action,
            // not the raw plan action string — the dispatcher accepts non-canonical
            // names (e.g. "EMAIL", "send-email") that still execute as SEND_EMAIL.
            val canonicalActionName = actionDispatcher.canonicalActionName(stepToExecute.action, resolvedParams)

            try {
                memoryManager.logTaskExecution(
                    stepId = stepToExecute.stepId,
                    planId = currentPlanState.planId,
                    description = ExecutionHistoryPrivacy.sanitizeDescription(
                        canonicalActionName,
                        stepToExecute.description
                    ),
                    actionType = stepToExecute.action,
                    params = ExecutionHistoryPrivacy.sanitizeParams(canonicalActionName, resolvedParams),
                    success = actionResult.success,
                    resultData = actionResult.data?.let(com.opendroid.ai.core.crash.CrashLogRedactor::redact),
                    errorMessage = actionResult.error?.let(com.opendroid.ai.core.crash.CrashLogRedactor::redact),
                    // Her acts are never learned as his (own-life rule 11): the step is kept in the
                    // history, but what she opened, called or texted is no habit of his.
                    learnFromIt = !startedByHer(currentPlanState.planId)
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.e("AgentLoop", "Failed to log task execution: ${e.localizedMessage}")
            }

            // A failed step whose fallback is a registered action runs the fallback here, and
            // what the fallback returns is handled exactly as the step's own result would be.
            // A fallback that hands the step to him (a dialer waiting for his tap) is then a
            // hand-over, told once and recorded as one, not a second failure; one he turns
            // down ends the plan as a refusal.
            var primaryError: String? = null
            var ranAction = stepToExecute.action
            var ranCanonical = canonicalActionName
            if (actionSequenceExecutor.shouldAttemptFallback(actionResult, stepToExecute)) {
                // A cancel during the primary must not fire the fallback, which can be
                // a SEND_SMS or MAKE_CALL the user just stopped.
                currentCoroutineContext().ensureActive()
                primaryError = actionResult.error
                ranAction = stepToExecute.fallback
                ranCanonical = actionDispatcher.canonicalActionName(stepToExecute.fallback, resolvedParams)
                planStarts.fallbackRan(currentPlanState.planId, stepToExecute.stepId, stepToExecute.fallback)
                actionResult = try {
                    actionSequenceExecutor.dispatch(stepToExecute.fallback, resolvedParams, context)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    ActionResult(false, null, e.localizedMessage ?: "Unknown execution error")
                }
                if (actionResult.success) {
                    // The result is what later steps read as $sN and the summary speaks, so
                    // it holds only the fallback's data. Of the primary's error only the
                    // size goes to the log: its text can name a contact.
                    android.util.Log.w(
                        "AgentLoop",
                        "Step ${stepToExecute.stepId} primary failed, fallback succeeded " +
                            "(${primaryError?.length ?: 0} chars of error text)"
                    )
                }
            }

            if (actionResult.success) {
                sameMoment.ran(sameStep, stepIsHers, System.currentTimeMillis())
                lastExecutedActionsBySession[sessionId] = LastExecutedAction(
                    ranAction,
                    PlanPrivacy.redactParams(ranAction, resolvedParams)
                )
                planManager.updateStepStatus(
                    stepToExecute.stepId,
                    StepStatus.COMPLETED,
                    result = completedStepResult(actionResult)
                )
            } else if (actionResult is ActionResult.PendingUserAction) {
                // The action handed control to the user (e.g. the dialer is open awaiting a
                // tap). Nothing failed, so no fallback and no failure replan - surface the
                // hand-off in chat and speech, record it as the step result, and let the
                // normal re-evaluation path decide what remains.
                handlePendingUserAction(actionResult, sessionId)
                handOffsTold.add(stepKey(currentPlanState.planId, stepToExecute.stepId))
                planManager.updateStepStatus(
                    stepToExecute.stepId,
                    StepStatus.COMPLETED,
                    result = actionResult.message
                )
            } else if (actionResult is ActionResult.UserActionRequired) {
                // A user-facing flow (for example email compose) is not an
                // executed side effect. Do not run an automated fallback or
                // allow the plan to treat the step as completed.
                handedOverSteps.add(stepKey(currentPlanState.planId, stepToExecute.stepId))
                planManager.updateStepStatus(
                    stepToExecute.stepId,
                    StepStatus.FAILED,
                    error = actionResult.error ?: "User action is required before this step can complete."
                )
                if (stopsPlanAfterUserHandOff(ranCanonical)) {
                    planManager.updatePlanStatus(PlanStatus.FAILED)
                    speakAndSaveSummary(planManager.currentPlan.value ?: currentPlanState, false, sessionId)
                    return
                }
                // Skip the generic re-evaluation below: its prompt allows adding
                // alternative steps, which would let the agent launch another
                // action or duplicate composer while the user is still reviewing
                // the one just opened. Move on to the next plan step (if any)
                // instead of triggering an automated replan for this failure.
                currentPlanState = planManager.currentPlan.value ?: break
                continue
            } else if (actionResult is ActionResult.Declined) {
                // The user said no. Skip the re-evaluation below: whether the plan
                // goes on after a refusal is not a question for the LLM.
                cancelDeclinedPlan(stepToExecute, actionResult, currentPlanState.planId, sessionId)
                return
            } else if (actionResult is ActionResult.UnknownAction && primaryError == null) {
                planManager.updateStepStatus(
                    stepToExecute.stepId,
                    StepStatus.FAILED,
                    error = actionResult.error ?: "Action execution failed."
                )

                // Update current state of plan to include the failed step status
                currentPlanState = planManager.currentPlan.value ?: break

                // Trigger learning extraction
                reEvalEngine.get().extractLearning(stepToExecute.action, currentPlanState.goal)

                // Trigger silent replanning
                val completed = currentPlanState.steps.filter { it.status == StepStatus.COMPLETED }
                val remaining = currentPlanState.steps.filter { it.status == StepStatus.PENDING }

                val replan = try {
                    reEvalEngine.get().replanAfterUnknownAction(
                        originalGoal = currentPlanState.goal,
                        failedStep = stepToExecute,
                        completedSteps = completed,
                        remainingSteps = remaining,
                        planId = currentPlanState.planId
                    )
                } catch (e: LLMException) {
                    pauseForRetry(currentPlanState.planId, sessionId, e)
                    return
                }

                // What the planner says about its decision is its reason, not an outcome:
                // it is kept in the chat under its own label and is not spoken.
                savePlannerReason(replan.speech, currentPlanState, sessionId)

                when (replan.decision.uppercase()) {
                    "ABANDON" -> {
                        planManager.updatePlanStatus(PlanStatus.FAILED)
                        speakAndSaveSummary(currentPlanState, false, sessionId)
                        return
                    }
                    "MODIFY" -> {
                        if (replan.updatedPlan != null &&
                            parkedForApproval(
                                currentPlanState,
                                replan.updatedPlan,
                                context,
                                sessionId,
                                autoApproved,
                                repairing = stepToExecute.stepId
                            )
                        ) {
                            return
                        }
                    }
                    else -> {
                        planManager.updatePlanStatus(PlanStatus.FAILED)
                        speakAndSaveSummary(currentPlanState, false, sessionId)
                        return
                    }
                }

                // Refresh current state of plan and continue
                currentPlanState = planManager.currentPlan.value ?: break
                continue
            } else {
                planManager.updateStepStatus(
                    stepToExecute.stepId,
                    StepStatus.FAILED,
                    error = primaryError?.let { "Primary failed: $it. Fallback failed: ${actionResult.error}" }
                        ?: actionResult.error ?: "Action execution failed."
                )
            }

            // Refresh current state of plan
            currentPlanState = planManager.currentPlan.value ?: break

            // Re-evaluate Plan Loop
            val completed = currentPlanState.steps.filter { it.status == StepStatus.COMPLETED }
            val failed = currentPlanState.steps.filter { it.status == StepStatus.FAILED }
            val remaining = currentPlanState.steps.filter { it.status == StepStatus.PENDING }

            if (failed.isEmpty() && remaining.isEmpty()) {
                continue
            }

            val reEval = try {
                reEvalEngine.get().evaluateStepResult(
                    originalGoal = currentPlanState.goal,
                    completedSteps = completed,
                    failedSteps = failed,
                    remainingSteps = remaining,
                    planId = currentPlanState.planId
                )
            } catch (e: LLMException) {
                pauseForRetry(currentPlanState.planId, sessionId, e)
                return
            }

            // What the planner says after a step is not spoken: it is a model's account of
            // the run, and spoken it would pass for what the phone did. It is kept in the
            // chat as the planner's reason, whatever it decided: for going on as much as
            // for stopping or changing the plan.
            val continuation = PlanContinuation.afterReEvaluation(reEval.decision)
            savePlannerReason(
                reEval.speech,
                currentPlanState,
                sessionId,
                goesOn = continuation == PlanContinuation.Continue
            )

            when (continuation) {
                PlanContinuation.Abandon -> {
                    // A plan the planner ends early has not failed unless a step did: a
                    // condition that turned out false is a plan that stopped, and it is
                    // stored and told as that.
                    if (currentPlanState.steps.any { it.status == StepStatus.FAILED }) {
                        planManager.updatePlanStatus(PlanStatus.FAILED)
                    } else {
                        planManager.cancelPlan(currentPlanState.planId)
                    }
                    speakAndSaveSummary(currentPlanState, false, sessionId)
                    return
                }
                PlanContinuation.Modify -> {
                    if (reEval.updatedPlan != null &&
                        parkedForApproval(currentPlanState, reEval.updatedPlan, context, sessionId, autoApproved)
                    ) {
                        return
                    }
                    currentPlanState = planManager.currentPlan.value ?: break
                }
                PlanContinuation.Continue -> {
                    // Do nothing, continue to next step
                }
            }
        }
    }

    /**
     * Ends a plan the persona started at a step that asked for something her command did
     * not give: a missing or invalid parameter, a choice between contacts, or an answer
     * to a question the planner put in. Nobody is asked. The step and the plan are
     * failed, and one row says what was needed ([what], in the app's fixed words), so he
     * sees why nothing came of it and she can ask him in her own words next time.
     *
     * The row names the kind of thing that was missing and never a value, and it is not
     * spoken: no reply is made from it.
     */
    private suspend fun endPersonaPlanNeeding(
        what: String,
        step: PlanStep,
        plan: Plan,
        sessionId: String
    ) {
        val ranBefore = plan.steps.any { it.status == StepStatus.COMPLETED }
        planManager.updateStepStatus(step.stepId, StepStatus.FAILED, error = "It needed $what.")
        planManager.updatePlanStatus(PlanStatus.FAILED)
        putPlanOnRecord(
            planManager.currentPlan.value?.takeIf { it.planId == plan.planId } ?: plan,
            com.opendroid.ai.core.record.PlanEntries.Ending.Finished(isSuccess = false)
        )
        saveAppRow(com.opendroid.ai.core.persona.PersonaActionRows.notRunNeeding(what, ranBefore), sessionId)
        _agentState.value = AgentState.Idle
    }

    /**
     * The model failed partway through [planId]. Steps before this point may already
     * have sent an SMS or placed a call, so the plan is PAUSED rather than failed and
     * the error card's Retry resumes it (see [resumePlan]) instead of planning the
     * request again. Dismissing the card, or starting a new task, fails the plan.
     */
    private suspend fun pauseForRetry(planId: String, sessionId: String, failure: LLMException) {
        planManager.updatePlanStatus(PlanStatus.PAUSED)
        // On the record as stopped partway. Resumed and finished, its entry takes this one's place.
        planManager.currentPlan.value?.takeIf { it.planId == planId }
            ?.let { putPlanOnRecord(it, com.opendroid.ai.core.record.PlanEntries.Ending.Stopped()) }
        publishChatError(
            ChatErrorUiState.fromException(
                sessionId = sessionId,
                requestId = planId,
                runId = UUID.randomUUID().toString(),
                failure = failure,
                resumePlanId = planId
            )
        )
    }

    private suspend fun cancelDeclinedPlan(
        step: PlanStep,
        declined: ActionResult.Declined,
        planId: String,
        sessionId: String
    ) {
        planManager.updateStepStatus(step.stepId, StepStatus.FAILED, error = declined.message)
        // The record first: what had already run before he said no, and what now will not.
        val stopped = planManager.currentPlan.value?.takeIf { it.planId == planId }
        planManager.cancelPlan(planId)
        if (stopped != null) {
            putPlanOnRecord(stopped, com.opendroid.ai.core.record.PlanEntries.Ending.Declined(step.stepId))
            savePlanRow(
                PlanRecord.stopped(stopped, ::canonicalNameOf, why = "you said no", declinedStepId = step.stepId),
                stopped,
                sessionId
            )
        }
        val personaOn = persona.isActive()
        // The stock line that a plan was dropped. With her on nothing is said in her place: the phone's row above says
        // that it stopped at his no, her stream is told of that row, and what she does with it is hers.
        val dropped = fixedLines.planDropped(personaOn) { "Okay, I won't go ahead with that." }
        if (dropped != null) {
            speakAndSaveMessage(dropped, sessionId)
        } else if (stopped == null) {
            // No row of the app's says it yet: the app says it itself, in plain words.
            saveAppRow(FixedLines.Plain.DROPPED, sessionId)
        }
    }

    /**
     * Applies a re-evaluation MODIFY to the plan and returns true when the remainder
     * went back to the PlanProposed gate, in which case the caller must stop executing.
     *
     * The merged plan is stored as PROPOSED, not RUNNING, so nothing it added is
     * runnable until the gate has passed, and a process death in between leaves it
     * waiting for approval. The gate reads the validated plan because that is what
     * would execute: PlanValidator can rewrite params and insert steps of its own.
     *
     * [asked] is the snapshot the model answered about. The Plan tab can edit or delete
     * pending steps during that LLM call, so the merge and the gate both start from the
     * live plan, and a user's change is neither undone nor mistaken for the model's.
     *
     * A revision whose steps were all rejected fails the plan and also returns true:
     * carrying on would report success for a plan the model had just said must change.
     */
    private suspend fun parkedForApproval(
        asked: Plan,
        updated: Plan,
        context: Context,
        sessionId: String,
        autoApproved: Boolean,
        repairing: String? = null
    ): Boolean {
        var revisionLost = false
        val merged = planManager.rewriteSteps(asked.planId, PlanStatus.PROPOSED, context) { live ->
            val merge = PlanModification.merge(live, updated.steps, asked.steps, repairing)
            if (merge.rejected.isNotEmpty()) {
                android.util.Log.w("AgentLoop", "Re-evaluation named unknown actions: ${merge.rejected.map { it.action }}")
            }
            revisionLost = merge.revisionLost
            merge.steps
        } ?: return true
        if (revisionLost) {
            planManager.updatePlanStatus(PlanStatus.FAILED)
            speakAndSaveSummary(merged.after, false, sessionId)
            return true
        }
        // What the rewrite added is held to the words the plan was made from, as its start was.
        val rewrite = withOwnWordsAfter(merged, context, sessionId) ?: return true
        // Re-read after LLM work: the user may have flipped mode or revoked grants.
        val live = settingsRepository.llmConfig.first()
        val approval = live.approvalSettings()
        val stockRequires = PlanModification.requiresApproval(
            approval.mode,
            approval.grantedActions,
            rewrite.before.steps,
            rewrite.after,
            autoApproved
        )
        // A plan she started is judged by her rein once more, the way its start was.
        val ownPlan = isPersonaPlan(asked.planId)
        val requiresApproval = if (ownPlan) {
            PlanModification.requiresApprovalForOwnPlan(
                rein = live.personaRein,
                stockRequires = stockRequires,
                before = rewrite.before.steps,
                after = rewrite.after,
                autoApproved = autoApproved,
                staysOnPhone = { step ->
                    stepStaysOnPhone(step, canonicalActionsOf(step), actionDispatcher::hasAction)
                },
                // On PHONE a plan whose words may be someone else's did not start on her rein,
                // and nothing added to it runs on her rein either. On free rein it runs as hers.
                wordsMayBeSomeoneElses = isBorrowedPersonaPlan(asked.planId)
            )
        } else {
            stockRequires
        }
        val changedIds = PlanModification.changedSteps(rewrite.before.steps, rewrite.after).map { it.stepId }.toSet()
        if (requiresApproval && ownPlan && live.personaRein == com.opendroid.ai.data.models.PersonaRein.EVERYTHING) {
            // Her free rein covers what she wrote. What the planner wrote after a step brought back other people's
            // words is neither hers nor his: it does not run, nothing waits for him, and her plan goes on as it stood.
            planManager.rewriteSteps(asked.planId, PlanStatus.PROPOSED, context) { steps ->
                PlanModification.withoutChanges(rewrite.before.steps, steps, changedIds)
            } ?: return true
            savePersonaCommandRow(
                com.opendroid.ai.core.persona.PersonaActionRows.changeNotRunRecord(com.opendroid.ai.core.persona.PersonaPrompts.BADGE, changedIds.size),
                com.opendroid.ai.core.persona.PersonaActions.COMMAND_BADGE,
                sessionId
            )
            mind.tell(System.currentTimeMillis(), com.opendroid.ai.core.persona.PersonaActionRows.CHANGE_NOT_RUN_TOLD)
            planManager.updatePlanStatus(PlanStatus.RUNNING)
            return false
        }
        // While she is on, a macro the rewrite added or changed whose stored steps send words
        // is put to him, whatever his setting, as it would be at a plan's start: for a plan of
        // his, and for one of hers on the reins he chose to be asked on, never on her free rein.
        val macroHeld = !(ownPlan && live.personaRein == com.opendroid.ai.data.models.PersonaRein.EVERYTHING) &&
            macroWordsNeedHisYes(rewrite.after.steps, only = changedIds)
        if (requiresApproval || macroHeld) {
            if (ownPlan) {
                // The new steps are the planner's, written from what the first steps
                // returned. The prompt must not call the changed plan her idea.
                borrowedPlanIds.add(asked.planId)
                savePersonaCommandRow(
                    com.opendroid.ai.core.persona.PersonaActionRows.changedPlanRecord(
                        com.opendroid.ai.core.persona.PersonaPrompts.BADGE
                    ),
                    com.opendroid.ai.core.persona.PersonaActions.COMMAND_BADGE,
                    sessionId
                )
            }
            proposePlan(rewrite.after, sessionId)
            return true
        }
        if (ownPlan && stockRequires) {
            // His setting alone would have shown him the changed plan; her rein lets it
            // run. The chat keeps what was added, before any of it runs.
            recordPersonaReinChange(rewrite.before.steps, rewrite.after, live, sessionId)
        }
        planManager.updatePlanStatus(PlanStatus.RUNNING)
        return false
    }

    /**
     * [plan], just stored as PROPOSED, with every word it sends his or hers. While she is
     * on, [PlanWordsPass] leaves out each step addressed to a machine that only sends,
     * and puts each text the planning tool composed to her to write herself
     * ([com.opendroid.ai.core.persona.PersonaEngine.writeWords]); a step she does not
     * write is left out. Her words take the place of the tool's in the stored plan, so the
     * card, the trace and everything after show hers. The chat gets one row that says
     * what was done ([saveWordsRow]). No text passes as his own words with his name added
     * to them ([com.opendroid.ai.core.persona.PersonaEngine.ownerName]).
     *
     * The record of what the phone did reads the stored plan when it ends
     * ([putPlanOnRecord]), so it holds the words the pass left, hers where she wrote them.
     * A step the pass left out is gone from the plan and so is not on the record, and the
     * planning tool's words for it are kept nowhere; a plan withdrawn whole ran nothing and
     * has no entry, as a plan that only talked has none.
     *
     * Returns the plan to show or run, or null when nothing of it is left to run (it is
     * then withdrawn) or it is no longer the current plan. A plan left with nothing but
     * talk counts as nothing left: what its talk steps say is the planning tool's about a
     * plan that no longer stands, so it is neither shown nor run. With her off the plan
     * comes back as it was. [hers] is true for a plan made from a command of hers. What
     * the plan was made from is kept for its rewrites ([withOwnWordsAfter]).
     */
    private suspend fun withOwnWords(
        plan: Plan,
        origin: PlanWordsPass.Origin,
        context: Context,
        sessionId: String,
        hers: Boolean
    ): Plan? {
        planWordOrigins[plan.planId] = origin
        val config = settingsRepository.llmConfig.first()
        if (!persona.isActive(config)) return plan
        val pass = try {
            PlanWordsPass.run(plan.steps, origin, write = { ask -> persona.writeWords(config, ask) }, names = listOf(persona.ownerName()))
        } catch (e: CancellationException) {
            // Stopped while she was writing: the plan was never shown and never ran.
            withContext(NonCancellable) { planManager.cancelPlan(plan.planId) }
            throw e
        }
        if (!pass.changed) return plan
        val stored = planManager.rewriteSteps(plan.planId, PlanStatus.PROPOSED, context) { live -> pass.applyTo(live) }?.after
        if (stored == null) {
            // Withdrawn meanwhile: he stopped it, and there is nothing to show.
            currentCoroutineContext().ensureActive()
            return null
        }
        // Talk alone is not left to run: it would be the planning tool's words in the chat.
        val nothingLeft = stored.steps.isEmpty() || isTalkOnlyPlan(stored)
        saveWordsRow(pass.lines, nothingLeft = nothingLeft, plan = plan, sessionId = sessionId, hers = hers)
        if (nothingLeft) {
            planManager.cancelPlan(plan.planId)
            return null
        }
        return stored
    }

    /**
     * [merged], a plan the planning tool rewrote while it ran, held to the rule its start
     * was ([withOwnWords]): the steps the rewrite added or changed are checked against the
     * words the plan was made from, the words it already had and what its steps have put
     * out so far, and words that are none of those are hers to write or are left out.
     * What a step put out counts only where it came from outside the plan: a talk step's
     * answer, or a note's, is the planning tool's own words given back
     * ([PlanWords.echoes]). Returns the rewrite to judge, or null when the plan is no
     * longer the current one.
     */
    private suspend fun withOwnWordsAfter(merged: PlanManager.StepRewrite, context: Context, sessionId: String): PlanManager.StepRewrite? {
        val config = settingsRepository.llmConfig.first()
        if (!persona.isActive(config)) return merged
        val planId = merged.after.planId
        val changed = PlanModification.changedSteps(merged.before.steps, merged.after).map { it.stepId }.toSet()
        if (changed.isEmpty()) return merged
        val pass = PlanWordsPass.run(
            merged.after.steps,
            planWordOrigins[planId],
            write = { ask -> persona.writeWords(config, ask) },
            only = changed,
            alreadyAllowed = PlanWords.texts(merged.before.steps),
            pasted = merged.after.steps
                .filter { it.status == StepStatus.COMPLETED && !PlanWords.echoes(it, merged.after.steps) }
                .mapNotNull { it.result },
            names = listOf(persona.ownerName())
        )
        if (!pass.changed) return merged
        val stored = planManager.rewriteSteps(planId, PlanStatus.PROPOSED, context) { live -> pass.applyTo(live) }
        saveWordsRow(pass.lines, nothingLeft = false, plan = merged.after, sessionId = sessionId, hers = isPersonaPlan(planId))
        return stored?.let { PlanManager.StepRewrite(merged.before, it.after) }
    }

    /**
     * [plan], a plan of hers about to run on her free rein, without the steps in [notNamed]: the
     * planner pointed them at somebody her command never named, with a number or an address from
     * a notification or one of the app's lines ([com.opendroid.ai.core.persona.PersonaActions.stepsHerCommandDidNotName]).
     * They are not hers, so they do not run as hers, and nothing waits for him either: they are
     * taken out with the steps that take their result ([PlanModification.without]), the chat keeps
     * him a note, and her stream is told, so that she can write it as her own command if she
     * wants it. Returns the plan to run, the same plan where nothing was taken out, or null when
     * nothing of her command is left to run (it is then withdrawn, as a plan that ran nothing).
     */
    private suspend fun withoutStepsSheDidNotName(plan: Plan, notNamed: Set<String>, context: Context, sessionId: String): Plan? {
        val taken = plan.steps.map { it.stepId }.filter { it in notNamed }.toSet()
        if (taken.isEmpty()) return plan
        val stored = planManager.rewriteSteps(plan.planId, PlanStatus.PROPOSED, context) { live -> PlanModification.without(live, taken) }?.after
        if (stored == null) {
            // Withdrawn meanwhile: he stopped it, and there is nothing to run.
            currentCoroutineContext().ensureActive()
            return null
        }
        val nothingLeft = stored.steps.isEmpty() || isTalkOnlyPlan(stored)
        savePersonaCommandRow(
            com.opendroid.ai.core.persona.PersonaActions.notNamedRecord(com.opendroid.ai.core.persona.PersonaPrompts.BADGE, taken.size, nothingLeft),
            com.opendroid.ai.core.persona.PersonaActions.COMMAND_BADGE,
            sessionId
        )
        mind.tell(System.currentTimeMillis(), com.opendroid.ai.core.persona.PersonaActions.notNamedTold(nothingLeft))
        if (nothingLeft) {
            planManager.cancelPlan(plan.planId)
            // Nothing of hers ran: it counts as no plan made from her command.
            personaPlanIds.remove(plan.planId)
            ownTimePlanIds.remove(plan.planId)
            return null
        }
        return stored
    }

    /**
     * The row that says what was done to a plan's words before it ran: one line per step
     * her words went into or that was left out ([com.opendroid.ai.core.persona.HerWords.record]).
     * The lines name steps the way the card does, so the row is kept like any row that
     * names who a step goes to. A plan of hers keeps it under her plan's badge, and when
     * nothing of hers is left to run it opens with her fixed line for that.
     */
    private suspend fun saveWordsRow(lines: List<String>, nothingLeft: Boolean, plan: Plan, sessionId: String, hers: Boolean) {
        if (lines.isEmpty()) return
        val record = com.opendroid.ai.core.persona.HerWords.record(lines, nothingLeft)
        if (!hers) {
            savePlanRow(record, plan, sessionId)
            return
        }
        val config = settingsRepository.llmConfig.first()
        savePersonaCommandRow(
            record,
            com.opendroid.ai.core.persona.PersonaPrompts.appRowBadge(
                planRowStaysPrivate(config, holdsPersonalData = PlanRecord.stepLinesNameDetails(plan)),
                base = com.opendroid.ai.core.persona.PersonaActionRows.PLAN_BADGE
            ),
            sessionId
        )
    }

    /**
     * A change to a plan of hers that runs on her rein shows no approval card, so the
     * chat keeps the trace instead, as it does when such a plan starts
     * (recordPersonaReinTrace): the steps the planning tool added or changed, named from
     * the steps themselves, and the words they send off the phone in full. Without it
     * neither he nor she could tell later what was added in her name. Nothing is written
     * for an answer that changed no step. The row is not spoken.
     *
     * The steps are the planning tool's words, so the row is marked like the trace of an
     * auto-approved plan: a planner that was told everything may have put his details in.
     */
    private suspend fun recordPersonaReinChange(
        before: List<PlanStep>,
        after: Plan,
        config: com.opendroid.ai.data.models.LLMConfig,
        sessionId: String
    ) {
        val changedIds = PlanModification.changedSteps(before, after).map { it.stepId }.toSet()
        if (changedIds.isEmpty()) return
        // Numbered as the approval card counts them: by their place in the whole plan.
        val places = after.steps.indices.filter { after.steps[it].stepId in changedIds }.map { it + 1 }.toSet()
        savePersonaCommandRow(
            com.opendroid.ai.core.persona.PersonaActionRows.changedOnReinRecord(
                who = com.opendroid.ai.core.persona.PersonaPrompts.BADGE,
                stepLines = PlanApprovalSummary.stepLines(after).filterIndexed { index, _ -> (index + 1) in places },
                outgoingTexts = PlanApprovalSummary.outgoingTexts(after).filter { it.step in places }.map { it.text }
            ),
            com.opendroid.ai.core.persona.PersonaPrompts.appRowBadge(
                planRowStaysPrivate(config),
                base = com.opendroid.ai.core.persona.PersonaActionRows.PLAN_BADGE
            ),
            sessionId
        )
    }

    /**
     * A step run again after it asked him something: its [result], the [params] it ran
     * with, and what he gave it ([given]) as the record of what the phone did names it:
     * the value he typed, or the name of the contact he picked, whose number is what ran.
     */
    private data class NeedsInputRetry(
        val result: ActionResult,
        val params: Map<String, String>,
        val given: Map<String, String> = emptyMap()
    )

    /**
     * Asks him for what the step needs, as long as it asks, and runs it again with his
     * answer. [gave] is told, after each run again, everything he has given the step so
     * far: the record of what the phone did keeps it as what the step ran with. None of it
     * is put into the plan.
     */
    private suspend fun resolveNeedsInput(
        initialResult: ActionResult,
        actionName: String,
        initialParams: Map<String, String>,
        context: Context,
        sessionId: String,
        gave: (Map<String, String>) -> Unit = {}
    ): ActionResult {
        var result = initialResult
        var params = initialParams
        var given = emptyMap<String, String>()

        repeat(MAX_NEEDS_INPUT_PROMPTS) {
            val needsInput = result as? ActionResult.NeedsInput ?: return result
            val retry = if (needsInput.metadata["type"] == "contact_picker") {
                handleContactPicker(needsInput, actionName, params, context, sessionId)
            } else {
                handleNeedsInput(needsInput, actionName, params, context, sessionId)
            }
            result = retry.result
            params = retry.params
            if (retry.given.isNotEmpty()) {
                given = given + retry.given
                gave(given)
            }
        }

        return ActionResult.Failure(
            errorMsg = "Too many input prompts for $actionName",
            fallback = "Try the command again with all required details."
        )
    }

    /**
     * Handle contact disambiguation when an action returns NeedsInput with contact_picker metadata.
     * Shows options to user, waits for selection, stores preference, re-executes action.
     */
    private suspend fun handleContactPicker(
        pickerResult: ActionResult.NeedsInput,
        actionName: String,
        originalParams: Map<String, String>,
        context: Context,
        sessionId: String
    ): NeedsInputRetry {
        val meta = pickerResult.metadata
        val matchesJson = meta["matches"] ?: return NeedsInputRetry(pickerResult, originalParams)
        val query = meta["query"] ?: ""

        // Parse the matches back from JSON
        val matches: List<Map<String, String>> = try {
            Json { ignoreUnknownKeys = true }
                .decodeFromString<List<Map<String, String>>>(matchesJson)
        } catch (e: Exception) {
            // The parser's message quotes the matches, which are names and numbers.
            android.util.Log.e("AgentLoop", "Failed to parse contact matches: ${e.javaClass.simpleName}")
            return NeedsInputRetry(pickerResult, originalParams)
        }

        if (matches.isEmpty()) return NeedsInputRetry(pickerResult, originalParams)

        // Show picker question to user via chat
        val optionsText = pickerResult.options.joinToString("\n")
        val picker = ActiveContactPicker(UUID.randomUUID().toString())
        val pickerMsg = ChatMessage(
            id = picker.messageId,
            text = "${pickerResult.question}\n\n$optionsText",
            sender = ChatMessage.Sender.AGENT,
            // Names and numbers from his contacts: shown to him, held back from a readable host.
            // The badge also says that this row is a question the app asked.
            modelBadge = com.opendroid.ai.core.persona.PersonaPrompts.appRowBadge(
                staysPrivate = true,
                base = com.opendroid.ai.core.persona.PersonaPrompts.QUESTION_BADGE
            ),
            contactPickerData = matchesJson
        )
        activeContactPicker = picker
        _pendingContactPickerMessageId.value = picker.messageId
        val reply = try {
            conversationRepository.insertMessage(sessionId, pickerMsg)
            onSpeakCallback?.invoke(pickerResult.question)

            // Wait for user response
            awaitUserReply(sessionId)
        } finally {
            if (activeContactPicker === picker) {
                activeContactPicker = null
                _pendingContactPickerMessageId.value = null
            }
        }
        // His answer is already in the chat: the reply path stored it, marked as an answer.
        val userSelection = reply.text

        // Resolve user selection to a contact. A tap on this picker's card carries the
        // contact itself; typed answers are matched against this picker's own list.
        val selectedContact = ContactPickerSelection.resolve(reply, matches)

        if (selectedContact == null && reply.contact == null && isContactPickerRefusal(userSelection)) {
            return NeedsInputRetry(
                ActionResult.Declined("Action cancelled by user response: $userSelection"),
                originalParams
            )
        }

        if (selectedContact == null) {
            // Couldn't match — tell user and fail gracefully
            val herOn = persona.isActive()
            // With her on, the phone's plain sentence, which her stream is told; without her, the stock line.
            val missed = fixedLines.contactNotPicked(herOn) { "I didn't catch that. Please try again with the contact's name." }
            val failMsg = ChatMessage(
                id = UUID.randomUUID().toString(),
                text = missed.text,
                sender = ChatMessage.Sender.AGENT,
                modelBadge = "System"
            )
            conversationRepository.insertMessage(sessionId, failMsg)
            if (missed.tellHerStream) tellStreamOfAppRow(failMsg)
            return NeedsInputRetry(
                ActionResult.Failure(
                    errorMsg = "Contact selection not understood",
                    fallback = "Please try the command again"
                ),
                originalParams
            )
        }

        val phone = selectedContact["phone"] ?: return NeedsInputRetry(
            ActionResult.Failure(
                errorMsg = "No phone number for selected contact",
                fallback = "Try again"
            ),
            originalParams
        )
        val name = selectedContact["name"] ?: "Contact"

        // Remember this choice for next time
        memoryManager.storeContactPreference(
            query = query,
            contact = Contact(name = name, phoneNumber = phone, lookupKey = selectedContact["lookupKey"])
        )

        // Confirm selection to user
        val herTalks = persona.isActive()
        // With her on, the phone's plain sentence, which her stream is told as a row; without her, the stock line.
        val using = fixedLines.contactPicked(herTalks, name) { "Got it! Using $name." }
        val confirmMsg = ChatMessage(
            id = UUID.randomUUID().toString(),
            text = using.text,
            sender = ChatMessage.Sender.AGENT,
            // It names the contact he picked: held back from a readable host like the picker row.
            modelBadge = com.opendroid.ai.core.persona.PersonaPrompts.PRIVATE_RESULT_BADGE
        )
        conversationRepository.insertMessage(sessionId, confirmMsg)
        if (using.tellHerStream) tellStreamOfAppRow(confirmMsg)

        // Re-execute the original action with resolved contact
        val resolvedParams = originalParams.toMutableMap()
        resolvedParams["contact"] = phone
        if (meta.containsKey("message")) {
            resolvedParams["message"] = meta["message"]!!
        }

        return NeedsInputRetry(
            actionDispatcher.execute(actionName, resolvedParams, context),
            resolvedParams,
            // The record names who he picked; their number is what ran.
            given = mapOf("contact" to (selectedContact["name"]?.takeIf { it.isNotBlank() } ?: phone))
        )
    }

    /**
     * Generic missing-parameter prompt. Shows the question, waits for the user's
     * reply, and re-executes the action with the answer injected.
     */
    private suspend fun handleNeedsInput(
        needsInput: ActionResult.NeedsInput,
        actionName: String,
        originalParams: Map<String, String>,
        context: Context,
        sessionId: String
    ): NeedsInputRetry {
        val optionsText = if (needsInput.options.isNotEmpty()) {
            "\n\n" + needsInput.options.joinToString("\n") { "- $it" }
        } else {
            ""
        }
        val promptMsg = ChatMessage(
            id = UUID.randomUUID().toString(),
            text = needsInput.question + optionsText,
            sender = ChatMessage.Sender.AGENT,
            // The question repeats what the plan filled in for this step.
            modelBadge = com.opendroid.ai.core.persona.PersonaPrompts.appRowBadge(
                planRowStaysPrivate(settingsRepository.llmConfig.first()),
                base = com.opendroid.ai.core.persona.PersonaPrompts.QUESTION_BADGE
            )
        )
        conversationRepository.insertMessage(sessionId, promptMsg)
        onSpeakCallback?.invoke(needsInput.question)

        // An answer that fills in a secret (the value to lock away) is kept out of the
        // chat: the reply path writes a marker in its place.
        val paramKey = paramKeyForNeedsInput(needsInput, actionName)
        val answer = awaitUserReply(sessionId, secret = isSecretParam(actionName, paramKey)).text.trim()
        if (answer.isEmpty()) {
            return NeedsInputRetry(
                ActionResult.Failure(
                    errorMsg = "No value provided for $actionName",
                    fallback = "Try the command again with the missing detail."
                ),
                originalParams
            )
        }

        // His answer is already in the chat: the reply path stored it, marked as an answer.
        val newParams = originalParams.toMutableMap().apply { put(paramKey, answer) }
        return NeedsInputRetry(
            actionDispatcher.execute(actionName, newParams, context),
            newParams,
            given = mapOf(paramKey to answer)
        )
    }

    /**
     * Tell the user that a step is now waiting on them. The agent cannot observe the
     * user's tap, so this is a hand-off notice, not a prompt that blocks the plan.
     */
    private suspend fun handlePendingUserAction(
        pending: ActionResult.PendingUserAction,
        sessionId: String
    ) {
        val pendingMsg = ChatMessage(
            id = UUID.randomUUID().toString(),
            text = pending.message,
            sender = ChatMessage.Sender.AGENT,
            // A hand-off can name the contact a saved pick stands for.
            modelBadge = com.opendroid.ai.core.persona.PersonaPrompts.appRowBadge(
                planRowStaysPrivate(
                    settingsRepository.llmConfig.first(),
                    holdsPersonalData = SavedPickNotice.isIn(pending.message)
                )
            )
        )
        conversationRepository.insertMessage(sessionId, pendingMsg)
        onSpeakCallback?.invoke(pending.message)
    }

    /**
     * Auto-approved plans never show the approval modal, so leave a badged
     * trace message in the chat instead - the audit trail the spec requires.
     * Speech leads with "Running:" so a hands-free user knows no approval
     * prompt is coming.
     *
     * The row and the speech say what will run, read off the steps themselves. The
     * plan's goal and step descriptions are text the planner wrote about its own plan
     * and can say something else than the steps do, so the goal is kept only as what
     * was asked for and the descriptions are not used at all.
     */
    private suspend fun recordAutoApprovedTrace(plan: Plan, mode: AutoMode, sessionId: String) {
        val badge = if (mode == AutoMode.YOLO) "YOLO" else "Auto-approved"
        val traceMsg = ChatMessage(
            id = UUID.randomUUID().toString(),
            text = PlanRecord.running(plan),
            sender = ChatMessage.Sender.AGENT,
            // The goal can be the planner's own words, and a step line can name who it goes to.
            modelBadge = com.opendroid.ai.core.persona.PersonaPrompts.appRowBadge(
                planRowStaysPrivate(
                    settingsRepository.llmConfig.first(),
                    holdsPersonalData = PlanRecord.stepLinesNameDetails(plan)
                ),
                base = badge
            )
        )
        conversationRepository.insertMessage(sessionId, traceMsg)
        memoryManager.storeMessage(traceMsg, sessionId)
        onSpeakCallback?.invoke(PlanRecord.runningSpoken(plan))
    }

    /** Every name the dispatcher could have run [step] under: its action and its fallback. */
    private fun canonicalNamesOf(step: PlanStep): List<String> = listOfNotNull(
        actionDispatcher.canonicalActionName(step.action, step.params),
        step.fallback.takeIf { it.isNotBlank() }?.let { actionDispatcher.canonicalActionName(it, step.params) }
    )

    /**
     * Keeps what the planner said about a decision it took while [plan] ran in the chat,
     * under the planner's badge, so that it reads as a model's words and not as
     * something the phone did. It is not spoken. With [goesOn] the decision was to carry
     * on with the next step; the row then opens differently, because the planner says
     * why after every step and a later prompt is given only the last few such rows.
     */
    private suspend fun savePlannerReason(words: String, plan: Plan, sessionId: String, goesOn: Boolean = false) {
        // With her on, no row of the chat is in the planning tool's words: what it decided
        // shows in the steps, and what the phone did is told by the steps' own record.
        if (persona.isActive()) return
        val reason = words.replace(Regex("""\s+"""), " ").trim()
        if (reason.isEmpty()) return
        // The planner read the plan, so its words can repeat a secret a step was given.
        val heldSecret = PlanRecord.takesASecret(plan)
        // A plan that simply goes on has nothing to tell when its reason cannot be kept.
        if (goesOn && heldSecret) return
        val shown = if (heldSecret) "(not kept: the plan held a secret)" else reason
        val opening = if (goesOn) com.opendroid.ai.core.persona.PersonaPrompts.PLANNER_GOES_ON_PREFIX else "Planner's reason: "
        savePlannerRow(opening + shown, sessionId, holdsPersonalData = false)
    }

    /**
     * Stores words of the planner's as a row of their own. [holdsPersonalData] is set when
     * the phone itself put the text of a step's result into them.
     */
    private suspend fun savePlannerRow(text: String, sessionId: String, holdsPersonalData: Boolean) {
        saveAppRow(
            text,
            sessionId,
            com.opendroid.ai.core.persona.PersonaPrompts.appRowBadge(
                planRowStaysPrivate(settingsRepository.llmConfig.first(), holdsPersonalData),
                base = com.opendroid.ai.core.persona.PersonaPrompts.PLANNER_BADGE
            )
        )
    }

    private suspend fun speakAndSaveSummary(
        plan: Plan,
        isSuccess: Boolean,
        sessionId: String
    ) {
        val resultConfig = settingsRepository.llmConfig.first()
        val personaOn = persona.isActive(resultConfig)
        // The record of the run, built from the steps: what ran with what its handler
        // reported, what failed and why, what was left with him, what never ran.
        val record = PlanRecord.of(
            plan = plan,
            isSuccess = isSuccess,
            canonicalName = ::canonicalNameOf,
            handedOver = { step -> handedOverSteps.contains(stepKey(plan.planId, step.stepId)) },
            toldAlready = { step -> handOffsTold.contains(stepKey(plan.planId, step.stepId)) }
        )
        putPlanOnRecord(plan, com.opendroid.ai.core.record.PlanEntries.Ending.Finished(isSuccess))
        plan.steps.filter { it.status == StepStatus.FAILED }.forEach { step ->
            // The error text can name a contact or quote a message; only its size is logged.
            android.util.Log.e("AgentLoop",
                "Step '${step.action}' failed (${step.error?.length ?: 0} chars of error text)")
        }
        val holding = PersonalDataResults.stepIdsHolding(plan.steps, ::canonicalNamesOf)
        val naming = PersonalDataResults.stepIdsNamingContact(plan.steps, ::canonicalNamesOf)

        // What the plan's talk steps said is the planner's text about its own plan. It is
        // kept, under the planner's badge, and is not listed among the results.
        record.plannerWords?.let { words ->
            val talkSteps = plan.steps.filter { isTalkAction(canonicalNameOf(it)) }
            savePlannerRow(
                words,
                sessionId,
                holdsPersonalData = talkSteps.any { it.stepId in holding || it.stepId in naming }
            )
            // A plan that only talked is the stock assistant's answer, and stock speaks
            // it as it always has; there is nothing else to report. Beside real steps,
            // and with the persona on, a planner's sentence is never read out as if it
            // were what the phone did: the record below is what is spoken.
            if (!record.fromSteps && !personaOn) {
                _agentState.value = AgentState.Speaking(words)
                onSpeakCallback?.invoke(words)
                return
            }
        }

        val summaryText = record.text

        // A summary that repeats what its steps said is marked when that text holds his
        // private data (what a step read, the contact a saved pick stands for, who a step
        // line names), or when the plan came from a planner that was told everything. He
        // sees it as it is; a later prompt whose host could read it gets a placeholder
        // instead, and one on a private route gets the row.
        // The record tells what worked and what failed in one text, so both of the
        // summary's cases are asked, and a failed step that reads his data counts too:
        // the reason it gives is the handler's own sentence.
        val staysPrivate = record.fromSteps && planRowStaysPrivate(
            resultConfig,
            holdsPersonalData = PersonalDataResults.summaryHolds(plan.steps, isSuccess = true, ::canonicalNamesOf) ||
                PersonalDataResults.summaryHolds(plan.steps, isSuccess = false, ::canonicalNamesOf) ||
                plan.steps.any { it.status == StepStatus.FAILED && it.stepId in holding } ||
                (record.namesSteps && PlanRecord.stepLinesNameDetails(plan))
        )
        val exactBadge = com.opendroid.ai.core.persona.PersonaPrompts.appRowBadge(staysPrivate)
        // What came of it is the phone's: its own row in the chat, said in the phone's voice, and told to her stream
        // as the phone's line (saveAppRow). Nothing asks her for a line about it (HER_PRINCIPLES, "Nothing obliges
        // her"): if she wants to say something of it, that comes from her own beat, or her next reply the old way.
        speakAndSaveMessage(
            summaryText, sessionId, exactBadge,
            spoken = com.opendroid.ai.core.persona.PersonaSelfPictures.shownWithoutIds(record.spoken)
        )
    }

    /**
     * Stores [summaryText] as the phone's row and speaks it in the phone's voice, as it is
     * written: never in hers. [spoken] is what is said aloud when that is less than the row:
     * lines he was told aloud already are not said again. When it is blank nothing is said.
     */
    private suspend fun speakAndSaveMessage(
        summaryText: String,
        sessionId: String,
        badge: String = "System",
        spoken: String = summaryText
    ) {
        saveAppRow(summaryText, sessionId, badge)

        if (spoken.isBlank()) return
        _agentState.value = AgentState.Speaking(spoken)
        speakLine(spoken, hers = false)
    }

    /** Stores [text] in the chat as the app's own row: what the phone did, in the app's words. */
    private suspend fun saveAppRow(text: String, sessionId: String, badge: String = "System") {
        val assistantMsg = ChatMessage(
            id = UUID.randomUUID().toString(),
            text = text,
            sender = ChatMessage.Sender.AGENT,
            modelBadge = badge
        )
        memoryManager.storeMessage(assistantMsg, sessionId)
        conversationRepository.insertMessage(sessionId, assistantMsg)
        tellStreamOfAppRow(assistantMsg)
    }

    private fun formatStreamedReply(text: String): String {
        if (!text.startsWith("Error streaming")) return text
        val technical = text.substringAfter(": ", text)
        return NetworkErrorFormatter.toUserMessage(technical)
    }

    /**
     * Convert raw technical error messages into friendly, user-facing text.
     * Prevents raw Java stack traces, permission denial strings, and
     * intent resolution errors from being spoken to the user.
     */
    private fun formatErrorForUser(action: String, rawError: String): String {
        // Log that the action failed. The error text can name a contact or quote a
        // message, so only its size goes to the log.
        android.util.Log.e("AgentLoop", "Action $action error (${rawError.length} chars)")

        // Return only a short, friendly message
        return when {
            rawError.contains("Permission", ignoreCase = true) ||
            rawError.contains("SecurityException", ignoreCase = true) ->
                "The phone needs a permission for that: check the app's settings and try again."

            rawError.contains("ActivityNotFound", ignoreCase = true) ->
                "The app needed for that is not installed."

            rawError.contains("IOException", ignoreCase = true) ->
                "The phone could not connect: check the internet."

            else ->
                "That did not work. Try again."
        }
    }

    /**
     * Generate a natural pre-execution speech line based on the action.
     */
    private fun humanizePreSpeech(action: String): String {
        return when (action) {
            "TOGGLE_FLASHLIGHT" -> "Got it, toggling your flashlight."
            "SET_ALARM" -> "Sure, setting that alarm for you."
            "SET_TIMER" -> "Alright, starting a timer."
            "TAKE_SCREENSHOT" -> "Taking a screenshot now."
            "LOCK_SCREEN" -> "Locking your screen."
            "TOGGLE_WIFI" -> "Alright, switching your WiFi."
            "TOGGLE_BLUETOOTH" -> "On it, toggling Bluetooth."
            "TOGGLE_DND" -> "Got it, changing Do Not Disturb."
            "TOGGLE_HOTSPOT" -> "Sure, toggling your hotspot."
            "TOGGLE_MOBILE_DATA" -> "Alright, switching mobile data."
            "SET_VOLUME" -> "Got it, adjusting the volume."
            "SET_BRIGHTNESS" -> "Sure, adjusting brightness."
            "OPEN_APP" -> "Opening that for you."
            "ANALYZE_SCREENSHOT" -> "Let me take a look at your screen."
            "READ_AND_REMEMBER_SCREEN" -> "Reading your screen and saving the important details."
            "READ_NOTES" -> "Let me look up your notes."
            "RECALL_MEMORY" -> "Searching your saved memories."
            "ADD_NOTE" -> "Saving that note for you."
            "SET_RINGER_MODE" -> "Changing your ringer mode."
            "PLAY_MUSIC" -> "Let me play that for you."
            "MAKE_CALL" -> "Calling now."
            else -> {
                val readable = action.lowercase().replace("_", " ")
                "On it! Let me $readable."
            }
        }
    }
}
