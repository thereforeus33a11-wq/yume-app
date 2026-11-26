package com.opendroid.ai.ui.viewmodel

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.opendroid.ai.core.life.ears.EarsModelStore
import com.opendroid.ai.core.life.ears.EarsModels
import com.opendroid.ai.core.life.ears.EarsProbe
import com.opendroid.ai.core.life.ears.EarsProbeVoice
import com.opendroid.ai.core.life.ears.HeardClip
import com.opendroid.ai.core.life.ears.OpusClip
import com.opendroid.ai.core.life.ears.SherpaPipeline
import com.opendroid.ai.core.life.ears.TestTalk
import com.opendroid.ai.core.life.eyes.HisLooks
import com.opendroid.ai.core.llm.LLMRequest
import com.opendroid.ai.core.llm.VenicePrivateTier
import com.opendroid.ai.core.persona.BrainChoice
import com.opendroid.ai.core.persona.BrainModels
import com.opendroid.ai.core.persona.BrainTrial
import com.opendroid.ai.core.persona.HerBrain
import com.opendroid.ai.core.persona.HerTurn
import com.opendroid.ai.core.persona.PersonaEngine
import com.opendroid.ai.core.persona.measure.BrainMeasure
import com.opendroid.ai.core.persona.measure.EarsProbeRun
import com.opendroid.ai.core.persona.measure.GzipCheck
import com.opendroid.ai.core.persona.measure.ListeningBeats
import com.opendroid.ai.core.persona.measure.ListeningRound
import com.opendroid.ai.core.persona.measure.ListeningSummary
import com.opendroid.ai.core.persona.measure.MeasureMaths
import com.opendroid.ai.core.persona.measure.MeasureModels
import com.opendroid.ai.core.persona.measure.MeasureReport
import com.opendroid.ai.core.persona.measure.MeasureWire
import com.opendroid.ai.core.persona.measure.OkHttpMeasureWire
import com.opendroid.ai.core.persona.measure.PushbackRun
import com.opendroid.ai.core.persona.measure.RateLimits
import com.opendroid.ai.core.persona.measure.SpeedRun
import com.opendroid.ai.core.persona.measure.TalkWords
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.RoutePolicy
import com.opendroid.ai.data.repository.ConversationRepository
import com.opendroid.ai.data.repository.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import okhttp3.OkHttpClient
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import kotlin.random.Random

/**
 * "Measure her brain" ([BrainMeasure]), on his tap only, from "Try her brain": Venice's list
 * read for the brains that can be measured, then, each on its own tap, her speed and cache
 * on the ones he ticks ([SpeedRun]), the limits on his key ([RateLimits]), whether Venice takes
 * gzip bodies ([GzipCheck]), the ears probe on the ticked brains and every one listed as
 * hearing ([EarsProbeRun]), and the listening round on his own recording ([ListeningRound]),
 * as sound to a brain that hears and as the phone's transcript to one that cannot. One measure
 * runs at a time and Stop ends it. Everything shown is numbers; the ears probe's findings are
 * kept in the settings, the rest lives in this screen's memory and is gone when it closes. His
 * recording is held in memory only while the screen is open, and zeroed when it closes or
 * another is chosen; choosing another asks his word for it again. The transcript of it lives
 * only for the round that needs it.
 */
