package com.opendroid.ai.ui.screens

import com.google.gson.JsonElement
import com.opendroid.ai.core.agent.ChatErrorUiState
import com.opendroid.ai.core.agent.IntentClassifier
import com.opendroid.ai.core.agent.MessageShape
import com.opendroid.ai.core.agent.guidance
import com.opendroid.ai.core.agent.herRouteHoldsBack
import com.opendroid.ai.core.agent.title
import com.opendroid.ai.core.llm.ConnectionTestState
import com.opendroid.ai.core.llm.OnDeviceModelRegistry
import com.opendroid.ai.core.llm.PromptBudget
import com.opendroid.ai.core.llm.RoutePrivacy
import com.opendroid.ai.core.llm.allows
import com.opendroid.ai.core.llm.error.LLMError
import com.opendroid.ai.core.llm.error.LLMErrorMapper
import com.opendroid.ai.core.llm.providers.OllamaProvider
import com.opendroid.ai.core.llm.providers.OpenAiCompatExtras
import com.opendroid.ai.core.llm.providers.VeniceE2ee
import com.opendroid.ai.core.llm.providers.VeniceE2eeMessages
import com.opendroid.ai.core.persona.PersonaEngine
import com.opendroid.ai.core.voice.PreferredRecognizer
import com.opendroid.ai.core.voice.speaksThroughElevenLabs
import com.opendroid.ai.data.models.BuildDefaults
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.RoutePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the settings and the three static screens say about privacy, voice and the model
 * routes. Each sentence is held against the code that does what it says: a sentence
 * that stops being true fails here, and so does one that promises more than the phone
 * checks.
 */
class SettingsWordingTest {

    private fun source(path: String) = java.io.File("src/main/java/com/opendroid/ai/$path").readText()

    private val ownNetwork = LLMConfig(activeProvider = "Ollama", ollamaUrl = "http://192.168.1.20:11434")

    // ── Where speech is turned into text ─────────────────────────────────────────────

    @Test
    fun `the privacy card says where speech is recognised, from what the phone has and what the setting allows`() {
        assertEquals(ROUTE_POLICY_ANY_LABEL, ROUTE_POLICY_CHOICES.single { it.first == RoutePolicy.ANY }.second)

        for (onDevice in listOf(true, false)) {
            val strict = PrivacyWording.voiceInput(onDevice, anyRecogniser = true, cloudAllowed = false)
            val loose = PrivacyWording.voiceInput(onDevice, anyRecogniser = true, cloudAllowed = true)

            // "voice input stops and says so"
            assertTrue(strict.contains("When the service answers that it cannot work offline, voice input stops and says so."))
            assertTrue(strict.contains("It is asked without the request only when \"$ROUTE_POLICY_ANY_LABEL\" is chosen above."))
            val kept = PreferredRecognizer.Choice { false }
            assertFalse(kept.onError(onDevice = false, error = 13))
            assertTrue(kept.asksOffline(onDevice = false))
            assertTrue(kept.offlineUnavailable(onDevice = false, error = 13))

            // "it is asked again without the request"
            assertTrue(loose.contains("it is asked again without the request, and what you say can then go to its maker's servers"))
            assertTrue(loose.contains("In wake-word mode that is the sound of the room."))
            val given = PreferredRecognizer.Choice { true }
            assertTrue(given.onError(onDevice = false, error = 13))
            assertFalse(given.asksOffline(onDevice = false))

            // Neither promises that the offline request is kept: the phone only asks.
            for (text in listOf(strict, loose)) {
                assertTrue(text.contains("That is a request the speech service can ignore: whether it keeps to it is up to its maker."))
            }
        }

        // "it is used first. Where it does not have your language, the phone's speech service is asked to work offline instead."
        val own = PrivacyWording.voiceInput(onDevice = true, anyRecogniser = true, cloudAllowed = false)
        assertTrue(own.contains("it is used first. Where it does not have your language, the phone's speech service is asked to work offline instead."))
        val choice = PreferredRecognizer.Choice()
        assertTrue(choice.allowOnDevice)
        assertFalse("the on-device recogniser needs no asking", choice.asksOffline(onDevice = true))
        assertTrue(choice.onError(onDevice = true, error = 13))
        assertFalse(choice.allowOnDevice)
        assertTrue(choice.asksOffline(onDevice = false))

        // A phone with nothing to recognise speech with, and one whose only recogniser is the on-device one.
        assertEquals(
            "Voice input: this phone has no speech recogniser, so there is no voice input and no wake phrase.",
            PrivacyWording.voiceInput(onDevice = false, anyRecogniser = false, cloudAllowed = true)
        )
        val only = PrivacyWording.voiceInput(onDevice = true, anyRecogniser = false, cloudAllowed = true)
        assertTrue(only.contains("It is the only recogniser here"))
        assertFalse(only.contains("maker's servers"))

        // The card asks the phone and the setting, and nothing else.
        val card = source("ui/screens/PersonaSettingsCards.kt")
        assertTrue(card.contains("PrivacyWording.voiceInput(onDeviceSpeech, anySpeech, PreferredRecognizer.cloudAllowed(config))"))
        assertTrue(card.contains("remember { PreferredRecognizer.isOnDeviceAvailable(context) }"))
        assertTrue(card.contains("remember { android.speech.SpeechRecognizer.isRecognitionAvailable(context) }"))
    }

    // ── The three choices for where a model may run ──────────────────────────────────

    @Test
    fun `under own hardware the card speaks of models and promises nothing about everything he says`() {
        val text = PrivacyWording.OWN_HARDWARE_ONLY
        assertTrue(text.startsWith("No model at a company is used"))
        assertFalse(text.contains("Nothing you say"))
        for (route in RoutePrivacy.entries) {
            assertEquals(
                route.name,
                route == RoutePrivacy.ON_DEVICE || route == RoutePrivacy.OWN_NETWORK,
                RoutePolicy.OWN_HARDWARE.allows(route)
            )
        }
        val card = source("ui/screens/PersonaSettingsCards.kt")
        assertTrue(card.contains("RoutePolicy.OWN_HARDWARE -> PrivacyWording.OWN_HARDWARE_ONLY"))
        assertTrue(card.contains("RoutePolicy.ENCRYPTED -> PrivacyWording.ENCRYPTED_ONLY"))
    }

