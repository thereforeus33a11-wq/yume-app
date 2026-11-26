package com.opendroid.ai.core.record

import android.content.Context
import androidx.core.content.edit
import com.opendroid.ai.core.agent.ActionSchema
import com.opendroid.ai.core.memory.ExecutionHistoryPrivacy
import com.opendroid.ai.data.db.dao.NotificationDao
import com.opendroid.ai.data.db.dao.TaskHistoryDao
import com.opendroid.ai.data.db.entities.NotificationEntity
import com.opendroid.ai.data.db.entities.TaskHistoryEntity
import com.opendroid.ai.data.models.Plan
import com.opendroid.ai.data.models.PlanStep
import com.opendroid.ai.data.models.StepStatus
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import javax.inject.Inject
import javax.inject.Singleton

/**
 * On the update that brings the record, what the app already knew the phone had done in
 * the last 30 days goes into it once, as [Starter.IMPORTED] entries:
 *
 *  - the plans in the app's history (the `task_history` table), one entry per plan with a
 *    step for every row it logged. Those rows were stored with every email field and every
 *    secret already redacted, and a redacted value is not kept as words. Their parameters
 *    are the ones the step ran with, so a value filled in from an earlier step stands in
 *    them as text: a step after one that read his data keeps no words, since they may
 *    quote what was read. What a step returned is never brought in.
 *  - the messages the old auto-reply answered (notifications marked auto-replied): who it
 *    answered in which app, and the reply it wrote. Never the message it answered. An email
 *    reply went out through the mail app's own reply in the notification where it had one,
 *    with no tap of his, and was opened as a draft for him where it had not; the row was
 *    marked the same either way. So an email reply is recorded as [StepEnd.UNKNOWN]: it may
 *    have been sent, and the record never says it was not.
 *
 * A plan in the history that also ran after the update (before the record was first
 * opened) is on the record under its own id: its copy here ([copyOf]) is then not kept.
 *
 * The flag that it is done ([Flag]) is set only once the entries are written ([done]).
 */
