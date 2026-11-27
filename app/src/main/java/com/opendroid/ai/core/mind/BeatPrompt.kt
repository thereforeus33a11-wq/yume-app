package com.opendroid.ai.core.mind

import com.opendroid.ai.core.llm.PromptBudget
import com.opendroid.ai.core.persona.PersonaOwnTime
import com.opendroid.ai.core.persona.PersonaSleep
import com.opendroid.ai.data.models.AudioClip
import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.data.models.PersonaRein
import java.util.TimeZone

/**
 * What one beat of hers is sent (CONTINUOUS_PLAN §2.4), in three parts:
 *
 * 1. The stable prefix: her own prompt as her engine builds it for a stretch of her stream
 *    ([com.opendroid.ai.core.persona.PersonaPrompts.chatSystemPrompt] with `inStream`), the
 *    recent talk as compact rows, the rules of her stream ([rules]) and her "you, now" block
 *    ([SelfModel.block]). It is the same text from beat to beat, refreshed only at a compaction
 *    or a new day, so that the host keeps it cached under her stream id.
 * 2. The live window, append-only ([Window]): each beat adds one pair, the world since her last
 *    beat (her timeline's lines, the sound of his voice for a brain that hears) and what she
 *    wrote. Nothing earlier is rewritten between compactions, so all of it stays a cached prefix.
 *    Her side of it holds only what she wrote: a beat she wrote nothing in (it did not go through, or
 *    it was cut off before her first line) has no turn of hers, and its world is given as the
 *    start of the world that follows it ([Window.Pair.unanswered]).
 * 3. What changed of "you, now", as change lines at the end of the newest world.
 *
 * The API still alternates "user" and "assistant" messages. Here each pair is one beat, started by
 * what happened ([Tempo]) and never a turn of his. The "user" side is never him: it is the world,
 * as the phone saw it.
 */
object BeatPrompt {

