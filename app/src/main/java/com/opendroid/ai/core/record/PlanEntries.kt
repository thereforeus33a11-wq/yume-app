package com.opendroid.ai.core.record

import com.opendroid.ai.actions.ActionAutoMapper
import com.opendroid.ai.core.agent.ActionSchema
import com.opendroid.ai.core.agent.PlanApprovalSummary
import com.opendroid.ai.core.agent.PlanPrivacy
import com.opendroid.ai.core.agent.PlanRecord
import com.opendroid.ai.core.agent.isTalkAction
import com.opendroid.ai.core.memory.ExecutionHistoryPrivacy
import com.opendroid.ai.data.models.Plan
import com.opendroid.ai.data.models.PlanStep
import com.opendroid.ai.data.models.StepStatus

/**
 * The record's entry for one run of steps: a plan of his or hers, a macro or a routine,
 * or a plan from the app's older history. Built from the steps as they stand when the run
 * has ended, the way [PlanRecord] builds the chat's row, and holding only what the record
 * may hold:
 *
 *  - Each step is its line from [PlanApprovalSummary] (the action and who or what it acts
 *    on), the action alone for a route that holds his details back, the app where it is
 *    known, the words it sent, and how it ended.
 *  - The words are [PlanApprovalSummary.outgoingTexts]: text a step sends to a person or a
 *    site, and the text the phone put on the clipboard (which he can paste anywhere), never
 *    one that stays in a store of the phone (a note, the secure store), never a secret
 *    parameter, and a value filled in from an earlier step's result is named as that
 *    ("[the answer to step 2]"), never quoted. The plan is redacted first
 *    ([PlanPrivacy.redactPlan]), so a secret quoted anywhere else in it is gone too.
 *  - A step is told as it ran ([AsRun]): the fallback that ran in its place, with the kind
 *    of the action that failed first, and the values he gave when it asked for one. A
 *    step kept back before the run began is told as not run, with why. A step that only
 *    saves a draft for his tap ([DRAFTS_FOR_HIM]: a post, a campaign's posts, replies to
 *    comments) is told as left open for him, never as done: nothing of it went out.
 *  - What a step returned is never kept: of a step that read his notifications, his screen
 *    or his mail, only that it ran. A failed reading step keeps no reason either, since a
 *    handler's error can quote what it read.
 *  - The plan's goal, its step descriptions and what its talk steps said are the planner's
 *    words about its own plan, not what the phone did: none of them is kept. Talk steps and
 *    the steps that only ask him something are left out.
 *
 * A run with no step left to record (a plan that only talked) has no entry.
 */
internal object PlanEntries {

    /** How a run ended, as the one who ran it saw it. */
    sealed interface Ending {
        /** It came to its end; [isSuccess] as the plan loop judged it. */
        data class Finished(val isSuccess: Boolean) : Ending

        /**
         * It was stopped while it ran, or paused partway: what ran is told, the rest is not
         * run. With [waitingForAnswer] the step under way was waiting for his answer, so it
         * had not run either.
         */
        data class Stopped(val waitingForAnswer: Boolean = false) : Ending

        /** It never got past the gate. [refused] when he said no to it or cancelled it. */
        data class NotRun(val refused: Boolean) : Ending

        /** He said no to the question of step [stepId] while it ran: that step and the rest did not run. */
        data class Declined(val stepId: String) : Ending
    }

    /**
     * What a step really ran as, where its plan's own step does not say it: the [action] of
     * the fallback that ran in its place, and the values he gave when the step asked for
     * them ([given], secrets left out), laid over its parameters.
     */
    data class AsRun(val action: String? = null, val given: Map<String, String> = emptyMap())

    private val autoMapper = ActionAutoMapper()

    // The action that puts its text where he can paste it anywhere: the record keeps that text.
    private const val CLIPBOARD = "COPY_TO_CLIPBOARD"
    private const val CLIPBOARD_TEXT = "text"

    /** The name a step's action runs under, as the approval card resolves it. */
    fun mappedName(step: PlanStep): String =
        (autoMapper.mapAction(step.action, step.params, emptySet()).mappedAction ?: step.action).trim().uppercase()