    @Test
    fun `the encrypted route is described by what the phone checks and what it takes on the host's word`() {
        val text = PrivacyWording.ENCRYPTED_ONLY
        val e2ee = source("core/llm/providers/VeniceE2ee.kt")
        val quote = source("core/llm/providers/TdxQuote.kt")

        // "fresh, names this model, carries this key and does not come from an enclave in debug mode"
        assertTrue(text.contains("The phone checks that the proof of that is fresh, names this model, carries this key and does not come from an enclave in debug mode."))
        assertTrue(e2ee.contains("throw IOException(\"Attestation does not match this request\")"))
        assertTrue(e2ee.contains("throw IOException(\"Attestation is for another model\")"))
        assertTrue(e2ee.contains("throw IOException(\"The hardware quote is for another key\")"))
        assertTrue(e2ee.contains("if (quote.isDebug) throw IOException(\"The model's enclave runs in debug mode\")"))

        // "It does not check the hardware maker's signature on the proof"
        assertTrue(text.contains("It does not check the hardware maker's signature on the proof, so that the key belongs to a real enclave rests on Venice's word: a Venice that set out to cheat could read the prompt."))
        assertTrue(e2ee.contains("Its signature and Intel's certificate chain are not"))
        assertTrue(e2ee.contains("verified here, so a relay that set out to cheat could make up a quote that passes"))
        for (file in listOf(e2ee, quote)) {
            for (api in listOf("CertPathValidator", "X509Certificate", "Signature.getInstance")) {
                assertFalse("$api: once the phone verifies the quote, the card has to say so", file.contains(api))
            }
        }
        assertTrue(text.contains("The only route that needs no such trust, and where nothing leaves at all, is your own hardware."))
        assertTrue(text.endsWith("A plain hosted model is refused before anything is sent."))
        assertFalse(RoutePolicy.ENCRYPTED.allows(RoutePrivacy.HOSTED))

        // No screen states as fact what rests on that word.
        val said = listOf(
            text, E2EE_MODEL_HINT, PrivacyWording.privateModeHint(hers = true), PrivacyWording.privateModeHint(hers = false)
        )
        for (sentence in said) {
            for (claim in listOf("cannot read it", "only the sealed enclave", "nobody else can")) {
                assertFalse("$claim in: $sentence", sentence.contains(claim))
            }
        }
        assertTrue(E2EE_MODEL_HINT.endsWith("What the phone checks about that key, and what it takes on the host's word, is said under Privacy."))
        assertTrue(source("ui/screens/PersonaSettingsCards.kt").contains("for those replies. \$E2EE_MODEL_HINT\""))
    }

    @Test
    fun `the hint for private mode names the private routes and says what becomes of his position`() {
        // Venice's Private tier is a private route only while he trusts it for her: no call is judged so otherwise.
        assertEquals(
            setOf(RoutePrivacy.ON_DEVICE, RoutePrivacy.OWN_NETWORK, RoutePrivacy.ENCRYPTED, RoutePrivacy.PRIVATE_TIER),
            RoutePrivacy.entries.filter { it.isPrivate }.toSet()
        )
        for (hers in listOf(true, false)) {
            val hint = PrivacyWording.privateModeHint(hers)
            assertTrue(hint.contains("On a private route (this phone, your own network, the end to end encrypted one, or Venice's Private tier while you trust it for her)"))
            assertTrue(hint.contains("While this is on, your position is also not sent to the phone's geocoding service to be turned into a place name"))
            assertTrue(hint.endsWith("it as coordinates rounded to about a kilometre."))
        }
        assertTrue(PrivacyWording.privateModeHint(hers = true).contains("on a private route she gets it as coordinates"))
        assertTrue(PrivacyWording.privateModeHint(hers = false).contains("on a private route the model gets it as coordinates"))

        val device = source("core/agent/DeviceStateProvider.kt")
        assertTrue(device.contains("{ !settingsRepository.llmConfig.first().privateMode }"))
        assertTrue(device.contains("if (!placeNameLookupAllowed()) return@withContext formatCoordinates(lat, lng)"))
        // Two decimals of a degree are about a kilometre.
        assertTrue(device.contains("String.format(Locale.US, \"%.2f, %.2f\", lat, lng)"))
    }

    @Test
    fun `the privacy card says that a screen he asks to have read is not kept back by private mode`() {
        val stock = PrivacyWording.screenOnRequest(hers = false)
        val hers = PrivacyWording.screenOnRequest(hers = true)
        assertEquals(
            "This switch does not keep back a screen you ask to have read: \"read my screen\" sends the screenshot, " +
                "or the text on the screen, to the main model, also when that is a plain hosted model." +
                " With this chat in front nothing is read: the app does not read or capture its own screen.",
            stock
        )
        assertTrue(hers.contains("to the main model, or the screenshot to her model when that is shown screenshots, also when"))
        for (word in listOf(" she ", " her ", "Her ", "She ")) assertFalse(word, stock.contains(word))

        // The reader sends to the main model, and reads no setting that could keep the screen back.
        val reader = source("core/agent/VisionEngine.kt")
        assertTrue(reader.contains("llmProviderFactory.getActiveProvider()"))
        assertTrue(reader.contains("getScreenText()"))
        for (setting in listOf("privateMode", "HoldsBack", "holdsBackDetails")) {
            assertFalse("$setting: once the reader keeps the screen back, the card has to say so", reader.contains(setting))
        }
        // The app's own words for it, where the screenshot it attached by itself was kept back.
        assertTrue(source("core/agent/RouteHoldBack.kt").contains("If the user wants the screen read, they can say \\\"read my screen\\\"."))

        // Her model is shown a screenshot by the switch, the kind of route and the provider
        // alone: on a plain hosted route that holds his details back it still gets one.
        val hosted = LLMConfig(
            activeProvider = "OpenRouter", routePolicy = RoutePolicy.ANY, privateMode = true, personaChatSeesImages = true
        )
        assertTrue(hosted.herRouteHoldsBack())
        assertTrue(PersonaEngine.imagesReachChatModel(hosted))

        // Shown right under the switch whose hint lists what is kept back.
        val card = source("ui/screens/PersonaSettingsCards.kt")
        val underSwitch = card.substringAfter("description = PrivacyWording.privateModeHint(hers),")
            .substringBefore("text = PrivacyWording.storedOnThisPhone(hers),")
        assertTrue(underSwitch.contains("text = PrivacyWording.screenOnRequest(hers),"))
    }

    // ── The ElevenLabs voice ─────────────────────────────────────────────────────────

