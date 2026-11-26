package com.opendroid.ai.core.agent

import android.content.Context
import com.opendroid.ai.actions.base.ActionResult
import com.opendroid.ai.core.crash.CrashLogRedactor
import com.opendroid.ai.core.record.PhoneRecorder
import com.opendroid.ai.core.record.PlanEntries
import com.opendroid.ai.core.record.RunEntries
import com.opendroid.ai.core.record.SequenceRun
import com.opendroid.ai.data.models.PlanStep
import com.opendroid.ai.data.models.StepStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * What a completed step records as its result, which later steps read through `$sN`.
 * Only the action's own data, never a note about how it got there.
 */
internal fun completedStepResult(result: ActionResult): String =
    result.data ?: "Completed successfully."

/**
 * The common ordered action-dispatch seam used by Plans and saved Macros.
 *
 * Macro execution is deliberately linear: a failed step stops the sequence.
 * A step may run one configured fallback action, but a fallback never gets a
 * fallback of its own.
 *
 * A whole run of saved steps ([execute], for a macro or a routine) goes on the record of
 * what the phone did ([recorder]) as one entry with every step inside it, each as it ran
 * (a fallback that ran in a step's place is named, not the action that failed first). The
 * single steps the plan loop dispatches are recorded with their plan instead.
 */
