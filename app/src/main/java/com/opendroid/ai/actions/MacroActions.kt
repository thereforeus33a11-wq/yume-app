package com.opendroid.ai.actions

import android.content.Context
import android.util.Log
import com.opendroid.ai.actions.base.Action
import com.opendroid.ai.actions.base.ActionResult
import com.opendroid.ai.core.agent.ActionSequenceExecutor
import com.opendroid.ai.core.agent.HerPresence
import com.opendroid.ai.core.agent.MacroApprovals
import com.opendroid.ai.data.db.dao.MacroDao
import com.opendroid.ai.data.db.entities.MacroEntity
import com.opendroid.ai.data.models.PlanStep
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The planner's macro actions. RUN_MACRO decides what of a saved macro runs before any of
 * it does ([MacroRun]): with her on ([HerPresence]) a macro he switched off does not run
 * and nothing goes to a sender that only sends. With her off it runs as stock, except that
 * an auto-reply step is left out, since auto-reply is off in this build whoever is on.
 */
@Singleton
class MacroActions @Inject constructor(
    private val macroDao: MacroDao,
    private val actionSequenceExecutor: ActionSequenceExecutor,
    private val herPresence: HerPresence,
    private val approvals: MacroApprovals = MacroApprovals()
) {

    fun getActions(): List<Action> = listOf(
        RunMacroAction(macroDao, actionSequenceExecutor, herPresence, approvals),
        CreateMacroAction(macroDao, approvals),
        ScheduleMacroAction(),
        DeleteMacroAction(macroDao),
        ListMacrosAction(macroDao)
    )

    private class RunMacroAction(
        private val macroDao: MacroDao,
        private val actionSequenceExecutor: ActionSequenceExecutor,
        private val herPresence: HerPresence,
        private val approvals: MacroApprovals
    ) : Action {
        override val name: String = "RUN_MACRO"
        private val json = Json { ignoreUnknownKeys = true }

        override suspend fun execute(params: Map<String, String>, context: Context): ActionResult {
            val macroName = params["macroName"] ?: return ActionResult(false, null, "macroName parameter missing")
            return try {
                val macro = macroDao.getMacroByName(macroName)
                    ?: return ActionResult(false, null, "Macro with name '$macroName' not found.")
                // While she is on, a macro he switched off does not run.
                val herOn = herPresence.isOn()
                // In a plan he approved on the card, the macro runs only as the card showed
                // it: one edited, switched on or made since then does not run under that yes.
                if (approvals.changed(macroName, MacroRun.asApproved(macro, herOn))) {
                    return ActionResult(false, null, MacroApprovals.changedLine(macroName))
                }
                MacroRun.refusal(macro, herOn)?.let { return it }
                if (macro.stepsJson.isBlank()) {
                    return ActionResult(false, null, "Macro '$macroName' has no step data.")
                }
                val steps = try {
                    json.decodeFromString<List<PlanStep>>(macro.stepsJson)
                } catch (e: SerializationException) {
                    // The parser's message quotes the stored steps, which hold what the macro sends and to whom.
                    Log.e("RunMacro", "Invalid steps in a stored macro: ${e.javaClass.simpleName}")
                    return ActionResult(false, null, "Macro '$macroName' has invalid step data.")
                }
                // An auto-reply step is left out, and with her on so is a step to nobody but an
                // address or number that only sends, the way a plan's step would be; one that also
                // reaches people runs without that address. The result says so. The run goes on the
                // record of what the phone did under the macro's name, the skipped steps on it as
                // not run and why, even when nothing of it ran.
                val sorted = MacroRun.sort(steps, herOn)
                val run = MacroRun.onRecord(macroName, steps, sorted)
                if (sorted.toRun.isEmpty() && sorted.skipped.isNotEmpty()) {
                    actionSequenceExecutor.recordNothingRan(run)
                    return MacroRun.nothingRan(macroName, sorted.skipped)
                }
                MacroRun.withSkips(actionSequenceExecutor.execute(sorted.toRun, context, run), sorted)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.e("RunMacro", "Macro failed: ${e.javaClass.simpleName}")
                ActionResult(false, null, "Couldn't run macro '$macroName' right now.")
            }
        }
    }

    private class CreateMacroAction(private val macroDao: MacroDao, private val approvals: MacroApprovals) : Action {
        override val name: String = "CREATE_MACRO"
        override suspend fun execute(params: Map<String, String>, context: Context): ActionResult {
            val name = params["name"] ?: return ActionResult(false, null, "name parameter missing")
            val steps = params["steps"] ?: return ActionResult(false, null, "steps parameter missing")
            return try {
                val entity = MacroEntity(
                    id = UUID.randomUUID().toString(),
                    name = name,
                    trigger = "manual",
                    stepsJson = steps,
                    isSystem = false,
                    isEnabled = true
                )
                macroDao.insertMacro(entity)
                // A plan that makes a macro and then runs it showed these steps on its card.
                approvals.made(name, steps)
                ActionResult(true, "Macro '$name' is ready to go!", null)
            } catch (e: Exception) {
                Log.e("CreateMacro", "Create failed: ${e.javaClass.simpleName}")
                ActionResult(false, null, "Couldn't create that macro.")
            }
        }
    }

    /**
     * Macros do not run on a timer in this build: nothing reads a stored time, and a macro
     * run while he is away would send its stored words before he had seen them (plan rule 7).
     * So this refuses and says how a macro is run. It changes no macro and creates none.
     */
    private class ScheduleMacroAction : Action {
        override val name: String = "SCHEDULE_MACRO"
        override suspend fun execute(params: Map<String, String>, context: Context): ActionResult =
            ActionResult.Failure(errorMsg = refusal(params["macroName"]))

        companion object {
            fun refusal(macroName: String?): String {
                val name = macroName?.trim()?.takeIf { it.isNotEmpty() }
                val ask = if (name != null) "say \"run $name\"" else "ask for it by name"
                return "Macros can't run on a timer in this build. When you want it, $ask."
            }
        }
    }

    private class DeleteMacroAction(private val macroDao: MacroDao) : Action {
        override val name: String = "DELETE_MACRO"

        override suspend fun execute(params: Map<String, String>, context: Context): ActionResult {
            val macroName = params["macroName"] ?: return ActionResult(false, null, "macroName parameter missing")
            return try {
                val macro = macroDao.getMacroByName(macroName)
                    ?: return ActionResult(false, null, "Macro with name '$macroName' not found.")
                if (macro.isSystem) {
                    return ActionResult(false, null, "System macro '$macroName' cannot be deleted.")
                }

                macroDao.deleteMacro(macro.id)
                if (macroDao.getMacroById(macro.id) != null) {
                    return ActionResult(false, null, "Couldn't delete macro '$macroName'.")
                }
                ActionResult(true, "Macro '$macroName' deleted.", null)
            } catch (e: Exception) {
                Log.e("DeleteMacro", "Delete failed", e)
                ActionResult(false, null, "Couldn't delete macro '$macroName'.")
            }
        }
    }

    private class ListMacrosAction(private val macroDao: MacroDao) : Action {
        override val name: String = "LIST_MACROS"

        override suspend fun execute(params: Map<String, String>, context: Context): ActionResult {
            return try {
                val macroNames = macroDao.getAllMacros()
                    .map { it.name }
                    .sorted()
                val message = if (macroNames.isEmpty()) {
                    "No macros found."
                } else {
                    "Saved macros:\n${macroNames.joinToString("\n") { "- $it" }}"
                }
                ActionResult(true, message, null)
            } catch (e: Exception) {
                Log.e("ListMacros", "List failed", e)
                ActionResult(false, null, "Couldn't list your macros.")
            }
        }
    }
}