    @Test
    fun `with her own voice on and in the build, the ElevenLabs line says her lines stay on the phone`() {
        val keyed = BuildDefaults.fresh().copy(elevenLabsApiKey = "xi-test-key")
        for (base in listOf(keyed, keyed.copy(activeProvider = "OpenRouter"))) {
            for (policy in RoutePolicy.entries) {
                for (privateMode in listOf(true, false)) {
                    val config = base.copy(routePolicy = policy, privateMode = privateMode)
                    val line = elevenLabsUse(config, hers = true, herOwnVoice = true)
                    val what = "${config.activeProvider} $policy private=$privateMode: $line"
                    assertFalse(what, line.contains("In use for her own lines only"))
                    assertFalse(what, line.contains("In use for everything the phone says"))
                    assertTrue(what, line.contains("her own voice says her lines on this phone") || line.contains("Her own voice says her lines on this phone"))
                    // His lines, when she is not the one who talks, are told as before.
                    assertEquals(elevenLabsUse(config, hers = false), elevenLabsUse(config, hers = false, herOwnVoice = true))
                }
            }
        }
        // Any route and nothing kept back: the phone's own lines go to ElevenLabs, hers do not.
        assertTrue(elevenLabsUse(keyed.copy(routePolicy = RoutePolicy.ANY, privateMode = false), hers = true, herOwnVoice = true)
            .startsWith("In use for what the phone itself says"))
        assertTrue(elevenLabsUse(LLMConfig(), hers = true, herOwnVoice = true).startsWith("No key is set: her own voice says her lines"))
        // The card asks whether her voice is on and in this build.
        assertTrue(source("ui/screens/PersonaSettingsCards.kt").contains("elevenLabsUse(config, hers, herOwnVoice = config.personaOwnVoice && bundled)"))
    }

    @Test
    fun `her own voice has its own speed, under her switch, and the phone voice's sliders say whose they are`() {
        // Not set yet: the speed the phone voice gave her before, so an update changes nothing she says.
        assertEquals(0.8f, com.opendroid.ai.data.models.SpeechTuning.herVoiceSpeed(LLMConfig(ttsSpeechRate = 0.8f)), 0f)
        assertEquals(1.2f, com.opendroid.ai.data.models.SpeechTuning.herVoiceSpeed(LLMConfig(ttsSpeechRate = 0.8f, personaOwnVoiceSpeed = 1.2f)), 0f)
        assertEquals(com.opendroid.ai.data.models.SpeechTuning.MAX, com.opendroid.ai.data.models.SpeechTuning.herVoiceSpeed(LLMConfig(personaOwnVoiceSpeed = 9f)), 0f)
        // Her voice is given her speed, and the phone voice's slider no longer moves it.
        val engine = source("core/voice/TextToSpeechEngine.kt")
        assertTrue(engine.contains("val rate = com.opendroid.ai.data.models.SpeechTuning.herVoiceSpeed(config)"))
        assertTrue(engine.contains("voice.say(ownText, speed = rate)"))
        val viewModel = source("ui/viewmodel/SettingsViewModel.kt")
        assertTrue(viewModel.contains("current.copy(ttsPitch = safePitch, ttsSpeechRate = safeRate, personaOwnVoiceSpeed = SpeechTuning.herVoiceSpeed(current))"))
        val card = source("ui/screens/PersonaSettingsCards.kt")
        val underHerSwitch = card.substringAfter("onCheckedChange = viewModel::updatePersonaOwnVoice").substringBefore("if (config.personaActionsEnabled) {")
        assertTrue(underHerSwitch.contains("label = \"Her voice speed\""))
        assertTrue(underHerSwitch.contains("onChange = viewModel::updatePersonaOwnVoiceSpeed"))
        assertTrue(PHONE_VOICE_NOTE.contains("what the app itself says"))
        assertTrue(PHONE_VOICE_NOTE.contains("her lines only where her own voice is off or cannot say one"))
        assertFalse(card.contains("Pitch and speed apply to the phone's own voice. 1.0"))
    }

    @Test
    fun `the line under the ElevenLabs fields says what the key is used for in every setting`() {
        val keyed = LLMConfig(elevenLabsApiKey = "xi-test-key")
        val herOnAHost = keyed.copy(activeProvider = "OpenRouter")
        val herOnHisNetwork = ownNetwork.copy(elevenLabsApiKey = "xi-test-key")

        for (base in listOf(herOnAHost, herOnHisNetwork, BuildDefaults.fresh().copy(elevenLabsApiKey = "xi-test-key"))) {
            for (policy in RoutePolicy.entries) {
                for (privateMode in listOf(true, false)) {
                    for (hers in listOf(true, false)) {
                        val config = base.copy(routePolicy = policy, privateMode = privateMode)
                        val line = elevenLabsUse(config, hers)
                        val what = "${config.activeProvider} $policy private=$privateMode hers=$hers: $line"
                        val everything = speaksThroughElevenLabs(config, personaLine = false)
                        val herLines = hers && speaksThroughElevenLabs(config, personaLine = true)
                        when {
                            everything -> assertTrue(what, line.startsWith("In use for everything the phone says."))
                            herLines -> assertTrue(what, line.startsWith("In use for her own lines only"))
                            else -> assertTrue(what, line.startsWith("Not in use: the phone's own voice says everything."))
                        }
                        if (!hers) {
                            for (word in listOf(" she ", " her ", "Her ", "She ")) assertFalse(what, line.contains(word))
                        }
                    }
                }
            }
        }

        assertEquals(
            "No key is set: the phone's own voice says everything, and nothing is sent to ElevenLabs.",
            elevenLabsUse(LLMConfig(routePolicy = RoutePolicy.ANY, privateMode = false), hers = true)
        )
        // As the build ships, a key alone changes nothing, and the line names the setting that would.
        val shipped = BuildDefaults.fresh().copy(elevenLabsApiKey = "xi-test-key")
        assertTrue(elevenLabsUse(shipped, hers = true).contains("\"Where a model may run\" under Privacy is \"$ROUTE_POLICY_ANY_LABEL\""))
        // Plain hosted models allowed, the encrypted model kept, his details kept on the phone:
        // still the phone's own voice, and the line says why.
        val allowed = elevenLabsUse(shipped.copy(routePolicy = RoutePolicy.ANY), hers = true)
        assertTrue(allowed.startsWith("Not in use"))
        assertTrue(allowed.contains("ElevenLabs speaks only her own lines, and only when her replies come from a plain hosted model"))

        // The stock sentence, which said only what happens without a key, is gone.
        val settings = source("ui/screens/SettingsScreen.kt")
        assertTrue(settings.contains("ElevenLabsUseLine(config)"))
        assertFalse(settings.contains("automatically falls back to native offline Android Text-to-Speech"))

        // The privacy card gives the same rule in one sentence.
        assertTrue(PrivacyWording.storedOnThisPhone(hers = true).contains("while the switch above is on only for her own lines, and only when those come from a plain hosted model"))
        assertTrue(PrivacyWording.storedOnThisPhone(hers = false).contains("while the switch above is on not at all"))
        assertFalse(speaksThroughElevenLabs(herOnAHost.copy(routePolicy = RoutePolicy.ANY), personaLine = false))
        assertTrue(speaksThroughElevenLabs(herOnAHost.copy(routePolicy = RoutePolicy.ANY), personaLine = true))
        assertFalse(speaksThroughElevenLabs(herOnHisNetwork.copy(routePolicy = RoutePolicy.ANY), personaLine = true))
    }

