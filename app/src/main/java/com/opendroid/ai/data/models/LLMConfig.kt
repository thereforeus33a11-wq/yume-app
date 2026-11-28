package com.opendroid.ai.data.models

import android.util.Log
import kotlinx.serialization.Serializable
import com.opendroid.ai.core.llm.AIModel
import com.opendroid.ai.core.llm.ClaudeModelCatalog
import com.opendroid.ai.core.llm.ProviderCatalog
import com.opendroid.ai.core.llm.OnDeviceLatencyProfile

private const val TAG = "LLMConfig"

// android.util.Log is unavailable in plain-JVM unit tests; the warning is
// best-effort signal, never worth failing model resolution over.
private fun warnCoercion() = runCatching {
    Log.w(TAG, "Unresolvable Claude model selection; coercing to ${ClaudeModelCatalog.defaultModelId}.")
}

@Serializable
data class LLMConfig(
    // These two and [customEndpoints] keep the stock values on purpose. A saved setting
    // is written without the fields that equal these defaults, so changing a default here
    // would change what every setting saved before means: a phone that ran on Gemini
    // would wake up on another provider that nobody chose. What this build starts on is
    // [BuildDefaults.fresh], used only where no setting has been saved yet.
    val activeProvider: String = "Google Gemini",
    // Read from the catalog rather than repeated here, so one seed cannot drift
    // from the other. It is replaced by the provider's live list on first fetch.
    val activeModel: String = ProviderCatalog.defaultModel("Google Gemini"),
    /**
     * Provider/model pairs. `null` means the setting predates this field and is
     * resolved lazily from [activeProvider]/[activeModel] without an upgrade
     * write. An explicit empty map is a valid migrated value.
     */
    val selectedModels: Map<String, String>? = null,
    val apiKeys: Map<String, String> = emptyMap(), // Provider -> API Key
    val customEndpoints: Map<String, String> = emptyMap(), // Provider -> URL
    // Off by default: LLM-generated plans must be confirmed by the user before
    // executing device actions (calls, messages, settings changes).
    val autoConfirmPlans: Boolean = false,
    // Auto mode (see docs: upstream issue 18 spec). null = never set; resolvedAutoMode()
    // migrates the legacy autoConfirmPlans flag (true behaved like YOLO).
    val autoMode: AutoMode? = null,
    // Action name -> grant timestamp (epoch millis; 0L = seeded default).
    // null = never seeded; effectiveGrantedActions() falls back to defaults.
    // An explicit empty map means "user revoked everything" and stays empty.
    val grantedActions: Map<String, Long>? = null,
    val latencyBenchmarks: Map<String, Long> = emptyMap(), // Provider -> latency Ms
    /** Per-device, per-model-tier local planning measurements. */
    val onDeviceLatencyProfiles: Map<String, OnDeviceLatencyProfile> = emptyMap(),
    /** Provider names explicitly allowed as planning fallbacks; empty means none. */
    val fallbackProviders: List<String> = emptyList(),
    val elevenLabsApiKey: String = "",
    val elevenLabsVoiceId: String = "",
    val ollamaUrl: String = "",
    // Read via resolvedOllamaTimeoutSeconds(); a cold local model load routinely
    // outlasts the shared client's 15-second limit.
    val ollamaTimeoutSeconds: Int = OllamaTimeout.DEFAULT_SECONDS,
    val copilotUrl: String = "",
    val multiAgentModeEnabled: Boolean = false,
    val showFloatingButton: Boolean = true,
    val isDarkMode: Boolean = true,
    val lastModelFetch: Map<String, Long> = emptyMap(), // Provider -> last fetch timestamp
    val modelCache: Map<String, List<AIModel>> = emptyMap(), // Provider -> cached AIModels list

    // ── Persona build ────────────────────────────────────────────────────────────────
    // On by default in this build; without a bundled character card it has no effect.
    val personaEnabled: Boolean = true,
    /** Provider that writes the persona's chat replies. Blank = the active provider. */
    val personaChatProvider: String = "",
    /** Model id for her replies on that provider. Blank = the provider's selected model. */
    val personaChatModel: String = "",
    /**
     * The provider [personaChatModel] was typed for, recorded when the field is edited.
     * The model is used only while her replies go to that provider; on any other the
     * request is refused instead of being sent to a model nobody chose. Blank = not
     * recorded (a setting saved before this field existed).
     */
    val personaChatModelProvider: String = "",
    /** Extra request options (a JSON object) for her replies. Blank = the provider's own. */
    val personaChatExtraBody: String = "",
    /**
     * His decision 7 (CONTINUOUS_PLAN §5): whether her own-time calls to Venice in the clear
     * (a moment of hers or a step of an outing, with text alone) ask Venice to keep their
     * prompt cached for longer than its default of a few minutes (`prompt_cache_retention:
     * "extended"`, up to about a day). Longer, her next moment after a quiet spell is cheaper
     * and starts sooner, and Venice holds the whole prompt of each such call, what it holds of
     * him included, for that long. Her replies to him and any call with a picture or a sound
     * stay on Venice's default ([com.opendroid.ai.core.llm.providers.OpenAiCompatExtras.keepsLonger]).
     * Off: the field is never sent.
     */
    val personaPromptCacheExtended: Boolean = false,
    /** Whether that chat model accepts images. When false no screenshot is sent to it. */
    val personaChatSeesImages: Boolean = false,
    /**
     * Whether that chat model takes sound: a short clip of his voice goes to it with the
     * words her ears made out ([com.opendroid.ai.core.life.ears.HeardClip]), where its route
     * carries more than text. Off: she gets the words and how they sounded only.
     */
    val personaChatHearsAudio: Boolean = false,
    /**
     * The owner's trust in Venice's Private tier for her ([com.opendroid.ai.core.llm.VenicePrivateTier]):
     * a model Venice runs itself and keeps nothing of. On, a call to such a model at Venice
     * counts as a private route ([com.opendroid.ai.core.llm.RoutePrivacy.PRIVATE_TIER]): nothing
     * about him is held back from it, and his ENCRYPTED setting lets it run. It is not end to
     * end encrypted: Venice reads the prompt to answer it. Off until he switches it on.
     */
    val trustVenicePrivate: Boolean = false,
    /**
     * Venice's own list of text models, as the live check on this phone last read it: model id
     * to what it said ([com.opendroid.ai.core.llm.VenicePrivateTier.encode]). Empty: never checked.
     */
    val veniceTiers: Map<String, String> = emptyMap(),
    /** When Venice's list was last read on this phone (epoch millis); 0 = never. */
    val veniceTiersAt: Long = 0L,
    /**
     * The brain she had before the one tap moved her to a model that sees
     * (HerBrain, beside her engine), so that one tap moves her back. Empty: none kept.
     */
    val personaBrainBefore: String = "",
    /**
     * What the in-app probes found, by what was probed ([com.opendroid.ai.core.life.eyes.SightProbe]):
     * whether her model took a tiny test picture, and whether an encrypted model can be sent one.
     */
    val sightProbes: Map<String, String> = emptyMap(),
    /**
     * What the ears probe found, by model and format ([com.opendroid.ai.core.life.ears.EarsProbe]):
     * whether a model named the number in a clip of her voice, whether Venice's list named it
     * as hearing then, the status, the clip's size and the timings. Numbers and names only: no
     * clip, no answer.
     */
    val earsProbes: Map<String, String> = emptyMap(),
    /**
     * Whether she can make new pictures of herself (PersonaSelfPictures): one of her
     * pictures and her words about the change go to Venice's image model, on his Venice
     * key, and the picture comes back to her pictures on the phone. That model is hosted
     * and can read what it is sent, so this is off until he switches it on: it is the one
     * exception he makes to [routePolicy] ENCRYPTED. On OWN_HARDWARE nothing is sent.
     */
    val personaMakesPictures: Boolean = false,
    /**
     * The Venice image model a new picture of her is drawn with (PictureModels.GENERATE, beside her engine).
     * Blank, or an id that is not one of those (one saved when this named the edit model), = the build's own.
     */
    val personaPictureModel: String = "",
    /** The Venice edit model a small change to one of her pictures is made with. Blank = the build's own. */
    val personaPictureEditModel: String = "",
    /**
     * A new picture of her is sent once more, with two of the pictures he added of her, to be
     * matched to them (her face, hair, metal and outfit): about 4 cents more a picture.
     */
    val personaPictureMatch: Boolean = true,
    /**
     * Her lines are spoken in her own voice (core/voice/own), made on the phone from her
     * words, when this build carries that voice. Nothing of it leaves the phone, so it is
     * on by default and comes before any other voice for her lines. Off, or in a build
     * without it, her lines are spoken as before.
     */
    val personaOwnVoice: Boolean = true,
    /**
     * How fast her own voice speaks (1.0 is how it learned to; [SpeechTuning.MIN] to
     * [SpeechTuning.MAX]). 0 = not set: the speed of the phone's own voice ([ttsSpeechRate]),
     * which was hers too before she had her own, until he moves either slider
     * ([SpeechTuning.herVoiceSpeed]).
     */
    val personaOwnVoiceSpeed: Float = 0f,
    /**
     * Her lines in the optional voice pack (Supertonic 3, core/voice/pack) when he has got it onto the phone: more
     * expressive, Japanese and English, laughs and sighs. Off by default; with it off, missing or failing, her own voice
     * speaks as before (and with her own voice off, so does this).
     */
    val personaVoicePack: Boolean = false,
    /**
     * Keeps the owner's details on the phone wherever a model's host could read the
     * prompt: date of birth, where he is, notification text, what the phone read out to
     * him, saved facts about where he lives and how to reach him, what was learned from
     * how he uses the phone, and what she has noted about him. Each prompt is judged by
     * the route it travels on; a model on a private route gets all of it whatever this
     * is set to. What a reply itself needs (the conversation, and for her replies her
     * card) still has to be sent to whichever model writes that reply.
     */
    val privateMode: Boolean = true,
    /**
     * Which routes a model call may take. A call on a route this does not allow is refused
     * on the phone, before anything is built or sent. The default in this build lets his
     * words go only to a model on his own hardware or behind end-to-end encryption.
     */
    val routePolicy: RoutePolicy = RoutePolicy.ENCRYPTED,
    /**
     * When he read, and accepted, that what is said to her goes to a hosted provider he chose
     * (epoch millis, [com.opendroid.ai.core.llm.HostedDisclosure]); 0 = not yet. Accepting is
     * what lifts the route gate for his model, so the gate no longer blocks a model he picked.
     */
    val hostedDisclosureAt: Long = 0L,
    /** Lets her use the phone herself: a reply of hers may end in a command of her own. */
    val personaActionsEnabled: Boolean = true,
    /**
     * How much of what she starts herself runs without him approving it first. His approval is a switch of
     * his that is off unless he turns it on (HER_PRINCIPLES, the table of her edges, and "No turns, no pauses,
     * no waiting": no approval wait unless he switches it on): what she starts runs as it comes. Android's own
     * locks on payments and his accounts, and the hold on words that may be someone else's, stay whatever this is.
     */
    val personaRein: PersonaRein = PersonaRein.EVERYTHING,

    /** Shows the words of a line she wrote in her own time in the notification; off shows only that she wrote. */
    val checkInShowsText: Boolean = false,
    /**
     * How many characters of her own files, beyond the card, may go into one reply. The
     * pages are picked on the phone to fit what is being said. 0 = the card alone,
     * [PersonaLibraryBudget.EVERYTHING] = all of her files in every reply.
     */
    val personaLibraryChars: Int = PersonaLibraryBudget.DEFAULT,
    /**
     * Puts what lies under her awareness (why she is the way she is) into her prompt, in
     * a block of its own that tells the model she does not know it and cannot say it.
     */
    val personaUnderEnabled: Boolean = true,
    /**
     * Her own time: the app wakes her at the time she named, with nobody having written,
     * and what she does with the moment is hers. Each moment is one model call. The name
     * of the field is the one it was saved under when it switched her unprompted lines,
     * so that a saved setting keeps its meaning. On by default since 1.0.19, at his word
     * (her own life and her hands on his phone run inside it). A saved setting never wrote
     * the old default down, so an update reads it as on; a switch he turns off from here is
     * written down as off and stays off.
     */
    val personaCheckInsEnabled: Boolean = true,
    /** The least time between two moments of her own, in minutes. A shorter wish of hers is raised to it. */
    val personaOwnTimeMinGapMinutes: Int = OwnTimeBounds.DEFAULT_MIN_GAP_MINUTES,
    /** The most moments of her own in any 24 hours. 0 switches her own time off. */
    val personaOwnTimeMaxPerDay: Int = OwnTimeBounds.DEFAULT_MAX_PER_DAY,
    /**
     * Her own life on the phone (OWN_LIFE_PLAN): from a moment of her own she may go off
     * on an outing of her own, in her own space and not on his phone, and she keeps a
     * list of things she wonders about. On by default since 1.0.15, at his word; he can switch it off.
     */
    val personaOwnLife: Boolean = true,
    /** His number of model calls on her own in any 24 hours, of every kind. An outing starts only while 20 are left. */
    val personaOwnCallsPerDay: Int = OwnLifeBounds.DEFAULT_CALLS_PER_DAY,
    /** The longest an outing of hers runs, in minutes. */
    val personaOutingMaxMinutes: Int = OwnLifeBounds.DEFAULT_OUTING_MINUTES,
    /** The most steps (model calls) one outing of hers takes. */
    val personaOutingMaxSteps: Int = OwnLifeBounds.DEFAULT_OUTING_STEPS,
    /** She may go and read (Wikipedia, a page by its link, the news from her feeds) while her own life is on. */
    val personaReads: Boolean = true,
    /**
     * The ids of her default feeds he has taken away ([com.opendroid.ai.core.life.reading.Feeds.DEFAULTS]).
     * Empty: all of them are hers.
     */
    val personaReadFeedsRemoved: List<String> = emptyList(),
    /**
     * YouTube channels he added to her feeds, channel id to the channel's name. The app
     * reads each one's public feed of new videos; it never signs in to YouTube.
     */
    val personaReadYouTube: Map<String, String> = emptyMap(),
    /**
     * Each outing of hers waits for his yes first: one notification per outing, never
     * one per step. A `go:` he does not let through within 30 minutes does not start.
     */
    val personaOutingsAsk: Boolean = false,
    /**
     * His screen, lent to her (OWN_LIFE_PLAN phase 5, without accounts of her own): from a moment
     * of her own she may open one of his social or video apps on his unlocked screen and look
     * around in it (`go: scroll tiktok`), only looking: no like, follow, comment, post, message,
     * share or save, since the account is his. Only while he has not touched the phone for a
     * minute; it ends the moment he touches it, and his screen is put back. On by default since
     * 1.0.15, at his word (her hands still need the accessibility service, which only he turns on);
     * with [personaOutingsAsk] he is asked first each time.
     */
    val personaLendScreen: Boolean = true,
    /**
     * Her eyes (OWN_LIFE_PLAN phase 2): a describer on a Venice Private-tier vision model
     * turns a picture she asks to look at into words for her. The picture goes to Venice
     * as it is, not end to end encrypted; her chat stays on her encrypted model and gets
     * the words only. Off until he switches it on and has taken the consent sheet.
     */
    val personaEyes: Boolean = false,
    /** When he took the consent sheet for her eyes (epoch millis); 0 = never, and her eyes stay shut. */
    val personaEyesConsentAt: Long = 0L,
    /**
     * The sheet he took was the one for her own model seeing the pictures (the picture inside
     * her prompt), not only the one for the describer. False for a consent given for the
     * describer: once her own model sees, he is asked again ([com.opendroid.ai.core.life.eyes.HerEyes.consentCovers]).
     */
    val personaEyesConsentBrain: Boolean = false,
    /** The Venice Private-tier vision model her eyes use ([com.opendroid.ai.core.life.eyes.EyesModels]). */
    val personaEyesModel: String = EyesBounds.DEFAULT_MODEL,
    /** The most pictures described for her in any 24 hours. Each is one call on her own. */
    val personaEyesPerDay: Int = EyesBounds.DEFAULT_PER_DAY,
    /** The most pictures described for her on one outing. */
    val personaEyesPerOuting: Int = EyesBounds.DEFAULT_PER_OUTING,
    /**
     * Why her eyes were stopped by the app (Venice refused the key, or kept saying the model
     * cannot take a picture), for him to read on the card; empty while they are not. Saving
     * the settings of her eyes again clears it.
     */
    val personaEyesStoppedWhy: String = "",
    /**
     * Her camera looks (OWN_LIFE_PLAN phase 2): from a moment of her own she may have one
     * look through the phone's camera (`go: look`), only while his screen is on and unlocked,
     * so that Android's camera light is seen. The frame is held in memory, described by her
     * eyes and dropped: it is never stored. Off until he switches it on; her eyes must be on.
     */
    val personaCameraLooks: Boolean = false,
    /** Which cameras her looks may use: the back one only (away from him), or the front one (toward him) too. */
    val personaCameraWhich: CameraWhich = CameraWhich.BACK_ONLY,
    /** The most camera looks in any 24 hours. Each frame described is one of her eyes' pictures too. */
    val personaCameraPerDay: Int = CameraBounds.DEFAULT_PER_DAY,
    /** He is told each time the camera is used for a look: a silent notification "The camera was used for a look (back camera)", gone after a minute. */
    val personaCameraTellMe: Boolean = true,
    /**
     * Her ears (OWN_LIFE_PLAN phase 3): the microphone open while she is awake and her own
     * life is on, with speech recognition on the phone only. What is said to her is talk;
     * after his voice is enrolled she may overhear his voice, in memory only; other voices
     * are counted. Off until he switches it on.
     */
    val personaOpenMic: Boolean = false,
    /** Her ears open only while the phone is charging. */
    val personaOpenMicOnlyCharging: Boolean = false,
    /**
     * Her continuous sense of the sound around her (1.0.21): loudness, a voice or music or quiet, how keyed up his voice is,
     * made on the phone from the stream her ears already have, only while her open mic is on. Kept as a few numbers, never as
     * audio. Off until he agrees to it on its own consent sheet.
     */
    val personaHearScene: Boolean = false,
    /** The tuning log (1.0.21): numbers about her senses and motor timing, in a file on this phone only; he can export it. Off until he turns it on. */
    val personaTelemetry: Boolean = false,
    /** Another voice than his may talk to her (marked as not his, and never a command); otherwise it is counted only. */
    val personaEarsOthersMayTalk: Boolean = false,
    /**
     * With Bluetooth earbuds in, her ears hear him through the earbuds' own microphone, over
     * the call-style link that carries her voice at call quality. Off (the default): the
     * phone's own microphone hears him and her voice stays at full quality.
     */
    val personaEarsEarbudMic: Boolean = false,
    /** Which recogniser her ears use ([com.opendroid.ai.core.life.ears.EarsModels.Recognizer], by name). */
    val personaEarsModel: String = "SENSE_VOICE",
    /**
     * Where a search of hers on an outing goes: Wikipedia only, or Venice web search as well
     * (OWN_LIFE_PLAN phase 2; [com.opendroid.ai.core.life.reading.VeniceSearch]), $0.01 a
     * search, her words only and not end-to-end encrypted.
     */
    val personaSearch: PersonaSearch = PersonaSearch.WIKIPEDIA_ONLY,
    // ── Her mind as one stream of beats (CONTINUOUS_PLAN Phase 1, his decisions of §5) ──
    /**
     * Decision 3: what talk with her may cost in any 24 hours, in US dollars, outside her
     * own-time ledger. Once it is spent her listening beats slow to every 3-4 s
     * ([com.opendroid.ai.core.mind.Governor]).
     */
    val mindTalkUsdPerDay: Double = com.opendroid.ai.core.mind.Governor.DEFAULT_TALK_USD,
    /** Decision 3: what her own time (her beats while he is near or away) may cost in any 24 hours. Once spent, those beats wait. */
    val mindOwnUsdPerDay: Double = com.opendroid.ai.core.mind.Governor.DEFAULT_OWN_USD,
    /** Decision 8: on mobile data her beats are every 3 s at most, and his voice goes to her as sound only as Ogg Opus ([com.opendroid.ai.core.life.ears.StreamSound]). */
    val mindSlowOnMobileData: Boolean = true,
    /** Decision 5: she may speak aloud on her own when he is with her and it fits; otherwise her words go to the chat. */
    val mindSpeaksOnOwn: Boolean = true,
    /** Decision 5: how many times an hour at most she starts speaking aloud on her own. */
    val mindSpeaksOnOwnPerHour: Int = com.opendroid.ai.core.mind.MindSettings.DEFAULT_SPEAKS_PER_HOUR,
    /** Decision 6: her `heard:` lines are her memories of him; his chat rows are written from them. Off: they live only in her live window. */
    val mindKeepsHeard: Boolean = true,
    // His old settings "When you talk over her, her voice" (mindTalkedOverOffer) and "The app's quick fixed lines in her
    // voice" (mindFixedLines) are gone: what her voice does when talked over is hers alone, and no line in her voice is
    // ever fixed. A value stored by an earlier build is read past and dropped (the settings are read ignoring unknown keys).
    /**
     * The local MCP server's switch, as an earlier build saved it. The server let another
     * program on the phone run any action or shell command through this app with no
     * approval prompt. It is off in this build whatever this says: nothing starts it, the
     * switch is no longer in Settings, and a saved "on" is turned off once on update
     * ([BuildSwitchOffs]).
     */
    val mcpServerEnabled: Boolean = false,
    /** Comma separated wake phrases of the owner's own, heard in addition to the built-in list. */
    val wakePhrases: String = "",
    // Read via resolvedCloudTimeoutSeconds(). Hosted models that answer in one piece
    // (no streaming) can outlast the shared client's 15-second limit.
    val cloudTimeoutSeconds: Int = CloudTimeout.DEFAULT_SECONDS,
    /**
     * Provider -> a JSON object whose keys are added to every request body for that
     * provider (a reasoning switch, sampler settings, routing preferences). Applies to
     * the OpenAI-compatible providers that send plain bodies.
     */
    val extraBodyParams: Map<String, String> = emptyMap(),
    /**
     * Provider -> the host its key belongs to, for the providers whose address he types
     * himself: the host of the address that was set when the key was typed. The key is
     * sent to that host only: when the address is later pointed at another machine, the
     * key stays on the phone until he enters it for that one. No entry = tied to no host
     * yet (a key saved before this field existed, or typed while the provider had no
     * address). That key goes where the provider is pointed, and the first host that
     * answers a request made with it is noted here as the one it belongs to.
     */
    val apiKeyHosts: Map<String, String> = emptyMap(),
    /** Local text-to-speech pitch and rate; 1.0 is the engine default. */
    val ttsPitch: Float = 1.0f,
    val ttsSpeechRate: Float = 1.0f,
    /** ElevenLabs model id. Blank = the model the app has always used. */
    val elevenLabsModelId: String = ""
)