class ActionSequenceExecutor(
    private val executeAction: suspend (String, Map<String, String>, Context) -> ActionResult,
    private val hasAction: (String) -> Boolean,
    private val recorder: PhoneRecorder = PhoneRecorder.NONE,
    private val clock: () -> Long = System::currentTimeMillis
) {

    data class StepExecution(
        val step: PlanStep,
        val resolvedParams: Map<String, String>,
        val primaryResult: ActionResult,
        val fallbackResult: ActionResult? = null
    ) {
        val finalResult: ActionResult
            get() = fallbackResult ?: primaryResult

        val usedFallback: Boolean
            get() = fallbackResult != null
    }

    /** Dispatches one primary action through the normal ActionDispatcher path. */
    suspend fun dispatch(
        action: String,
        params: Map<String, String>,
        context: Context
    ): ActionResult = try {
        executeAction(action, params, context)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        ActionResult.Failure(
            errorMsg = e.localizedMessage ?: "Unknown execution error"
        )
    }

    /**
     * Resolves both `$stepId` and `$$stepId` references from completed steps.
     * The double-dollar form is retained for compatibility with the existing
     * AgentLoop executor and is replaced before the single-dollar form. A `.result`
     * suffix names the same value, so it is consumed with the reference rather than
     * left behind after the result.
     */
    fun resolveParameters(
        params: Map<String, String>,
        completedResults: Map<String, String>
    ): Map<String, String> = params.mapValues { (_, value) ->
        completedResults.entries
            .sortedByDescending { it.key.length }
            .fold(value) { resolved, (stepId, result) ->
                val doubleReference = "$" + "$" + stepId
                val singleReference = "$" + stepId
                resolved
                    .replace("$doubleReference.result", result)
                    .replace("$singleReference.result", result)
                    .replace(doubleReference, result)
                    .replace(singleReference, result)
            }
    }

    /** Resolves references using only completed PlanStep results. */
    fun resolveParameters(
        params: Map<String, String>,
        priorSteps: List<PlanStep>
    ): Map<String, String> = resolveParameters(
        params = params,
        completedResults = priorSteps.asSequence()
            .filter { it.status == StepStatus.COMPLETED && it.result != null }
            .associate { it.stepId to it.result!! }
    )

    /**
     * Executes a step and, when appropriate, its single fallback action. [onFallback] is
     * told just before the fallback is dispatched, so that a run stopped while the fallback
     * is under way is known to have been running the fallback.
     */
    suspend fun executeStep(
        step: PlanStep,
        completedResults: Map<String, String>,
        context: Context,
        onFallback: () -> Unit = {}
    ): StepExecution {
        val resolvedParams = resolveParameters(step.params, completedResults)
        val primaryResult = dispatch(step.action, resolvedParams, context)
        val fallbackResult = if (shouldAttemptFallback(primaryResult, step)) {
            // A cancel during the primary must not fire the fallback.
            currentCoroutineContext().ensureActive()
            onFallback()
            dispatch(step.fallback, resolvedParams, context)
        } else {
            null
        }
        return StepExecution(
            step = step,
            resolvedParams = resolvedParams,
            primaryResult = primaryResult,
            fallbackResult = fallbackResult
        )
    }

    /** Whether the existing Plan fallback behavior applies to this result. */
    fun shouldAttemptFallback(result: ActionResult, step: PlanStep): Boolean =
        !result.success &&
            step.fallback.isNotBlank() &&
            hasAction(step.fallback) &&
            result !is ActionResult.UnknownAction &&
            result !is ActionResult.PendingUserAction &&
            result !is ActionResult.UserActionRequired &&
            result !is ActionResult.Declined

    /**
     * Runs a complete saved macro. Later steps are not dispatched after a
     * failure, so the returned result cannot claim work that did not happen.
     *
     * With [run] (which macro or routine this is) the run goes on the record when it
     * ends, however it ends: what was done, what failed, what was left open for him
     * (a draft waiting for his tap), what was under way when it was stopped, and what
     * never ran, the steps its caller kept back ([SequenceRun.leftOut]) among them. What
     * a step returned is not kept there.
     */
    suspend fun execute(
        steps: List<PlanStep>,
        context: Context,
        run: SequenceRun? = null
    ): ActionResult {
        if (steps.isEmpty()) {
            return ActionResult.Failure("Macro contains no executable steps.")
        }

        val orderedSteps = steps.sortedWith(compareBy<PlanStep> { it.order })
        val completedResults = linkedMapOf<String, String>()
        // How each step stands, for the record. Results are not kept in it.
        val standing = orderedSteps.map { it.copy(status = StepStatus.PENDING, result = null, error = null) }.toMutableList()
        val startedAt = clock()
        var ending: PlanEntries.Ending = PlanEntries.Ending.Stopped()
        var handedOver: String? = null
        // The fallbacks that ran in the place of a step that failed: the record names what really ran.
        val fallbacks = mutableMapOf<String, String>()

        try {
            orderedSteps.forEachIndexed { index, step ->
                currentCoroutineContext().ensureActive()
                standing[index] = standing[index].copy(status = StepStatus.RUNNING)
                val execution = executeStep(step, completedResults, context) { fallbacks[step.stepId] = step.fallback }
                val result = execution.finalResult
                if (result is ActionResult.Declined) {
                    standing[index] = standing[index].copy(status = StepStatus.FAILED)
                    ending = PlanEntries.Ending.Declined(step.stepId)
                    return result
                }
                if (!result.success) {
                    standing[index] = standing[index].copy(status = StepStatus.FAILED, error = result.error)
                    if (result is ActionResult.UserActionRequired || result is ActionResult.PendingUserAction) {
                        handedOver = step.stepId
                    }
                    ending = PlanEntries.Ending.Finished(isSuccess = false)
                    val actionName = step.action.ifBlank { "unknown action" }
                    val detail = result.error
                        ?.let(CrashLogRedactor::redact)
                        ?.takeIf { it.isNotBlank() }
                        ?: "Action execution failed."
                    return ActionResult.Failure(
                        "Macro stopped at step ${index + 1} ($actionName): $detail"
                    )
                }

                standing[index] = standing[index].copy(status = StepStatus.COMPLETED)
                completedResults[step.stepId] = completedStepResult(result)
            }
            ending = PlanEntries.Ending.Finished(isSuccess = true)

            return ActionResult.Success(
                dataMap = mapOf(
                    "message" to "Macro completed successfully (${orderedSteps.size} steps)."
                )
            )
        } finally {
            if (run != null) {
                RunEntries.sequence(run, standing, ending, handedOver, startedAt, clock(), fallbacks)?.let(recorder::put)
            }
        }
    }

    /**
     * Puts [run] on the record when none of its steps is run because every one of them was
     * kept back before the run began ([SequenceRun.leftOut]): the record tells each, as not
     * run and why, so a macro that did nothing is on it all the same.
     */
    fun recordNothingRan(run: SequenceRun) {
        if (run.leftOut.isEmpty()) return
        val now = clock()
        RunEntries.sequence(run, emptyList(), PlanEntries.Ending.NotRun(refused = false), null, now, now)?.let(recorder::put)
    }
}
