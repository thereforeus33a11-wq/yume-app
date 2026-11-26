package com.opendroid.ai.core.record

import android.content.Context
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What every place that runs something on the phone hands its entry to: the plan loop,
 * macros and routines, and the sends from the social screens. [put] never waits and
 * never throws, so writing the record can neither hold up nor break what it records.
 *
 * [NONE] keeps nothing: what a test or a caller without the record gets.
 */
fun interface PhoneRecorder {
    fun put(entry: PhoneLogEntry)

    companion object {
        val NONE: PhoneRecorder = PhoneRecorder { }
    }
}

/**
 * The record of what the phone did, as the app has it: the sealed file in its own storage
 * (`files/record/phone_log.sealed`, [PhoneLog]), with the plans and auto-replies of the
 * last 30 days brought in once on the update that brings it ([HistoryImport]).
 *
 * Entries are written in the order they are put, on a scope of the record's own, so a
 * plan that was stopped still gets its entry written after its coroutine is gone.
 */
@Singleton
class PhoneRecord internal constructor(private val log: PhoneLog) : PhoneRecorder {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        seal: RecordSeal,
        history: HistoryImport
    ) : this(PhoneLog(File(context.filesDir, PhoneLog.DIR), seal, history = history))

    // One writer at a time, in order: the log's own lock keeps the file whole, and a single
    // thread keeps two entries put one after the other from being written the other way round.
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO.limitedParallelism(1) + CoroutineExceptionHandler { _, e ->
            Log.w(TAG, "An entry of the record was not written: ${e.javaClass.simpleName}")
        }
    )

    override fun put(entry: PhoneLogEntry) {
        scope.launch { log.put(entry) }
    }

    /** Every entry the record keeps now, oldest first. Empty when it cannot be read. */
    suspend fun entries(): List<PhoneLogEntry> = log.entries()

    private companion object {
        const val TAG = "PhoneRecord"
    }
}
