package com.opendroid.ai.core.persona

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * What her sleep may reach, read off the source like [PersonaWallTest]: her sleep pass
 * is one request of hers, on her own model and by the route rules of her notebook pass;
 * the alarm has one truth; the rules of her sleep and her moods are pure text and time;
 * and nothing of her notebook is ever deleted by the app on its own.
 */
class PersonaSleepWallTest {

    private val main = File("src/main/java/com/opendroid/ai")
    private val engine = File(main, "core/persona/PersonaEngine.kt").readText()
    private val sleepPass = engine.substringAfter("private suspend fun sleepPass(").substringBefore("suspend fun commandRoute(")
    private val sleepRing = engine.substringAfter("private suspend fun sleepRing(").substringBefore("private suspend fun sleepPass(")

    @Test
    fun `her sleep pass is one request of hers on her own model, by the route rules of her notebook pass`() {
        assertTrue(sleepPass.contains("val heldBack = config.holdsBackDetails(RouteClassifier.personaRoute(config))"))
        assertTrue(sleepPass.contains("val unseen = notesLeftOut(heldBack, ownerName())"))
        assertTrue(sleepPass.contains("leaveOut = unseen,"))
        assertTrue(sleepPass.contains("PersonaNotes.besideUnseen(withoutFixedPoints(plan.notes, nowMillis), memory.notes(), unseen, shownKeys = review.shownKeys)"))
        assertTrue(sleepPass.contains("val sinceWoke = if (heldBack) emptyList() else thoughts.latest(PersonaThoughts.SLEEP_BUDGET_CHARS)"))
        assertTrue(sleepPass.contains("leaveOut = if (heldBack) PersonaMood.aboutHim(owner) else null"))
        // What she let go is held back the same way, the few the page lists and every one a back line can reach.
        assertTrue(sleepPass.contains("memory.archivedLately(\n                PersonaSleepPass.LET_GO_SHOWN,\n                leaveOut = unseen,"))
        assertTrue(sleepPass.contains("PersonaSleepPass.plan(reading, review.shownKeys, memory.restorableKeys())"))
        // One call, through the one door every request of hers goes through, and no other model.
        assertEquals(1, Regex("""answeredWhole\(""").findAll(sleepPass).count())
        assertTrue(sleepPass.contains("answeredWhole(chatProvider(config), withChatModel(PersonaSleepPass.request(store.card(), owner, page), config))"))
        assertEquals(0, Regex("""\.(complete|streamComplete)\(""").findAll(sleepPass).count())
        for (other in listOf("getActiveProvider", "getProviderByName", "llmProviderFactory", "memoryManager", "contextPieces", "relevantContext", "underText", "library.")) {
            assertFalse(other, sleepPass.contains(other))
        }
        // It holds the notebook's flag, and a notebook emptied while it ran is not written into.
        assertTrue(sleepPass.contains("if (!reflecting.compareAndSet(false, true)) return PersonaSleep.Repair.failed(nowMillis)"))
        assertTrue(sleepPass.indexOf("if (memory.emptiedAtMillis >= started) return PersonaSleep.Repair.failed(nowMillis)") in 0 until sleepPass.indexOf("memory.restore("))
        // In the order the design sets: back, notes, fade, marks, feelings, the thought of the night, what was not taken.
        val order = listOf("memory.restore(", "memory.apply(placed)", "memory.fade(plan.fade)", "memory.updateHow {", "memory.updateMood {", "keepThought(plan.prose, nowMillis)", "memory.recordNotTaken(")
            .map { sleepPass.indexOf(it) }
        assertTrue(order.toString(), order.all { it >= 0 } && order == order.sorted())
        // Before the pass, what the notebook has not read yet is read by her notebook pass.
        // It is waited for in the turn this ring already has, where it has one (a moment the old way), so that the two never wait on each other.
        assertTrue(sleepRing.indexOf("onReply(catchUp = true, inTurn = turn.here(), givesWayInSleep = givesWay)?.join()") in 0 until sleepRing.indexOf("sleepPass(config, night, nowMillis, zone)"))
        assertTrue(sleepRing.indexOf("PersonaSleep.beforeRepair(state, nowMillis)") in 0 until sleepRing.indexOf("onReply(catchUp = true,"))
        // Her pass has her turn, and is had only in the sleep it rang for: woken meanwhile, it is not begun.
        val taken = sleepRing.indexOf("turn.take(HerTurn.Holder.SLEEP_PASS, givesWayInSleep = givesWay) {")
        assertTrue(taken in 0 until sleepRing.indexOf("sleepPass(config, night, nowMillis, zone)"))
        assertTrue(sleepRing.indexOf("if (memory.ownTime().asleepSince != night.asleepSince) {") in taken until sleepRing.indexOf("sleepPass(config, night, nowMillis, zone)"))
        assertTrue(sleepRing.contains("PersonaSleep.afterRepair(memory.ownTime(), night.asleepSince, repair)"))
    }

