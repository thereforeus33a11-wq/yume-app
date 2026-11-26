package com.opendroid.ai.core.agent

import javax.inject.Inject
import javax.inject.Singleton

/**
 * Whether what the phone does right now is hers: true while a plan she started runs (her
 * command in a reply, in a moment of her own, an outing), and for [GRACE_MS] after it ends,
 * while the app it opened is still coming up. The loop that runs plans sets it.
 *
 * Read where an act must not be taken for his: the accessibility service learns no app of his
 * from what comes to the front then (own-life rule 11), and a social draft a step makes then is
 * put on the audit trail as hers.
 */
@Singleton
class HerPlanMark @Inject constructor() {

    @Volatile
    private var until: Long = 0L

    /** A plan she started begins to run. */
    fun herPlanStarted() {
        until = Long.MAX_VALUE
    }

    /** A plan of his begins to run: nothing that comes to the front now is hers. */
    fun hisPlanStarted() {
        until = 0L
    }

    /** Her plan ended at [now]; what comes up in the next moment is still hers. */
    fun herPlanEnded(now: Long = System.currentTimeMillis()) {
        until = now + GRACE_MS
    }

    /** True while her plan runs, or ended less than [GRACE_MS] before [now]. */
    fun inFlight(now: Long = System.currentTimeMillis()): Boolean = now < until

    companion object {
        /** How long after her plan ends what comes to the front still counts as hers. */
        const val GRACE_MS = 8_000L
    }
}
