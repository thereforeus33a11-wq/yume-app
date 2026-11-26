package com.opendroid.ai.core.mind

import com.opendroid.ai.core.voice.own.HerVoice
import com.opendroid.ai.core.voice.own.SpokenResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.withTimeoutOrNull
import java.util.TimeZone

/**
 * Her mind on a bench, for the tests of what she is told ([HerMindToldTest] and its neighbours): a
 * brain that streams its words, a voice that takes as long as its words, her self as a fake, and
 * the test scheduler's clock. The same shape as the bench in [HerMindTest], with the parts those
 * tests need: a voice that can fail on a line, her feelings, her pages and her last stop.
 */
internal class RigLink(
    private val now: () -> Long,
    private val hisSpeech: StateFlow<Boolean>,
    var firstTokenMillis: Long = 600,
    var hears: Boolean = false,
    var answer: (BeatPrompt.Request) -> String = { "hush" }
) : MindLink {
    var finishReason: (String) -> String? = { null }
    val requests = ArrayList<BeatPrompt.Request>()
    val startedAt = ArrayList<Long>()
    var inFlight = 0
    var maxInFlight = 0
    var fail: MindLinkException? = null

    /** A beat whose request this says yes to gets no answer: her brain is not reached for it. */
    var failWhen: ((BeatPrompt.Request) -> Boolean)? = null

    /** A beat whose request this gives a count for breaks off after that many characters of its answer: the call fails partway. */
    var breakAfter: ((BeatPrompt.Request) -> Int?)? = null

    /** What each beat is said to have cost in tokens, and how much of that the host read from its cache (null: nearly all). */
    var promptTokens = 20_000
    var cachedTokens: Int? = null

    override suspend fun beat(request: BeatPrompt.Request, onPiece: suspend (String) -> Unit): MindLink.Result {
        inFlight++
        maxInFlight = maxOf(maxInFlight, inFlight)
        try {
            requests += request
            startedAt += now()
            delay(firstTokenMillis)
            fail?.let { throw it }
            if (failWhen?.invoke(request) == true) throw MindLinkException(MindLinkException.Kind.UNREACHED)
            val text = answer(request)
            val breaksAt = breakAfter?.invoke(request)
            var sent = 0
            for (piece in text.chunked(6)) {
                if (breaksAt != null && sent >= breaksAt) throw MindLinkException(MindLinkException.Kind.UNREACHED)
                onPiece(piece)
                sent += piece.length
                delay(PIECE_MILLIS)
            }
            if (breaksAt != null) throw MindLinkException(MindLinkException.Kind.UNREACHED)
            return MindLink.Result(
                MindUsage(promptTokens = promptTokens, cachedTokens = cachedTokens ?: (promptTokens - 1_000), completionTokens = 30, finishReason = finishReason(text)),
                model = "xiaomi-mimo-v2-6-flash"
            )
        } finally {
            inFlight--
        }
    }

    override suspend fun brain() = SelfModel.Brain("xiaomi-mimo-v2-6-flash", "Venice Private tier", "Venice reads what is sent to answer it")
    override suspend fun hears() = hears

    /** The newest world of each request, in order. */
    fun worlds(): List<String> = requests.map { it.messages.last().text }

    /** Everything the world's side of the newest request holds: her whole window as she is given it. */
    fun allWorlds(): String = requests.lastOrNull()?.messages.orEmpty()
        .filter { it.sender == com.opendroid.ai.data.models.ChatMessage.Sender.USER }.joinToString("\n") { it.text }

    companion object {
        const val PIECE_MILLIS = 40L
    }
}

/** A voice that takes [millisPerChar] a character, fades at a word when told to, and can fail on a line ([failOn]). */
internal class RigVoice(private val now: () -> Long, private val millisPerChar: Long = 50) : HerVoice, com.opendroid.ai.core.voice.own.HerVoiceAhead {
    var sink: PerceptSink? = null
    val spoken = ArrayList<String>()
    val results = ArrayList<SpokenResult>()
    var trailOffs = 0

    /** A line holding these words cannot be said: the voice throws on it. */
    var failOn: String? = null

    /** The lines handed over to be made ahead: (id, words, at). */
    val prepared = ArrayList<Triple<Long, String, Long>>()
    val spokenIds = ArrayList<Long>()
    val spokenAt = ArrayList<Long>()
    private val flag = MutableStateFlow(false)
    override val speaking: StateFlow<Boolean> = flag
    private var stop: CompletableDeferred<Boolean>? = null

    override fun prepare(lineId: Long, text: String, style: Int, speed: Float?) {
        prepared += Triple(lineId, text, now())
    }

    override suspend fun speak(lineId: Long, text: String, style: Int): SpokenResult {
        failOn?.let { if (text.contains(it)) throw IllegalStateException("her voice cannot say this") }
        spoken += text
        spokenIds += lineId
        spokenAt += now()
        flag.value = true
        val started = now()
        val signal = CompletableDeferred<Boolean>()
        stop = signal
        val trailed = withTimeoutOrNull(text.length * millisPerChar) { signal.await() }
        val finished = trailed == null
        val chars = if (finished) text.length else wordEdge(text, ((now() - started) / millisPerChar).toInt())
        flag.value = false
        val result = SpokenResult(lineId, chars, finished, trailedOff = trailed == true)
        results += result
        sink?.offer(SpokeAloud(now(), lineId, chars, finished, trailed == true))
        return result
    }

