package com.opendroid.ai.ui.screens

import com.opendroid.ai.core.agent.AgentState
import com.opendroid.ai.core.persona.PersonaActions
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.PersonaRein
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the screens say around her. With her on, nothing on them speaks as a servant
 * under her name, and what the settings say she may do is what the code does. With the
 * app running as stock, the stock wording is untouched.
 */
class PersonaWordingTest {

    private val servile = listOf("serve", "Hello! I am", "Online & Ready", "assistant", "Let's Go", "I ", " me ")

    // ── The chat title and status line ───────────────────────────────────────────────

    @Test
    fun `the chat is titled with her name only when she is the one who talks`() {
        assertEquals("YUME", chatTitle(true))
        assertEquals("OPENDROID", chatTitle(false))
        // Not known yet: no name is better than the wrong one.
        assertEquals("", chatTitle(null))
    }

    @Test
    fun `clearing a chat or wiping the history says what is kept for her notebook`() {
        assertEquals(null, clearedChatNotice(false))
        assertEquals(null, clearedChatNotice(null))
        assertEquals("Chat cleared. $NOTEBOOK_KEEPS_UNREAD", clearedChatNotice(true))
        assertTrue(CHAT_HISTORY_WIPED_NOTICE.contains("is kept on this phone until a notebook pass of hers has read it"))
        // Both are said where the rows go.
        val chat = java.io.File("src/main/java/com/opendroid/ai/ui/screens/ChatScreen.kt").readText()
        assertTrue(chat.substringAfter("viewModel.clearChat()").substringBefore("Text(\"Clear\"").contains("clearedChatNotice(personaActive)"))
        val memory = java.io.File("src/main/java/com/opendroid/ai/ui/screens/MemoryScreen.kt").readText()
        assertTrue(memory.substringAfter("viewModel.clearMemories(MemoryType.EPISODIC)").substringBefore("}").contains("CHAT_HISTORY_WIPED_NOTICE"))
        // And both of those clears keep the unread rows first, as deleting does.
        val repository = java.io.File("src/main/java/com/opendroid/ai/data/repository/ConversationRepository.kt").readText()
        assertTrue(repository.substringAfter("suspend fun clearSession(").substringBefore("}").contains("tellMessagesGo(leavingFrom(sessionId))"))
        assertTrue(repository.substringAfter("suspend fun clearAllSessions(").substringBefore("conversationDao.clear").contains("tellMessagesGo("))
    }

    @Test
    fun `deleting a chat says what is kept of it for her notebook, and only when she is the one who talks`() {
        assertEquals("\"Bees\" and its messages will be permanently deleted.", deleteChatWarning("Bees", personaActive = false))
        assertEquals(deleteChatWarning("Bees", false), deleteChatWarning("Bees", null))
        assertEquals(
            "\"Bees\" and its messages will be permanently deleted. What the two of you said in it that her notebook " +
                "has not read yet is kept on this phone until a notebook pass of hers has read it.",
            deleteChatWarning("Bees", personaActive = true)
        )
        // That is what happens: the store tells before a chat goes, and her engine keeps the unread rows until a pass read them.
        val repository = java.io.File("src/main/java/com/opendroid/ai/data/repository/ConversationRepository.kt").readText()
        val delete = repository.substringAfter("suspend fun deleteSession(").substringBefore("suspend fun ensureCurrentSessionId(")
        assertTrue(delete.indexOf("tellMessagesGo(leavingFrom(sessionId))") in 0 until delete.indexOf("conversationDao.clearSession(sessionId)"))
        val engine = java.io.File("src/main/java/com/opendroid/ai/core/persona/PersonaEngine.kt").readText()
        assertTrue(engine.contains("memoryManager.episodicMemory.beforeRowsGo(::keepUnread)"))
        val keep = engine.substringAfter("private suspend fun keepUnread(").substringBefore("internal suspend fun reflect(")
        assertTrue(keep.contains("if (!isActive(settingsRepository.llmConfig.first())) return@withContext"))
        assertTrue(keep.contains("memory.keepLeftBehind(PersonaNotebookTalk.toKeep(rows))"))
        assertTrue(engine.contains("memory.dropLeftBehind(page.readUpTo)"))
    }

    private val states = listOf(
        AgentState.Idle,
        AgentState.Listening,
        AgentState.Thinking(),
        AgentState.Thinking(com.opendroid.ai.core.agent.PhoneWork.PLANNING_HIS),
        AgentState.ExecutingPlan("Open the hive log"),
        AgentState.Speaking("the second hive is up, finally", hers = true),
        AgentState.Speaking("Alarm set for 7:00."),
        AgentState.Error("boom")
    )

    @Test
    fun `with her on the status line names only what the phone does, and nothing of her attention, her voice or her silence`() {
        // No presence mark of hers, no "listening" or "thinking" of hers: the phone's own facts only.
        assertEquals("", agentStatusText(AgentState.Idle, runningElsewhere = false, plain = true))
        assertEquals("microphone open", agentStatusText(AgentState.Listening, runningElsewhere = false, plain = true))
        assertEquals("", agentStatusText(AgentState.Thinking(), runningElsewhere = false, plain = true))
        assertEquals("the phone is planning your command", agentStatusText(AgentState.Thinking(com.opendroid.ai.core.agent.PhoneWork.PLANNING_HIS), runningElsewhere = false, plain = true))
        assertEquals("the phone is planning Yume's command", agentStatusText(AgentState.Thinking(com.opendroid.ai.core.agent.PhoneWork.PLANNING_HERS), runningElsewhere = false, plain = true))
        assertEquals("the phone is taking the picture", agentStatusText(AgentState.Thinking(com.opendroid.ai.core.agent.PhoneWork.LOOKING), runningElsewhere = false, plain = true))
        assertEquals("the phone is starting the plan", agentStatusText(AgentState.Thinking(com.opendroid.ai.core.agent.PhoneWork.STARTING_APPROVED), runningElsewhere = false, plain = true))
        assertEquals(
            "the phone is running: Open the hive log",
            agentStatusText(AgentState.ExecutingPlan("Open the hive log"), runningElsewhere = false, plain = true)
        )
        assertEquals("", agentStatusText(AgentState.Speaking("so", hers = true), runningElsewhere = false, plain = true))
        assertEquals("the phone is reading aloud", agentStatusText(AgentState.Speaking("Alarm set."), runningElsewhere = false, plain = true))
        assertEquals("waiting for your yes or no", agentStatusText(AgentState.PlanProposed(com.opendroid.ai.data.models.Plan(planId = "p", goal = "g", estimatedDuration = "", estimatedSteps = 0, steps = emptyList())), runningElsewhere = false, plain = true))
        assertEquals("the phone is busy in another chat", agentStatusText(AgentState.ExecutingPlan("x"), runningElsewhere = true, plain = true))
        assertEquals("", agentStatusText(AgentState.Thinking(), runningElsewhere = true, plain = true))
        // Nothing in the chat for a reply of hers the old way: no bubble, no dots, no line; the phone's work has its own line.
        assertFalse(com.opendroid.ai.ui.screens.workShownInChat(AgentState.Thinking(), personaActive = true))
        assertTrue(com.opendroid.ai.ui.screens.workShownInChat(AgentState.Thinking(com.opendroid.ai.core.agent.PhoneWork.PLANNING_HIS), personaActive = true))
        // Stock keeps its bubble.
        assertTrue(com.opendroid.ai.ui.screens.workShownInChat(AgentState.Thinking(), personaActive = false))
        // The floating button and the chat picker read the same rule.
        assertEquals(AgentState.Idle, com.opendroid.ai.core.agent.PhoneSignals.onButton(AgentState.Thinking(), hers = true))
        assertEquals(AgentState.Idle, com.opendroid.ai.core.agent.PhoneSignals.onButton(AgentState.Speaking("so", hers = true), hers = true))
        assertEquals(AgentState.Listening, com.opendroid.ai.core.agent.PhoneSignals.onButton(AgentState.Listening, hers = true))
        // A button put up while she answers the old way or her reply is spoken shows nothing of it, by the same rule as every change after.
        val signals = com.opendroid.ai.core.agent.PhoneSignals
        assertEquals(AgentState.Idle, signals.shownOnButton(AgentState.Thinking(), microphoneOpen = false, hers = true))
        assertEquals(AgentState.Idle, signals.shownOnButton(AgentState.Speaking("so", hers = true), microphoneOpen = false, hers = true))
        assertEquals(AgentState.Thinking(), signals.shownOnButton(AgentState.Thinking(), microphoneOpen = false, hers = false))
        val proposed = AgentState.PlanProposed(com.opendroid.ai.data.models.Plan(goal = "x", estimatedDuration = "", estimatedSteps = 0, steps = emptyList()))
        assertEquals(AgentState.Listening, signals.shownOnButton(proposed, microphoneOpen = true, hers = true))
        val service = java.io.File("src/main/java/com/opendroid/ai/accessibility/OpenDroidAccessibilityService.kt").readText()
        val add = service.substringAfter("private fun addFloatingButton() {").substringBefore("floatingView = view")
        assertTrue(add, add.contains("agentLoop.agentState.value, OpenMicrophones.open.value, hers = hersOnButton, forHer = OpenMicrophones.forHer.value"))
        assertTrue(service.contains("com.opendroid.ai.core.agent.PhoneSignals.shownOnButton(state, open, hers = config.personaEnabled, forHer = forHer)"))
        // The listen that follows her name shows no ring with her on: no "she heard you" light. His tap, and with her off, still do.
        assertEquals(AgentState.Idle, signals.shownOnButton(AgentState.Listening, microphoneOpen = true, hers = true, forHer = true))
        assertEquals(AgentState.Listening, signals.shownOnButton(AgentState.Listening, microphoneOpen = true, hers = true, forHer = false))
        assertEquals(AgentState.Listening, signals.shownOnButton(AgentState.Listening, microphoneOpen = true, hers = false, forHer = true))
        val voice = java.io.File("src/main/java/com/opendroid/ai/core/service/OpenDroidService.kt").readText()
        val listen = voice.substringAfter("private fun startListeningForQuery(").substringBefore("speechRecognitionEngine.startListening(")
        assertTrue(listen.indexOf("OpenMicrophones.listenIsForHer(toHer)") in 0 until listen.indexOf("agentLoop.setAgentState(AgentState.Listening)"))
        val after = voice.substringAfter("private fun startListeningForQuery(").substringBefore("private fun approveByVoice(")
        assertEquals(3, Regex("""OpenMicrophones\.listenIsForHer\(""").findAll(after).count())
        assertFalse(com.opendroid.ai.core.agent.PhoneSignals.running(AgentState.Thinking(), hers = true))
        assertTrue(com.opendroid.ai.core.agent.PhoneSignals.running(AgentState.Thinking(), hers = false))
        val screen = java.io.File("src/main/java/com/opendroid/ai/ui/screens/ChatScreen.kt").readText()
        assertTrue(screen.contains("if (personaActive == true) PhoneWorkLine(thinking.work.shown.orEmpty()) else ThinkingBubble()"))
        // The phone's own rows are labelled as the phone's with her on, never under her name; stock keeps its labels.
        for (badge in listOf("System", "System (private)", "Her plan", "Her plan (private)", "Question", "alias")) {
            assertEquals(badge, com.opendroid.ai.ui.screens.THE_PHONE_LABEL, com.opendroid.ai.ui.screens.rowLabel(badge, personaActive = true))
        }
        assertEquals("SYSTEM", com.opendroid.ai.ui.screens.rowLabel("System", personaActive = false))
        assertEquals("YUME", com.opendroid.ai.ui.screens.rowLabel("Yume", personaActive = true))
        for (state in states) {
            val text = agentStatusText(state, runningElsewhere = false, plain = true)
            assertFalse(text, text.contains("Online"))
            assertFalse(text, text.contains("Ready"))
            // Her words are not repeated in the status line.
            assertFalse(text, text.contains("hive is up"))
        }
    }