    // ── Extra request options ────────────────────────────────────────────────────────

    @Test
    fun `the note under her extra options says what is really sent on the provider and route her replies take`() {
        // Only these three providers read the field.
        val readers = java.io.File("src/main/java/com/opendroid/ai/core/llm/providers").listFiles().orEmpty()
            .filter { it.readText().contains("request.extraBodyOverride") }
            .map { it.name }.toSet()
        assertEquals(setOf("CustomOpenAIProvider.kt", "OpenRouterProvider.kt", "OllamaProvider.kt"), readers)
        assertEquals(setOf("Custom OpenAI Compatible", "OpenRouter", "Ollama"), EXTRA_OPTION_PROVIDERS)

        for (provider in listOf("Groq", "OpenAI", "Google Gemini", "Anthropic Claude", "DeepSeek", "Together AI", "On-Device AI")) {
            val note = replyOptionsNote(LLMConfig(activeProvider = provider, routePolicy = RoutePolicy.ANY))
            assertTrue(note, note.startsWith("$provider takes no extra options from this app: what is typed in that field is not sent."))
            // Also when it is only her replies that go there.
            assertTrue(replyOptionsNote(ownNetwork.copy(personaChatProvider = provider)).startsWith("$provider takes no extra options"))
        }

        // The encrypted route: numbers and switches, and nothing else.
        val encrypted = replyOptionsNote(BuildDefaults.fresh())
        assertTrue(encrypted.startsWith("Her replies are end to end encrypted, and on that route only numbers and switches from that field are sent"))
        assertTrue(encrypted.contains("Anything else, a stop sequence for one, is left out"))
        val sent = VeniceE2eeMessages.requestBody(
            model = "e2ee-some-model",
            asked = mapOf(
                "temperature" to 1.1, "top_p" to 0.9, "max_tokens" to 900, "reasoning_effort" to "low",
                "stop" to listOf("\nhe:"), "user" to "someone", "logit_bias" to mapOf("1" to 2)
            ),
            messages = emptyList()
        )
        assertEquals(1.1, sent["temperature"])
        assertEquals(0.9, sent["top_p"])
        assertEquals("low", sent["reasoning_effort"])
        for (dropped in listOf("stop", "user", "logit_bias")) assertFalse(dropped, sent.containsKey(dropped))
        // "the token limit (raised to 4000 where it is lower)"
        assertTrue(encrypted.contains("the token limit (raised to ${VeniceE2ee.MIN_OUTPUT_TOKENS} where it is lower)"))
        assertEquals(VeniceE2ee.MIN_OUTPUT_TOKENS, sent["max_tokens"])
        val roomy = VeniceE2eeMessages.requestBody("e2ee-some-model", mapOf("max_tokens" to 6000), emptyList())
        assertEquals(6000, roomy["max_tokens"])

        // A plain route on one of the three: sent, her own temperature included, the app's keys not.
        val plain = replyOptionsNote(ownNetwork)
        assertTrue(plain.startsWith("The options in that field are sent with her replies to Ollama, temperature and the token limit included"))
        assertTrue(plain.contains("her notebook pass and her sleep pass keep their own for those two"))
        assertTrue(plain.endsWith("The keys the app sets itself (model, messages, stream) cannot be changed there."))
        val typed = """{"temperature": 1.1, "model": "another", "stream": true, "top_p": 0.9}"""
        val reply = mutableMapOf<String, Any>("model" to "hers", "temperature" to 0.8)
        OpenAiCompatExtras.mergeExtraBody(reply, providerJson = null, requestJson = typed)
        assertEquals(1.1, (reply["temperature"] as JsonElement).asDouble, 0.0)
        assertEquals(0.9, (reply["top_p"] as JsonElement).asDouble, 0.0)
        assertEquals("hers", reply["model"])
        assertFalse(reply.containsKey("stream"))
        val notebook = mutableMapOf<String, Any>("model" to "hers", "temperature" to 0.2)
        OpenAiCompatExtras.mergeExtraBody(notebook, providerJson = null, requestJson = typed, requestKeepsOwnSampling = true)
        assertEquals(0.2, notebook["temperature"])

        // Shown under the field once something is typed into it.
        val card = source("ui/screens/PersonaSettingsCards.kt")
        assertTrue(card.contains("if (config.personaChatExtraBody.isNotBlank()) {"))
        assertTrue(card.contains("Text(text = replyOptionsNote(config), fontSize = 10.sp, color = AccentCyan)"))
    }

    @Test
    fun `the hint under the provider's options names the two it ignores`() {
        assertEquals(setOf("Custom OpenAI Compatible", "OpenRouter"), HOSTED_OPTION_PROVIDERS)
        val hint = hostedOptionsHint("OpenRouter", encrypted = false)
        assertTrue(hint.startsWith("Optional. A JSON object added to every request to OpenRouter"))
        assertTrue(hint.endsWith("temperature and the token limit (max_tokens, max_completion_tokens) are ignored here, because the app sets them for each call."))
        assertFalse(hint.contains("e2ee-"))
        // The card is shown on a build that runs as stock too.
        for (word in listOf(" she ", " her ", "Her ", "She ")) assertFalse(word, hint.contains(word))

        val body = mutableMapOf<String, Any>("temperature" to 0.2, "max_tokens" to 300)
        OpenAiCompatExtras.mergeExtraBody(
            body,
            providerJson = """{"temperature": 1.1, "max_tokens": 5, "max_completion_tokens": 5, "reasoning_effort": "none"}"""
        )
        assertEquals(0.2, body["temperature"])
        assertEquals(300, body["max_tokens"])
        assertFalse(body.containsKey("max_completion_tokens"))
        assertEquals("none", (body["reasoning_effort"] as JsonElement).asString)

        assertTrue(
            hostedOptionsHint("Custom OpenAI Compatible", encrypted = true)
                .endsWith("With an e2ee- model only numbers and switches from here are sent; anything else is left out.")
        )
        assertTrue(
            source("ui/screens/PersonaSettingsCards.kt")
                .contains("hostedOptionsHint(provider, RouteClassifier.mainRoute(config) == RoutePrivacy.ENCRYPTED)")
        )
    }

