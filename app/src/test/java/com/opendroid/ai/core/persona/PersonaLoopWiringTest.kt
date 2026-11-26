package com.opendroid.ai.core.persona

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * How the loop is wired while she is the one who talks: his talk stays hers, and what
 * she starts never vanishes.
 *
 * The decisions themselves are pure functions with tests of their own
 * (MessageShapeTest, PlanModificationTest, PersonaActionRowsTest, PlanReplyParsingTest).
 * The loop that calls them needs a phone to run, so these tests read its source and
 * fail when a call is dropped or moved to where it no longer holds.
 */
class PersonaLoopWiringTest {

    private val loop = File("src/main/java/com/opendroid/ai/core/agent/AgentLoop.kt").readText()

    private fun function(name: String, next: String): String {
        val body = loop.substringAfter(name, "")
        assertTrue("$name not found", body.isNotEmpty())
        assertTrue("$next not found after $name", body.contains(next))
        return body.substringBefore(next)
    }

    private val processQueryLocked = function("private suspend fun processQueryLocked(", "private suspend fun notePersonaPlanLeftAtGate(")
    private val notePersonaPlanLeftAtGate = function("private suspend fun notePersonaPlanLeftAtGate(", "private suspend fun savePersonaPlanLeftGateRow(")
    private val savePersonaPlanLeftGateRow = function("private suspend fun savePersonaPlanLeftGateRow(", "private suspend fun routeWhilePersonaTalks(")
    private val routeWhilePersonaTalks = function("private suspend fun routeWhilePersonaTalks(", "private suspend fun executeAliasDirect(")
    private val executeSimpleQuery = function("private suspend fun executeSimpleQuery(", "private suspend fun savePersonaCommandNotRun(")
    private val savePersonaCommandNotRun = function("private suspend fun savePersonaCommandNotRun(", "private suspend fun generatePlan(")
    private val generatePlan = function("private suspend fun generatePlan(", "suspend fun personaOwnTime(")
    private val runPersonaAction = function("private suspend fun runPersonaAction(", "private suspend fun savePersonaCommandRow(")
    private val fallbackOrError = function("private suspend fun fallbackOrError(", "override fun approveProposedPlan(")
    private val rejectProposedPlan = function("override fun rejectProposedPlan() {", "override fun forgetSession(")
    private val executePlanLoop = function("private suspend fun executePlanLoop(", "private suspend fun endPersonaPlanNeeding(")
    private val endPersonaPlanNeeding = function("private suspend fun endPersonaPlanNeeding(", "private suspend fun pauseForRetry(")
    private val parkedForApproval = function("private suspend fun parkedForApproval(", "private suspend fun recordPersonaReinChange(")
    private val recordPersonaReinChange = function("private suspend fun recordPersonaReinChange(", "private data class NeedsInputRetry(")
    private val cancelCurrentTask = function("override fun cancelCurrentTask(record: Boolean) {", "private suspend fun resolveStaleProposedPlan(")

    // ── Routing ──────────────────────────────────────────────────────────────────────

    @Test
    fun `with her on the message is sorted on the phone before any stock routing is reached`() {
        val handOver = processQueryLocked.indexOf("if (persona.isActive(routeConfig)) {")
        assertTrue(handOver >= 0)
        val branch = processQueryLocked.substring(handOver).substringBefore("}")
        assertTrue(branch.contains("routeWhilePersonaTalks(userMsg, query, context, sessionId, routeConfig, isMultiStep)"))
        assertTrue(branch.contains("return"))
        // Every stock shortcut and the stock sort stand after that return.
        for (stock in listOf(
            "AliasResolver.resolveContextual(", "AliasResolver.resolve(query)", "AliasResolver.isAlarmRequest(query)",
            "AliasResolver.isTimerRequest(query)", "AliasResolver.isReadAndRememberRequest(query)",
            "AliasResolver.isRecallMemoryRequest(query)", "intentClassifier.sort("
        )) {
            assertTrue(stock, processQueryLocked.indexOf(stock) > handOver)
        }
    }

    @Test
    fun `her routing never asks a model and never runs the stock shortcuts that take talk for a command`() {
        val route = routeWhilePersonaTalks
        assertTrue(route.contains("IntentClassifier.shapeWhilePersonaTalks("))
        for (stock in listOf(
            "intentClassifier.sort(", "requiresAction(", "getActiveProvider", "AliasResolver.resolve(",
            "isRecallMemoryRequest", "isReadAndRememberRequest", "isAlarmRequest", "isTimerRequest"
        )) {
            assertFalse(stock, route.contains(stock))
        }
        // Talk and a screen question are hers; a command goes to the planner or, where
        // the route policy refuses the planner, to her with the reason.
        assertTrue(route.contains("MessageShape.Talk, MessageShape.ScreenTalk -> executeSimpleQuery(userMsg, sessionId, context)"))
        assertTrue(route.contains("is MessageShape.Shortcut -> executeAliasDirect(shape.hint, query, context, sessionId)"))
        assertTrue(route.contains("IntentClassifier.handling(config, personaActive = true, isCommand = true)"))
        assertTrue(route.contains("MessageHandling.PLAN -> generatePlan(userMsg, context, sessionId)"))
        assertTrue(route.contains("else -> executeSimpleQuery(userMsg, sessionId, context, plannerRefused = true)"))
    }

