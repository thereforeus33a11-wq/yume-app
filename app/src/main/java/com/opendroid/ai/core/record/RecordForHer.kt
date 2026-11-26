package com.opendroid.ai.core.record

import android.util.Log
import com.opendroid.ai.core.persona.PersonaPrompts
import com.opendroid.ai.core.persona.PhoneRecordLink
import kotlinx.coroutines.CancellationException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Her door to the record of what the phone did ([PhoneRecordLink]): the entries are picked
 * ([RecordLines]) and worded here, and she is handed the finished lines, each with its age
 * (from when it ended) in the words her prompt gives the app's other lines ([PersonaPrompts.age]).
 *
 * A record that cannot be read is no lines at all: her prompt is never held up by it.
 */
@Singleton
class RecordForHer internal constructor(private val entries: suspend () -> List<PhoneLogEntry>) : PhoneRecordLink {

    @Inject
    constructor(record: PhoneRecord) : this({ record.entries() })

    override suspend fun forReply(hisMessage: String, heldBack: Boolean, nowMillis: Long): List<String> =
        worded(heldBack, nowMillis) { RecordLines.forReply(it, hisMessage, nowMillis, heldBack) }

    override suspend fun forMoment(heldBack: Boolean, nowMillis: Long): List<String> =
        worded(heldBack, nowMillis) { RecordLines.forMoment(it, nowMillis) }

    override suspend fun forNotebook(sinceMillis: Long, heldBack: Boolean, nowMillis: Long): List<String> =
        worded(heldBack, nowMillis) { RecordLines.forNotebook(it, sinceMillis, nowMillis) }

    private suspend fun worded(
        heldBack: Boolean,
        nowMillis: Long,
        pick: (List<PhoneLogEntry>) -> List<PhoneLogEntry>
    ): List<String> = try {
        pick(entries()).map { RecordLines.line(it, heldBack, PersonaPrompts.age(nowMillis - it.lastAt)) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "The record was not read for her: ${e.javaClass.simpleName}")
        emptyList()
    }

    private companion object {
        const val TAG = "RecordForHer"
    }
}
