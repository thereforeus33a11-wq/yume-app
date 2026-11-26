package com.opendroid.ai.core.agent

import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The saved macros a plan runs, as they stood when the plan was put to him on the card
 * (plan rule 7). The card lists the words those macros send ([MacroWords]), read from
 * his saved macros when it is shown; RUN_MACRO reads the macro again when it runs. So
 * that a macro edited, switched on or made between the card and his yes does not run its
 * new steps under the old yes, the loop keeps what each macro was when the card was shown
 * ([shown]), and while the plan he approved runs ([running]) RUN_MACRO lets a macro run
 * only as it was then ([changed]). A macro the plan makes itself, with CREATE_MACRO, is
 * the one the card showed under that step ([made]).
 *
 * Only while she is on: with her off the card lists no macro words and nothing is kept
 * here, so nothing is refused. A macro the loop could not read for the card has nothing
 * kept either. In memory only, for the last few plans shown.
 */
@Singleton
class MacroApprovals @Inject constructor() {

    // Plan id -> macro name -> what the macro was when the card was shown ([of]).
    private val shownByPlan = object : LinkedHashMap<String, MutableMap<String, String>>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MutableMap<String, String>>?): Boolean =
            size > KEPT_PLANS
    }

    // The plan he approved on the card whose steps are running now, or null.
    private var runningPlan: String? = null

    /** The card for [planId] was shown with the saved macros as [macros] (name to [of]). */
    @Synchronized
    fun shown(planId: String, macros: Map<String, String>) {
        shownByPlan[planId] = macros.toMutableMap()
    }

    /** The steps of [planId], which he approved on the card, start running; null once they have stopped. */
    @Synchronized
    fun running(planId: String?) {
        runningPlan = planId
    }

    /** The steps of [planId] stopped running: it is no longer the one RUN_MACRO is checked against. */
    @Synchronized
    fun stopped(planId: String) {
        if (runningPlan == planId) runningPlan = null
    }

    /**
     * The running plan saved a macro [name] with [stepsJson] (its own CREATE_MACRO): that
     * is the macro the card showed for a later RUN_MACRO of the name, so it may run.
     */
    @Synchronized
    fun made(name: String, stepsJson: String) {
        val macros = runningPlan?.let { shownByPlan[it] } ?: return
        macros[name.trim()] = of(stepsJson)
    }

    /**
     * Whether the macro [name], which is [now] ([of], or [NOT_RUN] for one that would not
     * run), is not the one the card of the running plan showed. False with no plan running
     * that was approved on the card, and for a macro the card did not read.
     */
    @Synchronized
    fun changed(name: String, now: String): Boolean {
        val was = runningPlan?.let { shownByPlan[it] }?.get(name.trim()) ?: return false
        return was != now
    }

    companion object {
        /** What a macro is kept as when it would not run: missing, switched off while she is on, or with no steps that can be read. */
        const val NOT_RUN = "-"

        /** How many plans' cards are kept. */
        private const val KEPT_PLANS = 8

        /** What a macro that runs is kept as: a digest of its stored steps, as RUN_MACRO reads them. */
        fun of(stepsJson: String): String = buildString {
            for (byte in MessageDigest.getInstance("SHA-256").digest(stepsJson.toByteArray(Charsets.UTF_8))) {
                append(HEX[(byte.toInt() shr 4) and 0xf])
                append(HEX[byte.toInt() and 0xf])
            }
        }

        private val HEX = "0123456789abcdef".toCharArray()

        /** The line RUN_MACRO answers with for a macro that changed since the card. */
        fun changedLine(name: String): String =
            "Macro '$name' changed since you approved the plan, so it did not run. Look at the plan again before it runs."
    }
}
