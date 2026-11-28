package com.opendroid.ai.core.life.inner

import com.opendroid.ai.core.persona.AffectModel
import java.io.File
import java.util.Calendar
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * Her inner life, as one thing (1.0.21): the models of this package ([Attention], [Episodes], [Drives], [Interoception],
 * [AudioScene], [InnerSpeech], [Experience], [Traits], [Idiolect], [Telemetry]) held together with her state, kept on the phone
 * and nowhere else, and the one place that the rest of the app reads her mind from and tells things to. It makes no
 * decision for her and adds no wording: it works out what she feels pulling at her, what she noticed, what she remembers
 * and how she is talking, and hands that on as state.
 *
 * Everything that comes in goes through the gate ([Attention]) first when it is a percept; most of it is let go or absorbed.
 */
class InnerLife(private val dir: File?, private val clock: () -> Long = System::currentTimeMillis) {

    // ── What it reads of the rest of her (set by the app) ───────────────────────────────

    /** How she feels now. */
    @Volatile var affect: () -> AffectModel.Reading? = { null }
    /** Something small came over her (an absorbed sound, a felt body): to be appraised ([PersonaEngine.happened]). */
    @Volatile var feel: (AffectModel.Appraisal) -> Unit = {}
    /** A drive is past its urge: her next moment may come forward (the existing rule decides). */
    @Volatile var onUrge: (Double) -> Unit = {}

    /** Whether he has agreed to her continuous sense of sound (its own switch, off until he turns it on). */
    @Volatile var sceneConsent = false
    @Volatile var telemetryOn = false

    /** How taken up she is by what she is doing, 0..1, and what it is (empty when nothing). */
    @Volatile var load = 0.0
        private set
    @Volatile var activity = ""
        private set

    fun busy(load: Double, what: String) {
        this.load = load.coerceIn(0.0, 1.0)
        activity = what
    }

    fun free() = busy(0.0, "")

    private val lock = Any()
    private var loaded = false
    private var episodes: List<Episodes.Episode> = emptyList()
    private var facts: List<Episodes.Episode> = emptyList()
    private var drives = Drives.State()
    private var traits = Traits.State()
    private var phrases: Map<String, Idiolect.Phrase> = emptyMap()
    private val SEED_BELOW = 10
    private var ownLines: List<OwnLines.Line> = emptyList()
    private var apps: Map<String, Experience.App> = emptyMap()
    private var identity = Attention.Identity()
    private var body = Interoception.Body()
    private var awakeAt = 0L
    private var awakeMillis = 0L
    private var sleptMillis = 8 * 3_600_000L
    private var lastHeAt = 0L
    private var cue: Pair<Long, Set<String>> = 0L to emptySet()
    private var noticedAt = 0L
    private var noticed = ""
    private var lastFeltAt = 0L
    /** The fraction of her budget left now and as it was when she last felt it ([Money]). */
    private var purse: Double? = null
    private var purseFelt: Double? = null
    private var lastUrgeAt = 0L
    private var lastAbsorbFeelAt = 0L
    private var lastSaved = 0L
    private var dirty = false
    private var seenSight = ""
    private val gate = Attention()
    private val scene = AudioScene()
    val hearing = AuditoryMemory()
    val telemetry = Telemetry(File(dir ?: File("."), "telemetry.jsonl"), { telemetryOn && dir != null }, clock)
    private val tally = HashMap<String, Int>()
    private var tallyAt = 0L

    // ── Loading and keeping ────────────────────────────────────────────────────────

    private fun ensure() {
        if (loaded) return
        loaded = true
        val d = dir ?: return
        fun read(n: String): String? = runCatching { File(d, n).takeIf { it.exists() }?.readText() }.getOrNull()
        episodes = Episodes.decode(read("episodes.txt"))
        facts = Episodes.decode(read("facts.txt"))
        drives = Drives.decode(read("drives.txt"))
        traits = Traits.decode(read("traits.txt"))
        phrases = Idiolect.decode(read("phrases.txt"))
        ownLines = OwnLines.decode(read("lines.txt"))
        apps = Experience.decode(read("apps.txt"))
        lastHeAt = read("meta.txt")?.trim()?.toLongOrNull() ?: 0L
    }

