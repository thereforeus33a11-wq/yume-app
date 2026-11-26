package com.opendroid.ai.core.record

import com.opendroid.ai.core.agent.PlanRecord
import com.opendroid.ai.data.models.Plan
import com.opendroid.ai.data.models.PlanStep
import com.opendroid.ai.data.models.StepStatus
import java.util.UUID

/**
 * Who a run of saved steps is ([SequenceRun]): a macro or a routine, by its name. The
 * executor that runs both is handed one by its caller, so that the run goes on the record
 * as what it is, with every step inside it.
 *
 * [leftOut] are the saved steps its caller kept back before the run began (a macro's step
 * that switches auto-reply, or one to a sender that only sends): the executor never sees
 * them, but the record tells them in their places, as not run and why.
 */
data class SequenceRun(val who: Starter, val name: String, val leftOut: List<LeftOut> = emptyList()) {

    /**
     * A saved [step] kept back before the run began: its [place] among the saved steps in
     * the order they run, counted from 1, and the plain [reason] it was kept back.
     */
    data class LeftOut(val place: Int, val step: PlanStep, val reason: String)

    companion object {
        fun macro(name: String, leftOut: List<LeftOut> = emptyList()) = SequenceRun(Starter.MACRO, name, leftOut)
        fun routine(name: String) = SequenceRun(Starter.ROUTINE, name)
    }
}

/** The entries of runs that are not plans of the chat loop: macros, routines and sends from the app's screens. */
internal object RunEntries {

    /**
     * The entry of one run of [run]'s saved steps, [steps] as they stand when it ended:
     * the steps the executor was given, in the order it runs them. The steps kept back
     * before the run ([SequenceRun.leftOut]) are put back in their places, as not run and
     * why. [handedOverStepId] is a step that left something open for him (a draft waiting
     * for his tap), which ends the run without being done. [fallbacks] are the fallback
     * actions that ran in the place of a step that failed, by step id. It started at
     * [atMillis] and ended at [endedAtMillis].
     */
    fun sequence(
        run: SequenceRun,
        steps: List<PlanStep>,
        ending: PlanEntries.Ending,
        handedOverStepId: String?,
        atMillis: Long,
        endedAtMillis: Long? = null,
        fallbacks: Map<String, String> = emptyMap()
    ): PhoneLogEntry? {
        val (all, keptBack) = withLeftOut(steps, run.leftOut)
        val plan = Plan(
            planId = "${run.who.name.lowercase()}-${UUID.randomUUID()}",
            goal = run.name,
            estimatedDuration = "",
            estimatedSteps = all.size,
            steps = all,
            createdAt = atMillis
        )
        return PlanEntries.of(
            plan = plan,
            start = PlanStarts.Start(who = run.who, why = run.name),
            ending = ending,
            fallbackWho = run.who,
            handedOver = { it.stepId == handedOverStepId },
            ranAs = { step -> fallbacks[step.stepId]?.let { PlanEntries.AsRun(action = it) } },
            endedAtMillis = endedAtMillis,
            leftOut = keptBack
        )
    }

    /**
     * [ran] with the steps of [leftOut] put back in their places, each as not yet run, and
     * the reason of each by its index in the list that comes back. A place past the end,
     * or one taken twice, puts the step after the ones before it, so no step is lost.
     */
    private fun withLeftOut(ran: List<PlanStep>, leftOut: List<SequenceRun.LeftOut>): Pair<List<PlanStep>, Map<Int, String>> {
        if (leftOut.isEmpty()) return ran to emptyMap()
        val waiting = ArrayDeque(leftOut.sortedBy { it.place })
        val all = ArrayList<PlanStep>(ran.size + leftOut.size)
        val reasons = HashMap<Int, String>()
        // Puts back every step kept back at the next place, or at any place before it.
        fun putBack(toTheEnd: Boolean) {
            while (waiting.isNotEmpty() && (toTheEnd || waiting.first().place <= all.size + 1)) {
                val out = waiting.removeFirst()
                reasons[all.size] = out.reason
                all += out.step.copy(status = StepStatus.PENDING, result = null, error = null)
            }
        }
        for (step in ran) {
            putBack(toTheEnd = false)
            all += step
        }
        putBack(toTheEnd = true)
        return all to reasons
    }

    /** What a send from a social screen was. */
    enum class SocialSend(val kind: String, val param: String) {
        POST("Publish post", "content"),
        COMMENT_REPLY("Reply to comment", "reply"),
        INBOX_REPLY("Reply to message", "reply")
    }

    /**
     * The entry of one send to a social site: [send] on [platform], to [to] (the author
     * answered, or the account a post goes out from), with [words] in full. [actor] is who
     * the social code says started it: "USER" is his own tap on the app's screen, anything
     * else is the app by itself. [error] is why it failed, null when it went through.
     */
    fun social(
        send: SocialSend,
        platform: String,
        to: String?,
        words: String,
        actor: String,
        error: String?,
        atMillis: Long
    ): PhoneLogEntry {
        val byHim = actor == HIS_TAP_ACTOR
        val target = to?.trim()?.takeIf { it.isNotEmpty() }
        val line = when (send) {
            SocialSend.POST -> send.kind + (target?.let { " as $it" }.orEmpty())
            else -> send.kind + (target?.let { " from $it" }.orEmpty())
        }
        val failed = error != null
        val step = PhoneLogStep(
            line = "$line on $platform",
            kind = send.kind,
            app = platform,
            words = listOf(SentWords(send.param, words)),
            end = if (failed) StepEnd.FAILED else StepEnd.DONE,
            reason = if (failed) PlanRecord.reason(error) else null
        )
        return PhoneLogEntry(
            id = "social-${UUID.randomUUID()}",
            at = atMillis,
            who = if (byHim) Starter.HIM_SCREEN else Starter.APP,
            letThrough = if (byHim) LetThrough.HIS_TAP else null,
            steps = listOf(step),
            outcome = if (failed) Outcome.FAILED else Outcome.DONE
        ).bounded()
    }

    /** The actor the social code gives a send made by his own tap. */
    const val HIS_TAP_ACTOR = "USER"
}
