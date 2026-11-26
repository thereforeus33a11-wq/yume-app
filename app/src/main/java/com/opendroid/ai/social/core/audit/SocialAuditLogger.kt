package com.opendroid.ai.social.core.audit

import com.opendroid.ai.data.repository.SocialRepository
import com.opendroid.ai.social.domain.model.SocialAuditEntry
import com.opendroid.ai.social.domain.model.SocialPlatform
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SocialAuditLogger @Inject constructor(
    private val repository: SocialRepository
) {
    suspend fun log(
        actor: String,
        action: String,
        platform: SocialPlatform,
        targetId: String? = null,
        details: String,
        status: String = "SUCCESS"
    ) {
        val entry = SocialAuditEntry(
            id = UUID.randomUUID().toString(),
            timestamp = System.currentTimeMillis(),
            actor = actor,
            action = action,
            platform = platform,
            targetId = targetId,
            details = details,
            status = status
        )
        repository.recordAuditLog(entry)
    }
}

/**
 * Who an audit entry says acted. A draft is credited to whoever wrote its words: he did, in the
 * composer or in a command of his; she did, in a plan of hers; or the stock composer did, which
 * writes only while she is off.
 */
object SocialActor {
    const val USER = "USER"
    const val YUME = "YUME"
    const val COMPOSER = "COMPOSER"
    const val SYSTEM = "SYSTEM"

    /** How the audit trail names [actor]. Entries an older build wrote as the app's AI keep that name. */
    fun label(actor: String): String = when (actor) {
        USER -> "you"
        YUME -> "her"
        COMPOSER -> "the composer"
        SYSTEM -> "the app"
        "OPENDROID_AI" -> "the app's AI"
        else -> actor.lowercase()
    }
}
