package com.opendroid.ai.core.persona

import com.opendroid.ai.core.llm.buildPlanningRequest
import com.opendroid.ai.core.llm.prompts.PlanningPrompts
import com.opendroid.ai.core.llm.prompts.ReEvalPrompts
import com.opendroid.ai.core.llm.prompts.SystemPrompts
import com.opendroid.ai.data.models.ChatMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * What still stands between the persona and the rest of the app, now that she may start
 * anything the planner can do.
 *
 * Her text is assembled in one package and goes only into her own requests: the chat
 * reply, her notebook, a moment of her own and the line she says about a result. The stock
 * prompts that decide a device action or write for someone else never carry her card,
 * her notes or her voice. What reaches the planner from her is one plain command, taken
 * off the end of a reply and handed over the way one of the owner's is, and the package
 * itself cannot run anything. These tests fail if that stops being true.
 */
class PersonaWallTest {

    private val mainSources = File("src/main/java/com/opendroid/ai")

    private fun relative(file: File) = file.relativeTo(mainSources).path.replace('\\', '/')

    private fun kotlinSources() = mainSources.walkTopDown().filter { it.isFile && it.extension == "kt" }

    @Test
    fun `only the chat loop, the voice service, the alarm, the memory filters, the card editor, the presence model, her picture action and the phone's record touch the persona package`() {
        val allowed = setOf(
            "core/agent/AgentLoop.kt", // her chat prompt, her fixed lines, her command and her rein
            "core/agent/PlanWordsPass.kt", // the words a plan sends that are not his own are asked of her, and the rows say so
            "core/agent/StreamDoor.kt", // the loop's side of her stream: his talk row's badge, and why a command of hers was not run
            "core/service/OpenDroidService.kt", // wake reply, her own time, the approval prompt and her name on the notification
            "di/OwnTimeModule.kt", // hands her the alarm that wakes the phone for her next moment
            "di/HerPresenceModule.kt", // tells the social writers whether she is on, so they write nothing while she is
            "data/repository/MemoryRepository.kt", // leaves her notes OUT of every by-type read
            "data/db/dao/MemoryDao.kt", // leaves her notes OUT of the wipe of a memory category
            "core/memory/MemoryManager.kt", // leaves her notes OUT of memory search
            "ui/viewmodel/PersonaViewModel.kt", // the owner reads her card (read-only) and the counts of her days in the Mind tab
            "ui/viewmodel/PersonaPicturesViewModel.kt", // the owner keeps her pictures, beside the card editor
            "ui/viewmodel/PersonaPresenceViewModel.kt", // tells the screens whether she is the one who talks, and shows a picture she made
            "actions/PersonaPictureActions.kt", // the phone action by which she makes a picture of herself
            "core/life/OutingStep.kt", // a step of an outing of hers is read by the marks of her moments
            "core/life/OutgoingGuard.kt", // keeps his name and what her notes say about him off the net, by her pictures' rules
            "core/life/Wonders.kt", // her own questions, shown with the ages her prompt gives lines
            "core/life/OutingHost.kt", // runs her outings: a step is one call of hers through her engine, and she comes back to it
            "core/life/eyes/HerEyes.kt", // her eyes go on the Venice key her pictures use, and a describer's refusal is read by her pictures' rules
            "core/life/eyes/HerSight.kt", // a picture goes to her own model where it sees: her route, and the age check on it first
            "core/life/eyes/SightProbe.kt", // the probe of whether her own model sees goes on her route
            "core/life/eyes/HisLook.kt", // a look he asks for is something of her own life: off with her own time
            "ui/screens/HerSensesCard.kt", // the one tap that moves her brain to a model that sees, and back
            "ui/viewmodel/SensesViewModel.kt", // the same tap, saved, and the probes
            "ui/viewmodel/PictureModelsViewModel.kt", // "Try picture models": test pictures of her, age-checked, and his choice of model
            "ui/screens/PictureModelsScreen.kt", // the same, side by side with their prices
            "ui/viewmodel/ReferenceSheetsViewModel.kt", // "Make her reference sheets": sheets from her originals and masters, age-checked, his approval
            "ui/screens/ReferenceSheetsScreen.kt", // the same, each sheet with Approve and Throw away
            "ui/viewmodel/BrainTrialViewModel.kt", // "Try her brain": her real reply prompt to the models he picks, and his choice of one
            "ui/screens/BrainTrialScreen.kt", // the same, her replies side by side with time and price
            "ui/viewmodel/BrainMeasureViewModel.kt", // "Measure her brain": her speed, cache, ears and listening, in numbers only, on his tap
            "ui/screens/BrainMeasureScreen.kt", // the same, the numbers as they come
            "core/life/OwnLedger.kt", // a picture of hers made in her own time is priced by its image model
            "core/record/RecordForHer.kt", // hands her the record of what the phone did as finished lines, through her one door to it
            "di/PhoneRecordModule.kt", // binds that door to the record, so her engine never holds the record itself
            "core/llm/providers/CustomOpenAIProvider.kt", // reads the host's rate-limit headers for her governor, as Measure her brain reads them
            // Her mind as one stream of beats (CONTINUOUS_PLAN Phase 1) builds on her engine:
            "core/mind/AndroidMindBody.kt", // whether her ears are open follows her own life, as her engine says
            "core/mind/BeatParse.kt", // her beat's lines are read by the marks of her moments and her one command
            "core/mind/BeatPrompt.kt", // names her engine's prompt, which her stream's stable start is
            "core/mind/EngineMindSelf.kt", // her prompt, her stores, her sleep and her lines in the chat, through her engine
            "core/mind/Governor.kt", // prices a beat by her brain's catalog
            "core/mind/HerMind.kt", // her next: line is read as a moment's is
            "core/mind/HerMindFactory.kt", // whether her own time and her own life are on, as her engine says
            "core/mind/MindLink.kt", // her beat goes through the one gate every prompt of hers passes
            "core/mind/MindParts.kt", // what she keeps of a beat is a moment's reading, and her sleep: line a sleep's
            "core/mind/Tempo.kt", // her next: line, read as a moment's is, becomes her standing gap (the old own-time plan, in her tempo)
            "core/agent/FixedLines.kt", // the phone's own approval line names a command of hers by her name, and nothing more of her
            "ui/screens/ChatScreen.kt", // the phone's own rows are labelled as the phone's by the badges they are kept under
            "core/life/phone/PhoneOuting.kt", // 1.0.19: what happens on the phone is appraised by her affect model, the type only (Mind.happened)
            "core/life/inner/HerSelf.kt", // 1.0.23: her one self-model gives the preamble of every route in her own voice
            "core/life/inner/InnerLife.kt", // 1.0.21: her inner life reads how she feels (AffectModel) and tells her small feelings back as appraisals
            "core/life/inner/Interoception.kt", // 1.0.21: what the phone's body is to her, as appraisals for her affect model
            "core/life/inner/Traits.kt", // 1.0.21: her disposition weighs the appraisals her affect model takes in
            "core/life/inner/Money.kt", // 1.0.22: her purse, as appraisals for her affect model
            "core/mind/StreamChanges.kt" // a feel line of hers written outside her stream is told with its age, as her notes say theirs
        )
        val users = kotlinSources()
            .filterNot { relative(it).startsWith("core/persona/") }
            .filter { it.readText().contains("core.persona.") }
            .map { relative(it) }
            .toSet()

        assertEquals(allowed, users)
    }

