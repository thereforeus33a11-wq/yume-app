package com.opendroid.ai.core.mind

import com.opendroid.ai.core.persona.PersonaEngine
import com.opendroid.ai.core.voice.own.HerVoice
import com.opendroid.ai.data.repository.SettingsRepository
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Makes her mind ([HerMind]) from what the app holds (her brain's link, her self, her body, her
 * ledger and his settings) and the two parts her body brings: her voice ([HerVoice]) and her ears'
 * "his speech now" ([hisSpeechNow]). Her ears and her voice put their percepts into the mind's
 * [HerMind.sink]. Her foreground service makes one and starts it in its own scope; a mind that
 * was stopped is not started again, so each start is a new one, on a fresh timeline unless one is
 * handed in (one a stopped mind had is the new mind's from its start: the old one's late end
 * does not let it go). His voice as sound goes onto [HerMind.timeline] ([LiveTimeline.offerSound]),
 * put there by her ears and encoded by them once ([MindWiring.Ears.feedSound],
 * [com.opendroid.ai.core.life.ears.StreamSound]). Her clock ([MindAlarm], the phone's exact alarm) wakes
 * a dozing phone for her beats of her own time.
 */
@Singleton
class HerMindFactory @Inject constructor(
    private val link: MindLink,
    private val self: MindSelf,
    private val body: MindBody,
    private val ledger: MindLedger,
    private val settingsRepository: SettingsRepository,
    private val engine: PersonaEngine,
    private val alarm: MindAlarm
) {
    fun create(voice: HerVoice, hisSpeechNow: StateFlow<Boolean>, timeline: LiveTimeline = LiveTimeline()): HerMind = HerMind(
        link = link,
        voice = voice,
        timeline = timeline,
        hisSpeechNow = hisSpeechNow,
        self = self,
        body = body,
        ledger = ledger,
        settings = {
            val config = settingsRepository.llmConfig.first()
            MindSettings.of(config, ownTimeOn = engine.ownTimeIsOn(config), ownLife = engine.ownLifeIsOn(config))
        },
        alarm = alarm,
        // Her one turn, shared with every other call of her model as her.
        turn = engine.turn
    )
}