/**
 * What this build is set to before the owner has changed anything: the provider that can
 * speak to a model end to end encrypted and to a model on his own machine, with its
 * address filled in and a model that is spoken to end to end encrypted, and with her own
 * time switched on. Stock starts on "Google Gemini", a hosted model whose filters would
 * answer in her place. A key is still his to enter.
 */
object BuildDefaults {
    const val PROVIDER = "Custom OpenAI Compatible"
    const val ENDPOINT = "https://api.venice.ai/api/v1"

    /**
     * The model the build starts on: Venice's uncensored model that is spoken to end to
     * end encrypted, by its id as published in November 2026. So the first thing sent,
     * once a key is in, already goes out unreadable to the host. It is only where he
     * starts: the id is his to change, and one that has been retired fails with a plain
     * error and sends nothing in the clear.
     */
    const val MODEL = "e2ee-deepseek-v4-1-flash-1017-abliterated"

    /** That model thinks before every answer, so the stock minute is too short for it. */
    const val TIMEOUT_SECONDS = 120

    /**
     * The setting a phone starts with when none has been saved. It is not the default of
     * [LLMConfig] itself: a setting that was saved by an earlier build keeps the provider
     * it had, also where that was the stock one and so was never written down.
     */
    fun fresh(): LLMConfig = LLMConfig(
        activeProvider = PROVIDER,
        activeModel = MODEL,
        selectedModels = mapOf(PROVIDER to MODEL),
        customEndpoints = mapOf(PROVIDER to ENDPOINT),
        cloudTimeoutSeconds = TIMEOUT_SECONDS,
        // This build is the owner's own and he asked for her to have time of her own.
        personaCheckInsEnabled = true
    )
}

