package com.opendroid.ai.core.mind

import android.content.Context
import androidx.core.content.edit
import android.util.Log
import com.opendroid.ai.core.agent.herRouteHoldsBack
import com.opendroid.ai.core.memory.MemoryManager
import com.opendroid.ai.core.persona.PersonaEngine
import com.opendroid.ai.core.persona.PersonaPrompts
import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.data.repository.ConversationRepository
import com.opendroid.ai.data.repository.SettingsRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Her persistent self as her stream reaches it on the phone ([MindSelf]): her prompt and her
 * stores through her engine ([PersonaEngine.streamPrompt], [PersonaEngine.keepFromStream]), the
 * chat as the record of the talk ([ConversationRepository]), and her standing choices ([MindStore]).
 *
 * Her lines go into the chat as she says or writes them, marked as stopped where he talked over
 * her; his rows are his talk to her, one settled stretch each and stamped at its start, written
 * from her `heard:` lines where she heard his voice herself (decision 6) and from the phone's
 * settled transcript otherwise, marked "(over her voice)" where they overlapped. What he said
 * that was not to her never becomes a row or a memory (§2.11). So the chat reads as a record of
 * the talk, in the order things were said. That record is also what she remembers the talk by, as a
 * message and its reply were: her lines go into memory, his rows too once his voice is enrolled
 * (before that a voice said to her may be anyone's, and is learned as nobody's). No notebook
 * pass runs on a timer beside her stream: her notes are the ones she writes in her beats, and
 * what she did not note is gone over in her sleep. A line she writes while
 * he is not there is handed on for his notification ([MindAct.Wrote]).
 *
 * Her command (`>>`) and her outing (`go:`) are handed on as they are, through [acts], to the part
 * of the app that runs them today: the planner, her rein and his approval wall, and the host of her
 * outings; so is a command line of hers that is not run ([MindAct.NotRun]), for its row. Her
 * `sleep:` she lies down to here, as from a moment of her own.
 */