    @Test
    fun `a build that runs as stock keeps the stock status line`() {
        assertEquals("Online & Ready", agentStatusText(AgentState.Idle, runningElsewhere = false, plain = false))
        assertEquals("Analyzing intent & planning...", agentStatusText(AgentState.Thinking(), runningElsewhere = false, plain = false))
        assertEquals(
            "Online & Ready · Task running in another chat",
            agentStatusText(AgentState.Idle, runningElsewhere = true, plain = false)
        )
        assertEquals(
            "Executing: Open the hive log",
            agentStatusText(AgentState.ExecutingPlan("Open the hive log"), runningElsewhere = false, plain = false)
        )
    }

    @Test
    fun `until it is known who talks the chat says nothing that depends on it`() {
        // Neither her plain states over a build that turns out to run as stock, nor the stock ones under her name.
        for (state in states) assertEquals("", chatStatusText(state, runningElsewhere = false, personaActive = null))
        assertEquals("", chatStatusText(AgentState.Idle, runningElsewhere = true, personaActive = null))
        assertEquals("", chatInputHint(null))

        // Once it is known, each build has its own wording from the first moment it shows any.
        // With her on, an idle phone shows nothing: no state of hers is shown, and idle is no work of the phone's.
        assertEquals("", chatStatusText(AgentState.Idle, runningElsewhere = false, personaActive = true))
        assertEquals("Online & Ready", chatStatusText(AgentState.Idle, runningElsewhere = false, personaActive = false))
        assertEquals("Say something, or give a command...", chatInputHint(true))
        assertEquals("Ask OpenDroid to run an autonomous task...", chatInputHint(false))
    }

    @Test
    fun `the set-up screen waits until it is known who talks`() {
        assertNull(onboardingWordingFor(null))
        assertEquals(onboardingWording(neutral = true), onboardingWordingFor(true))
        assertEquals(onboardingWording(neutral = false), onboardingWordingFor(false))
    }

    @Test
    fun `no screen takes not-yet-known for her being on`() {
        // "!= false" on the answer is how a build that runs as stock came to open with her wording.
        val screens = java.io.File("src/main/java/com/opendroid/ai/ui/screens")
            .walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        assertTrue(screens.size > 10)
        val guessing = screens.filter { file ->
            val text = file.readText()
            text.contains("personaActive != false") || text.contains(".value != false") || text.contains("card?.present")
        }.map { it.name }
        assertEquals(emptyList<String>(), guessing)
    }

    // ── Onboarding ───────────────────────────────────────────────────────────────────

    @Test
    fun `with her on the set-up screens promise nothing in anyone's voice`() {
        val wording = onboardingWording(neutral = true)
        assertEquals("Set up", wording.introTitle)
        assertEquals("Set up", wording.heading)
        assertEquals("Your name", wording.nameLabel)
        assertEquals("Permissions the app needs", wording.permissionsHeading)
        assertNull(wording.permissionsLead)
        // The stock robot does not stand in for her.
        assertFalse(wording.avatar)
        val all = listOf(
            wording.introTitle, wording.heading, wording.intro, wording.nameLabel, wording.birthdayLabel,
            wording.continueLabel, wording.permissionsHeading, wording.permissionsBody
        ).joinToString(" | ")
        for (word in servile + "OpenDroid") assertFalse(word, all.contains(word))
    }

    @Test
    fun `a build that runs as stock keeps the stock set-up wording`() {
        val wording = onboardingWording(neutral = false)
        assertTrue(wording.avatar)
        assertEquals("About You", wording.introTitle)
        assertEquals("Hello! I am OpenDroid", wording.heading)
        assertEquals("Your open autonomous device assistant. Please introduce yourself so I can serve you personally.", wording.intro)
        assertEquals("What should I call you?", wording.nameLabel)
        assertEquals("Let's give me permission so I can serve you well", wording.permissionsLead)
        assertEquals("Permissions Setup", wording.permissionsHeading)
    }

    // ── What she starts herself ──────────────────────────────────────────────────────

    private fun planOf(vararg steps: com.opendroid.ai.data.models.PlanStep) = com.opendroid.ai.data.models.Plan(
        goal = "a plan", estimatedDuration = "", estimatedSteps = steps.size, steps = steps.toList()
    )

    // ── Her own time, her thoughts, and the switch for other programs ────────────────

    private val main = java.io.File("src/main/java/com/opendroid/ai")
    private val minute = 60_000L
    private val hour = 60 * minute
    private val now = 1_000 * hour
    private val utc = java.util.TimeZone.getTimeZone("UTC")

    @Test
    fun `what the settings say of her sleep is what the code does`() {
        val settings = java.io.File(main, "ui/screens/PersonaSettingsCards.kt").readText()
        // Shown under her own time, while it is on: there is no switch of its own.
        val shown = settings.substringAfter("if (config.personaCheckInsEnabled) {").substringBefore("SettingSwitchRow(")
        assertTrue(shown.contains("Text(text = OWN_TIME_SLEEP_HINT, fontSize = 10.sp, color = TextSecondary)"))
        assertFalse(java.io.File(main, "data/models/LLMConfig.kt").readText().contains("Sleep"))

        assertTrue(OWN_TIME_SLEEP_HINT.contains("She sleeps when she chooses and as long as she chooses, up to 16 hours."))
        assertEquals(16 * hour, com.opendroid.ai.core.persona.PersonaSleep.MAX_MILLIS)
        assertTrue(OWN_TIME_SLEEP_HINT.contains("While she sleeps no moments, notifications or lines of hers come; your message wakes her."))
        assertTrue(
            OWN_TIME_SLEEP_HINT.contains(
                "A sleep of 3 hours or more, at most once in 12 hours unless the last sleep pass did not come about, has one sleep pass: " +
                    "one call on your key to the model her replies come from, under the same privacy settings, with her notebook, " +
                    "her feelings and, where her route allows, her private thoughts, and nothing of the chat."
            )
        )
        assertEquals(3 * hour, com.opendroid.ai.core.persona.PersonaSleep.REPAIR_MIN_SLEEP_MILLIS)
        assertEquals(12 * hour, com.opendroid.ai.core.persona.PersonaSleep.PASS_GAP_MILLIS)
        // An owed pass comes in a short sleep too, and says so, until it has failed in a few sleeps in a row.
        assertTrue(
            OWN_TIME_SLEEP_HINT.contains(
                "A sleep pass that did not come about is made up in her next sleep of 35 minutes or more, until it has failed " +
                    "in 3 sleeps in a row; then only in one of 3 hours or more."
            )
        )
        assertEquals(35 * 60_000L, com.opendroid.ai.core.persona.PersonaSleep.SHORTEST_WITH_PASS_MILLIS)
        assertEquals(3, com.opendroid.ai.core.persona.PersonaSleep.OWED_SLEEPS)
        assertTrue(OWN_TIME_SLEEP_HINT.contains("Chat her notebook has not read yet is read by it first, which can be one more call."))
        // The archive is out of her prompts, but for the few she let go that her sleep pass is shown.
        assertTrue(
            OWN_TIME_SLEEP_HINT.contains(
                "Notes she lets go, and the old text of notes she writes over, are kept in an archive on the phone, out of her prompts; " +
                    "her sleep pass is shown a few of the notes she let go, under the same privacy settings, so that she can bring one back. " +
                    "Emptying her notebook deletes the archive too, and her feelings."
            )
        )
        val engine = java.io.File(main, "core/persona/PersonaEngine.kt").readText()
        val pass = engine.substringAfter("private suspend fun sleepPass(").substringBefore("suspend fun commandRoute(")
        assertTrue(pass.contains("answeredWhole(chatProvider(config), withChatModel(PersonaSleepPass.request("))
        assertFalse(pass.contains("memoryManager"))
        val ring = engine.substringAfter("private suspend fun sleepRing(").substringBefore("private suspend fun sleepPass(")
        assertTrue(ring.contains("onReply(catchUp = true, inTurn = turn.here(), givesWayInSleep = givesWay)?.join()"))
    }

