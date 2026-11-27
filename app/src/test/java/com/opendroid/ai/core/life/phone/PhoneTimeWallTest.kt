package com.opendroid.ai.core.life.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * How her time on his screen is wired, read off the source like the other walls: it reaches no
 * plan, no action and no route of his; every tap of hers is put to the look-only guard first and
 * every text goes into a search box only, after the outgoing guard; her human motion moves only
 * her outing's hands, never the planner's; her one line to him is the only way out; and what is
 * kept of it is counts, labels she opened and her search words.
 */
class PhoneTimeWallTest {

    private val main = File("src/main/java/com/opendroid/ai")
    private fun source(path: String) = File(main, path).readText()

    /** Code without its comments, so that a word in a comment is not taken for a reach. */
    private fun code(text: String) = text.replace(Regex("""/\*[\s\S]*?\*/"""), "").replace(Regex("""(?m)//.*$"""), "")

    private val pure = listOf("LookOnly", "HumanMotion", "LendWatch", "PhoneVerb", "PhonePrompt", "ScreenSeen", "PhoneSpace", "HisApps", "PhoneTime")

    @Test
    fun `her time on his screen reaches no plan, no action, no route of his, and its decisions are pure`() {
        for (name in pure + "PhoneOuting") {
            val body = code(source("core/life/phone/$name.kt"))
            for (reach in listOf(
                "AgentLoop", "ActionDispatcher", "PlanManager", "processQuery", "ReEvaluationEngine", "executePlan", "storeMessage",
                "logTaskExecution", "MemoryManager", "getActiveProvider", "llmProviderFactory", "LLMProvider", "CameraManager",
                "AudioRecord", "NotificationListener", "conversationRepository", "PersonaActions", "Accessibility", "takeScreenshot"
            )) {
                assertFalse("$name reaches $reach", body.contains(reach))
            }
        }
        // What decides is plain Kotlin: no Android type, so the tests run every case.
        for (name in pure) assertFalse(name, code(source("core/life/phone/$name.kt")).contains("import android."))
        // The host holds the door, not the phone.
        val host = code(source("core/life/OutingHost.kt"))
        assertFalse(host.contains("HisScreen()"))
        assertTrue(host.contains("hisScreen: com.opendroid.ai.core.life.phone.HisScreen,"))
        assertTrue(host.contains("if (parsed is OutingKind.Parsed.Phone) return onHisScreen(outing, parsed)"))
    }

    @Test
    fun `every tap is put to the look-only guard first, and text goes only into a search box after the outgoing guard`() {
        val space = code(source("core/life/phone/PhoneSpace.kt"))
        // The hands are touched in one place only, after her press is marked on the watch.
        assertEquals(1, Regex("""hands\.touch\(""").findAll(space).count())
        val press = space.substringAfter("private suspend fun press(").substringBefore("private fun area(")
        assertTrue(press.indexOf("watch.herPress(at)") in 0 until press.indexOf("return hands.touch(touch)"))
        // Every tap goes through one door (changed on purpose: each verb used to play its own tap plan). There the screen is
        // read again after the beat, the node put to the guard again, the press drawn off every other control inside it,
        // and the point checked to land on it, all before the finger goes down.
        val verbs = space.split("private suspend fun ").drop(1)
        val door = verbs.single { it.startsWith("tapOn(") }
        val steps = listOf(
            "motion.lead(at, choices)", "hands.screen()", "LookOnly.tap(node, fresh, app, asTab)", "LookOnly.keepOff(node, fresh, app)",
            "motion.press(area, node.bounds, at, keepOff", "blocked(touch.start.x", "if (!press(touch)) return Tapped.Cut"
        ).map { door.indexOf(it) }
        assertTrue("$steps", steps.all { it >= 0 } && steps == steps.sorted())
        assertFalse(space.contains("motion.tap("))
        // Each verb that taps asks the guard before it goes to the door.
        for (verb in verbs.filter { it.contains("tapOn(") && !it.startsWith("tapOn(") }) {
            val name = verb.substringBefore('(')
            val guard = listOf(verb.indexOf("LookOnly.tap("), verb.indexOf("LookOnly.typing(")).filter { it >= 0 }.minOrNull() ?: -1
            assertTrue("$name taps without the guard", guard >= 0 && guard < verb.indexOf("tapOn("))
        }
        // A search: the outgoing guard on her words, then the box checked to be a search box, then the words.
        val search = verbs.single { it.startsWith("search(") }
        val guard = search.indexOf("OutgoingGuard.check(words, his)")
        val typing = search.indexOf("LookOnly.typing(field)")
        val typed = search.indexOf("keys(field, words, body, search = true)")
        assertTrue(guard in 0 until typing && typing < typed)
        assertEquals(1, Regex("""hands\.search\(""").findAll(space).count())
        assertTrue(space.substringAfter("private suspend fun keys(").contains("if (search) hands.search(field, written) else hands.type(field, written)"))
        // The guard reads every app's labels and the major apps' view ids.
        val guardSource = code(source("core/life/phone/LookOnly.kt"))
        // Each of a node's words on its own, and its view id before any tab is let through (changed on purpose: one label was read).
        val tap = guardSource.substringAfter("fun tap(node: ScreenNode").substringBefore("fun wordsOf(")
        assertTrue(tap.contains("val words = wordsOf(node)"))
        assertTrue(tap.contains("actOfLabel(word, big = big)?.let { return Verdict.Refused(it) }"))
        assertTrue(tap.indexOf("actOfId(node.idName, app)?.let { return Verdict.Refused(it) }") in 0 until tap.indexOf("val feed = asTab && isTab(node, screen)"))
        assertTrue(guardSource.contains("listOf(node.text, node.desc, node.hint)"))
        // A picture of his screen is of her app's window alone, never of the whole display.
        val hands = code(source("accessibility/LentScreenHands.kt"))
        assertFalse(hands.contains("takeScreenshot("))
        assertTrue(hands.contains("takeScreenshotOfWindow(window, service.mainExecutor, callback)"))
        assertTrue(hands.contains("FrameRoute.of(Build.VERSION.SDK_INT, windowId, systemOver)"))
    }

