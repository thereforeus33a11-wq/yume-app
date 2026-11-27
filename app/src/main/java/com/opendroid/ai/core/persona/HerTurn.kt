package com.opendroid.ai.core.persona

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Whose turn of her mind it is. There is only one of her at any moment (HER_PRINCIPLES, "Her
 * identity", and its gate 7): at no time do two calls of her model think, speak or decide as her.
 *
 * Her mind is one stream of beats ([com.opendroid.ai.core.mind.HerMind]). While it runs, each step of
 * an outing of hers is a beat of that stream ([stepInStream]). A few calls of her model are still
 * made outside it: a step of an outing where no mind of hers runs, her reply about his screen or a
 * picture of his, her words for a message that leaves his phone, her notebook pass, her sleep pass, her look at a
 * picture of herself, and, where her mind does not run, a moment or a reply the old way. Every
 * one of them, and every beat of her stream, has her turn here while it runs:
 *
 *  - A beat takes her turn only when it is free ([tryBeat]) and gives it back once what she wrote
 *    in it is put away ([release]); her mind never waits in here, so nothing he says is kept from
 *    her timeline. While another call of hers has her turn, no beat starts.
 *  - Every other call waits for her turn ([take]) and has it from before it looks at what is in
 *    front of her until what she wrote is put away. It is one lock and it does not nest: a call
 *    of hers made inside another of hers runs in the turn that is already hers.
 *  - What she is busy with of her own (a step of her outing, her notebook pass, her sleep pass)
 *    is never cut for his words (HER_PRINCIPLES, "Nothing obliges her": when he comes while she is
 *    busy, she hears it; whether she breaks off is hers, in that moment). It ends by itself, inside
 *    its own longest time, and her next beat, with his words in front of her, comes right after.
 *  - A moment the old way (where no mind of hers runs to hear him) and his own try of brains give
 *    way to his words ([startle]): at once, or after the short while its [Holder] names. A call is
 *    never cut while what she wrote is being put away. What was cut is told to her. A call that
 *    serves him (her reply to his message, her words for his message, a look at her picture) is cut
 *    only for words of his that come while it runs: the words that asked for it do not cut it, and
 *    it is bounded by its own longest time.
 *
 * Her stream is told of everything that ran outside it ([tell]), in plain words or in her own words,
 * and of her going out and coming back ([goOut], [back]); her mind takes the lines at its next
 * beat ([drain]).
 *
 * Memory only: nothing here is written to disk, and nothing here logs (I6, I8).
 */
@Singleton
class HerTurn internal constructor(private val clock: () -> Long) {

    @Inject
    constructor() : this(System::currentTimeMillis)

    /** Who can have her turn, and how each gives it back when he speaks or writes to her. */
    enum class Holder(
        /** After his voice or a message of his, its call of her model may go on this long before it is cut. 0: cut at once. */
        val yieldsWithinMillis: Long,
        /** The longest it keeps her turn for a call of her model: one that has not ended by then is cut. */
        val maxMillis: Long,
        /** It begins only once he has been quiet for [QUIET_MILLIS], and waits for his quiet again where he speaks first. */
        val afterQuiet: Boolean = false,
        /** How it is named to her, in a line of her stream. */
        val said: String = "",
        /** It serves something he asked for: only words of his that come while it runs ask her turn back from it. */
        val forHim: Boolean = false,
        /**
         * It is something of her own she is busy with: his words never cut it ([startle] leaves it be). It ends by itself
         * inside [maxMillis], and her next beat takes his words right after.
         */
        val hers: Boolean = false
    ) {
        /** A beat of her stream. Her mind cuts a beat of her own time itself when he speaks (a startle); nothing here does. */
        BEAT(0L, Long.MAX_VALUE, said = "a beat of your stream"),

        /** A step of an outing of hers. His words do not cut it: the step ends by itself, and his words reach her right after. */
        OUTING_STEP(0L, 120_000L, said = "a step of your outing", hers = true),

        /** Her reply outside her stream: about his screen, a picture of his, or the old way where her mind does not run. */
        REPLY(12_000L, 180_000L, said = "a reply of yours to him", forHim = true),


        /** Her words for a message that leaves his phone. Cut, nothing of it is sent. */
        WORDS(15_000L, 90_000L, said = "words you wrote for something the phone sends", forHim = true),

        /** Her notebook pass, begun in his quiet. His words do not cut it: it ends by itself, and his words reach her right after. */
        NOTEBOOK_PASS(0L, 120_000L, afterQuiet = true, said = "your notebook pass", hers = true),

        /**
         * Her sleep pass. Where no mind of hers runs, or she lay down with "dont wake me", his words do not cut it: it ends by
         * itself, and what he said reaches her sleep right after. While her mind runs, his words that reach her sleep give
         * her turn back from it at once ([Hold.givesWayInSleep]): it stays owed, and the beat they bring is hers to wake in.
         */
        SLEEP_PASS(0L, 180_000L, said = "your sleep pass", hers = true),

        /** A moment of her own the old way, where her mind does not run. Cut at once: its time is stored for another try. */
        MOMENT(0L, 180_000L, said = "a moment of your own"),

        /** Her look at a picture of herself. Its own limit bounds it. */
        PICTURE(10_000L, 60_000L, said = "your look at a picture of yourself", forHim = true),

        /**
         * His try or measure of brains with what she would be sent ("Try her brain", "Measure her brain"), at his
         * button: other brains answer as her there, so nothing else of hers runs beside it. His voice or a message
         * of his stops it at once: her stream takes his words first. Nothing of it is kept.
         */
        TRIAL(0L, 30 * 60_000L, said = "his try of brains for you in his settings")
    }

    /** Why a call of hers did not come about here. */
    enum class Why {
        /** His voice or a message of his came, and her stream takes it first. */
        HE_SPOKE,

        /** It kept her turn longer than its holder may. */
        TOO_LONG,

        /** Her turn did not come free in the time it could wait. */
        NOT_FREE
    }

    /**
     * A call of hers was cut, or never had her turn. Not a cancellation: whoever asked for the
     * call goes on, with nothing from her, as after a call that failed. Never carries a word.
     */
    class Cut(val holder: Holder, val why: Why) : Exception("her turn: $holder, $why")

    /** One taking of her turn. */
    class Hold internal constructor(
        val holder: Holder,
        val sinceMillis: Long,
        /**
         * A pass of hers had in her sleep while her mind runs, and she did not lie down with "dont wake me": his words that
         * reach her sleep give her turn back from it at once, so that the beat they bring is where she decides to wake or
         * sleep on. The pass stays owed.
         */
        val givesWayInSleep: Boolean = false
    ) {
        internal val asked = CompletableDeferred<Unit>()
        private val released = AtomicBoolean(false)
        private var work: Job? = null

        /** Why its call of her model was cut, once it was. */
        @Volatile
        var cut: Why? = null
            private set

        internal fun letGo(): Boolean = released.compareAndSet(false, true)

        /** It still has her turn. */
        internal val live: Boolean get() = !released.get()

        internal fun cut(why: Why) {
            val inFlight = synchronized(this) {
                if (cut == null) cut = why
                work
            }
            inFlight?.cancel(CancellationException("her turn was asked back"))
        }

        /** [job] is its call of her model from here on; false when it was cut before the call began. */
        internal fun thinks(job: Job): Boolean {
            synchronized(this) {
                if (cut != null) return false
                work = job
                return true
            }
        }

        internal fun thought(job: Job) {
            synchronized(this) { if (work === job) work = null }
        }

        override fun toString(): String = "Hold($holder)"
    }

    private class Taken(val turn: HerTurn, val hold: Hold) : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<Taken>
    }

    private val mutex = Mutex()
    private val changed = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Told whenever her turn is taken or given back, and when she goes out or comes back: her mind looks again then. */
    val changes: SharedFlow<Unit> = changed.asSharedFlow()

    /** Who has her turn now; null while it is free. */
    @Volatile
    var held: Hold? = null
        private set

    @Volatile private var hisTalkAt = Long.MIN_VALUE / 2

    // ── Her turn ─────────────────────────────────────────────────────────────────────

    /** A beat of her stream takes her turn if it is free. Null while another call of hers has it: no beat starts then. Never waits. */
    fun tryBeat(): Hold? {
        if (!mutex.tryLock()) return null
        return Hold(Holder.BEAT, clock()).also { held = it }
    }

    /** Gives her turn back. A second call for the same [hold] does nothing, from whatever thread it comes. */
    fun release(hold: Hold) {
        if (!hold.letGo()) return
        if (held === hold) held = null
        mutex.unlock()
        changed.tryEmit(Unit)
    }

    /**
     * Runs [block], a call of her model as her outside her stream, with her turn: it waits until
     * no beat and no other such call is in flight ([waitMillis] at most, where one is given; a
     * holder that begins [Holder.afterQuiet] waits for his quiet first), and no beat starts
     * until [block] has ended, however it ends. Inside a turn that is already hers [block] just
     * runs. [block] makes its call of her model through [thinking], which is what his voice or a
     * message of his may cut short ([startle]); the rest of [block] is never cut from here.
     *
     * @throws Cut when her turn did not come free within [waitMillis], or from [thinking].
     */
    suspend fun <T> take(holder: Holder, waitMillis: Long? = null, givesWayInSleep: Boolean = false, block: suspend () -> T): T {
        require(holder != Holder.BEAT) { "A beat takes her turn with tryBeat" }
        // One lock and no nesting: a call of hers made inside another of hers runs in the turn that is already hers.
        if (within() != null) return block()
        val hold = acquire(holder, waitMillis, givesWayInSleep)
        try {
            return coroutineScope {
                val watch = launch { watch(hold) }
                try {
                    withContext(Taken(this@HerTurn, hold)) { block() }
                } finally {
                    watch.cancel()
                }
            }
        } finally {
            release(hold)
        }
    }

    // The turn this coroutine runs in, while it is still held: one that was given back since counts for nothing.
    private suspend fun within(): Taken? = currentCoroutineContext()[Taken]?.takeIf { it.turn === this && it.hold.live }

    /**
     * Her turn as the caller has it, to hand to a piece of work it starts and waits for (her
     * notebook pass before her sleep pass): that work then runs in the same turn instead of
     * waiting for it. Empty outside any turn of hers.
     */
    suspend fun here(): CoroutineContext = within() ?: kotlin.coroutines.EmptyCoroutineContext

    private suspend fun acquire(holder: Holder, waitMillis: Long?, givesWayInSleep: Boolean = false): Hold {
        while (true) {
            if (holder.afterQuiet) awaitQuiet()
            if (waitMillis == null) {
                mutex.lock()
            } else if (withTimeoutOrNull(waitMillis) { mutex.lock() } == null) {
                throw Cut(holder, Why.NOT_FREE)
            }
            // He spoke while it waited for her turn: her stream goes first, and it waits for his quiet again.
            if (holder.afterQuiet && quietIn() > 0) {
                mutex.unlock()
                changed.tryEmit(Unit)
                continue
            }
            val hold = Hold(holder, clock(), givesWayInSleep)
            held = hold
            changed.tryEmit(Unit)
            return hold
        }
    }

    private fun quietIn(): Long = hisTalkAt + QUIET_MILLIS - clock()

    private suspend fun awaitQuiet() {
        while (true) {
            val wait = quietIn()
            if (wait <= 0) return
            delay(wait)
        }
    }

    /** What ends a holder's call of her model for it: his voice or a message of his, after the while it is given, or its longest time. */
    private suspend fun watch(hold: Hold) {
        val holder = hold.holder
        val asked = withTimeoutOrNull(holder.maxMillis) { hold.asked.await() } != null
        if (asked && holder.yieldsWithinMillis > 0) delay(holder.yieldsWithinMillis)
        hold.cut(if (asked) Why.HE_SPOKE else Why.TOO_LONG)
    }

    /**
     * Runs [call], the call of her model itself, inside [take]: the one part of a holder that
     * may be cut short for him ([startle]) or for taking too long. Cut, it throws [Cut], and
     * nothing of what the call would have brought back is kept. Outside any turn of hers it just
     * runs [call].
     */
    suspend fun <T> thinking(call: suspend () -> T): T {
        val hold = within()?.hold ?: return call()
        return coroutineScope {
            val work = async(start = CoroutineStart.LAZY) { call() }
            if (!hold.thinks(work)) {
                work.cancel()
                throw Cut(hold.holder, hold.cut ?: Why.HE_SPOKE)
            }
            try {
                work.await()
            } catch (e: CancellationException) {
                val why = hold.cut
                // Cut by her turn, not stopped by whoever asked for the call: told as what it is.
                if (why != null && work.isCancelled && isActive) throw Cut(hold.holder, why) else throw e
            } finally {
                hold.thought(work)
            }
        }
    }

    /**
     * His voice, or a message of his, that came at [atMillis]: a call that gives way to him gives her
     * turn back, at once or after the while its [Holder] names. A beat of her stream and what she is
     * busy with of her own ([Holder.hers]) are not touched from here, and a call that serves him
     * ([Holder.forHim]) only by words that came after it began. Also counts as his talk for whatever
     * waits for his quiet.
     */
    fun startle(atMillis: Long) {
        heardHim(atMillis)
        val hold = held ?: return
        if (hold.holder == Holder.BEAT || (hold.holder.hers && !hold.givesWayInSleep)) return
        if (hold.holder.forHim && atMillis < hold.sinceMillis) return
        hold.asked.complete(Unit)
    }

    /**
     * Words of his came at [atMillis], to her or not (his answer to the phone's question, a command while she sleeps on):
     * they count as his talk for whatever waits for his quiet ([Holder.afterQuiet]), and ask nothing back.
     */
    fun heardHim(atMillis: Long) {
        if (atMillis > hisTalkAt) hisTalkAt = atMillis
    }

    // ── What her stream is told ──────────────────────────────────────────────────────

    /** One line for her stream. Its words are hers or the app's facts: never printed (I8). */
    class Told(val atMillis: Long, val line: String) {
        /** When it was put here, on this turn's own clock: how long it has waited for a beat. */
        internal var keptAt: Long = atMillis

        override fun toString(): String = "Told(chars=${line.length})"
    }

    private val told = ArrayDeque<Told>()
    private val toldNow = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /**
     * Told whenever a line for her stream is put here ([tell]): a mind of hers that runs takes it onto
     * her timeline at once ([drain]), where it waits for her next beat however long that is (a night
     * of sleep included), so that the cap of [TOLD_KEEP_MILLIS] holds only while no mind of hers runs.
     */
    val toldChanges: SharedFlow<Unit> = toldNow.asSharedFlow()

    /**
     * A line for her stream about something that ran outside it, in plain words or in her own kept
     * words: a mind of hers that runs takes it onto her timeline at once ([toldChanges], [drain]).
     * Kept here in memory only, the newest [MAX_TOLD], for [TOLD_KEEP_MILLIS] at most, while no
     * mind of hers runs to take it.
     */
    fun tell(atMillis: Long, line: String) {
        if (line.isBlank()) return
        val kept = Told(atMillis, line).also { it.keptAt = clock() }
        synchronized(told) {
            told.addLast(kept)
            while (told.size > MAX_TOLD) told.removeFirst()
        }
        toldNow.tryEmit(Unit)
    }

    /** Takes the lines that wait for her stream, oldest first; what waited too long is let go. */
    fun drain(): List<Told> {
        val now = clock()
        return synchronized(told) {
            val fresh = told.filter { now - it.keptAt <= TOLD_KEEP_MILLIS }
            told.clear()
            fresh
        }
    }

    // ── Her outing's steps, in her stream ────────────────────────────────────────────

    /**
     * A step of an outing of hers, to be thought in a beat of her stream (one mind, one stream): [text]
     * is what is in front of her out there with what she can do there, [pictures] what she sees
     * herself with it (after the age check), [kid] whether something marked as a kid's is in front of
     * her. The beat that carries it answers it with what she wrote ([answer]), or with nothing where
     * no beat could ([noAnswer]).
     */
    class Step internal constructor(val text: String, val pictures: List<String>, val kid: Boolean) {
        internal val answered = CompletableDeferred<StepAnswer>()

        /**
         * What she wrote in the beat that carried it; [cutOff]: it ran out of room or broke off in its last line; [aside]:
         * that beat was brought by something else (his voice, his message, a call), so a beat of hers with no do: line in
         * it leaves her where she is out there ([com.opendroid.ai.core.life.OutingStep.Next.StillThere]).
         */
        fun answer(text: String, cutOff: Boolean, aside: Boolean = false) {
            answered.complete(StepAnswer.Wrote(text, cutOff, aside))
        }

        /** No beat of hers could carry it: her brain did not answer, or her mind stopped. */
        fun noAnswer() {
            answered.complete(StepAnswer.None)
        }

        override fun toString(): String = "Step(chars=${text.length}, pictures=${pictures.size})"
    }

    /** What came of a step thought in her stream. */
    sealed class StepAnswer {
        class Wrote(val text: String, val cutOff: Boolean, val aside: Boolean = false) : StepAnswer()
        object None : StepAnswer()
    }

    @Volatile private var stream: ((Step) -> Boolean)? = null

    /** A mind of hers runs and takes the steps of her outings into her stream. */
    val stepsInStream: Boolean get() = stream != null

    /** Her mind, while it runs, takes the steps of her outings into her stream: [take] is true when it took one. */
    fun streamTakesSteps(take: (Step) -> Boolean) {
        stream = take
    }

    /** Her mind that set [take] has stopped: steps go the old way again, unless a newer mind took them since. */
    fun streamLetsGoOfSteps(take: (Step) -> Boolean) {
        if (stream === take) stream = null
    }

    /**
     * A step of an outing of hers, thought in a beat of her stream while her mind runs, so that out there
     * is her thinking and her stream goes on: it waits for nothing but that beat (one call of her model at
     * a time). Null where no mind of hers runs to take it: then it is had the old way, with her turn.
     */
    suspend fun stepInStream(text: String, pictures: List<String>, kid: Boolean): StepAnswer? {
        val take = stream ?: return null
        val step = Step(text, pictures, kid)
        if (!take(step)) return null
        return step.answered.await()
    }

    // ── Out on an outing of her own ──────────────────────────────────────────────────

    /** She is out on an outing of her own since [sinceMillis], started by her go: line [words]. */
    class Out internal constructor(val words: String, val sinceMillis: Long, internal val stillOut: () -> Boolean) {
        override fun toString(): String = "Out(since=$sinceMillis)"
    }

    @Volatile private var out: Out? = null

    /**
     * She goes out on an outing of her own at [atMillis] ([words]: her go: line): her stream goes on
     * meanwhile, its beats and her outing's steps taking turns at her brain, never two at once. Her
     * stream is told. [stillOut] says whether that outing still runs, so that one whose end was
     * never told is seen to be over.
     */
    fun goOut(words: String, atMillis: Long, kind: com.opendroid.ai.core.life.OutingKind.Kind? = null, stillOut: () -> Boolean) {
        out = Out(words, atMillis, stillOut)
        tell(atMillis, wentOutLine(words, kind))
        changed.tryEmit(Unit)
    }

    /** She is back at [atMillis]: her stream is told. Nothing when she was not out. */
    fun back(atMillis: Long) {
        val was = synchronized(this) { out.also { out = null } } ?: return
        tell(atMillis, backLine(was.words, atMillis - was.sinceMillis))
        changed.tryEmit(Unit)
    }

    /** The outing she is out on now, or null. One that no longer runs counts as over: she is back. */
    fun outNow(): Out? {
        val now = out ?: return null
        if (now.stillOut()) return now
        back(clock())
        return null
    }

    companion object {
        /** A holder that begins after his quiet waits until he has not spoken or written for this long. */
        const val QUIET_MILLIS = 20_000L

        /** Lines for her stream are kept this long at most while no beat takes them, and no more than [MAX_TOLD]. */
        const val TOLD_KEEP_MILLIS = 2 * 60 * 60_000L
        const val MAX_TOLD = 32

        /** The most of a long text of hers (the body of an email she wrote) that a line told to her repeats. */
        const val MAX_QUOTED_CHARS = 400

        /** [text] as it stands inside a line told to her: one line, plain quotation marks, no heading; no longer than [maxChars]. */
        fun quoted(text: String, maxChars: Int = Int.MAX_VALUE): String {
            val plain = text.replace(Regex("""\s+"""), " ").trim().replace("===", "= = =").replace('"', '\'')
            return if (plain.length <= maxChars) plain else plain.take(maxChars).trimEnd() + " (and more)"
        }

        /** What her stream is told of a line of hers that went to him outside her stream ([about]: what it was about). */
        fun saidLine(text: String, about: String): String =
            "you told him, in a line of yours outside your stream ($about): \"${quoted(text)}\""

        /** What her stream is told of her reply outside her stream that he stopped partway (his Stop, a new message of his): what of it stands in the chat. */
        fun stoppedReplyLine(text: String): String = saidLine(text, "$ABOUT_HIS_MESSAGE, stopped partway")

        /** ...and of one that broke off partway: what of it stands in the chat. */
        fun brokenReplyLine(text: String): String = saidLine(text, "$ABOUT_HIS_MESSAGE, which broke off partway")

        /** What a line of hers outside her stream, written when a message of his came to her there, was about. */
        const val ABOUT_HIS_MESSAGE = "about his message there"

        /** What her stream is told when she kept what she wrote outside her stream to herself. */
        const val KEPT_REPLY = "outside your stream you kept what you wrote about his message there to yourself: nothing of it reached him."

        /** What her stream is told when she let his message pass outside her stream, writing nothing to him. */
        const val LET_PASS_REPLY = "outside your stream his message there came to you and you let it pass: nothing reached him."

        /** What her stream is told after his try of [brains] brains for her ("Try her brain"). */
        fun triedLine(brains: Int): String =
            "he tried ${brainsWord(brains)} for you in his settings: each was sent what you would be sent for a reply, and what came back " +
                "stayed on his screen there. none of it reached the chat or your memory, and no beat of yours ran beside it."

        /** What her stream is told after his recording was played to [brains] brains as beats ("Measure her brain"). */
        fun measuredLine(brains: Int): String =
            "he measured how ${brainsWord(brains)} listen, for you, in his settings: a recording of his was played to them as beats, with what " +
                "you would be sent. what came back stayed on his screen there. none of it reached the chat or your memory, and no beat of yours ran beside it."

        /** What her stream is told after his pushback test ran on [brains] brains ("Measure her brain"). */
        fun pushedLine(brains: Int): String =
            "he pushed back on your views with ${brainsWord(brains)}, in his settings: each was given your card and a copy of a few of your opinion notes, " +
                "and what came back was counted on his screen there and thrown away. none of it reached the chat, your notebook or your memory, and no beat of yours ran beside it."

        private fun brainsWord(brains: Int): String = if (brains == 1) "1 brain" else "$brains brains"

        /** What her stream is told of the line she wrote him from an outing of hers. */
        fun wroteFromOutingLine(line: String): String = "you wrote him from your outing, in the chat: \"${quoted(line)}\""

        /**
         * What her stream is told when she goes out: her stream goes on, the steps of her outing take turns with her beats,
         * and what ends that [kind] of outing besides her, in the words its offer uses: a look is called off by his message or
         * his voice, a call or his screen going off; a time on his screen ends the moment he touches it, writes or talks to
         * her; reading and the news go on unless she ends them.
         */
        fun wentOutLine(words: String, kind: com.opendroid.ai.core.life.OutingKind.Kind? = null): String =
            "you went out on your own (go: ${quoted(words, MAX_QUOTED_CHARS)}): your stream goes on meanwhile, and the steps of your outing " +
                "take turns with the rest of your beats, one at a time. what reaches you from him or the phone reaches you out there too" +
                when {
                    kind == com.opendroid.ai.core.life.OutingKind.Kind.LOOK ->
                        ". his message or his voice to you, a call, or his screen going off calls the look off."
                    kind?.onHisScreen == true ->
                        ". his finger on the screen, his words to you and his switching apps do not end it; it ends when his screen goes off, a call comes, or you end it, and the app puts his screen back as it was."
                    else -> ", and your outing goes on unless you end it."
                }

        /** What her stream is told when she is back, [awayMillis] after she went. */
        fun backLine(words: String, awayMillis: Long): String {
            val away = if (awayMillis < 60_000L) "under a minute" else PersonaOwnTime.span(awayMillis)
            return "you are back from your outing after $away (go: ${quoted(words, MAX_QUOTED_CHARS)}). " +
                "what you thought out there is kept among your thoughts."
        }

        /** What her stream is told when a beat of hers had to wait [waitedMillis] for [holder], which ran outside her stream. */
        fun waitedLine(holder: Holder, waitedMillis: Long): String =
            "this beat waited ${String.format(java.util.Locale.US, "%.1f", waitedMillis / 1000.0)} s for ${holder.said} to end: " +
                "it ran outside your stream, and no beat runs beside it."

        /** How a holder is named to her where its call was cut. */
        fun cutLine(what: String, why: Why, rest: String): String = when (why) {
            Why.HE_SPOKE -> "$what was cut short: his voice or a message of his came, and the app stops that for it. what he said is in front of you; what you do with it is yours. $rest"
            Why.TOO_LONG -> "$what was cut short: it took too long. $rest"
            Why.NOT_FREE -> "$what did not come about: something else of yours was still going on. $rest"
        }
    }
}
