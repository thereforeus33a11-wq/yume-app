package com.opendroid.ai.core.life.ears

import com.opendroid.ai.core.voice.VoiceOut
import com.opendroid.ai.core.voice.WakeWordMatcher

/**
 * Where each thing her ears heard goes (OWN_LIFE_PLAN phase 3, 3a and 3b). Pure: the room as
 * it is when the words came ([Room]) and what was heard ([Heard]) give one [Route].
 *
 * Speech is **said to her** when it holds her name, when it comes within [AFTER_HER_MILLIS]
 * after her voice ends (or over it), or while her chat is in front. Said to her:
 *  - his voice, or any voice before his is enrolled (nobody's can be told apart then), is
 *    talk: a message to her ([Route.ToHer]). Only his enrolled voice, with the phone unlocked,
 *    goes the way his voice messages go and can give a command or answer a plan; anything else
 *    is talk to her only (the service decides, [HeardAloud.talkOnly]);
 *  - another voice is talk only while he lets others talk to her (`personaEarsOthersMayTalk`),
 *    and is then marked as not his; otherwise it is counted.
 *
 * Not said to her:
 *  - his voice, once it is enrolled, is overheard ([Route.Overheard]): held in memory for her
 *    next prompt, and nowhere else ([Overheard]);
 *  - anything else is counted only ([Route.Counted]): "someone talked for 12 s".
 *
 * A sound with no words (a laugh, a cough) is never a message. His is overheard, like his
 * voice; before his voice is enrolled, one that comes within [AFTER_HER_MILLIS] after her line
 * or while her chat is in front is a sound in the room with her and is overheard as one near
 * the phone; any other is counted.
 */
object EarsRouting {

    /**
     * Speech this soon after her voice ends is taken as said to her. With her mind live it is no
     * longer a gate on what she hears (she hears all of his speech): it keeps her with him
     * ([withHerUntil]), for her mind's WITH HIM tempo.
     */
    const val AFTER_HER_MILLIS = 30_000L

    /**
     * Until when he is talking with her by this window, given when it held until before
     * ([until], 0 for never): his speech that ended at [heardEnd] and was said to her ([why],
     * null when it was not) keeps it for [AFTER_HER_MILLIS] after. Speech not said to her
     * leaves it as it was. On whatever clock [heardEnd] is on.
     */
    fun withHerUntil(until: Long, heardEnd: Long, why: Why?): Long =
        if (why == null) until else maxOf(until, heardEnd + AFTER_HER_MILLIS)

    /**
     * With her mind live she hears all of his speech, and her ears say of each piece whether it was
     * talk to her or overheard ([com.opendroid.ai.core.mind.HeardChunk.toHer]): only talk to her
     * becomes a chat row and a memory, and only talk to her makes a line of hers an answer.
     * Talk to her is speech that
     *  - was said to her by itself ([why]: her name, over or right after her voice, her chat in front);
     *  - belongs to a stretch of which an earlier piece was ([sameStretch]);
     *  - began inside the window speech said to her keeps open ([saidUntil], [withHerUntil]); or
     *  - in his enrolled voice, began while his talk to her was still going on ([talkUntil]: each
     *    stretch of his talk to her keeps it going for [AFTER_HER_MILLIS] after its end, so that he
     *    can talk to her at length while she listens; the first other voice ends it, since he may
     *    be talking with them from there).
     * Anything else of his is overheard. On whatever clock the three times are on. Pure.
     */
    fun talkToHer(why: Why?, sameStretch: Boolean, heardFrom: Long, saidUntil: Long, talkUntil: Long, enrolled: Boolean): Boolean =
        why != null || sameStretch || heardFrom <= saidUntil || (enrolled && heardFrom <= talkUntil)

    /**
     * Her name alone, as a recogniser writes it: the name spellings of her wake phrases
     * without their carrier word, and the name in kana. Where a name stands as whole words
     * it is the name ([WakeWordMatcher.matches]).
     */
    val NAMES: List<String> = listOf("yume", "yumi", "yumei", "yoomay", "youme", "yume chan", "yume-chan", "ユメ", "ゆめちゃん", "ユメちゃん")

    /** The room as it is when a stretch of speech is routed. */
    data class Room(
        /** His voiceprint is in use: his voice can be told from another. */
        val enrolled: Boolean,
        /** Another voice may talk to her (`personaEarsOthersMayTalk`). */
        val othersMayTalk: Boolean,
        /** Her chat is on the screen. */
        val chatInFront: Boolean,
        /** What the phone has said lately, her lines among them ([VoiceOut.since]). */
        val spells: List<VoiceOut.Spell>,
        /** What counts as her name: [NAMES], and the wake phrases as they are set. */
        val names: List<String> = NAMES,
    )