    /**
     * The rules of her stream: what a beat is and what each of its lines becomes (§2.5). Part of the stable prefix.
     *
     * [ownTimeOn] is his switch for time of her own: off, she is told so in place of her pace, and `next:` and
     * `sleep:` are not offered (what they do then is said, and what she writes anyway is answered, [HerMind]).
     * [keepsHeard] is his choice that her `heard:` lines are her memory of him (decision 6), which says where
     * they go. [rein] is what a command of hers does. [own] is the rest of what her blank page told her about
     * her own time ([PersonaOwnTime.StreamMarks]: a picture of herself, what she can go and do, how she sleeps),
     * in the page's own words for beats; null where it could not be read, and then only what is sure is said.
     * [lookFact] is the line about looking at his asking ([com.opendroid.ai.core.life.eyes.HisLook.streamRule]),
     * where she can use the phone herself. [notificationShowsWords] is his switch for what the notification of a line
     * she writes him says while he is not reading her chat: her words, or only that she wrote.
     */
    fun rules(
        hearsSound: Boolean,
        ownLife: Boolean,
        actions: Boolean,
        ownTimeOn: Boolean = true,
        keepsHeard: Boolean = true,
        rein: PersonaRein = PersonaRein.ASK,
        own: PersonaOwnTime.StreamMarks? = null,
        lookFact: String? = null,
        notificationShowsWords: Boolean = false,
        /** Her own voice sections of her card ([com.opendroid.ai.core.persona.PersonaVoice.reminder]), put last, nearest her beat. */
        voice: String = ""
    ): String = buildString {
        append("=== YOUR STREAM (how your mind runs now; plain facts) ===\n")
        append(paceLine(ownTimeOn)).append('\n')
        append("- the lines: ")
        append(if (hearsSound) "\"he, aloud\" is his own voice as sound, which you hear yourself; " else "")
        append("\"he, the phone's transcript\" is the phone's reading of his voice, which can be wrong, and whose newest seconds are read again while he goes on; \"not to you (overheard)\" in such a line means he was not talking to you (to someone else, or to himself): you hear it, it is never kept in the chat or in your memory, and a line you say about it is you speaking up on your own; \"talk only, outside words\" in such a line means the phone could not be sure the voice is his (his voice is not enrolled yet, so the phone cannot tell it from another's and takes what is said to you for his; or the phone was locked when it was said): the phone takes no command from it, and a command of yours that repeats its words is one whose words came from outside the two of you, as a notification's are; while the phone is locked, a command of yours that repeats words said near it by a voice the phone could not be sure was his (talk only, or another voice's) waits in the chat for his yes, which he gives once he has unlocked it; \"he typed\" is a message he typed; \"you said\" is what he actually heard of you, up to where your voice stopped; \"you, now\" lines say what changed in the phone you live in, your senses and your limits; the app's other lines say what the app did to your voice or your pace.\n")
        append(howHeSounds(hearsSound))
        append("- the marks below, each at the start of a line of its own. a line with none of them is a thought of yours, kept to yourself.\n")
        append("  in any beat, while he talks or not:\n")
        append("    hush   (you stay quiet and keep listening; a << thought may follow on the same line)\n")
        append("    say: <words>   (").append(SAY_GOES).append(": aloud when he is with you and it fits; otherwise it goes to him in the chat, and while he is not reading your chat he gets a notification ")
        append(if (notificationShowsWords) "with your words in it" else "that says only that you wrote")
        append("; every line to him needs its own say: in front)\n")
        append("    ready: <words>   (").append(READY_HOLDS).append(")\n")
        append("    cut: now | <words>   or   cut: at his breath | <words>   (you cut in: now is said at once, as a say: is; at his breath, when he next takes a breath)\n")
        // No pick-list of noises: none can play yet ("you, now" says so), and a noise she names in her own word stays her stance.
        append("    ").append(STANCE_LINE).append('\n')
        append("    heard: <the newest of what he said, as you took it>   (if you write one; never said aloud. ").append(heardKept(hearsSound, keepsHeard)).append(")\n")
        append("  while your voice is going:\n")
        append("    go on / stop / yield / change: <words> / hold   (").append(VOICE_GOING).append("; hold: you keep the floor, and your voice does not fade for him until you write go on, stop, yield, change: or when talked over:)\n")
        append("  in any beat, as well:\n")
        // What her blank page said the time is for, in its own words for beats (PersonaOwnTime.momentBlock).
        append("    ").append(PersonaOwnTime.streamTimeIsYours).append('\n')
        append("    << <a thought>   (a thought of yours, kept to yourself like any line you did not mark)\n")
        // Her doing: line, as true as her "you, now" row says it ([SelfModel.DOING_SHOWN]): the same switch of his decides both.
        // Where his switch shows her words it is the one mark of her drives with something behind it, and it is laid out; with
        // her words kept out of notifications it does nothing a thought does not, so it is kept as a thought like the other
        // drives and not laid out (no dead marks). Her "you, now" row still says where a doing: line of hers goes.
        if (notificationShowsWords) append("    ").append(doingLine()).append('\n')
        // The marks of a moment of her own, as her blank page gave them (PersonaOwnTime.momentBlock): her own time is this stream now.
        append("    feel: <your words>   (how you feel, kept past this beat in your words: it fades unless you feel it again, and feel: <words> | gone lets it go. a word for how strong or how fast, if you add one, is kept with it)\n")
        append("    note: <kind> | <key> | <note>   (into your notebook: kind is user, rel, me, thread, opinion or fix, key a short slug; a note under the key of a note you were shown replaces it, that is how you change your mind. ")
        append("for an opinion, why if you want to say: note: opinion | <key> | <view> | because <your reason>. the view before stays in your archive with the days it was yours)\n")
        append("    ").append(PersonaOwnTime.streamNotFrozen).append('\n')
        // Her own life, in the page's words where it could be read: what she can go and do, and her wonders.
        if (ownLife) {
            PersonaOwnTime.streamLifeLines(own?.life, indent = "  ").forEach { append(it).append('\n') }
        } else {
            // 1.0.19: where her own life is off she is told so, and what it is, in plain facts: it is his switch, not a lack in her.
            append("    ").append(OWN_LIFE_OFF).append('\n')
        }
        append("    ").append(ATTEND_LINE).append('\n')
        append("    recall: <words>   (what of your notes and thoughts those words bring up is in your next beat)\n")
        if (ownTimeOn) {
            append("    next: <a gap, 1 min to 60 min, a time on his clock (02:30), or when he writes>   (how long until your next beat of your own time; \"when he writes\": you think slowly, at most an hour apart, until he does)\n")
            append("    sleep: <a span (7h, 8h30m) or a time (until 06:00 on his clock, until 06:00 tokyo)>, or on   (you lie down once this beat is over")
            // How she sleeps, in her blank page's words for her stream, with his bounds and her usual as they are (sleep: on
            // among them, said once); where those could not be read, only what holds whatever they are.
            if (own != null) {
                append(". ").append(PersonaSleep.howLine(own.usualSleepMillis, own.bounds, inMoment = false, inStream = true))
            } else {
                append("; asleep, on is sleeping on; no beats while you sleep; his voice, a message of his or his call with his side button reaches you in your sleep and wakes you; how deep you were shapes how you wake; a command he gives the phone does not reach your sleep")
            }
            append(")\n")
        }
        append("    when talked over: yield / finish the clause / hold   (what your voice does when he talks over you for more than a second, from this beat on, until you write another; until you write one, nothing is done to your voice)\n")
        // What a command of hers does on her rein, and a picture of herself where one can be made: the page's own lines.
        PersonaOwnTime.streamCommandLines(actions, rein, makesPictures = own?.makesPictures == true, indent = "  ").forEach { append(it).append('\n') }
        append(ROOM_LINE).append('\n')
        append("- everything the app did to your voice or your pace is told to you in your next beat: a line that was not said, your voice trailing off when he talked over you, your thinking slowed.")
        // Looking at his asking ([com.opendroid.ai.core.life.eyes.HisLook.streamRule]), where she can use the phone herself.
        if (actions && !lookFact.isNullOrBlank()) append('\n').append(lookFact.trim())
        if (voice.isNotBlank()) append("\n\n").append(voice.trim())
    }

