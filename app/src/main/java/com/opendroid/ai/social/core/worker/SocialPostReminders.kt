package com.opendroid.ai.social.core.worker

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.opendroid.ai.data.repository.SocialRepository
import com.opendroid.ai.social.domain.model.PostStatus
import com.opendroid.ai.social.domain.model.SocialPlatform
import com.opendroid.ai.social.domain.model.SocialPost
import dagger.Binds
import dagger.Module
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * A scheduled post is a reminder, not a timed publish: publishing stays his tap (plan rule 5).
 * At the post's time one notification says that it is due and opens the app, where Publish is
 * his to tap. Each post has at most one reminder, armed again when it is moved and taken away
 * when the post is published, cancelled or deleted.
 */
interface SocialPostReminders {

    /** Arms the reminder for [postId] at [atMillis], in place of any it had. */
    fun arm(postId: String, atMillis: Long)

    /** Arms the reminder for [postId] at [atMillis] only when it has none yet (start-up). */
    fun ensureArmed(postId: String, atMillis: Long)

    /** Takes away the reminder for [postId], if it has one. */
    fun disarm(postId: String)

    /** True when a reminder can be shown: the app's notifications are on. */
    fun canShow(): Boolean

    companion object {
        /** For tests and callers with no reminders: arms nothing, and says one would show. */
        val NONE: SocialPostReminders = object : SocialPostReminders {
            override fun arm(postId: String, atMillis: Long) = Unit
            override fun ensureArmed(postId: String, atMillis: Long) = Unit
            override fun disarm(postId: String) = Unit
            override fun canShow(): Boolean = true
        }
    }
}

/** What a reminder does when its time comes, and what it says. Pure, so it can be tested. */
object PostReminder {

    /** What the reminder for a post finds when it fires. */
    enum class Due {
        /** The post is still scheduled and its time has come: remind him. */
        NOW,

        /** The post was moved later than this reminder: arm it again for the new time. */
        LATER,

        /** The post is gone, published, cancelled or no longer scheduled: say nothing. */
        NO_LONGER
    }

    /** WorkManager may run a little early; a reminder this close to its time counts as on time. */
    const val EARLY_MILLIS = 60_000L

    fun due(post: SocialPost?, now: Long): Due {
        val at = post?.scheduledPublishTime
        return when {
            post == null || post.status != PostStatus.SCHEDULED || at == null -> Due.NO_LONGER
            at - now > EARLY_MILLIS -> Due.LATER
            else -> Due.NOW
        }
    }

    /** The notification's title. It names the platform and nothing of the post's words. */
    fun title(platform: SocialPlatform): String = "Your ${platform.displayName} post is due"

    /** The notification's text. */
    const val TEXT = "Open Social to read it over and publish it. Nothing is posted until you tap Publish."

    /** Said when the app's notifications are off, so that a reminder will not show. */
    const val CANNOT_SHOW = "Notifications are off for this app, so the reminder won't show; the post waits in Social, Calendar."

    /**
     * What he is told, and what a plan step answers, when a post is scheduled for [atMillis]:
     * that it is a reminder, and that nothing goes out by itself. [canShow] is false when the
     * app's notifications are off.
     */
    fun setText(
        atMillis: Long,
        canShow: Boolean,
        locale: java.util.Locale = java.util.Locale.getDefault(),
        zone: java.util.TimeZone = java.util.TimeZone.getDefault()
    ): String {
        val at = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT, locale)
            .apply { timeZone = zone }
            .format(java.util.Date(atMillis))
        val set = "Reminder set for $at. Nothing is posted until you tap Publish."
        return if (canShow) set else "$set $CANNOT_SHOW"
    }
}

