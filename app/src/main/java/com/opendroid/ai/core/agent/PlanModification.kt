package com.opendroid.ai.core.agent

import com.opendroid.ai.data.models.AutoMode
import com.opendroid.ai.data.models.PersonaRein
import com.opendroid.ai.data.models.Plan
import com.opendroid.ai.data.models.PlanStep
import com.opendroid.ai.data.models.StepStatus

/**
 * Pure merge and approval logic for a MODIFY answer from [ReEvaluationEngine].
 * That answer is LLM output built from step results, which can carry third-party
 * text (notifications, screen contents), so it never inherits the approval the
 * plan it modifies was running under.
 */
object PlanModification {

    /**
     * [revisionLost] means the answer asked for changes and every one was rejected, so
     * the plan left in [steps] is not what the model wanted to run.
     */
    data class MergeResult(
        val steps: List<PlanStep>,
        val rejected: List<PlanStep>,
        val revisionLost: Boolean = false
    )

    /**
     * Pending steps are replaced by stepId and new ones appended. Pending steps the
     * answer omits stay queued, and settled steps are never touched. Steps naming an
     * action outside [ActionSchema] are returned in [MergeResult.rejected]. Status,
     * result and error are execution state, so the model cannot set them.
     *
     * A step reusing a settled stepId is not dropped, because the model often renumbers
     * the remainder from "s1". A step keeping the settled step's action is an echo of it,
     * often with a "$$sN" reference now resolved, and is ignored so a sent message is
     * never queued again. So is a renumbered echo of another settled step. Anything else
     * takes over a pending step with the same action, since appending it next to that
     * step would send the same message twice, or runs under a new "<id>_r1" id when
     * there is no such step. Either way it reaches [requiresApproval] as a change, and
     * the other revised steps' dependencies and "$$" references follow it to its new id.
     *
     * [repairing] names the step that just failed with an unknown action. A step reusing
     * its id with a different action replaces it in place, so it runs before the steps
     * that follow it. Keeping the action cannot fix an unknown action, so that is ignored.
     *
     * [asked] is the plan the model was shown. The answer can only be stale about a
     * pending step the user edited or deleted since then, so what it says about that
     * step is dropped and the user's version stands: a deleted step must not come back
     * as a "new" one, and an echo must not undo an edit.
     */
    fun merge(
        current: List<PlanStep>,
        updated: List<PlanStep>,
        asked: List<PlanStep> = current,
        repairing: String? = null
    ): MergeResult {
        val settled = current.filter { it.status != StepStatus.PENDING }.associateBy { it.stepId }
        val repairable = settled[repairing]?.takeIf { it.status == StepStatus.FAILED }
        val userChanged = asked.filter { it.status == StepStatus.PENDING && it !in current }
        val userChangedIds = userChanged.map { it.stepId }.toSet()
        val userChangedActions = userChanged.map { it.action }.toSet()
        val (valid, rejected) = updated
            .distinctBy { it.stepId }
            .filter { it.stepId !in userChangedIds }
            .partition(::hasKnownActions)
        val incoming = valid
            .filter { step ->
                val old = settled[step.stepId]
                when {
                    old == null -> true
                    else -> step.action != old.action
                }
            }
            .filter { step -> step.stepId !in settled || settled.values.none { echoes(step, it) } }
            .map { it.copy(status = StepStatus.PENDING, result = null, error = null) }

        val open = current
            .filter { it.status == StepStatus.PENDING && it.stepId !in userChangedIds }
            .toMutableList()
        val usedIds = (current + incoming).map { it.stepId }.toMutableSet()
        val replacements = mutableMapOf<String, PlanStep>()
        val added = mutableListOf<PlanStep>()
        val moved = mutableMapOf<String, String>()

        fun placeWithoutOwnSlot(step: PlanStep) {
            val slot = open.firstOrNull { it.action == step.action }
            if (slot != null) {
                open -= slot
                moved[step.stepId] = slot.stepId
                replacements[slot.stepId] = step.copy(stepId = slot.stepId)
            } else {
                val newId = generateSequence(1) { it + 1 }.map { "${step.stepId}_r$it" }.first(usedIds::add)
                moved[step.stepId] = newId
                added += step.copy(stepId = newId)
            }
        }

        // Collisions go first so a renumbered list claims steps in order: a later step
        // whose own id was just claimed moves on to the next match instead of overwriting it.
        val (collided, others) = incoming.partition { it.stepId in settled && settled[it.stepId] !== repairable }
        collided.filter { it.action !in userChangedActions }.forEach(::placeWithoutOwnSlot)
        others.forEach { step ->
            when {
                step.stepId == repairable?.stepId -> replacements[step.stepId] = step
                current.none { it.stepId == step.stepId } -> added += step
                open.removeAll { it.stepId == step.stepId } -> replacements[step.stepId] = step
                else -> placeWithoutOwnSlot(step)
            }
        }

        val remap = referenceRemapper(moved, usedIds)
        val steps = current.map { replacements[it.stepId]?.let(remap) ?: it } + added.map(remap)
        return MergeResult(steps, rejected, revisionLost = rejected.isNotEmpty() && incoming.isEmpty())
    }