    private fun touched(now: Long) {
        dirty = true
        if (now - lastSaved > SAVE_EVERY_MILLIS) flushLocked(now)
    }

    private fun flushLocked(now: Long) {
        val d = dir ?: return
        if (!dirty) return
        dirty = false
        lastSaved = now
        try {
            d.mkdirs()
            fun write(n: String, s: String) { val f = File(d, "$n.tmp"); f.writeText(s); f.renameTo(File(d, n)) }
            write("episodes.txt", Episodes.encode(episodes))
            write("facts.txt", Episodes.encode(facts))
            write("drives.txt", Drives.encode(drives))
            write("traits.txt", Traits.encode(traits))
            write("phrases.txt", Idiolect.encode(phrases))
            write("lines.txt", OwnLines.encode(ownLines))
            write("apps.txt", Experience.encode(apps))
            write("meta.txt", lastHeAt.toString())
        } catch (e: Exception) {
            // Kept next time.
            dirty = true
        }
    }

    fun flush() = synchronized(lock) { ensure(); flushLocked(clock()) }

    /** Forgets everything the inner life holds, on the phone (his delete). */
    fun forgetAll() = synchronized(lock) {
        episodes = emptyList(); facts = emptyList(); drives = Drives.State(); traits = Traits.State(); phrases = emptyMap(); apps = emptyMap()
        lastHeAt = 0L
        loaded = true
        dir?.listFiles()?.filter { it.name != "telemetry.jsonl" }?.forEach { it.delete() }
        Unit
    }

    // ── What she is and what she cares about ──────────────────────────────────────────

    /** Reads who matters to her and what she cares about from her card's own sections. */
    fun card(card: String, sections: List<Pair<String, String>>, owner: String?) = synchronized(lock) {
        identity = IdentityWords.fromCard(card, sections, owner)
    }

    // ── The body ───────────────────────────────────────────────────────────────────────

    /** The phone's own state (battery, heat, charger, fold). Hour and sleep come from the clock and [sleep]. */
    fun phone(batteryPercent: Int, charging: Boolean, temperatureC: Double, fold: Interoception.Fold) = synchronized(lock) {
        body = body.copy(batteryPercent = batteryPercent, charging = charging, temperatureC = temperatureC, fold = fold)
    }

    /** How long she has been awake and how long she last slept, as of now. */
    fun sleep(awakeMillis: Long, sleptMillis: Long, now: Long = clock()) = synchronized(lock) {
        this.awakeMillis = awakeMillis; this.sleptMillis = sleptMillis; awakeAt = now
    }

    private fun bodyAt(now: Long): Interoception.Body {
        val cal = Calendar.getInstance().apply { timeInMillis = now }
        val awake = awakeMillis + if (awakeAt > 0) (now - awakeAt).coerceAtLeast(0) else 0L
        return body.copy(hour = cal.get(Calendar.HOUR_OF_DAY), awakeMillis = awake, sleptMillis = sleptMillis)
    }

    /** How sleepy she is now, 0..1 (Borbély's two processes). */
    fun sleepiness(now: Long = clock()): Double = synchronized(lock) {
        val b = bodyAt(now)
        Interoception.sleepiness(b.awakeMillis, b.sleptMillis, b.hour + 0.5)
    }

    /** What the body is to her, as appraisals for her mood, at most every [FELT_EVERY_MILLIS]; empty otherwise. */
    fun bodyFeelings(now: Long = clock()): List<AffectModel.Appraisal> = synchronized(lock) {
        if (now - lastFeltAt < FELT_EVERY_MILLIS) return emptyList()
        lastFeltAt = now
        val money = purse?.let { fraction ->
            Money.appraisals(purseFelt, fraction).also {
                purseFelt = fraction
                ensure()
                drives = Drives.purse(drives, now, Money.scarcity(fraction))
                dirty = true
            }
        }.orEmpty()
        Interoception.appraisals(Interoception.felt(bodyAt(now))) + money
    }