    @Test
    fun `the screens ask one place whether she talks, and none of them reads the switch alone`() {
        // The switch says nothing about whether a card exists. A screen that went by it
        // would show her name over the stock assistant in a build without a card.
        val screens = kotlinSources().filter { relative(it).startsWith("ui/screens/") }.toList()
        assertTrue(screens.size > 10)
        val bySwitch = screens.filter { it.readText().contains("personaEnabled") }.map { relative(it) }
        // The settings card shows and sets the switch itself; that is all it uses it for.
        assertEquals(listOf("ui/screens/PersonaSettingsCards.kt"), bySwitch)
        val settings = File(mainSources, "ui/screens/PersonaSettingsCards.kt").readText()
        assertEquals(1, Regex("personaEnabled").findAll(settings).count())
        assertTrue(settings.contains("checked = config.personaEnabled"))

        // The one answer is the engine's, and the presence model only passes it on.
        val presence = File(mainSources, "ui/viewmodel/PersonaPresenceViewModel.kt").readText()
        assertTrue(presence.contains("persona.active"))
        assertFalse(presence.contains("personaEnabled"))
        val engine = File(mainSources, "core/persona/PersonaEngine.kt").readText()
        assertTrue(engine.contains("fun isActive(config: LLMConfig): Boolean = config.personaEnabled && store.card().isNotBlank()"))
        assertTrue(engine.contains("combine(settingsRepository.llmConfig, store.changes) { config, _ -> isActive(config) }"))
        for (screen in listOf("ui/screens/ChatScreen.kt", "ui/screens/OnboardingScreen.kt", "ui/screens/PersonaSettingsCards.kt")) {
            assertTrue(screen, File(mainSources, screen).readText().contains("presence.active.collectAsState()"))
        }
    }

    @Test
    fun `her notebook pass is written by her, on her card, and is due from what is stored`() {
        val engine = File(mainSources, "core/persona/PersonaEngine.kt").readText()
        val reflect = engine.substringAfter("internal suspend fun reflect(").substringBefore("class Heard(")
        assertTrue(reflect.contains("reflectionRequest(store.card(), ownerName(), notebook.text, dialogue, notesAboutHimHeldBack = heldBack,"))
        // On a route a host could read, every note that can be about him is left off the
        // page, and what she writes is held against that same test and against the notes
        // that were on the page she was given: a note that was not on it is never
        // replaced by this pass.
        assertTrue(reflect.contains("val unseen = notesLeftOut(heldBack, ownerName())"))
        assertTrue(reflect.contains("leaveOut = unseen,"))
        // A note that would change a fixed point of hers is kept as a thought first; the rest are placed as before.
        assertTrue(reflect.contains("val notes = withoutFixedPoints(written.notes, now)"))
        assertTrue(reflect.contains("PersonaNotes.besideUnseen(notes, memory.notes(), unseen, shownKeys = notebook.shownKeys)"))
        assertTrue(engine.contains("if (heldBack) PersonaNotes.aboutHim(ownerName) else null"))
        assertTrue(engine.contains("systemPrompt = PersonaPrompts.reflectionSystemPrompt(card, ownerName),"))
        assertFalse(engine.contains("systemPrompt = PersonaPrompts.REFLECTION_SYSTEM_PROMPT"))
        // Her feel lines are taken off before her notes are read: they are not notes, and not lines the notebook could not take.
        assertTrue(reflect.contains("PersonaNotes.read(PersonaMood.withoutFeelings(response.content, cutOff = cutOff), limit = PersonaNotes.LINES_PER_PASS)"))
        assertTrue(reflect.contains("val mood = PersonaMood.read(response.content, PersonaMood.PASS_LINES, cutOff)"))
        assertTrue(reflect.contains("PersonaNotes.withoutBrokenLine(it, mood.rest)"))
        // A line she meant as a note and that was not taken is kept for her next pass to be told.
        // Such a line can say as much about him as a note: where notes are left off the page, only
        // the lines that test lets through are repeated, and the rest wait for a pass that may read them.
        val repeated = reflect.indexOf("val repeated = PersonaNotes.quotable(notTaken, unseen)")
        assertTrue(repeated >= 0)
        assertTrue(repeated < reflect.indexOf("chatProvider(config).complete("))
        assertTrue(reflect.contains("val waiting = notTaken - repeated.toSet()"))
        assertTrue(reflect.contains("notTaken = repeated,"))
        // How she feels and her marks go with it, held back the way the page is.
        assertTrue(reflect.contains("notTakenHeldBack = waiting.size, feelings = feelings, marks = marks),"))
        assertTrue(reflect.contains("PersonaMood.pageLines(memory.mood(), now, leaveOut = if (heldBack) PersonaMood.aboutHim(ownerName()) else null)"))
        assertTrue(reflect.contains("PersonaSleepPass.howBlock(memory.how(), memory.notes().filter { it.storageKey in notebook.shownKeys })"))
        assertEquals(1, Regex("""memory\.notTaken\(\)""").findAll(reflect).count())
        assertTrue(reflect.contains("memory.recordNotTaken(written.notTaken + waiting)"))

        val onReply = engine.substringAfter("fun onReply(").substringBefore("internal suspend fun reflect(")
        // No count that dies with the process and no window of rows: what is unread is read
        // from the store, and the time is written only after a pass that was made, as the
        // time of the newest row that pass was given.
        assertFalse(engine.contains("AtomicInteger"))
        assertTrue(onReply.contains("val unread = unreadRows(memory.lastReflectionAt())"))
        // Due by what is stored, or asked for by her sleep over whatever is unread.
        assertTrue(onReply.contains("if (PersonaNotebookTalk.isDue(unread, starvedPasses) || (catchUp && unread.isNotEmpty())) {"))
        assertTrue(onReply.contains("val page = PersonaNotebookTalk.page(unread)"))
        assertTrue(onReply.indexOf("if (reflect(page)) {") in 0 until onReply.indexOf("memory.recordReflection(page.readUpTo)"))
        assertEquals(1, Regex("""recordReflection\(""").findAll(engine).count())
        // The chat loop hands over no rows of its own choosing any more.
        assertTrue(loopSource().contains("persona.onReply()"))
        assertFalse(loopSource().contains("persona.onReply {"))
    }

