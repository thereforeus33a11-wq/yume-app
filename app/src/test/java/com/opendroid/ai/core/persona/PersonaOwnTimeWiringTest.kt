package com.opendroid.ai.core.persona

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.opendroid.ai.core.persona.PersonaOwnTime.State
import com.opendroid.ai.core.persona.PersonaOwnTime.Wake
import com.opendroid.ai.data.db.MigrationTestApplication
import com.opendroid.ai.data.db.OpenDroidDatabase
import com.opendroid.ai.data.models.MemoryType
import com.opendroid.ai.data.repository.MemoryRepository
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * How her own time is wired into the app: what is stored and where, in which order the
 * engine does things around the one call, and what the loop does with what comes back.
 * The order and the callers are read off the source, like [PersonaWallTest] does.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = MigrationTestApplication::class)
class PersonaOwnTimeWiringTest {

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var database: OpenDroidDatabase
    private lateinit var memoryRepository: MemoryRepository
    private lateinit var personaMemory: PersonaMemory

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(context, OpenDroidDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        memoryRepository = MemoryRepository(
            memoryDao = database.memoryDao(),
            taskHistoryDao = database.taskHistoryDao(),
            macroDao = database.macroDao()
        )
        personaMemory = PersonaMemory(memoryRepository)
    }

    @After
    fun tearDown() {
        database.close()
    }

    private val main = File("src/main/java/com/opendroid/ai")
    private val engine = File(main, "core/persona/PersonaEngine.kt").readText()
    private val loop = File(main, "core/agent/AgentLoop.kt").readText()

    // ── What is stored ───────────────────────────────────────────────────────────────

    @Test
    fun `the time of her next moment is stored, so it still holds after the app was closed`() = runBlocking {
        assertEquals(State(), personaMemory.ownTime())

        val state = State(
            on = true, wake = Wake.At(1_700_000_900_000), why = PersonaOwnTime.Why.ASKED,
            moments = listOf(1_700_000_000_000), lastGapMillis = 900_000, lastAtMillis = 1_700_000_000_000,
            lastDid = PersonaOwnTime.Did.KEPT
        )
        personaMemory.saveOwnTime(state)

        // Another reader over the same table, as after a restart.
        assertEquals(state, PersonaMemory(memoryRepository).ownTime())
        personaMemory.saveOwnTime(state.copy(wake = Wake.WhenHeWrites))
        assertEquals(Wake.WhenHeWrites, PersonaMemory(memoryRepository).ownTime().wake)
    }

    @Test
    fun `what is stored about her own time is not a note of hers and never reaches a prompt as a fact`() = runBlocking {
        personaMemory.saveOwnTime(State(on = true, wake = Wake.At(1_700_000_900_000), movedAsked = "in a bit"))

        assertTrue(personaMemory.notes().isEmpty())
        val facts = memoryRepository.getValidMemoriesByType(MemoryType.SEMANTIC)
        assertTrue(facts.toString(), facts.none { it.value.contains("1700000900000") || it.value.contains("in a bit") })
        // Emptying her notebook leaves it alone: the time she named is not a note.
        personaMemory.empty()
        assertEquals(Wake.At(1_700_000_900_000), personaMemory.ownTime().wake)
    }

    // ── The engine around the one call ───────────────────────────────────────────────

    private val ownMoment = engine.substringAfter("suspend fun ownMoment(").substringBefore("private fun momentFacts(").substringBefore("private suspend fun sayAgain(")