    private fun wordEdge(text: String, upTo: Int): Int {
        val cut = text.take(upTo.coerceIn(0, text.length))
        val edge = cut.lastIndexOf(' ')
        return if (edge < 0) cut.length else edge
    }

    override fun trailOff() {
        trailOffs++
        stop?.complete(true)
    }

    override fun stopNow() {
        stop?.complete(false)
    }

    override fun heardUntil(): Pair<Long, Int>? = null
}

internal class RigSelf : MindSelf {
    val herLines = ArrayList<HerLine>()
    val hisRows = ArrayList<HisRow>()
    val kept = ArrayList<Kept>()
    val acts = ArrayList<MindAct>()
    var standing = Standing()

    /** Her prompt as her engine would build it, with how many times it was built. */
    var prompts = 0
    var promptText: (Long) -> String = { "HER PROMPT" }

    /** The pages of her files the start of her stream shows, by label. */
    var shownPages: Set<String> = emptySet()
    override suspend fun prompt(nowMillis: Long): HerPrompt {
        prompts++
        return HerPrompt(promptText(nowMillis), "", shownPages = shownPages)
    }

    /** How she feels, as her store keeps it: set only by her own feel lines ([keep]), or by a test standing in for her notebook pass or her sleep. */
    var mood: List<com.opendroid.ai.core.persona.PersonaMood.Feeling> = emptyList()

    /** When a feel line of hers from her stream was written to her store. */
    val moodWrites = ArrayList<Long>()
    override suspend fun feelings(nowMillis: Long): List<FeltNow> = mood.mapNotNull { feeling ->
        val word = com.opendroid.ai.core.persona.PersonaMood.word(com.opendroid.ai.core.persona.PersonaMood.level(feeling, nowMillis)) ?: return@mapNotNull null
        FeltNow(
            feeling.words, feeling.atMillis, com.opendroid.ai.core.persona.PersonaMood.strengthWord(feeling.strength), word, feeling.speed.fades,
            com.opendroid.ai.core.persona.PersonaMood.goneAt(feeling)
        )
    }

    /** The mark of her notes: moved by a note of hers from her stream ([keep]), or by a test standing in for a pass outside it. */
    var notes = 0L
    override suspend fun notesMark(): Long = notes

    /** Her files, as a word in his talk to the page it brings up; and every time they were asked. */
    var pages: Map<String, HerPage> = emptyMap()
    val pageAsks = ArrayList<Triple<List<String>, String?, Set<String>>>()
    override suspend fun pageFor(his: List<String>, hers: String?, shown: Set<String>): HerPage? {
        pageAsks += Triple(his, hers, shown)
        return pages.entries.firstOrNull { (word, page) -> his.any { it.contains(word) } && page.label !in shown }?.value
    }

    /** Her notes, as a word in his talk to the notes it brings up; and every time they were asked (his words, what was shown, what the beat before brought). */
    var notesBy: Map<String, HerNotes> = emptyMap()
    val noteAsks = ArrayList<Triple<List<String>, Set<String>, Set<String>>>()
    override suspend fun notesFor(his: List<String>, hers: String?, shown: Set<String>, before: Set<String>): HerNotes? {
        noteAsks += Triple(his, shown, before)
        return notesBy.entries.firstOrNull { (word, notes) -> his.any { it.contains(word) } && notes.keys.none { it in shown || it in before } }?.value
    }

    var sleepsUntil: Long? = null
    var wokeAt: Long? = null
    /** She lay down with "dont wake me": nothing of his reaches her sleep. */
    var sleepsThrough = false
    override suspend fun sleepsThrough(nowMillis: Long): Boolean = sleepsThrough && sleepsUntil != null
    var onAct: ((MindAct) -> Unit)? = null
    override suspend fun asleepUntil(nowMillis: Long): Long? = sleepsUntil?.takeIf { it > nowMillis }.also { if (it == null && sleepsUntil != null) { wokeAt = sleepsUntil; sleepsUntil = null } }
    override suspend fun awakeSince(): Long? = wokeAt
    override suspend fun wokenByHim(nowMillis: Long): String? {
        if (sleepsUntil == null) return null
        sleepsUntil = null
        wokeAt = nowMillis
        return "you were asleep: you woke to his message."
    }
    var kidInFront = false
    override suspend fun kidInFront(nowMillis: Long) = kidInFront
    override suspend fun standing() = standing
    override suspend fun saveStanding(standing: Standing) {
        this.standing = standing
    }
    override suspend fun keep(kept: Kept) {
        this.kept += kept
        // As her engine keeps them: her feel lines laid over how she feels, her notes into her notebook.
        if (kept.moment.feelings.isNotEmpty()) {
            mood = com.opendroid.ai.core.persona.PersonaMood.merge(mood, kept.moment.feelings, kept.atMillis)
            moodWrites += kept.atMillis
        }
        if (kept.moment.notes.isNotEmpty()) notes++
        onKeep?.invoke(kept)
    }
    var onKeep: ((Kept) -> Unit)? = null
    override suspend fun herLine(line: HerLine) {
        herLines += line
    }
    override suspend fun hisRows(rows: List<HisRow>) {
        hisRows += rows
    }
    override suspend fun act(act: MindAct) {
        acts += act
        onAct?.invoke(act)
    }
    override suspend fun recall(words: String, nowMillis: Long) = emptyList<String>()