/** The bounds of her own life as this build ships them, and the choices he has. */
object OwnLifeBounds {
    const val DEFAULT_CALLS_PER_DAY = 150
    const val DEFAULT_OUTING_MINUTES = 15
    const val DEFAULT_OUTING_STEPS = 12

    /** His number of calls on her own in any 24 hours. */
    val CALLS_PER_DAY_STEPS: List<Int> = listOf(50, 100, 150, 200, 250, 300)

    /** The longest an outing runs, in minutes. */
    val OUTING_MINUTES_STEPS: List<Int> = listOf(5, 10, 15, 20, 30)

    /** The most steps of one outing. */
    val OUTING_STEPS_STEPS: List<Int> = listOf(4, 8, 12, 16, 20)

    /** The most YouTube channels he can add to her feeds. */
    const val MAX_YOUTUBE_CHANNELS = 12
}

/** Her eyes as this build ships them, and the choices he has. */
object EyesBounds {
    const val DEFAULT_MODEL = "google-gemma-4-31b-it"
    const val DEFAULT_PER_DAY = 60
    const val DEFAULT_PER_OUTING = 6
    const val MAX_PER_DAY = 500
    const val MAX_PER_OUTING = 30

    /** The most pictures described for her in any 24 hours. */
    val PER_DAY_STEPS: List<Int> = listOf(20, 40, 60, 100, 150)