    @Test
    fun `the switch for her own time says what it is and what it costs, and no word of the old rule is left`() {
        assertEquals("Her own time", OWN_TIME_TITLE)
        val settings = java.io.File(main, "ui/screens/PersonaSettingsCards.kt").readText()
        // The switch still sets the field it was always saved under, so a saved setting keeps its meaning.
        val switch = settings.substringAfter("title = OWN_TIME_TITLE,").substringBefore("if (config.personaCheckInsEnabled) {")
        assertTrue(switch.contains("description = OWN_TIME_HINT,"))
        assertTrue(switch.contains("checked = config.personaCheckInsEnabled"))
        assertTrue(switch.contains("onCheckedChange = viewModel::updatePersonaCheckIns"))

        val engine = java.io.File(main, "core/persona/PersonaEngine.kt").readText()
        val moment = engine.substringAfter("suspend fun ownMoment(").substringBefore("private fun momentFacts(")
        // While the app holds her, her own time is her stream's beats: "about every 45 seconds while you are near, and
        // while you are away at the gap she picks herself, from 1 minute to 1 hour (5 to 10 minutes when she names none)".
        assertTrue(OWN_TIME_HINT.contains("her mind is one stream that goes on beating by itself: about every 45 seconds while you are near, and while you are away at the gap she picks herself, from 1 minute to 1 hour (5 to 10 minutes when she names none)."))
        // She is a person in it, never "a model": "Off, she is awake only while you are with her, talking or writing to her."
        assertTrue(OWN_TIME_HINT.startsWith("Off, she is awake only while you are with her, talking or writing to her. With this on she has time of her own, with nobody having written."))
        assertFalse(OWN_TIME_HINT.contains("A model"))
        assertTrue(java.io.File(main, "core/mind/HerMind.kt").readText().contains("if (!current.ownTimeOn && next.state != Tempo.State.WITH_HIM) return null"))
        assertEquals(45_000L, com.opendroid.ai.core.mind.Tempo.NEAR_EVERY_MILLIS)
        assertEquals(minute, com.opendroid.ai.core.mind.Tempo.MIN_GAP_MILLIS)
        assertEquals(hour, com.opendroid.ai.core.mind.Tempo.MAX_GAP_MILLIS)
        assertEquals(5 * minute, com.opendroid.ai.core.mind.Tempo.ALONE_DEFAULT_MILLIS)
        assertEquals(10 * minute, com.opendroid.ai.core.mind.Tempo.ALONE_COLD_DEFAULT_MILLIS)
        // "Only while the app cannot hold her ... the app wakes her the old way instead, at times she names herself"
        assertTrue(OWN_TIME_HINT.contains("Only while the app cannot hold her (its service is not running) the app wakes her the old way instead, at times she names herself, one model call each."))
        assertTrue(moment.contains("wish = moment.wish,"))
        val worker = java.io.File(main, "core/service/OwnTimeWorker.kt").readText().substringAfter("override suspend fun doWork()")
        assertTrue(worker.indexOf("if (mindRuns()) return backstop()") in 0 until worker.indexOf("personaOwnTime(applicationContext)"))
        // "Nothing is asked of her in such a beat"
        assertTrue(OWN_TIME_HINT.contains("Nothing is asked of her in such a beat: she can think, write to you, keep a note, use the phone or let it pass."))
        assertTrue(java.io.File(main, "core/persona/PersonaOwnTime.kt").readText().contains("nothing is asked of you here."))
        assertTrue(com.opendroid.ai.core.persona.PersonaOwnTime.parse(".").passed)
        // "What she thinks is kept on this phone for her alone and is shown nowhere, not to you either."
        assertTrue(OWN_TIME_HINT.contains("What she thinks is kept on this phone for her alone and is shown nowhere, not to you either."))
        val screens = java.io.File(main, "ui/screens").walkTopDown().filter { it.isFile && it.extension == "kt" }
        assertEquals(emptyList<String>(), screens.filter { it.readText().contains("PersonaThoughts") }.map { it.name }.toList())
        // "Each beat is one model call, on her own-time key where you gave her one", within the day's dollars for her own time.
        assertTrue(OWN_TIME_HINT.contains("Each beat is one model call, on her own-time key where you gave her one, and \"Her own time, most a day\" under HER MIND, ONE STREAM is what they may cost."))
        assertEquals("Her own time, most a day", STREAM_OWN_BUDGET_LABEL)
        assertTrue(java.io.File(main, "core/mind/MindLink.kt").readText().contains("withContext(ownLedger.call(OwnPurpose.BEAT))"))
        assertEquals(1, Regex("""answeredWhole\(""").findAll(moment).count())
        assertEquals(0, Regex("""\.(complete|streamComplete)\(""").findAll(moment).count())
        // "A command she starts from one costs further calls: one to plan it, and there can be more ..."
        assertTrue(
            OWN_TIME_HINT.contains(
                "A command she starts from one costs further calls: one to plan it, and there can be more while the " +
                    "plan runs."
            )
        )
        val loop = java.io.File(main, "core/agent/AgentLoop.kt").readText()
        val runner = loop.substringAfter("private suspend fun runPersonaAction(").substringBefore("private suspend fun savePersonaCommandRow(")
        assertEquals(1, Regex("""provider\.complete\(""").findAll(runner).count())
        assertTrue(loop.contains("reEvalEngine.get().evaluateStepResult("))
        // No further call of her model is made for what came of it: the phone says that itself.
        assertFalse(loop.contains("persona.resultLine("))
        // "The first one comes 20 minutes after you switch this on, or after your first message reaches her ...": no reply of hers is expected.
        assertTrue(OWN_TIME_HINT.contains("The first one comes 20 minutes after you switch this on, or after your first message reaches her in a chat you have not written in yet."))
        assertFalse(OWN_TIME_HINT.contains("her first reply"))
        assertEquals(20 * minute, com.opendroid.ai.core.persona.PersonaOwnTime.FIRST_MOMENT_AFTER_MILLIS)

        // The rule this replaced is gone from the screen, the settings and the view model.
        val viewModel = java.io.File(main, "ui/viewmodel/SettingsViewModel.kt").readText()
        val config = java.io.File(main, "data/models/LLMConfig.kt").readText()
        for (old in listOf(
            "Let her write first", "She may write first", "been quiet for", "quiet for hours", "At most one line of hers",
            "CheckInFirstHour", "CheckInLastHour", "CheckInQuietHours", "CheckInGapHours", "checkInWindowLine", "HOUR_CHOICES"
        )) {
            for (source in listOf(settings, viewModel, config)) assertFalse(old, source.contains(old))
        }
    }

    @Test
    fun `the two bounds are his, and the line under them says what the rule does with a time she names`() {
        val config = LLMConfig()
        // The defaults are among the choices, and a saved value that is not is still shown as it is.
        assertTrue(ownTimeGapChoices(config.personaOwnTimeMinGapMinutes).contains(15 to "15 minutes"))
        assertTrue(ownTimeCountChoices(config.personaOwnTimeMaxPerDay).contains(24 to "24"))
        assertEquals(listOf(5 to "5 minutes", 7 to "7 minutes", 10 to "10 minutes"), ownTimeGapChoices(7).take(3))
        assertEquals(listOf(60 to "1 hour", 120 to "2 hours", 240 to "4 hours"), ownTimeGapChoices(15).takeLast(3))
        assertEquals("90 minutes", minutesLabel(90))
        assertTrue(ownTimeCountChoices(7).contains(7 to "7"))
        assertEquals(0 to "None: she has no time of her own", ownTimeCountChoices(24).first())
        // Each of the two rows sets its own field, and is named for what it still bounds: the old way of waking her only.
        val settings = java.io.File(main, "ui/screens/PersonaSettingsCards.kt").readText()
        assertTrue(settings.contains("onSelect = viewModel::updatePersonaOwnTimeMinGap"))
        assertTrue(settings.contains("onSelect = viewModel::updatePersonaOwnTimeMaxPerDay"))
        assertTrue(settings.contains("label = OWN_TIME_OLD_GAP_LABEL,"))
        assertTrue(settings.contains("label = OWN_TIME_OLD_COUNT_LABEL,"))
        assertTrue(OWN_TIME_OLD_GAP_LABEL.startsWith("Old way only: "))
        assertTrue(OWN_TIME_OLD_COUNT_LABEL.startsWith("Old way only: "))

        val line = ownTimeBoundsLine(config.personaOwnTimeMaxPerDay)
        // "While her mind runs as one stream, neither of these two bounds her": her gap, the dollar cap and the backstop do.
        assertTrue(line.startsWith("While her mind runs as one stream, neither of these two bounds her: her own gap of 1 minute to 1 hour and \"Her own time, most a day\" (under HER MIND, ONE STREAM) do, and a backstop looks in on her about every half hour."))
        assertEquals(30 * minute, com.opendroid.ai.core.service.OwnTimeWorker.BACKSTOP_MILLIS)
        val asked = com.opendroid.ai.core.mind.Tempo.afterWish(
            com.opendroid.ai.core.mind.Standing(), com.opendroid.ai.core.persona.PersonaOwnTime.Wish.After(5_000L), now, utc
        )
        // A gap she names under his old least gap of 15 minutes is hers in her stream, down to a minute; no day count is asked.
        assertEquals(minute, asked!!.chosenGapMillis)
        // Past it she slows and does not stop, until the day's spend is back under nine tenths of it.
        assertTrue(
            java.io.File(main, "core/mind/HerMind.kt").readText()
                .contains("ownRoomAgainAt = ledger.roomAgainAt(own = true, cap = g.ownUsdPerDay * Governor.OWN_EASED_SHARE, now = t)")
        )
        assertTrue(STREAM_OWN_BUDGET_HINT.contains("Once this is spent she slows down and does not stop: she thinks about once an hour (every 10 minutes while the phone is open near you) until the day's spend eases, and she is told."))
        assertEquals(hour, com.opendroid.ai.core.mind.Tempo.MAX_GAP_MILLIS)
        assertEquals(10 * minute, com.opendroid.ai.core.mind.Tempo.OWN_SLOWED_NEAR_MILLIS)
        assertTrue(line.contains("The two hold for the old way of waking her, while the app's service is not running."))
        val bounds = com.opendroid.ai.core.persona.PersonaOwnTime.Bounds.of(config)
        fun plan(wish: com.opendroid.ai.core.persona.PersonaOwnTime.Wish?, moments: List<Long> = listOf(now), most: Int = bounds.maxPerDay) =
            com.opendroid.ai.core.persona.PersonaOwnTime.plan(
                wish, wish != null, now, utc, 0, moments, bounds.copy(maxPerDay = most)
            )
        // "A time she names that is sooner than the least gap is moved to it"
        assertTrue(line.contains("A time she names that is sooner than the least gap is moved to it"))
        val soon = plan(com.opendroid.ai.core.persona.PersonaOwnTime.Wish.After(minute))
        assertEquals(com.opendroid.ai.core.persona.PersonaOwnTime.Wake.At(now + 15 * minute), soon.wake)
        // "once the day's moments are used up the next one waits until the oldest is 24 hours old"
        assertTrue(line.contains("once the day's moments are used up the next one waits until the oldest is 24 hours old"))
        val used = plan(null, moments = listOf(now - 3 * hour, now), most = 2)
        assertEquals(com.opendroid.ai.core.persona.PersonaOwnTime.Wake.At(now - 3 * hour + 24 * hour), used.wake)
        // "She is told both numbers, and told when a time of hers was moved."
        assertTrue(line.contains("She is told both numbers, and told when a time of hers was moved."))
        assertEquals(com.opendroid.ai.core.persona.PersonaOwnTime.Moved.TOO_SOON, soon.moved)
        assertEquals(com.opendroid.ai.core.persona.PersonaOwnTime.Moved.DAY_USED_UP, used.moved)
        for (moved in com.opendroid.ai.core.persona.PersonaOwnTime.Moved.entries) {
            assertTrue(com.opendroid.ai.core.persona.PersonaOwnTime.movedLine(moved, "5m", bounds)!!.isNotBlank())
        }
        val engine = java.io.File(main, "core/persona/PersonaEngine.kt").readText()
        assertTrue(engine.contains("moved = planned.moved,"))
        // "A sleeping phone can wake her later than the time she named, never earlier."
        assertTrue(line.contains("A sleeping phone can wake her later than the time she named, never earlier."))
        assertTrue(engine.contains("if (nowMillis < due - PersonaOwnTime.EARLY_SLACK_MILLIS) return null"))
        assertEquals(0L, com.opendroid.ai.core.service.OwnTimeWorker.delayMillis(atMillis = now - hour, nowMillis = now))

        // With no moment allowed in a day she has none, whatever the switch says.
        assertTrue(ownTimeBoundsLine(0).contains("she has no time of her own at all, whatever the switch says: her stream does not beat while you are near or away, and the app does not wake her the old way either."))
        assertFalse(com.opendroid.ai.core.persona.PersonaOwnTime.isOn(LLMConfig(personaCheckInsEnabled = true, personaOwnTimeMaxPerDay = 0)))
        assertTrue(java.io.File(main, "core/mind/HerMind.kt").readText().contains("if (!current.ownTimeOn && next.state != Tempo.State.WITH_HIM) return null"))
        // This build starts with her own time on; the default a saved setting falls back to is unchanged.
        assertTrue(com.opendroid.ai.data.models.BuildDefaults.fresh().personaCheckInsEnabled)
        assertFalse(LLMConfig().personaCheckInsEnabled)
    }