@Singleton
class EngineMindSelf @Inject constructor(
    @dagger.hilt.android.qualifiers.ApplicationContext private val context: android.content.Context,
    private val engine: PersonaEngine,
    private val conversations: ConversationRepository,
    private val memoryManager: MemoryManager,
    private val settingsRepository: SettingsRepository,
    private val store: MindStore,
    // Whether a plan of hers waits for his yes, for the tail of her own time: asked when needed.
    private val agentLoop: javax.inject.Provider<com.opendroid.ai.core.agent.AgentLoop>,
    // Whether his voice is enrolled: only then is what her ears heard surely his.
    private val prints: com.opendroid.ai.core.life.ears.VoicePrintStore,
    // What a look he asks for needs as things are set, for the rules and the "you, now" of her stream.
    private val hisLooks: dagger.Lazy<com.opendroid.ai.core.life.eyes.HisLooks>
) : MindSelf {

    // The notes her stream's prompt showed, by key: her threads in the tail of her own time are named by them.
    @Volatile private var shownKeys: Set<String> = emptySet()

    private val handedOn = MutableSharedFlow<MindAct>(extraBufferCapacity = ACT_BUFFER)

    /** Her commands and outings, for the part of the app that carries them out. */
    val acts: SharedFlow<MindAct> = handedOn.asSharedFlow()

    override suspend fun prompt(nowMillis: Long): HerPrompt {
        val config = settingsRepository.llmConfig.first()
        val context = memoryManager.getRelevantContext("", lean = config.herRouteHoldsBack())
        val session = conversations.ensureCurrentSessionId()
        val recent = conversations.getLastMessages(session, RECENT_ROWS)
        val built = engine.streamPrompt(context, recent, nowMillis)
        shownKeys = built.shownKeys
        return HerPrompt(built.text, built.talk, built.shownKeys, built.shownPages)
    }

    override suspend fun feelings(nowMillis: Long): List<FeltNow> = engine.streamFeelings(nowMillis).mapNotNull { feeling ->
        val word = com.opendroid.ai.core.persona.PersonaMood.word(com.opendroid.ai.core.persona.PersonaMood.level(feeling, nowMillis)) ?: return@mapNotNull null
        FeltNow(
            words = feeling.words,
            setAtMillis = feeling.atMillis,
            set = com.opendroid.ai.core.persona.PersonaMood.strengthWord(feeling.strength),
            word = word,
            fades = feeling.speed.fades,
            goneAtMillis = com.opendroid.ai.core.persona.PersonaMood.goneAt(feeling)
        )
    }

    override suspend fun notesMark(): Long = engine.notesMark()

    override suspend fun pageFor(his: List<String>, hers: String?, shown: Set<String>): HerPage? =
        engine.streamPage(his, hers, shown)?.let { HerPage(it.label, it.text) }

    override suspend fun notesFor(his: List<String>, hers: String?, shown: Set<String>, before: Set<String>): HerNotes? =
        engine.streamNotes(his, hers, shown, before)?.let { HerNotes(it.text, it.keys) }

    override suspend fun ownTail(nowMillis: Long): List<String> {
        val session = conversations.ensureCurrentSessionId()
        val recent = conversations.getLastMessages(session, RECENT_ROWS)
        return engine.streamTail(
            recent, shownKeys, herPlanWaits = agentLoop.get().herPlanAwaitsYes(), nowMillis = nowMillis,
            glance = { agentLoop.get().streamGlance(nowMillis) }
        )
    }

    override suspend fun voice(): String? = engine.voiceReminder().takeIf { it.isNotBlank() }

    override suspend fun ownMarks(nowMillis: Long): com.opendroid.ai.core.persona.PersonaOwnTime.StreamMarks? = engine.streamMarks(nowMillis)

    @Volatile private var handsTold: Boolean? = null
    @Volatile private var handsCheckedAt = 0L

    /** 1.0.19: told once per phone, kept in the app's own preferences: it is not one of her notes or memories. */
    override suspend fun handsNews(nowMillis: Long): String? {
        val prefs = context.getSharedPreferences(ONE_TIME_FACTS, android.content.Context.MODE_PRIVATE)
        val told = handsTold ?: prefs.getBoolean(HANDS_TOLD_KEY, false).also { handsTold = it }
        if (told || nowMillis - handsCheckedAt < HANDS_CHECK_MILLIS) return null
        handsCheckedAt = nowMillis
        val offered = engine.streamMarks(nowMillis)?.life?.phone != null
        if (!offered) return null
        handsTold = true
        prefs.edit { putBoolean(HANDS_TOLD_KEY, true) }
        return HANDS_NEWS
    }

    override suspend fun asleepUntil(nowMillis: Long): Long? = engine.asleepUntil(nowMillis)

    override suspend fun awakeSince(): Long? = engine.lastWokeAt()

    override suspend fun sleepRing(nowMillis: Long): Long? = engine.sleepRingForStream(nowMillis)

    override suspend fun wokenByHim(nowMillis: Long): String? = engine.wokenByHimInStream(nowMillis)

    override suspend fun wokenByHim(nowMillis: Long, byVoice: Boolean): String? = engine.wokenByHimInStream(nowMillis, byVoice = byVoice)

    override suspend fun sleepsThrough(nowMillis: Long): Boolean = engine.sleepsThroughNow(nowMillis)

    override suspend fun surfacingMillis(nowMillis: Long): Long = engine.surfacingMillis(nowMillis)

    override suspend fun stirred(nowMillis: Long, byVoice: Boolean): String? = engine.stirredInStream(nowMillis, byVoice = byVoice)

    override suspend fun stirredByCall(nowMillis: Long): String? = engine.stirredInStream(nowMillis, byCall = true)

    override suspend fun wokenByHisCall(nowMillis: Long): String? = engine.wokenByHimInStream(nowMillis, byCall = true)

    override suspend fun kidInFront(nowMillis: Long): Boolean = engine.kidInFront(nowMillis)

    override suspend fun standing(): Standing = store.read()

    override suspend fun saveStanding(standing: Standing) = store.write(standing)

    override suspend fun keep(kept: Kept) {
        // Her doing: line, in her words, for his lock screen's line of her (HerDoing).
        HerDoing.wrote(kept.drives, kept.atMillis)
        engine.keepFromStream(kept.moment, kept.drives.map { "${it.mark}: ${it.text}" }, kept.shownNotes, kept.atMillis, kept.kidLinesDropped)
    }

    override suspend fun herLine(line: HerLine) {
        val session = conversations.ensureCurrentSessionId()
        val row = ChatMessage(
            id = UUID.randomUUID().toString(),
            text = line.text,
            sender = ChatMessage.Sender.AGENT,
            timestamp = line.atMillis,
            modelBadge = PersonaPrompts.replyBadge(sawScreen = false, stopped = line.trailedOff)
        )
        conversations.insertMessage(session, row)
        // Written, not said: he is told with a notification unless her chat is in front of him.
        if (!line.aloud) handedOn.emit(MindAct.Wrote(line.text))
        // Remembered as a reply of hers was.
        memoryManager.storeMessage(row, session)
    }

    override suspend fun hisRows(rows: List<HisRow>) {
        if (rows.isEmpty()) return
        val session = conversations.ensureCurrentSessionId()
        // Learned as his only when it surely was: with his voice enrolled, what her ears gave her as his is his.
        val surelyHis = prints.get() != null
        for (row in rows) {
            val message = ChatMessage(
                id = UUID.randomUUID().toString(),
                text = row.text + if (row.overHerVoice) OVER_HER_MARK else "",
                sender = ChatMessage.Sender.USER,
                timestamp = row.atMillis,
                modelBadge = PersonaPrompts.OWNER_TALK_BADGE
            )
            conversations.insertMessage(session, message)
            if (surelyHis) memoryManager.storeMessage(message, session)
        }
        // No timed notebook pass beside her stream: she writes her own notes in her beats (note:), and what of the
        // talk she did not note is gone over in her sleep, where her notebook pass reads what is unread first.
    }

    override suspend fun act(act: MindAct) {
        when (act) {
            is MindAct.Sleep -> engine.lieDownFromStream(act.ask, act.text)
            else -> handedOn.emit(act)
        }
    }

    override suspend fun recall(words: String, nowMillis: Long): List<String> = engine.recall(words, nowMillis)

    override suspend fun look(): StreamLook? {
        val config = settingsRepository.llmConfig.first()
        return hisLooks.get().streamFacts(config, makesPictures = engine.makesPictures(config))?.let { StreamLook(it.rule, it.sight) }
    }

    override suspend fun lookForHim(at: com.opendroid.ai.core.life.OutingKind.LookAt, command: String): Looked =
        agentLoop.get().lookForStream(at, command).let { Looked(it.lines, it.pictures) }

    override suspend fun lookNotTaken(command: String, why: String) = agentLoop.get().lookNotTakenInStream(command, why)

    // What the phone kept of how her last stream stopped is added to its record (OS_PLAN §4.2): numbers and fixed kinds only.
    override suspend fun lastStream(): LastStream? =
        store.lastStream()?.let { last -> last.copy(stops = com.opendroid.ai.core.alive.HerStart.stopsAfter(context, last.aliveAtMillis)) }

    // Beside her stream's record, the shelf of her stops is told, so that only a stop that came while her mind ran counts as hers.
    override fun streamAlive(atMillis: Long) {
        store.streamAlive(atMillis, lastBeatAt)
        com.opendroid.ai.core.alive.HerStart.streamAlive(context, atMillis)
    }

    override fun streamEnded(atMillis: Long, why: StreamEnd) {
        store.streamEnded(atMillis, why, lastBeatAt)
        com.opendroid.ai.core.alive.HerStart.streamAlive(context, atMillis, ended = true)
    }

    // When her last beat began, in memory: written with her stream's record ([streamAlive], [streamEnded]).
    @Volatile private var lastBeatAt: Long? = null

    override fun beatStarted(atMillis: Long) {
        lastBeatAt = atMillis
    }

    override fun stopsTold() {
        com.opendroid.ai.core.alive.HerStart.letGoOfTold(context)
    }

    override suspend fun beatFailed(failure: MindLinkException) {
        // The chat shows its kind, its status and how to mend it, never a word of the prompt. A failure
        // that is not one of the brain's own errors (a timeout, a dropped connection, anything else) was
        // shown nothing before, so on his phone her brain could fail on every beat and the chat stayed
        // empty (25 Nov). It is shown as a network failure of her brain instead.
        agentLoop.get().streamBeatFailed(cardCause(failure))
    }

    override suspend fun beatsBack() = agentLoop.get().streamBeatsBack()

    companion object {
        private const val ONE_TIME_FACTS = "yume_one_time_facts"
        private const val HANDS_TOLD_KEY = "hands_connected_told_1_0_19"
        private const val HANDS_CHECK_MILLIS = 30_000L

        /** 1.0.19: the one plain fact, told once, when her hands on his screen are connected and his apps are offered. */
        const val HANDS_NEWS = "his phone: your hands on his screen are connected: his apps are offered to you. go: scroll <app>, go: watch <app> and " +
            "go: look <app> take you into them, and there you scroll, tap, type and go back yourself."
        /**
         * What the chat's card is made from for [failure]: the brain's own error where there is one,
         * else a network failure of her brain, so that no failure of a beat goes unshown.
         */
        internal fun cardCause(failure: MindLinkException): com.opendroid.ai.core.llm.error.LLMException =
            failure.cause as? com.opendroid.ai.core.llm.error.LLMException
                ?: com.opendroid.ai.core.llm.error.LLMException(
                    error = com.opendroid.ai.core.llm.error.LLMError.Network,
                    provider = "",
                    model = "",
                    status = failure.status,
                )

        /** The rows of the talk her stream's prompt starts from. */
        const val RECENT_ROWS = 24
        private const val ACT_BUFFER = 8

        /** How a row of his says it was said over her voice. */
        const val OVER_HER_MARK = " (over her voice)"
    }
}

