package com.opendroid.ai.data.crash

import com.opendroid.ai.core.crash.DeviceMetadata
import com.opendroid.ai.data.db.dao.CrashLogDao
import com.opendroid.ai.data.db.entities.CrashLogEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Crash records kept from before they held names and numbers only are not carried on with words
 * in them (I8): on the app's start their message goes, and of their trace and thread name only
 * class names, frames and line numbers stay.
 */
class CrashLogScrubTest {

    private class Rows : CrashLogDao {
        val rows = LinkedHashMap<Long, CrashLogEntity>()
        override suspend fun insert(crash: CrashLogEntity): Long {
            val id = (rows.keys.maxOrNull() ?: 0L) + 1
            rows[id] = crash.copy(id = id)
            return id
        }
        override fun getAllFlow(): Flow<List<CrashLogEntity>> = MutableStateFlow(rows.values.toList())
        override suspend fun getAll(): List<CrashLogEntity> = rows.values.toList()
        override suspend fun pruneToMostRecent(keep: Int) = Unit
        override suspend fun clearAll() = rows.clear()
        override suspend fun scrub(id: Long, stackTrace: String, threadName: String) {
            rows[id] = rows.getValue(id).copy(message = null, stackTrace = stackTrace, threadName = threadName)
        }
    }

    private val device = DeviceMetadata("1.0.9", 10L, "16", 36, "samsung", "SM-F766B")

    @Test
    fun `an old record loses every word it had, and one written now is left as it is`() = runBlocking {
        val dao = Rows()
        dao.insert(
            CrashLogEntity(
                timestamp = 1L,
                exceptionClass = "java.lang.IllegalStateException",
                message = "she said: i miss you",
                threadName = "OkHttp https://api.venice.ai/api/v1/chat",
                stackTrace = "java.lang.IllegalStateException: she said: i miss you\n\tat com.opendroid.ai.Foo.bar(Foo.kt:3)\nmore of what she said",
                device = device
            )
        )
        val now = com.opendroid.ai.core.crash.CrashReportFormatter.stackTraceOf(
            RuntimeException("not kept").apply { stackTrace = arrayOf(StackTraceElement("com.opendroid.ai.Foo", "bar", "Foo.kt", 9)) }
        )
        dao.insert(CrashLogEntity(timestamp = 2L, exceptionClass = "java.lang.RuntimeException", message = null, threadName = "main", stackTrace = now, device = device))
        val sink = RoomCrashLogSink(dao)
        assertEquals(1, sink.scrubWords())
        val old = dao.rows.getValue(1L)
        assertNull(old.message)
        assertEquals("OkHttp", old.threadName)
        assertEquals("java.lang.IllegalStateException\n\tat com.opendroid.ai.Foo.bar:3", old.stackTrace)
        for (word in listOf("she", "miss", "venice")) assertFalse(word, (old.stackTrace + old.threadName).contains(word, ignoreCase = true))
        assertEquals(now, dao.rows.getValue(2L).stackTrace)
        // Once scrubbed, nothing more changes.
        assertEquals(0, sink.scrubWords())
    }
}
