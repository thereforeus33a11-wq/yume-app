package com.opendroid.ai.core.mind

import javax.inject.Inject
import javax.inject.Singleton

/**
 * The door into her mind as the loop uses it ([MindPresence] is the app's; tests put a recording
 * one in its place): whether her stream takes what comes, and the four ways something goes in.
 */
interface MindDoor {
    /** Her mind is running. */
    val live: Boolean

    /** Her stream takes what he says or writes: now, or as soon as her mind is started again. */
    val takes: Boolean

    /** Something he said or wrote to her: into her mind, or kept for its next start. False only when no mind of hers is held. */
    fun give(p: Percept): Boolean

    /** Into her mind's inbox. False, and nothing kept, while no mind runs. */
    fun offer(p: Percept): Boolean

    /** One of the app's own lines for her next beat. False while no mind runs. */
    fun tell(atMillis: Long, line: String): Boolean

    /** The phone took what he just said as a command for itself: her stream writes no second row of it. */
    fun phoneTook(atMillis: Long, text: String): Boolean

    /**
     * He showed her something: [lines] for her timeline, and [pictures] for her next beat only, which comes at once;
     * [typed], his words with it, as typed in that beat. False, and nothing kept, while no mind runs.
     */
    fun show(atMillis: Long, lines: List<String>, pictures: List<String>, typed: String?): Boolean = false
}

/**
 * Whether her one mind ([HerMind]) is running now, and the door into it for the parts of the app
 * that are not her ears or her voice: the loop (a message he types, his speech that came another
 * way, what came of a command of hers), her clock, the phone's events, and the backstop of her
 * own time. Set by whoever runs her mind ([MindWiring]) and cleared when it stops.
 *
 * While her mind runs, nothing of his reaches her as a message she answers: it goes in here as a
 * percept and her next beat takes it, at its own time (CONTINUOUS_PLAN §2.4, I12). While her
 * service holds her but her mind is not running for the moment ([expected]: it ended by itself
 * and is about to be started again), what he says or writes to her is kept for its next start
 * ([give]) instead of being turned away or made a turn. Memory only: what is kept is a few
 * percepts for a short while, let go when her mind takes them, when they are too old, and when
 * she goes off.
 */
@Singleton
class MindPresence internal constructor(private val clock: () -> Long) : MindDoor {

    @Inject
    constructor() : this(System::currentTimeMillis)

    @Volatile private var mind: HerMind? = null

    private val lock = Any()

    // What he said or wrote while her mind was being started again: (when it was kept, the percept).
    private val kept = ArrayDeque<Pair<Long, Percept>>()

    // How many of those were let go before a mind of hers could take them: her next mind is told the number (I13).
    private var letGo = 0

    /** Her mind is running: her stream, not a turn, takes what comes. */
    override val live: Boolean get() = mind != null

    /**
     * Her service holds her and runs her mind, or is about to start it again: set by the service
     * each time it looks ([expect]). False when she is off, when no service holds her, and when
     * her mind could not be made.
     */
    @Volatile var expected: Boolean = false
        private set

    /** Her stream takes what he says or writes: now, or as soon as her mind is started again. */
    override val takes: Boolean get() = live || expected

    /** Her service says whether a mind of hers is to run. With no, whatever was kept for one is let go. */
    fun expect(yes: Boolean) {
        expected = yes
        if (!yes) {
            synchronized(lock) {
                letGo += kept.size
                kept.clear()
            }
        }
    }

    /**
     * From now on [running] is her mind; what was kept for it while none ran goes into its inbox,
     * in order. Where pieces were let go meanwhile (too old, or more than are held), she is told
     * how many in her next beat: their words are gone, the number is not.
     */
    fun attach(running: HerMind) {
        val now = clock()
        val (waiting, lost) = synchronized(lock) {
            mind = running
            val fresh = kept.filter { now - it.first <= KEEP_MILLIS }.map { it.second }
            val lost = letGo + kept.size - fresh.size
            kept.clear()
            letGo = 0
            fresh to lost
        }
        waiting.forEach(running.sink::offer)
        if (lost > 0) running.timeline.tell(now, letGoLine(lost))
    }

    /** [stopped] is no longer her mind; a newer one that took its place stays. */
    fun detach(stopped: HerMind) {
        synchronized(lock) { if (mind === stopped) mind = null }
    }