    @Test
    fun `a command of hers is held against what she noted of his screen wherever it is started from`() {
        // Both a reply and an unprompted line end here, so the one place covers both.
        val action = runPersonaActionSource()
        val added = action.indexOf("val outsideText = persona.withWhatSheSaw(outsideText, command)")
        assertTrue(added >= 0)
        assertTrue(added < action.indexOf("PersonaActions.wordsMayBeSomeoneElses("))
        assertTrue(added < action.indexOf("PersonaActions.decideStart("))
        // Only what points an action at somebody is compared with those notes, never their plain words:
        // a note is added to the outside text only where the command repeats such a thing from it.
        val engine = File(mainSources, "core/persona/PersonaEngine.kt").readText()
        val saw = engine.substringAfter("suspend fun withWhatSheSaw(").substringBefore("fun libraryCues(")
        assertTrue(saw.contains("memory.notes().filter { it.isSeen && repeatsFromNote(command, it.text) }"))
        assertTrue(engine.contains("PersonaActions.planCarriesOutsideText(command = \"\", planWords = listOf(command), outsideText = noted)"))
    }

    @Test
    fun `the block about him in her prompt is built from her route's own pieces, not from the stock text`() {
        val engine = File(mainSources, "core/persona/PersonaEngine.kt").readText()
        val prompt = engine.substringAfter("suspend fun chatSystemPrompt(").substringBefore("fun onReply(")
        assertTrue(prompt.contains("val heldBack = config.holdsBackDetails(route)"))
        assertTrue(prompt.contains("relevantContext = aboutHimBlock(memoryManager.contextPieces(lean = heldBack), relevantContext)"))
        // The stock text is not passed through to her prompt any more.
        assertFalse(prompt.contains("relevantContext = relevantContext,"))
    }

    @Test
    fun `prompt builders for plans, re-evaluation, auto-replies and social text never mention her`() {
        val decisionSources = kotlinSources().filter { file ->
            val path = relative(file)
            path.startsWith("core/llm/") || path.startsWith("social/") ||
                path in setOf(
                    "core/agent/AutoReplyGenerator.kt",
                    "core/agent/AutoReplyEngine.kt",
                    "core/agent/ReEvaluationEngine.kt",
                    "core/agent/IntentClassifier.kt",
                    "core/agent/VisionEngine.kt",
                    "core/agent/PlanApprovalSummary.kt",
                    "core/agent/PlanWords.kt"
                )
        }.toList()
        assertTrue("expected to scan prompt sources", decisionSources.size > 20)

        val offenders = decisionSources.filter { file ->
            val text = file.readText()
            text.contains("PersonaPrompts") || text.contains("PersonaEngine") ||
                text.contains("PersonaPhrasebook") || text.contains("Yume")
        }.map { relative(it) }

        assertEquals(emptyList<String>(), offenders)
    }

    @Test
    fun `the stock prompt builders carry no persona marker`() {
        val user = ChatMessage(id = "1", text = "text sam i am late", sender = ChatMessage.Sender.USER)
        val cloud = buildPlanningRequest(user, "likes tea", isOnDevice = false, temperature = 0.1f, maxTokens = 1500)
        val onDevice = buildPlanningRequest(user, "likes tea", isOnDevice = true, temperature = 0.1f, maxTokens = 512)
        val main = SystemPrompts.buildMainPrompt(emptyList(), "likes tea", "now", "Battery 80")
        // The same builders as the planner is given them for a command of hers.
        val cloudTool = buildPlanningRequest(
            user, "likes tea", isOnDevice = false, temperature = 0.1f, maxTokens = 1500, asTool = true
        )
        val onDeviceTool = buildPlanningRequest(
            user, "likes tea", isOnDevice = true, temperature = 0.1f, maxTokens = 512, asTool = true
        )
        val mainTool = SystemPrompts.buildMainPrompt(emptyList(), "likes tea", "now", "Battery 80", asTool = true)
        val prompts = listOf(
            cloudTool.systemPrompt, onDeviceTool.systemPrompt, mainTool,
            cloud.systemPrompt, onDevice.systemPrompt, main, ReEvalPrompts.RE_EVAL_SYSTEM_PROMPT,
            PlanningPrompts.MERGE_SYSTEM_PROMPT, PlanningPrompts.CRITIC_SYSTEM_PROMPT
            // The auto-reply prompts are gone: this build has no auto-reply.
        )
        for (prompt in prompts) {
            assertFalse(prompt.take(80), prompt.contains(PersonaPrompts.APP_FACTS_HEADING))
            assertFalse(prompt.take(80), prompt.contains("Yume"))
            assertFalse(prompt.take(80), prompt.contains(PersonaPrompts.OWNER_PLACEHOLDER))
        }
    }