    /**
     * The entry for [plan], or null when it has no step to record.
     *
     * [start] is what was noted of who started it, why and how it was let through, and
     * [fallbackWho] is who is named when nothing was noted. [handedOver] is true for a
     * step that was left with him to finish (a draft waiting for his tap); [toldAlready]
     * for one that ended by handing the rest to him (a dialer open and waiting): both are
     * left open, never done. [wordsKept] is false for a step whose words are not to be
     * kept, such as a step from the older history whose words may quote what an earlier
     * step read. [ranAs] is how a step really ran where the plan does not say it ([AsRun]).
     * [endedAtMillis] is when the run ended; null when that is not known. [leftOut] holds
     * the steps that were kept back before the run began (a macro's step that switches
     * auto-reply, or one to a sender that only sends), by their index in [plan]'s steps,
     * with the plain reason: each is not run, for that reason, however the run ended.
     */
    fun of(
        plan: Plan,
        start: PlanStarts.Start?,
        ending: Ending,
        fallbackWho: Starter = Starter.HIM_CHAT,
        canonicalName: (PlanStep) -> String = ::mappedName,
        handedOver: (PlanStep) -> Boolean = { false },
        toldAlready: (PlanStep) -> Boolean = { false },
        wordsKept: (PlanStep) -> Boolean = { true },
        ranAs: (PlanStep) -> AsRun? = { null },
        id: String = plan.planId,
        atMillis: Long = plan.createdAt,
        endedAtMillis: Long? = null,
        leftOut: Map<Int, String> = emptyMap()
    ): PhoneLogEntry? {
        // Of a step whose fallback ran, the kind of the action that failed first.
        val firstTried = PlanApprovalSummary.stepLines(plan.copy(steps = plan.steps.map { it.copy(params = emptyMap()) }))
        val asRan = plan.steps.map { ranAs(it) }
        // Redacted as it was written and again as it ran: a fallback can count fewer of the
        // step's parameters as secret than the action it stands in for.
        val written = PlanPrivacy.redactPlan(plan)
        val ran = written.copy(
            steps = written.steps.mapIndexed { index, step ->
                val how = asRan[index] ?: return@mapIndexed step
                step.copy(action = how.action?.takeIf { it.isNotBlank() } ?: step.action, params = step.params + how.given)
            }
        )
        val safe = PlanPrivacy.redactPlan(ran)
        val lines = PlanApprovalSummary.stepLines(safe)
        val kinds = PlanApprovalSummary.stepLines(safe.copy(steps = safe.steps.map { it.copy(params = emptyMap()) }))
        val words = (PlanApprovalSummary.outgoingTexts(safe) + clipboardTexts(safe))
            .filter { it.text.trim() != ExecutionHistoryPrivacy.REDACTED }
            .groupBy { it.step - 1 }
        val declinedAt = (ending as? Ending.Declined)?.let { declined -> safe.steps.indexOfFirst { it.stepId == declined.stepId } }
            ?.takeIf { it >= 0 }

        val steps = safe.steps.mapIndexedNotNull { index, step ->
            val canonical = canonicalName(step)
            if (isTalkAction(canonical) || canonical in PlanRecord.ASKING_ACTIONS) return@mapIndexedNotNull null
            val reads = ActionSchema.readsPersonalData(canonical)
            // A plan that never got past the gate has run nothing, unless it was shown again
            // after a change while it ran: the steps that had run by then say so themselves.
            val (end, reason) = when {
                index in leftOut -> StepEnd.NOT_RUN to leftOut[index]
                declinedAt != null && index == declinedAt -> StepEnd.NOT_RUN to HE_SAID_NO
                declinedAt != null && index > declinedAt && step.status != StepStatus.COMPLETED -> StepEnd.NOT_RUN to null
                ending is Ending.Stopped && ending.waitingForAnswer && step.status == StepStatus.RUNNING -> StepEnd.NOT_RUN to null
                else -> endOf(step, canonical, reads, handedOver(step), toldAlready(step))
            }
            PhoneLogStep(
                line = lines.getOrElse(index) { step.action },
                kind = kinds.getOrElse(index) { step.action },
                app = appOf(canonical, step.params),
                words = if (wordsKept(step)) {
                    words[index].orEmpty().map { SentWords(it.param, it.text) }
                } else {
                    emptyList()
                },
                end = end,
                reason = reason,
                insteadOf = firstTried.getOrNull(index)
                    ?.takeIf { asRan[index]?.action?.isNotBlank() == true && step.action != plan.steps[index].action }
            ).bounded()
        }
        if (steps.isEmpty()) return null

        val how = when {
            ending is Ending.NotRun && ending.refused -> LetThrough.HIS_NO
            ending is Ending.NotRun -> null
            ending is Ending.Declined -> LetThrough.HIS_NO
            else -> start?.how
        }
        return PhoneLogEntry(
            id = id,
            at = atMillis,
            endedAt = endedAtMillis?.takeIf { it != atMillis },
            who = start?.who ?: fallbackWho,
            why = start?.why?.takeUnless { PlanRecord.takesASecret(plan) },
            letThrough = how,
            steps = steps,
            outcome = outcomeOf(steps, ending)
        ).bounded()
    }

    /**
     * The text each clipboard step of [plan] put on the clipboard, as its words. The card
     * does not count it as sent, but it is what the phone handed him to paste anywhere. A
     * value filled in from an earlier step is named as that, never quoted.
     */
    private fun clipboardTexts(plan: Plan): List<PlanApprovalSummary.OutgoingText> =
        plan.steps.mapIndexedNotNull { index, step ->
            if (mappedName(step) != CLIPBOARD || CLIPBOARD_TEXT in ActionSchema.sensitiveParamNames) return@mapIndexedNotNull null
            val mapping = autoMapper.mapAction(step.action, step.params, emptySet())
            val params = if (mapping.mappedAction != null) mapping.mappedParams else step.params
            params[CLIPBOARD_TEXT]?.takeIf(String::isNotBlank)?.let { text ->
                PlanApprovalSummary.OutgoingText(index + 1, CLIPBOARD_TEXT, PlanApprovalSummary.withStepAnswersNamed(text, plan.steps))
            }
        }

