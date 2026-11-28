package com.opendroid.ai.core.voice.pack

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.StatFs
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.opendroid.ai.core.download.ResumableDownload
import com.opendroid.ai.core.llm.ModelDownloadForegroundInfoFactory
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Where her voice pack lives and how it gets there (1.0.26), the same way as her ears' models: only at his tap, over
 * Wi-Fi unless he taps for mobile data too, resumed where it stopped, every file checked against its pinned SHA-256,
 * in no-backup storage, and deleted whole by [deleteAll].
 */
@Singleton
class SupertonicPackStore @Inject constructor(@ApplicationContext private val context: Context) {

    val root: File get() = File(context.noBackupFilesDir, SupertonicPack.DIRECTORY)

    fun ready(): Boolean = SupertonicPack.ready(root)

    fun download(anyNetwork: Boolean = false) {
        val request = OneTimeWorkRequestBuilder<SupertonicPackWorker>()
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(if (anyNetwork) NetworkType.CONNECTED else NetworkType.UNMETERED)
                    .setRequiresStorageNotLow(true)
                    .build()
            )
            .setInputData(workDataOf(SupertonicPackWorker.ANY_NETWORK to anyNetwork))
            .addTag(WORK)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(WORK, ExistingWorkPolicy.REPLACE, request)
    }

    fun cancel() {
        WorkManager.getInstance(context).cancelUniqueWork(WORK)
    }

    suspend fun deleteAll(): Boolean = withContext(Dispatchers.IO) {
        cancel()
        root.deleteRecursively()
        !root.exists()
    }

    data class Status(val ready: Boolean, val downloading: Boolean, val waiting: Boolean, val doneBytes: Long, val totalBytes: Long, val failed: String?)

    fun status(): Flow<Status> =
        WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(WORK).map { infos ->
            val info = infos.firstOrNull()
            val running = info?.state == WorkInfo.State.RUNNING
            val waiting = info?.state == WorkInfo.State.ENQUEUED || info?.state == WorkInfo.State.BLOCKED
            val done = info?.progress?.getLong(SupertonicPackWorker.DONE_BYTES, 0L) ?: 0L
            val failed = if (info?.state == WorkInfo.State.FAILED) info.outputData.getString(SupertonicPackWorker.WHY) else null
            Status(ready(), running, waiting, done, SupertonicPack.TOTAL_BYTES, failed)
        }

    companion object {
        const val WORK = "supertonic-pack"
        const val PARTIAL = ".download"
    }
}

/** Fetches, checks and puts in place each file of the pack. Started only by [SupertonicPackStore.download]. */
class SupertonicPackWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val root = File(applicationContext.noBackupFilesDir, SupertonicPack.DIRECTORY)
        val partials = File(root, SupertonicPackStore.PARTIAL)
        val any = inputData.getBoolean(ANY_NETWORK, false)
        if (!any && !unmetered()) return@withContext Result.retry()
        try {
            setForeground(ModelDownloadForegroundInfoFactory.create(applicationContext, id))
        } catch (e: Exception) {
            Log.w(TAG, "Voice pack download runs without a foreground notification: ${e.javaClass.simpleName}")
        }
        val download = ResumableDownload(OkHttpClient(), userAgent = USER_AGENT)
        val total = SupertonicPack.TOTAL_BYTES
        var before = SupertonicPack.PARTS.filter { SupertonicPack.isInstalled(root, it) }.sumOf { it.size }
        for (part in SupertonicPack.PARTS.filterNot { SupertonicPack.isInstalled(root, it) }) {
            if (!partials.isDirectory && !partials.mkdirs()) return@withContext fail("the phone's storage could not take it")
            val tmp = File(partials, "${part.name}.part")
            val free = StatFs(applicationContext.noBackupFilesDir.path).availableBytes
            if (free < part.size * 2 - tmp.length()) return@withContext fail("not enough free space: about ${part.size * 2 / (1024 * 1024)} MB are needed")
            val base = before
            val outcome = download.fetch(part.url, part.size, tmp, keepGoing = { !isStopped && (any || unmetered()) }) { have ->
                setProgressAsync(workDataOf(DONE_BYTES to base + have, TOTAL_BYTES to total))
            }
            when (outcome) {
                is ResumableDownload.Outcome.Interrupted -> return@withContext Result.retry()
                is ResumableDownload.Outcome.Refused -> {
                    tmp.delete()
                    if (outcome.code == ResumableDownload.BAD_RANGE) return@withContext Result.retry()
                    return@withContext fail("the download was refused (${outcome.code})")
                }
                ResumableDownload.Outcome.Done -> Unit
            }
            val hash = SupertonicPack.sha256(tmp) { !isStopped } ?: return@withContext Result.retry()
            if (hash != part.sha256) {
                tmp.delete()
                return@withContext fail("${part.name} did not match its pinned checksum")
            }
            if (!tmp.renameTo(File(root, part.name))) return@withContext fail("${part.name} could not be put in place")
            before += part.size
        }
        partials.deleteRecursively()
        Result.success()
    }

    private fun unmetered(): Boolean {
        val cm = applicationContext.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork ?: return false) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun fail(why: String): Result {
        Log.w(TAG, "Voice pack not installed: $why")
        return Result.failure(workDataOf(WHY to why))
    }

    companion object {
        private const val TAG = "SupertonicPack"
        const val ANY_NETWORK = "any_network"
        const val USER_AGENT = "YumeVoicePack/1.0 (model download)"
        const val DONE_BYTES = "done"
        const val TOTAL_BYTES = "total"
        const val WHY = "why"
    }
}