    /**
     * Whether the pending steps of [after] must go back to the user, given the plan
     * as it stood [before] the modification.
     *
     * AUTO re-runs the allowlist on the whole remainder. The one exception is a plan
     * the user approved by hand: blocked steps they already approved are not asked
     * about again unless the remainder actually changed.
     * OFF asks whenever a pending step is new or its action, fallback or params changed.
     * YOLO approves everything by owner decision, see [AutoApprovalPolicy].
     */
    fun requiresApproval(
        mode: AutoMode,
        granted: Set<String>,
        before: List<PlanStep>,
        after: Plan,
        autoApproved: Boolean
    ): Boolean {
        val pending = after.steps.filter { it.status == StepStatus.PENDING }
        return when (mode) {
            AutoMode.YOLO -> false
            AutoMode.OFF -> hasUnapprovedChange(before, pending)
            AutoMode.AUTO ->
                !AutoApprovalPolicy.shouldAutoApprove(mode, granted, after.copy(steps = pending)) &&
                    (autoApproved || hasUnapprovedChange(before, pending))
        }
    }

    /**
     * The same question for a plan the persona started with a command of her own, judged
     * by her rein once more. It is decided the way the start of such a plan is decided:
     * the owner's own setting counts first, and where it would stop the changed plan her
     * rein may still let it run.
     *
     * [stockRequires] is what [requiresApproval] answered. When his setting lets the
     * change run, it runs, as it would in a plan of his. When it would stop it:
     *
     *  - ASK: it stops. His setting decides alone.
     *  - PHONE: it runs only when the steps in question all stay on the phone
     *    ([staysOnPhone]). A step that reaches off it sends the changed plan back to him.
     *  - EVERYTHING, her free rein: it runs, whatever it is, as her plan did, unless it was
     *    written after the plan had reached off the phone (below).
     *
     * The steps in question are the new and the changed ones. For a plan that was never
     * approved by hand ([autoApproved]) they are all pending steps, since nothing vouches
     * for the rest but the rule the plan started under.
     *
     * A plan whose words may be someone else's ([wordsMayBeSomeoneElses]: what the start of
     * the plan found, see PersonaActions.whoseWords) did not start on the reins he chose to be
     * asked on (ASK and PHONE), and no change to it runs on them. On her free rein what she
     * wrote is hers, whosever its words, so it changes nothing there.
     *
     * No rein covers a change that was written after the plan had already reached off the
     * phone. A re-evaluation is the planner's answer to what the steps before it returned,
     * and a step that read his notifications, his messages or a web page returns other
     * people's words: such a change is neither hers nor his. A step that failed counts like
     * one that ran: the planner is given its error text too, and an error can quote what a
     * site or an app answered. On ASK and PHONE it goes to his own setting. On her free rein
     * it is not hers to run, and does not wait for him either: the loop takes it out
     * ([withoutChanges]), her plan goes on as it stood, and she is told.
     *
     * True means the change does not run on her rein as it stands.
     */
    fun requiresApprovalForOwnPlan(
        rein: PersonaRein,
        stockRequires: Boolean,
        before: List<PlanStep>,
        after: Plan,
        autoApproved: Boolean,
        staysOnPhone: (PlanStep) -> Boolean,
        wordsMayBeSomeoneElses: Boolean = false
    ): Boolean {
        if (!stockRequires) return false
        if (wordsMayBeSomeoneElses && rein != PersonaRein.EVERYTHING) return true
        val pending = after.steps.filter { it.status == StepStatus.PENDING }
        val changed = changedSteps(before, pending)
        val writtenAfterReachingOut = changed.isNotEmpty() &&
            after.steps.any { it.status != StepStatus.PENDING && !staysOnPhone(it) }
        val reinLetsItRun = when (rein) {
            PersonaRein.ASK -> false
            PersonaRein.PHONE ->
                !writtenAfterReachingOut && (if (autoApproved) pending else changed).all(staysOnPhone)
            // Free rein covers what she wrote; what the planner wrote from other people's words is not hers.
            PersonaRein.EVERYTHING -> !writtenAfterReachingOut
        }
        return !reinLetsItRun
    }