    @Test
    fun `a screen question goes to her only with a screenshot her model is really given`() {
        assertTrue(
            routeWhilePersonaTalks.contains(
                "screenshotReachesHer = userMsg.imageBase64 != null && persona.chatSeesImages(config)"
            )
        )
    }

    // ── The planner did not produce a plan ───────────────────────────────────────────

    @Test
    fun `a question from the planner or an unreadable answer reaches her reply as a note`() {
        val failed = generatePlan.substringAfterLast("} catch (e: Exception) {")
        assertTrue(failed.contains("fallbackOrError("))
        assertTrue(failed.contains("plannerNote = if (planStarted) null else plannerNoteFor(e),"))
        assertTrue(fallbackOrError.contains("plannerNote: String? = null"))
        assertTrue(
            fallbackOrError.contains(
                "executeSimpleQuery(userMsg, sessionId, context, plannerNote = plannerNote, planBrokeOff = planBrokeOff)"
            )
        )
        // A plan that is only talk reaches her too, with a fixed sentence when it held no words.
        val talkOnly = generatePlan.substringAfter("if (persona.isActive(config) && isTalkOnlyPlan(plan)) {").substringBefore("return")
        assertTrue(talkOnly.contains("plannerNote = talkOnlyText(plan) ?: PLANNER_TALK_ONLY_NOTE"))
        // With her on, an alias found inside the sentence does not run on the way.
        val alias = fallbackOrError.substringAfter("if (!persona.isActive()) {").substringBefore("try {")
        assertTrue(alias.contains("AliasResolver.resolve(userMsg.text)"))
        assertTrue(alias.contains("executeAliasDirect(alias, userMsg.text, context, sessionId)"))
        assertEquals(1, Regex("""executeAliasDirect\(""").findAll(fallbackOrError).count())
    }

    // ── Her reply while it streams ───────────────────────────────────────────────────

    @Test
    fun `the bubble, the stopped partial and the failed partial all hold the cleaned view`() {
        val chat = executeSimpleQuery
        val stream = chat.substringAfter("stream.collect { chunk ->").substringBefore("} catch (streamError: CancellationException)")
        assertTrue(stream.contains("PersonaActionRows.shownSoFar(currentReplyText)"))
        assertTrue(stream.contains("if (personaOn && com.opendroid.ai.core.persona.PersonaActionRows.shownWhileStreaming(currentReplyText) == null) return@collect"))
        assertTrue(stream.contains("conversationRepository.insertMessage(sessionId, replyMsg.copy(text = shownText))"))
        // The raw text, command line and all, is never written to the chat.
        assertFalse(chat.contains("replyMsg.copy(text = currentReplyText)"))

        val stopped = chat.substringAfter("} catch (streamError: CancellationException) {").substringBefore("throw streamError")
        assertTrue(stopped.contains("if (inserted && shownText.isNotBlank()) {"))
        assertTrue(stopped.contains("text = shownText,"))
        // The raw text is read once there, to keep the lines she had marked as her own
        // thoughts. That is handed to her store, and nothing of it is written to the chat.
        val keepsThoughts = "persona.withoutThoughts(currentReplyText)"
        assertTrue(stopped.contains(keepsThoughts))
        assertFalse(stopped.replace(keepsThoughts, "").contains("currentReplyText"))
        assertTrue(stopped.contains("PersonaPrompts.replyBadge(sawScreen, stopped = true)"))
        // A command in a stopped reply never runs: the stop is passed on before anything else.
        assertFalse(stopped.contains("runPersonaAction"))
        assertTrue(chat.indexOf("throw streamError") < chat.indexOf("runPersonaAction("))

        val failed = chat.substringAfter("} catch (streamError: LLMException) {").substringBefore("publishChatError(")
        assertTrue(failed.contains("if (inserted && shownText.isNotBlank()) {"))
        assertTrue(failed.contains("replyMsg.copy(text = shownText)"))
        assertTrue(failed.contains(keepsThoughts))
        assertFalse(failed.replace(keepsThoughts, "").contains("currentReplyText"))
    }