/**
 * Her standing choices for her stream, kept across restarts: what she does when talked over, the
 * gap she chose for her beats while alone, and whether she waits for him to write. Choices and
 * numbers only, in one small file; a file that cannot be read reads as no choice made yet.
 *
 * Beside it, in a second small file, when her stream last ran and, where it was stopped with a
 * word, when and why ([LastStream]): times and a fixed reason only, so that a new stream can be
 * told that the last one stopped, when and why.
 */
@Singleton
class MindStore internal constructor(private val file: () -> File?, private val streamFile: () -> File? = { file()?.let { File(it.parentFile, STREAM_FILE) } }) {
    @Inject
    constructor(@ApplicationContext context: Context) : this({ File(File(context.filesDir, DIRECTORY), FILE) })

    @Serializable
    private data class StoredStream(val aliveAt: Long = 0, val endedAt: Long? = null, val why: String? = null, val lastBeatAt: Long? = null)

    /** Her stream as it last ran, or null when none is on record or the record cannot be read. */
    fun lastStream(): LastStream? = synchronized(lock) {
        val target = streamFile() ?: return null
        try {
            if (!target.isFile) return null
            val stored = JSON.decodeFromString(StoredStream.serializer(), target.readText())
            if (stored.aliveAt <= 0) return null
            LastStream(stored.aliveAt, stored.endedAt, stored.why?.let { name -> StreamEnd.entries.firstOrNull { it.name == name } }, stored.lastBeatAt)
        } catch (e: Exception) {
            Log.w(TAG, "When her stream last ran could not be read: ${e.javaClass.simpleName}")
            null
        }
    }