    // ── The switch for images ────────────────────────────────────────────────────────

    @Test
    fun `off, the switch for images says where a screen question goes instead`() {
        // One switch, under HER OWN SENSES: the PERSONA card only points to it.
        val persona = source("ui/screens/PersonaSettingsCards.kt")
        assertFalse(persona.contains("Her model can see screenshots"))
        assertFalse(persona.contains("updatePersonaChatSeesImages"))
        assertFalse(source("ui/viewmodel/SettingsViewModel.kt").contains("personaChatSeesImages = enabled"))
        assertTrue(persona.contains("Text(text = SEES_POINTER"))
        assertTrue(SEES_POINTER.endsWith("under HER OWN SENSES: \"Her model sees pictures\"."))
        assertTrue(
            source("ui/screens/HerSensesCard.kt")
                .contains("SensesSwitch(SensesWording.SEES_TITLE, SensesWording.SEES_HINT, config.personaChatSeesImages, senses::sees)")
        )
        val hint = SensesWording.SEES_HINT
        // Her model can be the main model, which the app's own reader sends the screen to.
        assertFalse(hint.contains("no image is sent to the model that writes her replies"))
        assertTrue(hint.contains("\"read my screen\" is answered by the app's own screen reader, which sends the screenshot, or the text on the screen, to the main model"))
        // His own pictures and hers on outings and camera looks go to the describer, where her eyes are on.
        assertTrue(hint.contains("one you send, her outings' pictures and her camera looks go to a describer that is not her where her eyes are on"))
        assertTrue(hint.endsWith(OWN_CHAT_NOT_READ))

        val off = IntentClassifier.shapeWhilePersonaTalks(
            "read my screen", names = emptyList(), multiStep = false, screenshotReachesHer = false
        )
        assertEquals("ANALYZE_SCREENSHOT", (off as MessageShape.Shortcut).hint.action)
        val on = IntentClassifier.shapeWhilePersonaTalks(
            "read my screen", names = emptyList(), multiStep = false, screenshotReachesHer = true
        )
        assertEquals(MessageShape.ScreenTalk, on)
        val reader = source("core/agent/VisionEngine.kt")
        assertTrue(reader.contains("llmProviderFactory.getActiveProvider()"))
        assertTrue(reader.contains("imageBase64 = base64Image"))
        assertTrue(reader.contains("getScreenText()"))
    }

    @Test
    fun `on, the switch says so when no image can reach her as things are set`() {
        // As the build ships her replies are end to end encrypted: switching it on changes nothing.
        val shipped = BuildDefaults.fresh().copy(personaChatSeesImages = true)
        assertFalse(PersonaEngine.imagesReachChatModel(shipped))
        val encrypted = screenshotSwitchNote(shipped)!!
        assertTrue(encrypted.startsWith("On, and it changes nothing as things are set: her replies are end to end encrypted, and that route carries text only."))
        assertTrue(encrypted.endsWith("\"read my screen\" is answered by the app's own screen reader, when another app is in front." + OWN_CHAT_NOT_READ))
        // With his chat in front nothing is captured or read (isOwnWindowInFront, OWN_SCREEN_NOT_READ).
        assertTrue(OWN_CHAT_NOT_READ.contains("With this chat in front nothing is read"))

        val onThePhone = LLMConfig(activeProvider = "On-Device AI", personaChatSeesImages = true)
        assertTrue(screenshotSwitchNote(onThePhone)!!.contains("On-Device AI, which writes her replies, is handed text only"))
        val herRepliesOnThePhone = ownNetwork.copy(personaChatProvider = "On-Device AI", personaChatSeesImages = true)
        assertTrue(screenshotSwitchNote(herRepliesOnThePhone)!!.contains("On-Device AI, which writes her replies"))

        // Off, there is nothing to add; on and working, neither.
        assertNull(screenshotSwitchNote(shipped.copy(personaChatSeesImages = false)))
        val works = ownNetwork.copy(personaChatSeesImages = true)
        assertTrue(PersonaEngine.imagesReachChatModel(works))
        assertNull(screenshotSwitchNote(works))

        // The note is there exactly when the switch is on and nothing reaches her.
        for (config in listOf(shipped, onThePhone, herRepliesOnThePhone, works, LLMConfig(activeProvider = "OpenRouter"))) {
            for (switch in listOf(true, false)) {
                val set = config.copy(personaChatSeesImages = switch)
                assertEquals(switch && !PersonaEngine.imagesReachChatModel(set), screenshotSwitchNote(set) != null)
            }
        }
        // The note stands under the one switch, in HER OWN SENSES.
        assertTrue(source("ui/screens/HerSensesCard.kt").contains("screenshotSwitchNote(config)?.let { note ->"))
        val card = source("ui/screens/PersonaSettingsCards.kt")
        assertFalse(card.contains("screenshotSwitchNote(config)?.let { note ->"))
        // The settings ask the presence model, which asks the rule her replies go by.
        assertTrue(card.contains("PersonaPresenceViewModel.imagesReachHerModel(config)"))
        assertTrue(
            source("ui/viewmodel/PersonaPresenceViewModel.kt")
                .contains("internal fun imagesReachHerModel(config: LLMConfig): Boolean = PersonaEngine.imagesReachChatModel(config)")
        )
    }

    // ── Her replies on a model inside the app ────────────────────────────────────────