    /**
     * The actions that only save a draft for him to publish or send himself, with what the
     * record says of each that ran: publishing stays his tap (plan rule 5), so the step is
     * left open for him, and a post he publishes later goes on the record by itself.
     */
    internal val DRAFTS_FOR_HIM = mapOf(
        "SOCIAL_CREATE_POST" to "saved as a draft for him to publish",
        "SOCIAL_CREATE_CAMPAIGN" to "its posts were saved as drafts for him to publish",
        "SOCIAL_DRAFT_REPLIES" to "any replies it drafted wait for him to send"
    )

    private fun endOf(step: PlanStep, canonical: String, reads: Boolean, handedOver: Boolean, toldAlready: Boolean): Pair<StepEnd, String?> =
        when (step.status) {
            StepStatus.COMPLETED -> when {
                toldAlready -> StepEnd.LEFT_OPEN to PlanRecord.reason(step.result)
                canonical in DRAFTS_FOR_HIM -> StepEnd.LEFT_OPEN to DRAFTS_FOR_HIM.getValue(canonical)
                else -> StepEnd.DONE to null
            }
            StepStatus.FAILED -> when {
                handedOver -> StepEnd.LEFT_OPEN to PlanRecord.reason(step.error)
                step.error?.startsWith(BLOCKED) == true -> StepEnd.NOT_RUN to NEEDED_A_FAILED_STEP
                // A reading step's error can quote what it read.
                reads -> StepEnd.FAILED to null
                else -> StepEnd.FAILED to PlanRecord.reason(step.error)
            }
            StepStatus.RUNNING -> StepEnd.INTERRUPTED to null
            StepStatus.PENDING -> StepEnd.NOT_RUN to null
        }

    /**
     * How the whole run ended. Nothing run is [Outcome.NOT_RUN]. A run that was stopped,
     * or ended early with nothing failed, is [Outcome.STOPPED]. Then: all done, all failed,
     * something whose end is not known and nothing failed, done or failed with something
     * left open for him, and anything else is a part.
     */
    fun outcomeOf(steps: List<PhoneLogStep>, ending: Ending): Outcome {
        val ends = steps.map { it.end }
        val done = ends.count { it == StepEnd.DONE }
        val failed = ends.count { it == StepEnd.FAILED }
        val open = ends.count { it == StepEnd.LEFT_OPEN }
        val unknown = ends.count { it == StepEnd.UNKNOWN }
        return when {
            ends.all { it == StepEnd.NOT_RUN } -> Outcome.NOT_RUN
            StepEnd.INTERRUPTED in ends || ending is Ending.Stopped || ending is Ending.Declined ||
                ending is Ending.NotRun -> Outcome.STOPPED
            ending is Ending.Finished && !ending.isSuccess && failed == 0 && open == 0 && unknown == 0 -> Outcome.STOPPED
            done == ends.size -> Outcome.DONE
            unknown > 0 && failed == 0 && done + open + unknown == ends.size -> Outcome.UNKNOWN
            open > 0 && failed == 0 && done + open == ends.size -> Outcome.LEFT_OPEN
            failed > 0 && done == 0 && open == 0 -> Outcome.FAILED
            else -> Outcome.PARTLY
        }
    }

    /** The app a step acts in: the one it names, or the one its action always uses. */
    fun appOf(canonical: String, params: Map<String, String>): String? =
        APP_PARAMS.firstNotNullOfOrNull { params[it]?.trim()?.takeIf(String::isNotEmpty) }
            ?: ACTION_APPS[canonical]

    private val APP_PARAMS = listOf("appName", "app", "app_name", "packageName", "package")

    private val ACTION_APPS = mapOf(
        "SEND_WHATSAPP" to "WhatsApp",
        "SEND_WHATSAPP_GROUP" to "WhatsApp",
        "SEND_TELEGRAM" to "Telegram",
        "OPEN_TELEGRAM" to "Telegram",
        "SEND_SMS" to "Messages",
        "SEND_EMAIL" to "the email app",
        "MAKE_CALL" to "the phone app",
        "MAKE_VIDEO_CALL" to "the phone app",
        "PLAY_YOUTUBE" to "YouTube",
        "BOOK_UBER" to "Uber",
        "BOOK_OLA" to "Ola",
        "SEARCH_AMAZON" to "Amazon",
        "SEARCH_FLIPKART" to "Flipkart"
    )

    private const val BLOCKED = "Skipped: depends on failed step"
    private const val NEEDED_A_FAILED_STEP = "it needed a step that failed"
    private const val HE_SAID_NO = "he said no"
}
