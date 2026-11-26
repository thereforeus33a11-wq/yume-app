package com.opendroid.ai.core.record

import com.opendroid.ai.core.agent.ActionSchema
import com.opendroid.ai.core.agent.PlanPrivacy

/**
 * Who started each plan the chat loop has in hand, why, and how it was let through, noted
 * where each of those is known (his message became a plan, her command did, a gate let it
 * run) and read once the plan has ended, when its entry is written. Beside that, how its
 * steps really ran where the plan itself does not say it ([PlanEntries.AsRun]): the
 * fallback that ran in a step's place, and the values he gave when a step asked for one.
 * And how many times the plan has gone on the record, so that a run that breaks off is
 * put on it only when nothing else has put it there.
 *
 * Kept in memory, for the newest [max] plans only: a plan is recorded when it ends, which
 * is soon after it starts or waits at the gate. A plan noted nowhere (one resumed after the
 * app was restarted) is recorded with what its entry can still say.
 */
class PlanStarts(private val max: Int = MAX_PLANS) {

    /** What is known of how a plan started. Any part can be unknown. */
    data class Start(val who: Starter? = null, val why: String? = null, val how: LetThrough? = null)

    private val starts = newest<Start>()
    private val runs = newest<MutableMap<String, PlanEntries.AsRun>>()
    private val puts = newest<Int>()

    private fun <T> newest() = object : LinkedHashMap<String, T>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, T>): Boolean = size > max
    }

    /** [planId] was started by [who], for [why]. How it is let through is noted apart, when it passes a gate. */
    @Synchronized
    fun started(planId: String, who: Starter, why: String?) {
        starts[planId] = Start(who, why?.takeIf { it.isNotBlank() }, starts[planId]?.how)
    }

    /**
     * [planId] was let through by [how]. With [keepEarlier] a gate noted before stands: a
     * plan that runs on her rein also runs as approved, and it is her rein that let it.
     */
    @Synchronized
    fun letThrough(planId: String, how: LetThrough, keepEarlier: Boolean = false) {
        val now = starts[planId] ?: Start()
        if (keepEarlier && now.how != null) return
        starts[planId] = now.copy(how = how)
    }

    @Synchronized
    fun of(planId: String): Start? = starts[planId]

    /** Step [stepId] of [planId] is run afresh: what an earlier run of it was noted as no longer holds. */
    @Synchronized
    fun stepStarted(planId: String, stepId: String) {
        runs[planId]?.remove(stepId)
    }

    /**
     * The fallback [action] ran in the place of step [stepId] of [planId]. It runs with the
     * step's own parameters, so values given to the step that failed first do not carry over.
     */
    @Synchronized
    fun fallbackRan(planId: String, stepId: String, action: String) {
        if (action.isBlank()) return
        steps(planId)[stepId] = PlanEntries.AsRun(action = action)
    }

    /**
     * Step [stepId] of [planId], run as [action], asked him for values and ran again with
     * what he gave it ([given]): an answer he typed, or the contact he picked. It is noted,
     * but never a secret: a parameter the app treats as one is left out ([kept]).
     */
    @Synchronized
    fun valuesGiven(planId: String, stepId: String, action: String, given: Map<String, String>) {
        val kept = kept(action, given)
        if (kept.isEmpty()) return
        val steps = steps(planId)
        val now = steps[stepId] ?: PlanEntries.AsRun()
        steps[stepId] = now.copy(given = now.given + kept)
    }

    /** How step [stepId] of [planId] really ran, where it was noted. */
    @Synchronized
    internal fun asRun(planId: String, stepId: String): PlanEntries.AsRun? = runs[planId]?.get(stepId)

    /** [planId] has gone on the record once more. */
    @Synchronized
    fun recorded(planId: String) {
        puts[planId] = (puts[planId] ?: 0) + 1
    }

    /** How many times [planId] has gone on the record in this process. */
    @Synchronized
    fun timesRecorded(planId: String): Int = puts[planId] ?: 0

    private fun steps(planId: String): MutableMap<String, PlanEntries.AsRun> = runs.getOrPut(planId) { mutableMapOf() }

    companion object {
        private const val MAX_PLANS = 64

        /**
         * What the record may keep of the values he gave a step of [action] ([given]): none
         * that is blank, and none under a parameter the app treats as a secret, for that
         * action or any other.
         */
        internal fun kept(action: String, given: Map<String, String>): Map<String, String> {
            val plain = given.filter { (key, value) -> value.isNotBlank() && key !in ActionSchema.sensitiveParamNames }
            val redacted = PlanPrivacy.redactParams(action, plain)
            return plain.filter { (key, value) -> redacted[key] == value }
        }
    }
}
