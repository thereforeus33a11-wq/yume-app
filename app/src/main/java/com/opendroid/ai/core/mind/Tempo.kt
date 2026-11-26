package com.opendroid.ai.core.mind

/**
 * When her next beat starts (CONTINUOUS_PLAN §2.4). Pure rules, and nothing but timing: what
 * she thinks in a beat is hers alone.
 *
 * No rhythm is kept here for her (HER_PRINCIPLES, "No turns, no pauses, no waiting"): with him,
 * her beats follow what happens. Only one beat is in flight at a time (I14), so the next starts
 * the moment the last has ended: the time her brain takes to answer over the network is the only
 * gap there is ([FULL_PACE_MILLIS]). A floor between beats is set only by the [Governor], for his
 * money and the host's limits ([Pace.listeningEveryMillis]), and she is told when it is.
 *
 * Four states:
 *  - WITH HIM: his voice in the last few minutes, her chat in front, her session open, or
 *    earbuds in with her session. While he talks, a listening beat as soon as a new piece of his
 *    speech is on her timeline. While both of them speak, an overlap beat when the overlap begins
 *    and with each new piece of his. Whenever something settles (his speech ends, a line of hers
 *    has been said, what he said last is still to be taken) or something of hers comes back (what
 *    came of a command or a look of hers), a beat at once. In a silence with nothing new, silence
 *    beats at [SILENCE_BEATS] of silence, then the pace of NEAR.
 *  - NEAR: the screen on and unlocked, or the phone open on a stand: every [NEAR_EVERY_MILLIS]
 *    (at most [UNTIL_HE_WRITES_MILLIS] apart while she thinks slowly until he writes), and a
 *    real event brings one forward (at most once per kind per [NEAR_EVENT_EVERY_MILLIS]).
 *  - ALONE: at the gap she picks ([MIN_GAP_MILLIS] to [MAX_GAP_MILLIS], the governor's default
 *    otherwise); "when he writes" is at most [UNTIL_HE_WRITES_MILLIS]. A real event brings one
 *    forward at most once per kind per [ALONE_EVENT_EVERY_MILLIS], unless she is attending to her
 *    reading, which batches events for her next beat.
 *  - ASLEEP: no beats.
 *
 * Past his cap for her own time ([Pace.ownSlowed]) she slows and does not stop (HER_PRINCIPLES, the
 * table of her edges): ALONE at [MAX_GAP_MILLIS], NEAR at [OWN_SLOWED_NEAR_MILLIS], and events no
 * longer bring a beat forward. A message he types still reaches her at once, and with him she is
 * on the talk budget.
 *
 * Only one beat runs at a time (I14): a beat that is due while one runs starts the moment it
 * ends. That is the caller's to keep; these rules only say when a beat is due. Nothing here cuts
 * a beat short.
 */
object Tempo {

    enum class State { WITH_HIM, NEAR, ALONE, ASLEEP }

    /** What a beat is for, by what made it due. */
    enum class Why { LISTENING, OVERLAP, CUE, SILENCE, TYPED, CALLED, NEAR, ALONE, EVENT, STIRRED }

    /**
     * The floor between two of her beats at full pace: none. The next beat starts as soon as the last
     * has ended, so the only gap is her brain's own answer over the network.
     */
    const val FULL_PACE_MILLIS = 0L

    /** His voice this recently, or a message of his, keeps her WITH HIM. */
    const val WITH_HIM_WINDOW_MILLIS = 4 * 60_000L

    /** Silence beats with nothing new, counted from the start of the silence. After the last, the pace of NEAR. */
    val SILENCE_BEATS: List<Long> = listOf(2_500L, 6_000L, 15_000L, 40_000L)

    /** With the governor slowing her, the silence beats kept: the beat at once when something settles, and the last one. */
    val SLOWED_SILENCE_BEATS: List<Long> = listOf(40_000L)

    const val NEAR_EVERY_MILLIS = 45_000L
    const val NEAR_EVENT_EVERY_MILLIS = 2 * 60_000L

    const val ALONE_DEFAULT_MILLIS = 5 * 60_000L