    @Test
    fun `a moment is one request of her own, on her route and through the gate, with no retry`() {
        // One call, to her own provider, marked as hers.
        assertEquals(1, Regex("""answeredWhole\(""").findAll(ownMoment).count())
        assertEquals(0, Regex("""\.(complete|streamComplete)\(""").findAll(ownMoment).count())
        assertTrue(ownMoment.contains("answeredWhole(chatProvider(config), withChatModel(ownTimeRequest(systemPrompt), config))"))
        // Asked once, either way the answer can be read whole.
        val whole = engine.substringAfter("internal suspend fun answeredWhole(").substringBefore("internal fun ownTimeRequest(")
        assertEquals(1, Regex("""provider\.complete\(request\)""").findAll(whole).count())
        assertEquals(1, Regex("""provider\.streamComplete\(""").findAll(whole).count())
        // Read as a stream only where the provider streams for this request: her brain in the clear does, its encrypted route does not.
        assertTrue(whole.indexOf("if (!provider.streamsLiveFor(request)) {") in 0 until whole.indexOf("provider.streamComplete("))
        val request = engine.substringAfter("internal fun ownTimeRequest(").substringBefore("/** Her replies want more variety")
        assertTrue(request.contains("retryPolicy = RetryPolicy.NONE"))
        // The room of a reply: a model that thinks before it writes still gets to write.
        assertTrue(request.contains("maxTokens = CHAT_MAX_TOKENS,"))
        assertTrue(request.contains("text = PersonaOwnTime.TURN, sender = ChatMessage.Sender.USER"))
        // Its system text is her chat prompt as for a reply, then the talk, then the block of the moment, last.
        val prompt = ownMoment.substringAfter("val systemPrompt = chatSystemPrompt(").substringBefore("answeredWhole(")
        assertTrue(prompt.contains("inOwnTime = true, nowMillis = nowMillis"))
        assertTrue(prompt.indexOf("PersonaOwnTime.talkBlock(dialogue)") in 0 until prompt.indexOf("PersonaOwnTime.momentBlock("))
        assertTrue(prompt.contains("PersonaOwnTime.momentBlock(\n                        momentFacts(\n                            config, before, recentMessages, nowMillis, zone, heldBack, ownPlanWaits,"))
        assertTrue(prompt.trimEnd().endsWith("makesPictures = makesPictures\n                        )\n                    )"))
        // The talk is held back the way a reply's is, and no image is ever sent.
        assertTrue(ownMoment.contains("holdBackPrivateResults = heldBack"))
        // The app's lines reach back half an hour, or to her last moment when she wrote a command in it.
        assertTrue(ownMoment.contains("activityMaxAgeMillis = PersonaOwnTime.appLineMaxAgeMillis(before, nowMillis)"))
        // The request says that it is a moment of her own, and nothing else in her engine does.
        assertTrue(request.contains("ownMoment = true"))
        assertEquals(1, Regex("""ownMoment = true""").findAll(engine).count())
        assertTrue(ownMoment.contains("shaped.dialogue.map { it.copy(imageBase64 = null) }"))
    }

    @Test
    fun `the short wait is stored before the call, and the moment counts only once it was answered`() {
        val wait = ownMoment.indexOf("wake = PersonaOwnTime.Wake.At(nowMillis + PersonaOwnTime.retryWaitMillis(state.failures)),")
        val call = ownMoment.indexOf("answeredWhole(chatProvider(config)")
        val counted = ownMoment.indexOf("val moments = state.momentsOfTheDay(nowMillis) + nowMillis")
        assertTrue(wait >= 0)
        assertTrue(call > wait)
        assertTrue(counted > call)
        assertEquals(15 * 60_000L, PersonaOwnTime.RETRY_AFTER_FAILURE_MILLIS)
        assertEquals(PersonaOwnTime.RETRY_AFTER_FAILURE_MILLIS, PersonaOwnTime.retryWaitMillis(0))
        // The attempt is counted before the call and the count is cleared only by an answer.
        assertTrue(ownMoment.indexOf("failures = state.failures + 1") in wait until call)
        assertTrue(ownMoment.indexOf("failures = 0") > counted)
        // A failure stores nothing more, is logged by its error code only and is shown nowhere.
        val failure = ownMoment.substringAfter("} catch (e: Exception) {").substringBefore("val moment = PersonaOwnTime.parse(")
        assertTrue(failure.contains("(e as? LLMException)?.error?.code ?: e.javaClass.simpleName"))
        assertTrue(failure.contains("return null"))
        assertFalse(failure.contains("saveOwnTime"))
        assertFalse(failure.contains("e.message"))
        assertFalse(failure.contains("localizedMessage"))
        // It is not due before its time, and a time she did not name is never due.
        assertTrue(ownMoment.contains("val due = (state.wake as? PersonaOwnTime.Wake.At)?.atMillis ?: return null"))
        assertTrue(ownMoment.contains("if (nowMillis < due - PersonaOwnTime.EARLY_SLACK_MILLIS) return null"))
        // With her own time off nothing is read at all.
        assertTrue(ownMoment.indexOf("if (!ownTimeIsOn(config)) return null") in 0 until ownMoment.indexOf("memory.ownTime()"))
        // A time kept from before it was switched off is never due: seeing the switch is left to the alarm.
        assertTrue(ownMoment.indexOf("if (!state.on) return null") in 0 until ownMoment.indexOf("val due = (state.wake as?"))
        // And a moment never switches her own time on by itself: what was seen stays as it was seen.
        assertFalse(ownMoment.contains("on = true"))
        assertTrue(ownMoment.contains("planned.wake.takeIf { state.on }"))
    }