    @Test
    fun `a reply that is nothing but a command stores no line under her badge`() {
        val chat = executeSimpleQuery
        assertTrue(
            chat.contains("val onlyCommand = saidText.isBlank() && (ownAction?.command != null || unrun.isNotEmpty())")
        )
        assertTrue(chat.contains("if (!onlyCommand && saidText.isBlank()) {"))
        val only = chat.substringAfter("if (onlyCommand) {").substringBefore("} else {")
        assertTrue(only.contains("if (inserted) conversationRepository.deleteMessage(replyId)"))
        assertFalse(only.contains("insertMessage"))
        assertFalse(only.contains("speakLine"))
        // No stand-in line exists any more, and no phrasebook.
        assertFalse(loop.contains("phrasebook"))
    }

    @Test
    fun `a partial row of hers is labelled as cut off, and the stock label stays for the stock chat`() {
        val label = executeSimpleQuery.substringAfter("if (incompleteMessageIds.contains(withImage.id) &&").substringBefore("} else {\n                    withImage")
        assertTrue(label.contains("if (personaOn) {"))
        assertTrue(label.contains("PersonaActionRows.CUT_OFF_LABEL"))
        assertTrue(label.contains("\"[incomplete assistant reply]\\n\${withImage.text}\""))
        assertEquals(1, Regex("""incomplete assistant reply""").findAll(loop).count())
    }

    // ── What she starts never vanishes ───────────────────────────────────────────────

    @Test
    fun `a command she writes with her actions switched off is kept and said not to have run`() {
        // Why it is not handed on is decided in one place: her actions are off, the reply
        // broke off at the length limit, or nothing can be started from here.
        assertTrue(executeSimpleQuery.contains("PersonaActionRows.notStarted("))
        assertTrue(executeSimpleQuery.contains("cutOff = replyCutOff,"))
        assertTrue(executeSimpleQuery.contains("actionsEnabled = chatConfig.personaActionsEnabled,"))
        assertTrue(executeSimpleQuery.contains("canStartHere = context != null"))
        val off = executeSimpleQuery.substringAfter("} else if (command != null && notStarted != null) {")
            .substringBefore("} catch (e: CancellationException)")
        assertTrue(off.contains("savePersonaCommandNotRun(command, notStarted, sessionId)"))
        assertFalse(off.contains("runPersonaAction"))
        assertFalse(off.contains("generatePlan"))
        // The app says the reason aloud after her line, in its own voice, never as hers.
        assertTrue(off.contains("speakLine(said, hers = false)"))
        // The command row is written before the row that says it did not run. Storing them speaks nothing.
        val kept = savePersonaCommandNotRun
        assertTrue(kept.contains("PersonaActions.commandRecord("))
        assertTrue(kept.contains("PersonaActions.COMMAND_BADGE"))
        assertFalse(kept.contains("phrasebook"))
        assertTrue(kept.contains("PersonaActionRows.notRun(reason)"))
        assertTrue(kept.indexOf("savePersonaCommandRow(") in 0 until kept.indexOf("saveAppRow("))
        assertFalse(kept.contains("speakLine("))
        assertFalse(kept.contains("executeSimpleQuery("))
    }

    @Test
    fun `every way her command can end before a plan is handed on names its reason`() {
        val action = runPersonaAction
        // The reason follows the work: set before the step it describes.
        val call = action.indexOf("notRun = com.opendroid.ai.core.persona.PersonaActionRows.NotRun.CALL_FAILED")
        val sent = action.indexOf("provider.complete(")
        val noPlan = action.indexOf("notRun = com.opendroid.ai.core.persona.PersonaActionRows.NotRun.NO_PLAN")
        val parsed = action.indexOf("parsePlanFromLlmResponse(response.content, command)")
        assertTrue(call in 0 until sent)
        assertTrue(noPlan in (sent + 1) until parsed)
        assertTrue(action.contains("notRun = com.opendroid.ai.core.persona.PersonaActionRows.NotRun.NOTHING_TO_RUN"))
        assertTrue(action.contains("if (e is PlannerAskedException) {"))
        assertTrue(action.contains("notRun = com.opendroid.ai.core.persona.PersonaActionRows.NotRun.ASKED"))

        // A plan with nothing to run writes the row and returns.
        val dropped = action.substringAfter("if (plan.steps.isEmpty() || isTalkOnlyPlan(plan)) {").substringBefore("return")
        assertFalse(dropped.contains("phrasebook"))
        assertTrue(dropped.contains("PersonaActionRows.notRun(notRun)"))

        // A stop while the planner is asked leaves a row too, written although the task is cancelled.
        val stopped = action.substringAfter("} catch (e: CancellationException) {").substringBefore("} catch (e: Exception) {")
        assertTrue(stopped.contains("if (!handedOn && commandInChat) {"))
        assertTrue(stopped.contains("withContext(NonCancellable) {"))
        assertTrue(stopped.contains("PersonaActionRows.NotRun.STOPPED"))
        // It can stand right after a new message of his, so it carries the badge her history looks past.
        assertTrue(stopped.contains("savePersonaCommandRow("))
        assertTrue(stopped.contains("PersonaActionRows.PLAN_BADGE"))
        assertFalse(stopped.contains("PersonaActions.COMMAND_BADGE"))
        assertTrue(stopped.trimEnd().endsWith("throw e"))

        // No row of this kind is ever spoken, and none is answered with a reply.
        assertFalse(action.contains("speakLine("))
        assertFalse(action.contains("onSpeakCallback"))
        assertFalse(action.contains("executeSimpleQuery("))
    }

