package com.opendroid.ai.core.service

import com.opendroid.ai.core.agent.waitWithoutCancelling
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The alarm for her own time: one piece of scheduled work that runs once, at the time
 * she named, and is set again from what is stored. Nothing repeats by itself.
 */
class OwnTimeWorkerTest {

    private val main = File("src/main/java/com/opendroid/ai")
    private val worker = File(main, "core/service/OwnTimeWorker.kt").readText()
    private val service = File(main, "core/service/OpenDroidService.kt").readText()

    @Test
    fun `her moment is woken by work that runs once at her time, and nothing checks on a schedule any more`() {
        // No repeating work anywhere in the app's own sources looks whether it is time for her.
        val repeating = main.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .filter { it.readText().contains("PeriodicWorkRequestBuilder<") }
            .map { it.name }.toList()
        assertEquals(emptyList<String>(), repeating.filter { it.contains("OwnTime") || it.contains("CheckIn") || it.contains("Persona") })
        assertFalse(File(main, "core/service/CheckInWorker.kt").exists())
        assertFalse(worker.contains("Periodic"))

        val arm = worker.substringAfter("fun arm(").substringBefore("\n        }\n")
        assertTrue(arm.contains("OneTimeWorkRequestBuilder<OwnTimeWorker>()"))
        assertTrue(arm.contains(".setInitialDelay(delayMillis(atMillis, nowMillis, notBefore), TimeUnit.MILLISECONDS)"))
        // One alarm under one name, put in the place of whatever was set before; null takes it off.
        assertTrue(arm.contains("workManager.enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.REPLACE, request)"))
        assertTrue(arm.contains("workManager.cancelUniqueWork(WORK_NAME)"))
        // No network is asked for (her model may run on the phone), and no exact alarm or new permission.
        for (never in listOf("Constraints", "setRequiredNetworkType", "AlarmManager", "setExact", "setExpedited")) {
            assertFalse(never, worker.contains(never))
        }
        // It asks the system for nothing the app did not already have: the build's own diff leaves the manifest alone.
        assertFalse(File("src/main/AndroidManifest.xml").readText().contains("OwnTimeWorker"))
        // The old repeating check ran under the same name, so the first alarm replaces it.
        assertEquals("opendroid_persona_check_in", OwnTimeWorker.WORK_NAME)
    }

    @Test
    fun `a time that has passed is due at once, and a time ahead is waited for`() {
        assertEquals(0L, OwnTimeWorker.delayMillis(atMillis = 1_000, nowMillis = 5_000))
        assertEquals(0L, OwnTimeWorker.delayMillis(atMillis = 5_000, nowMillis = 5_000))
        assertEquals(20 * 60_000L, OwnTimeWorker.delayMillis(atMillis = 5_000 + 20 * 60_000L, nowMillis = 5_000))
    }

    @Test
    fun `after a run the work never runs again at once, whatever time is stored`() {
        // A stored time that stays in the past would otherwise set the alarm to now, run after run.
        assertEquals(60_000L, OwnTimeWorker.delayMillis(atMillis = 1_000, nowMillis = 5_000, earliest = 65_000))
        // A time later than the pause is not touched by it.
        assertEquals(600_000L, OwnTimeWorker.delayMillis(atMillis = 605_000, nowMillis = 5_000, earliest = 65_000))
        assertEquals(60_000L, OwnTimeWorker.AFTER_RUN_MILLIS)
        assertEquals(15 * 60_000L, OwnTimeWorker.AFTER_FAILURE_MILLIS)

        val work = worker.substringAfter("override suspend fun doWork(): Result {").substringBefore("companion object {")
        // The pause is set when the run ends, before the alarm is set again, and is the long one after an error.
        val pause = work.indexOf("notBefore = System.currentTimeMillis() + if (failed) AFTER_FAILURE_MILLIS else AFTER_RUN_MILLIS")
        assertTrue(pause >= 0)
        assertTrue(pause < work.indexOf("entryPoint().agentLoop().armOwnTime()"))
        assertTrue(work.substringAfter("} catch (e: Exception) {").startsWith("\n            failed = true"))
        // The switch in Settings is his own doing and does not wait for it.
        val look = worker.substringAfter("fun lookNow(context: Context) {").substringBefore("arm(context, System.currentTimeMillis())")
        assertTrue(look.contains("notBefore = 0L"))
    }