    var tail: List<String> = emptyList()
    override suspend fun ownTail(nowMillis: Long) = tail

    /** What her stream is told about looking at his asking, and the look itself as the app would take it. */
    var look: StreamLook? = null
    var looker: (suspend (com.opendroid.ai.core.life.OutingKind.LookAt, String) -> Looked)? = null
    val looksNotTaken = ArrayList<Pair<String, String>>()
    override suspend fun look(): StreamLook? = look
    override suspend fun lookForHim(at: com.opendroid.ai.core.life.OutingKind.LookAt, command: String): Looked =
        looker?.invoke(at, command) ?: super.lookForHim(at, command)
    override suspend fun lookNotTaken(command: String, why: String) {
        looksNotTaken += command to why
    }

    /** When her stream last ran and why it stopped, kept as her store keeps it: the newest word wins. */
    var last: LastStream? = null
    val alive = ArrayList<Long>()
    val ended = ArrayList<Pair<Long, StreamEnd>>()
    override suspend fun lastStream(): LastStream? = last
    override fun streamAlive(atMillis: Long) {
        alive += atMillis
        last = LastStream(atMillis)
    }
    override fun streamEnded(atMillis: Long, why: StreamEnd) {
        ended += atMillis to why
        last = LastStream(atMillis, atMillis, why)
    }

    /** How often what the phone kept of a stop was told, and when her beats began. */
    var stopsTold = 0
    val beatsStarted = ArrayList<Long>()
    override fun stopsTold() {
        stopsTold++
    }
    override fun beatStarted(atMillis: Long) {
        beatsStarted += atMillis
    }
}

internal class MindRig(
    val scope: TestScope,
    val base: Long,
    body: BodyFacts = BodyFacts(screenOnUnlocked = true, chatInFront = true),
    settings: MindSettings = MindSettings(),
    val zone: TimeZone = TimeZone.getTimeZone("UTC"),
    val self: RigSelf = RigSelf(),
    ledger: (() -> Long) -> MindLedger = { MindLedger(it) }
) {
    val now: () -> Long = { base + scope.testScheduler.currentTime }
    val his = MutableStateFlow(false)
    val link = RigLink(now, his)
    val voice = RigVoice(now)
    var bodyFacts = body
    var mindSettings = settings
    val ledger = ledger(now)
    val timeline = LiveTimeline { zone }
    val mind = make(timeline)
    var job: kotlinx.coroutines.Job? = null

    /** A mind of hers on this bench: the first, or one made after it was stopped. */
    fun make(timeline: LiveTimeline = LiveTimeline { zone }): HerMind = HerMind(
        link = link,
        voice = voice,
        timeline = timeline,
        hisSpeechNow = his,
        self = self,
        body = MindBody { bodyFacts },
        ledger = this.ledger,
        settings = { mindSettings },
        now = now,
        zone = { zone }
    )

    fun start(): MindRig {
        voice.sink = mind.sink
        job = mind.start(scope.backgroundScope)
        scope.runCurrent()
        return this
    }

    /** He talks to her for [seconds]: a piece every 2 s, and the settled stretch at his pause. */
    suspend fun talk(seconds: Int, words: String = "w", toHer: Boolean = true, into: HerMind = mind) {
        val from = now()
        his.value = true
        var at = from
        val pieces = ArrayList<String>()
        for (i in 0 until seconds / 2) {
            delay(2_000)
            val text = "$words$i"
            pieces += text
            into.sink.offer(HeardChunk(at, now(), text, settled = false, overHerVoice = voice.speaking.value, sinceMillis = at, toHer = toHer))
            at = now()
        }
        his.value = false
        into.sink.offer(HeardChunk(from, now(), pieces.joinToString(" "), settled = true, overHerVoice = false, sinceMillis = from, toHer = toHer))
    }

    /** He says [text] to her in one settled stretch, as push-to-talk hands it over. */
    fun says(text: String, into: HerMind = mind) {
        val at = now()
        into.sink.offer(HeardChunk(at, at, text, settled = true, overHerVoice = false, sinceMillis = at))
    }

    fun run(block: suspend CoroutineScope.() -> Unit) = scope.backgroundScope.launch { block() }

    companion object {
        /** A midnight on his clock (UTC on this bench). */
        const val BASE = 1_700_000_000_000L - (1_700_000_000_000L % 86_400_000L)
        const val MINUTE = 60_000L
        const val HOUR = 60 * MINUTE
    }
}