@Singleton
class WorkManagerPostReminders @Inject constructor(
    @ApplicationContext private val context: Context
) : SocialPostReminders {

    override fun arm(postId: String, atMillis: Long) = enqueue(postId, atMillis, ExistingWorkPolicy.REPLACE)

    override fun ensureArmed(postId: String, atMillis: Long) = enqueue(postId, atMillis, ExistingWorkPolicy.KEEP)

    override fun disarm(postId: String) {
        try {
            WorkManager.getInstance(context).cancelUniqueWork(workName(postId))
        } catch (e: IllegalStateException) {
            Log.w(TAG, "WorkManager unavailable; reminder not cancelled")
        }
    }

    override fun canShow(): Boolean = NotificationManagerCompat.from(context).areNotificationsEnabled()

    private fun enqueue(postId: String, atMillis: Long, policy: ExistingWorkPolicy) {
        val delay = (atMillis - System.currentTimeMillis()).coerceAtLeast(0L)
        val request = OneTimeWorkRequestBuilder<SocialPostReminderWorker>()
            .setInitialDelay(delay, TimeUnit.MILLISECONDS)
            .setInputData(workDataOf(KEY_POST_ID to postId))
            .addTag(WORK_TAG)
            .build()
        try {
            WorkManager.getInstance(context).enqueueUniqueWork(workName(postId), policy, request)
        } catch (e: IllegalStateException) {
            Log.w(TAG, "WorkManager unavailable; reminder not armed")
        }
    }

    companion object {
        private const val TAG = "SocialPostReminders"
        internal const val KEY_POST_ID = "postId"
        internal const val WORK_TAG = "social_post_reminder"
        internal fun workName(postId: String) = "social_post_reminder_$postId"
    }
}

/**
 * Arms the reminder of every scheduled post still to come that has none: posts scheduled before
 * reminders existed (an update from an earlier build), and any the system dropped. Run once at
 * start-up; a post that already has one keeps it. A post whose time has passed is left alone:
 * it stays scheduled after its reminder has gone off, and must not be reminded again at every
 * start of the app.
 */
@Singleton
class SocialReminderStartup @Inject constructor(
    private val repository: SocialRepository,
    private val reminders: SocialPostReminders
) {
    suspend fun armMissing(now: Long = System.currentTimeMillis()) {
        for (post in repository.getPostsByStatus(PostStatus.SCHEDULED)) {
            val at = post.scheduledPublishTime ?: continue
            if (at > now) reminders.ensureArmed(post.id, at)
        }
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class SocialPostRemindersModule {
    @Binds
    abstract fun bindReminders(reminders: WorkManagerPostReminders): SocialPostReminders
}

/** Fires at a scheduled post's time and reminds him that it is due. It never publishes. */
class SocialPostReminderWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface ReminderEntryPoint {
        fun socialRepository(): SocialRepository
        fun socialPostReminders(): SocialPostReminders
    }

    override suspend fun doWork(): Result {
        val postId = inputData.getString(WorkManagerPostReminders.KEY_POST_ID) ?: return Result.success()
        return try {
            val entryPoint = EntryPointAccessors.fromApplication(applicationContext, ReminderEntryPoint::class.java)
            val post = entryPoint.socialRepository().getPostById(postId)
            when (PostReminder.due(post, System.currentTimeMillis())) {
                PostReminder.Due.NOW -> show(post!!)
                PostReminder.Due.LATER -> entryPoint.socialPostReminders().arm(postId, post!!.scheduledPublishTime!!)
                PostReminder.Due.NO_LONGER -> Unit
            }
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Reminder failed: ${e.javaClass.simpleName}")
            Result.success()
        }
    }

    private fun show(post: SocialPost) {
        val manager = applicationContext.getSystemService(NotificationManager::class.java) ?: return
        if (!manager.areNotificationsEnabled()) return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Social post reminders", NotificationManager.IMPORTANCE_DEFAULT)
                .apply { description = "When a post you scheduled is due to be published" }
        )
        val launch = applicationContext.packageManager.getLaunchIntentForPackage(applicationContext.packageName)
        val open = launch?.let {
            PendingIntent.getActivity(
                applicationContext, post.id.hashCode(), it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle(PostReminder.title(post.platform))
            .setContentText(PostReminder.TEXT)
            .setStyle(NotificationCompat.BigTextStyle().bigText(PostReminder.TEXT))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        manager.notify(NOTIFICATION_TAG, post.id.hashCode(), notification)
    }

    companion object {
        private const val TAG = "SocialPostReminder"
        private const val CHANNEL_ID = "social_post_reminders"
        private const val NOTIFICATION_TAG = "social_post_reminder"
    }
}