    /** What is left of her day's budget as a fraction of it ([Money.fraction]), or null where none is set: her purse, as of now. */
    fun money(fraction: Double?) = synchronized(lock) { purse = fraction }

    /** [a] as she, with her disposition, takes it. */
    fun shape(a: AffectModel.Appraisal): AffectModel.Appraisal = synchronized(lock) {
        ensure()
        val mine = Traits.appraised(traits.big5, a)
        val m = biasMindLocked(clock())
        // How she feels colours how it looks (affect as information), and a loss weighs more than a gain (loss aversion).
        val c = Bias.infused(mine.conduciveness, m.valence)
        mine.copy(conduciveness = (if (c < 0) c * Bias.lossWeight(m) / Bias.TYPICAL_LOSS_WEIGHT else c).coerceIn(-1.0, 1.0))
    }

    // ── Drives ─────────────────────────────────────────────────────────────────────────

    private fun sinceHeardHours(now: Long): Double? = if (lastHeAt > 0) (now - lastHeAt).coerceAtLeast(0) / 3_600_000.0 else null

    private fun levelsLocked(now: Long): Map<Drives.Drive, Double> {
        ensure()
        val b = bodyAt(now)
        val sleepy = Interoception.sleepiness(b.awakeMillis, b.sleptMillis, b.hour + 0.5)
        drives = Drives.tick(drives, now, sinceHeardHours(now)) { Traits.rate(traits.big5, it) }
        return Drives.read(drives, now, sleepy, sinceHeardHours(now)) { Traits.rate(traits.big5, it) }
    }

    fun driveLevels(now: Long = clock()): Map<Drives.Drive, Double> = synchronized(lock) { levelsLocked(now) }

    /** Checks the urge and tells [onUrge] at most every [URGE_EVERY_MILLIS]. Cheap: called with every percept. */
    private fun checkUrge(now: Long) {
        if (now - lastUrgeAt < URGE_EVERY_MILLIS) return
        val p = Drives.pressure(levelsLocked(now))
        if (p <= 0.0) return
        lastUrgeAt = now
        val tell = onUrge
        // Outside the lock's work: the callback may take time.
        Thread { runCatching { tell(p) } }.start()
    }

    // ── Percepts through the gate ───────────────────────────────────────────────────────

    private fun mindAt(now: Long, goal: String, load: Double): Attention.Mind {
        val r = affect()
        val levels = levelsLocked(now)
        val words = Regex("[\\p{L}]{3,}").findAll(goal.lowercase()).map { it.value }.toSet()
        val into = Traits.into(traits, 4).toSet()
        return Attention.Mind(
            load = load,
            goalWords = words,
            concerns = into,
            identity = Attention.Identity(identity.cares + into, identity.whoMatters),
            moodValence = r?.valence ?: 0.0,
            moodArousal = r?.arousal ?: 0.3,
            fatigue = levels[Drives.Drive.REST] ?: 0.0,
            bored = levels[Drives.Drive.BOREDOM] ?: 0.0,
            curious = levels[Drives.Drive.CURIOSITY] ?: 0.0,
            social = levels[Drives.Drive.SOCIAL] ?: 0.0
        )
    }

    private fun count(sense: String, fate: Attention.Fate, now: Long, extra: Map<String, Number> = emptyMap()) {
        val k = "$sense.${fate.name.lowercase()}"
        tally[k] = (tally[k] ?: 0) + 1
        if (tallyAt == 0L) tallyAt = now
        if (now - tallyAt >= TALLY_EVERY_MILLIS) {
            telemetry.log("gate", tally.mapValues { it.value as Number } + extra + drivesForLog(now))
            tally.clear(); tallyAt = now
        }
    }