    @Test
    fun `her human motion moves only her outing's hands, never the planner's or his commands`() {
        val users = main.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .filter { code(it.readText()).contains("HumanMotion") }
            .map { it.relativeTo(main).path }
            .toSet()
        assertEquals(
            setOf(
                "core/life/phone/HumanMotion.kt", "core/life/phone/PhoneSpace.kt", "core/life/phone/PhoneOuting.kt",
                "core/life/phone/HisScreen.kt", "core/life/phone/PhonePrompt.kt", "accessibility/LentScreenHands.kt",
                // 1.0.19: the motor model her hands are built on, and what she is told of the screen's geometry
                "core/life/phone/MotorModel.kt", "core/life/phone/PhoneAwareness.kt"
            ),
            users
        )
        // The planner's own tap stays the plain tap it was.
        val service = code(source("accessibility/OpenDroidAccessibilityService.kt"))
        val click = service.substringAfter("fun clickCoordinates(").substringBefore("// --- Screen Text Extraction ---")
        assertTrue(click.contains("GestureDescription.StrokeDescription(path, 0, 100)"))
        // While his screen is lent, or a plan she started runs, no habit of his is learned from what opens.
        assertTrue(service.contains("if (!pkg.isNullOrBlank() && pkg != packageName && !hisScreen.lent && !agentLoop.herPlanInFlight()) {"))
    }

    @Test
    fun `her one line to him is the only way out, and what is kept is counts, labels and her search words`() {
        val outing = code(source("core/life/phone/PhoneOuting.kt"))
        assertEquals(1, Regex("""mind\.said\(""").findAll(outing).count())
        // 1.0.16: a say: line on any step (changed on purpose: once an outing before).
        assertTrue(outing.contains("if (step.said.isNotEmpty()) {"))
        // The log is written through its tally only.
        for (call in Regex("""\blog\.(\w+)\(""").findAll(outing).map { it.groupValues[1] }) {
            assertTrue(call, call in setOf("start", "update", "end", "phoneMinutes", "entries"))
        }
        // The record is built from counts, her search words and how it ended: never the screen, her thoughts or what she opened.
        val record = outing.substringAfter("OutingEntries.PhoneTime(").substringBefore("back(came(")
        for (never in listOf("labels", "screen", "thought", "seen", "reading", "step.")) assertFalse(never, record.contains(never))
        // Each step is her own call, counted as one, with her library offered the app she is in.
        val engine = code(source("core/persona/PersonaEngine.kt"))
        assertTrue(engine.contains("): OutingStep.Step? = withContext(ownLife.counted(OwnPurpose.OUTING_STEP)) {\n        stepOfHers(outing, sayUsed, nowMillis, kid, look = false, pictures = pictures, cues = phoneCues(app))"))
        val prompt = code(source("core/life/phone/PhonePrompt.kt"))
        assertTrue(prompt.contains("append(\"you are in \$name: his \$name app, on his phone, logged in as him. \")"))
        // 1.0.16: what is hers to do there, and what stays his, said as it is.
        assertTrue(prompt.contains("a permission, an install, his screen lock, or wiping or uninstalling something still ends this"))
        // A frame of his screen is in memory only, and its bytes are zeroed once looked at (I6).
        assertTrue(outing.contains("frame.bytes.fill(0)"))
        assertFalse(outing.contains("FileOutputStream") || outing.contains("writeBytes"))
    }
}
