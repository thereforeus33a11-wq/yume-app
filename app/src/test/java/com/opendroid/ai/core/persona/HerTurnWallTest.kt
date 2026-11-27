package com.opendroid.ai.core.persona

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Only one of her at any moment (HER_PRINCIPLES gate 7), as a wall in the source: every place
 * that asks her model as her is known here, and each either has her turn ([HerTurn]) while it
 * runs or is no call of hers at all (a request with none of her in it, or his own trial of a
 * brain at a button). A new place that marks a request as hers fails this test until it is
 * given her turn, or put on the list of what is not her with the reason.
 *
 * What the pieces do when they run is in [HerTurnTest], [PersonaEngineTurnTest] and
 * [com.opendroid.ai.core.mind.HerMindTurnTest]; this pins that they are joined.
 */
class HerTurnWallTest {

    private val main = File("src/main/java/com/opendroid/ai")

    private fun source(path: String): String = File(main, path).readText()

    /** [text] without its comment lines: what the compiler runs. */
    private fun code(text: String): String =
        text.lineSequence().filterNot { line -> line.trimStart().let { it.startsWith("*") || it.startsWith("//") || it.startsWith("/**") } }.joinToString("\n")

    private fun between(text: String, from: String, to: String): String {
        assertTrue("no $from", text.contains(from))
        return text.substringAfter(from).substringBefore(to)
    }

    private val engine = source("core/persona/PersonaEngine.kt")
    private val loop = source("core/agent/AgentLoop.kt")

    @Test
    fun `every place that marks a request as hers is known`() {
        val marks = Regex("""withChatModel\(|requestOfHers\(|persona = true""")
        val users = main.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .associate { it.relativeTo(main).path.replace('\\', '/') to marks.findAll(code(it.readText())).count() }
            .filterValues { it > 0 }
        assertEquals(
            mapOf(
                // Her engine: the two declarations (one names the other), the mark itself, and ten requests: her notebook pass, a moment the old way, her second look at a line she drafted,
                // her sleep pass, her words for a message, a step of an outing, her two looks at a
                // picture of herself (each with her turn, below); the background picture's reading, which carries nothing of
                // hers; and his try of brains for her, which builds the request his try and his measure send with her turn (below).
                "core/persona/PersonaEngine.kt" to 14,
                // The loop: her reply and its second try without her picture (in her turn, below), and the stock planner
                // where a command of hers must be planned on her route (the planner's own prompt: none of her in it).
                "core/agent/AgentLoop.kt" to 3,
                // A beat of her stream: her turn is taken by her mind before it is built.
                "core/mind/MindLink.kt" to 1,
                // Her ages check and the check of a picture that was made: one picture and a fixed question, no card, no notes.
                "core/life/eyes/HerSight.kt" to 2,
                // The probe of whether her model sees: a fixed picture and question, none of her in it.
                "core/life/eyes/SightProbe.kt" to 1,
                // The model layer reading the mark.
                "core/llm/providers/CustomOpenAIProvider.kt" to 1
            ),
            users
        )
    }

    @Test
    fun `his try and his measure of brains for her, which send what she would be sent, have her one turn and tell her`() {
        // Every place that sends her request to other brains, the measure's own wire included: known, and each with her turn.
        val sends = Regex("""trialRequest\(|herMessages\(""")
        val users = main.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .associate { it.relativeTo(main).path.replace('\\', '/') to sends.findAll(code(it.readText())).count() }
            .filterValues { it > 0 }
        assertEquals(
            mapOf(
                // The declarations: her request as a try builds it, and the listening round's messages over it (MeasureWire sends them).
                "core/persona/PersonaEngine.kt" to 1,
                "core/persona/measure/ListeningRound.kt" to 1,
                // "Try her brain": the request for each brain of a try.
                "ui/viewmodel/BrainTrialViewModel.kt" to 1,
                // "Measure her brain": the request, and the round's messages over it.
                "ui/viewmodel/BrainMeasureViewModel.kt" to 2
            ),
            users
        )
        val tryIt = code(source("ui/viewmodel/BrainTrialViewModel.kt"))
        val start = between(tryIt, "fun start() {", "fun stop() {")
        assertTrue(start.indexOf("herTurn.take(HerTurn.Holder.TRIAL, waitMillis = TURN_WAIT_MILLIS) {") in 0 until start.indexOf("herTurn.thinking { go() }"))
        assertTrue(start.contains("if (sent > 0) herTurn.tell(clock(), HerTurn.triedLine(sent))"))
        assertTrue(tryIt.contains("turn = engine.turn"))
        val measure = code(source("ui/viewmodel/BrainMeasureViewModel.kt"))
        val play = between(measure, "fun playTalk() = launchTask(Task.LISTEN) {", "private suspend fun playTo(")
        assertTrue(play.indexOf("herTurn.take(HerTurn.Holder.TRIAL, waitMillis = BrainTrialViewModel.TURN_WAIT_MILLIS) {") in 0 until
            play.indexOf("played = herTurn.thinking { playTo(config, wire, models, samples, words, runId) { begun = it } }"))
        assertTrue(play.contains("if (begun > 0) herTurn.tell(clock(), HerTurn.measuredLine(begun))"))
        // The round is played only from here: with her turn, or where no turn of hers is given (his screen's own tests).
        assertEquals(3, Regex("""playTo\(""").findAll(measure).count())
        assertTrue(measure.contains("turn = engine.turn"))
    }