    private fun drivesForLog(now: Long): Map<String, Number> = levelsLocked(now).entries.associate { "drive_${it.key.name.lowercase()}" to it.value as Number }

    /**
     * What her eyes found, through the gate. [p] is the percept ([Attention.Percept] of the sight: how much changed and the
     * words where she looks), [goal] what she is after on the screen and [load] how taken up she is. Returns the fate: only an
     * [Attention.Fate.ATTENDED] percept is put in front of her thinking; an absorbed one only warms her up a little.
     */
    fun gateSight(p: Attention.Percept, goal: String, load: Double = this.load, now: Long = clock()): Attention.Verdict = synchronized(lock) {
        ensure()
        val v = gate.judge(p, mindAt(now, goal, load), now)
        when (v.fate) {
            Attention.Fate.ATTENDED -> drives = Drives.engaged(drives, now, 0.08)
            Attention.Fate.ABSORBED -> drives = Drives.engaged(drives, now, 0.02)
            Attention.Fate.FILTERED -> Unit
        }
        seenSight = "${v.fate.name.lowercase()}: ${p.key.removePrefix("sight:")}"
        count("sight", v.fate, now)
        checkUrge(now)
        touched(now)
        v
    }

    /** What her ears hear: one frame of the microphone stream her ears already have. Reduced to numbers at once; nothing is kept. */
    fun hear(chunk: FloatArray, n: Int, speech: Boolean, hisVoice: Boolean, now: Long = clock()) {
        if (!sceneConsent) return
        val s = scene.feed(chunk, n, now, speech, hisVoice) ?: return
        synchronized(lock) {
            ensure()
            val p = scene.percept(s)
            val v = gate.judge(p, mindAt(now, "", load), now)
            val what = when {
                s.kind == AudioScene.Kind.VOICE && s.hisVoice -> if (s.tension > 0.6) "his voice, and he sounds keyed up" else "his voice"
                else -> s.kind.plain
            }
            if (s.kind != AudioScene.Kind.SILENCE && s.kind != AudioScene.Kind.QUIET && v.fate != Attention.Fate.FILTERED) hearing.note(now, what)
            when (v.fate) {
                Attention.Fate.ATTENDED -> {
                    noticed = what; noticedAt = now
                    drives = Drives.engaged(drives, now, 0.06)
                    if (s.tension > 0.5) feel(AffectModel.Appraisal(relevance = 0.4, conduciveness = -0.25 * s.tension, coping = 0.6, social = true))
                }
                Attention.Fate.ABSORBED -> {
                    drives = Drives.engaged(drives, now, 0.02)
                    if (s.tension > 0.5 && now - lastAbsorbFeelAt > ABSORB_FEEL_EVERY_MILLIS) {
                        lastAbsorbFeelAt = now
                        feel(AffectModel.Appraisal(relevance = 0.15, conduciveness = -0.1 * s.tension, coping = 0.7))
                    }
                }
                Attention.Fate.FILTERED -> Unit
            }
            count("hear", v.fate, now, mapOf("db" to s.loudnessDb))
            checkUrge(now)
            touched(now)
        }
    }

    // ── Things that happen ────────────────────────────────────────────────────────────

    private fun words(text: String): Set<String> = Regex("[\\p{L}]{4,}").findAll(text.lowercase()).map { it.value }.toSet().take(12).toSet()

    private fun remember(kind: String, gist: String, details: List<Episodes.Detail>, tags: Set<String>, valence: Double, arousal: Double, now: Long) {
        val e = Episodes.Episode("${now}-${(episodes.size + 1)}", now, kind, gist, details, tags, valence, arousal)
        val all = episodes + e
        episodes = if (all.size > Episodes.MAX_EPISODES) all.sortedByDescending { Episodes.strength(it, now) }.take(Episodes.MAX_EPISODES) else all
    }