    @Test
    fun `a provider inside the app is said to be too small for her card before he downloads a model for it`() {
        val largest = OnDeviceModelRegistry.allModels.maxOf { it.contextWindow }
        assertEquals(largest * 2 / 3, ON_DEVICE_PROMPT_ROOM)
        // That many tokens go in whole, and one more does not. A model he imports is no larger.
        assertTrue(PromptBudget.systemPromptFits("a".repeat(ON_DEVICE_PROMPT_ROOM * 3), largest))
        assertFalse(PromptBudget.systemPromptFits("a".repeat(ON_DEVICE_PROMPT_ROOM * 3 + 1), largest))
        assertTrue(OnDeviceModelRegistry.CUSTOM_DEFAULT_CONTEXT_WINDOW <= largest)
        for (provider in listOf("GemmaProvider.kt", "LiteRTLMProvider.kt")) {
            assertTrue(
                provider,
                source("core/llm/providers/$provider").contains("if (persona && !PromptBudget.systemPromptFits(systemPrompt, window)) {")
            )
        }

        val onThePhone = LLMConfig(activeProvider = "On-Device AI")
        val notice = onDeviceReplyNotice(onThePhone, cardTokens = 8000)!!
        assertTrue(notice.contains("take a prompt of about $ON_DEVICE_PROMPT_ROOM tokens at most, and her card alone is about 8000"))
        // The refusal it quotes is the one the chat shows.
        val refusal = ChatErrorUiState.fromException(
            sessionId = "s", requestId = "r", runId = "u",
            failure = LLMErrorMapper.promptTooLarge("On-Device AI", "some-model")
        ).title()
        assertTrue(notice.contains("\"$refusal\""))
        assertTrue(notice.contains("For her replies choose a model on your own network, or an e2ee- model."))

        // Also when only her replies are set to run there. Not for a card that fits, nor for another provider.
        assertNotNull(onDeviceReplyNotice(ownNetwork.copy(personaChatProvider = "On-Device AI"), cardTokens = 8000))
        assertNull(onDeviceReplyNotice(onThePhone, cardTokens = ON_DEVICE_PROMPT_ROOM))
        assertNull(onDeviceReplyNotice(ownNetwork, cardTokens = 8000))
        assertNull(onDeviceReplyNotice(BuildDefaults.fresh(), cardTokens = 8000))

        // The card is measured with the estimate the providers use.
        assertTrue(source("ui/viewmodel/PersonaPresenceViewModel.kt").contains("PromptBudget.estimateTokens(text)"))
        assertTrue(source("ui/screens/PersonaSettingsCards.kt").contains("onDeviceReplyNotice(config, cardState.cardTokens)"))
    }

    @Test
    fun `the way out of a refused route names a model inside the app last, with its limit`() {
        val guidance = ChatErrorUiState.fromException(
            sessionId = "s", requestId = "r", runId = "u",
            failure = LLMErrorMapper.privateRouteRequired("OpenAI", "some-model")
        ).guidance()
        assertTrue(guidance.startsWith("Your privacy setting does not allow this model's route."))
        val ownNetworkAt = guidance.indexOf("a model on your own network")
        val encryptedAt = guidance.indexOf("one whose id starts with e2ee-")
        val insideAt = guidance.indexOf("a model that runs on this phone (those are small: they can plan commands, but a long character card does not fit them)")
        assertTrue(ownNetworkAt in 0 until encryptedAt)
        assertTrue(encryptedAt < insideAt)
        assertFalse(guidance.contains("pick a model on this phone or your own network"))
    }

    // ── Ollama's context ─────────────────────────────────────────────────────────────

    @Test
    fun `the Ollama hint gives the largest size the app asks for as its example, and says what a smaller one does`() {
        assertEquals(listOf(8192, 16384, 32768), OllamaProvider.CONTEXT_STEPS)
        assertTrue(OLLAMA_CONTEXT_HINT.startsWith("The app asks Ollama for a context that holds each prompt: 8192, 16384 or 32768 tokens"))
        assertTrue(OLLAMA_CONTEXT_HINT.contains("put {\"num_ctx\": ${OllamaProvider.MAX_CONTEXT}} into their extra request options"))
        // The old example refused prompts the app would have sent with a larger context.
        assertFalse(OLLAMA_CONTEXT_HINT.contains("{\"num_ctx\": 16384}"))
        assertTrue(OLLAMA_CONTEXT_HINT.endsWith("one that needs more than the size you set, or more than ${OllamaProvider.MAX_CONTEXT} when you set none, is not sent."))
        assertTrue(source("core/llm/providers/OllamaProvider.kt").contains("if (request.persona && needed > (ownerSet ?: MAX_CONTEXT)) {"))
        assertTrue(source("ui/screens/SettingsScreen.kt").contains("text = OLLAMA_CONTEXT_HINT,"))

        // The card that refusal brings up names the same limit and what to change.
        val guidance = ChatErrorUiState.fromException(
            sessionId = "s", requestId = "r", runId = "u",
            failure = LLMErrorMapper.promptTooLarge("Ollama", "some-model")
        ).guidance()
        assertTrue(guidance.startsWith("Nothing left the phone."))
        assertTrue(guidance.contains("the num_ctx in her extra request options if you set one there, else what the app asks for by itself, ${OllamaProvider.MAX_CONTEXT} at most"))
        assertTrue(guidance.contains("Raise that num_ctx, lower \"How much of her files goes into a reply\" in Settings, or use a model with a larger context."))
        assertTrue(source("ui/screens/PersonaSettingsCards.kt").contains("label = \"How much of her files goes into a reply\","))
    }

    // ── Test connection ──────────────────────────────────────────────────────────────

    private fun failed(error: LLMError) = ConnectionTestState.Failed(
        provider = "Custom OpenAI Compatible", model = "custom-model", error = error, testedAtMillis = 0
    )

    private val everyFailure = listOf(
        LLMError.AuthMissing, LLMError.AuthInvalid, LLMError.QuotaExhausted, LLMError.RateLimited,
        LLMError.ModelUnavailable, LLMError.RequestInvalid, LLMError.Network, LLMError.ServerError,
        LLMError.MalformedResponse, LLMError.SafeFallbackUnavailable, LLMError.ProviderUnrecognized,
        LLMError.PrivateRouteRequired, LLMError.PlainHttpRefused, LLMError.EncryptedModelOnPlainProvider,
        LLMError.EncryptedModelAtOtherAddress, LLMError.AddressMissing, LLMError.ProviderRefused,
        LLMError.PromptTooLarge, LLMError.EncryptionCheckFailed, LLMError.ReplyModelForOtherProvider,
        LLMError.Unknown
    )

    @Test
    fun `a test that was refused on the phone is not called a failed connection`() {
        val refused = connectionStatusLabel(failed(LLMError.PrivateRouteRequired))
        assertEquals(
            "Not sent: \"Where a model may run\" under Privacy refuses the route of the model selected for this provider. " +
                "The key and the network were not tried. To use this model, accept the notice in the provider settings.",
            refused
        )
        // That refusal is raised before a request is built.
        assertTrue(source("core/llm/LLMProviderFactory.kt").contains("throw LLMErrorMapper.privateRouteRequired(provider, model)"))

        for (error in listOf(
            LLMError.PrivateRouteRequired, LLMError.PlainHttpRefused, LLMError.EncryptedModelOnPlainProvider,
            LLMError.EncryptedModelAtOtherAddress, LLMError.AddressMissing
        )) {
            assertTrue(error.code, connectionStatusLabel(failed(error)).startsWith("Not sent: "))
        }
        // Every failure is named for what it was; none is a bare "Connection failed".
        for (error in everyFailure) {
            val label = connectionStatusLabel(failed(error))
            assertNotEquals(error.code, "Connection failed", label)
            assertTrue(error.code, label.isNotBlank())
        }
        assertEquals("Encryption check failed", connectionStatusLabel(failed(LLMError.EncryptionCheckFailed)))
        assertEquals("Model unavailable", connectionStatusLabel(failed(LLMError.ModelUnavailable)))
    }