    @Test
    fun `in her engine every call of her model as her has her turn, and the call itself is what may be cut`() {
        // Her notebook pass: her turn before what is unread is looked up, the call inside thinking.
        val onReply = code(between(engine, "fun onReply(", "internal suspend fun reflect("))
        assertTrue(onReply.indexOf("turn.take(HerTurn.Holder.NOTEBOOK_PASS, givesWayInSleep = givesWayInSleep) {") in 0 until onReply.indexOf("val unread = unreadRows(memory.lastReflectionAt())"))
        // Nothing of what it wrote is counted back to her (gate check 9: nothing points a change out to her).
        assertFalse(onReply.contains("turn.tell(clock(), notebookLine("))
        val reflect = code(between(engine, "internal suspend fun reflect(page: PersonaNotebookTalk.Page)", "class Heard("))
        assertTrue(reflect.contains("val response = turn.thinking { chatProvider(config).complete(request) }"))
        assertEquals(1, Regex("""\.complete\(""").findAll(reflect).count())

        // A moment the old way.
        val ownMoment = code(between(engine, "suspend fun ownMoment(", "private suspend fun momentOfHers("))
        assertTrue(ownMoment.contains("turn.take(HerTurn.Holder.MOMENT) { momentOfHers(relevantContext, recentMessages, nowMillis, zone, ownPlanWaits, glance, goes) }"))
        val moment = code(between(engine, "private suspend fun momentOfHers(", "private suspend fun sayAgain("))
        // 1.0.22: her second look at a line she drafted: her turn before the call, the call inside thinking.
        val again = code(between(engine, "private suspend fun sayAgain(", "class StreamPrompt("))
        assertTrue(again.contains("val answer = turn.thinking { answeredWhole(chatProvider(config), withChatModel(request, config)) }"))
        assertEquals(1, Regex("""answeredWhole\(""").findAll(again).count())
        assertTrue(moment.indexOf("turn.thinking {") in 0 until moment.indexOf("answeredWhole(chatProvider(config), withChatModel(ownTimeRequest(systemPrompt), config))"))
        assertEquals(1, Regex("""answeredWhole\(""").findAll(moment).count())
        assertTrue(moment.contains("turn.tell(nowMillis, momentLine(moment))"))

        // Her sleep pass.
        val ring = code(between(engine, "private suspend fun sleepRing(", "private suspend fun sleepPass("))
        assertTrue(ring.indexOf("turn.take(HerTurn.Holder.SLEEP_PASS, givesWayInSleep = givesWay) {") in 0 until ring.indexOf("sleepPass(config, night, nowMillis, zone)"))
        // His words reach her sleep as a buzz: while her mind runs they give the pass's turn back, and the message wakes her.
        assertTrue(ring.contains("val givesWay = turn.stepsInStream"))
        assertFalse(ring.contains("!PersonaSleep.sleepsThrough(memory.ownTime(), nowMillis)"))
        assertFalse(ring.contains("your sleep pass ran while you slept"))
        val pass = code(between(engine, "private suspend fun sleepPass(", "suspend fun commandRoute("))
        assertTrue(pass.contains("val answer = turn.thinking { answeredWhole(chatProvider(config), withChatModel(PersonaSleepPass.request(store.card(), owner, page), config)) }"))

        // Her words for a message. No line about a result is asked of her any more.
        assertFalse(engine.contains("Holder.RESULT_LINE"))
        val words = code(between(engine, "suspend fun writeWords(", "suspend fun withWhatSheSaw("))
        assertTrue(words.indexOf("turn.take(HerTurn.Holder.WORDS, waitMillis = WORDS_TURN_WAIT_MILLIS) {") in 0 until words.indexOf("writeWordsFrom("))
        assertTrue(words.contains("turn.thinking { chatProvider(config).complete(withChatModel(request, config)) }"))

        // A step of an outing, on her pages or on his screen: both go through the one place.
        assertEquals(2, Regex("""stepOfHers\(outing, sayUsed, nowMillis, kid,""").findAll(code(engine)).count())
        val step = code(between(engine, "private suspend fun stepOfHers(", "private suspend fun stepInHerTurn("))
        assertTrue(step.contains("turn.take(HerTurn.Holder.OUTING_STEP) { stepInHerTurn(config, heldBack, outing, sayUsed, nowMillis, kid, look, pictures, cues) }"))
        val inTurn = code(between(engine, "private suspend fun stepInHerTurn(", "fun thoughtsShown("))
        assertTrue(inTurn.contains("turn.thinking { answeredWhole(chatProvider(config), withChatModel(request, config)) }"))

        // Her looks at a picture of herself.
        assertEquals(2, Regex("""return lookingAtHerself\(""").findAll(code(engine)).count())
        assertTrue(code(between(engine, "private suspend fun lookingAtHerself(", "suspend fun readMadePicture(")).contains("turn.take(HerTurn.Holder.PICTURE, waitMillis = PICTURE_TURN_WAIT_MILLIS) {"))

        // Going out and coming back are told through her turn, whatever becomes of the storing.
        assertTrue(engine.contains("fun wentOut(words: String, kind: com.opendroid.ai.core.life.OutingKind.Kind? = null, stillOut: () -> Boolean) = turn.goOut(words, clock(), kind, stillOut)"))
        val back = code(between(engine, "suspend fun outingCameBack(", "fun wentOut("))
        assertTrue(back.contains("} finally {"))
        assertTrue(back.substringAfter("} finally {").contains("turn.back(nowMillis)"))
    }