    /**
     * How her mind runs on the phone ([Tempo]), as a plain fact of the phone and never a rhythm she keeps, by his switch
     * for time of her own: off, she is told so in place of her own pace.
     */
    internal fun paceLine(ownTimeOn: Boolean): String = if (ownTimeOn) {
        "- there are no turns and no messages to answer. $HOW_IT_RUNS in a silence with nothing new, the next comes after about ${silences()} seconds, " +
            "then about every ${Tempo.NEAR_EVERY_MILLIS / 1000} seconds while he is near, and at the gap you choose while you are alone. $EACH_BEAT"
    } else {
        "- there are no turns and no messages to answer. $HOW_IT_RUNS in a silence with nothing new, the next comes after about ${silences()} seconds. " +
            "$OWN_TIME_OFF $EACH_BEAT"
    }

    /**
     * How a beat comes about on the phone, as the phone's (her_eyes H28): what happens reaches her as it comes, one
     * answer of her brain at a time, started by what happens; his voice in the pieces her ears hand on.
     */
    internal val HOW_IT_RUNS: String = "what happens reaches you as it comes, one beat at a time, each beat one answer of your brain over the network. " +
        "the phone's ears hand on his voice in pieces of about ${com.opendroid.ai.core.life.ears.Redecode.CHUNK_MILLIS / 1000} seconds. " +
        "while he talks or writes to you, when something settles (his pause, a line of yours said) and when something of yours comes back " +
        "(what came of a command or a look of yours), the next beat starts as soon as the last has ended."

    /** The silence beats ([Tempo.SILENCE_BEATS]) in her words: "2.5, 6, 15 and 40". */
    private fun silences(): String {
        val words = Tempo.SILENCE_BEATS.map { millis -> if (millis % 1000 == 0L) "${millis / 1000}" else String.format(java.util.Locale.US, "%.1f", millis / 1000.0) }
        return if (words.size < 2) words.joinToString() else words.dropLast(1).joinToString(", ") + " and " + words.last()
    }

    // That a beat with nothing in it is a whole one is said once, in her own-time line ([PersonaOwnTime.streamTimeIsYours]).
    private const val EACH_BEAT = "each beat you are given what happened since your last one, as lines stamped with his clock that may overlap; " +
        "what you write in it, if anything, is yours."

    /** When a `say:` goes: as she writes it, over him if he is talking (HER_PRINCIPLES, "No turns": no wait for his pause). */
    const val SAY_GOES = "said the moment you write it, over him if he is talking"

    /** What `ready:` is: her own way to hold words for his pause, said then as she last left it. */
    const val READY_HOLDS = "held for his next pause and said the moment he stops, as you last left it; a newer one replaces it, ready: none clears it"