    @Test
    fun `her sleep stands after the facts of a moment, the ring is the first thing a moment looks at, and the alarm is set where it always was`() {
        val facts = engine.indexOf("private fun momentFacts(")
        val ring = engine.indexOf("private suspend fun sleepRing(")
        val pass = engine.indexOf("private suspend fun sleepPass(")
        assertTrue(facts in 0 until ring)
        assertTrue(ring < pass)
        val moment = engine.substringAfter("suspend fun ownMoment(").substringBefore("private fun momentFacts(")
        assertTrue(moment.contains("try {\n            if (sleepRing(config, nowMillis, zone)) return null\n"))
        // Arming, after a reply, putting off, after a moment, an unlock that brings her next moment
        // forward, his voice heard again that does the same, her coming back from an outing,
        // which brings it forward too, her lying down from her stream of beats, and a message of
        // his that wakes her there.
        assertEquals(9, Regex("""ownTimeAlarm\.set\(""").findAll(engine).count())
        val unlock = engine.substringAfter("suspend fun ownTimeOnUnlock(").substringBefore("suspend fun ownTimeOnHearingHim(")
        assertEquals(1, Regex("""ownTimeAlarm\.set\(sooner\)""").findAll(unlock).count())
        val heard = engine.substringAfter("suspend fun ownTimeOnHearingHim(").substringBefore("data class OwnMoment(")
        assertEquals(1, Regex("""ownTimeAlarm\.set\(sooner\)""").findAll(heard).count())
        // An unlock leaves her sleep alone: it brings nothing forward while she is in one.
        assertTrue(File(main, "core/persona/PersonaOwnTime.kt").readText().contains(
            "if (!state.on || PersonaSleep.isMarked(state) || state.failures > 0 || bounds.maxPerDay <= 0) return null"
        ))
        assertFalse(sleepRing.contains("ownTimeAlarm"))
        assertFalse(sleepPass.contains("ownTimeAlarm"))
        // Asleep, what she wrote in reply to his message wakes her, and nothing or << sleep: on lets her sleep on; the branch stands
        // before the one that leaves a named time alone.
        val afterReply = engine.substringAfter("suspend fun ownTimeAfterReply(").substringBefore("suspend fun putOffOwnTime(")
        val asleep = afterReply.indexOf("if (wrote && sleep != PersonaSleep.Ask.On) PersonaSleep.wokenByHim(state, nowMillis, zone, bounds) else state")
        assertTrue(asleep in 0 until afterReply.indexOf("else -> return"))
        // Switched off, or seen switched on again, she is awake.
        val arm = engine.substringAfter("suspend fun armOwnTime(").substringBefore("suspend fun ownTimeAfterReply(")
        assertEquals(2, Regex("""PersonaSleep\.cleared\(state\)""").findAll(arm).count())
        // No line about a result is asked of her at all, asleep or awake: what the phone did is the phone's row.
        assertFalse(engine.contains("suspend fun resultLine("))
        // The worker and the service are not touched by her sleep: the one alarm path stays the truth.
        for (file in listOf("core/service/OwnTimeWorker.kt", "core/service/OpenDroidService.kt")) {
            val text = File(main, file).readText()
            assertFalse(file, text.contains("PersonaSleep"))
            assertFalse(file, text.contains("sleepPass"))
        }
    }