    @Test
    fun `a command of hers reaches the planner as the same words from him would, with the planner told it is a tool`() {
        // The split hands over the bare command: no marker, no card, nothing of her reply.
        val command = PersonaActions.split("fine. telling her\n>> text nene: where are you").command!!
        assertEquals("text nene: where are you", command)

        val hers = buildPlanningRequest(
            ChatMessage(id = "1", text = command, sender = ChatMessage.Sender.USER),
            "likes tea", isOnDevice = false, temperature = 0.1f, maxTokens = 1500, asTool = true
        )
        val his = buildPlanningRequest(
            ChatMessage(id = "2", text = "text nene: where are you", sender = ChatMessage.Sender.USER),
            "likes tea", isOnDevice = false, temperature = 0.1f, maxTokens = 1500
        )
        // The instruction is the same message, word for word.
        assertEquals(his.messages.single().text, hers.messages.single().text)
        assertFalse(hers.systemPrompt.contains(PersonaActions.MARKER))
        assertFalse(hers.messages.single().text.contains(PersonaActions.MARKER))

        // His prompt is the stock one, untouched. Hers differs in the planner's identity
        // and one rule about text a person reads, and in nothing else.
        assertEquals(
            PlanningPrompts.PLANNING_SYSTEM_PROMPT + "\n\nContext about user and device:\nlikes tea",
            his.systemPrompt
        )
        assertFalse(his.systemPrompt.contains(SystemPrompts.TOOL_IDENTITY))
        assertEquals(
            his.systemPrompt.replace(
                PlanningPrompts.PLANNING_IDENTITY,
                SystemPrompts.TOOL_IDENTITY + "\n" + SystemPrompts.TOOL_VERBATIM_RULE
            ),
            hers.systemPrompt
        )
        // The tool lines are the planning prompt's own words. Nothing of hers is in them.
        for (line in listOf(SystemPrompts.TOOL_IDENTITY, SystemPrompts.TOOL_VERBATIM_RULE)) {
            assertFalse(line, line.contains("Yume", ignoreCase = true))
            assertFalse(line, line.contains("persona", ignoreCase = true))
        }
    }

    @Test
    fun `only a plan of hers is planned as a tool, and it never goes through the critic and the merger`() {
        val action = runPersonaActionSource()
        assertTrue(action.contains("asTool = true"))
        for (stock in listOf("CRITIC_SYSTEM_PROMPT", "MERGE_SYSTEM_PROMPT", "multiAgentModeEnabled", "mergePrompt")) {
            assertFalse(stock, action.contains(stock))
        }
        // One planning call, and no other model call, for a command of hers.
        assertEquals(1, Regex("""provider\.complete\(""").findAll(action).count())

        // His own commands are planned exactly as before: the stock identity, critic and merger where he turned them on.
        val his = loopSource().substringAfter("private suspend fun generatePlan(").substringBefore("suspend fun personaOwnTime(")
        assertFalse(his.contains("asTool"))
        assertTrue(his.contains("PlanningPrompts.CRITIC_SYSTEM_PROMPT"))
        assertTrue(his.contains("PlanningPrompts.MERGE_SYSTEM_PROMPT"))
        // Nowhere else in the loop is a planning request built as a tool.
        assertEquals(1, Regex("""asTool = true""").findAll(loopSource()).count())
    }

    @Test
    fun `the persona package only decides about text and cannot run anything itself`() {
        // She may ask for anything, but asking is a line of text. Planning, approval and
        // running stay with the loop that runs the owner's commands, which this package
        // cannot reach.
        val persona = kotlinSources().filter { relative(it).startsWith("core/persona/") }.toList()
        assertTrue(persona.isNotEmpty())
        // The bare names, wherever they appear: an import, a fully qualified use or a comment.
        val reachesActions = persona.filter { file ->
            val text = file.readText()
            listOf("ActionDispatcher", "PlanManager", "processQuery", "AgentLoop", "ActionSequenceExecutor", "ChatAgent")
                .any { text.contains(it) }
        }.map { relative(it) }

        assertEquals(emptyList<String>(), reachesActions)
    }

    @Test
    fun `the persona package never sees a plan, so it cannot describe one`() {
        // The approval prompt and the trace of a plan she ran are worded around facts the
        // app reads off the steps. Her package is handed those facts as finished text.
        val persona = kotlinSources().filter { relative(it).startsWith("core/persona/") }.toList()
        val seesPlans = persona.filter { file ->
            val text = file.readText()
            listOf("data.models.Plan", "PlanStep", "PlanApprovalSummary", "ActionResult").any { text.contains(it) }
        }.map { relative(it) }

        assertEquals(emptyList<String>(), seesPlans)
    }