    @Test
    fun `what she wrote is put away by kind, and only her line and her command are handed back`() {
        val after = ownMoment.substringAfter("val moment = PersonaOwnTime.parse(")
        // Read as a moment's reply, with what of her own life can run (null while it is off), and
        // with the kept-line check where she comes back from meeting a kid on an outing or a look (§1.4).
        assertTrue(after.startsWith("answer.text, cutOff = answer.cutOff, life = life?.runnable, kid = metKid, ageNow = PersonaAge.on(nowMillis))"))
        assertTrue(ownMoment.contains("val metKid = life != null && before.lastOuting?.let { it.endedAt > before.lastAtMillis && it.metKid } == true"))
        assertTrue(after.contains("if (moment.thoughts.isNotEmpty()) keepThought(moment.thoughts, nowMillis)"))
        // A note line under a key her page showed replaces that note; one under a key it did not show goes beside.
        assertTrue(after.contains("val placed = PersonaNotes.besideUnseen(moment.notes, memory.notes(), unseen, shownKeys = shownKeys)\n                    memory.apply(placed)"))
        // A mark she put behind a note in a bracket is set after that write, on the keys the notes were stored under.
        assertTrue(after.contains("val marks = PersonaNotes.marksFor(placed, moment.notes, moment.marks)\n                    if (marks.isNotEmpty()) memory.updateHow { it + marks }"))
        // The keys are the ones the page of this moment really showed, handed back by the page itself;
        // with no page made they are none, and every note line goes beside.
        assertTrue(ownMoment.indexOf("var shownKeys: Set<String> = emptySet()") in 0 until ownMoment.indexOf("val systemPrompt = chatSystemPrompt("))
        assertTrue(ownMoment.contains("inOwnTime = true, nowMillis = nowMillis, shownNotes = { shownKeys = it }"))
        assertTrue(engine.contains(").also { shownNotes(it.shownKeys) }.text"))
        // What that does: a shown key is replaced, an unshown one is kept beside, not over.
        val me = PersonaNotes.Note(PersonaNotes.Kind.ME, "soda", "melon soda is mine")
        val work = PersonaNotes.Note(PersonaNotes.Kind.USER, "work", "he does night shifts at the bakery and sleeps at 3am because of it")
        val page = PersonaNotes.renderKeyed(listOf(me, work), maxChars = me.text.length + 3)
        assertEquals(setOf(me.storageKey), page.shownKeys)
        assertTrue(page.text, page.text.contains("- me | soda | melon soda is mine"))
        val written = listOf(
            PersonaNotes.Note(PersonaNotes.Kind.ME, "soda", "melon soda is not mine any more"),
            PersonaNotes.Note(PersonaNotes.Kind.USER, "work", "he was up late working again")
        )
        assertEquals(
            listOf(
                PersonaNotes.Note(PersonaNotes.Kind.ME, "soda", "melon soda is not mine any more"),
                PersonaNotes.Note(PersonaNotes.Kind.USER, "work-unseen", "he was up late working again")
            ),
            PersonaNotes.besideUnseen(written, listOf(me, work), shownKeys = page.shownKeys)
        )
        // What she was not shown is decided by the one test her prompt was made with.
        assertTrue(after.contains("val unseen = notesLeftOut(heldBack, ownerName())"))
        // The time she named is planned inside his bounds and becomes the stored time, and the alarm is set from it.
        assertTrue(after.contains("wish = moment.wish,"))
        assertTrue(after.contains("wishGiven = moment.wishText != null,"))
        assertTrue(after.contains("bounds = bounds"))
        assertTrue(after.indexOf("memory.saveOwnTime(") in 0 until after.indexOf("ownTimeAlarm.set("))
        // 1.0.21: what she drafted passes her inner speech first; only her line (or nothing, if she held it back) and her command are handed back.
        assertTrue(after.contains("return OwnMoment(said, moment.command, moment.unrun)"))
        assertTrue(after.contains("inner.deliberate(moment.said,"))
        // 1.0.22: a line she rereads and is not satisfied with is written again by a second request of hers, from her own reason.
        assertTrue(after.contains("InnerSpeech.Act.REVISE -> sayAgain(config, moment.said, verdict.why, nowMillis)"))
        val again = engine.substringAfter("private suspend fun sayAgain(").substringBefore("// ── Her stream of beats")
        assertTrue(again.contains("answeredWhole(chatProvider(config), withChatModel(request, config))"))
        assertTrue(again.contains("inner.readRevision(answer.text, answer.cutOff, draft)"))
        assertTrue(again.contains("retryPolicy = RetryPolicy.NONE"))
        // Her thoughts are in nothing that is handed back.
        val handedBack = engine.substringAfter("data class OwnMoment(").substringBefore(")")
        assertEquals("val said: String, val command: String?, val unrun: List<PersonaActionRows.Unrun>", handedBack)
    }