    @Test
    fun `the rules of her sleep, her sleep pass and her moods are text and time, and reach nothing`() {
        for (name in listOf("PersonaSleep.kt", "PersonaSleepPass.kt", "PersonaMood.kt")) {
            val text = File(main, "core/persona/$name").readText()
            val imports = text.lines().filter { it.startsWith("import ") }
            for (import in imports) {
                assertFalse("$name: $import", import.contains("android"))
                assertFalse("$name: $import", import.contains("LLMProvider"))
                assertFalse("$name: $import", import.contains("repository", ignoreCase = true))
                assertFalse("$name: $import", import.contains("kotlinx.coroutines"))
            }
            for (reach in listOf("Log.", "MemoryRepository", "PersonaMemory", "PersonaEngine", "settingsRepository", "ownTimeAlarm")) {
                assertFalse("$name: $reach", text.contains(reach))
            }
            assertFalse(name, text.contains("PersonaThoughts,"))
        }
    }

    @Test
    fun `no note of hers is deleted by the app but into her archive, except when the owner empties her notebook`() {
        val memory = File(main, "core/persona/PersonaMemory.kt").readText()
        val empty = memory.substringAfter("suspend fun empty(): Emptied {").substringBefore("\n    }\n")
        val outside = memory.replace(empty, "")
        val lines = outside.lines()
        val deletes = lines.indices.filter { lines[it].contains("memoryRepository.deleteMemory(") }
        assertTrue(deletes.isNotEmpty())
        for (index in deletes) {
            val line = lines[index]
            // A row the app keeps beside her notes, by its own name.
            if (Regex("""deleteMemory\((LEFT_BEHIND_KEY|NOT_TAKEN_KEY|MOOD_KEY|HOW_KEY)\)""").containsMatchIn(line)) continue
            // Anything else is a note, and the line before it keeps it in her archive.
            assertTrue(line, line.contains("memoryRepository.deleteMemory(row.key)"))
            assertTrue(lines[index - 1], lines[index - 1].trim().startsWith("archive(row, why, how)"))
        }
        // The one function that does that, used by every way a note leaves her page.
        assertEquals(1, Regex("""memoryRepository\.deleteMemory\(row\.key\)""").findAll(memory).count())
        assertTrue(memory.contains("letGo(row, FADED, marks[key])"))
        assertTrue(memory.contains("letGo(row, ROOM, marks[note.storageKey])"))
        assertTrue(memory.contains("archive(old, REPLACED, marks[note.storageKey])"))
        // Emptying is the owner's act, from the card screen alone.
        val callers = main.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .filter { Regex("""memory\.empty\(\)""").containsMatchIn(it.readText()) }
            .map { it.relativeTo(main).path.replace('\\', '/') }.toSet()
        assertEquals(setOf("ui/viewmodel/PersonaViewModel.kt"), callers)
    }

    @Test
    fun `her sleep logs only what kind of failure it was`() {
        val logCall = Regex("""\bLog\.[vdiwe]\(""")
        for (body in listOf(sleepRing, sleepPass)) {
            for (line in body.lines().filter { logCall.containsMatchIn(it) }) {
                assertTrue(line, line.contains("\${e.javaClass.simpleName}\")") || line.contains("?: e.javaClass.simpleName}\")"))
            }
        }
        val reflect = engine.substringAfter("internal suspend fun reflect(").substringBefore("class Heard(")
        assertFalse(reflect.contains("Log."))
    }
}