    @Test
    fun `her mind, the host of her outings and the loop share her engine's one turn`() {
        // Her mind's turn is her engine's: there is one.
        assertTrue(source("core/mind/HerMindFactory.kt").contains("turn = engine.turn"))
        val mind = code(source("core/mind/HerMind.kt"))
        val startBeat = between(mind, "private suspend fun startBeat(", "private suspend fun runBeat(")
        // A beat has her turn before anything of it is built, and nothing of hers is asked of her model without it.
        assertTrue(startBeat.indexOf("val hold = turn.tryBeat()") in 0 until startBeat.indexOf("timeline.take("))
        assertTrue(startBeat.indexOf("val hold = turn.tryBeat()") < startBeat.indexOf("runBeat(id, request, outcome)"))
        assertEquals(1, Regex("""link\.beat\(""").findAll(mind).count())
        // Every way out of a beat gives her turn back: what she wrote put away, a beat not built after all (no start, or a
        // fold with nothing of the world left in it), her mind gone.
        assertEquals(4, Regex("""endTurn\(\)""").findAll(startBeat + between(mind, "private suspend fun onDone(", "private suspend fun putAway(")).count())
        assertTrue(between(mind, "private fun forget() {", "private suspend fun run()").contains("endTurn()"))

        // The host says she is out before the outing's first step can run, and her engine hears it.
        val host = code(source("core/life/OutingHost.kt"))
        val begin = between(host, "private suspend fun begin(", "private fun powerLow()")
        val out = begin.indexOf("mind.wentOut(words, kind) { current === outing && outing.job?.isActive != false }")
        assertTrue(out > begin.indexOf("current = outing"))
        assertTrue(out < begin.indexOf("outing.job = scope.launch { run(outing) }"))
        assertTrue(host.contains("override fun wentOut(words: String, kind: OutingKind.Kind, stillOut: () -> Boolean) = engine.wentOut(words, kind, stillOut)"))
        // Every kind of outing comes back through the one door that says so.
        assertEquals(3, Regex("""mind\.cameBack\(back, endedAt\)""").findAll(host).count())

        // The loop: her reply and the old-way moment take her engine's turn; nothing else in the loop holds one of its own.
        assertEquals(2, Regex("""persona\.turn\.take\(""").findAll(code(loop)).count())
        assertEquals(0, Regex("""\bHerTurn\(\)""").findAll(code(loop)).count())
    }
}