    @Test
    fun `the facts of the approval prompt come from the steps, and only the service puts her words around them`() {
        val service = File(mainSources, "core/service/OpenDroidService.kt").readText()
        val call = service.substringAfter("fixedLines.approvalPrompt(").substringBefore("textToSpeechEngine.speak(")
        assertTrue(call.contains("stepCount = PlanApprovalSummary.stepCount(plan)"))
        assertTrue(call.contains("stepLines = PlanApprovalSummary.stepLines(plan)"))
        assertTrue(call.contains("herPlan = agentLoop.isPersonaPlan(plan.planId)"))
        // A plan of hers that is shown because of its words says so, in the phone's words.
        assertTrue(call.contains("wordsFromOutside = agentLoop.isBorrowedPersonaPlan(plan.planId)"))
        // Spoken through the plain path: the step lines are the app's text, not hers to respell.
        val spoken = service.substringAfter(call).substringBefore("\n")
        assertTrue(spoken, spoken.contains("textToSpeechEngine.speak(prompt, utteranceId = promptId)"))
        assertFalse(spoken, spoken.contains("personaVoice"))
    }

    @Test
    fun `what came of a plan is the phone's own row in the phone's voice, and nothing asks her for a line about it`() {
        val loop = File(mainSources, "core/agent/AgentLoop.kt").readText()
        val summary = loop.substringAfter("private suspend fun speakAndSaveSummary(")
            .substringBefore("private suspend fun speakAndSaveMessage(")
        assertTrue(summary.contains("speakAndSaveMessage(\n            summaryText, sessionId, exactBadge,"))
        // No call of her model, no row under her name, nothing in her voice, on either path.
        for (never in listOf("reportResult(", "resultLine(", "resultBadge(", "hers = true", "persona.onReply", "runPersonaAction", "PersonaActions.split")) {
            assertFalse(never, summary.contains(never))
        }
        val engine = File(mainSources, "core/persona/PersonaEngine.kt").readText()
        assertFalse(engine.contains("resultLineFrom("))
        // His switch for it is gone with it.
        assertFalse(File(mainSources, "ui/screens/PersonaSettingsCards.kt").readText().contains("She tells me what came of it"))
    }

    @Test
    fun `the words every plan sends are his or hers before it is shown or run, and again after every rewrite`() {
        val loop = loopSource()
        // His command: after validation, before the card or his own setting.
        val his = loop.substringAfter("private suspend fun generatePlan(").substringBefore("suspend fun personaOwnTime(")
        val started = his.indexOf("planManager.startNewPlan(plan, context, PlanStatus.PROPOSED)")
        val words = his.indexOf("val validated = withOwnWords(")
        assertTrue(started >= 0)
        assertTrue(words > started)
        assertTrue(words < his.indexOf("AutoApprovalPolicy.shouldAutoApprove("))
        assertTrue(words < his.indexOf("proposePlan(validated, sessionId)"))
        assertTrue(his.contains("com.opendroid.ai.core.persona.HerWords.From.HIM"))
        // His words are what the plan is held against; a message of his that held a secret is not shown to her.
        assertTrue(his.contains("words = userMsg.text,"))
        assertTrue(his.contains("if (PlanRecord.takesASecret(proposed)) com.opendroid.ai.core.persona.PersonaPrompts.SECRET_MARKER else userMsg.text"))
        // Her command: before her rein or his setting decides anything.
        val hers = runPersonaActionSource()
        val herWords = hers.indexOf("val validated = withOwnWords(")
        assertTrue(herWords > hers.indexOf("planManager.startNewPlan(plan, context, PlanStatus.PROPOSED)"))
        assertTrue(herWords < hers.indexOf("PersonaActions.decideStart("))
        assertTrue(herWords < hers.indexOf("personaPlanIds.add(validated.planId)"))
        assertTrue(hers.contains("PlanWordsPass.Origin(com.opendroid.ai.core.persona.HerWords.From.HER, command)"))
        // A rewrite while the plan runs: before the gate judges it.
        val parked = loop.substringAfter("private suspend fun parkedForApproval(").substringBefore("private suspend fun recordPersonaReinChange(")
        val after = parked.indexOf("val rewrite = withOwnWordsAfter(merged, context, sessionId) ?: return true")
        assertTrue(after >= 0)
        assertTrue(after < parked.indexOf("PlanModification.requiresApproval("))
        // Only with her on, and only her model writes: the pass is handed nothing else to write with.
        val pass = loop.substringAfter("private suspend fun withOwnWords(").substringBefore("private suspend fun saveWordsRow(")
        assertTrue(pass.contains("if (!persona.isActive(config)) return plan"))
        assertTrue(pass.contains("if (!persona.isActive(config)) return merged"))
        assertEquals(2, Regex("""write = \{ ask -> persona\.writeWords\(config, ask\) \}""").findAll(pass).count())
        assertFalse(pass.contains("provider.complete("))
        // What she is told is built from what was asked and where it goes, never from the step's texts.
        val askFor = File(mainSources, "core/agent/PlanWordsPass.kt").readText()
            .substringAfter("private fun askFor(").substringBefore("private const val ASKED_WHEN_IT_RUNS")
        assertTrue(askFor.contains("asked = origin.shown"))
        assertFalse(askFor.contains("texts"))
        assertFalse(askFor.contains("params"))
        // She writes only the parts that are not his or hers; the rest stay as they were.
        assertTrue(askFor.contains("fields = words.notTheirs,"))
        // His name is held to every text, at the start and after a rewrite.
        assertEquals(2, Regex("""names = listOf\(persona\.ownerName\(\)\)""").findAll(pass).count())
        // A plan left with nothing but talk is withdrawn like one with nothing left.
        assertTrue(pass.contains("val nothingLeft = stored.steps.isEmpty() || isTalkOnlyPlan(stored)"))
        // Shortcuts carry his own words and are left as they are.
        val alias = loop.substringAfter("private suspend fun executeAliasDirect(").substringBefore("override fun dismissChatError()")
        assertFalse(alias.contains("withOwnWords("))
    }