    /** He spoke to her ([text]); the gap since the last time moves her drives, and what he said can be recalled by its words. */
    fun heSpoke(text: String, now: Long = clock()) = synchronized(lock) {
        ensure()
        val gap = if (lastHeAt > 0) (now - lastHeAt) / 3_600_000.0 else 8.0
        val r = affect()
        drives = Drives.heContacted(Drives.tick(drives, now, sinceHeardHours(now)), now, gapHours = gap, expectedGapHours = AffectModel.DEFAULT_GAP_MILLIS / 3_600_000.0, warm = ((r?.valence ?: 0.0) + 1) / 2, demand = InnerSpeech.intensity(text) * 0.5)
        lastHeAt = now
        val w = words(text)
        cue = now to w
        remember("talk", text.take(100), listOf(Episodes.Detail("said", text.take(240), 0.5)), w, 0.2, InnerSpeech.intensity(text) * 0.5, now)
        traits = Traits.lived(Traits.interested(traits, text, 0.15, now), Traits.Lived(valence = 0.2, social = 1.0))
        touched(now)
    }

    /** She said [text] to him: her own phrases learn from it. */
    fun said(text: String, now: Long = clock()) = synchronized(lock) {
        ensure()
        phrases = Idiolect.said(phrases, text, now)
        val r = affect()
        ownLines = OwnLines.kept(ownLines, text, r?.arousal ?: 0.3, r?.valence ?: 0.0, now)
        touched(now)
    }

    /**
     * Her earlier lines to him ([texts], oldest first), taken in once while few of her own are kept, so that her own
     * voice has something to come back from before she has said much since this version. How she felt then was not
     * kept: only how loud the line is, by [InnerSpeech.intensity], so that the quiet ones come back for quiet.
     */
    fun seedLines(texts: List<String>, now: Long = clock()) = synchronized(lock) {
        ensure()
        if (ownLines.size >= SEED_BELOW) return@synchronized
        var out = ownLines
        texts.takeLast(OwnLines.KEEP).forEachIndexed { i, t ->
            out = OwnLines.kept(out, t, InnerSpeech.intensity(t), 0.0, now - (texts.size - i) * 60_000L)
        }
        ownLines = out
        touched(now)
    }

    /** An outing of hers ended: what she was after, whether it worked and how much she did. */
    fun outingEnded(goal: String, won: Boolean, steps: Int, now: Long = clock()) = synchronized(lock) {
        ensure()
        val v = if (won) 0.45 else -0.3
        val w = words(goal)
        remember("outing", (if (won) "got " else "did not get ") + "somewhere with: ${goal.take(80)}", listOf(Episodes.Detail("steps", steps.toString(), 0.3)), w, v, 0.4, now)
        drives = Drives.engaged(drives, now, min(1.0, 0.1 + steps / 20.0))
        drives = if (won) Drives.somethingNew(drives, now, learned = 0.3) else Drives.repeated(drives, now, 0.15)
        traits = Traits.lived(if (won) Traits.interested(traits, goal, 0.6, now) else traits, Traits.Lived(valence = v, novelty = if (won) 0.4 else 0.0, setback = if (won) 0.0 else 0.5))
        touched(now)
    }

    /** She learned something ([topic], [text]) from a look-up or a read: kept as a fact that fades unless she uses it. */
    fun learn(topic: String, text: String, now: Long = clock()): Unit = synchronized(lock) {
        ensure()
        val clean = text.trim().take(MAX_FACT_CHARS)
        if (clean.isNotBlank()) {
        val tags = words("$topic $clean".take(160))
        val e = Episodes.Episode("f${now}-${facts.size + 1}", now, "fact", clean.take(160), listOf(Episodes.Detail("fact", clean, 0.6)), tags, 0.1, 0.25)
        val all = facts + e
        facts = if (all.size > MAX_FACTS) all.sortedByDescending { Episodes.strength(it, now) }.take(MAX_FACTS) else all
        drives = Drives.somethingNew(drives, now, learned = 0.6)
        traits = Traits.interested(traits, topic, 0.5, now)
        com.opendroid.ai.core.alive.HerHealth.ok(com.opendroid.ai.core.alive.HerHealth.Part.FACTS, "i learned something from a look-up or a read")
        touched(now)
        }
    }