    @Test
    fun `the labels a connection test had before are unchanged`() {
        assertEquals("Key rejected", connectionStatusLabel(failed(LLMError.AuthInvalid)))
        assertEquals("Key required", connectionStatusLabel(failed(LLMError.AuthMissing)))
        assertEquals("Quota exhausted", connectionStatusLabel(failed(LLMError.QuotaExhausted)))
        assertEquals("Rate limited", connectionStatusLabel(failed(LLMError.RateLimited)))
        assertEquals("Network error", connectionStatusLabel(failed(LLMError.Network)))
        assertEquals("Not tested", connectionStatusLabel(null))
        assertEquals("Testing…", connectionStatusLabel(ConnectionTestState.Testing("OpenAI")))
        assertEquals(
            "Connected with some-model · 420 ms",
            connectionStatusLabel(ConnectionTestState.Connected("OpenAI", "some-model", 420, testedAtMillis = 0))
        )
        assertEquals(
            "Key required",
            connectionStatusLabel(ConnectionTestState.ConfigMissing("OpenAI", LLMError.AuthMissing, testedAtMillis = 0))
        )
    }

    // ── Privacy Policy, Help and About ───────────────────────────────────────────────

    @Test
    fun `the privacy policy no longer states what this build does not do`() {
        val policy = source("ui/screens/PrivacyPolicyScreen.kt")
        for (untrue in listOf(
            "runs entirely on your Android device",
            "processes the following data locally on your device",
            "to keep data fully on-device",
            "Only acts when you give OpenDroid a command",
            "Does NOT run in the background without your command",
            "Does NOT read passwords or banking information",
            "Does NOT collect, store, or transmit any data observed through the Accessibility Service to external servers",
            "The only external data transmission occurs when your queries are sent to the LLM provider",
            "All LLM API communication uses HTTPS encryption.",
            "Destructive actions (device restart, file deletion) require user confirmation."
        )) {
            assertFalse(untrue, policy.contains(untrue))
        }

        // A model at a provider, and a route policy that refuses a readable one as shipped.
        assertTrue(policy.contains("The model it works with runs where you choose: on this phone, on a machine of your own, or at a provider."))
        assertTrue(policy.contains("As this build ships, a model whose provider could read what it is sent is refused on the phone, before anything leaves it."))
        assertEquals(RoutePolicy.ENCRYPTED, BuildDefaults.fresh().routePolicy)
        assertFalse(BuildDefaults.fresh().routePolicy.allows(RoutePrivacy.HOSTED))

        // She acts on her own, and the service runs while it is enabled.
        assertTrue(policy.contains("on a command the persona starts herself where \\\"Let her use the phone herself\\\" is on in Settings"))
        assertTrue(source("ui/screens/PersonaSettingsCards.kt").contains("title = \"Let her use the phone herself\","))
        assertTrue(policy.contains("notes which app comes to the front, which the routines are learned from"))
        assertTrue(source("accessibility/OpenDroidAccessibilityService.kt").contains("habitRoutineEngine.get().recordAppOpen(pkg)"))
        assertTrue(policy.contains("a screenshot, or the text on the screen, then goes to the model you configured"))

        // Her notebook stays when a memory type is cleared, and the Memory screen does not list it.
        assertTrue(policy.contains("The persona's notebook is not listed or cleared there: it is hers: no screen edits, copies or empties it, and it goes when you clear the app's data in Android or uninstall."))
        assertTrue(source("data/db/dao/MemoryDao.kt").contains("WHERE type = :type AND `key` NOT LIKE '\" + PersonaNotes.KEY_PREFIX + \"%'"))
        assertTrue(source("ui/viewmodel/MemoryViewModel.kt").contains("val memoriesList: StateFlow<List<Memory>> = memoryRepository.listedMemories"))
        // 1.0.22: no screen copies, edits or empties it.
        val mindScreen = source("ui/screens/MindScreen.kt")
        assertFalse(mindScreen.contains("Copy her notebook"))
        assertFalse(mindScreen.contains("Empty her notebook"))

        // Her private thoughts: a file of their own, sealed with a Keystore key, shown nowhere, deleted by no screen.
        assertTrue(
            policy.contains(
                "The persona's private thoughts are kept in a file of their own on the phone, encrypted with a key in the " +
                    "phone's keystore. No screen shows them; the Mind tab says how many there are. No screen deletes them: they go when you clear the app's data in Android or uninstall."
            )
        )
        val thoughts = source("core/persona/PersonaThoughts.kt")
        assertTrue(thoughts.contains("private const val FILE = \"thoughts.sealed\""))
        assertTrue(thoughts.contains("AndroidKeyStoreAeadCipher(KEY_ALIAS)"))
        assertFalse(mindScreen.contains("Empty her private thoughts"))
        assertTrue(mindScreen.contains("Line(viewModel.thoughtsLine)"))

        // A request is also made with no message of his, when her own time is on: one per moment, on her route.
        assertTrue(
            policy.contains(
                "With \\\"Her own time\\\" on in Settings, the persona is also woken at times she names herself, with no " +
                    "message from you. Each such moment is one request to the model her replies come from, with the " +
                    "conversation and the context a reply gets, under the same settings."
            )
        )
        assertEquals("Her own time", OWN_TIME_TITLE)
        val engine = source("core/persona/PersonaEngine.kt")
        assertTrue(engine.contains("answeredWhole(chatProvider(config), withChatModel(ownTimeRequest(systemPrompt), config))"))
        // Her sleep pass is the one other request of her own time: on the same model, under the same settings.
        assertTrue(
            policy.contains(
                "When she sleeps for 3 hours or more, at most once in 12 hours unless the last one did not come about, the " +
                    "persona has one sleep pass: one request to the same model, under the same settings, with her notebook, " +
                    "her feelings and, where the route allows, her private thoughts, and nothing of the conversation."
            )
        )
        assertTrue(policy.contains("A sleep pass that did not come about is made up in her next sleep of 35 minutes or more, until it has failed in 3 sleeps in a row; then only in one of 3 hours or more."))
        // The archive is kept on the phone; only the few let-go notes on her sleep pass's page go anywhere, under the same settings.
        assertTrue(policy.contains("Notes she lets go, and the old text of notes she writes over, are kept in an archive on the phone. A few of the notes she let go are on her sleep pass's page, under the same settings, so that she can bring one back; the rest of the archive is not shown, sent or copied. Emptying her notebook deletes it, and her feelings."))
        assertTrue(engine.contains("answeredWhole(chatProvider(config), withChatModel(PersonaSleepPass.request(store.card(), owner, page), config))"))
        // An outing of hers is the third: each step one request to the same model, under the same settings.
        assertTrue(policy.contains("a moment of hers can start an outing in which she reads on her own. Each step of it is one request to the same model, under the same settings, with the page or list in front of her and nothing of the conversation."))
        assertTrue(engine.contains("val request = withPictures(outingRequest(systemPrompt, look), if (chatSeesImages(config)) pictures.take(picturesHerModelTakes(config)) else emptyList())"))
        assertTrue(engine.contains("answeredWhole(chatProvider(config), withChatModel(request, config))"))
        // 1.0.22: the fourth is her second look at a line she drafted, said in the policy.
        assertTrue(policy.contains("she writes it again: one more request to the same model, under the same settings, with her character card, the line and her own reason, and nothing of the conversation."))
        assertTrue(engine.contains("answeredWhole(chatProvider(config), withChatModel(request, config))"))
        assertEquals(4, Regex("""answeredWhole\(chatProvider""").findAll(engine).count())

        // What leaves the phone besides model requests, each by the code that sends it.
        assertTrue(policy.contains("Data leaves the phone in these cases:"))
        assertTrue(policy.contains("the weather for a place"))
        assertTrue(source("actions/InformationActions.kt").contains("https://wttr.in/"))
        assertTrue(policy.contains("A spoken line, when an ElevenLabs key is set"))
        assertTrue(source("core/voice/TextToSpeechEngine.kt").contains("https://api.elevenlabs.io"))
        assertTrue(policy.contains("Voice input, where the phone's speech service does the recognising"))
        // What she reads on her own leaves the phone as fetches, checked for his details first.
        assertTrue(policy.contains("the Wikipedia searches, news feeds and pages she reads on her own, fetched by the app over https with no cookies"))
        assertTrue(source("core/life/reading/ReadingSpace.kt").contains("refused(OutgoingGuard.checkUrl(url, his, typed))"))
        assertTrue(policy.contains("Your position, to the phone's geocoding service to get a place name, only while \\\"keep my details on this phone\\\" is off"))
        assertTrue(policy.contains("Downloading a model that runs on the phone, and fetching a provider's list of models"))
        assertTrue(java.io.File("src/main/java/com/opendroid/ai/core/llm/ModelDownloadWorker.kt").exists())
        assertTrue(java.io.File("src/main/java/com/opendroid/ai/core/llm/ModelFetcher.kt").exists())

        // Plain http to his own machine, and approval that can be switched off.
        assertTrue(policy.contains("Plain http is sent only to this phone or to a private address on your own network, and is refused anywhere else."))
        assertTrue(java.io.File("src/main/res/xml/network_security_config.xml").readText().contains("<base-config cleartextTrafficPermitted=\"true\""))
        assertTrue(source("core/util/CleartextGuard.kt").contains("RouteClassifier.hostKind(host) != RouteClassifier.HostKind.PUBLIC"))
        assertTrue(policy.contains("unless approval is switched off: Auto Mode set to YOLO, or free rein for what the persona starts herself."))
        assertTrue(source("core/agent/AutoApprovalPolicy.kt").contains("AutoMode.YOLO -> true"))
        assertTrue(REIN_CHOICES.any { it.second.startsWith("Free rein") })
    }