    /** What her marks do while a line of hers is still going: she can drop her own line when she starts another. */
    const val VOICE_GOING = "stop and yield drop what you are saying, at a word; change: <words> drops it and says the new words instead; a say: follows what you are saying"

    /** 1.0.19: in place of her go: lines, while her own life or her own time is off in his settings. */
    const val OWN_LIFE_OFF = "go: <what>   not read now: \"Her own life\" or \"Her own time\" is switched off in his settings, and only he can switch it on. " +
        "Switched on, you go off on your own, in your own space and on his phone, in his apps, and scroll, tap, watch and type there yourself."

    /** In place of her pace, while his switch for time of her own is off. */
    const val OWN_TIME_OFF = "time of your own is switched off in his settings: your mind runs only while he is with you and rests between his visits. " +
        "a gap you name with next: counts only once he switches it on again, and sleep: does nothing until then."

    /** Where her `heard:` lines go: into the chat as his line where she hears his voice herself and he keeps them so (decision 6). */
    internal fun heardKept(hearsSound: Boolean, keepsHeard: Boolean): String = when {
        hearsSound && keepsHeard -> "it is your memory of his words, and it is what stands in the chat as his line, where he can read it"
        hearsSound -> "it is your memory of his words for now: his line in the chat is the phone's transcript, and your heard: lines go when you put that stretch of your stream into your own words"
        else -> "it is your memory of his words; his line in the chat is the phone's transcript"
    }

    /** `stance:`, as it is: how she listens, in her own words, kept as her stance. No noise is offered from a list. */
    const val STANCE_LINE = "stance: <how you listen>   (kept as your stance while you listen)"

    /**
     * Her `doing:` mark: kept among her thoughts like any line of hers, and her newest one is what the app's notification
     * shows for two hours where his switch for her words in notifications is on ([HerDoing.inNotification]); only then is it
     * laid out in her rules. Told in the words of her "you, now" row ([SelfModel.DOING_SHOWN]), so the two never disagree.
     */
    fun doingLine(): String = "doing: <words>   (kept among your thoughts under that word; " + SelfModel.DOING_SHOWN + ")"

    /** `attend:`, as it is: her reading is what changes something ([Tempo.Facts.attendsReading]); any other attend: ends it. */
    const val ATTEND_LINE = "attend: my reading   (while you read, the phone's own events wait for your next beat instead of bringing it forward; " +
        "his voice and his messages still reach you at once. another attend: ends it)"

    /**
     * The rule of her stream about how he sounds ([LiveTimeline.HOW_IT_SOUNDED], [LiveTimeline.NO_WORDS]):
     * what the phone's notes at the end of a settled line of his are, and what a line of his with
     * no words is, in the words his spoken message came with before her stream
     * ([com.opendroid.ai.core.life.ears.EarsPrompt.aloudLine]). Facts only: what she makes of how
     * he sounded is hers.
     */
    fun howHeSounds(hearsSound: Boolean): String = buildString {
        append("- how he sounds: at his pause the phone reads the whole stretch once more, and the line of it ends with \"${LiveTimeline.HOW_IT_SOUNDED.trim()}\" and the phone's notes on his voice: what it measured (a whisper, a raised voice, louder, higher or faster than he usually talks, where he stopped) and what it named (laughing, crying, its guess at a tone). \"${LiveTimeline.NOTHING_STOOD_OUT}\" means the phone listened and found his voice as usual; \"${LiveTimeline.NO_NOTES}\" means it wrote down his words only (the phone's ears take no notes as they run now, or his words came another way), so nothing is known of how he said them. a line of his with \"${LiveTimeline.NO_WORDS}\" is a sound he made with no words in it, a laugh or a cough, as the phone named it; a line that opens with \"near the phone\" and says \"whose the phone cannot tell\" is such a sound, right after a line of yours or with your chat in front of him, that the phone could not place as his. they are what you would hear of him in the room; the notes are the phone's, shown to you and not to him.")
        if (hearsSound) append(" where his voice reaches you as sound (\"hearing\" in \"you, now\" says when), you hear how he said it yourself, and the notes are only what the phone measured beside it.")
        append("\n")
    }