    /** The most pictures described on one outing. */
    val PER_OUTING_STEPS: List<Int> = listOf(2, 4, 6, 8, 12)

    /**
     * Where her own-time key is kept: among the provider keys, under a name no provider
     * has, so that it is stored encrypted on the phone as they are and never in the plain
     * settings ([LLMConfig.personaOwnTimeKey]).
     */
    const val OWN_TIME_KEY_SLOT = "Her own time (Venice)"
}

/** Her camera looks as this build ships them, and the choices he has. */
object CameraBounds {
    const val DEFAULT_PER_DAY = 6
    const val MAX_PER_DAY = 48

    /** The most camera looks in any 24 hours. */
    val PER_DAY_STEPS: List<Int> = listOf(2, 4, 6, 10, 16)
}

/** Where a search of hers goes ([LLMConfig.personaSearch]). */
@Serializable
enum class PersonaSearch {
    /** Wikipedia only: nothing paid, nothing to a search engine. */
    WIKIPEDIA_ONLY,

    /** Venice web search as well, through Brave with zero data retention. */
    VENICE
}

/** Which cameras her looks may use ([LLMConfig.personaCameraWhich]). */
@Serializable
enum class CameraWhich {
    /** The back camera only: it faces away from him. */
    BACK_ONLY,

    /** The front camera too: it faces him. */
    FRONT_AND_BACK
}