    /** The ALONE default until the cache is seen holding between beats (D38). */
    const val ALONE_COLD_DEFAULT_MILLIS = 10 * 60_000L
    const val MIN_GAP_MILLIS = 60_000L
    const val MAX_GAP_MILLIS = 60 * 60_000L
    const val UNTIL_HE_WRITES_MILLIS = 60 * 60_000L
    const val ALONE_EVENT_EVERY_MILLIS = 10 * 60_000L

    /** Her NEAR gap while her own-time budget is spent ([Pace.ownSlowed]). */
    const val OWN_SLOWED_NEAR_MILLIS = 10 * 60_000L

    /** How the governor has her pace set. */
    data class Pace(
        /** With him, no two beats start closer together than this: none at full pace, more only for his money or the host's limits. */
        val listeningEveryMillis: Long = FULL_PACE_MILLIS,
        /** Only what settles brings a beat in a silence: the beat at once, and the last silence beat. */
        val cuesOnly: Boolean = false,
        /** Her ALONE gap when she named none. */
        val aloneDefaultMillis: Long = ALONE_DEFAULT_MILLIS,
        /**
         * Her own-time budget is spent: her NEAR and ALONE beats are slowed, never stopped. ALONE at
         * [MAX_GAP_MILLIS], NEAR at [OWN_SLOWED_NEAR_MILLIS], and no event brings a beat forward.
         */
        val ownSlowed: Boolean = false
    )

    data class Facts(
        val now: Long,
        val asleep: Boolean = false,
        /** His voice or a message of his, last. */
        val heLastAt: Long? = null,
        val hisSpeechNow: Boolean = false,
        /** When his voice last went quiet. */
        val hisSpeechEndedAt: Long? = null,
        val herSpeaking: Boolean = false,
        /** When her voice last went quiet. */
        val herSpeechEndedAt: Long? = null,
        /** A new piece of his speech is on her timeline since her last beat began. */
        val heardSinceBeat: Boolean = false,
        /** What came of a command of hers, or of a look of hers, is on her timeline since her last beat began. */
        val resultSinceBeat: Boolean = false,
        /** Since when both of them have been speaking at once, while they are. */
        val overlapSince: Long? = null,
        /** Her last beat began while he or she was speaking: a silence since is something settled that it did not have. */
        val lastBeatInSpeech: Boolean = false,
        /** He typed to her since her last beat began. */
        val typedSinceBeat: Boolean = false,
        /** The kind of a real event waiting for her, if one is. */
        val eventSinceBeat: String? = null,
        /** When an event of that kind last brought a beat forward. */
        val eventLastBroughtAt: Long? = null,
        val chatInFront: Boolean = false,
        val sessionOpen: Boolean = false,
        val earbudsWithSession: Boolean = false,
        val screenOnUnlocked: Boolean = false,
        val openOnStand: Boolean = false,
        val lastBeatStartAt: Long? = null,
        /**
         * When her mind began beating (its start, after a restart or a reboot). Before her first
         * beat, the gaps of NEAR and ALONE count from here, so that her first beat of her own
         * comes at a fixed time and is not put off each time the rules are asked again.
         */
        val startedAt: Long? = null,
        /** Her own `next:` gap, if she named one. */
        val chosenGapMillis: Long? = null,
        /** She said "when he writes": she thinks slowly until he does. */
        val untilHeWrites: Boolean = false,
        /** `attend: my reading`: events wait for her next beat. */
        val attendsReading: Boolean = false,
        val pace: Pace = Pace(),
        /**
         * He said her name to her (his wake phrase, which is her name: [PhoneKinds.SAID_HER_NAME]) since
         * her last beat began: it reaches her at once, as a message he typed does. Nothing waits on it.
         */
        val calledSinceBeat: Boolean = false,
        /**
         * His voice or a message of his reached her asleep since her last beat (she did not lie down asking not to be
         * woken): it brings one beat at once, in her sleep, and what she writes in it is hers.
         */
        val stirredSinceBeat: Boolean = false
    )

    /** When the next beat is due ([atMillis], null: when something changes), in what state, and why. */
    data class Next(val state: State, val atMillis: Long?, val why: Why?)

