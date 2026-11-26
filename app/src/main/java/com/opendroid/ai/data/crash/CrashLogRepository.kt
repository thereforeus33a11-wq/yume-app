package com.opendroid.ai.data.crash

import com.opendroid.ai.data.db.entities.CrashLogEntity
import com.opendroid.ai.core.crash.CrashLogSink
import kotlinx.coroutines.flow.Flow

/** Storage boundary for local crash diagnostics. UI and application wiring use this API. */
interface CrashLogRepository : CrashLogSink {
    fun getAllFlow(): Flow<List<CrashLogEntity>>
    suspend fun getAll(): List<CrashLogEntity>
    suspend fun clearAll()

    /**
     * Records written before crash records held names and numbers only are put in that form: their
     * message goes, and of their trace only class names, frames and line numbers stay (I8). Answers
     * how many were changed.
     */
    suspend fun scrubWords(): Int
}