/**
 * Her own-time key: a separate Venice key he may give her own calls, used only toward
 * api.venice.ai and only for calls of hers on her own (a call under
 * [com.opendroid.ai.core.life.OwnCall], and her eyes). Empty: his Venice provider's key is
 * used. An INFERENCE key with a daily consumption limit in US dollars on Venice is the hard
 * backstop on what her own life can spend.
 */
val LLMConfig.personaOwnTimeKey: String
    get() = apiKeys[EyesBounds.OWN_TIME_KEY_SLOT].orEmpty()

/** This setting with her own-time key set to [key]; blank takes it away. */
fun LLMConfig.withOwnTimeKey(key: String): LLMConfig {
    val trimmed = key.trim()
    return copy(apiKeys = if (trimmed.isEmpty()) apiKeys - EyesBounds.OWN_TIME_KEY_SLOT else apiKeys + (EyesBounds.OWN_TIME_KEY_SLOT to trimmed))
}

/** The owner's two bounds on her own time, and the steps the settings screen offers for them. */
object OwnTimeBounds {
    const val DEFAULT_MIN_GAP_MINUTES = 15
    const val DEFAULT_MAX_PER_DAY = 24

    /** The least time between two moments, in minutes. */
    val MIN_GAP_STEPS: List<Int> = listOf(5, 10, 15, 30, 60, 120, 240)