    /** Why speech was taken as said to her. */
    enum class Why { OVER_HER, NAME, AFTER_HER, WHILE_SHE_SPEAKS, CHAT_IN_FRONT }

    /** What a stretch of speech or a sound becomes. */
    sealed class Route {
        /**
         * Talk to her: a message, through the path his voice messages take. [fromHim] is false
         * for another voice, which may talk to her only while he lets it; [enrolled] says
         * whether the phone could tell his voice from another when it was heard.
         */
        class ToHer(val text: String, val fromHim: Boolean, val enrolled: Boolean, val why: Why, val heard: Heard) : Route() {
            override fun toString(): String = "ToHer(fromHim=$fromHim, $why)"
        }

        /** Overheard: his voice (or a sound in the room with her), not said to her. Memory only. */
        class Overheard(val heard: Heard, val his: Boolean) : Route() {
            override fun toString(): String = "Overheard(his=$his)"
        }

        /** Counted only. [whose] says whose it was as far as the phone can tell. */
        class Counted(val whose: Whose, val heard: Heard) : Route() {
            override fun toString(): String = "Counted($whose)"
        }
    }

    /** Whose a counted stretch was. */
    enum class Whose {
        /** His voice is not enrolled, so it may have been anyone's, his too. */
        ANYONE,

        /** Another voice than his. */
        ANOTHER,
    }

    /** Where [heard] goes, in [room]. */
    fun route(heard: Heard, room: Room): Route {
        val toHer = saidToHer(heard, room)
        if (heard.kind == Kind.SOUND || heard.text == null) {
            return when (heard.voice) {
                Voice.HIM -> Route.Overheard(heard, his = true)
                Voice.NOT_ENROLLED, Voice.UNSURE ->
                    if (heard.kind == Kind.SOUND && toHer != null) Route.Overheard(heard, his = false) else Route.Counted(Whose.ANYONE, heard)
                Voice.OTHER -> Route.Counted(Whose.ANOTHER, heard)
            }
        }
        val text = heard.text.trim()
        return when (heard.voice) {
            Voice.HIM ->
                if (toHer != null) Route.ToHer(text, fromHim = true, enrolled = true, why = toHer, heard = heard) else Route.Overheard(heard, his = true)
            // Before his voice is enrolled what is said to her is taken for his, as the push-to-talk button does.
            Voice.NOT_ENROLLED ->
                if (toHer != null) Route.ToHer(text, fromHim = true, enrolled = false, why = toHer, heard = heard) else Route.Counted(Whose.ANYONE, heard)
            Voice.OTHER, Voice.UNSURE ->
                if (toHer != null && room.othersMayTalk) Route.ToHer(text, fromHim = false, enrolled = room.enrolled, why = toHer, heard = heard)
                else Route.Counted(Whose.ANOTHER, heard)
        }
    }

    /** Why [heard] was said to her, or null when it was not. */
    fun saidToHer(heard: Heard, room: Room): Why? {
        if (heard.overHer) return Why.OVER_HER
        val text = heard.text
        if (text != null && namesHer(text, room.names)) return Why.NAME
        // Her line was still being said when this began: it came in over her.
        val during = room.spells.any { s -> s.startedAt <= heard.startedAt && (s.endedAt == null || s.endedAt >= heard.startedAt) }
        if (during) return Why.WHILE_SHE_SPEAKS
        val lastEnd = room.spells.mapNotNull { it.endedAt }.filter { it <= heard.startedAt }.maxOrNull()
        if (lastEnd != null && heard.startedAt - lastEnd <= AFTER_HER_MILLIS) return Why.AFTER_HER
        if (room.chatInFront) return Why.CHAT_IN_FRONT
        return null
    }

    /** True when [text] holds her name, as a whole word, or one of [names]. */
    fun namesHer(text: String, names: List<String> = NAMES): Boolean {
        if (WakeWordMatcher.matches(text, names)) return true
        // Kana and kanji stand without spaces: a Japanese name is found anywhere in the text.
        return names.any { name -> name.any { isKana(it) } && text.contains(name) }
    }

    private fun isKana(ch: Char): Boolean {
        val block = Character.UnicodeBlock.of(ch)
        return block == Character.UnicodeBlock.HIRAGANA || block == Character.UnicodeBlock.KATAKANA
    }
}

/**
 * Whether her chat is on the screen now, for her ears ([EarsRouting.Room.chatInFront]): set by
 * the chat screen while it is resumed. Memory only.
 */
object ChatInFront {
    @Volatile var now: Boolean = false
        private set

    /** Told each time the chat comes to the front or leaves it (her mind hears of it as an event of the phone's). */
    @Volatile var changed: ((Boolean) -> Unit)? = null

    fun shown(yes: Boolean) {
        val was = now
        now = yes
        if (was != yes) changed?.invoke(yes)
    }
}