    /**
     * [live] with the steps in [changed] as they stood [before]: a changed step goes back to
     * what it was, and a new one is taken out. Every other step stays as it is. This is her
     * plan without what the planner wrote into it from what a step brought back from off the
     * phone (on her free rein, [requiresApprovalForOwnPlan]).
     */
    fun withoutChanges(before: List<PlanStep>, live: List<PlanStep>, changed: Set<String>): List<PlanStep> {
        val was = before.associateBy { it.stepId }
        return live.mapNotNull { step -> if (step.stepId in changed) was[step.stepId] else step }
    }

    /**
     * [steps] without those in [ids], and without every step that waits on one of them or takes
     * its result ("$id" or "$$id" in a param), however far down: a step left with its input
     * gone would run on nothing.
     */
    fun without(steps: List<PlanStep>, ids: Set<String>): List<PlanStep> {
        val gone = ids.toMutableSet()
        var grew = true
        while (grew) {
            grew = false
            for (step in steps) {
                if (step.stepId in gone) continue
                val waits = step.dependsOn.any { it in gone } || step.params.values.any { value -> gone.any { takesResultOf(value, it) } }
                if (waits) {
                    gone += step.stepId
                    grew = true
                }
            }
        }
        return steps.filter { it.stepId !in gone }
    }

    /** Whether [value] takes the result of step [id], as "$id" or "$$id", and not of a step whose id only starts with it. */
    private fun takesResultOf(value: String, id: String): Boolean =
        Regex("""\$\$?""" + Regex.escape(id) + """(?![A-Za-z0-9_])""").containsMatchIn(value)

    /**
     * The pending steps of [after] that are new, or whose action, fallback or params
     * differ from the plan as it stood [before]: what a modification added or changed.
     */
    fun changedSteps(before: List<PlanStep>, after: Plan): List<PlanStep> =
        changedSteps(before, after.steps.filter { it.status == StepStatus.PENDING })

    private fun hasKnownActions(step: PlanStep): Boolean =
        ActionSchema.isValid(step.action) && (step.fallback.isBlank() || ActionSchema.isValid(step.fallback))

    /**
     * Rewrites a revised step's dependencies and "$id"/"$$id" references so they follow
     * revised steps the merge placed under another id ([moved]: incoming id to final id).
     * [knownIds] are matched longest first, as ActionSequenceExecutor.resolveParameters
     * does, so "$s1" is never read out of "$s10". A step never ends up depending on itself,
     * and a reference that would land on the step's own final id is left alone: it can only
     * mean the settled step that originally held that id, whose result the executor resolves.
     */
    private fun referenceRemapper(moved: Map<String, String>, knownIds: Set<String>): (PlanStep) -> PlanStep {
        if (moved.isEmpty()) return { it.copy(dependsOn = it.dependsOn - it.stepId) }
        val ids = knownIds.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) }
        val reference = Regex("(\\$\\$?)($ids)")
        return { step ->
            fun target(id: String) = moved[id]?.takeIf { it != step.stepId } ?: id
            step.copy(
                dependsOn = step.dependsOn.map(::target).distinct() - step.stepId,
                params = step.params.mapValues { (_, value) ->
                    reference.replace(value) { it.groupValues[1] + target(it.groupValues[2]) }
                }
            )
        }
    }

    /**
     * Whether [step] repeats the settled step [old]: same action and fallback, and the
     * same params except where [old] held a "$$" reference the model may have resolved.
     */
    private fun echoes(step: PlanStep, old: PlanStep): Boolean =
        step.action == old.action && step.fallback == old.fallback &&
            step.params.keys == old.params.keys &&
            old.params.all { (key, value) -> "\$\$" in value || step.params[key] == value }

    private fun hasUnapprovedChange(before: List<PlanStep>, pending: List<PlanStep>): Boolean =
        changedSteps(before, pending).isNotEmpty()

    /** The steps of [pending] that are new, or whose action, fallback or params differ from [before]. */
    private fun changedSteps(before: List<PlanStep>, pending: List<PlanStep>): List<PlanStep> {
        val previous = before.filter { it.status == StepStatus.PENDING }.associateBy { it.stepId }
        return pending.filter { step ->
            val old = previous[step.stepId]
            old == null || old.action != step.action || old.fallback != step.fallback || old.params != step.params
        }
    }
}