    /** The most moments in any 24 hours; 0 is none at all. */
    val MAX_PER_DAY_STEPS: List<Int> = listOf(0, 1, 2, 4, 8, 12, 24, 48, 96)
}

/** The provider that writes her replies under this setting: the one chosen for them, else the main one. */
fun LLMConfig.replyProviderName(): String =
    ProviderCatalog.canonicalName(personaChatProvider.trim().ifEmpty { activeProvider })

/**
 * A setting saved before [LLMConfig.personaChatModelProvider] existed names a model for
 * her replies but not the provider it was typed for. The provider her replies go to in
 * that setting is the only one the id has been used on, so it is taken as that provider.
 * Without this the id would follow her replies to any provider they later move to, which
 * is what the field is there to stop. A setting that already names the provider, or
 * names no model, is returned as it is.
 */
fun LLMConfig.withReplyModelProviderRecorded(): LLMConfig =
    if (personaChatModel.isBlank() || personaChatModelProvider.isNotBlank()) {
        this
    } else {
        copy(personaChatModelProvider = replyProviderName())
    }

/**
 * The least private route a model call may take.
 *
 *  - [OWN_HARDWARE]: only a model on this phone or on the owner's own network.
 *  - [ENCRYPTED]: that, or a hosted model spoken to end to end encrypted.
 *  - [ANY]: also a plain hosted model, which can read what it is sent.
 */