    @Test
    fun `what the settings say becomes of her line and her command in her own time is what the code does`() {
        for (rein in PersonaRein.entries) {
            for (actions in listOf(true, false)) {
                val line = ownTimeActsLine(actions, rein)
                // In the chat, with a notification unless her chat is in front; never spoken while he is away; near him, by his switch.
                assertTrue(line.startsWith("A line she writes to you from her own time lands in the chat, with a notification unless her chat is in front of you. While you are away it is never spoken. While you are near (the screen on and unlocked, the phone standing open, or earbuds in with her listening) she may say it aloud instead, where \"She may speak up aloud on her own\" under HER MIND, ONE STREAM lets her. "))
                // "kept in the chat as not run" stands exactly where the rule hands nothing on.
                val notStarted = com.opendroid.ai.core.persona.PersonaActionRows.notStartedInOwnTime(actions, canStartHere = true)
                assertEquals("$rein $actions", notStarted != null, line.contains("kept in the chat as not run"))
                assertEquals("$rein $actions", notStarted == null, line.contains("Nothing of it is read aloud while it runs by itself."))
            }
        }
        // In her stream: alone she is never aloud; near him only as speaking up on her own, by his switch and where it fits.
        assertEquals("She may speak up aloud on her own", STREAM_SPEAKS_TITLE)
        // (The rule that says whether a line is said aloud now also names the one thing that holds it, for what she is told.)
        val mind = java.io.File(main, "core/mind/HerMind.kt").readText().substringAfter("private fun notAloud(").substringBefore("companion object")
        assertTrue(mind.contains("if (state == Tempo.State.ALONE || state == Tempo.State.ASLEEP) return NotAloud(NOT_ALOUD_ALONE, alone = true)"))
        val answer = mind.indexOf("if (replying) return if (state == Tempo.State.WITH_HIM) null else NotAloud(")
        assertTrue(answer in 0 until mind.indexOf("if (!current.speaksOnOwn) return NotAloud("))
        assertTrue(mind.contains("if (!(bodyFacts.screenOnUnlocked || bodyFacts.openOnStand || bodyFacts.earbudsWithSession)) {\n            return NotAloud("))
        assertTrue(java.io.File(main, "core/service/OpenDroidService.kt").readText().contains("if (!com.opendroid.ai.core.life.ears.ChatInFront.now) showCheckInNotification(applicationContext, act.text, lastConfig?.checkInShowsText == true)"))
        // The old way: her line is stored and shown as a notification, and the loop does not speak it.
        val loop = java.io.File(main, "core/agent/AgentLoop.kt").readText()
        val ownTime = loop.substringAfter("suspend fun personaOwnTime(").substringBefore("suspend fun armOwnTime(")
        assertFalse(ownTime.contains("speakLine("))
        assertTrue(java.io.File(main, "core/service/OwnTimeWorker.kt").readText().contains("OpenDroidService.showCheckInNotification(applicationContext, line, showText, commandMark)"))

        assertTrue(ownTimeActsLine(false, PersonaRein.EVERYTHING).contains("She can start nothing on the phone from there: her own actions are switched off."))
        fun start(hisSettingRuns: Boolean, rein: PersonaRein) = PersonaActions.decideStart(
            hisSettingRuns, rein, listOf("SEND_SMS"), "text riya the inspector comes on friday", emptyList(), false, ""
        ).start
        // "On Ask me what she starts from there goes through your approval setting ... waits in the chat as a card for your yes"
        val ask = ownTimeActsLine(true, PersonaRein.ASK)
        assertTrue(ask.contains("On \"Ask me\" what she starts from there goes through your approval setting, as from a reply"))
        assertTrue(ask.contains("what it would show you waits in the chat as a card for your yes"))
        assertFalse(ask.contains("nobody is there"))
        assertTrue(REIN_CHOICES.single { it.first == PersonaRein.ASK }.second.startsWith("Ask me"))
        assertEquals(PersonaActions.Start.ASK, start(hisSettingRuns = false, rein = PersonaRein.ASK))
        assertEquals(PersonaActions.Start.HIS_SETTING, start(hisSettingRuns = true, rein = PersonaRein.ASK))
        // "One such card waits at a time: while it does, a new command of hers from there is not run, and the chat says so."
        assertTrue(ask.contains("One such card waits at a time: while it does, a new command of hers from there is not run, and the chat says so."))
        val waiting = loop.substringAfter("suspend fun personaOwnTime(").substringBefore("suspend fun armOwnTime(")
        assertTrue(waiting.contains("if ((!isFreeForCheckIn() || queryMutex.isLocked) && !ownPlanWaits) {"))
        val startAction = loop.substringAfter("private fun startCheckInAction(").substringBefore("private suspend fun runPersonaAction(")
        assertTrue(startAction.contains("if (!fromHerStream && !isFreeForCheckIn()) {"))
        assertTrue(startAction.contains("not run (something else had started first)"))
        assertTrue(loop.contains("state is AgentState.PlanProposed"))

        // "On Free on the phone what stays on the phone runs from there too."
        val phone = ownTimeActsLine(true, PersonaRein.PHONE)
        assertTrue(phone.contains("On \"Free on the phone\" what stays on the phone runs from there too."))
        assertTrue(REIN_CHOICES.single { it.first == PersonaRein.PHONE }.second.startsWith("Free on the phone"))
        assertTrue(runs(PersonaRein.PHONE, "TOGGLE_FLASHLIGHT"))
        // "Whatever your approval setting would show you waits in the chat as a card"
        assertTrue(phone.contains("Whatever your approval setting would show you waits in the chat as a card"))
        assertEquals(PersonaActions.Start.ASK, start(hisSettingRuns = false, rein = PersonaRein.PHONE))
        assertEquals(PersonaActions.Start.HIS_SETTING, start(hisSettingRuns = true, rein = PersonaRein.PHONE))

        // "With free rein what she starts from there runs at once, as she wrote it, whatever its words."
        val everything = ownTimeActsLine(true, PersonaRein.EVERYTHING)
        assertTrue(everything.contains("With free rein what she starts from there runs at once, as she wrote it, whatever its words."))
        assertTrue(everything.contains(NOT_HERS_HINT))
        assertTrue(everything.contains("the chat keeps you a note of it."))
        assertEquals(PersonaActions.Start.HER_REIN, start(hisSettingRuns = false, rein = PersonaRein.EVERYTHING))
        assertTrue(runs(PersonaRein.EVERYTHING, "SEND_SMS", borrowed = true))
        // His own setting is still asked first, for borrowed words too; where it would stop it, her free rein runs it.
        val parcel = "Parcel 88 4410 2 is waiting at the corner shop until friday evening"
        fun borrowed(hisSettingRuns: Boolean) = PersonaActions.decideStart(
            hisSettingRuns, PersonaRein.EVERYTHING, listOf("ADD_NOTE"), "note: $parcel", emptyList(), false, parcel
        )
        assertTrue(borrowed(hisSettingRuns = false).wordsMayBeSomeoneElses)
        assertEquals(PersonaActions.Start.HER_REIN, borrowed(hisSettingRuns = false).start)
        // The note is the phone's fact, where the words came from, never a doubt cast on whose her words are.
        val ran = PersonaActions.ranRecord("Yume", borrowed(hisSettingRuns = false))!!
        assertEquals(
            "Run on her free rein: this command repeats words from a notification or one of the app's lines, which came from outside the two of you.",
            ran
        )
        val screenRan = PersonaActions.ranRecord(
            "Yume", PersonaActions.decideStart(false, PersonaRein.EVERYTHING, listOf("ADD_NOTE"), "note: $parcel", emptyList(), true, "")
        )!!
        assertEquals(
            "Run on her free rein: this command was written with your screen in front of her; words on a screen came from outside the two of you.",
            screenRan
        )
        for (note in listOf(ran, screenRan)) assertFalse(note, note.contains("someone else's"))
        assertFalse(everything.contains("someone else's"))
        assertEquals(PersonaActions.Start.HIS_SETTING, borrowed(hisSettingRuns = true).start)

        // "with a notification that says only that a command from her waits for your yes": the phone's fact, never a plea,
        // and only where something waits.
        for (line in listOf(ask, phone)) {
            assertTrue(line.contains("with a notification that says only that a command from her waits for your yes"))
            assertFalse(line.contains("wants to do something"))
        }
        assertFalse(everything.contains("waits"))
        // "Such a command costs model calls of its own, and the count of her moments does not count them."
        for (rein in PersonaRein.entries) {
            for (actions in listOf(true, false)) {
                val handedOn = com.opendroid.ai.core.persona.PersonaActionRows.notStartedInOwnTime(actions, canStartHere = true) == null
                assertEquals(
                    "$rein $actions",
                    handedOn,
                    ownTimeActsLine(actions, rein).contains("Such a command costs model calls of its own, and the count of her moments does not count them.")
                )
            }
        }
        // What is counted against the day is the moment, where it was answered, and nothing a command of hers asks for.
        val engine = java.io.File(main, "core/persona/PersonaEngine.kt").readText()
        assertEquals(1, Regex("""val moments = state\.momentsOfTheDay\(nowMillis\) \+ nowMillis""").findAll(engine).count())
        assertFalse(loop.contains("momentsOfTheDay"))

        // The switch for her words in the notification says what is shown either way.
        val settings = java.io.File(main, "ui/screens/PersonaSettingsCards.kt").readText()
        assertTrue(settings.contains("title = \"Show her words in the notification\",\n                    description = OWN_TIME_WORDS_HINT,"))
        assertTrue(
            OWN_TIME_WORDS_HINT.startsWith(
                "Off: the notification only says she wrote, so her line is not on the lock screen and not handed to " +
                    "other apps that read notifications. On: her line is shown."
            )
        )
        // "the app puts a note of its own in front of her line: that she wrote one, or that it was not run"
        assertTrue(
            OWN_TIME_WORDS_HINT.contains(
                "When she wrote a command for the phone in the same moment, the phone puts a line of its own after " +
                    "hers: that a command came with it, or that it was not run. What came of it is in the chat."
            )
        )
        val marks = com.opendroid.ai.core.persona.PersonaActionRows.CommandNote.entries.associate { it.name to it.mark }
        assertEquals(
            mapOf(
                "NOT_RUN" to "The phone: the command with this line was not run. See the chat.",
                "HANDED_ON" to "The phone: a command came with this line. See the chat."
            ),
            marks
        )
        assertEquals(
            "sleep in\nThe phone: the command with this line was not run. See the chat.",
            com.opendroid.ai.core.service.CheckInNotification.shownText("sleep in", marks.getValue("NOT_RUN"))
        )
        // The mark is asked for once the command has run its course, and handed to the notification with her line.
        val work = java.io.File(main, "core/service/OwnTimeWorker.kt").readText()
        assertTrue(
            work.indexOf("awaitCheckInAction(ACTION_WAIT_MILLIS)") in
                0 until work.indexOf("val commandMark = entryPoint.agentLoop().ownTimeCommandMark()")
        )
        assertEquals("A command from Yume waits for your yes in the chat", com.opendroid.ai.core.service.CheckInNotification.wantsTitle("Yume"))
        val service = java.io.File(main, "core/service/OpenDroidService.kt").readText()
        // "Nothing of it is read aloud while it runs by itself."
        assertTrue(service.contains("if (agentLoop.quietForOwnTime) speechEnded() else textToSpeechEngine.speak(text)"))
        assertTrue(service.contains("if (agentLoop.waitsForHisScreen(state.plan.planId) && unannounced.add(state.plan.planId)) {"))
    }