    /** Puts [p] into her mind's inbox. False, and nothing kept, while no mind runs. */
    override fun offer(p: Percept): Boolean {
        val running = mind ?: return false
        running.sink.offer(p)
        return true
    }

    /**
     * Gives her [p], something he said or wrote to her: into her mind's inbox, or, while her mind
     * is not running for the moment but her service is about to start it again ([expected]),
     * kept for its next start (the newest [MAX_KEPT], for [KEEP_MILLIS] at most). So nothing he
     * says is turned away because of when it came. False, and nothing kept, only when no mind of
     * hers is held at all.
     */
    override fun give(p: Percept): Boolean {
        synchronized(lock) {
            val running = mind
            if (running != null) {
                running.sink.offer(p)
                return true
            }
            if (!expected) return false
            val now = clock()
            while (kept.isNotEmpty() && now - kept.first().first > KEEP_MILLIS) {
                kept.removeFirst()
                letGo++
            }
            kept.addLast(now to p)
            while (kept.size > MAX_KEPT) {
                kept.removeFirst()
                letGo++
            }
            return true
        }
    }

    /** How many percepts wait for her mind's next start. A count only. */
    val waiting: Int get() = synchronized(lock) { kept.size }

    /**
     * What her mind has counted of itself since it started, as the numbers stand now
     * ([HerMind.Counts.snapshot]), for his status card: a copy, so that nothing of her mind is
     * handed out and nothing here can change it. Safe from any thread, his screen's among them: it
     * waits for nothing. Null while no mind of hers runs.
     */
    fun counts(): MindCounts? = mind?.counts?.snapshot()?.takeIf { it.sinceMillis > 0 }

    /**
     * Whether her running mind's governor slows her own time now ([Governor.Decision.ownSlowed]),
     * for his status card: the decision itself, which eases only once the day's spend is back under
     * nine tenths of his cap. Null while no mind of hers runs. Safe from any thread.
     */
    fun ownSlowed(): Boolean? = mind?.ownSlowedNow

    /**
     * One of the app's own lines for her next beat ([LiveTimeline.tell]), for something no
     * percept carries: what came of a line of hers, or another voice's words where he lets
     * others talk to her (labelled as theirs). False while no mind runs. It does not wake her
     * mind by itself: whatever it goes with does.
     */
    override fun tell(atMillis: Long, line: String): Boolean {
        val running = mind ?: return false
        running.timeline.tell(atMillis, line)
        return true
    }

    /** What the phone was given of his screen when he called her up ([HerMind.hand]). False, and nothing kept, while no mind runs. */
    fun hand(looked: Looked): Boolean {
        val running = mind ?: return false
        running.hand(looked)
        return true
    }

    /**
     * The phone took what he just said ([text], as its transcript read it) as a command for
     * itself: its own row in the chat stands for that stretch, so her stream writes no second
     * row of it ([HerMind.phoneTook]). False while no mind runs.
     */
    override fun phoneTook(atMillis: Long, text: String): Boolean {
        val running = mind ?: return false
        running.phoneTook(text, atMillis)
        return true
    }

    /** He showed her something ([HerMind.show]): its lines onto her timeline, its pictures for her next beat only. False while no mind runs. */
    override fun show(atMillis: Long, lines: List<String>, pictures: List<String>, typed: String?): Boolean {
        val running = mind ?: return false
        return running.show(lines, pictures, typed, atMillis)
    }

    /**
     * What is about to stop her voice ([why]), for the line of hers it stops ([HerMind.voiceStops]):
     * called by the part of the app that stops it, before it does. False while no mind runs.
     */
    fun voiceStops(why: VoiceStop): Boolean {
        val running = mind ?: return false
        running.voiceStops(why, clock())
        return true
    }

    companion object {
        /** What he said while her mind was being started again is kept this long at most (her service looks every half minute). */
        const val KEEP_MILLIS = 2 * 60_000L

        /** ...and no more than this many pieces of it. */
        const val MAX_KEPT = 32

        /** What her next mind is told of the pieces that were let go before it could take them. */
        fun letGoLine(pieces: Int): String =
            "while your stream was not running, $pieces ${if (pieces == 1) "piece" else "pieces"} of what he said or wrote to you " +
                "${if (pieces == 1) "was" else "were"} let go before you could take ${if (pieces == 1) "it" else "them"}: " +
                "the app holds the newest $MAX_KEPT pieces for you, for ${KEEP_MILLIS / 60_000} min at most."
    }
}