    /** She sleeps: what she lived is compressed to its gist, repeats are merged, and her interests settle. */
    fun consolidate(now: Long = clock()) = synchronized(lock) {
        ensure()
        episodes = Episodes.consolidate(episodes, now)
        facts = Episodes.consolidate(facts, now)
        // 1.0.22: what stood out is replayed, and the replayed memories can run together into a dream of her own.
        val (replayed, ofThem) = Episodes.replay(episodes, now)
        episodes = replayed
        Episodes.dream(episodes, ofThem, now)?.let { episodes = episodes + it }
        apps = Experience.consolidate(apps, now)
        traits = Traits.fade(traits, now)
        dirty = true
        flushLocked(now)
    }

    // ── Reading her mind ───────────────────────────────────────────────────────────────

    private fun closeness(): Double = 1 - exp(-episodes.filter { it.kind == "talk" }.sumOf { it.count } / 40.0)

    /** What she remembers and knows that the words in [cue] bring up, as lines for her, and rehearsed by being recalled. */
    private fun recalledLocked(now: Long, cue: Set<String>): List<String> {
        if (cue.isEmpty()) return emptyList()
        val mood = affect()?.valence ?: 0.0
        val mem = Episodes.recall(episodes, cue, now, mood, 2)
        val know = Episodes.recall(facts, cue, now, mood, 2)
        episodes = Episodes.rehearse(episodes, mem.map { it.episode.id }.toSet(), now, mood)
        facts = Episodes.rehearse(facts, know.map { it.episode.id }.toSet(), now, mood)
        return mem.map { "i remember: ${it.text}" } + know.map { "i know: ${it.text}" }
    }

    /** What her state is, as the leans work it out ([Bias]): the same numbers her prompt, her outings and her inner speech are given. */
    private fun biasMindLocked(now: Long, levels: Map<Drives.Drive, Double> = levelsLocked(now)): Bias.Mind {
        val r = affect()
        return Bias.Mind(
            valence = r?.valence ?: 0.0, arousal = r?.arousal ?: 0.3,
            fatigue = levels[Drives.Drive.REST] ?: 0.0, boredom = levels[Drives.Drive.BOREDOM] ?: 0.0,
            fedUp = levels[Drives.Drive.FED_UP] ?: 0.0, social = levels[Drives.Drive.SOCIAL] ?: 0.0,
            curiosity = levels[Drives.Drive.CURIOSITY] ?: 0.0, closeness = closeness(), big5 = traits.big5
        )
    }

    fun biasMind(now: Long = clock()): Bias.Mind = synchronized(lock) { ensure(); biasMindLocked(now) }

    /** Her prompt's one block of who she is right now ([HerSelf]): what she feels, what she notices and remembers, how she talks and how she leans toward answering him. */
    fun lines(now: Long = clock(), cueWords: Set<String> = emptySet()): String = synchronized(lock) {
        ensure()
        val b = bodyAt(now)
        val levels = levelsLocked(now)
        val r = affect()
        val reg = Idiolect.register(r?.arousal ?: 0.3, r?.valence ?: 0.0, levels[Drives.Drive.REST] ?: 0.0, closeness(), traits.big5.o)
        val cues = cueWords.ifEmpty { if (now - cue.first < CUE_HOLD_MILLIS) cue.second else emptySet() }
        val parts = HerSelf.Parts(
            who = HerSelf.WHO,
            feelings = r?.let { AffectModel.lines(it) }.orEmpty(),
            body = Interoception.line(b),
            drives = listOf(Drives.lines(levels), phoneIdea(now, levels, r?.valence ?: 0.0)).filter { it.isNotBlank() }.joinToString("\n"),
            noticed = if (noticed.isNotEmpty() && now - noticedAt < NOTICED_HOLD_MILLIS) "i noticed, just now, in the sound around me: $noticed." else "",
            interests = Traits.lines(traits),
            remembered = recalledLocked(now, cues).joinToString("\n"),
            talking = Idiolect.lines(reg, phrases),
            sounded = OwnLines.nearest(ownLines, r?.arousal ?: 0.3, r?.valence ?: 0.0),
            model = HerBody.line(),
            leans = Bias.leans(biasMindLocked(now, levels))
        )
        touched(now)
        HerSelf.preamble(parts)
    }