    @Test
    fun `while she is on, a macro's saved words are on his card and go out only once he has seen them`() {
        val loop = loopSource()
        // The card lists them: the loop reads his macros when it puts a plan to him.
        val propose = loop.substringAfter("private suspend fun proposePlan(").substringBefore("private suspend fun savedMacrosOf(")
        assertTrue(propose.contains("val saved = savedMacrosOf(plan.steps, asShown)"))
        assertTrue(propose.contains("PlanApprovalSummary.outgoingTexts(plan, saved, postsAsWritten = persona.isActive())"))
        assertTrue(propose.contains("AgentState.PlanProposed(plan, outgoing, onCardOnly)"))
        // What each macro was when the card was shown is what his yes lets run (MacroApprovals).
        assertTrue(propose.contains("macroApprovals.shown(plan.planId, asShown)"))
        val screen = File(mainSources, "ui/screens/ChatScreen.kt").readText()
        assertTrue(screen.contains("outgoingTexts = proposed.outgoing ?: PlanApprovalSummary.outgoingTexts(proposedPlan)"))
        // Only with her on: with her off the app is stock, nothing is read and nothing is held.
        val read = loop.substringAfter("private suspend fun savedMacrosOf(").substringBefore("private suspend fun macroWordsNeedHisYes(")
        assertTrue(read.contains("if (names.isEmpty() || !persona.isActive()) return MacroWords.Saved.NONE"))
        assertTrue(read.contains("MacroRun.refusal(macro, herOn = true)"))
        val gate = loop.substringAfter("private suspend fun macroWordsNeedHisYes(").substringBefore("\n    }\n")
        assertTrue(gate.contains("if (!persona.isActive()) return false"))
        assertTrue(gate.contains("MacroWords.needsHisYes(steps, savedMacrosOf(steps), only)"))
        // His setting does not send them: not for his command, and not for a shortcut.
        val his = loop.substringAfter("private suspend fun generatePlan(").substringBefore("suspend fun personaOwnTime(")
        assertTrue(his.contains("validated, userMsg.text) &&\n                !macroWordsNeedHisYes(validated.steps)\n            ) {"))
        val alias = loop.substringAfter("private suspend fun executeAliasDirect(").substringBefore("override fun dismissChatError()")
        assertTrue(alias.contains("validated, originalQuery) &&\n                !macroWordsNeedHisYes(validated.steps)\n            ) {"))
        // Not his setting for a command of hers, nor the reins he chose to be asked on: decided in the one tested place.
        // On her free rein it runs as she started it, and the chat keeps him a note (PersonaActions.ranRecord).
        val hers = runPersonaActionSource().substringAfter("PersonaActions.decideStart(").substringBefore("when (decision.start)")
        assertTrue(hers.contains("storedWords = macroWordsNeedHisYes(validated.steps)"))
        assertTrue(runPersonaActionSource().contains("PersonaActions.shownRecord(who, decision)"))
        assertTrue(runPersonaActionSource().contains("PersonaActions.ranRecord(who, decision)"))
        // Nor for a step a rewrite adds while the plan runs: for a plan of his, and for hers off her free rein.
        val parked = loop.substringAfter("private suspend fun parkedForApproval(").substringBefore("private suspend fun recordPersonaReinChange(")
        assertTrue(
            parked.contains(
                "val macroHeld = !(ownPlan && live.personaRein == com.opendroid.ai.data.models.PersonaRein.EVERYTHING) &&\n" +
                    "            macroWordsNeedHisYes(rewrite.after.steps, only = changedIds)\n        if (requiresApproval || macroHeld) {"
            )
        )
        // Every place that lets a plan run without his yes is one of those: four calls and the helper itself.
        assertEquals(5, Regex("""macroWordsNeedHisYes\(""").findAll(loop).count())
        assertEquals(3, Regex("""AutoApprovalPolicy\.shouldAutoApprove\(""").findAll(loop).count())
    }

    @Test
    fun `with her on, the planning tool's reasons are not kept in the chat as the app's words`() {
        val reason = loopSource().substringAfter("private suspend fun savePlannerReason(").substringBefore("private suspend fun savePlannerRow(")
        val gate = reason.indexOf("if (persona.isActive()) return")
        assertTrue(gate >= 0)
        assertTrue(gate < reason.indexOf("savePlannerRow("))
    }

    @Test
    fun `her words are asked on her route, with her card, and nothing of the planner's is in them`() {
        val engine = File(mainSources, "core/persona/PersonaEngine.kt").readText()
        val words = engine.substringAfter("suspend fun writeWords(").substringBefore("suspend fun withWhatSheSaw(")
        assertTrue(words.contains("chatProvider(config).complete(withChatModel(request, config))"))
        assertTrue(words.contains("if (heldBack) ask.withRecipientHeldBack() else ask"))
        assertTrue(words.contains("writeWordsFrom(store.card(), ownerName(),"))
        val from = engine.substringAfter("internal suspend fun writeWordsFrom(").substringBefore("internal fun commandRouteFor(")
        assertTrue(from.contains("complete(HerWords.request(card, ownerName, ask))"))
        assertTrue(from.contains("return HerWords.read(answer.text, ask.fields)"))
        // The prompt is her card, then the app's facts, and none of the stock prompts.
        val system = PersonaPrompts.wordsSystemPrompt("CARD {{owner}}", "Ren")
        assertTrue(system.startsWith("CARD Ren\n\n" + PersonaPrompts.WORDS_FACTS_HEADING))
        for (stock in listOf(PlanningPrompts.PLANNING_IDENTITY, SystemPrompts.TOOL_IDENTITY, SystemPrompts.TOOL_VERBATIM_RULE)) {
            assertFalse(system.contains(stock))
        }
    }

    private fun loopSource() = File(mainSources, "core/agent/AgentLoop.kt").readText()