    @Test
    fun `the alarm is set from what is stored, and switching her own time on sets the first moment`() {
        val arm = engine.substringAfter("suspend fun armOwnTime(").substringBefore("suspend fun ownTimeAfterReply(")
        // Off: nothing is rung for.
        assertTrue(arm.contains("!ownTimeIsOn(config) -> {"))
        assertTrue(arm.contains("state.on -> state.wake"))
        // Seen switched on: twenty minutes later, once he has talked to her.
        assertTrue(arm.contains("PersonaOwnTime.Wake.At(nowMillis + PersonaOwnTime.FIRST_MOMENT_AFTER_MILLIS)"))
        assertTrue(arm.contains("if (heHasTalked()) {"))
        assertTrue(arm.contains("ownTimeAlarm.set((wake as? PersonaOwnTime.Wake.At)?.atMillis)"))

        val afterReply = engine.substringAfter("suspend fun ownTimeAfterReply(").substringBefore("suspend fun putOffOwnTime(")
        // Her first reply starts her own time; a reply to the message she waited for brings the default back.
        assertTrue(afterReply.contains("!state.on || state.wake == PersonaOwnTime.Wake.Unset -> state.copy("))
        assertTrue(afterReply.contains("state.wake == PersonaOwnTime.Wake.WhenHeWrites -> {"))
        assertTrue(afterReply.contains("after = PersonaOwnTime.Why.AFTER_HE_WROTE"))
        // A time she named is left alone, and nothing here can fail the reply it follows.
        assertTrue(afterReply.contains("else -> return"))
        assertTrue(afterReply.contains("} catch (e: Exception) {"))

        val putOff = engine.substringAfter("suspend fun putOffOwnTime(").substringBefore("data class OwnMoment(")
        assertTrue(putOff.contains("val later = nowMillis + PersonaOwnTime.PUT_OFF_MILLIS"))
        // Put off, not counted: the moments of the day are not touched.
        assertFalse(putOff.contains("moments"))
        assertTrue(putOff.indexOf("if (!state.on) return") in 0 until putOff.indexOf("val due = (state.wake as?"))
        assertEquals(5 * 60_000L, PersonaOwnTime.PUT_OFF_MILLIS)
    }

    // ── The loop ─────────────────────────────────────────────────────────────────────

    private val ownTime = loop.substringAfter("suspend fun personaOwnTime(").substringBefore("suspend fun armOwnTime(")

    @Test
    fun `the loop gives her the moment only while nothing of his is going on, and puts it off otherwise`() {
        // Settled from settings first, then from what he is doing.
        val off = ownTime.indexOf("if (!persona.ownTimeIsOn(ownTimeConfig)) return null")
        val busy = ownTime.indexOf("if ((!isFreeForCheckIn() || queryMutex.isLocked) && !ownPlanWaits) {")
        val asked = ownTime.indexOf("persona.ownMoment(")
        assertTrue(off >= 0)
        assertTrue(busy > off)
        assertTrue(asked > busy)
        val putOff = ownTime.substring(busy, asked)
        assertTrue(putOff.contains("persona.putOffOwnTime(nowMillis)"))
        assertTrue(putOff.contains("return null"))
        // A plan of her own that waits for his yes is not something of his: her own time goes on, and she is told.
        assertTrue(ownTime.indexOf("val ownPlanWaits = ownTimePlanAwaitsYes()") in off until busy)
        assertTrue(ownTime.contains("ownPlanWaits = ownPlanWaits"))
        // A command she writes then is still not started over the waiting card.
        val start = loop.substringAfter("private fun startCheckInAction(").substringBefore("_activeTaskSessionId.value = sessionId")
        assertTrue(start.contains("if (!fromHerStream && !isFreeForCheckIn()) {"))
        assertTrue(start.contains("return@withLock"))

        // A line being read out or an error card does not keep her from it; a task of his does.
        val free = loop.substringAfter("private fun isFreeForCheckIn(").substringBefore("@Volatile private var checkInAction")
        for (state in listOf("AgentState.Thinking", "AgentState.ExecutingPlan", "AgentState.PlanProposed", "AgentState.Listening")) {
            assertTrue(state, free.contains("state is $state"))
        }
        assertFalse(free.contains("AgentState.Speaking"))
        assertFalse(free.contains("AgentState.Error"))
        assertTrue(free.contains("!isWaitingForUserInput"))
    }

    @Test
    fun `her line to him is stored as a line of hers and is never spoken, and her thoughts never pass through the loop`() {
        val said = ownTime.substringAfter("if (moment.said.isNotBlank()) {").substringBefore("moment.unrun.forEach")
        assertTrue(said.contains("modelBadge = com.opendroid.ai.core.persona.PersonaPrompts.BADGE"))
        // Stamped with the time her moment began, so it never stands between a message of
        // his that came in while she wrote and her answer to it.
        assertTrue(said.contains("timestamp = nowMillis,"))
        assertTrue(java.io.File(main, "data/db/dao/ConversationDao.kt").readText().contains("WHERE sessionId = :sessionId ORDER BY timestamp ASC"))
        assertTrue(said.contains("conversationRepository.insertMessage(sessionId, message)"))
        assertTrue(said.contains("memoryManager.storeMessage(message, sessionId)"))
        assertTrue(ownTime.contains("return moment.said.takeIf { it.isNotBlank() }"))
        // Nothing here speaks, shows an error or changes what the chat says the loop is doing.
        for (never in listOf("speakLine(", "onSpeakCallback", "publishChatError(", "_agentState", "AgentState.Error")) {
            assertFalse(never, ownTime.contains(never))
        }
        // The loop is handed no thought: the word does not even occur in what it does with a moment.
        assertFalse(ownTime.substringAfter("{").replace(Regex("""(?m)^\s*//.*$"""), "").contains("thought", ignoreCase = true))
    }