    @Test
    fun `a fallback that is prose is blanked before her plan is judged`() {
        val action = runPersonaAction
        val blanked = action.indexOf("withoutProseFallbacks(")
        assertTrue(blanked >= 0)
        assertTrue(action.substring(blanked).substringBefore(")\n").contains("actionDispatcher::hasAction"))
        assertTrue(blanked < action.indexOf("planManager.startNewPlan("))
        assertTrue(blanked < action.indexOf("PersonaActions.decideStart("))
        // And a step's fallback counts for her rein only when the executor could run it.
        val canonical = function("private fun canonicalActionsOf(step: PlanStep): List<String> =", "private suspend fun recordPersonaReinTrace(")
        assertTrue(canonical.contains("step.fallback.takeIf { it.isNotBlank() && actionDispatcher.hasAction(it) }"))
    }

    @Test
    fun `the state shows work between her reply and the planner's answer, and is given back on every exit`() {
        val action = runPersonaAction
        val thinking = action.indexOf("_agentState.value = AgentState.Thinking(PhoneWork.PLANNING_HERS)")
        assertTrue(thinking in 0 until action.indexOf("try {"))
        // Kept on the phone, nothing to run, nothing left once her words were asked for, nothing of
        // hers left once the planner's own steps were taken out, failed before the start, and a
        // command that would clear what is kept of her: each gives the state back.
        assertEquals(6, Regex("""_agentState\.value = AgentState\.Idle""").findAll(action).count())
        val notHers = action.substringAfter("if (hers == null) {").substringBefore("return")
        assertTrue(notHers.contains("_agentState.value = AgentState.Idle"))
        val keeps = action.substringAfter("PersonaFixedPoints.erasesHer(command)) {").substringBefore("return")
        assertTrue(keeps.contains("_agentState.value = AgentState.Idle"))
        val kept = action.substringAfter("CommandRoute.KEPT) {").substringBefore("return")
        assertTrue(kept.contains("_agentState.value = AgentState.Idle"))
        val nothingLeft = action.substringAfter("if (validated == null) {").substringBefore("return")
        assertTrue(nothingLeft.contains("_agentState.value = AgentState.Idle"))
    }

    @Test
    fun `a plan of hers that needs something ends with a row instead of an input prompt`() {
        val dispatch = executePlanLoop.substringAfter("var result = actionSequenceExecutor.dispatch(").substringBefore("} catch (e: CancellationException)")
        val check = dispatch.indexOf("if (result is ActionResult.NeedsInput && isPersonaPlan(currentPlanState.planId)) {")
        val prompt = dispatch.indexOf("resolveNeedsInput(")
        assertTrue(check >= 0)
        assertTrue(prompt > check)
        val branch = dispatch.substring(check, prompt)
        assertTrue(branch.contains("endPersonaPlanNeeding("))
        assertTrue(branch.contains("PersonaActionRows.needed("))
        assertTrue(branch.contains("contactChoice = result.metadata[\"type\"] == \"contact_picker\""))
        assertTrue(branch.contains("return"))

        val end = endPersonaPlanNeeding
        assertTrue(end.contains("PersonaActionRows.notRunNeeding(what, ranBefore)"))
        assertTrue(end.contains("planManager.updatePlanStatus(PlanStatus.FAILED)"))
        assertTrue(end.contains("_agentState.value = AgentState.Idle"))
        // Nobody is asked, nothing is spoken, and the question's own text (which can
        // name a contact) is not put into the row.
        for (never in listOf("awaitUserResponse", "awaitUserReply", "speakLine(", "onSpeakCallback", ".question")) {
            assertFalse(never, end.contains(never))
        }
    }