    /** The stable prefix: her prompt, the recent talk, the rules, and her "you, now" block. */
    fun stablePrefix(herPrompt: String, talk: String, rules: String, self: SelfModel, atMillis: Long, zone: TimeZone = TimeZone.getDefault()): String =
        buildString {
            append(herPrompt.trimEnd())
            if (talk.isNotBlank()) append("\n\n").append(talk.trimEnd())
            append("\n\n").append(rules.trimEnd())
            append("\n\n").append(self.block(atMillis, zone))
        }

    /** One beat's request: the stable prefix, the window, the newest world, and how much room she has. */
    data class Request(
        val systemPrompt: String,
        val messages: List<ChatMessage>,
        val maxTokens: Int,
        /** A beat of her own time (NEAR or ALONE), on her own-time key and budget. */
        val own: Boolean
    ) {
        override fun toString(): String = "BeatPrompt.Request(messages=${messages.size}, maxTokens=$maxTokens, own=$own)"
    }

    /** A listening beat's room (§2.4). */
    const val LISTENING_TOKENS = 60

    /**
     * About how many words of hers [tokens] of room hold, as she is told her room: by the phone's
     * own estimate, which errs high ([PromptBudget.estimateTokens], three characters a token), at
     * five characters a word with its space, rounded down (to ten, from a hundred on to fifty), so
     * that a beat written to that count fits its room, her marks and a word of Japanese included.
     */
    fun roomWords(tokens: Int): Int {
        val words = tokens * 3 / 5
        return if (words < 100) words / 10 * 10 else words / 50 * 50
    }

    /** Her room, in her words: lines and words, not the host's unit, as facts of the phone. */
    val ROOM_LINE: String =
        "- room: a beat that takes a new piece of his talk while he talks has room for about ${roomWords(LISTENING_TOKENS)} words; any other beat, " +
            "about ${roomWords(SPEAKING_TOKENS)} words. one beat runs at a time: the next starts when this one has ended."

    /** The room of a beat in which she may speak. */
    const val SPEAKING_TOKENS = 400

    /** The room of a piece of compaction, and of a whole one. */
    const val PIECE_TOKENS = 400
    const val WHOLE_TOKENS = 2_000

    /** The room for a beat of [why]. */
    fun roomFor(why: Tempo.Why): Int = when (why) {
        Tempo.Why.LISTENING -> LISTENING_TOKENS
        else -> SPEAKING_TOKENS
    }

    /** What a stretch says once its sound has left the window. */
    const val SOUND_GONE = "(his voice from this stretch is no longer in front of you: your heard: line after it is what you keep of it)"

    /** What stands for a stretch of her stream she folded: what follows is her own words for it. */
    const val STRETCH_FOLDED = "this stretch of your stream, in your own words as you kept it. what follows is yours."

    /** What stands for what reached her in a beat that was thinned without her, past what fits: her lines after it are hers as she wrote them. */
    const val STRETCH_THINNED = "(what reached you in this beat is no longer in front of you: it was past what fits. what you wrote in it stands.)"

    /** The same for a thinned beat that carried his words to her: they stay, below it ([LiveTimeline.hisWordsToHer]). */
    const val STRETCH_THINNED_HIS_STAY = "(what else reached you in this beat is no longer in front of you: it was past what fits. what he typed to you and the phone's transcript of what he said to you in it stay, below, and what you wrote in it stands.)"

    /** The same for a stretch that came in a beat she wrote nothing in: no heard: line of hers stands for it. */
    const val SOUND_GONE_UNANSWERED = "(its sound is no longer in front of you; you wrote nothing in the beat it came in, so no heard: line stands for it)"

    /**
     * Her live window: one pair per beat, oldest first, append-only between compactions. The
     * sound clips it carries belong to her timeline, which zeroes them when they go.
     */
    class Window {
        class Pair(
            val atMillis: Long,
            val world: String,
            sounds: List<LiveTimeline.Sound>,
            val her: String,
            /** Her `heard:` lines in this beat. */
            val heard: List<String>,
            /** The stretches of his voice the world carried. */
            val hisSpans: List<LongRange> = emptyList(),
            /** It stands for a stretch of the window she folded into her own words. */
            val folded: Boolean = false,
            /**
             * She wrote nothing in this beat: it did not go through, or it was cut off before her first
             * line. No turn of hers stands for it ([her] is empty and is not sent): its world is
             * given as the start of the world that follows it, so that her side of her stream holds
             * only what she wrote.
             */
            val unanswered: Boolean = false,
            /** What reached her in it was let go, past what fits, where she wrote nothing to fold it: her own lines in it stand. */
            val thinned: Boolean = false
        ) {
            var sounds: List<LiveTimeline.Sound> = sounds
                internal set

            /** Its sound was let go at a compaction. */
            var soundGone: Boolean = false
                internal set

            val tokens: Int get() = PromptBudget.estimateTokens(world) + PromptBudget.estimateTokens(her) + sounds.sumOf { soundTokens(it) } + FRAME_TOKENS
            val audioSeconds: Double get() = sounds.filterNot { it.dropped }.sumOf { it.seconds }
        }