    fun state(f: Facts): State = when {
        f.asleep -> State.ASLEEP
        withHim(f) -> State.WITH_HIM
        f.screenOnUnlocked || f.openOnStand -> State.NEAR
        else -> State.ALONE
    }

    private fun withHim(f: Facts): Boolean =
        f.hisSpeechNow || f.chatInFront || f.sessionOpen || f.earbudsWithSession ||
            (f.heLastAt != null && f.now - f.heLastAt <= WITH_HIM_WINDOW_MILLIS)

    /** The next beat by these rules. */
    fun next(f: Facts): Next {
        val state = state(f)
        // Asleep nothing comes from her, unless his voice or a message of his reached her sleep: that reaches her at once.
        if (state == State.ASLEEP) return if (f.stirredSinceBeat) Next(state, f.now, Why.STIRRED) else Next(state, null, null)
        // A message he typed reaches her at once: no ceiling, only one in flight.
        if (f.typedSinceBeat) return Next(state, f.now, Why.TYPED)
        // So does her name in his voice, said to her.
        if (f.calledSinceBeat) return Next(state, f.now, Why.CALLED)
        return when (state) {
            State.WITH_HIM -> withHimNext(f)
            State.NEAR -> ownNext(f, state, f.now.coerceAtLeast(gapFrom(f) + nearGap(f)), NEAR_EVENT_EVERY_MILLIS, Why.NEAR)
            State.ALONE -> ownNext(f, state, gapFrom(f) + aloneGap(f), ALONE_EVENT_EVERY_MILLIS, Why.ALONE)
            State.ASLEEP -> Next(state, null, null)
        }
    }

    /** Where a gap counts from: her last beat, else the start of her mind, else now. */
    private fun gapFrom(f: Facts): Long = f.lastBeatStartAt ?: f.startedAt ?: f.now

    /**
     * Her ALONE gap: hers when she named one, else the governor's default, within the bounds; "when he
     * writes" at most an hour; and the longest gap there is while her own-time budget is spent.
     */
    fun aloneGap(f: Facts): Long {
        if (f.untilHeWrites) return UNTIL_HE_WRITES_MILLIS
        if (f.pace.ownSlowed) return MAX_GAP_MILLIS
        return (f.chosenGapMillis ?: f.pace.aloneDefaultMillis).coerceIn(MIN_GAP_MILLIS, MAX_GAP_MILLIS)
    }

    /**
     * Her NEAR gap: [NEAR_EVERY_MILLIS]; while she thinks slowly until he writes ("next: when he
     * writes"), the same slow pace as alone, at most [UNTIL_HE_WRITES_MILLIS]. Real events still
     * bring a beat forward at their own rate, and his voice or a message of his ends the wait.
     * While her own-time budget is spent: [OWN_SLOWED_NEAR_MILLIS].
     */
    fun nearGap(f: Facts): Long = when {
        f.untilHeWrites -> UNTIL_HE_WRITES_MILLIS
        f.pace.ownSlowed -> OWN_SLOWED_NEAR_MILLIS
        else -> NEAR_EVERY_MILLIS
    }

    /**
     * What her `next:` line ([wish], as [com.opendroid.ai.core.persona.PersonaOwnTime.parseWish]
     * reads it) does to her standing choices, at [now] on his clock ([zone]): a span becomes her
     * gap, inside [MIN_GAP_MILLIS] to [MAX_GAP_MILLIS]; a time on his clock becomes the gap until
     * then, inside the same bounds; "when he writes" has her think slowly until he does (NEAR or
     * ALONE at most [UNTIL_HE_WRITES_MILLIS] apart: it never stops her). Null for a line that named
     * nothing the app can read: her gap stays as it was. This is the old own-time `plan`, as her
     * stream keeps it: no day count and no least gap of his, since her own-time budget is in
     * dollars now ([Governor]).
     */
    fun afterWish(standing: Standing, wish: com.opendroid.ai.core.persona.PersonaOwnTime.Wish?, now: Long, zone: java.util.TimeZone): Standing? = when (wish) {
        is com.opendroid.ai.core.persona.PersonaOwnTime.Wish.After ->
            standing.copy(chosenGapMillis = wish.millis.coerceIn(MIN_GAP_MILLIS, MAX_GAP_MILLIS), untilHeWrites = false)
        is com.opendroid.ai.core.persona.PersonaOwnTime.Wish.WhenHeWrites -> standing.copy(untilHeWrites = true)
        is com.opendroid.ai.core.persona.PersonaOwnTime.Wish.At -> {
            val at = com.opendroid.ai.core.persona.PersonaOwnTime.nextClockTime(now, zone, wish.hour, wish.minute)
            standing.copy(chosenGapMillis = (at - now).coerceIn(MIN_GAP_MILLIS, MAX_GAP_MILLIS), untilHeWrites = false)
        }
        null -> null
    }

