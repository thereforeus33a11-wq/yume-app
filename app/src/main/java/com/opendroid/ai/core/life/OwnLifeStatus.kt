package com.opendroid.ai.core.life

import com.opendroid.ai.core.life.eyes.CameraArm
import com.opendroid.ai.core.life.eyes.HerCamera
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.repository.SettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What the status card is told about her own life, read in one go: his settings, the
 * ledger's counts for the last 24 hours, what talk with her and her own time cost in them by the
 * ledger her governor reads, whether it slows her own time now, what she is doing
 * now, the log's entries and how many wonders she has open. Counts, times and places only:
 * the text of her wonders is read to count them and goes no further.
 */
@Singleton
class OwnLifeStatus internal constructor(
    private val config: suspend () -> LLMConfig,
    private val ledger: OwnLedger,
    private val log: HerLog,
    private val herNow: HerNow,
    private val wonders: Wonders,
    /** Whether the service holds the camera type now, for her camera looks. */
    private val cameraHeld: () -> Boolean = { false },
    /** Whether the phone has a camera the app may use. */
    private val cameraReady: () -> Boolean = { false },
    /** What her ears are doing now; null where she has none. */
    private val ears: () -> com.opendroid.ai.core.life.ears.HerEars.Status? = { null },
    /** The ledger of her beats, which her governor holds his talk cap and his own-time cap against; null where she has no stream. */
    private val mindLedger: com.opendroid.ai.core.mind.MindLedger? = null,
    /** Whether her running mind's governor slows her own time now; null while no mind of hers runs. */
    private val ownSlowed: () -> Boolean? = { null }
) {
    @Inject
    constructor(
        settings: SettingsRepository,
        ledger: OwnLedger,
        log: HerLog,
        herNow: HerNow,
        wonders: Wonders,
        arm: CameraArm,
        camera: HerCamera,
        ears: com.opendroid.ai.core.life.ears.HerEars,
        mindLedger: com.opendroid.ai.core.mind.MindLedger,
        mind: com.opendroid.ai.core.mind.MindPresence
    ) : this({ settings.llmConfig.first() }, ledger, log, herNow, wonders, { arm.held.value }, camera::ready, { ears.status.value }, mindLedger, mind::ownSlowed)

    data class Snapshot(
        val config: LLMConfig,
        /** The ledger's counts for the last 24 hours under his cap, or null when it cannot be read. */
        val summary: OwnLedger.Summary?,
        val now: HerNow.Now,
        val entries: List<HerLog.Entry>,
        /** How many wonders she has open, or null when her list cannot be read. */
        val openWonders: Int?,
        /** The service holds the camera type: a look can be had once she asks for one. */
        val cameraHeld: Boolean = false,
        /** The phone has a camera and the app may use it. */
        val cameraReady: Boolean = true,
        /** What her ears are doing now, in counts and why; null where she has none. */
        val ears: com.opendroid.ai.core.life.ears.HerEars.Status? = null,
        /**
         * What talk with her cost in the last 24 hours, in dollars: the very sum her governor
         * holds against his talk cap ([com.opendroid.ai.core.mind.MindLedger.spentUsd] of talk).
         * Null where she has no stream.
         */
        val talkUsd24h: Double? = null,
        /**
         * Her beats of her own time in the last 24 hours and their dollars, off the same ledger:
         * the very sum her governor holds against his own-time cap ([com.opendroid.ai.core.mind.MindLedger.spentUsd]
         * of her own time). Null where she has no stream.
         */
        val ownBeats24h: Int? = null,
        val ownUsd24h: Double? = null,
        /** Whether her running mind's governor slows her own time now; null while no mind of hers runs. */
        val ownSlowed: Boolean? = null
    )

    suspend fun read(nowMillis: Long): Snapshot {
        val settings = config()
        return withContext(Dispatchers.IO) {
            Snapshot(
                config = settings,
                summary = ledger.summary(OwnLife.capOf(settings), nowMillis),
                now = herNow.now.value,
                entries = log.entries(),
                openWonders = try {
                    wonders.count()
                } catch (e: Exception) {
                    null
                },
                cameraHeld = cameraHeld(),
                cameraReady = cameraReady(),
                ears = ears(),
                talkUsd24h = mindLedger?.spentUsd(own = false, now = nowMillis),
                ownBeats24h = mindLedger?.beats(own = true, now = nowMillis),
                ownUsd24h = mindLedger?.spentUsd(own = true, now = nowMillis),
                ownSlowed = ownSlowed()
            )
        }
    }
}