    @Test
    fun `the work lets her have the moment, shows what she marked for him, and sets the alarm again when it is over`() {
        val work = worker.substringAfter("override suspend fun doWork(): Result {").substringBefore("companion object {")
        val moment = work.indexOf("entryPoint.agentLoop().personaOwnTime(applicationContext)")
        val waits = work.indexOf("entryPoint.agentLoop().awaitCheckInAction(ACTION_WAIT_MILLIS)")
        val shown = work.indexOf("OpenDroidService.showCheckInNotification(applicationContext, line, showText, commandMark)")
        val plan = work.indexOf("OpenDroidService.showOwnTimePlanNotification(applicationContext)")
        val armed = work.indexOf("entryPoint().agentLoop().armOwnTime()")
        assertTrue(moment >= 0)
        // Her line is shown once the command she wrote with it has run its course, with what the
        // loop knows of that command by then, so that her line is not all he reads about it.
        assertTrue(waits > moment)
        assertTrue(shown > waits)
        assertTrue(work.indexOf("val commandMark = entryPoint.agentLoop().ownTimeCommandMark()") in waits until shown)
        // It is shown whatever ended the wait: a line she wrote is not lost with a wait that was cut short.
        assertTrue(work.substring(waits, shown).contains("} finally {"))
        assertTrue(plan > shown)
        assertTrue(armed > plan)
        // The notification follows the owner's choice about showing her words, read before the wait.
        assertTrue(work.indexOf("llmConfig.first().checkInShowsText") in moment until waits)
        // A plan of hers is announced by a notification only when one waits for his yes, never while she sleeps, and once for each plan.
        assertTrue(work.contains("if (waiting != null && !entryPoint.agentLoop().personaAsleep() && entryPoint.agentLoop().announceOwnTimePlanOnce(waiting)) {"))
        // The alarm is set again whatever became of the moment: after the block that can fail.
        assertTrue(armed > work.lastIndexOf("} finally {"))
        // Setting the alarm replaces the scheduled work, so while a moment is being had it does nothing.
        assertTrue(work.indexOf("inMoment.set(true)") in 0 until moment)
        // It is the first thing a moment's work does. Before that the work is only her stream's backstop, and has no
        // moment: where her mind runs, or can be started by starting her service.
        // Only his Stop comes before it (I17, StartPathsTest): while she sleeps by it the work does nothing at all.
        val gate = "// His Stop first (I17): while she sleeps by it, or before his first unlock, the backstop has\n        // nothing of hers to do, starts nothing and is not set again; he wakes her by opening her app.\n" +
            "        if (!mayRun(applicationContext)) return Result.success()\n"
        assertTrue(work.trimStart().startsWith(gate.trimStart()))
        assertTrue(work.trimStart().removePrefix(gate.trimStart()).trimStart().startsWith("// Her own time is her stream's NEAR and ALONE beats, woken by her clock (HerClock): this\n        // work is only the backstop. Where her mind does not run, her service is asked to start it.\n        if (mindRuns()) return backstop()\n        // Her mind could not be started from here: a moment of her own is had the old way.\n        // Before anything else: from here on the alarm must not be set by anyone but this work.\n        inMoment.set(true)"))
        assertTrue(work.indexOf("inMoment.set(false)") in waits until armed)
        assertTrue(worker.substringAfter("fun arm(").startsWith("context: Context, atMillis: Long?, nowMillis: Long = System.currentTimeMillis()) {\n            if (inMoment.get()) return"))
        // Inside the time the system allows scheduled work.
        assertTrue(OwnTimeWorker.ACTION_WAIT_MILLIS in 60_000L..9 * 60_000L)
        // A failure is logged by its kind only.
        for (line in worker.lines().filter { it.contains("Log.") }) assertTrue(line, line.contains("\${e.javaClass.simpleName}\")"))
        // The worker stays outside her package, like every caller but the loop and the service.
        assertFalse(worker.contains("core.persona."))
    }

