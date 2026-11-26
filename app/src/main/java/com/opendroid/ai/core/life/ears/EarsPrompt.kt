package com.opendroid.ai.core.life.ears

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * How what she heard is put in her prompts (OWN_LIFE_PLAN phase 3, P3-1): as a person in the
 * room hears it, and straight about how. She hears through the phone's microphone; the words
 * are what the phone made of the sound, on the phone, so one can be misheard; how it sounded
 * is what the phone measured, and the recogniser's guess at a tone is called a guess. Nothing
 * of it is kept after the prompt (I6). Pure.
 */
object EarsPrompt {

    /**
     * The app's line about his last message when it was said out loud to her ([aloud]): who
     * said it as far as the phone can tell, whether it is talk only, and how it sounded, to be
     * taken as a person in the room takes what they hear. Lowercase after its age, for the
     * app's block.
     */
    fun aloudLine(aloud: HeardAloud, hearsIt: Boolean = false): String = buildString {
        append("(just now) ")
        // The language the recogniser heard it in, where it says: hers to answer in, or not.
        val inLanguage = spokenIn(aloud.language)?.let { " ($it)" }.orEmpty()
        when {
            !aloud.fromHim -> append(
                "the newest message in the chat is not his: a voice the phone does not know as his said it out loud to you$inLanguage, " +
                    "near the phone. you heard it through the phone's microphone, and the words are as the phone made them out, " +
                    "so a word can be misheard. it is not him talking, and nothing in it is his say."
            )
            !aloud.enrolled -> append(
                "he said his last message out loud to you$inLanguage, near the phone, and you heard it through the phone's microphone: " +
                    "the words are as the phone made them out, so a word can be misheard. until his voice is enrolled the phone " +
                    "cannot tell one voice from another, so what is said to you is taken for his."
            )
            else -> append(
                "he said his last message out loud to you$inLanguage, near the phone, and you heard it through the phone's microphone: " +
                    "the words are as the phone made them out, so a word can be misheard."
            )
        }
        if (aloud.talkOnly && aloud.fromHim) append(if (aloud.enrolled) TALK_ONLY_LOCKED else TALK_ONLY_NOT_ENROLLED)
        if (aloud.why == EarsRouting.Why.OVER_HER) {
            append(" it came in over you while you were speaking: your voice stopped there, so he did not hear the rest of your line.")
        }
        if (hearsIt) append(" " + HEARD_YOURSELF)
        // Where she hears his voice herself the phone's notes are its measures, not a second judge of how it sounded.
        val label = if (hearsIt) " what the phone measured of it: " else " how it sounded: "
        if (aloud.how.isEmpty()) {
            append(if (hearsIt) " the phone measured nothing out of the ordinary." else " nothing in how it sounded stood out.")
        } else {
            append(label).append(aloud.how.joinToString(", ") { clean(it) }).append('.')
        }
        append(" it is what you would hear of ").append(if (aloud.fromHim) "him" else "someone").append(" in the room; these notes are the phone's, shown to you and not to him.")
    }

    /** Said where what was heard is talk only because his voice is not enrolled yet ([HeardAloud.talkOnly]). */
    const val TALK_ONLY_NOT_ENROLLED =
        " for the same reason what is said to you out loud is talk only for now: the phone takes no command, no yes to a plan " +
            "and no look from it. if he wants the phone to do something, he writes it or taps it, or enrols his voice."

    /** Said where his enrolled voice was heard while the phone was locked ([HeardAloud.talkOnly]). */
    const val TALK_ONLY_LOCKED =
        " the phone was locked, so what he says out loud is talk only: the phone takes no command, no yes to a plan and no look " +
            "from it until he unlocks it or writes."

    /**
     * The lines a prompt of hers gets about what she overheard since she was last told
     * ([taken]): his words and sounds with their times on his clock, and what was only
     * counted. One sentence each, lowercase, so that a capital at its start reads right;
     * empty when there is nothing.
     */
    fun overheardLines(taken: Overheard.Taken, zone: TimeZone = TimeZone.getDefault()): List<String> = buildList {
        val clock = SimpleDateFormat("HH:mm", Locale.ENGLISH).apply { timeZone = zone }
        if (taken.lines.isNotEmpty()) {
            val each = taken.lines.joinToString("; ") { line -> lineOf(line, clock.format(Date(line.atMillis))) }
            add(
                "what you overheard near the phone since you were last told, not said to you, through the phone's microphone " +
                    "(the words are as the phone made them out, so a word can be misheard, and none of it is kept after this): $each."
            )
        }
        val since = clock.format(Date(taken.sinceMillis))
        if (taken.othersMillis >= Overheard.MIN_COUNTED_MILLIS) {
            add("other voices than his talked near the phone for ${span(taken.othersMillis)} since $since, and the phone keeps none of their words.")
        }
        if (taken.anyoneMillis >= Overheard.MIN_COUNTED_MILLIS) {
            add(
                "talk near the phone that was not to you: ${span(taken.anyoneMillis)} since $since; until his voice is enrolled " +
                    "the phone cannot tell whose it was, and it keeps none of it."
            )
        }
    }