    @Test
    fun `a command from her own time is run as one of hers under her rein, and kept with the reason when it is not`() {
        // Whether it is handed on is decided in one tested place.
        assertTrue(ownTime.contains("PersonaActionRows.notStartedInOwnTime("))
        // Her rein is asked once a plan is made, as for a reply: on every rein the command is handed on.
        assertFalse(ownTime.contains("rein = ownTimeConfig.personaRein,"))
        assertTrue(ownTime.contains("actionsEnabled = ownTimeConfig.personaActionsEnabled,"))
        assertTrue(loop.contains("rein = live.personaRein,"))
        assertTrue(ownTime.contains("val mayAct = context != null && notStarted == null"))
        assertTrue(ownTime.contains("if (command != null && context != null && mayAct) {"))
        // Held against what was on the phone when her prompt was built, as for a reply.
        assertTrue(ownTime.contains("outsideText = (shownAppLines + shownOutsideText).joinToString(\"\\n\")"))
        assertTrue(ownTime.contains("PersonaActions.isHerOwnWordsRow(it.modelBadge)"))
        // Not run: the row with her command and the row with the reason, for the command and for every other command line.
        assertTrue(ownTime.contains("} else if (command != null && notStarted != null) {"))
        assertEquals(2, Regex("""savePersonaCommandNotRun\(""").findAll(ownTime).count())
        assertTrue(ownTime.contains("savePersonaCommandNotRun(line.command, reason, sessionId)"))
        assertTrue(ownTime.contains("savePersonaCommandNotRun(command, notStarted, sessionId)"))

        val action = loop.substringAfter("private fun startCheckInAction(").substringBefore("private suspend fun runPersonaAction(")
        // Under the same lock as every task, and through the same door as any command of hers.
        assertTrue(action.contains("queryMutex.withLock {"))
        assertTrue(action.contains("runPersonaAction("))
        assertTrue(action.contains("screenshotAttached = false"))
        // A command from a moment of her own is one of her own time; a command from her stream says whether its beat was.
        assertTrue(action.contains("inOwnTime: Boolean = true,"))
        assertTrue(action.contains("inOwnTime = inOwnTime"))
        assertTrue(Regex("""startCheckInAction\(\s*command = command,\s*context = context,\s*sessionId = sessionId,\s*outsideText = """).containsMatchIn(ownTime))
        // Nothing here plans, approves or runs by itself.
        assertFalse(action.contains("executePlanLoop("))
        assertFalse(action.contains("proposePlan("))
        assertFalse(action.contains("planManager."))
    }

    @Test
    fun `the loop keeps what is known of her command lines, for the phone's line after hers in the notification`() {
        // Set from what the moment held, before a command starts.
        val note = ownTime.substringAfter("ownTimeCommandNote = when {").substringBefore("}")
        assertTrue(note.contains("command != null && mayAct -> com.opendroid.ai.core.persona.PersonaActionRows.CommandNote.HANDED_ON"))
        assertTrue(note.contains("command != null || moment.unrun.isNotEmpty() ->"))
        assertTrue(note.contains("com.opendroid.ai.core.persona.PersonaActionRows.CommandNote.NOT_RUN"))
        assertTrue(note.contains("else -> null"))
        assertTrue(ownTime.indexOf("ownTimeCommandNote = when {") in 0 until ownTime.indexOf("startCheckInAction("))
        // The task that runs the command says so when nothing came of it: something else had
        // started first, or no plan was made from it.
        val action = loop.substringAfter("private fun startCheckInAction(").substringBefore("private suspend fun runPersonaAction(")
        assertEquals(2, Regex("""ownTimeCommandNote = com\.opendroid\.ai\.core\.persona\.PersonaActionRows\.CommandNote\.NOT_RUN""").findAll(action).count())
        val busy = action.substringAfter("if (!fromHerStream && !isFreeForCheckIn()) {").substringBefore("return@withLock")
        assertTrue(busy.contains("CommandNote.NOT_RUN"))
        assertTrue(action.indexOf("val plansBefore = ownTimePlansSoFar()") in 0 until action.indexOf("runPersonaAction("))
        assertTrue(action.contains("val madeOne = if (inOwnTime) ownTimePlansSoFar() != plansBefore else"))
        assertTrue(action.contains("if (!madeOne) {"))
        // A plan made from a command of her own time is what that set is added to.
        val runner = loop.substringAfter("private suspend fun runPersonaAction(").substringBefore("private suspend fun savePersonaCommandRow(")
        assertTrue(runner.contains("if (inOwnTime) ownTimePlanIds.add(validated.planId)"))
        // What is handed out is the app's own fixed words, never anything of hers.
        assertTrue(loop.contains("fun ownTimeCommandMark(): String? = ownTimeCommandNote?.mark"))
        for (mark in PersonaActionRows.CommandNote.entries.map { it.mark }) {
            assertTrue(mark, mark.startsWith("The phone: ") && mark.endsWith("See the chat."))
            assertFalse(mark, mark.contains("$"))
        }
        // Every way a command of hers comes to nothing leaves a row that says why, which is what the mark points to.
        assertTrue(busy.contains("savePersonaCommandRow("))
        assertEquals(2, Regex("""savePersonaCommandNotRun\(""").findAll(ownTime).count())
    }