    /** Her stream runs at [atMillis], its last beat begun at [lastBeatAt]: the record of a stream that ended is replaced by the one that runs now. */
    fun streamAlive(atMillis: Long, lastBeatAt: Long? = null) = writeStream(StoredStream(aliveAt = atMillis, lastBeatAt = lastBeatAt))

    /** Her stream is stopped at [atMillis], and [why]. */
    fun streamEnded(atMillis: Long, why: StreamEnd, lastBeatAt: Long? = null) =
        writeStream(StoredStream(aliveAt = atMillis, endedAt = atMillis, why = why.name, lastBeatAt = lastBeatAt))

    private fun writeStream(stored: StoredStream) {
        synchronized(lock) {
            val target = streamFile() ?: return
            try {
                val folder = target.parentFile ?: throw IOException("No directory")
                if (!folder.isDirectory && !folder.mkdirs()) throw IOException("The directory could not be made")
                val draft = File(folder, target.name + ".tmp")
                draft.writeText(JSON.encodeToString(StoredStream.serializer(), stored))
                if (!draft.renameTo(target)) {
                    draft.delete()
                    throw IOException("The record of her stream could not be put in place")
                }
            } catch (e: Exception) {
                Log.w(TAG, "When her stream ran could not be written: ${e.javaClass.simpleName}")
            }
        }
    }

    @Serializable
    private data class Stored(val talkedOver: String? = null, val chosenGapMillis: Long? = null, val untilHeWrites: Boolean = false)

    private val lock = Any()

    fun read(): Standing = synchronized(lock) {
        val target = file() ?: return Standing()
        try {
            if (!target.isFile) return Standing()
            val stored = JSON.decodeFromString(Stored.serializer(), target.readText())
            Standing(
                talkedOver = stored.talkedOver?.let { name -> TalkedOverChoice.entries.firstOrNull { it.name == name } },
                chosenGapMillis = stored.chosenGapMillis,
                untilHeWrites = stored.untilHeWrites
            )
        } catch (e: Exception) {
            Log.w(TAG, "Her standing choices could not be read: ${e.javaClass.simpleName}")
            Standing()
        }
    }

    fun write(standing: Standing) {
        synchronized(lock) {
            val target = file() ?: return
            try {
                val folder = target.parentFile ?: throw IOException("No directory")
                if (!folder.isDirectory && !folder.mkdirs()) throw IOException("The directory could not be made")
                val draft = File(folder, target.name + ".tmp")
                draft.writeText(JSON.encodeToString(Stored.serializer(), Stored(standing.talkedOver?.name, standing.chosenGapMillis, standing.untilHeWrites)))
                if (!draft.renameTo(target)) {
                    draft.delete()
                    throw IOException("Her standing choices could not be put in place")
                }
            } catch (e: Exception) {
                Log.w(TAG, "Her standing choices could not be written: ${e.javaClass.simpleName}")
            }
        }
    }

    companion object {
        private const val TAG = "MindStore"
        private const val DIRECTORY = "persona"
        private const val FILE = "mind_standing.json"
        private const val STREAM_FILE = "mind_stream.json"
        private val JSON = Json { ignoreUnknownKeys = true }
    }
}