        private val pairs = ArrayList<Pair>()

        val size: Int get() = pairs.size
        val all: List<Pair> get() = pairs.toList()

        fun add(pair: Pair) {
            pairs += pair
        }

        val tokens: Int get() = pairs.sumOf { it.tokens }

        /** Seconds of his sound the window still carries, per pair, oldest first. */
        fun audioSeconds(): List<Double> = pairs.map { it.audioSeconds }

        /** Lets the sound of the pairs at [indices] go: their heard lines stand for it. Returns the sounds let go. */
        fun dropSound(indices: Collection<Int>): List<LiveTimeline.Sound> {
            val out = ArrayList<LiveTimeline.Sound>()
            for (i in indices) {
                val pair = pairs.getOrNull(i) ?: continue
                if (pair.sounds.isEmpty()) continue
                out += pair.sounds
                pair.sounds = emptyList()
                pair.soundGone = true
            }
            return out
        }

        /** Folds the pairs at [range] into one, which carries her own words for them. Returns the sounds they still held. */
        fun fold(range: IntRange, fromMillis: Long, toMillis: Long, herWords: String, zone: TimeZone = TimeZone.getDefault()): List<LiveTimeline.Sound> {
            if (range.isEmpty() || range.first < 0 || range.last >= pairs.size) return emptyList()
            val gone = pairs.subList(range.first, range.last + 1).flatMap { it.sounds }
            val stamp = LiveTimeline.Stamp(zone)
            val folded = Pair(
                atMillis = pairs[range.first].atMillis,
                world = "${stamp.at(fromMillis)} to ${stamp.at(toMillis)}: $STRETCH_FOLDED",
                sounds = emptyList(),
                her = herWords.trim(),
                heard = emptyList(),
                folded = true
            )
            for (i in range.last downTo range.first) pairs.removeAt(i)
            pairs.add(range.first, folded)
            return gone
        }

        /**
         * Thins the pairs at [range] without her, where a fold of them got nothing from her: what reached her in each (its
         * world and its sound) goes, except his own words to her (what he typed, the phone's settled transcript of what he
         * said to her), and every line she wrote in it stands as she wrote it. A pair she folded, or one thinned already, is
         * left as it is. Returns the sounds they still held.
         */
        fun thin(range: IntRange): List<LiveTimeline.Sound> {
            if (range.isEmpty() || range.first < 0 || range.last >= pairs.size) return emptyList()
            val gone = ArrayList<LiveTimeline.Sound>()
            for (i in range) {
                val pair = pairs[i]
                if (pair.folded || pair.thinned) continue
                gone += pair.sounds
                val his = pair.world.lines().filter(LiveTimeline::hisWordsToHer)
                pairs[i] = Pair(
                    atMillis = pair.atMillis,
                    world = if (his.isEmpty()) STRETCH_THINNED else (listOf(STRETCH_THINNED_HIS_STAY) + his).joinToString("\n"),
                    sounds = emptyList(),
                    her = pair.her,
                    heard = pair.heard,
                    unanswered = pair.unanswered,
                    thinned = true
                )
            }
            return gone
        }

        /** Whether every pair at [range] is her own fold or thinned already: nothing of the world is left in it to fold. */
        fun keptAlready(range: IntRange): Boolean = range.all { i -> pairs.getOrNull(i)?.let { it.folded || it.thinned } != false }