    @Test
    fun `nothing is read aloud while what she started in her own time runs by itself`() {
        val action = loop.substringAfter("private fun startCheckInAction(").substringBefore("private suspend fun runPersonaAction(")
        val on = action.indexOf("ownTimeActionRunning = true")
        val run = action.indexOf("runPersonaAction(")
        val off = action.indexOf("ownTimeActionRunning = false")
        assertTrue(on >= 0)
        assertTrue(run > on)
        assertTrue(off > run)
        // Switched off again whatever happens to the command.
        assertTrue(action.substring(run, off).contains("} finally {"))
        assertTrue(loop.contains("val quietForOwnTime: Boolean get() = ownTimeActionRunning"))
        // The plan made from it is remembered as one from her own time.
        val runner = loop.substringAfter("private suspend fun runPersonaAction(").substringBefore("private suspend fun savePersonaCommandRow(")
        assertTrue(runner.contains("if (inOwnTime) ownTimePlanIds.add(validated.planId)"))
        assertTrue(runner.contains("inOwnTime: Boolean = false"))

        val service = File(main, "core/service/OpenDroidService.kt").readText()
        // Every way the loop speaks is quiet then (the app's lines, her fixed lines, her own
        // words on her live voice), and the line counts as ended at once.
        assertTrue(service.contains("if (agentLoop.quietForOwnTime) speechEnded() else textToSpeechEngine.speak(text)"))
        assertTrue(service.contains("if (agentLoop.quietForOwnTime) speechEnded() else textToSpeechEngine.speak(text, personaVoice = true, since = since)"))
        assertTrue(service.contains("if (agentLoop.quietForOwnTime) speechEnded() else textToSpeechEngine.speakHers(text, since = since)"))
        assertEquals(3, Regex("""agentLoop\.quietForOwnTime""").findAll(service).count())
    }

    @Test
    fun `a plan from her own time that needs his yes is not announced aloud, and he is told only that there is one`() {
        val service = File(main, "core/service/OpenDroidService.kt").readText()
        val proposed = service.substringAfter("if (state is AgentState.PlanProposed && state.plan != promptedPlan) {")
            .substringBefore("textToSpeechEngine.speak(prompt, utteranceId = promptId)")
        val quiet = proposed.substringAfter("if (agentLoop.waitsForHisScreen(state.plan.planId) && unannounced.add(state.plan.planId)) {")
            .substringBefore("}")
        assertTrue(quiet.contains("approvalListenGate.disarm()"))
        assertTrue(quiet.contains("showOwnTimePlanNotification(applicationContext)"))
        assertTrue(quiet.contains("return@collectLatest"))
        // It stands before anything is armed or said.
        val before = proposed.substringBefore("if (agentLoop.waitsForHisScreen(")
        assertFalse(before.contains("pendingApprovalListen.arm("))
        assertFalse(before.contains("approvalListenGate.armFor("))
        assertFalse(before.contains("speak("))
        assertFalse(quiet.contains("speak("))
        assertTrue(loop.contains("fun isOwnTimePlan(planId: String): Boolean = ownTimePlanIds.contains(planId)"))
    }

    @Test
    fun `such a plan is read to him before a spoken answer to it is listened for`() {
        val service = File(main, "core/service/OpenDroidService.kt").readText()
        val quiet = service.substringAfter("if (agentLoop.waitsForHisScreen(state.plan.planId) && unannounced.add(state.plan.planId)) {")
            .substringBefore("}")
        assertTrue(quiet.contains("notYetAnnounced.add(state.plan.planId)"))
        // When he opens the microphone over it, the prompt is spoken first and the listen
        // for his answer opens only once the prompt has been heard to its end.
        val open = service.substringAfter("    private fun openMicrophoneForHim(", "").substringBefore("ListenFor.Request ->")
        assertTrue(open.isNotEmpty())
        val announced = open.indexOf("if (listenFor.planId in notYetAnnounced && state is AgentState.PlanProposed) {")
        assertTrue(announced >= 0)
        assertTrue(open.indexOf("announceApproval(state.plan, listenAfter = true)") in announced until open.indexOf("} else {", announced))
        val announce = service.substringAfter("private fun announceApproval(plan: Plan, listenAfter: Boolean) {").substringBefore("\n    }\n")
        assertTrue(announce.contains("notYetAnnounced.remove(plan.planId)"))
        assertTrue(announce.indexOf("approvalListenGate.armFor(promptId)") < announce.indexOf("textToSpeechEngine.speak(prompt, utteranceId = promptId)"))
    }