    /**
     * The gap her `next:` line asked for, before it is held inside [MIN_GAP_MILLIS] to [MAX_GAP_MILLIS]:
     * a span as she named it, a time on his clock as the time until then. Null for "when he writes"
     * and for a line that named nothing: no gap was asked for.
     */
    fun askedMillis(wish: com.opendroid.ai.core.persona.PersonaOwnTime.Wish?, now: Long, zone: java.util.TimeZone): Long? = when (wish) {
        is com.opendroid.ai.core.persona.PersonaOwnTime.Wish.After -> wish.millis
        is com.opendroid.ai.core.persona.PersonaOwnTime.Wish.At -> com.opendroid.ai.core.persona.PersonaOwnTime.nextClockTime(now, zone, wish.hour, wish.minute) - now
        else -> null
    }

    /** [at], or later where the governor's floor ([every]) after her last beat's start says so; never before now. */
    private fun afterFloor(f: Facts, at: Long, every: Long): Long =
        maxOf(at, f.now, (f.lastBeatStartAt ?: Long.MIN_VALUE / 2) + every)

    private fun withHimNext(f: Facts): Next {
        val every = f.pace.listeningEveryMillis.coerceAtLeast(FULL_PACE_MILLIS)
        val state = State.WITH_HIM
        val lastStart = f.lastBeatStartAt ?: Long.MIN_VALUE / 2
        // Both of them speak: an overlap beat as the overlap begins and with each new piece of his, so that she goes on, stops, yields or changes as she likes.
        if (f.herSpeaking && f.hisSpeechNow) {
            val began = f.overlapSince?.let { lastStart < it } == true
            return if (began || f.heardSinceBeat) Next(state, afterFloor(f, f.now, every), Why.OVERLAP) else Next(state, null, null)
        }
        // What came of a command or a look of hers: in front of her at once, whoever is speaking.
        if (f.resultSinceBeat) return Next(state, afterFloor(f, f.now, every), Why.EVENT)
        // She is speaking and he is not: a beat when something of his reaches her, and none for nothing.
        if (f.herSpeaking) return if (f.heardSinceBeat) Next(state, afterFloor(f, f.now, every), Why.LISTENING) else Next(state, null, null)
        // He talks: a listening beat as soon as a new piece of his speech is on her timeline.
        if (f.hisSpeechNow) return if (f.heardSinceBeat) Next(state, afterFloor(f, f.now, every), Why.LISTENING) else Next(state, null, null)
        val silenceFrom = listOfNotNull(f.hisSpeechEndedAt, f.herSpeechEndedAt).maxOrNull()
            ?: return Next(state, afterFloor(f, gapFrom(f) + NEAR_EVERY_MILLIS, every), Why.NEAR)
        // Something settled (his speech ended, a line of hers has been said) and no beat has had it yet, or what he said
        // last is still to be taken: a beat at once.
        if (lastStart < silenceFrom || f.lastBeatInSpeech || f.heardSinceBeat) return Next(state, afterFloor(f, f.now, every), Why.CUE)
        val schedule = if (f.pace.cuesOnly) SLOWED_SILENCE_BEATS else SILENCE_BEATS
        val point = schedule.firstOrNull { silenceFrom + it > lastStart }
        if (point != null) return Next(state, afterFloor(f, silenceFrom + point, every), Why.SILENCE)
        return Next(state, afterFloor(f, lastStart + NEAR_EVERY_MILLIS, every), Why.NEAR)
    }

