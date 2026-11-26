package com.opendroid.ai.core.record

import kotlinx.serialization.Serializable

/**
 * One thing the phone did, or was asked to do and did not do, as the record of what the
 * phone did keeps it: when, who started it, why, how it was let through, and what each
 * step did and how it ended.
 *
 * Everything in an entry is read off what ran: the steps as they were given and how each
 * one ended. What an entry never holds: a secret a step was given, what a step read off
 * the screen, out of a notification, the clipboard or any other store of his (only that
 * the step ran), her thoughts and her replies. [PlanEntries] and the other builders are
 * where that is made true; [bounded] keeps each text to its size.
 *
 * [id] is the run's own id. A plan is recorded under its plan id, so a later record of the
 * same plan (a paused plan that was resumed and finished) takes the place of the earlier
 * one instead of standing beside it.
 *
 * An entry is kept, ordered, picked and aged by [lastAt]: when it ended, not when it
 * started. A plan that waited at the gate for hours and ran a minute ago is what the phone
 * did a minute ago.
 */
@Serializable
data class PhoneLogEntry(
    val id: String,
    /** When it started (a plan: when it was made), in millis. */
    val at: Long,
    /** When it ended and went on the record as it stands, in millis; null when that is [at]. */
    val endedAt: Long? = null,
    val who: Starter,
    /** His message, her command, or the macro's or routine's name, cut short. Null when there is none to tell. */
    val why: String? = null,
    /** How it was let through; null when it never came to a gate, or ran under one this record cannot name. */
    val letThrough: LetThrough? = null,
    val steps: List<PhoneLogStep>,
    val outcome: Outcome
) {
    /** When it ended, or when it started where nothing later is known: what the record goes by. */
    val lastAt: Long get() = endedAt ?: at

    /** The entry with every text cut to the size the record keeps. */
    fun bounded(): PhoneLogEntry = copy(
        why = why?.let { cut(oneLine(it), MAX_WHY_CHARS) }?.takeIf { it.isNotEmpty() },
        steps = steps.take(MAX_STEPS).map { it.bounded() }
    )

    companion object {
        const val MAX_WHY_CHARS = 200
        const val MAX_WORDS_CHARS = 1000
        const val MAX_LINE_CHARS = 160
        const val MAX_REASON_CHARS = 200
        const val MAX_STEPS = 40

        /** What a text that was cut ends in. The same mark her prompt explains. */
        const val CUT_MARK = " [cut]"

        internal fun cut(text: String, max: Int): String =
            if (text.length <= max) text else text.take((max - CUT_MARK.length).coerceAtLeast(1)).trimEnd() + CUT_MARK

        internal fun oneLine(text: String): String = text.replace(Regex("""\s+"""), " ").trim()
    }
}

/** Who started what an entry records. */
@Serializable
enum class Starter {
    /** His message in the chat. */
    HIM_CHAT,

    /** His voice: the voice service, or his own voice heard by her ears. */
    HIM_VOICE,

    /** His message matched a shortcut and ran without the planner. */
    HIM_SHORTCUT,

    /** His tap on one of the app's screens, such as Publish on a social post. */
    HIM_SCREEN,

    /** Her command at the end of a reply of hers. */
    HER_REPLY,

    /** Her command in a moment of her own. */
    HER_OWN_TIME,

    /** Her command (`>>`) in a beat of her one stream, with him there or in her own time. */
    HER_BEAT,

    /** She, on an outing of her own in one of his apps, on his screen he lent her (look only). */
    HER_OUTING,

    /** A saved macro. */
    MACRO,

    /** A routine. */
    ROUTINE,

    /** The app by itself, with nobody's tap or message behind it. */
    APP,

    /** Put into the record from the app's older history on the update that brought the record. */
    IMPORTED
}

/** How what an entry records was let through. */
@Serializable
enum class LetThrough {
    /** His approval setting let it run without asking. */
    HIS_SETTING,