    @Test
    fun `the help screen gives instructions that fit this build`() {
        val help = source("ui/screens/HelpCenterScreen.kt")
        for (untrue in listOf(
            "Hey OpenDroid",
            "recommended for beginners",
            "Find \\\"OpenDroid\\\" in Installed Services",
            "Clear app data and re-enter your settings. Your API keys are encrypted and will need to be re-entered.",
            "You can view and clear any memory type from the Memory tab.\""
        )) {
            assertFalse(untrue, help.contains(untrue))
        }

        // The wake phrases are heard only while the floating button is off, and the settings list them.
        assertTrue(help.contains("The wake phrases are listened for only while the floating button is turned off in Settings"))
        val service = source("core/service/OpenDroidService.kt")
        assertTrue(service.contains("if (showFloatingButton) {\n                    wakeWordDetector.stopListening()\n                } else {\n                    startWakeWordDetection()"))
        assertTrue(help.contains("listed in Settings under PERSONA (\\\"Always heard\\\")"))
        assertTrue(source("ui/screens/PersonaSettingsCards.kt").contains("text = \"Always heard: \" + WakeWordMatcher.resolve(\"\", personaActive)"))

        // The accessibility service is listed under the app's own label.
        assertTrue(help.contains("Find \\\"\${com.opendroid.ai.BuildConfig.SETTINGS_LABEL}\\\" in Installed Services"))

        // Clearing app data is said to delete what it deletes, and nothing can be restored.
        assertTrue(help.contains("it deletes everything the app has stored: the chats, the persona's notebook, her private thoughts and her pictures and your settings"))
        // Her thoughts are a file in the app's own storage, which clearing app data takes with it.
        assertTrue(source("core/persona/PersonaThoughts.kt").contains("File(context.filesDir, DIRECTORY)"))
        assertTrue(help.contains("Backups are switched off for this app, so none of it can be restored."))
        assertTrue(java.io.File("src/main/AndroidManifest.xml").readText().contains("android:allowBackup=\"false\""))
        assertTrue(help.contains("Her notebook cannot be copied out first: nothing in the app edits or moves it."))

        // A provider that could read what it is sent is refused as shipped.
        assertTrue(help.contains("As this build ships, a provider that could read what it is sent is refused before anything leaves the phone."))
    }

    @Test
    fun `the about screen does not say that all data stays on the phone`() {
        val about = source("ui/screens/AboutScreen.kt")
        assertFalse(about.contains("All data stays on your device"))
        assertTrue(about.contains("\"Privacy-First\", \"Stored on your device; a privacy setting decides which models may be sent anything\""))
    }
}