    @Test
    fun `a step of her plan that is a question to him never runs, so his next message is not taken for its answer`() {
        // The question action waits for whatever he types next. In a plan of hers that
        // could be a line meant for her, and it could become the text of a message.
        val before = executePlanLoop.substringBefore("var result = actionSequenceExecutor.dispatch(")
        val guard = before.substringAfterLast("if (isPersonaPlan(currentPlanState.planId) &&")
        assertTrue(
            guard.contains("waitsForOwnersAnswer(actionDispatcher.canonicalActionName(stepToExecute.action, resolvedParams))")
        )
        assertTrue(guard.contains("PersonaActionRows.NEEDED_AN_ANSWER"))
        assertTrue(guard.contains("return"))
        assertEquals("an answer from him first", PersonaActionRows.NEEDED_AN_ANSWER)
        assertEquals(
            "Not run: it needed an answer from him first.",
            PersonaActionRows.notRunNeeding(PersonaActionRows.NEEDED_AN_ANSWER, ranBefore = false)
        )
    }

    @Test
    fun `a change to a plan of hers is judged by her rein, and a changed plan is not announced as her idea`() {
        val parked = parkedForApproval
        assertTrue(parked.contains("val ownPlan = isPersonaPlan(asked.planId)"))
        val rein = parked.substringAfter("PlanModification.requiresApprovalForOwnPlan(").substringBefore("} else {")
        assertTrue(rein.contains("rein = live.personaRein"))
        assertTrue(rein.contains("stockRequires = stockRequires"))
        assertTrue(rein.contains("autoApproved = autoApproved"))
        assertTrue(rein.contains("stepStaysOnPhone(step, canonicalActionsOf(step), actionDispatcher::hasAction)"))
        // A plan whose words may be someone else's is never changed on her rein.
        assertTrue(rein.contains("wordsMayBeSomeoneElses = isBorrowedPersonaPlan(asked.planId)"))
        // His plans are judged exactly as before.
        assertTrue(parked.substringAfter("} else {").substringBefore("if (requiresApproval) {").contains("stockRequires"))

        assertTrue(parked.contains("if (requiresApproval || macroHeld) {"))
        val shown = parked.substringAfter("if (requiresApproval || macroHeld) {").substringBefore("planManager.updatePlanStatus(PlanStatus.RUNNING)")
        assertTrue(shown.contains("borrowedPlanIds.add(asked.planId)"))
        assertTrue(shown.contains("PersonaActionRows.changedPlanRecord("))
        assertTrue(shown.contains("proposePlan(rewrite.after, sessionId)"))
        assertTrue(shown.indexOf("if (ownPlan) {") < shown.indexOf("proposePlan("))
    }

    @Test
    fun `on her free rein a change the planner wrote from other people's words does not run and does not wait for him`() {
        val parked = parkedForApproval
        val free = "if (requiresApproval && ownPlan && live.personaRein == com.opendroid.ai.data.models.PersonaRein.EVERYTHING) {"
        assertTrue(parked.contains(free))
        // Decided before anything is put to him.
        assertTrue(parked.indexOf(free) < parked.indexOf("if (requiresApproval || macroHeld) {"))
        val branch = parked.substringAfter(free).substringBefore("if (requiresApproval || macroHeld) {")
        // Her plan goes back to what it was, the chat keeps him a row, her stream is told, and it goes on.
        assertTrue(branch.contains("PlanModification.withoutChanges(rewrite.before.steps, steps, changedIds)"))
        assertTrue(branch.contains("PersonaActionRows.changeNotRunRecord("))
        assertTrue(branch.contains("mind.tell(System.currentTimeMillis(), com.opendroid.ai.core.persona.PersonaActionRows.CHANGE_NOT_RUN_TOLD)"))
        assertTrue(branch.contains("planManager.updatePlanStatus(PlanStatus.RUNNING)\n            return false"))
        for (held in listOf("proposePlan(", "borrowedPlanIds.add(", "recordPersonaReinChange(")) assertFalse(held, branch.contains(held))
        // At her plan's start, a step only the planner pointed at somebody her command never named is taken out first.
        val start = runPersonaAction.substringAfter("PersonaActions.Start.HER_REIN -> {").substringBefore("PersonaActions.Start.ASK -> {")
        val taken = start.indexOf("PersonaActions.stepsHerCommandDidNotName(\n                            command, plan.steps.associate { it.stepId to it.params.values }, outsideText\n                        )")
        assertTrue(taken >= 0)
        assertTrue(taken < start.indexOf("recordPersonaReinTrace(hers, sessionId)"))
        assertTrue(start.contains("executePlanLoop(hers, context, sessionId, autoApproved = true)"))
        assertFalse(start.contains("executePlanLoop(validated"))
        val helper = function("private suspend fun withoutStepsSheDidNotName(", "private suspend fun saveWordsRow(")
        assertTrue(helper.contains("PlanModification.without(live, taken)"))
        assertTrue(helper.contains("PersonaActions.notNamedRecord("))
        assertTrue(helper.contains("mind.tell(System.currentTimeMillis(), com.opendroid.ai.core.persona.PersonaActions.notNamedTold(nothingLeft))"))
        assertFalse(helper.contains("proposePlan("))
    }