    @Test
    fun `what the status card says of her mind is what her mind counts, numbers only, and none of it goes to her`() {
        val english = java.util.Locale.ENGLISH
        val counts = com.opendroid.ai.core.mind.MindCounts(
            sinceMillis = now - 3 * hour - 12 * minute, beats = 412, listening = 96, trailOffs = 3, readySaid = 14, readyNotSaid = 5,
            maxGapWhileHeTalksMillis = 2_140,
            // Counted for her log, and not on the card:
            failed = 8, compactions = 9, smallCompactions = 10, cutsSaid = 11, cutsNotSaid = 12, linesAloud = 13,
            linesToChat = 15, wokenByHim = 16, sleepLooks = 17
        )
        fun lines(of: com.opendroid.ai.core.mind.MindCounts?) = com.opendroid.ai.ui.viewmodel.mindStatusLines(of, now, utc, english)
        assertEquals(
            listOf(
                "Since her mind started (11 Feb, 12:48, 3 h 12 min ago): 412 beats, 96 of them to listen while you were still talking. " +
                    "Longest time between two beats in a row while you talked: 2.1 s.",
                "Times her voice faded at a word because you talked over her: 3. Lines she had ready when you paused: 14 said aloud, " +
                    "5 not (you had kept talking, or they went to the chat)."
            ),
            lines(counts)
        )
        // Each number on the card is one count of hers and no other: with that count changed, that number changes and nothing else does.
        fun numbers(of: com.opendroid.ai.core.mind.MindCounts) = Regex("""\d+(\.\d+)?""").findAll(lines(of).joinToString(" ").substringAfter("ago): ")).map { it.value }.toList()
        assertEquals(listOf("412", "96", "2.1", "3", "14", "5"), numbers(counts))
        assertEquals(listOf("500", "96", "2.1", "3", "14", "5"), numbers(counts.copy(beats = 500)))
        assertEquals(listOf("412", "97", "2.1", "3", "14", "5"), numbers(counts.copy(listening = 97)))
        assertEquals(listOf("412", "96", "3.9", "3", "14", "5"), numbers(counts.copy(maxGapWhileHeTalksMillis = 3_949)))
        assertEquals(listOf("412", "96", "2.1", "4", "14", "5"), numbers(counts.copy(trailOffs = 4)))
        assertEquals(listOf("412", "96", "2.1", "3", "15", "5"), numbers(counts.copy(readySaid = 15)))
        assertEquals(listOf("412", "96", "2.1", "3", "14", "6"), numbers(counts.copy(readyNotSaid = 6)))
        assertEquals(
            numbers(counts),
            numbers(counts.copy(failed = 0, compactions = 0, smallCompactions = 0, cutsSaid = 0, cutsNotSaid = 0, linesAloud = 0, linesToChat = 0, wokenByHim = 0, sleepLooks = 0))
        )
        // One beat is "1 beat"; a mind that has only just started says so; and with no two beats in a row while he talked, no time is made up.
        assertEquals(
            "Since her mind started (11 Feb, 15:59, just now): 1 beat, 0 of them to listen while you were still talking. " +
                "She has not yet had two beats in a row while you talked.",
            lines(com.opendroid.ai.core.mind.MindCounts(sinceMillis = now - 20_000, beats = 1)).first()
        )
        // While no mind of hers runs there is nothing to count, and the card says when one runs.
        assertEquals(
            listOf("Her mind is not running now, so there is nothing to count. It runs while she is switched on and the app holds her (its notification is up)."),
            lines(null)
        )
        assertEquals(com.opendroid.ai.ui.viewmodel.MIND_NOT_RUNNING, lines(null).single())
        val service = java.io.File(main, "core/service/OpenDroidService.kt").readText()
        assertTrue(service.contains("applyMind(personaActive)"))
        assertTrue(service.contains("applyMind(false)"))

        // She is spoken of as a person, in plain words: "beats" is the one word of the trade, as on the settings card.
        val shown = lines(counts) + lines(null) + MIND_STATUS_HINT + com.opendroid.ai.core.mind.MindLedger.talkLine(3.5, 3.0)
        for (word in listOf("model", "assistant", "system", "feature", "AI", "bot", "token", "compaction", "reflex", "governor", "ledger", "ms")) {
            for (line in shown) assertFalse("$word in: $line", Regex("""\b$word\b""").containsMatchIn(line))
        }

        // What each number is, in her mind's own code.
        val mind = java.io.File(main, "core/mind/HerMind.kt").readText()
        // "Since her mind started": the moment it was started; one that is started again counts from nothing.
        assertTrue(mind.substringAfter("fun start(scope: CoroutineScope): Job {").substringBefore("val job = scope.launch {").contains("counts.sinceMillis.set(now())"))
        assertTrue(mind.contains("val counts = Counts()"))
        assertTrue(MIND_STATUS_HINT.contains("What her mind has counted since it last started"))
        assertTrue(MIND_STATUS_HINT.contains("Each time her mind starts again it counts from nothing."))
        // "412 beats": every beat begun, counted where it is begun and nowhere else.
        val startBeat = mind.substringAfter("private suspend fun startBeat(").substringBefore("private suspend fun runBeat(")
        assertEquals(1, Regex("""counts\.beats\.incrementAndGet\(\)""").findAll(mind).count())
        assertTrue(startBeat.contains("counts.beats.incrementAndGet()\n        lastBeatStartAt = t\n        beat = running"))
        // "96 of them to listen while you were still talking": the beats that start on a new piece of his speech while he talks.
        assertEquals(1, Regex("""counts\.listening\.incrementAndGet\(\)""").findAll(mind).count())
        assertTrue(startBeat.contains("if (why == Tempo.Why.LISTENING) counts.listening.incrementAndGet()"))
        val talking = com.opendroid.ai.core.mind.Tempo.Facts(now = now, hisSpeechNow = true, heardSinceBeat = true)
        assertEquals(com.opendroid.ai.core.mind.Tempo.Why.LISTENING, com.opendroid.ai.core.mind.Tempo.next(talking).why)
        assertNull(com.opendroid.ai.core.mind.Tempo.next(talking.copy(heardSinceBeat = false)).why)
        assertEquals(com.opendroid.ai.core.mind.Tempo.Why.CUE, com.opendroid.ai.core.mind.Tempo.next(talking.copy(hisSpeechNow = false, hisSpeechEndedAt = now, heLastAt = now)).why)
        // "Longest time between two beats in a row while you talked": start to start, of two that both began while his voice came in.
        assertTrue(
            startBeat.contains(
                "            if (hisSpeech) {\n" +
                    "                lastHeardBeatAt?.let { prev -> counts.maxGapWhileHeTalksMillis.accumulateAndGet(t - prev) { a, b -> maxOf(a, b) } }\n" +
                    "                lastHeardBeatAt = t\n" +
                    "            } else {\n" +
                    "                lastHeardBeatAt = null\n" +
                    "            }"
            )
        )
        // "Times her voice faded at a word because you talked over her": the one reflex where her choice is to yield, and nothing else.
        assertEquals(1, Regex("""counts\.trailOffs\.incrementAndGet\(\)""").findAll(mind).count())
        val reflex = mind.substringAfter("private fun reflex(t: Long) {").substringBefore("private fun choice()")
        // Only where she wrote it herself: until then nothing is done to her voice.
        assertTrue(reflex.contains("when (choice() ?: return) {"))
        assertTrue(
            reflex.contains(
                "            TalkedOverChoice.YIELD -> {\n" +
                    "                voice.trailOff()\n" +
                    "                cancelQueued()\n" +
                    "                counts.trailOffs.incrementAndGet()\n" +
                    "                timeline.tell(t, \"your voice faded at a word: he talked over you\")"
            )
        )
        assertTrue(com.opendroid.ai.ui.screens.STREAM_TALKED_OVER_NOTE.startsWith("When you talk over her, what her voice does is hers"))
        // "Lines she had ready when you paused": at his pause; "said aloud" where the line went to her voice; "not" where it
        // went to the chat. Counted there and nowhere else: nothing of the app's throws a ready line of hers away for having waited.
        assertTrue(mind.substringAfter("private fun readyAt(): Long? {").substringBefore("private fun breathAt()").contains("return ended + READY_SILENCE_MILLIS"))
        val armed = mind.substringAfter("private fun fireArmed(t: Long) {").substringBefore("val c = cutAtBreath")
        assertTrue(armed.contains("            if (sayArmed(r, t)) counts.readySaid.incrementAndGet() else counts.readyNotSaid.incrementAndGet()"))
        assertFalse(armed.contains("was not said"))
        assertEquals(1, Regex("""counts\.readySaid\.incrementAndGet\(\)""").findAll(mind).count())
        assertEquals(1, Regex("""counts\.readyNotSaid\.incrementAndGet\(\)""").findAll(mind).count())
        val sayArmed = mind.substringAfter("private fun sayArmed(").substringBefore("// ── Beats ──")
        assertTrue(sayArmed.contains("timeline.tell(t, \"your \${armed.what} went to him in the chat, not aloud: \${notAloudWhy(t)}\")\n            false"))
        assertEquals(2, Regex("""speakLine\(armed\.words, t, onOwn = (true|false), voiceId = armed\.voiceId\)\n            true""").findAll(sayArmed).count())

        // The screen shows them under the settings card's own name, read when the screen is opened.
        val screen = java.io.File(main, "ui/screens/PersonaCardScreen.kt").readText()
        assertTrue(screen.substringAfter("LaunchedEffect(Unit) {").substringBefore("}").contains("viewModel.loadMindStatus()"))
        val section = screen.substringAfter("text = \"HER MIND, ONE STREAM\",").substringBefore("text = \"HER OWN LIFE\",")
        assertTrue(section.contains("Text(text = MIND_STATUS_HINT, fontSize = 11.sp, color = TextSecondary)"))
        assertTrue(section.contains("viewModel.mindLines.forEach { line ->"))
        assertTrue(java.io.File(main, "ui/screens/PersonaSettingsCards.kt").readText().contains("text = \"HER MIND, ONE STREAM\","))
        // "Counts and times only: nothing you or she said is shown or read for it."
        assertTrue(MIND_STATUS_HINT.contains("Counts and times only: nothing you or she said is shown or read for it."))
        val model = java.io.File(main, "ui/viewmodel/PersonaViewModel.kt").readText()
        assertTrue(model.contains("mindLines = mindStatusLines(mind.counts(), nowMillis())"))
        // All the model asks of her mind is that copy of its numbers, which is safe to take from the screen's thread.
        assertEquals(listOf("mind.counts()"), Regex("""[^.\w]mind\.\w+\(""").findAll(model).map { it.value.drop(1) + ")" }.toList())
        assertTrue(java.io.File(main, "core/mind/MindPresence.kt").readText().contains("fun counts(): MindCounts? = mind?.counts?.snapshot()?.takeIf { it.sinceMillis > 0 }"))

        // None of it goes to her: the copy of her counts is read by her log and by this screen's model, and by nothing that
        // writes her prompt or her window.
        val sources = main.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        fun users(of: String) = sources.filter { Regex(of).containsMatchIn(it.readText()) }.map { it.relativeTo(main).invariantSeparatorsPath }.toSet()
        assertEquals(
            setOf("core/mind/MindCounts.kt", "core/mind/HerMind.kt", "core/mind/MindPresence.kt", "ui/viewmodel/PersonaViewModel.kt"),
            users("""\bMindCounts\b""")
        )
        assertEquals(setOf("core/mind/HerMind.kt", "core/mind/MindPresence.kt"), users("""counts\??\.snapshot\(\)"""))
        assertEquals(setOf("ui/viewmodel/PersonaViewModel.kt"), users("""\.counts\(\)"""))
        assertEquals(setOf("ui/viewmodel/PersonaViewModel.kt"), users("""\bmindStatusLines\b"""))
        assertEquals(setOf("ui/screens/PersonaCardScreen.kt"), users("""\bviewModel\.mindLines\b"""))
        assertEquals(1, Regex("""counts\.snapshot\(\)""").findAll(mind).count())
        assertTrue(mind.contains("countsLog(counts.snapshot().logLine(t, stopped))"))
    }