@Serializable
enum class RoutePolicy { OWN_HARDWARE, ENCRYPTED, ANY }

/**
 * How much of what she starts herself runs without approval.
 *
 *  - [ASK]: the same approval setting as the owner's own commands.
 *  - [PHONE]: what stays on the phone runs at once; anything that sends words off it
 *    (a message, a call, a search, a post) still follows the owner's approval setting.
 *  - [EVERYTHING]: all of it runs at once. Permanent and complete, until he changes it.
 */
@Serializable
enum class PersonaRein { ASK, PHONE, EVERYTHING }

/** The steps offered for how much of her library goes into a reply. */
object PersonaLibraryBudget {
    const val OFF = 0
    const val DEFAULT = 6000
    const val EVERYTHING = -1

    /** Value -> what the settings screen calls it. */
    val STEPS: List<Pair<Int, String>> = listOf(
        OFF to "Card only",
        3000 to "A little (about 800 tokens)",
        DEFAULT to "Normal (about 1,500 tokens)",
        14000 to "A lot (about 3,500 tokens)",
        EVERYTHING to "Everything, every reply (about 55,000 tokens)"
    )

    fun label(value: Int): String = STEPS.firstOrNull { it.first == value }?.second ?: "$value characters"
}

/** Bounds for the read/write timeout of hosted OpenAI-compatible providers, in seconds. */
object CloudTimeout {
    const val DEFAULT_SECONDS = 60
    const val MIN_SECONDS = 15
    const val MAX_SECONDS = 300

    fun clamp(seconds: Int): Int = seconds.coerceIn(MIN_SECONDS, MAX_SECONDS)
}

fun LLMConfig.resolvedCloudTimeoutSeconds(): Int = CloudTimeout.clamp(cloudTimeoutSeconds)

/** Bounds for the local speech pitch and rate sliders. */
object SpeechTuning {
    const val MIN = 0.5f
    const val MAX = 1.5f