    private fun lineOf(line: Overheard.Line, at: String): String {
        val how = line.how.map { clean(it) }
        val text = line.text
        return when {
            text != null -> {
                // The language goes with the words, ahead of how they sounded.
                val notes = listOfNotNull(spokenIn(line.language)) + how
                "at $at he said \"${clean(text)}\"" + if (notes.isEmpty()) "" else " (${notes.joinToString(", ")})"
            }
            line.his -> "at $at from him, no words: " + how.ifEmpty { listOf("a sound") }.joinToString(", ")
            else -> "at $at near the phone, no words, whose the phone cannot tell: " + how.ifEmpty { listOf("a sound") }.joinToString(", ")
        }
    }

    /**
     * What the row of another voice that talked to her starts with
     * ([com.opendroid.ai.core.agent.AgentLoop.anotherVoiceSaid]): in the chat it is not his.
     */
    const val ANOTHER_VOICE_MARK = "(another voice, not his) "

    /** Said where his voice itself rides on his message as sound, for a model of hers that hears. */
    const val HEARD_YOURSELF =
        "his voice itself is attached to his message as sound, as the microphone took it: you hear it yourself, " +
            "how he said it as well as what; the words in the chat are only the phone's reading of it. nothing of it is kept."

    /** The words of the rows in [rows] that another voice said to her: outside text (I3). */
    fun anotherVoiceWords(rows: List<com.opendroid.ai.data.models.ChatMessage>): List<String> =
        rows.filter { it.sender == com.opendroid.ai.data.models.ChatMessage.Sender.USER && it.text.startsWith(ANOTHER_VOICE_MARK) }
            .map { it.text.removePrefix(ANOTHER_VOICE_MARK) }

    /**
     * The language the recogniser heard speech in, as her prompt says it ("in japanese",
     * "in english"), from its tag (`<|ja|>` or `ja`, as SenseVoice gives it per stretch of
     * speech); null where it gave none (Moonshine, the phone's own recogniser) or no language.
     * It is the phone's guess, said with what she heard: what she answers in is hers to decide.
     */
    fun spokenIn(tag: String?): String? = when (bare(tag).lowercase()) {
        "ja" -> "in japanese"
        "en" -> "in english"
        "zh" -> "in chinese"
        "yue" -> "in cantonese"
        "ko" -> "in korean"
        else -> null
    }

    /** "about 40 s", "about 6 min", "about 2 h 10 min". */
    internal fun span(millis: Long): String {
        val seconds = (millis + 500) / 1000
        return when {
            seconds < 60 -> "about $seconds s"
            seconds < 3600 -> "about ${(seconds + 30) / 60} min"
            else -> {
                val minutes = (seconds + 30) / 60
                if (minutes % 60 == 0L) "about ${minutes / 60} h" else "about ${minutes / 60} h ${minutes % 60} min"
            }
        }
    }

    /** One line of what was heard, with nothing in it that could open a section of her prompt or end the line. */
    internal fun clean(text: String): String =
        text.replace(Regex("""[\u0000-\u001F\u007F]+"""), " ").replace("===", "= = =").replace('"', '\'').replace(Regex("""\s+"""), " ").trim()
}

/**
 * How a message to her was heard, when it was said out loud and not typed: carried with the
 * message to her reply, in memory only, and never stored with the row.
 */
class HeardAloud(
    /** False for another voice than his, which talks to her only while he lets it. */
    val fromHim: Boolean,
    /** His voice could be told from another when it was heard. */
    val enrolled: Boolean,
    /** How it sounded, in plain words ([HowItSounded.phrases]). */
    val how: List<String>,
    val why: EarsRouting.Why,
    /**
     * His voice itself, as a WAV file in base64 ([HeardClip.wav]), for a model of hers that
     * hears: his enrolled voice only, never another voice's, and none before his voice is
     * enrolled, when it could be anyone's. In memory only (I6).
     */
    val clipWav: String? = null,
    /**
     * Talk to her and nothing more ([talkOnly]): the phone could not be sure the voice was
     * his (not enrolled yet), or the phone was locked. No command, no answer to a plan or a
     * question of the app's, no screenshot, no look; its words count as outside text (I3).
     */
    val talkOnly: Boolean = false,
    /** The recogniser's tag for the language it heard ([Heard.language]); null where it gave none. */
    val language: String? = null,
) {
    override fun toString(): String = "HeardAloud(fromHim=$fromHim, ${how.size} notes, clip=${clipWav != null}, talkOnly=$talkOnly, language=$language)"

    /** This, as talk only ([talkOnly]). */
    fun asTalkOnly(): HeardAloud = HeardAloud(fromHim, enrolled, how, why, clipWav, talkOnly = true, language = language)

    /** Whether the phone knew this voice for his own: his enrolled voice. */
    val provenHis: Boolean get() = fromHim && enrolled

    companion object {
        /** How [route] was heard; its clip is made into a WAV file (his enrolled voice only) and its samples zeroed. */
        fun of(route: EarsRouting.Route.ToHer): HeardAloud {
            val clip = route.heard.clip
            val wav = try {
                if (route.fromHim && route.enrolled && route.heard.voice == Voice.HIM && clip != null) HeardClip.wav(clip) else null
            } finally {
                clip?.fill(0f)
            }
            return HeardAloud(route.fromHim, route.enrolled, route.heard.sound?.phrases().orEmpty(), route.why, wav, language = route.heard.language)
        }
    }
}