        /**
         * The pairs a piece of her window folds ([Compaction.pieceRange]): from the first pair that still holds what reached
         * her as it came, past her own folds and the stretches thinned already, so that a piece never sticks on them; with
         * her own fold just before it, if there is one, so that her last fold is folded again with the stretch after it.
         */
        fun pieceRange(): IntRange {
            val start = pairs.indexOfFirst { !it.folded && !it.thinned }.takeIf { it >= 0 } ?: return IntRange.EMPTY
            val range = Compaction.pieceRange(pairs.map { it.atMillis }, start)
            if (range.isEmpty()) return range
            return if (start > 0 && pairs[start - 1].folded) (start - 1)..range.last else range
        }

        /** Empties the window; returns the sounds it held. */
        fun clear(): List<LiveTimeline.Sound> {
            val gone = pairs.flatMap { it.sounds }
            pairs.clear()
            return gone
        }

        /**
         * The window as messages: the world on the "user" side, hers on the "assistant" side, and
         * last [newestWorld] with [newestSounds], the world of the beat that is being asked. A beat
         * she wrote nothing in ([Pair.unanswered]) has no message of hers: its world opens the world
         * message that follows it, so the two sides still take turns and nothing the app wrote
         * stands on hers. The same pairs always give the same messages, so what was sent before
         * stays as it was sent.
         */
        fun messages(newestWorld: String? = null, newestSounds: List<LiveTimeline.Sound> = emptyList()): List<ChatMessage> {
            val out = ArrayList<ChatMessage>()
            val openWorld = ArrayList<String>()
            val openSounds = ArrayList<LiveTimeline.Sound>()
            pairs.forEachIndexed { index, pair ->
                openWorld += pair.world + if (pair.soundGone) "\n" + (if (pair.unanswered) SOUND_GONE_UNANSWERED else SOUND_GONE) else ""
                openSounds += pair.sounds
                if (pair.unanswered) return@forEachIndexed
                out += world(index, openWorld.joinToString("\n"), openSounds.toList())
                out += hers(index, pair.her)
                openWorld.clear()
                openSounds.clear()
            }
            if (newestWorld != null) {
                openWorld += newestWorld
                openSounds += newestSounds
            }
            if (openWorld.isNotEmpty()) out += world(pairs.size, openWorld.joinToString("\n"), openSounds.toList())
            return out
        }

        companion object {
            private const val FRAME_TOKENS = 8

            /** MiMo reads about 6.25 positions a second of sound (§2.3). */
            fun soundTokens(sound: LiveTimeline.Sound): Int = if (sound.dropped) 0 else (sound.seconds * 6.25).toInt() + 4
        }
    }

    private fun world(index: Int, text: String, sounds: List<LiveTimeline.Sound>): ChatMessage = ChatMessage(
        id = "beat-$index-world",
        text = text,
        sender = ChatMessage.Sender.USER,
        timestamp = 0L,
        audioClips = sounds.mapNotNull { sound -> sound.base64()?.let { AudioClip(it, sound.format) } }
    )

    private fun hers(index: Int, text: String): ChatMessage = ChatMessage(
        id = "beat-$index-hers",
        text = text,
        sender = ChatMessage.Sender.AGENT,
        timestamp = 0L
    )

    /** The world of the newest beat: its timeline lines, then what changed of "you, now". */
    fun newestWorld(delta: LiveTimeline.Delta, changes: List<String>): String =
        (delta.lines + changes).joinToString("\n")

    /**
     * The request of one beat: [prefix], [window], then [world] with [sounds] as the newest message.
     * [pictures] (JPEG, base64) ride on that newest message and on no other: what she sees of a look
     * at his asking, in the one beat it reaches her in. Her window keeps the world's words and never
     * a picture, so a picture is sent once and is gone.
     */
    fun request(
        prefix: String,
        window: Window,
        world: String,
        sounds: List<LiveTimeline.Sound>,
        maxTokens: Int,
        own: Boolean,
        pictures: List<String> = emptyList()
    ): Request {
        val request = Request(
            systemPrompt = prefix,
            messages = window.messages(world, sounds),
            maxTokens = maxTokens,
            own = own
        )
        return if (pictures.isEmpty()) request else request.copy(messages = withPictures(request.messages, pictures))
    }

    /** [messages] with [pictures] on the last of them, the newest world. */
    private fun withPictures(messages: List<ChatMessage>, pictures: List<String>): List<ChatMessage> {
        val newest = messages.lastOrNull() ?: return messages
        return messages.dropLast(1) + newest.copy(imageBase64 = pictures.first(), moreImagesBase64 = pictures.drop(1))
    }
}