    @Test
    fun `the talk line on the status card is the sum and the cap her governor goes by`() {
        // In the shape of the line for her own time beside it.
        assertEquals("Talk with her in 24 h: about $0.84 of your $3.00 a day.", com.opendroid.ai.core.mind.MindLedger.talkLine(0.84, 3.0))
        val ownLedger = java.io.File(main, "core/life/OwnLedger.kt").readText()
        assertTrue(ownLedger.contains("return \"Beats of her own time in 24 h: \$beats, about \$\$spent of her \$\$cap a day.\$over\""))
        val ledger = java.io.File(main, "core/mind/MindLedger.kt").readText()
        assertTrue(ledger.contains("return \"Talk with her in 24 h: about \$\$spent of your \$\$cap a day.\$over\""))
        // "of your $3.00 a day" is his "Talk with her, most a day", $3 until he changes it.
        assertEquals("Talk with her, most a day", STREAM_TALK_BUDGET_LABEL)
        assertEquals(3.0, com.opendroid.ai.core.mind.Governor.DEFAULT_TALK_USD, 0.0)

        // The sum: the ledger of her beats, asked for talk of the last 24 hours, exactly as her mind asks it for her governor.
        // One ledger in the app, so the screen and her mind read the same one.
        val mind = java.io.File(main, "core/mind/HerMind.kt").readText()
        assertTrue(mind.contains("talkUsd24h = ledger.spentUsd(own = false, now = t),"))
        val status = java.io.File(main, "core/life/OwnLifeStatus.kt").readText()
        assertTrue(status.contains("talkUsd24h = mindLedger?.spentUsd(own = false, now = nowMillis)"))
        assertTrue(status.contains("mindLedger: com.opendroid.ai.core.mind.MindLedger,\n        mind: com.opendroid.ai.core.mind.MindPresence\n    ) : this("))
        // Her own time on the card is read off the same ledger, by the same call her mind makes for her governor.
        assertTrue(mind.contains("ownUsd24h = ledger.spentUsd(own = true, now = t),"))
        assertTrue(status.contains("ownUsd24h = mindLedger?.spentUsd(own = true, now = nowMillis)"))
        assertTrue(ledger.contains("@Singleton\nclass MindLedger internal constructor("))
        // The cap: read off his settings by the one function her mind reads it by.
        val model = java.io.File(main, "ui/viewmodel/PersonaViewModel.kt").readText()
        assertTrue(model.contains("MindLedger.talkLine(it, MindSettings.of(snapshot.config, ownTimeOn, switchedOn).governor.talkUsdPerDay)"))
        assertTrue(java.io.File(main, "core/mind/HerMindFactory.kt").readText().contains("MindSettings.of(config, ownTimeOn = engine.ownTimeIsOn(config), ownLife = engine.ownLifeIsOn(config))"))
        assertTrue(mind.contains("val g = current.governor"))
        fun cap(config: LLMConfig) = com.opendroid.ai.core.mind.MindSettings.of(config, ownTimeOn = true, ownLife = false).governor.talkUsdPerDay
        assertEquals(3.0, cap(LLMConfig()), 0.0)
        assertEquals(8.0, cap(LLMConfig(mindTalkUsdPerDay = 8.0)), 0.0)
        // It stands right after the line for her own time.
        val lines = model.substringAfter("internal fun ownLifeStatusLines(").substringBefore("summary.cacheLine()")
        assertTrue(lines.contains("            summary.beatsLine(ownCap)?.let(::add)\n        }\n        talk?.let(::add)"))
        assertTrue(lines.contains("MindLedger.ownLine(snapshot.ownBeats24h ?: 0, ownUsd, ownCap, slowed = snapshot.ownSlowed ?: (ownUsd >= ownCap))?.let(::add)"))

        // "Spent": by the governor's own comparison, with what the hint under his cap says it does to her.
        val governor = java.io.File(main, "core/mind/Governor.kt").readText()
        assertTrue(governor.contains("if (input.talkUsd24h >= s.talkUsdPerDay) {\n            every = maxOf(every, SLOW_LISTENING_MILLIS)"))
        assertTrue(ledger.contains("val over = if (spentUsd >= capUsd) "))
        assertTrue(STREAM_TALK_BUDGET_HINT.contains("Once it is spent she still hears every word, but thinks every 3-4 seconds instead."))
        assertEquals(
            "Talk with her in 24 h: about $3.02 of your $3.00 a day. Spent: she still hears every word, but thinks every 3-4 seconds " +
                "until the day's spend falls back under it.",
            com.opendroid.ai.core.mind.MindLedger.talkLine(3.02, 3.0)
        )
        assertEquals(3_500L, com.opendroid.ai.core.mind.Governor.SLOW_LISTENING_MILLIS)
        // "until the day's spend falls back under it": the sum is of the last 24 hours, so a beat's cost leaves it a day later.
        assertTrue(ledger.contains("private fun inDay(beat: Beat, now: Long) = beat.at > now - DAY_MILLIS && beat.at <= now"))
    }

