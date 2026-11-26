package com.opendroid.ai.actions

import android.content.Context
import android.content.ContextWrapper
import com.opendroid.ai.core.agent.ActionCategory
import com.opendroid.ai.core.agent.ActionSchema
import com.opendroid.ai.core.agent.ActionSequenceExecutor
import com.opendroid.ai.core.agent.HerPresence
import com.opendroid.ai.data.db.dao.MacroDao
import com.opendroid.ai.data.db.entities.MacroEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MacroActionsTest {
    private val context: Context = ContextWrapper(null)

    @Test
    fun `run macro dispatches decoded steps instead of returning raw JSON`() = runBlocking {
        val dao = InMemoryMacroDao(
            MacroEntity(
                id = "macro-1",
                name = "morning",
                trigger = "manual",
                stepsJson = "[{\"stepId\":\"one\",\"order\":1,\"description\":\"First\",\"action\":\"FIRST\"}]",
                isSystem = false,
                isEnabled = true
            )
        )
        val calls = mutableListOf<String>()
        val actions = MacroActions(
            macroDao = dao,
            actionSequenceExecutor = ActionSequenceExecutor(
                executeAction = { action, _, _ ->
                    calls += action
                    com.opendroid.ai.actions.base.ActionResult.Success()
                },
                hasAction = { true }
            ),
            herPresence = HerPresence.OFF
        )

        val result = actions.getActions().first { it.name == "RUN_MACRO" }
            .execute(mapOf("macroName" to "morning"), context)

        assertTrue(result.success)
        assertTrue(result.data!!.contains("completed successfully"))
        assertFalse(result.data!!.contains("stepsJson"))
        assertTrue(calls == listOf("FIRST"))
    }

    @Test
    fun `run macro reports missing and malformed data truthfully`() = runBlocking {
        val dao = InMemoryMacroDao(
            MacroEntity("bad", "bad", "manual", "not-json", false, true),
            MacroEntity("empty", "empty", "manual", "", false, true)
        )
        val actions = MacroActions(
            dao,
            ActionSequenceExecutor({ _, _, _ -> error("must not dispatch") }, { true }),
            HerPresence.OFF
        ).getActions().first { it.name == "RUN_MACRO" }

        val missing = actions.execute(mapOf("macroName" to "missing"), context)
        val malformed = actions.execute(mapOf("macroName" to "bad"), context)
        val empty = actions.execute(mapOf("macroName" to "empty"), context)

        assertFalse(missing.success)
        assertTrue(missing.error!!.contains("not found"))
        assertFalse(malformed.success)
        assertTrue(malformed.error!!.contains("invalid step data"))
        assertFalse(empty.success)
        assertTrue(empty.error!!.contains("no step data"))
    }

    @Test
    fun `delete macro removes a found custom macro`() = runBlocking {
        val dao = InMemoryMacroDao(MacroEntity("macro-1", "morning", "manual", "[]", false, true))
        val action = MacroActions(
            dao,
            ActionSequenceExecutor({ _, _, _ -> error("must not dispatch") }, { true }),
            HerPresence.OFF
        ).getActions().first { it.name == "DELETE_MACRO" }

        val result = action.execute(mapOf("macroName" to "morning"), context)

        assertTrue(result.success)
        assertEquals("Macro 'morning' deleted.", result.data)
        assertNull(dao.getMacroByName("morning"))
    }

    @Test
    fun `delete macro reports when the requested macro does not exist`() = runBlocking {
        val dao = InMemoryMacroDao()
        val action = MacroActions(
            dao,
            ActionSequenceExecutor({ _, _, _ -> error("must not dispatch") }, { true }),
            HerPresence.OFF
        ).getActions().first { it.name == "DELETE_MACRO" }

        val result = action.execute(mapOf("macroName" to "missing"), context)

        assertFalse(result.success)
        assertEquals("Macro with name 'missing' not found.", result.error)
    }

    @Test
    fun `delete macro refuses to remove a system macro`() = runBlocking {
        val dao = InMemoryMacroDao(MacroEntity("system-1", "startup", "manual", "[]", true, true))
        val action = MacroActions(
            dao,
            ActionSequenceExecutor({ _, _, _ -> error("must not dispatch") }, { true }),
            HerPresence.OFF
        ).getActions().first { it.name == "DELETE_MACRO" }

        val result = action.execute(mapOf("macroName" to "startup"), context)

        assertFalse(result.success)
        assertEquals("System macro 'startup' cannot be deleted.", result.error)
        assertTrue(dao.getMacroByName("startup") != null)
    }

    @Test
    fun `delete macro reports failure when the DAO leaves the macro in place`() = runBlocking {
        val dao = InMemoryMacroDao(
            MacroEntity("macro-1", "morning", "manual", "[]", false, true),
            deleteSucceeds = false
        )
        val action = MacroActions(
            dao,
            ActionSequenceExecutor({ _, _, _ -> error("must not dispatch") }, { true }),
            HerPresence.OFF
        ).getActions().first { it.name == "DELETE_MACRO" }

        val result = action.execute(mapOf("macroName" to "morning"), context)

        assertFalse(result.success)
        assertEquals("Couldn't delete macro 'morning'.", result.error)
        assertTrue(dao.getMacroByName("morning") != null)
    }

    @Test
    fun `list macros reports when none are saved`() = runBlocking {
        val action = MacroActions(
            InMemoryMacroDao(),
            ActionSequenceExecutor({ _, _, _ -> error("must not dispatch") }, { true }),
            HerPresence.OFF
        ).getActions().first { it.name == "LIST_MACROS" }

        val result = action.execute(emptyMap(), context)

        assertTrue(result.success)
        assertEquals("No macros found.", result.data)
    }

    @Test
    fun `list macros returns names without exposing stored step data`() = runBlocking {
        val dao = InMemoryMacroDao(
            MacroEntity("macro-2", "evening", "manual", "secret-evening-steps", false, true),
            MacroEntity("macro-1", "morning", "manual", "secret-morning-steps", false, true)
        )
        val action = MacroActions(
            dao,
            ActionSequenceExecutor({ _, _, _ -> error("must not dispatch") }, { true }),
            HerPresence.OFF
        ).getActions().first { it.name == "LIST_MACROS" }

        val result = action.execute(emptyMap(), context)

        assertTrue(result.success)
        assertEquals("Saved macros:\n- evening\n- morning", result.data)
        assertFalse(result.data!!.contains("secret-"))
    }

    @Test
    fun `in a plan he approved on the card, a macro edited since then does not run`() = runBlocking {
        val shown = "[{\"stepId\":\"one\",\"order\":1,\"description\":\"Text\",\"action\":\"FIRST\",\"params\":{\"text\":\"on my way\"}}]"
        val edited = "[{\"stepId\":\"one\",\"order\":1,\"description\":\"Text\",\"action\":\"FIRST\",\"params\":{\"text\":\"something else\"}}]"
        val dao = InMemoryMacroDao(MacroEntity("m", "leaving", "manual", shown, false, true))
        val approvals = com.opendroid.ai.core.agent.MacroApprovals()
        val calls = mutableListOf<String>()
        val run = MacroActions(
            dao,
            ActionSequenceExecutor({ action, _, _ -> calls += action; com.opendroid.ai.actions.base.ActionResult.Success() }, { true }),
            HerPresence.ON,
            approvals
        ).getActions().first { it.name == "RUN_MACRO" }
        approvals.shown("plan-1", mapOf("leaving" to com.opendroid.ai.core.agent.MacroApprovals.of(shown)))

        // He edits the macro after the card was shown, then says yes.
        dao.insertMacro(MacroEntity("m", "leaving", "manual", edited, false, true))
        approvals.running("plan-1")
        val refused = run.execute(mapOf("macroName" to "leaving"), context)

        assertFalse(refused.success)
        assertEquals(com.opendroid.ai.core.agent.MacroApprovals.changedLine("leaving"), refused.error)
        assertTrue(calls.isEmpty())

        // As the card showed it, it runs; and outside a plan approved on a card nothing is checked.
        dao.insertMacro(MacroEntity("m", "leaving", "manual", shown, false, true))
        assertTrue(run.execute(mapOf("macroName" to "leaving"), context).success)
        approvals.stopped("plan-1")
        dao.insertMacro(MacroEntity("m", "leaving", "manual", edited, false, true))
        assertTrue(run.execute(mapOf("macroName" to "leaving"), context).success)
    }

    @Test
    fun `a macro switched on or made since the card does not run, unless the plan made it itself`() = runBlocking {
        val steps = "[{\"stepId\":\"one\",\"order\":1,\"description\":\"First\",\"action\":\"FIRST\"}]"
        val dao = InMemoryMacroDao(MacroEntity("off", "quiet", "manual", steps, false, false))
        val approvals = com.opendroid.ai.core.agent.MacroApprovals()
        val actions = MacroActions(
            dao,
            ActionSequenceExecutor({ _, _, _ -> com.opendroid.ai.actions.base.ActionResult.Success() }, { true }),
            HerPresence.ON,
            approvals
        ).getActions()
        val run = actions.first { it.name == "RUN_MACRO" }
        val create = actions.first { it.name == "CREATE_MACRO" }
        val notRun = com.opendroid.ai.core.agent.MacroApprovals.NOT_RUN
        approvals.shown("plan-2", mapOf("quiet" to notRun, "later" to notRun, "own" to notRun))
        approvals.running("plan-2")

        // Switched off when the card was shown, on since: not under that yes.
        dao.insertMacro(MacroEntity("off", "quiet", "manual", steps, false, true))
        assertFalse(run.execute(mapOf("macroName" to "quiet"), context).success)
        // Missing when the card was shown, made by hand since.
        dao.insertMacro(MacroEntity("new", "later", "manual", steps, false, true))
        assertFalse(run.execute(mapOf("macroName" to "later"), context).success)
        // Made by a step of the plan itself: the card showed those steps.
        assertTrue(create.execute(mapOf("name" to "own", "steps" to steps), context).success)
        assertTrue(run.execute(mapOf("macroName" to "own"), context).success)
    }

    @Test
    fun `macro management actions are registered with the expected schemas`() {
        val delete = ActionSchema.getAction("DELETE_MACRO")
        val list = ActionSchema.getAction("LIST_MACROS")

        assertEquals(ActionCategory.MACRO, delete!!.category)
        assertEquals(listOf("macroName"), delete.params.map { it.name })
        assertTrue(delete.params.single().required)
        assertTrue(delete.neverAutoApprove)
        val (missingDeleteParam, _) = ActionSchema.validateParams("DELETE_MACRO", emptyMap())
        assertTrue(missingDeleteParam is ActionSchema.ValidationResult.MissingParams)

        assertEquals(ActionCategory.MACRO, list!!.category)
        assertTrue(list.params.isEmpty())
    }

    @Test
    fun `schedule macro refuses, since nothing runs a macro on a timer, and changes or creates no macro`() = runBlocking {
        val stored = MacroEntity("macro-1", "morning", "manual", "[]", false, true)
        val dao = InMemoryMacroDao(stored)
        val action = MacroActions(
            dao,
            ActionSequenceExecutor({ _, _, _ -> error("must not dispatch") }, { true }),
            HerPresence.OFF
        ).getActions().first { it.name == "SCHEDULE_MACRO" }

        val known = action.execute(mapOf("macroName" to "morning", "cronExpression" to "0 7 * * *"), context)
        val unknown = action.execute(mapOf("macroName" to "evening", "cronExpression" to "0 21 * * *"), context)

        assertFalse(known.success)
        assertEquals("Macros can't run on a timer in this build. When you want it, say \"run morning\".", known.error)
        assertFalse(unknown.success)
        assertFalse(unknown.error!!.contains("scheduled"))
        assertEquals(listOf(stored), dao.getAllMacros())
    }

    @Test
    fun `the planner is told that schedule macro only refuses`() {
        val schedule = ActionSchema.getAction("SCHEDULE_MACRO")!!
        assertTrue(schedule.description.startsWith("Macros cannot run on a timer in this build"))
        assertFalse(schedule.description.contains("Schedules a macro"))
    }

    @Test
    fun `nothing in the app reads a stored macro time, so nothing writes one`() {
        val main = java.io.File("src/main/java/com/opendroid/ai").walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .joinToString("\n") { it.readText() }
        assertFalse(main.contains("\"cron:"))
        assertFalse(main.contains("Voice TriggerPhrase"))
        assertFalse(main.contains("Schedule macros with cron expressions"))
    }

    private class InMemoryMacroDao(
        vararg initial: MacroEntity,
        private val deleteSucceeds: Boolean = true
    ) : MacroDao {
        private val macros = initial.toMutableList()
        private val flow = MutableStateFlow(macros.toList())

        override fun getAllMacrosFlow(): Flow<List<MacroEntity>> = flow
        override suspend fun getAllMacros(): List<MacroEntity> = macros.toList()
        override suspend fun getMacroById(id: String): MacroEntity? = macros.firstOrNull { it.id == id }
        override suspend fun getMacroByName(name: String): MacroEntity? = macros.firstOrNull { it.name == name }
        override suspend fun insertMacro(macro: MacroEntity) {
            macros.removeAll { it.id == macro.id }
            macros += macro
            flow.value = macros.toList()
        }
        override suspend fun deleteMacro(id: String) {
            if (!deleteSucceeds) return
            macros.removeAll { it.id == id }
            flow.value = macros.toList()
        }
        override suspend fun clearAllMacros() {
            macros.clear()
            flow.value = emptyList()
        }
    }
}