    /** The body of AgentLoop.runPersonaAction, up to the helper that follows it. */
    @Test
    fun `his lock screen is read right before the one decision, and the words said aloud near the phone reach it from every way in`() {
        val action = runPersonaActionSource()
        val read = action.indexOf("val locked = com.opendroid.ai.core.service.OpenDroidService.keyguardLocked(context)")
        assertTrue(read > 0)
        assertTrue(read < action.indexOf("PersonaActions.decideStart("))
        // Read after the planner call, as late as it can be: never before the plan was made.
        assertTrue(read > action.indexOf("val response = provider.complete("))
        val decision = action.substringAfter("PersonaActions.decideStart(").substringBefore("when (decision.start)")
        assertTrue(decision.contains("locked = locked,"))
        assertTrue(decision.contains("heardAloud = heardAloud"))
        val loop = loopSource()
        // Her stream: what another voice said lately, and the words of a voice the phone could not be sure was his.
        val stream = loop.substringAfter("suspend fun personaStreamCommand(").substringBefore("private val streamGlances")
        assertTrue(stream.contains("heardAloud = door.outsideFor(nowMillis, heardUnsure).joinToString(\"\\n\")"))
        // A moment of her own, and a reply the old way.
        assertTrue(loop.contains("heardAloud = com.opendroid.ai.core.life.ears.EarsPrompt.anotherVoiceWords(recent).joinToString(\"\\n\")"))
        assertTrue(loop.contains("com.opendroid.ai.core.life.ears.EarsPrompt.anotherVoiceWords(storedMsgs) + listOfNotNull(userMsg.text.takeIf { notSurelyHis })"))
        val checkIn = loop.substringAfter("private fun startCheckInAction(").substringBefore("private suspend fun runPersonaAction(")
        assertTrue(checkIn.contains("heardAloud = heardAloud"))
        // Such a plan waits for his unlocked screen as one from a moment of her own does: nothing of it is said aloud to
        // whoever holds the locked phone, and a notification says only that a command from her waits.
        assertTrue(action.contains("if (decision.behindLock) behindLockPlanIds.add(validated.planId)"))
        assertTrue(loop.contains("fun waitsForHisScreen(planId: String): Boolean = isOwnTimePlan(planId) || behindLockPlanIds.contains(planId)"))
        val service = File("src/main/java/com/opendroid/ai/core/service/OpenDroidService.kt").readText()
        val quiet = service.substringAfter("if (agentLoop.waitsForHisScreen(state.plan.planId) && unannounced.add(state.plan.planId)) {")
            .substringBefore("announceApproval(state.plan, listenAfter = !showFloatingButton)")
        assertTrue(quiet.contains("showOwnTimePlanNotification(applicationContext)"))
        assertTrue(quiet.contains("return@collectLatest"))
    }

    private fun runPersonaActionSource() = loopSource()
        .substringAfter("private suspend fun runPersonaAction(")
        .substringBefore("private suspend fun savePersonaCommandRow(")

    @Test
    fun `her command is held against what was on the phone when she wrote it, not when it is about to run`() {
        val loop = loopSource()
        // The snapshot is taken around the read that builds her prompt.
        val chat = loop.substringAfter("private suspend fun executeSimpleQuery(").substringBefore("val replyId = ")
        val before = chat.indexOf("val outsideBefore = if (mayAct) memoryManager.recentOutsideText() else \"\"")
        val prompt = chat.indexOf("val relevantContext = memoryManager.getRelevantContext(")
        // The titles of her outings are added to it: other people's words (I3).
        val after = chat.indexOf("val shownOutsideText = if (mayAct) outsideBefore + \"\\n\" + memoryManager.recentOutsideText() + \"\\n\" + ownLife.outsideText(chatConfig) else \"\"")
        assertTrue(before >= 0)
        assertTrue(prompt > before)
        assertTrue(after > prompt)
        // It is handed on with the app's lines she was shown, and nothing is read again later.
        val handOver = loop.substringAfter("// A last line starting with \">>\" is a command of her own").substringBefore("} catch (e: CancellationException)")
        // The same condition guards the snapshot and the action, so a command never runs without one.
        assertTrue(chat.contains("val mayAct = personaOn && context != null && chatConfig.personaActionsEnabled"))
        assertTrue(handOver.contains("if (command != null && context != null && mayAct && notStarted == null) {"))
        // Another voice that talked to her near the phone is someone else's words too (I3).
        assertTrue(handOver.contains("shownAppLines + shownOutsideText + com.opendroid.ai.core.life.ears.EarsPrompt.anotherVoiceWords(storedMsgs) +"))
        // What a describer wrote of his picture, or what a look showed, can carry other people's words too (I3).
        assertTrue(handOver.contains("listOfNotNull(sightNow?.line, seen?.attachedLine, userMsg.text.takeIf { notSurelyHis })"))
        assertTrue(handOver.contains("screenshotAttached = lastMsgs.any { it.imageBase64 != null }"))
        assertTrue(handOver.contains("PersonaActions.isHerOwnWordsRow(it.modelBadge)"))
        assertFalse(runPersonaActionSource().contains("recentOutsideText"))
    }

    @Test
    fun `with her switched off, neither her lines nor the rows that quote her commands go to the stock assistant`() {
        val chat = loopSource().substringAfter("private suspend fun executeSimpleQuery(").substringBefore("val replyId = ")
        val stock = chat.substringAfter("// Off is stock:").substringBefore("systemPrompt = ")
        // The rows that quote her commands are taken out here, her own lines by stockHistory.
        assertTrue(stock.contains("PersonaPrompts.stockHistory("))
        assertTrue(stock.contains("PersonaActions.isCommandRow(it.modelBadge)"))
        val hers = ChatMessage(id = "1", text = "mm", sender = ChatMessage.Sender.AGENT, modelBadge = PersonaPrompts.BADGE)
        val his = ChatMessage(id = "2", text = "hi", sender = ChatMessage.Sender.USER)
        assertEquals(listOf(his), PersonaPrompts.stockHistory(listOf(hers, his), false))
    }