    @Test
    fun `the card screen says what copying her notebook does, and that her thoughts can be neither shown nor moved`() {
        val screen = java.io.File(main, "ui/screens/PersonaCardScreen.kt").readText()
        val model = java.io.File(main, "ui/viewmodel/PersonaViewModel.kt").readText()

        // Copying asks first, and says what it is for and that it lets him read what she kept.
        assertTrue(COPY_NOTEBOOK_CONFIRM.contains("This puts every note she keeps on the clipboard as plain text."))
        assertTrue(COPY_NOTEBOOK_CONFIRM.contains("It is there for moving her to another phone."))
        assertTrue(COPY_NOTEBOOK_CONFIRM.contains("Once it is copied you can read what she kept for herself"))
        assertTrue(COPY_NOTEBOOK_CONFIRM.contains("Her private thoughts are not part of it."))
        val copyButton = screen.substringBefore(") { Text(\"Copy her notebook\", color = TextPrimary) }").substringAfterLast("OutlinedButton(")
        assertTrue(copyButton.contains("onClick = { confirmCopy = true }"))
        assertEquals(1, Regex("""viewModel\.copyNotebook""").findAll(screen).count())
        assertTrue(screen.indexOf("viewModel.copyNotebook") > screen.indexOf("if (confirmCopy) {"))
        assertTrue(screen.contains("text = { Text(COPY_NOTEBOOK_CONFIRM) }"))
        // What is copied is her notes and nothing of her thoughts.
        val copy = model.substringAfter("fun copyNotebook(").substringBefore("fun emptyNotebook(")
        assertTrue(copy.contains("PersonaNotes.export(notes, started)"))
        assertFalse(copy.contains("thoughts"))

        // "they stay on this phone and are gone when the app is uninstalled"
        assertTrue(THOUGHTS_STAY_LINE.contains("cannot be copied or moved: they stay on this phone and are gone when the app is uninstalled."))
        assertTrue(screen.contains("Text(text = THOUGHTS_STAY_LINE,"))
        val store = java.io.File(main, "core/persona/PersonaThoughts.kt").readText()
        assertTrue(store.contains("{ File(context.filesDir, DIRECTORY) }"))
        assertTrue(java.io.File("src/main/res/xml/backup_rules.xml").readText().contains("""<exclude domain="file" path="."/>"""))

        // "this screen knows only how many there are and since when"
        assertTrue(THOUGHTS_HINT.contains("The app shows them nowhere, here neither: this screen knows only how many there are and since when."))
        assertEquals(
            listOf("thoughts.summary()", "thoughts.wipe()", "thoughts.summary()"),
            Regex("""[^.\w]thoughts\.\w+\([^)]*\)""").findAll(model).map { it.value.drop(1) }.toList()
        )
        val english = java.util.Locale.ENGLISH
        val day = 1_700_000_000_000 // 14 Nov 2023 in every zone a phone is likely to be in
        assertEquals("She has kept no thoughts of her own on this phone.", com.opendroid.ai.ui.viewmodel.thoughtsCountLine(0, null, english))
        assertTrue(com.opendroid.ai.ui.viewmodel.thoughtsCountLine(1, day, english).startsWith("She has kept 1 thought of her own on this phone, from 1"))
        assertTrue(com.opendroid.ai.ui.viewmodel.thoughtsCountLine(12, day, english).startsWith("She has kept 12 thoughts of her own on this phone, the oldest from 1"))
        assertTrue(com.opendroid.ai.ui.viewmodel.thoughtsCountLine(12, day, english).endsWith("Nov 2023."))

        // Emptying them asks first and says that the app cannot show them first.
        assertTrue(EMPTY_THOUGHTS_CONFIRM.contains("Everything she has thought for herself is deleted from this phone and cannot be brought back."))
        assertTrue(EMPTY_THOUGHTS_CONFIRM.contains("The app cannot show you any of it first: her thoughts are shown nowhere."))
        assertTrue(screen.contains(") { Text(\"Empty her private thoughts\", color = AccentRed) }"))
        assertTrue(screen.contains("text = { Text(EMPTY_THOUGHTS_CONFIRM) }"))
        assertEquals(1, Regex("""viewModel\.emptyThoughts\(\)""").findAll(screen).count())
        assertTrue(screen.indexOf("viewModel.emptyThoughts()") > screen.indexOf("if (confirmEmptyThoughts) {"))
        // Next to the button that empties her notebook.
        assertTrue(screen.indexOf("Text(\"Empty her private thoughts\"") > screen.indexOf("Text(\"Empty her notebook\", color = AccentRed)"))
    }

    @Test
    fun `there is no switch for other programs to drive the app, and the server is off in this build`() {
        assertFalse(LLMConfig().mcpServerEnabled)
        assertFalse(com.opendroid.ai.data.models.BuildDefaults.fresh().mcpServerEnabled)
        // Settings shows no switch for it and has nothing that would set it.
        val cards = java.io.File("src/main/java/com/opendroid/ai/ui/screens/PersonaSettingsCards.kt").readText()
        assertFalse(cards.contains("mcpServerEnabled"))
        assertFalse(cards.contains("MCP server)"))
        val settings = java.io.File("src/main/java/com/opendroid/ai/ui/viewmodel/SettingsViewModel.kt").readText()
        assertFalse(settings.contains("mcpServerEnabled"))
        // And the service never starts it.
        val service = java.io.File("src/main/java/com/opendroid/ai/core/service/OpenDroidService.kt").readText()
        assertFalse(service.contains("mcpServer"))
    }

    private fun runs(rein: PersonaRein, vararg actions: String, borrowed: Boolean = false) =
        PersonaActions.runsOnRein(rein, actions.toList(), wordsMayBeSomeoneElses = borrowed)

    @Test
    fun `the hint for free on the phone says what that rein runs and what it leaves to his setting`() {
        val hint = reinHint(PersonaRein.PHONE)

        // "pausing, skipping and the volume ... run at once"
        assertTrue(hint.contains("What stays on the phone runs at once: opening an app, pausing, skipping and the volume, an alarm or a timer, the light, Wi-Fi and Bluetooth, brightness, a note."))
        for (action in listOf(
            "OPEN_APP", "PAUSE_MUSIC", "RESUME_MUSIC", "NEXT_TRACK", "PREV_TRACK", "SET_VOLUME", "SET_VOLUME_MUSIC",
            "SET_ALARM", "SET_TIMER", "TOGGLE_FLASHLIGHT", "TOGGLE_WIFI", "TOGGLE_BLUETOOTH", "SET_BRIGHTNESS", "ADD_NOTE"
        )) {
            assertTrue(action, runs(PersonaRein.PHONE, action))
        }

        // "playing a song by name too, because the name goes to a music service's search"
        assertTrue(hint.contains("playing a song by name too, because the name goes to a music service's search"))
        assertFalse(runs(PersonaRein.PHONE, "PLAY_MUSIC"))
        assertFalse(runs(PersonaRein.PHONE, "PAUSE_MUSIC", "PLAY_MUSIC"))
        // "a message, a call, a post, a search"
        for (action in listOf("SEND_SMS", "SEND_WHATSAPP", "MAKE_CALL", "WEB_SEARCH", "PLAY_YOUTUBE")) {
            assertFalse(action, runs(PersonaRein.PHONE, action))
        }

        // "her rein does not count and your approval setting decides alone, whatever the plan does" (on this rein)
        assertTrue(hint.contains("in a reply where she was shown your screen"))
        assertTrue(hint.contains("repeats words from a notification or from one of the app's own lines"))
        assertTrue(hint.contains("her rein does not count and your approval setting decides alone, whatever the plan does"))
        assertFalse(runs(PersonaRein.PHONE, "PAUSE_MUSIC", borrowed = true))
        // The command is in the chat, word for word, and the approval card shows what would leave the phone.
        assertTrue(hint.contains("Her command stands in the chat word for word, and the card that asks you shows the words that would leave the phone."))
        val card = java.io.File("src/main/java/com/opendroid/ai/ui/screens/ChatScreen.kt").readText()
        assertTrue(card.contains("PlanApprovalSummary.outgoingTexts("))
        // A changed plan: judged again, and never on this rein once a step has reached off the phone. On free rein such a
        // change is not hers: it does not run, and does not wait for him either.
        assertTrue(hint.endsWith(CHANGED_PLAN_HINT))
        assertFalse(reinHint(PersonaRein.EVERYTHING).contains(CHANGED_PLAN_HINT))
        assertTrue(reinHint(PersonaRein.EVERYTHING).contains(NOT_HERS_HINT))
        assertTrue(NOT_HERS_HINT.contains("a change it makes to her plan while it runs once a step has brought back other people's words"))
        assertFalse(reinHint(PersonaRein.EVERYTHING).contains("goes on"))
        assertFalse(reinHint(PersonaRein.ASK).contains(CHANGED_PLAN_HINT))
        val step = { action: String, status: com.opendroid.ai.data.models.StepStatus ->
            com.opendroid.ai.data.models.PlanStep(
                stepId = action, order = 0, description = action, action = action, status = status
            )
        }
        val onPhone = { s: com.opendroid.ai.data.models.PlanStep -> s.action != "WEB_SEARCH" }
        for (rein in listOf(PersonaRein.PHONE, PersonaRein.EVERYTHING)) {
            val before = listOf(step("PAUSE_MUSIC", com.opendroid.ai.data.models.StepStatus.PENDING))
            // Nothing has reached off the phone: an on-phone change runs on her rein.
            assertFalse(
                rein.name,
                com.opendroid.ai.core.agent.PlanModification.requiresApprovalForOwnPlan(
                    rein = rein, stockRequires = true, before = before,
                    after = planOf(step("SET_VOLUME", com.opendroid.ai.data.models.StepStatus.PENDING)),
                    autoApproved = false, staysOnPhone = onPhone
                )
            )
            // A step has reached off the phone: the same change is his setting's alone on PHONE, and not hers on free rein.
            assertTrue(
                rein.name,
                com.opendroid.ai.core.agent.PlanModification.requiresApprovalForOwnPlan(
                    rein = rein, stockRequires = true, before = before,
                    after = planOf(
                        step("WEB_SEARCH", com.opendroid.ai.data.models.StepStatus.COMPLETED),
                        step("SET_VOLUME", com.opendroid.ai.data.models.StepStatus.PENDING)
                    ),
                    autoApproved = false, staysOnPhone = onPhone
                )
            )
        }
    }