    @Test
    fun `a change to her plan that runs on her rein leaves a row that names what was added`() {
        // Only where his own setting would have shown the changed plan and her rein let it run.
        val ran = parkedForApproval.substringAfter("proposePlan(rewrite.after, sessionId)")
        val trace = ran.indexOf("recordPersonaReinChange(rewrite.before.steps, rewrite.after, live, sessionId)")
        assertTrue(trace >= 0)
        assertTrue(ran.substring(0, trace).contains("if (ownPlan && stockRequires) {"))
        // Written before any of it can run.
        assertTrue(trace < ran.indexOf("planManager.updatePlanStatus(PlanStatus.RUNNING)"))

        val record = recordPersonaReinChange
        assertTrue(record.contains("PlanModification.changedSteps(before, after)"))
        assertTrue(record.contains("if (changedIds.isEmpty()) return"))
        assertTrue(record.contains("PersonaActionRows.changedOnReinRecord("))
        assertTrue(record.contains("PlanApprovalSummary.stepLines(after)"))
        assertTrue(record.contains("PlanApprovalSummary.outgoingTexts(after)"))
        // The planning tool's words: marked the way the trace of an auto-approved plan is.
        assertTrue(record.contains("planRowStaysPrivate(config)"))
        assertTrue(record.contains("PersonaActionRows.PLAN_BADGE"))
        assertFalse(record.contains("speakLine("))
        assertFalse(record.contains("onSpeakCallback"))
    }

    @Test
    fun `whose the words of her plan may be is kept however the plan starts`() {
        val action = runPersonaAction
        val kept = action.indexOf("if (decision.wordsMayBeSomeoneElses) borrowedPlanIds.add(validated.planId)")
        assertTrue(kept > action.indexOf("PersonaActions.decideStart("))
        // Before the start is acted on, so a plan that runs on his own setting is covered too.
        assertTrue(kept < action.indexOf("when (decision.start) {"))
    }