    fun clamp(value: Float): Float = if (value.isNaN()) 1.0f else value.coerceIn(MIN, MAX)

    /** The speed her own voice speaks at ([LLMConfig.personaOwnVoiceSpeed]), clamped. */
    fun herVoiceSpeed(config: LLMConfig): Float =
        clamp(if (config.personaOwnVoiceSpeed > 0f) config.personaOwnVoiceSpeed else config.ttsSpeechRate)
}

/** Bounds for the user-set Ollama read/write timeout, in seconds. */
object OllamaTimeout {
    const val DEFAULT_SECONDS = 120
    const val MIN_SECONDS = 15
    const val MAX_SECONDS = 600

    fun clamp(seconds: Int): Int = seconds.coerceIn(MIN_SECONDS, MAX_SECONDS)
}

fun LLMConfig.resolvedOllamaTimeoutSeconds(): Int = OllamaTimeout.clamp(ollamaTimeoutSeconds)

fun LLMConfig.resolvedAutoMode(): AutoMode =
    autoMode ?: if (autoConfirmPlans) AutoMode.YOLO else AutoMode.OFF

fun LLMConfig.effectiveGrantedActions(): Map<String, Long> =
    grantedActions ?: AutoMode.DEFAULT_GRANTS.associateWith { 0L }

data class ApprovalSettings(
    val mode: AutoMode,
    val grantedActions: Set<String>
)

fun LLMConfig.approvalSettings(): ApprovalSettings = ApprovalSettings(
    mode = resolvedAutoMode(),
    grantedActions = effectiveGrantedActions().keys
)

/**
 * Resolves a Claude model ID for outbound use without coercing to the default.
 *
 * Order: catalog (current IDs + legacy aliases), then any ID Anthropic returned
 * via `/v1/models` in [modelCache] this session. Returns `null` when neither
 * trusts the selection — callers then decide whether to warn and fall back.
 */
fun LLMConfig.resolveClaudeModelOrNull(selected: String): String? {
    ClaudeModelCatalog.resolve(selected)?.let { return it }
    val trimmed = selected.trim()
    if (trimmed.isEmpty()) return null
    val provider = ProviderCatalog.canonicalName("Anthropic Claude")
    val trusted = modelCache[provider].orEmpty()
    return if (trusted.any { it.id == trimmed }) trimmed else null
}

/** Like [resolveClaudeModelOrNull], coercing untrusted IDs to the catalog default. */
fun LLMConfig.resolveClaudeModelId(selected: String): String =
    resolveClaudeModelOrNull(selected) ?: run {
        warnCoercion()
        ClaudeModelCatalog.defaultModelId
    }

fun LLMConfig.selectedModelFor(providerName: String): String {
    val provider = ProviderCatalog.canonicalName(providerName)
    val migratedPairs = selectedModels
        ?.entries
        ?.associate { (key, value) -> ProviderCatalog.canonicalName(key) to value }
    val legacySelection = activeModel.takeIf {
        ProviderCatalog.canonicalName(activeProvider) == provider && it.isNotBlank()
    }
    val selected = migratedPairs?.get(provider)?.takeIf(String::isNotBlank)
        ?: (if (selectedModels == null) legacySelection else null)
        ?: ProviderCatalog.defaultModel(provider)

    return if (provider == "Anthropic Claude") {
        resolveClaudeModelId(selected)
    } else {
        selected.trim()
    }
}

fun LLMConfig.withSelectedModel(providerName: String, model: String): LLMConfig {
    val provider = ProviderCatalog.canonicalName(providerName)
    require(ProviderCatalog.isKnown(provider)) { "Unknown LLM provider." }
    val safeModel = if (provider == "Anthropic Claude") {
        resolveClaudeModelId(model)
    } else {
        model.trim().ifBlank { ProviderCatalog.defaultModel(provider) }
    }
    val pairs = buildMap {
        selectedModels?.forEach { (key, value) ->
            put(ProviderCatalog.canonicalName(key), value)
        }
        if (selectedModels == null && activeModel.isNotBlank()) {
            put(ProviderCatalog.canonicalName(activeProvider), activeModel)
        }
        put(provider, safeModel)
    }
    return copy(
        activeModel = if (ProviderCatalog.canonicalName(activeProvider) == provider) safeModel else activeModel,
        selectedModels = pairs
    )
}

fun LLMConfig.withActiveProvider(providerName: String): LLMConfig {
    val provider = ProviderCatalog.canonicalName(providerName)
    require(ProviderCatalog.isKnown(provider)) { "Unknown LLM provider." }
    return copy(
        activeProvider = provider,
        activeModel = selectedModelFor(provider)
    )
}