    // ── A reply of hers ──────────────────────────────────────────────────────────────

    private val reply = loop.substringAfter("private suspend fun executeSimpleQuery(").substringBefore("private suspend fun savePersonaCommandNotRun(")

    @Test
    fun `the lines she keeps to herself are taken out of a reply before anything else looks at it`() {
        val taken = reply.indexOf("val heard = if (personaOn) persona.withoutThoughts(wholeReply) else null")
        assertTrue(taken >= 0)
        assertTrue(reply.contains("val replyText = heard?.text ?: wholeReply"))
        // Everything that reads the finished reply reads it after that, from the text without them.
        for (reader in listOf(
            "PersonaActions.split(replyText)", "PersonaActionRows.unrunCommands(replyText)", "PersonaPrompts.cleanReply(ownAction.text)",
            "conversationRepository.insertMessage(sessionId, finalReplyMsg)", "memoryManager.storeMessage(finalReplyMsg, sessionId)",
            "liveSpeech.rest(finalReplyMsg.text)", "speakLine(toSay, hers = personaOn, since = speechSince)", "persona.onReply()"
        )) {
            assertTrue(reader, reply.indexOf(reader) > taken)
        }
        // While it streams, what is said early is read only through the view that never
        // says a line she keeps to herself or a command line (PersonaLiveSpeech).
        assertTrue(reply.contains("liveSpeech?.onStreamed(currentReplyText)"))
        assertEquals(1, Regex("""speakLine\(piece, hers = true, since = speechSince\)""").findAll(reply).count())
        // The reply with her thoughts still in it is named three times: where it is made,
        // where they are taken out, and as what is read when she is off.
        assertEquals(3, Regex("""\bwholeReply\b""").findAll(reply).count())
        // While it streams, the bubble is built from the view that hides them.
        assertTrue(reply.contains("com.opendroid.ai.core.persona.PersonaActionRows.shownSoFar(currentReplyText)"))
        // A reply that was stopped or failed keeps what she had marked by then, and still shows none of it.
        val stopped = reply.substringAfter("} catch (streamError: CancellationException) {").substringBefore("throw streamError")
        assertTrue(stopped.contains("if (personaOn) withContext(NonCancellable) { persona.withoutThoughts(currentReplyText) }"))
        val failed = reply.substringAfter("} catch (streamError: LLMException) {").substringBefore("publishChatError(")
        assertTrue(failed.contains("if (personaOn) persona.withoutThoughts(currentReplyText)"))
        // So does a reply that was cut for his words while her stream waited for her turn (HerTurn.Cut).
        val cut = reply.substringAfter("} catch (cut: com.opendroid.ai.core.persona.HerTurn.Cut) {").substringBefore("} catch (streamError: CancellationException) {")
        assertTrue(cut.contains("if (personaOn) persona.withoutThoughts(currentReplyText)"))
        // With her off nothing is taken out of anything.
        assertEquals(4, Regex("""persona\.withoutThoughts\(""").findAll(loop).count())
        assertEquals(4, Regex("""if \(personaOn\) (withContext\(NonCancellable\) \{ )?persona\.withoutThoughts\(""").findAll(loop).count())
    }

    @Test
    fun `once speech is stopped during her reply, nothing more of it is said`() {
        // The speech generation is read once, as the reply begins, before anything is said early.
        val since = reply.indexOf("val speechSince = if (personaOn) speechGenerationCallback?.invoke() else null")
        assertTrue(since >= 0)
        assertTrue(since < reply.indexOf("PersonaLiveSpeech { piece ->"))
        // An early sentence after a stop (he talks over her, Stop, the wake phrase, a new
        // message) is neither said nor shown as being said, and neither is the rest.
        val early = reply.substringAfter("PersonaLiveSpeech { piece ->").substringBefore("} else {")
        val check = early.indexOf("if (!speechStoppedSince(speechSince)) {")
        assertTrue(check >= 0)
        assertTrue(check < early.indexOf("AgentState.Speaking(piece, hers = true)"))
        assertTrue(reply.contains("if (!toSay.isNullOrBlank() && !speechStoppedSince(speechSince)) {"))
        // Both go to the speech queue with it, which drops a line of a generation a stop has passed.
        val service = File(main, "core/service/OpenDroidService.kt").readText()
        assertTrue(service.contains("agentLoop.speechGenerationCallback = { textToSpeechEngine.speechGeneration() }"))
    }