@HiltViewModel
class BrainMeasureViewModel internal constructor(
    private val settings: suspend () -> LLMConfig,
    private val save: suspend ((LLMConfig) -> LLMConfig) -> Unit,
    private val wireFor: (String) -> MeasureWire,
    /** Her real reply request on a model, as "Try her brain" builds it. */
    private val herRequest: suspend (LLMConfig, String) -> LLMRequest,
    private val readTalk: suspend (Uri) -> TestTalk.Read,
    /** Her voice for the ears probe, made for one probe and let go after it; null where this build carries none. */
    private val earsVoice: () -> EarsProbe.Voice?,
    private val clip: suspend (FloatArray, EarsProbe.Format) -> ByteArray?,
    /** Whether the phone can write his recording down as [config] stands: her ears' models on the phone. */
    private val wordsReady: suspend (LLMConfig) -> Boolean,
    /**
     * His recording written down on the phone, in memory ([TalkWords.write]), re-read at the
     * given stretch ends, with progress; null where her ears' models could not be loaded.
     */
    private val writeDown: suspend (FloatArray, List<Int>, suspend (Int, Int) -> Unit) -> TalkWords?,
    private val clock: () -> Long,
    private val pause: suspend (Long) -> Unit,
    /**
     * Her one turn ([HerTurn.Holder.TRIAL]): in the listening round other brains answer as her, beat by beat,
     * so no beat of her stream and no other call of hers runs beside it; his voice or a message of his stops the
     * round, and she is told of it after.
     */
    private val turn: HerTurn? = null,
    /** A frozen copy of her card and a few of her opinion notes, for the pushback test, as her brain on [LLMConfig] would be given them. */
    private val rehearsal: suspend (LLMConfig) -> PersonaEngine.Rehearsal = { PersonaEngine.Rehearsal("", "him", emptyList()) },
    /** Whether her main mind runs now, and whether she sleeps: the pushback test runs only while it does not, or while she sleeps. */
    private val mindNow: suspend () -> Pair<Boolean, Boolean> = { false to false }
) : ViewModel() {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        settings: SettingsRepository,
        client: OkHttpClient,
        engine: PersonaEngine,
        conversations: ConversationRepository,
        hisLooks: dagger.Lazy<HisLooks>,
        earsModels: EarsModelStore,
        mind: com.opendroid.ai.core.mind.MindPresence
    ) : this(
        settings = { settings.llmConfig.first() },
        save = { update -> settings.updateConfig(update) },
        wireFor = { key -> OkHttpMeasureWire(client, key) },
        herRequest = { config, model ->
            val asIfHers = BrainChoice.withBrain(config, model)
            // The chat he is in, read only, as "Try her brain" reads it.
            val rows = conversations.currentSessionId.first()?.let { conversations.getLastMessages(it, BrainTrial.HISTORY_ROWS) }.orEmpty()
            engine.trialRequest(asIfHers, rows, lookLine(hisLooks, engine, asIfHers))
        },
        readTalk = { uri -> withContext(Dispatchers.IO) { TestTalk.read(context, uri) } },
        earsVoice = { EarsProbeVoice.of(context) },
        clip = { samples, format ->
            withContext(Dispatchers.Default) {
                EarsProbe.clip(samples, format) { pcm -> OpusClip.ogg(pcm, HeardClip.SAMPLE_RATE, Random.nextInt()) }
            }
        },
        wordsReady = { config -> earsModels.ready(EarsModels.Recognizer.of(config.personaEarsModel)) },
        writeDown = { samples, ends, progress ->
            withContext(Dispatchers.Default) {
                val recognizer = EarsModels.Recognizer.of(settings.llmConfig.first().personaEarsModel)
                // Her ears' own models, loaded for this one transcript and let go after it.
                val pipeline = try {
                    SherpaPipeline.load(earsModels.root, recognizer)
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    null
                }
                pipeline?.let { p ->
                    try {
                        TalkWords.write(samples, HeardClip.SAMPLE_RATE, ends, p::speechIn, { part -> p.transcribe(part).text }, progress)
                    } finally {
                        p.release()
                    }
                }
            }
        },
        clock = System::currentTimeMillis,
        pause = { millis -> delay(millis) },
        turn = engine.turn,
        rehearsal = { config -> engine.rehearsalCopy(config) },
        mindNow = { mind.live to engine.isAsleepNow() }
    )

    /** What is running now. */
    enum class Task(val words: String) {
        LIST("Reading Venice's list"),
        SPEED("Measuring speed and cache"),
        LIMITS("Reading the limits on your key"),
        GZIP("Checking gzip bodies"),
        LOGPROBS("Asking for token probabilities"),
        EARS("Probing her ears"),
        TALK("Reading your recording"),
        LISTEN("Playing your recording to her"),
        PUSHBACK("Pushing back on her views")
    }

    /** One brain Venice lists that can be measured. */
    class Row(
        val id: String,
        val label: String,
        /** Venice's list names it as taking sound. */
        val hears: Boolean,
        /** Venice's list names it as taking pictures. */
        val sees: Boolean,
        /** Why it cannot be measured as things are set; null when it can. */
        val whyNot: String?,
        /** How the listening round gives it his recording. */
        val listensBy: BrainMeasure.Ears,
        /** Why the listening round cannot play to it; null when it can. */
        val whyNotListen: String?,
        /** What the ears probe found of it: true heard, false did not, null not probed. */
        val probeHears: Boolean?
    )

    /** One model's speed and cache, as shown. */
    class Speed(val summary: MeasureMaths.Summary, val thinking: String, val stopped: String?)

    var rows by mutableStateOf<List<Row>>(emptyList())
        private set
    var ticked by mutableStateOf<Set<String>>(emptySet())
        private set
    var listLine by mutableStateOf("")
        private set
    var running by mutableStateOf<Task?>(null)
        private set
    var progress by mutableStateOf("")
        private set
    var status by mutableStateOf("")
        private set
    val speed = mutableStateMapOf<String, Speed>()
    var limits by mutableStateOf<Map<String, RateLimits.Limits>?>(null)
        private set
    var headers by mutableStateOf<RateLimits.Headers?>(null)
        private set
    var gzip by mutableStateOf<GzipCheck.Outcome?>(null)
        private set
    var logprobs by mutableStateOf<com.opendroid.ai.core.persona.measure.LogprobsCheck.Outcome?>(null)
        private set
    val ears = mutableStateListOf<EarsProbe.Record>()
    var talkSeconds by mutableStateOf<Double?>(null)
        private set
    var talkCut by mutableStateOf(false)
        private set

    /** He has said the recording chosen now is only his voice and may be sent. */
    var consent by mutableStateOf(false)
        private set
    val listening = mutableStateMapOf<String, ListeningSummary>()

    /** The pushback test's counts, by brain: numbers only. */
    val pushback = mutableStateMapOf<String, PushbackRun.Outcome>()

    /** About how many tokens her side of a beat is now, weighed on her real request; null until a recording and the list are in. */
    var herPromptTokens by mutableStateOf<Int?>(null)
        private set

    @Volatile private var listed: List<MeasureModels.Listed> = emptyList()
    @Volatile private var talk: FloatArray? = null
    private var job: Job? = null

    init {
        viewModelScope.launch {
            ears.addAll(EarsProbe.recorded(settings()))
        }
    }

    fun toggle(id: String) {
        if (running != null) return
        val row = rows.firstOrNull { it.id == id } ?: return
        ticked = when {
            id in ticked -> ticked - id
            row.whyNot != null -> ticked.also { status = row.whyNot }
            else -> ticked + id
        }
    }

    /** His word that the recording chosen now is only his voice and may be sent; there is nothing to give it for before one is chosen. */
    fun updateConsent(on: Boolean) {
        if (running == null && talk != null) consent = on
    }

    fun stop() {
        job?.cancel()
    }

    /** What the speed measure costs at most on the ticked brains: nothing from the cache. */
    fun speedCost(): Double = ticked.sumOf { id ->
        prices(id)?.let { MeasureMaths.worstUsd(SpeedRun.CALLS, SpeedRun.PREFIX_TOKENS, SpeedRun.MAX_TOKENS, it) } ?: 0.0
    }

    /**
     * About what the listening round costs on the ticked brains it can play to, for the
     * recording chosen, if nothing is read from the cache: her prompt as it is now
     * ([herPromptTokens]; the research's typical one until it is weighed) on every beat.
     */
    fun listenCost(): Double {
        val samples = talk ?: return 0.0
        val beats = ListeningBeats.beatsAtMost(samples.size, HeardClip.SAMPLE_RATE)
        val prompt = herPromptTokens ?: BrainModels.TYPICAL_PROMPT_TOKENS
        return rows.filter { it.id in ticked && it.whyNotListen == null }.sumOf { row ->
            prices(row.id)?.let { ListeningBeats.aboutUsd(beats, prompt, it, byTranscript = row.listensBy == BrainMeasure.Ears.TRANSCRIPT) } ?: 0.0
        }
    }

    /** What the pushback test costs at most on the ticked brains: nothing from the cache, her card and her copied notes on every call. */
    fun pushbackCost(): Double = ticked.sumOf { id -> prices(id)?.let { PushbackRun.worstUsd(rehearsalText, it) } ?: 0.0 }

    // What the pushback test gives her model, as it was last read, for what it costs: her card and her copied notes.
    @Volatile private var rehearsalText: String = ""

    private suspend fun readRehearsal() {
        val copy = rehearsal(settings())
        rehearsalText = PushbackRun.systemText(copy.card, copy.ownerName, copy.opinions)
    }

    /**
     * The pushback test ([PushbackRun]) on each ticked brain, one after the other: her card and a
     * frozen copy of a few of her opinion notes, never her live notebook; only while her main mind
     * is not running, or while she sleeps. Her answers are judged in memory and thrown away; the
     * counts are shown.
     */
    fun pushBack() = launchTask(Task.PUSHBACK) {
        val (live, asleep) = mindNow()
        PushbackRun.whyNotNow(live, asleep)?.let {
            status = it
            return@launchTask
        }
        val (config, wire) = venice() ?: return@launchTask
        val models = chosen(config)
        if (models.isEmpty()) {
            status = "Read Venice's list and tick at least one brain that can be measured."
            return@launchTask
        }
        pushback.clear()
        val run = PushbackRun(wire, pause)
        val runId = runId()
        val total = PushbackRun.SUBJECTS * PushbackRun.CALLS_PER_SUBJECT
        val herTurn = turn
        var begun = 0
        suspend fun all() {
            for (model in models) {
                begun++
                val asIfHers = BrainChoice.withBrain(config, model)
                val copy = rehearsal(asIfHers)
                val her = PushbackRun.Her(
                    system = PushbackRun.systemText(copy.card, copy.ownerName, copy.opinions),
                    temperature = PersonaEngine.CHAT_TEMPERATURE,
                    options = BrainMeasure.options(model),
                    providerOptions = BrainMeasure.providerOptions(config)
                )
                progress = "$model: call 1 of $total"
                val outcome = run.run(model, her, PushbackRun.subjects(copy.opinions), cacheKey = "pushback-$runId-$model") { done ->
                    progress = "$model: call ${minOf(done + 1, total)} of $total"
                }
                pushback[model] = outcome
                outcome.stoppedBecause?.let { status = "$model: $it" }
            }
        }
        if (herTurn == null) {
            all()
        } else {
            // Her one turn while other brains answer as her: no call of hers runs beside it; she is told of it once they have.
            try {
                herTurn.take(HerTurn.Holder.TRIAL, waitMillis = BrainTrialViewModel.TURN_WAIT_MILLIS) {
                    try {
                        herTurn.thinking { all() }
                    } finally {
                        if (begun > 0) herTurn.tell(clock(), HerTurn.pushedLine(begun))
                    }
                }
            } catch (cut: HerTurn.Cut) {
                status = BrainTrialViewModel.cutWords(cut.why)
                return@launchTask
            }
        }
        if (status.isEmpty()) status = "Done: ${models.size} brain${if (models.size == 1) "" else "s"} pushed back on."
    }

    /** Venice's list, read for the brains that can be measured; kept as the live check is ([VenicePrivateTier.withLive]). */
    fun readList() = launchTask(Task.LIST) {
        val wire = venice()?.wire ?: return@launchTask
        val answer = wire.get(MeasureWire.MODELS_PATH)
        val parsed = if (answer.code in 200..299) MeasureModels.parse(answer.body) else null
        if (parsed == null) {
            status = "Venice's list could not be read just now" + (if (answer.code != 0) " (HTTP ${answer.code})." else ".")
            return@launchTask
        }
        VenicePrivateTier.parse(answer.body)?.let { tiers -> save { VenicePrivateTier.withLive(it, tiers, clock()) } }
        listed = parsed
        readRehearsal()
        val measurable = MeasureModels.measurable(parsed)
        rows = rowsFor(settings(), measurable)
        ticked = MeasureModels.ticked(measurable).filter { id -> rows.firstOrNull { it.id == id }?.whyNot == null }.toSet()
        listLine = "Venice lists ${parsed.size} text models; ${measurable.size} can be measured, " +
            "${MeasureModels.hearing(measurable).size} of them take sound."
        status = if (ticked.isEmpty()) "None of the three the plan names can be measured as things are set: tick any that can." else ""
        if (talk != null) weighHerPrompt()
    }

    /** Her speed and cache on each ticked brain, one after the other ([SpeedRun]). */
    fun measureSpeed() = launchTask(Task.SPEED) {
        val (config, wire) = venice() ?: return@launchTask
        val models = chosen(config)
        if (models.isEmpty()) {
            status = "Read Venice's list and tick at least one brain that can be measured."
            return@launchTask
        }
        speed.clear()
        val runId = runId()
        val run = SpeedRun(wire, pause)
        for (model in models) {
            progress = "$model: call 1 of ${SpeedRun.CALLS}"
            val outcome = run.run(model, runId, BrainMeasure.options(model), BrainMeasure.providerOptions(config)) { index, _ ->
                progress = "$model: call ${minOf(index + 2, SpeedRun.CALLS)} of ${SpeedRun.CALLS}"
            }
            outcome.limits?.let { headers = it }
            speed[model] = Speed(
                MeasureMaths.summarize(outcome.calls, prices(model)),
                BrainMeasure.thinkingWords(model, outcome.switchesTurnedDown),
                outcome.stoppedBecause
            )
        }
        status = "Done: ${models.size} brain${if (models.size == 1) "" else "s"} measured."
    }

    /** The limits on his key, per model. */
    fun readLimits() = launchTask(Task.LIMITS) {
        val wire = venice()?.wire ?: return@launchTask
        val answer = wire.get(MeasureWire.LIMITS_PATH)
        val parsed = if (answer.code in 200..299) RateLimits.parse(answer.body) else null
        limits = parsed
        status = when {
            parsed == null -> "Venice's limits could not be read just now" + (if (answer.code != 0) " (HTTP ${answer.code})." else ".")
            parsed.isEmpty() -> "Venice lists no limits for your key."
            else -> "Venice lists limits for ${parsed.size} models."
        }
    }

    /** Whether Venice takes gzip bodies, on the first ticked brain. */
    fun checkGzip() = launchTask(Task.GZIP) {
        val (config, wire) = venice() ?: return@launchTask
        val model = chosen(config).firstOrNull()
        if (model == null) {
            status = "Read Venice's list and tick a brain to check with."
            return@launchTask
        }
        val outcome = GzipCheck.check(wire, model, runId(), BrainMeasure.options(model), BrainMeasure.providerOptions(config))
        gzip = outcome
        status = outcome.verdict.words.replaceFirstChar { it.uppercase() } + "."
    }

    /** Whether the first ticked brain returns token probabilities (D66): a yes or a no, and nothing kept. */
    fun checkLogprobs() = launchTask(Task.LOGPROBS) {
        val (config, wire) = venice() ?: return@launchTask
        val model = chosen(config).firstOrNull()
        if (model == null) {
            status = "Read Venice's list and tick a brain to check with."
            return@launchTask
        }
        val outcome = com.opendroid.ai.core.persona.measure.LogprobsCheck.check(wire, model, BrainMeasure.options(model), BrainMeasure.providerOptions(config))
        logprobs = outcome
        status = outcome.verdict.words.replaceFirstChar { it.uppercase() } + "."
    }

    /**
     * The ears probe on every ticked brain and every other one that Venice's list or this
     * build's catalog names as taking sound ([MeasureModels.earsProbeTargets]), among those
     * that can be measured: whether or not the list says a brain hears, it is asked.
     */
    fun probeEars() = launchTask(Task.EARS) {
        val (config, wire) = venice() ?: return@launchTask
        val canBe = rows.filter { it.whyNot == null }.map { it.id }.toSet()
        val models = MeasureModels.earsProbeTargets(MeasureModels.measurable(listed), ticked).filter { it in canBe }
        if (models.isEmpty()) {
            status = if (rows.isEmpty()) "Read Venice's list first." else "Tick a brain that can be measured: none is ticked, and none listed as taking sound can be probed as things are set."
            return@launchTask
        }
        val voice = earsVoice()
        if (voice == null) {
            status = "Her own voice is not in this build, so there is no clip of her to send."
            return@launchTask
        }
        try {
            ears.clear()
            val run = EarsProbeRun(
                wire = wire,
                voice = { line -> voice.say(line) },
                clip = clip,
                random = Random(clock() xor System.nanoTime()),
                clock = clock
            )
            run.run(models, BrainMeasure::options, BrainMeasure.providerOptions(config), { id -> listed.firstOrNull { it.id == id }?.hears }) { record ->
                ears += record
                save { EarsProbe.withRecord(it, record) }
                progress = "${record.model}: ${record.format.label} ${record.result.words}"
            }
            rows = rowsFor(settings(), rows.mapNotNull { row -> listed.firstOrNull { it.id == row.id } })
            val heard = ears.count { it.result == EarsProbe.Result.HEARD }
            status = "Done: $heard of ${ears.size} clips heard right, on ${models.size} brain${if (models.size == 1) "" else "s"}."
        } finally {
            voice.close()
        }
    }

    /** His recording, chosen in the system's file picker, read into memory. */
    fun pickTalk(uri: Uri) {
        if (running != null) return
        forgetTalk()
        listening.clear()
        launchTask(Task.TALK) {
            when (val read = readTalk(uri)) {
                is TestTalk.Read.Ready -> {
                    talk = read.samples
                    talkSeconds = read.seconds
                    talkCut = read.cut
                    status = "Your recording is in memory: ${MeasureMaths.oneDecimal(read.seconds)} s" +
                        (if (read.cut) ", cut at ${TestTalk.MAX_SECONDS / 60} minutes." else ".")
                    weighHerPrompt()
                }
                is TestTalk.Read.Failed -> status = read.why
            }
        }
    }

    /**
     * The listening round: his recording played to each ticked brain, one after the other, as
     * sound to a brain that hears and as the phone's transcript to one that cannot
     * ([BrainMeasure.listensBy]). The transcript is written once, in memory, and let go when
     * the round ends.
     */
    fun playTalk() = launchTask(Task.LISTEN) {
        val samples = talk
        when {
            samples == null -> {
                status = "Choose your recording first."
                return@launchTask
            }
            !consent -> {
                status = "Say first that the recording is only your voice and that it may be sent."
                return@launchTask
            }
        }
        val (config, wire) = venice() ?: return@launchTask
        val ready = wordsReady(config)
        val models = rows.filter { it.id in ticked && BrainMeasure.whyNotListen(config, it.id, ready) == null }.map { it.id }
        if (models.isEmpty()) {
            status = "Tick a brain it can be played to: " +
                (rows.firstOrNull { it.id in ticked }?.let { BrainMeasure.whyNotListen(config, it.id, ready) } ?: "none is ticked.")
            return@launchTask
        }
        listening.clear()
        val runId = runId()
        // Written once for every brain that gets it, in memory only, and gone with this round.
        val words = if (models.any { BrainMeasure.listensBy(config, it) == BrainMeasure.Ears.TRANSCRIPT }) {
            progress = "Writing your recording down on the phone…"
            writeDown(samples, ListeningBeats.ends(samples.size, HeardClip.SAMPLE_RATE)) { done, total ->
                progress = "Writing your recording down on the phone: $done of $total"
                // Stop is heard between the recogniser's reads.
                yield()
            }
        } else {
            null
        }
        var played = 0
        val herTurn = turn
        if (herTurn == null) {
            played = playTo(config, wire, models, samples, words, runId)
        } else {
            // Her one turn while other brains listen as her; she is told of it, in numbers, once they have.
            var begun = 0
            try {
                herTurn.take(HerTurn.Holder.TRIAL, waitMillis = BrainTrialViewModel.TURN_WAIT_MILLIS) {
                    try {
                        played = herTurn.thinking { playTo(config, wire, models, samples, words, runId) { begun = it } }
                    } finally {
                        if (begun > 0) herTurn.tell(clock(), HerTurn.measuredLine(begun))
                    }
                }
            } catch (cut: HerTurn.Cut) {
                status = BrainTrialViewModel.cutWords(cut.why)
                return@launchTask
            }
        }
        if (status.isEmpty()) status = "Done: played to $played brain${if (played == 1) "" else "s"}."
    }

    /**
     * The round itself: his recording played to each of [models], one after the other; how many it was played
     * to. [onBegun] is told how many it has begun to be played to, each time one begins.
     */
    private suspend fun playTo(
        config: LLMConfig,
        wire: MeasureWire,
        models: List<String>,
        samples: FloatArray,
        words: TalkWords?,
        runId: String,
        onBegun: (Int) -> Unit = {}
    ): Int {
        var played = 0
        var begun = 0
        for (model in models) {
            val byTranscript = BrainMeasure.listensBy(config, model) == BrainMeasure.Ears.TRANSCRIPT
            val ears = when {
                !byTranscript -> ListeningRound.Ears.Sound
                words != null -> ListeningRound.Ears.Transcript(words)
                else -> {
                    status = "$model: not played. The phone could not load her ears' models to write your recording down."
                    continue
                }
            }
            val request = herRequest(config, model)
            onBegun(++begun)
            val her = ListeningRound.Her(
                messages = ListeningBeats.herMessages(request.systemPrompt, request.messages, byTranscript),
                temperature = request.temperature,
                options = request.extraBodyOverride,
                providerOptions = BrainMeasure.providerOptions(config)
            )
            val outcome = ListeningRound(wire, pause).run(model, runId, samples, her, ears) { beat ->
                progress = "$model: beat ${beat.index + 1}, ${MeasureMaths.oneDecimal(beat.talkToMillis / 1000.0)} s of the talk heard"
            }
            listening[model] = ListeningSummary.of(outcome, prices(model))
            played++
            outcome.stoppedBecause?.let { status = "$model: $it" }
        }
        return played
    }

    /** Every number on the screen as plain text, for "Copy the numbers". */
    fun report(): String {
        val measurable = MeasureModels.measurable(listed)
        return MeasureReport.text(
            stamp = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(clock())),
            listed = listed.size.takeIf { listed.isNotEmpty() },
            measurable = measurable.size,
            hearing = MeasureModels.hearing(measurable).size,
            speed = speed.map { (model, s) -> MeasureReport.Speed(model, s.summary, s.thinking, s.stopped) },
            limits = limits?.filterKeys { id -> rows.any { it.id == id } },
            headers = headers,
            gzip = gzip,
            logprobs = logprobs,
            ears = ears.toList(),
            listening = listening.toMap(),
            talkSeconds = talkSeconds,
            pushback = pushback.values.toList()
        )
    }

    override fun onCleared() {
        forgetTalk()
        super.onCleared()
    }

    /** Lets his recording go: its samples zeroed, and his word for it with it, so another recording needs his word again. */
    private fun forgetTalk() {
        talk?.fill(0f)
        talk = null
        talkSeconds = null
        talkCut = false
        consent = false
        herPromptTokens = null
    }

    /** Weighs her side of a beat on her real request, on the first ticked brain (else the first listed); left as it was where there is none. */
    private suspend fun weighHerPrompt() {
        val model = rows.firstOrNull { it.id in ticked }?.id ?: rows.firstOrNull()?.id ?: return
        val request = herRequest(settings(), model)
        herPromptTokens = ListeningBeats.promptTokens(request.systemPrompt, request.messages)
    }

    private fun prices(id: String): MeasureMaths.Prices? = MeasureModels.prices(id, listed.firstOrNull { it.id == id })

    /** The ticked brains that can be measured as [config] stands, in the list's order. */
    private fun chosen(config: LLMConfig): List<String> = rows.filter { it.id in ticked && BrainMeasure.whyNot(config, it.id) == null }.map { it.id }

    private suspend fun rowsFor(config: LLMConfig, measurable: List<MeasureModels.Listed>): List<Row> {
        val ready = wordsReady(config)
        return measurable.map { m ->
            Row(
                id = m.id,
                label = BrainModels.labelOf(m.id),
                hears = m.hears,
                sees = m.sees,
                whyNot = BrainMeasure.whyNot(config, m.id),
                listensBy = BrainMeasure.listensBy(config, m.id),
                whyNotListen = BrainMeasure.whyNotListen(config, m.id, ready),
                probeHears = EarsProbe.hears(config, m.id)
            )
        }
    }

    /** A run's id: random, nothing of anyone. */
    private fun runId(): String = UUID.randomUUID().toString().take(8)

    /** His settings and a wire on his Venice key, where Venice may be asked as they stand. */
    private data class Venice(val config: LLMConfig, val wire: MeasureWire)

    /** [Venice], or null with why not said, where Venice cannot be asked as things are set. */
    private suspend fun venice(): Venice? {
        val config = settings()
        whyNoVenice(config)?.let {
            status = it
            return null
        }
        val key = VenicePrivateTier.keyOf(config) ?: return null.also { status = "There is no Venice key for \"${HerBrain.PROVIDER}\" yet." }
        return Venice(config, wireFor(key))
    }

    /** Runs [work] as the one measure of the moment, off the main thread; Stop ends it. */
    private fun launchTask(task: Task, work: suspend () -> Unit) {
        if (running != null) return
        running = task
        status = ""
        progress = task.words + "…"
        job = viewModelScope.launch {
            try {
                withContext(Dispatchers.Default) { work() }
            } catch (e: CancellationException) {
                status = "Stopped."
                throw e
            } catch (e: Exception) {
                status = "It failed on the phone (${e.javaClass.simpleName})."
            } finally {
                running = null
                progress = ""
            }
        }
    }

    companion object {
        /** Why Venice cannot be asked as [config] stands, in his words; null when it can. */
        fun whyNoVenice(config: LLMConfig): String? = when {
            config.routePolicy == RoutePolicy.OWN_HARDWARE -> "Your privacy setting keeps everything on your own hardware, so Venice is not asked."
            else -> HerBrain.whyNotMove(config)
        }

        /** Her app fact about looks he can ask for, as her reply in the chat gets it; null when it cannot be read. */
        private suspend fun lookLine(hisLooks: dagger.Lazy<HisLooks>, engine: PersonaEngine, config: LLMConfig): String? = try {
            hisLooks.get().replyFact(config, makesPictures = engine.makesPictures(config))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }
}