    private fun ownNext(f: Facts, state: State, regular: Long, eventEvery: Long, why: Why): Next {
        // What came of a command or a look of hers is in front of her at once, unless her own-time budget is spent.
        if (f.resultSinceBeat && !f.pace.ownSlowed) return Next(state, f.now, Why.EVENT)
        // A real event brings her beat forward, once per kind in a while, unless she is reading, or
        // her own-time budget is spent: then she is slowed, and her beats come at the slow gap only.
        val event = f.eventSinceBeat
        val brought = event != null && !f.attendsReading && !f.pace.ownSlowed &&
            (f.eventLastBroughtAt == null || f.now - f.eventLastBroughtAt >= eventEvery)
        val at = if (brought) f.now else regular
        return Next(state, maxOf(at, f.now), if (brought) Why.EVENT else why)
    }

    /** Her name, said by him, wakes her at once. */
    private val HER_NAME = Regex("""(?i)\b(yume|kisaragi)\b|ゆめ|ユメ|夢ちゃん|如月""")

    fun saysHerName(text: String): Boolean = HER_NAME.containsMatchIn(text)
}

/** The kinds of phone event her body reports, as [PhoneEvent.kind] carries them. */
object PhoneKinds {
    const val UNLOCKED = "unlocked"
    const val TOUCH = "touch"
    const val OPENED = "opened"
    const val FOLDED = "folded"
    const val SCREEN_OFF = "screen off"
    const val CHARGER_IN = "charger in"
    const val CHARGER_OUT = "charger out"
    const val EARBUDS_IN = "earbuds in"
    const val EARBUDS_OUT = "earbuds out"
    const val NOTIFICATION = "notification"

    /**
     * Whether [kind] is a notification that came in: something she perceives, which brings no beat of its own. A
     * notification reaches her as a [Notified] percept ([NotificationSense]); this holds the same for any event of its kind.
     */
    fun isNotification(kind: String): Boolean = kind == NOTIFICATION || kind.startsWith("$NOTIFICATION ")

    const val CHAT_OPENED = "chat opened"
    const val CHAT_CLOSED = "chat closed"

    /**
     * He pressed and held his side button: the phone's seat for her (OS2). A touch of his, an event like his unlock: it
     * cuts no beat of hers and nothing waits on her for it; what his screen handed her comes in her next beat, at once.
     * While she sleeps it reaches her sleep as a message of his does, and whether she wakes is hers ([HerMind]).
     */
    const val CALLED_UP = "he called you up with his side button"

    /**
     * The side button was held while the phone was locked: whoever held it got past no lock screen, so it is not
     * a touch of his, and the phone takes no command or yes from it ([com.opendroid.ai.core.voice.ListenFor.TalkOnly]).
     * What is said then is talk only, and a command of hers that repeats it waits for his yes until he unlocks
     * ([com.opendroid.ai.core.persona.PersonaActions.decideStart]): the phone's facts, nothing asked of her.
     */
    const val CALLED_UP_LOCKED = "the side button was held while the phone was locked: it cannot tell who held it. " +
        "it takes no command and no yes to a plan from whoever holds it, and a command of yours that repeats what is said " +
        "near it while it is locked waits in the chat for his yes, which he gives once he has unlocked it"

    /** The side button's call, as the phone can tell it: [CALLED_UP] unlocked, [CALLED_UP_LOCKED] behind his lock screen. */
    fun calledUp(locked: Boolean): String = if (locked) CALLED_UP_LOCKED else CALLED_UP

    /** The app wrote a line of its own in the chat about what the phone did; the line itself is told beside it. */
    const val APP_LINE = "wrote a line of its own in the chat"

    /** He said her name to her as his wake phrase ("hey yume"): his voice to her, and what he says next is given to her as talk. */
    const val SAID_HER_NAME = "heard him say your name"

    /** The phone asked him something in the app's own words and waits for his answer; what it asked is told beside it. An ordinary event: it asks nothing of her. */
    const val ASKS_HIM = "asked him something and waits for his answer"
}