    @Test
    fun `the persona is handed the alarm, and the service sets it from what is stored when it starts`() {
        val module = File(main, "di/OwnTimeModule.kt").readText()
        assertTrue(module.contains("fun provideOwnTimeAlarm(@ApplicationContext context: Context, mind: MindPresence): OwnTimeAlarm = OwnTimeAlarm { atMillis ->"))
        // While her stream runs the work is its backstop, kept at the backstop's pace whatever is stored.
        assertTrue(module.contains("OwnTimeWorker.arm(context, OwnTimeWorker.armAt(atMillis, streamRuns = mind.live, nowMillis = System.currentTimeMillis()))"))
        // The service has no timer of its own: it asks for the alarm to be set and nothing else.
        assertFalse(service.contains("delay("))
        assertFalse(service.contains("personaOwnTime("))
        assertTrue(service.contains("applyOwnTimeSchedule(persona.ownTimeIsOn(config))"))
        val apply = service.substringAfter("private fun applyOwnTimeSchedule(").substringBefore("// Only Speaking resets to Idle")
        assertTrue(apply.contains("if (ownTimeWanted == wanted) return"))
        assertTrue(apply.contains("agentLoop.armOwnTime()"))

        val loop = File(main, "core/agent/AgentLoop.kt").readText()
        val arm = loop.substringAfter("suspend fun armOwnTime() {").substringBefore("\n    }\n")
        // Whether he has talked to her is asked of the chat.
        assertTrue(arm.contains("persona.armOwnTime {"))
        assertTrue(arm.contains("any { it.sender == ChatMessage.Sender.USER }"))
        // Asked without making a chat: a phone he has never written on stays as it is.
        assertTrue(arm.contains("conversationRepository.currentSessionId.first() ?: return@armOwnTime false"))
        assertFalse(arm.contains("ensureCurrentSessionId"))
    }

    @Test
    fun `switching her own time in Settings sets the alarm right away, with or without the voice service`() {
        // The work is run once, now: it reads what is stored and sets the alarm when it ends, or takes it off.
        val look = worker.substringAfter("fun lookNow(context: Context) {").substringBefore("\n        }\n")
        assertTrue(look.contains("arm(context, System.currentTimeMillis())"))
        assertTrue(look.contains("} catch (e: Exception) {"))
        val model = File(main, "ui/viewmodel/SettingsViewModel.kt").readText()
        for (switch in listOf("fun updatePersonaCheckIns(", "fun updatePersonaOwnTimeMaxPerDay(")) {
            val body = model.substringAfter(switch).substringBefore("\n    }\n")
            // After the setting is saved, so the work reads the new one.
            assertTrue(switch, body.indexOf("configSaver.save(") in 0 until body.indexOf("com.opendroid.ai.core.service.OwnTimeWorker.lookNow(context)"))
        }
        // The service is not the only thing that sets the alarm: every change of the stored time does.
        val engine = File(main, "core/persona/PersonaEngine.kt").readText()
        assertEquals(9, Regex("""ownTimeAlarm\.set\(""").findAll(engine).count())
        for (changes in listOf(
            "suspend fun armOwnTime(", "suspend fun ownTimeAfterReply(", "suspend fun putOffOwnTime(", "suspend fun ownTimeOnUnlock(",
            "suspend fun ownTimeOnHearingHim(", "suspend fun ownMoment(", "suspend fun outingCameBack(", "suspend fun lieDownFromStream(",
            "suspend fun wokenByHimInStream("
        )) {
            val next = engine.substringAfter(changes).substringBefore("\n    /**")
            assertTrue(changes, next.contains("ownTimeAlarm.set("))
        }
    }

    @Test
    fun `the work stays until a command she wrote has run, and never stops it`() {
        val loop = File(main, "core/agent/AgentLoop.kt").readText()
        val action = loop.substringAfter("private fun startCheckInAction(").substringBefore("private suspend fun runPersonaAction(")
        assertTrue(action.contains("checkInAction = job"))
        val await = loop.substringAfter("suspend fun awaitCheckInAction(").substringBefore("private fun startCheckInAction(")
        assertTrue(await.contains("waitWithoutCancelling(checkInAction, timeoutMillis)"))
        assertFalse(await.contains(".cancel()"))
    }

    @Test
    fun `waiting for a job ends with the job or with the time, and leaves the job running`() = runBlocking {
        assertTrue(waitWithoutCancelling(null, timeoutMillis = 5_000))

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val quick = scope.launch { delay(20) }
            assertTrue(waitWithoutCancelling(quick, timeoutMillis = 5_000))
            assertTrue(quick.isCompleted)

            // A command that waits for his answer does not end by itself.
            val endless = scope.launch { awaitCancellation() }
            assertFalse(waitWithoutCancelling(endless, timeoutMillis = 50))
            assertTrue(endless.isActive)
            assertFalse(endless.isCancelled)
        } finally {
            scope.cancel()
        }
    }
}