    @Test
    fun `a reply that is only thoughts is her choosing not to answer, with no row, no error and no canned line`() {
        val only = reply.substringAfter("if (personaOn && !onlyCommand && com.opendroid.ai.core.persona.PersonaPrompts.letsItPass(saidText) &&")
            .substringBefore("\n            }\n")
        assertTrue(only.contains("if (inserted) conversationRepository.deleteMessage(replyId)"))
        assertTrue(only.contains("_chatError.value = null"))
        assertTrue(only.contains("_agentState.value = AgentState.Idle"))
        assertTrue(only.contains("return"))
        for (never in listOf("publishChatError(", "insertMessage(", "speakLine(", "phrasebook", "storeMessage(")) {
            assertFalse(never, only.contains(never))
        }
        // It stands before the branch that reports a reply in which nothing came, and no error card follows a reply of hers
        // that is nothing, only "hush" or a full stop: only a length cut with nothing said to him is the service's limit.
        assertTrue(
            reply.indexOf("PersonaPrompts.letsItPass(saidText)") < reply.indexOf("if (!onlyCommand && saidText.isBlank()) {")
        )
        assertTrue(only.contains("(heard?.keptThoughts == true || !replyOutcome.cutOff)"))
        val nothingCame = reply.substringAfter("if (!onlyCommand && saidText.isBlank()) {").substringBefore("return null")
        assertTrue(nothingCame.contains("if (personaOn) {\n                            com.opendroid.ai.core.llm.error.LLMErrorMapper.replyLimitReached("))
        // He wrote and she was awake for it: her next moment is set from here in both cases, and a
        // << sleep: line among her thoughts puts her to sleep, unless the reply ran into its limit.
        val call = "persona.ownTimeAfterReply(sleep = heard?.sleep?.takeUnless { replyOutcome.cutOff })"
        assertEquals(1, Regex(Regex.escape(call)).findAll(reply).count())
        // Asleep, a reply of only thoughts is her awake; nothing, or only hush, lets her sleep on.
        assertTrue(only.contains("persona.ownTimeAfterReply(sleep = heard?.sleep?.takeUnless { replyOutcome.cutOff }, wrote = heard?.keptThoughts == true)"))
        assertEquals(0, Regex("""persona\.ownTimeAfterReply\(\)""").findAll(loop).count())
        // Never from a reply that was stopped or failed: both leave before either call.
        val stopped = reply.substringAfter("} catch (streamError: CancellationException) {").substringBefore("throw streamError")
        val failed = reply.substringAfter("} catch (streamError: LLMException) {").substringBefore("return null\n")
        assertFalse(stopped.contains("ownTimeAfterReply"))
        assertFalse(failed.contains("ownTimeAfterReply"))
        // Nor from one that was cut for his words: her stream has them, and answers him there.
        val cut = reply.substringAfter("} catch (cut: com.opendroid.ai.core.persona.HerTurn.Cut) {").substringBefore("return null\n")
        assertFalse(cut.contains("ownTimeAfterReply"))
    }

    @Test
    fun `an unlock is passed on by its time alone, and can only bring her next moment forward`() {
        val a11y = File(main, "accessibility/OpenDroidAccessibilityService.kt").readText()
        val present = a11y.substringAfter("Intent.ACTION_USER_PRESENT -> {").substringBefore("Intent.ACTION_SCREEN_ON ->")
        assertTrue(present.contains("agentLoop.personaPhoneUnlocked()"))
        // Of the chat only when he last wrote is read, by its time: no text of it, and nothing is made.
        val unlocked = loop.substringAfter("suspend fun personaPhoneUnlocked(").substringBefore("private fun isFreeForCheckIn(")
        assertTrue(unlocked.contains("conversationRepository.currentSessionId.first() ?: return"))
        assertTrue(unlocked.contains(".lastOrNull { it.sender == ChatMessage.Sender.USER }?.timestamp"))
        assertFalse(unlocked.contains(".text"))
        assertFalse(unlocked.contains("ensureCurrentSessionId"))
        assertTrue(unlocked.contains("persona.ownTimeOnUnlock(heLastWroteAt, nowMillis)"))
        // Her engine asks no model for it and leaves a moment that is being had alone.
        val onUnlock = engine.substringAfter("suspend fun ownTimeOnUnlock(").substringBefore("data class OwnMoment(")
        assertTrue(onUnlock.contains("if (!ownTimeIsOn(config) || inOwnMoment.get()) return"))
        assertTrue(onUnlock.contains("PersonaOwnTime.broughtForward(state, nowMillis, heLastWroteAt, bounds) ?: return"))
        assertTrue(onUnlock.contains("ownTimeLock.withLock {"))
        for (never in listOf("complete(", "answeredWhole(", "thoughts.", "memory.notes(")) {
            assertFalse(never, onUnlock.contains(never))
        }
    }
}