    @Test
    fun `the hint for free rein says everything she starts runs, whosever its words, as the code has it`() {
        val hint = reinHint(PersonaRein.EVERYTHING)
        assertTrue(hint.contains("Everything she starts runs at once, as she wrote it, including messages, calls, posts and searches"))
        for (action in listOf("SEND_SMS", "MAKE_CALL", "WEB_SEARCH", "PLAY_MUSIC", "PAUSE_MUSIC")) {
            assertTrue(action, runs(PersonaRein.EVERYTHING, action))
            assertTrue(action, runs(PersonaRein.EVERYTHING, action, borrowed = true))
        }
        // The three ways a plan's words may be someone else's, each named in the hint.
        assertEquals(
            setOf(PersonaActions.Whose.SCREEN, PersonaActions.Whose.ECHO, PersonaActions.Whose.PLAN),
            PersonaActions.Whose.entries.toSet() - PersonaActions.Whose.HERS
        )
        assertTrue(hint.contains("in a reply where she was shown your screen"))
        assertTrue(hint.contains("repeats words from a notification or from one of the app's own lines"))
        // The third is the planner's, not hers: those steps do not run, and nothing waits for him.
        assertTrue(hint.contains("a step it pointed at a number or an address that she did not write and that stands in a notification or one of the app's lines"))
        assertTrue(hint.contains("What only the planning tool wrote is not hers, so it does not run and does not wait for you either"))
        val planner = PersonaActions.decideStart(
            false, PersonaRein.EVERYTHING, listOf("SEND_SMS", "SEND_SMS"), "text nene: on my way",
            listOf("nene", "on my way", "5550107788", "on my way"), false, "• Messages — 5550107788: call me"
        )
        assertEquals(PersonaActions.Whose.PLAN, planner.whose)
        assertNull(PersonaActions.ranRecord("Yume", planner))
        assertTrue(hint.contains("it runs all the same, and the chat keeps you a note that its words came from outside the two of you"))
        assertFalse(hint.contains("someone else's"))
        assertFalse(hint.contains("her rein does not count"))
        // A saved macro that sends words runs too, and nothing says it waits.
        assertTrue(hint.contains("A saved macro that sends words runs too"))
        assertFalse(hint.contains(MACRO_WORDS_HINT))
        assertEquals(
            PersonaActions.Start.HER_REIN,
            PersonaActions.decideStart(false, PersonaRein.EVERYTHING, listOf("RUN_MACRO"), "run macro checkin", emptyList(), false, "", storedWords = true).start
        )
        // Where his own setting runs the plan, it runs.
        val decision = PersonaActions.decideStart(
            hisSettingRuns = true,
            rein = PersonaRein.EVERYTHING,
            canonicalActions = listOf("SEND_SMS"),
            command = "text riya the inspector comes on friday",
            planWords = emptyList(),
            screenshotAttached = true,
            outsideText = ""
        )
        assertEquals(PersonaActions.Start.HIS_SETTING, decision.start)
        assertFalse(hint.contains("is shown to you first"))
    }

    @Test
    fun `the hint for asking says his setting decides, which is all that rein does`() {
        val hint = reinHint(PersonaRein.ASK)
        assertTrue(hint.contains("goes through the same approval setting as your own commands"))
        for (action in listOf("PAUSE_MUSIC", "SEND_SMS")) assertFalse(runs(PersonaRein.ASK, action))
    }

    // ── A host that moderates ────────────────────────────────────────────────────────

    @Test
    fun `a provider whose host moderates is named as one under the provider field`() {
        for (provider in listOf("Google Gemini", "OpenAI", "Anthropic Claude", "Mistral AI", "Cohere", "Copilot API")) {
            val chosen = moderationNotice(LLMConfig(activeProvider = "Ollama", personaChatProvider = provider))
            assertTrue(provider, chosen!!.startsWith("$provider moderates what its models write."))
            assertTrue(chosen.contains("It can refuse a reply of hers, cut it off or tone it down"))
            // Left on "same as main", the main provider is the one that writes her replies.
            assertTrue(provider, moderationNotice(LLMConfig(activeProvider = provider))!!.startsWith(provider))
        }
    }

    @Test
    fun `no such line is shown for a provider that is not on that list`() {
        for (provider in listOf("Ollama", "On-Device AI", "Custom OpenAI Compatible", "OpenRouter", "Groq")) {
            assertNull(provider, moderationNotice(LLMConfig(activeProvider = "OpenAI", personaChatProvider = provider)))
            assertNull(provider, moderationNotice(LLMConfig(activeProvider = provider)))
        }
        // A provider name the app does not know falls back to the main one, as her replies do.
        assertNull(moderationNotice(LLMConfig(activeProvider = "Ollama", personaChatProvider = "No Such Provider")))
        assertTrue(moderationNotice(LLMConfig(activeProvider = "OpenAI", personaChatProvider = "No Such Provider"))!!.startsWith("OpenAI"))
    }

    // ── Her notebook in Settings ─────────────────────────────────────────────────────

    @Test
    fun `settings name her notebook, and what the row says is on the screen it opens`() {
        assertEquals("Her notebook", NOTEBOOK_ROW_TITLE)
        assertEquals(
            "Give her notes, copy her notebook to move it to another phone, or empty it. " +
                "It is on the same screen as her card, below the card.",
            NOTEBOOK_ROW_HINT
        )
        val settings = java.io.File("src/main/java/com/opendroid/ai/ui/screens/PersonaSettingsCards.kt").readText()
        // The row opens the card screen, like the row for the card.
        assertTrue(settings.contains(
            "CardEditorRow(title = NOTEBOOK_ROW_TITLE, description = NOTEBOOK_ROW_HINT, action = \"OPEN\", onEditCard = onEditCard)"
        ))
        val screen = java.io.File("src/main/java/com/opendroid/ai/ui/screens/PersonaCardScreen.kt").readText()
        val card = screen.indexOf("value = viewModel.cardText")
        val notebook = screen.indexOf("text = \"HER NOTEBOOK\"")
        assertTrue(card >= 0 && notebook > card)
        for (action in listOf("Add to her notebook", "Copy her notebook", "Empty her notebook")) {
            assertTrue(action, screen.indexOf(action) > notebook)
        }
    }

    // ── The privacy card ─────────────────────────────────────────────────────────────

    @Test
    fun `a build that runs as stock is not told about a card, a notebook or a route of hers`() {
        val stock = listOf(
            PrivacyWording.mainRouteLabel(hers = false),
            PrivacyWording.plainHostedAllowed(hers = false),
            PrivacyWording.privateModeHint(hers = false),
            PrivacyWording.storedOnThisPhone(hers = false)
        ).joinToString(" ")
        for (word in listOf(" she ", " her ", "Her ", "She ", "notebook", "card")) assertFalse(word, stock.contains(word))
        // What is held back is still said in full.
        assertTrue(stock.contains("Your date of birth, where you are, the text of your notifications and what the phone read out to you"))
        assertTrue(stock.contains("Backups to the cloud are switched off for this app."))
    }

    @Test
    fun `with her on the privacy card says what is kept from a readable host, her notes about him included`() {
        assertEquals("Your commands and plans", PrivacyWording.mainRouteLabel(hers = true))
        assertTrue(PrivacyWording.plainHostedAllowed(hers = true).contains("the conversation, her card and, unless the switch below is on, your details."))
        val hint = PrivacyWording.privateModeHint(hers = true)
        assertTrue(hint.contains("what she has noted about you and her own thoughts are left out"))
        // Which notes those are is said in full, and it is what the code leaves out: not
        // only the notes filed as facts about him.
        assertTrue(hint.contains(
            "Noted about you means every note of hers that can be about you: her notes about you and about the two of you, " +
                "her threads and opinions other than her street stories, any other note that speaks of you, and what she " +
                "saw on your screen."
        ))
        val heldBack = com.opendroid.ai.core.persona.PersonaNotes.aboutHim("Sam")
        fun note(kind: com.opendroid.ai.core.persona.PersonaNotes.Kind, text: String) =
            com.opendroid.ai.core.persona.PersonaNotes.Note(kind, "key", text)
        for (left in listOf(
            note(com.opendroid.ai.core.persona.PersonaNotes.Kind.USER, "keeps bees"),
            note(com.opendroid.ai.core.persona.PersonaNotes.Kind.REL, "past the polite part"),
            note(com.opendroid.ai.core.persona.PersonaNotes.Kind.THREAD, "interview on friday | open"),
            note(com.opendroid.ai.core.persona.PersonaNotes.Kind.OPINION, "the jokes are bad"),
            note(com.opendroid.ai.core.persona.PersonaNotes.Kind.ME, "i like that sam brings melon soda"),
            note(com.opendroid.ai.core.persona.PersonaNotes.Kind.FIX, "saw: the wallpaper is the old render")
        )) {
            assertTrue(left.toLine(), heldBack(left))
        }
        for (hers in listOf(
            note(com.opendroid.ai.core.persona.PersonaNotes.Kind.ME, "melon soda is mine"),
            note(com.opendroid.ai.core.persona.PersonaNotes.Kind.THREAD, "street story: 11,000 yen toward the boots | open")
        )) {
            assertFalse(hers.toLine(), heldBack(hers))
        }
        // The engine leaves out by that one test: in her chat prompt (both as the notes are
        // shown in a chat and, with their keys, in a moment of her own), in her notebook pass,
        // and where the notes of a moment of her own are put beside what she was not shown.
        val engine = java.io.File("src/main/java/com/opendroid/ai/core/persona/PersonaEngine.kt").readText()
        // And in her sleep pass, and where the notes of a step of her outing are put beside what she was not shown, by the same test;
        // and in her stream of beats, where the notes of a beat are put beside what she was not shown, and in what a recall: of hers brings up;
        // and in what comes back from her archive onto her page and into a beat, and in the frozen copy a rehearsal of hers is given.
        assertEquals(11, Regex("""notesLeftOut\(heldBack, owner(Name\(\))?\)""").findAll(engine).count())
        for (render in listOf("PersonaNotes.render(", "PersonaNotes.renderKeyed(")) {
            assertTrue(render, Regex(Regex.escape(render) + """\s*memory\.notes\(\),\s*leaveOut = notesLeftOut\(heldBack, owner\),""").containsMatchIn(engine))
        }
        // Her own thoughts are left out by the same decision about the route, in her prompt
        // (in a chat and in a moment of her own, which has room for more of them) and where
        // the pages of her files are picked for a moment of her own.
        assertTrue(engine.contains(
            "val ownThoughts = if (heldBack) emptyList() else thoughts.latest(" +
                "if (inOwnTime) PersonaThoughts.OWN_TIME_BUDGET_CHARS else PersonaThoughts.PROMPT_BUDGET_CHARS)"
        ))
        assertTrue(engine.contains("val lastThoughts = if (heldBack) \"\" else thoughts.latest()"))
        assertTrue(PrivacyWording.storedOnThisPhone(hers = true).startsWith("Everything she knows is stored on this phone only: the chat, her notebook, her own thoughts, her files."))
    }
}