    @Test
    fun `her command is planned without notification text, and the whole start is decided in one tested place`() {
        val action = runPersonaActionSource()
        assertTrue(action.contains("relevantContext = memoryManager.getRelevantContext(command, lean = true)"))
        assertFalse(action.contains("lean = config.privateMode"))

        val decision = action.substringAfter("PersonaActions.decideStart(").substringBefore("when (decision.start)")
        assertTrue(decision.contains("hisSettingRuns = AutoApprovalPolicy.shouldAutoApprove("))
        assertTrue(decision.contains("approval.mode, approval.grantedActions, validated, command"))
        assertTrue(decision.contains("rein = live.personaRein"))
        assertTrue(decision.contains("canonicalActions = canonicalActionsOf(validated)"))
        // The words are the planner's own. A number validation looked up in his contacts is
        // not held against her: the app's own result lines repeat it after every message.
        assertTrue(decision.contains("planWords = plan.steps.flatMap { it.params.values }"))
        assertFalse(decision.contains("validated.steps.flatMap"))
        assertTrue(decision.contains("screenshotAttached = screenshotAttached"))
        assertTrue(decision.contains("outsideText = outsideText"))
        // Nothing else in the loop decides whether a plan of hers runs unasked.
        assertFalse(action.contains("runsOnRein("))
        assertFalse(action.contains("echoesOutsideText("))
    }

    @Test
    fun `her command is in the chat word for word before any model reads it`() {
        val action = runPersonaActionSource()
        val record = action.indexOf("PersonaActions.commandRecord(who, command)")
        val planned = action.indexOf("provider.complete(")
        assertTrue(record >= 0)
        assertTrue(planned > record)
        // A command that may repeat a stranger keeps the badge that leaves it in the outside text.
        val badge = action.substring(record, planned)
        assertTrue(badge.contains("PersonaActions.BORROWED_BADGE"))
        assertTrue(badge.contains("PersonaActions.COMMAND_BADGE"))
    }

    @Test
    fun `a command that must stay on her route is planned by her model, and one that must stay on the phone is not sent`() {
        val action = runPersonaActionSource()
        val route = action.indexOf("val route = persona.commandRoute(config, command)")
        val kept = action.indexOf("if (route == com.opendroid.ai.core.persona.CommandRoute.KEPT) {")
        val planned = action.indexOf("provider.complete(")
        assertTrue(route >= 0)
        assertTrue(kept > route)
        assertTrue(planned > kept)
        // The kept command returns before a provider is even looked up.
        val keptBranch = action.substring(kept, action.indexOf("val onHerRoute = "))
        assertTrue(keptBranch.contains("PersonaActions.keptRecord(who, command)"))
        assertTrue(keptBranch.contains("return"))
        assertFalse(keptBranch.contains("getActiveProvider"))
        assertTrue(
            action.contains(
                "val provider = if (onHerRoute) persona.chatProvider(config) else llmProviderFactory.getActiveProvider()"
            )
        )
        assertTrue(action.contains("if (onHerRoute) persona.withChatModel(planningRequest, config) else planningRequest"))
    }

    @Test
    fun `a plan of hers that breaks off after it started is failed and said to have stopped, not to have done nothing`() {
        val action = runPersonaActionSource()
        // The plan counts as handed on only once its trace row is written.
        for (trace in listOf("recordAutoApprovedTrace(validated, approval.mode, sessionId)", "recordPersonaReinTrace(validated, sessionId)")) {
            val after = action.substringAfter(trace)
            assertTrue(trace, after.indexOf("handedOn = true") in 0 until after.indexOf("executePlanLoop("))
        }
        val failure = action.substringAfter("} catch (e: Exception) {")
        val started = failure.substringAfter("if (handedOn) {").substringBefore("} else {")
        assertTrue(started.contains("planManager.updatePlanStatus(PlanStatus.FAILED)"))
        assertTrue(started.contains("planManager.currentPlan.value?.planId == startedPlanId"))
        // The phone's plain row says it stopped, never that nothing happened; nothing is said in her voice.
        assertTrue(started.contains("saveAppRow(FixedLines.Plain.BROKE_OFF, sessionId)"))
        assertFalse(started.contains("phrasebook"))
        val notStarted = failure.substringAfter("} else {").substringBefore("} catch (inner: CancellationException)")
        assertTrue(notStarted.contains("planManager.cancelPlan(it)"))
        assertFalse(notStarted.contains("phrasebook"))
        // The row says why, in the phone's plain words.
        assertTrue(notStarted.contains("PersonaActionRows.notRun(notRun)"))
        assertTrue(failure.contains("_agentState.value = AgentState.Error("))
        // Nothing that goes wrong here is answered with another chat reply.
        assertFalse(action.contains("executeSimpleQuery("))
        assertFalse(action.contains("processQuery("))
    }

    @Test
    fun `a plan that is only talk is recognised under either name the planner can use`() {
        // The planner is told to answer talk with CHAT, which keeps its name; every other
        // talk action becomes DISPLAY_INFO. Both must hand the reply to her.
        assertTrue(com.opendroid.ai.core.agent.isTalkAction("CHAT"))
        assertTrue(com.opendroid.ai.core.agent.isTalkAction("DISPLAY_INFO"))
        for (real in listOf("SEND_SMS", "MAKE_CALL", "OPEN_APP", "SET_ALARM", "READ_NOTIFICATIONS", "ANALYZE_SCREENSHOT")) {
            assertFalse(real, com.opendroid.ai.core.agent.isTalkAction(real))
        }
        val mapper = com.opendroid.ai.actions.ActionAutoMapper()
        assertEquals("CHAT", mapper.canonicalActionName("CHAT", mapOf("response" to "hi"), setOf("DISPLAY_INFO")))
        assertEquals("DISPLAY_INFO", mapper.canonicalActionName("RESPOND", mapOf("message" to "hi"), setOf("DISPLAY_INFO")))
    }
}