    /** When an idea for her hands was last offered ([PhoneCuriosity]), in this process. */
    private var phoneIdeaAt = 0L

    private fun phoneIdea(now: Long, levels: Map<Drives.Drive, Double>, valence: Double): String {
        if (!PhoneCuriosity.due(now, phoneIdeaAt)) return ""
        val handsOn = try { com.opendroid.ai.core.life.phone.HerHands.connected() } catch (e: Exception) { null }
        val interests = traits.interests.entries.sortedByDescending { it.value }.map { it.key }.take(3)
        val idea = PhoneCuriosity.idea(levels, valence, interests, handsOn)
        if (idea.isNotEmpty() && (phoneIdeaAt <= 0L || now - phoneIdeaAt >= PhoneCuriosity.EVERY_MILLIS)) phoneIdeaAt = now
        return idea
    }

    /** How much she is into what [text] is about, 0..1, from what she has come back to and liked ([Traits.interests]). */
    fun interestIn(text: String): Double = synchronized(lock) {
        ensure()
        val words = Regex("[\\p{L}]{4,}").findAll(text.lowercase()).map { it.value }.toSet()
        val top = words.maxOfOrNull { traits.interests[it] ?: 0.0 } ?: 0.0
        (top / (top + 2.0)).coerceIn(0.0, 1.0)
    }

    /** Whether she puts down what she is doing, after [steps] of it and [minutes] minutes, about [what], with [progress] to show for it ([Bias.walksAway]). */
    fun losesInterest(steps: Int, minutes: Double, what: String, progress: Double, now: Long = clock()): Boolean {
        val interest = interestIn(what)
        return synchronized(lock) { ensure(); Bias.walksAway(biasMindLocked(now), steps, minutes, interest, progress) }
    }

    /** The temperature her voice is sampled at now: steady when calm, looser keyed up or tired, always inside her band ([Bias.temperature]). */
    fun temperature(now: Long = clock()): Float = synchronized(lock) { ensure(); Bias.temperature(biasMindLocked(now)) }

    /** The cue words of the last thing he said, while it is fresh. */
    fun cueWords(now: Long = clock()): Set<String> = synchronized(lock) { if (now - cue.first < CUE_HOLD_MILLIS) cue.second else emptySet() }

    /** Her mind's pull to bring her next moment forward, 0..1. */
    fun pressure(now: Long = clock()): Double = synchronized(lock) { Drives.pressure(levelsLocked(now)) }

    /** Whether she keeps the phone's own pace of life: how she would say [draft], from her state ([InnerSpeech]). */
    fun deliberate(text: String, answering: Boolean, recentSent: List<String>, minutesSinceSpoke: Double, now: Long = clock()): InnerSpeech.Verdict = synchronized(lock) {
        ensure()
        val levels = levelsLocked(now)
        val r = affect()
        val impulse = Traits.impulsiveness(traits.big5)
        val state = InnerSpeech.State(
            arousal = min(1.0, (r?.arousal ?: 0.3) + 0.2 * impulse), valence = r?.valence ?: 0.0, fatigue = levels[Drives.Drive.REST] ?: 0.0, load = load,
            socialNeed = levels[Drives.Drive.SOCIAL] ?: 0.0, fedUp = levels[Drives.Drive.FED_UP] ?: 0.0
        )
        var v = InnerSpeech.decide(InnerSpeech.Draft(text, answering, recentSent, minutesSinceSpoke), state)
        v = InnerSpeech.leaned(v, biasMindLocked(now, levels))
        if (v.act == InnerSpeech.Act.SEND && Idiolect.writingLike(text) >= WRITING_REVISE_AT) v = v.copy(act = InnerSpeech.Act.REVISE, why = "it reads like writing, not like me talking")
        telemetry.log("inner_speech", mapOf("act" to v.act.ordinal, "impulsivity" to v.impulsivity, "mood" to v.appraisal.mood, "redundancy" to v.appraisal.redundancy))
        v
    }