@Singleton
class HistoryImport internal constructor(
    private val taskHistory: suspend () -> List<TaskHistoryEntity>,
    private val notificationsSince: suspend (Long) -> List<NotificationEntity>,
    private val flag: Flag
) : PhoneLog.OneTimeImport {

    @Inject
    constructor(
        taskHistoryDao: TaskHistoryDao,
        notificationDao: NotificationDao,
        @ApplicationContext context: Context
    ) : this(
        taskHistory = { taskHistoryDao.getTaskHistoryFlow().first() },
        notificationsSince = { since -> notificationDao.getNotificationsSince(since, limit = MAX_NOTIFICATIONS) },
        flag = PrefsFlag(context)
    )

    /** Whether the import has been done on this install. */
    interface Flag {
        fun isSet(): Boolean
        fun set()
    }

    override suspend fun pending(nowMillis: Long): List<PhoneLogEntry>? {
        if (flag.isSet()) return null
        val since = nowMillis - PhoneLog.MAX_AGE_MILLIS
        return fromTaskHistory(taskHistory().filter { it.timestamp >= since }) +
            fromAutoReplies(notificationsSince(since).filter { it.timestamp >= since })
    }

    override fun done() = flag.set()

    override fun copyOf(id: String): String = importedPlanId(id)

    private class PrefsFlag(context: Context) : Flag {
        private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        override fun isSet(): Boolean = prefs.getBoolean(KEY_IMPORTED, false)
        override fun set() = prefs.edit(commit = true) { putBoolean(KEY_IMPORTED, true) }
    }

    companion object {
        private const val PREFS = "phone_record"
        private const val KEY_IMPORTED = "history_imported_v1"
        private const val MAX_NOTIFICATIONS = 5000
        private const val NO_PLAN = "n/a"

        private val json = Json { ignoreUnknownKeys = true }

        /** The id of the import's entry for the plan [planId] of the app's history. */
        fun importedPlanId(planId: String): String = "imported-plan-$planId"

        /** Why an email reply of the old auto-reply is not known to have been sent or not. */
        internal const val EMAIL_REPLY_UNKNOWN =
            "sent through the mail app's own reply when it had one, otherwise left as a draft for him; which one is not known"

        /**
         * What a handler says when it left the step with him (a draft, a chat with the
         * words ready, a payment app, a settings screen): the history did not keep the kind
         * of result, only its words.
         */
        private val HANDED_OVER = Regex(
            """tap send|sending was not verified|send it manually|please (?:turn|switch) it|""" +
                """was opened instead|enter your UPI PIN""",
            RegexOption.IGNORE_CASE
        )

        /** One entry per plan in [rows], the history's rows of the steps that ran. */
        internal fun fromTaskHistory(rows: List<TaskHistoryEntity>): List<PhoneLogEntry> =
            rows.filter { it.planId != NO_PLAN && it.actionType != ExecutionHistoryPrivacy.PLAN_GENERATION }
                .groupBy { it.planId }
                .mapNotNull { (planId, planRows) -> planEntry(planId, planRows.sortedWith(compareBy({ it.timestamp }, { it.id }))) }

        private fun planEntry(planId: String, rows: List<TaskHistoryEntity>): PhoneLogEntry? {
            val steps = rows.mapIndexed { index, row ->
                PlanStep(
                    stepId = "h${index + 1}",
                    order = index + 1,
                    description = "",
                    action = row.actionType,
                    params = params(row.paramsJson),
                    status = if (row.success) StepStatus.COMPLETED else StepStatus.FAILED,
                    error = row.errorMessage
                )
            }
            // A step after one that read his data may carry what was read in its words.
            val firstRead = steps.indexOfFirst { ActionSchema.readsPersonalData(PlanEntries.mappedName(it)) }
            val handedOver = steps.filterIndexed { index, step ->
                !rows[index].success && step.error?.let(HANDED_OVER::containsMatchIn) == true
            }.map { it.stepId }.toSet()
            val plan = Plan(
                planId = planId,
                goal = "",
                estimatedDuration = "",
                estimatedSteps = steps.size,
                steps = steps,
                createdAt = rows.first().timestamp
            )
            return PlanEntries.of(
                plan = plan,
                start = PlanStarts.Start(who = Starter.IMPORTED),
                ending = PlanEntries.Ending.Finished(isSuccess = rows.all { it.success }),
                fallbackWho = Starter.IMPORTED,
                handedOver = { it.stepId in handedOver },
                wordsKept = { step -> firstRead < 0 || step.order - 1 <= firstRead },
                id = importedPlanId(planId),
                endedAtMillis = rows.last().timestamp
            )
        }

        /**
         * The history's parameters, as text; a value that is not text is kept as it was
         * written. A value the history redacted is left out: it says nothing of the step.
         */
        private fun params(paramsJson: String): Map<String, String> = try {
            (json.parseToJsonElement(paramsJson) as? JsonObject).orEmpty().mapValues { (_, value) ->
                (value as? JsonPrimitive)?.takeIf { it.isString }?.content ?: value.toString()
            }.filterValues { it.trim() != ExecutionHistoryPrivacy.REDACTED }
        } catch (e: Exception) {
            emptyMap()
        }

        /** One entry for each message the old auto-reply answered, with the reply it sent. */
        internal fun fromAutoReplies(rows: List<NotificationEntity>): List<PhoneLogEntry> =
            rows.filter { it.isAutoReplied && !it.autoReplyText.isNullOrBlank() }.map { row ->
                val to = row.contactName?.takeIf { it.isNotBlank() }
                    ?: row.senderEmail?.takeIf { it.isNotBlank() }
                    ?: row.title.takeIf { it.isNotBlank() }
                val email = row.category == "EMAIL" || !row.senderEmail.isNullOrBlank()
                val step = PhoneLogStep(
                    line = "Auto-reply" + to?.let { " to $it" }.orEmpty(),
                    kind = "Auto-reply",
                    app = row.appName.takeIf { it.isNotBlank() },
                    words = listOf(SentWords("reply", row.autoReplyText.orEmpty())),
                    end = if (email) StepEnd.UNKNOWN else StepEnd.DONE,
                    reason = if (email) EMAIL_REPLY_UNKNOWN else null
                )
                PhoneLogEntry(
                    id = "imported-reply-${row.id}",
                    at = row.timestamp,
                    who = Starter.IMPORTED,
                    steps = listOf(step),
                    outcome = if (email) Outcome.UNKNOWN else Outcome.DONE
                ).bounded()
            }
    }
}