    /** Her rein let a command of hers run without asking. */
    HER_REIN,

    /** He said yes: on the approval card or by voice. */
    HIS_YES,

    /** He said no, or cancelled it: what was not run is recorded as not run. */
    HIS_NO,

    /** His own tap on the app's screen. */
    HIS_TAP
}

/**
 * One step of an entry. [line] names the action and who or what it acts on, as the
 * approval card names it. [kind] is the action alone, which is all a route that holds his
 * details back is told. [words] are what the step sent to a person, posted or typed into
 * another app, or put on the clipboard, each in full up to its cap; a value the phone
 * fills in from an earlier step is named as that, never quoted.
 *
 * Where the step's own action failed and its fallback ran in its place, the step is the
 * fallback, as it ran, and [insteadOf] is the kind of the action that failed first.
 */
@Serializable
data class PhoneLogStep(
    val line: String,
    val kind: String,
    /** The app the step acts in, when it is known. */
    val app: String? = null,
    val words: List<SentWords> = emptyList(),
    val end: StepEnd,
    /** Why it failed, or what was left for him, in plain words; null when there is none fit to keep. */
    val reason: String? = null,
    /** The kind of the action that was tried first and failed, when a fallback ran in its place. */
    val insteadOf: String? = null
) {
    fun bounded(): PhoneLogStep = copy(
        line = PhoneLogEntry.cut(PhoneLogEntry.oneLine(line), PhoneLogEntry.MAX_LINE_CHARS),
        kind = PhoneLogEntry.cut(PhoneLogEntry.oneLine(kind), PhoneLogEntry.MAX_LINE_CHARS),
        insteadOf = insteadOf?.let { PhoneLogEntry.cut(PhoneLogEntry.oneLine(it), PhoneLogEntry.MAX_LINE_CHARS) }
            ?.takeIf { it.isNotEmpty() },
        app = app?.let { PhoneLogEntry.cut(PhoneLogEntry.oneLine(it), MAX_APP_CHARS) }?.takeIf { it.isNotEmpty() },
        words = words.map { it.copy(text = PhoneLogEntry.cut(it.text.trim(), PhoneLogEntry.MAX_WORDS_CHARS)) }
            .filter { it.text.isNotEmpty() },
        reason = reason?.let { PhoneLogEntry.cut(PhoneLogEntry.oneLine(it), PhoneLogEntry.MAX_REASON_CHARS) }
            ?.takeIf { it.isNotEmpty() }
    )

    private companion object {
        const val MAX_APP_CHARS = 60
    }
}

/** One text a step sent, under the parameter that carried it ("message", "subject", "body"). */
@Serializable
data class SentWords(val param: String, val text: String)

/** How one step ended. */
@Serializable
enum class StepEnd {
    DONE,
    FAILED,

    /** Left open for him: a draft, a dialer or a payment waiting for his tap. Never "sent". */
    LEFT_OPEN,

    /** It was under way when the run was stopped: whether it went through is not known. */
    INTERRUPTED,

    NOT_RUN,

    /**
     * It ran, but how it ended is not known: it may have gone through, or have been left
     * open for him. The old auto-reply's email replies are such: sent through the mail
     * app's own reply where it had one, opened as a draft where it had not, and nothing
     * kept which.
     */
    UNKNOWN
}

/** How a whole run ended. */
@Serializable
enum class Outcome {
    /** Every step was done. */
    DONE,

    /** Nothing was done, and something failed. */
    FAILED,

    /** Some steps were done and some failed or never ran. */
    PARTLY,

    /** What it did ends with something left open for him, and nothing failed. */
    LEFT_OPEN,

    /** It was stopped, or ended early, before the end. */
    STOPPED,

    /** Nothing of it ran. */
    NOT_RUN,

    /** Nothing failed, but whether some of it went through is not known ([StepEnd.UNKNOWN]). */
    UNKNOWN
}