    @Test
    fun `a step of her plan that waits for his answer ends the plan, whichever kind of question it is`() {
        val registered = setOf("ASK_USER", "CONFIRM_ACTION", "PROMPT_USER_SELECTION")
        val mapper = com.opendroid.ai.actions.ActionAutoMapper()
        for (written in listOf(
            "ASK_USER", "CONFIRM_ACTION", "PROMPT_USER_SELECTION", "CONFIRM", "ASK_CONFIRMATION",
            "REQUEST_CONFIRMATION", "CONFIRM_USER", "PROMPT_USER", "GET_USER_INPUT", "ask user"
        )) {
            val runsAs = mapper.canonicalActionName(written, emptyMap(), registered)
            assertTrue("$written runs as $runsAs", com.opendroid.ai.core.agent.waitsForOwnersAnswer(runsAs))
        }
        for (other in listOf("SEND_SMS", "DISPLAY_INFO", "CHAT", "WAIT", "OPEN_APP")) {
            assertFalse(other, com.opendroid.ai.core.agent.waitsForOwnersAnswer(other))
        }
        // Every action that waits on the owner's next message is one of them. They all ask
        // through the loop's askOwner, which stores the question and then waits.
        val actions = File("src/main/java/com/opendroid/ai/actions").walkTopDown().filter { it.extension == "kt" }
        val waiting = actions.flatMap { file ->
            val source = file.readText()
            Regex("""\.askOwner\(""").findAll(source).map { call ->
                Regex("""override val name: String = "([A-Z_]+)"""").findAll(source.substring(0, call.range.first))
                    .last().groupValues[1]
            }
        }.toSet()
        assertEquals(registered, waiting)
        for (name in waiting) assertTrue(name, com.opendroid.ai.core.agent.waitsForOwnersAnswer(name))
    }

    @Test
    fun `a plan of hers that was left waiting when he wrote again leaves a row saying so`() {
        // Written before the new task takes the gate, and only for a plan of hers in this chat.
        val note = processQueryLocked.indexOf("notePersonaPlanLeftAtGate(sessionId)")
        assertTrue(note in 0 until processQueryLocked.indexOf("_agentState.value = AgentState.Thinking(PhoneWork.REPLY_OLD_WAY)"))
        val left = notePersonaPlanLeftAtGate
        assertTrue(left.contains("val proposed = _agentState.value as? AgentState.PlanProposed ?: return"))
        assertTrue(left.contains("if (!isPersonaPlan(proposed.plan.planId) || _proposedPlanSessionId.value != sessionId) return"))
        // The gate is taken before the row is written: an approval that arrives while the
        // row is being stored finds nothing to run, so "withdrawn" stays true.
        val claim = left.indexOf("if (!_agentState.compareAndSet(proposed, AgentState.Thinking(PhoneWork.REPLY_OLD_WAY))) return")
        val row = left.indexOf("PersonaActionRows.LeftGate.LEFT_WAITING")
        assertTrue(claim >= 0)
        assertTrue(row > claim)
        assertFalse(left.contains("speakLine("))

        // The row says what the steps that were over had done, and is marked like a summary of them.
        val save = savePersonaPlanLeftGateRow
        assertTrue(save.contains("val reported = stepReports(plan)"))
        assertTrue(save.contains("PersonaActionRows.leftGate("))
        assertTrue(save.contains("ran = plan.steps.count { it.status == StepStatus.COMPLETED }"))
        assertTrue(save.contains("failed = plan.steps.count { it.status == StepStatus.FAILED }"))
        assertTrue(save.contains("PersonalDataResults.summaryHolds(plan.steps, isSuccess = true)"))
        assertTrue(save.contains("planRowStaysPrivate("))
        assertTrue(save.contains("PersonaActionRows.PLAN_BADGE"))
        assertFalse(save.contains("speakLine("))
        assertFalse(save.contains("onSpeakCallback"))

        // The row follows the message he just wrote, and does not make that message read
        // as a command the app took.
        val hisMessage = com.opendroid.ai.data.models.ChatMessage(
            id = "1", text = "what are you up to", sender = com.opendroid.ai.data.models.ChatMessage.Sender.USER
        )
        val stored = com.opendroid.ai.data.models.ChatMessage(
            id = "2",
            text = PersonaActionRows.leftGate(PersonaActionRows.LeftGate.LEFT_WAITING, ran = 0, failed = 0),
            sender = com.opendroid.ai.data.models.ChatMessage.Sender.AGENT,
            modelBadge = PersonaActionRows.PLAN_BADGE
        )
        val shaped = PersonaPrompts.shapeHistory(listOf(hisMessage, stored))
        assertEquals("what are you up to", shaped.dialogue.single().text)
        assertEquals(
            listOf("Not run: the plan was still waiting for his yes when he wrote again, so it was withdrawn."),
            shaped.deviceActivity
        )
    }

    @Test
    fun `a plan of hers that he turns down leaves a row saying so`() {
        val reject = rejectProposedPlan
        // The plan is read with its steps: one that is shown a second time has steps behind it.
        assertTrue(reject.contains("val shown = (_agentState.value as? AgentState.PlanProposed)?.plan ?: return"))
        assertTrue(reject.contains("val rejected = livePlan(shown)"))
        // Read before the gate is cleared, written in the chat the plan was shown in.
        assertTrue(reject.indexOf("val sessionId = _proposedPlanSessionId.value") < reject.indexOf("_proposedPlanSessionId.value = null"))
        assertTrue(reject.indexOf("as? AgentState.PlanProposed") < reject.indexOf("_agentState.value = AgentState.Idle"))
        // Her plan gets the row under her plan's badge; a plan of his the record built from its steps. Never both.
        val hers = reject.substringAfter("if (isPersonaPlan(rejected.planId)) {").substringBefore("} else {")
        assertTrue(hers.contains("savePersonaPlanLeftGateRow("))
        assertTrue(hers.contains("PersonaActionRows.LeftGate.TURNED_DOWN"))
        assertFalse(hers.contains("savePlanRow("))
        val his = reject.substringAfter("} else {")
        assertTrue(his.contains("savePlanRow(PlanRecord.rejected(rejected, ::canonicalNameOf), rejected, rowSession)"))
        assertFalse(his.contains("savePersonaPlanLeftGateRow("))
    }

    @Test
    fun `a plan of hers that was stopped at the gate leaves its row at once, unless the chat is being emptied`() {
        val stop = cancelCurrentTask
        // Read before the gate is cleared.
        assertTrue(stop.indexOf("val proposed = (_agentState.value as? AgentState.PlanProposed)?.plan") < stop.indexOf("_proposedPlanSessionId.value = null"))
        assertTrue(stop.indexOf("val proposedSessionId = _proposedPlanSessionId.value") < stop.indexOf("_proposedPlanSessionId.value = null"))
        // The stop is also how a chat is cleared, deleted or rewound: then nothing is written.
        val atGate = stop.substringAfter("if (proposed != null) {").substringBefore("jobToCancel?.cancel() ?: return")
        val recorded = atGate.substringAfter("if (record) {")
        assertTrue(recorded.isNotEmpty())
        assertFalse(atGate.substringBefore("if (record) {").contains("savePersonaPlanLeftGateRow("))
        assertFalse(atGate.substringBefore("if (record) {").contains("savePlanRow("))
        // Her plan gets the row under her plan's badge; a plan of his the record built from its steps.
        val hers = recorded.substringAfter("if (isPersonaPlan(dropped.planId)) {").substringBefore("} else {")
        assertTrue(hers.contains("savePersonaPlanLeftGateRow("))
        assertTrue(hers.contains("PersonaActionRows.LeftGate.STOPPED"))
        assertFalse(hers.contains("savePlanRow("))
        assertTrue(recorded.substringAfter("} else {").contains("PlanRecord.dropped(dropped, \"stopped before it was approved\", ::canonicalNameOf)"))
        // Nothing is kept in memory for a later message to write: a row that waits there
        // is lost with the process.
        assertFalse(loop.contains("personaPlanStoppedAtGate"))

        // A message that takes the place of her waiting plan writes her plan's row as well.
        val replaced = function("private suspend fun resolveStaleProposedPlan(", "private fun abandonWaitingTask(")
        assertEquals(2, Regex("""PersonaActionRows\.LeftGate\.LEFT_WAITING""").findAll(replaced).count())
        // The phone never says "I" about a plan dropped from another chat.
        assertTrue(replaced.indexOf("if (persona.isActive()) {") < replaced.indexOf("The phone dropped the plan it put to you here"))
    }

    @Test
    fun `a command line that is taken out of her reply without running leaves its rows`() {
        val chat = executeSimpleQuery
        // Read from the reply with any reasoning taken off, like everything else at its end.
        assertTrue(chat.contains("PersonaActionRows.unrunCommands(replyText)"))
        val rows = chat.substringAfter("unrun.forEach { line ->").substringBefore("val command = ownAction?.command")
        assertTrue(rows.contains("savePersonaCommandNotRun(line.command, reason, sessionId)"))
        // With her own actions switched off, that is the reason given.
        assertTrue(rows.contains("if (chatConfig.personaActionsEnabled) {"))
        assertTrue(rows.contains("PersonaActionRows.NotRun.ACTIONS_OFF"))
        // After her reply is stored, and never in a reply that was stopped or failed.
        assertTrue(chat.indexOf("unrun.forEach { line ->") > chat.indexOf("memoryManager.storeMessage(finalReplyMsg, sessionId)"))
        assertTrue(chat.indexOf("unrun.forEach { line ->") > chat.indexOf("throw streamError"))
        // A reply that held only such lines says nothing and plans nothing: the state is given back.
        val only = chat.substringAfter("} else if (onlyCommand && command == null) {").substringBefore("} catch (e: CancellationException)")
        assertTrue(only.contains("_agentState.value = AgentState.Idle"))
    }

    @Test
    fun `a plan of his that broke off after it started is not reported to her as nothing done`() {
        val plan = generatePlan
        assertTrue(plan.contains("var planStarted = false"))
        // Set only once the plan is on its way to run: after the trace, before the first step.
        val started = plan.indexOf("planStarted = true")
        assertTrue(started > plan.indexOf("recordAutoApprovedTrace(validated, approval.mode, sessionId)"))
        assertTrue(started < plan.indexOf("executePlanLoop(validated, context, sessionId, autoApproved = true)"))
        assertEquals(1, Regex("""planStarted = true""").findAll(plan).count())
        val failed = plan.substringAfterLast("} catch (e: Exception) {")
        assertTrue(failed.contains("plannerNote = if (planStarted) null else plannerNoteFor(e),"))
        assertTrue(failed.contains("planBrokeOff = planStarted"))
        assertTrue(fallbackOrError.contains("planBrokeOff: Boolean = false"))
        // Her prompt then gets the line that says so, in place of the planner's note.
        val line = executeSimpleQuery.substringAfter("deviceActivity = shaped.deviceActivity +").substringBefore("screenshotAttached = ")
        assertTrue(line.contains("if (planBrokeOff) {"))
        assertTrue(line.indexOf("PersonaPrompts.PLAN_BROKE_OFF_LINE") < line.indexOf("PersonaPrompts.plannerLine("))
    }

    @Test
    fun `rows about what became of her plan are not replayed to the stock assistant`() {
        val stock = executeSimpleQuery.substringAfter("// Off is stock:").substringBefore("systemPrompt = ")
        assertTrue(stock.contains("PersonaActions.isCommandRow(it.modelBadge)"))
        assertTrue(stock.contains("PersonaActionRows.isPlanRow(it.modelBadge)"))
    }
}