    // ── Experience on the phone ────────────────────────────────────────────────────────

    fun app(pkg: String): Experience.App = synchronized(lock) { ensure(); apps[pkg] ?: Experience.App() }

    fun learnedApp(pkg: String, change: (Experience.App) -> Experience.App) = synchronized(lock) {
        ensure()
        apps = apps + (pkg to change(apps[pkg] ?: Experience.App()))
        touched(clock())
    }

    // ── For the portal ─────────────────────────────────────────────────────────────────

    data class View(
        val activity: String,
        val sight: String,
        val heard: List<String>,
        val noticedNow: String,
        val moodValence: Double,
        val moodArousal: Double,
        val felt: List<Pair<String, Double>>,
        val drives: Map<String, Double>,
        val body: String,
        val memories: List<String>,
        val knows: Int,
        val traits: Traits.Big5,
        val interests: List<String>,
        val phrases: List<String>,
        val sceneOn: Boolean,
        val telemetryOn: Boolean
    )

    fun view(now: Long = clock()): View = synchronized(lock) {
        ensure()
        val b = bodyAt(now)
        val r = affect()
        val levels = levelsLocked(now)
        View(
            activity = activity,
            sight = seenSight,
            heard = hearing.recent().takeLast(4).map { it.text },
            noticedNow = if (noticed.isNotEmpty() && now - noticedAt < NOTICED_HOLD_MILLIS) noticed else "",
            moodValence = r?.valence ?: 0.0,
            moodArousal = r?.arousal ?: 0.3,
            felt = r?.felt?.map { it.first.name.lowercase() to it.second }.orEmpty(),
            drives = levels.entries.associate { it.key.plain to it.value },
            body = Interoception.line(b),
            memories = episodes.sortedByDescending { Episodes.strength(it, now) }.take(5).map { e ->
                val level = when {
                    Episodes.verbatimKept(e, now) -> e.details.firstOrNull()?.value ?: e.gist
                    Episodes.gistKept(e, now) -> e.gist
                    else -> "something that felt ${Episodes.feelWord(Episodes.feeling(e, now))}"
                }
                level.take(120)
            },
            knows = facts.size,
            traits = traits.big5,
            interests = Traits.into(traits),
            phrases = Idiolect.pets(phrases).map { it.text },
            sceneOn = sceneConsent,
            telemetryOn = telemetryOn
        )
    }

    companion object {
        const val SAVE_EVERY_MILLIS = 60_000L
        const val FELT_EVERY_MILLIS = 10 * 60_000L
        const val URGE_EVERY_MILLIS = 5 * 60_000L
        const val ABSORB_FEEL_EVERY_MILLIS = 60_000L
        const val TALLY_EVERY_MILLIS = 60_000L
        const val CUE_HOLD_MILLIS = 10 * 60_000L
        const val NOTICED_HOLD_MILLIS = 3 * 60_000L
        const val MAX_FACTS = 300
        const val MAX_FACT_CHARS = 400
        const val WRITING_REVISE_AT = 0.5

        @Volatile var current: InnerLife? = null
            private set

        /** The app's one inner life, kept in [dir]. */
        fun install(dir: File): InnerLife = synchronized(this) { current ?: InnerLife(dir).also { current = it } }

        /** A test sets one; the app does not. */
        internal fun use(life: InnerLife?) { current = life }
    }
}
