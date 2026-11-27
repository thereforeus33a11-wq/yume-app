package com.opendroid.ai.core.voice

import android.app.Application
import android.content.Context
import android.media.MediaPlayer
import android.os.Looper
import android.speech.tts.TextToSpeech
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import com.opendroid.ai.core.security.CredentialStoreResult
import com.opendroid.ai.core.security.ProviderCredentialId
import com.opendroid.ai.core.security.ProviderCredentialRecoveryState
import com.opendroid.ai.core.mind.Percept
import com.opendroid.ai.core.mind.PerceptSink
import com.opendroid.ai.core.mind.SpokeAloud
import com.opendroid.ai.core.security.ProviderCredentialStore
import com.opendroid.ai.core.voice.own.HerVoiceAhead
import com.opendroid.ai.core.voice.own.HerVoiceLane
import com.opendroid.ai.core.voice.own.QueuedLine
import com.opendroid.ai.core.voice.own.SpokenResult
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.RoutePolicy
import com.opendroid.ai.data.repository.SettingsRepository
import java.io.File
import java.net.InetAddress
import java.nio.file.Files
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Dns
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowMediaPlayer
import org.robolectric.shadows.ShadowTextToSpeech
import org.robolectric.shadows.util.DataSource

class TtsTestApplication : Application()

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = TtsTestApplication::class)
class TextToSpeechEngineTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val server = MockWebServer()
    private val client = OkHttpClient()
    private val createdPlayers = mutableListOf<MediaPlayer>()
    // One speech thread, as on device; tests wait on it rather than on wall-clock time.
    private val speechThread = Executors.newSingleThreadExecutor()

    @Before
    fun setUp() {
        // These tests are of the phone's voice as a speaker; in the app it is never allowed (SystemVoice).
        SystemVoice.allowed = true
        server.start()
        ShadowMediaPlayer.setMediaInfoProvider { _: DataSource -> ShadowMediaPlayer.MediaInfo(CLIP_MS, 0) }
        ShadowMediaPlayer.setCreateListener { player, _ -> synchronized(createdPlayers) { createdPlayers += player } }
    }

    @After
    fun tearDown() {
        SystemVoice.allowed = false
        OpenMicrophones.forgetAll()
        server.close()
        speechThread.shutdownNow()
        ShadowMediaPlayer.resetStaticState()
        client.dispatcher.executorService.shutdown()
        mindScope.cancel()
    }

    @Test
    fun `an ElevenLabs clip is deleted from cacheDir once it finishes playing`() {
        server.enqueue(mp3Response())
        val done = mutableListOf<String>()
        val engine = newEngine()
        engine.onCompletionListener = { id -> done += id }

        val id = engine.speak("hello")
        awaitPlaying(1)
        assertEquals(1, clipsInCache().size)

        shadowOf(Looper.getMainLooper()).idleFor(CLIP_MS.toLong() + 10, TimeUnit.MILLISECONDS)

        assertEquals(listOf(id), done)
        assertEquals(emptyList<File>(), clipsInCache())
    }

    @Test
    fun `a second clip waits for the first to end, and each clip is deleted when it has played`() {
        server.enqueue(mp3Response())
        server.enqueue(mp3Response())
        val done = mutableListOf<String>()
        val engine = newEngine()
        engine.onCompletionListener = { id -> done += id }

        val first = engine.speak("first")
        awaitPlaying(1)
        val second = engine.speak("second")
        // The first is still playing: the second is neither fetched nor started.
        speechThread.submit { }.get(5, TimeUnit.SECONDS)
        assertEquals(1, synchronized(createdPlayers) { createdPlayers.size })
        assertEquals(1, server.requestCount)
        assertEquals(emptyList<String>(), done)

        shadowOf(Looper.getMainLooper()).idleFor(CLIP_MS.toLong() + 10, TimeUnit.MILLISECONDS)
        assertEquals(listOf(first), done)
        awaitPlaying(2)
        assertEquals("the first clip is gone, the second is playing", 1, clipsInCache().size)

        shadowOf(Looper.getMainLooper()).idleFor(CLIP_MS.toLong() + 10, TimeUnit.MILLISECONDS)
        assertEquals(listOf(first, second), done)
        engine.destroy()
        assertEquals(emptyList<File>(), clipsInCache())
    }

    // ── One queue ────────────────────────────────────────────────────────────────────

    private fun spokenLocally(): List<String> =
        shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance()).spokenTextList.toList()

    /** A phone that speaks with its own voice only, with what ended how. */
    private class Endings(val finished: MutableList<String> = mutableListOf(), val interrupted: MutableList<String> = mutableListOf())

    private fun localEngine(endings: Endings = Endings()): TextToSpeechEngine {
        ShadowTextToSpeech.addLanguageAvailability(Locale.getDefault())
        val engine = newEngine { it.copy(routePolicy = RoutePolicy.ENCRYPTED) }
        engine.onInit(TextToSpeech.SUCCESS)
        engine.onCompletionListener = { id -> endings.finished += id }
        engine.onInterruptedListener = { id -> endings.interrupted += id }
        return engine
    }

    @Test
    fun `lines are said in the order they were asked for, each to its end`() {
        val endings = Endings()
        val engine = localEngine(endings)

        val reply = engine.speak("fine. you want pictures, i get it", personaVoice = true)
        val prompt = engine.speak("1 step: Open app. Say approve to run, or cancel.", utteranceId = "approval-prompt")
        val result = engine.speak("Camera opened")

        awaitDone(endings.finished, 3)
        assertEquals(
            listOf("fine. you want pictures, i get it", "1 step: Open app. Say approve to run, or cancel.", "Camera opened"),
            spokenLocally()
        )
        assertEquals(listOf(reply, prompt, result), endings.finished)
        assertEquals("nothing was cut off", emptyList<String>(), endings.interrupted)
        engine.destroy()
    }

    @Test
    fun `a line longer than the phone's voice takes in one go is said in pieces and ends once, after the last`() {
        val endings = Endings()
        val engine = localEngine(endings)
        // A long reply of hers: well past what the engine accepts as one text.
        val story = (1..120).joinToString(" ") { "then the bees came back to hive number $it and she counted them again." }
        assertTrue(story.length > TextToSpeech.getMaxSpeechInputLength())

        val long = engine.speak(story)
        val next = engine.speak("Camera opened")
        awaitDone(endings.finished, 2)

        val said = spokenLocally()
        val pieces = said.dropLast(1)
        assertTrue("more than one piece: ${pieces.size}", pieces.size > 1)
        for (piece in pieces) {
            assertTrue("${piece.length} characters in one piece", piece.length <= TextToSpeech.getMaxSpeechInputLength())
            assertTrue("a piece ends where a sentence ends: …${piece.takeLast(12)}", piece.endsWith("."))
        }
        assertEquals("every word of it, in order", story, pieces.joinToString(" "))
        assertEquals("the line that followed waited for all of it", "Camera opened", said.last())
        // One ending for the whole line, under the id speak() returned.
        assertEquals(listOf(long, next), endings.finished)
        assertEquals(emptyList<String>(), endings.interrupted)
        engine.destroy()
    }

    @Test
    fun `a long line that is stopped ends once, as interrupted`() {
        val endings = Endings()
        val engine = localEngine(endings)
        val story = (1..120).joinToString(" ") { "then the bees came back to hive number $it and she counted them again." }

        engine.holdForMic()
        val long = engine.speak(story)
        engine.stop()
        engine.releaseMic()
        awaitDone(endings.interrupted, 1)
        repeat(5) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(10) }

        assertEquals(listOf(long), endings.interrupted)
        assertEquals(emptyList<String>(), endings.finished)
        engine.destroy()
    }

    @Test
    fun `nothing is said while the microphone is open, and what waited is said in order once it has closed`() {
        val endings = Endings()
        val engine = localEngine(endings)

        engine.holdForMic()
        val first = engine.speak("Message sent to the beekeeper")
        val second = engine.speak("Alarm set for 7:00")
        // Long enough for both to have been spoken, were they not held back.
        repeat(20) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertEquals("not a word into the open microphone", emptyList<String>(), spokenLocally())
        assertEquals(emptyList<String>(), endings.finished)

        engine.releaseMic()
        awaitDone(endings.finished, 2)
        assertEquals(listOf("Message sent to the beekeeper", "Alarm set for 7:00"), spokenLocally())
        assertEquals(listOf(first, second), endings.finished)
        engine.destroy()
    }

    @Test
    fun `nothing is said while any recogniser of the app is listening, the chat screen's included`() {
        val endings = Endings()
        val engine = localEngine(endings)
        // The chat screen's own microphone: the service that speaks never held anything back.
        val chatScreenMic = Any()

        OpenMicrophones.opened(chatScreenMic)
        val line = engine.speak("Message sent to the beekeeper")
        repeat(20) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertEquals("not a word into the open microphone", emptyList<String>(), spokenLocally())

        OpenMicrophones.closed(chatScreenMic)
        awaitDone(endings.finished, 1)
        assertEquals(listOf("Message sent to the beekeeper"), spokenLocally())
        assertEquals(listOf(line), endings.finished)
        engine.destroy()
    }

    @Test
    fun `stop drops every line that was waiting and each one reports that it was interrupted`() {
        val endings = Endings()
        val engine = localEngine(endings)

        engine.holdForMic()
        val waiting = listOf(engine.speak("one"), engine.speak("two"), engine.speak("three"))
        engine.stop()
        engine.releaseMic()
        awaitDone(endings.interrupted, 3)

        assertEquals(waiting.toSet(), endings.interrupted.toSet())
        assertEquals("none of them was said", emptyList<String>(), spokenLocally())
        assertEquals(emptyList<String>(), endings.finished)

        // What is asked for after the stop is said as usual.
        val next = engine.speak("four")
        awaitDone(endings.finished, 1)
        assertEquals(listOf(next), endings.finished)
        assertEquals(listOf("four"), spokenLocally())
        engine.destroy()
    }

    @Test
    fun `a sentence of a reply whose speech was stopped after it began is never said`() {
        val endings = Endings()
        val engine = localEngine(endings)

        // Her reply began, and he tapped the bubble to talk over her: speech was stopped.
        val reply = engine.speechGeneration()
        engine.stop()
        val late = engine.speak("and another thing.", personaVoice = true, since = reply)
        awaitDone(endings.interrupted, 1)
        assertEquals(listOf(late), endings.interrupted)

        // A line of the speech since then is said as usual.
        val next = engine.speak("hi.", since = engine.speechGeneration())
        awaitDone(endings.finished, 1)
        assertEquals(listOf(next), endings.finished)
        assertEquals(listOf("hi."), spokenLocally())
        engine.destroy()
    }

    @Test
    fun `one prompt can be taken back without touching the lines around it`() {
        val endings = Endings()
        val engine = localEngine(endings)

        engine.holdForMic()
        val reply = engine.speak("fine")
        engine.speak("Say approve to run, or cancel.", utteranceId = "approval-prompt")
        val result = engine.speak("Camera opened")
        // He tapped Approve on the card before the prompt had its turn.
        engine.cancelUtterance("approval-prompt")
        // An id that is not waiting is ignored, and is not held against a later line.
        engine.cancelUtterance("never-asked-for")
        engine.releaseMic()

        awaitDone(endings.finished, 2)
        assertEquals(listOf("fine", "Camera opened"), spokenLocally())
        assertEquals(listOf(reply, result), endings.finished)
        assertEquals(listOf("approval-prompt"), endings.interrupted)
        engine.destroy()
    }

    @Test
    fun `a clip that is cut off reports that it was interrupted, not that it finished`() {
        server.enqueue(mp3Response())
        server.enqueue(mp3Response())
        val endings = Endings()
        val engine = newEngine()
        engine.onCompletionListener = { id -> endings.finished += id }
        engine.onInterruptedListener = { id -> endings.interrupted += id }

        val prompt = engine.speak("Say approve to run, or cancel.", utteranceId = "approval-prompt")
        awaitPlaying(1)
        engine.cancelUtterance(prompt)
        awaitDone(endings.interrupted, 1)

        assertEquals(listOf("approval-prompt"), endings.interrupted)
        assertEquals(emptyList<String>(), endings.finished)
        assertEquals(emptyList<File>(), clipsInCache())

        // The queue goes on with the next line.
        val next = engine.speak("next")
        awaitPlaying(2)
        shadowOf(Looper.getMainLooper()).idleFor(CLIP_MS.toLong() + 10, TimeUnit.MILLISECONDS)
        assertEquals(listOf(next), endings.finished)
        engine.destroy()
    }

    @Test
    fun `clips left behind by an earlier process are removed`() {
        val stale = File(context.cacheDir, "elevenlabs_123.mp3").apply { writeText("x") }
        newEngine()
        speechThread.submit { }.get(5, TimeUnit.SECONDS)
        assertFalse(stale.exists())
    }

    @Test
    fun `completion reports the id of the utterance that finished`() {
        server.enqueue(mp3Response())
        server.enqueue(mp3Response())
        val done = mutableListOf<String>()
        val engine = newEngine()
        engine.onCompletionListener = { id -> done += id }

        val first = engine.speak("first")
        awaitPlaying(1)
        shadowOf(Looper.getMainLooper()).idleFor(CLIP_MS.toLong() + 10, TimeUnit.MILLISECONDS)
        engine.speak("Say approve to run, or cancel.", utteranceId = "approval-prompt")
        awaitPlaying(2)

        assertEquals(listOf(first), done)
        shadowOf(Looper.getMainLooper()).idleFor(CLIP_MS.toLong() + 10, TimeUnit.MILLISECONDS)
        assertEquals(listOf(first, "approval-prompt"), done)
    }

    @Test
    fun `stop during an ElevenLabs fetch means the clip never plays`() {
        server.enqueue(mp3Response().newBuilder().headersDelay(500, TimeUnit.MILLISECONDS).build())
        val engine = newEngine()

        engine.speak("a long readout")
        assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
        engine.stop()
        // Long enough for the delayed response to arrive and, before the fix, play.
        Thread.sleep(1500)
        speechThread.submit { }.get(5, TimeUnit.SECONDS)
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue("stopped speech must not start playing", synchronized(createdPlayers) { createdPlayers.isEmpty() })
        assertEquals(emptyList<File>(), clipsInCache())
    }

    private fun awaitPlaying(players: Int) {
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            val last = synchronized(createdPlayers) { createdPlayers.takeIf { it.size >= players }?.get(players - 1) }
            if (last != null && last.isPlaying) return
            Thread.sleep(10)
        }
        throw AssertionError("expected $players clip(s) to start playing")
    }

    @Test
    fun `with a key saved but a stricter route policy the phone's own voice speaks and nothing is sent`() {
        ShadowTextToSpeech.addLanguageAvailability(Locale.getDefault())
        for (policy in listOf(RoutePolicy.ENCRYPTED, RoutePolicy.OWN_HARDWARE)) {
            // Private mode off, and a line of hers: the policy alone must be enough.
            val engine = newEngine { it.copy(routePolicy = policy, privateMode = false) }
            engine.onInit(TextToSpeech.SUCCESS)

            engine.speak("the bees are back", personaVoice = true)

            assertEquals("the bees are back", awaitSpokenLocally())
            assertEquals("$policy: nothing may reach ElevenLabs", 0, server.requestCount)
            assertTrue(synchronized(createdPlayers) { createdPlayers.isEmpty() })
            engine.destroy()
        }
    }

    @Test
    fun `in private mode what the phone itself says is spoken by the phone and only her own line by her voice`() {
        ShadowTextToSpeech.addLanguageAvailability(Locale.getDefault())
        server.enqueue(mp3Response())
        // A plain hosted route is allowed and her model is a plain hosted one, so she is
        // not given his details; private mode is on, as it is by default. The provider is
        // named here: a fresh install starts on the encrypted model, which is a private
        // route, and there her lines stay on the phone like everything else.
        val engine = newEngine {
            it.copy(routePolicy = RoutePolicy.ANY, privateMode = true, activeProvider = "OpenRouter")
        }
        engine.onInit(TextToSpeech.SUCCESS)

        // A read-out and an approval prompt: who wrote, and what goes to whom.
        engine.speak("Message from the beekeeper: the hives are ready")
        assertEquals("Message from the beekeeper: the hives are ready", awaitSpokenLocally())
        engine.speak("Send to the beekeeper: back by six. Say approve to run, or cancel.", utteranceId = "approval-prompt")
        awaitSpokenLocally("Send to the beekeeper: back by six. Say approve to run, or cancel.")
        assertEquals("nothing the phone itself says may reach ElevenLabs", 0, server.requestCount)

        engine.speak("took you long enough", personaVoice = true)
        awaitPlaying(1)
        assertEquals(1, server.requestCount)
        val sent = server.takeRequest(5, TimeUnit.SECONDS)!!.body!!.utf8()
        assertTrue(sent, sent.contains("took you long enough"))
        assertFalse(sent, sent.contains("beekeeper"))
        engine.destroy()
    }

    @Test
    fun `in private mode her line stays on the phone when her model runs on a private route`() {
        ShadowTextToSpeech.addLanguageAvailability(Locale.getDefault())
        // Her model is on his own network, so she sees everything and may say any of it.
        val engine = newEngine {
            it.copy(
                routePolicy = RoutePolicy.ANY,
                privateMode = true,
                personaChatProvider = "Ollama",
                ollamaUrl = "http://192.168.1.20:11434"
            )
        }
        engine.onInit(TextToSpeech.SUCCESS)

        engine.speak("your mother wrote about the hives again", personaVoice = true)

        assertEquals("your mother wrote about the hives again", awaitSpokenLocally())
        assertEquals(0, server.requestCount)
        assertTrue(synchronized(createdPlayers) { createdPlayers.isEmpty() })
        engine.destroy()
    }

    @Test
    fun `a redirect to plain http at a public host is refused, so neither the line nor the key goes out in the clear`() {
        ShadowTextToSpeech.addLanguageAvailability(Locale.getDefault())
        // Stands in for a public host that speaks plain http: its name leads to this machine.
        val elsewhere = MockWebServer()
        elsewhere.start()
        val resolving = client.newBuilder().dns { host ->
            if (host == "voice.example.com") listOf(InetAddress.getLoopbackAddress()) else Dns.SYSTEM.lookup(host)
        }.build()
        try {
            server.enqueue(
                MockResponse.Builder()
                    .code(307)
                    .addHeader("Location", "http://voice.example.com:${elsewhere.port}/v1/text-to-speech/moved")
                    .build()
            )
            elsewhere.enqueue(mp3Response())
            val engine = TextToSpeechEngine(
                context = context,
                settingsRepository = settingsWithElevenLabsKey { it.copy(routePolicy = RoutePolicy.ANY, privateMode = false) },
                client = resolving,
                elevenLabsBaseUrl = server.url("/").toString().trimEnd('/'),
                dispatcher = speechThread.asCoroutineDispatcher()
            )
            engine.onInit(TextToSpeech.SUCCESS)

            engine.speak("the bees are back")

            // The clip never came, so the phone's own voice says the line.
            assertEquals("the bees are back", awaitSpokenLocally())
            assertEquals(1, server.requestCount)
            assertEquals("nothing may be written to the plain http host", 0, elsewhere.requestCount)
            assertTrue(synchronized(createdPlayers) { createdPlayers.isEmpty() })
            engine.destroy()
        } finally {
            elsewhere.close()
            resolving.dispatcher.executorService.shutdown()
        }
    }

    @Test
    fun `an ElevenLabs voice is used only where no detail of his can reach it`() {
        val keyed = LLMConfig(elevenLabsApiKey = "xi-test-key")
        val hosted = keyed.copy(routePolicy = RoutePolicy.ANY)
        val herOnHisNetwork = hosted.copy(personaChatProvider = "Ollama", ollamaUrl = "http://192.168.1.20:11434")

        // Without a key, or under a policy that keeps companies out, never.
        for (personaLine in listOf(false, true)) {
            for (privateMode in listOf(false, true)) {
                val config = keyed.copy(privateMode = privateMode)
                assertFalse(speaksThroughElevenLabs(config.copy(routePolicy = RoutePolicy.ENCRYPTED), personaLine))
                assertFalse(speaksThroughElevenLabs(config.copy(routePolicy = RoutePolicy.OWN_HARDWARE), personaLine))
                assertFalse("the default policy keeps a saved key unused", speaksThroughElevenLabs(config, personaLine))
                assertFalse(speaksThroughElevenLabs(LLMConfig(routePolicy = RoutePolicy.ANY, privateMode = privateMode), personaLine))
            }
        }

        // A plain hosted route allowed and private mode off: he has let companies read it all.
        assertTrue(speaksThroughElevenLabs(hosted.copy(privateMode = false)))
        assertTrue(speaksThroughElevenLabs(hosted.copy(privateMode = false), personaLine = true))
        assertTrue(speaksThroughElevenLabs(herOnHisNetwork.copy(privateMode = false), personaLine = true))

        // Private mode on, which is the default: only a line written by a model that was
        // not given his details.
        assertTrue(hosted.privateMode)
        assertFalse("results, read-outs and approval prompts", speaksThroughElevenLabs(hosted))
        assertTrue("her line, written by a hosted model", speaksThroughElevenLabs(hosted, personaLine = true))
        assertFalse("her line, written by a model that sees everything", speaksThroughElevenLabs(herOnHisNetwork, personaLine = true))
        assertFalse(speaksThroughElevenLabs(herOnHisNetwork))
    }

    @Test
    fun `a phone whose own voice is not ready still reports the utterance finished`() {
        val done = mutableListOf<String>()
        // No voice data for the phone's language: the engine never becomes ready.
        val engine = newEngine { it.copy(routePolicy = RoutePolicy.ENCRYPTED) }
        engine.onInit(TextToSpeech.ERROR)
        engine.onCompletionListener = { id -> done += id }

        val id = engine.speak("Say approve to run, or cancel.", utteranceId = "approval-prompt")

        awaitDone(done, 1)
        assertEquals(listOf("approval-prompt"), done)
        assertEquals("approval-prompt", id)
        assertEquals(null, shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance()).lastSpokenText)
        assertEquals(0, server.requestCount)
        engine.destroy()
    }

    @Test
    fun `an ElevenLabs failure on a phone with no voice of its own still reports the utterance finished`() {
        server.enqueue(MockResponse.Builder().code(500).build())
        val done = mutableListOf<String>()
        val engine = newEngine()
        engine.onCompletionListener = { id -> done += id }

        val id = engine.speak("hello")

        awaitDone(done, 1)
        assertEquals(listOf(id), done)
        assertEquals(1, server.requestCount)
        engine.destroy()
    }

    @Test
    fun `speech stopped during an ElevenLabs fetch is neither spoken by the phone nor reported finished`() {
        server.enqueue(mp3Response().newBuilder().headersDelay(500, TimeUnit.MILLISECONDS).build())
        val done = mutableListOf<String>()
        // The phone's own voice is not ready here, which is the case that reports an
        // utterance finished without speaking it. A stopped one must not get that far.
        val engine = newEngine()
        engine.onCompletionListener = { id -> done += id }

        val interrupted = mutableListOf<String>()
        engine.onInterruptedListener = { id -> interrupted += id }

        val id = engine.speak("a long readout")
        assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
        engine.stop()
        speechThread.submit { }.get(5, TimeUnit.SECONDS)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(emptyList<String>(), done)
        // It has ended all the same, and says how: nothing waits on it for ever.
        assertEquals(listOf(id), interrupted)
        assertEquals(null, shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance()).lastSpokenText)
        engine.destroy()
    }

    // ── Her own words, on her live voice ─────────────────────────────────────────────

    /** Her live voice as a test sees it: the lines it was given, held until the test ends them. */
    private class FakeHerVoice(@Volatile var canSay: (String) -> Boolean = { true }) : HerVoiceLane, HerVoiceAhead {
        val given: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())
        /** The lines made ahead: id, text, speed. */
        val prepared: MutableList<Triple<Long, String, Float?>> = java.util.Collections.synchronizedList(mutableListOf())
        private val held = java.util.concurrent.ConcurrentHashMap<Long, Pair<String, CompletableDeferred<SpokenResult?>>>()
        @Volatile var trailOffs = 0
        @Volatile var stops = 0
        val ids: MutableList<Long> = java.util.Collections.synchronizedList(mutableListOf())
        override val speaking = MutableStateFlow(false)
        @Volatile override var sink: PerceptSink = PerceptSink { }

        override fun enqueue(lineId: Long, text: String, style: Int, speed: Float): QueuedLine {
            given += text
            ids += lineId
            val says = canSay(text)
            val result = CompletableDeferred<SpokenResult?>()
            if (says) held[lineId] = text to result else result.complete(null)
            return QueuedLine(CompletableDeferred(says), result)
        }

        /** Every line it holds is heard to its end. */
        fun finishAll() {
            for ((id, line) in held) line.second.complete(SpokenResult(id, line.first.length, finished = true, trailedOff = false))
            held.clear()
        }

        override fun trailOff() {
            trailOffs++
            for ((id, line) in held) line.second.complete(SpokenResult(id, 2, finished = false, trailedOff = true))
            held.clear()
        }

        override fun stopNow() {
            stops++
            for ((id, line) in held) line.second.complete(SpokenResult(id, 0, finished = false, trailedOff = false))
            held.clear()
        }

        override suspend fun say(lineId: Long, text: String, style: Int): SpokenResult? {
            val q = enqueue(lineId, text, style)
            return if (q.accepted.await()) q.result.await() else null
        }

        override suspend fun speak(lineId: Long, text: String, style: Int): SpokenResult =
            say(lineId, text, style) ?: SpokenResult(lineId, 0, finished = false, trailedOff = false)

        override fun heardUntil(): Pair<Long, Int>? = null
        override fun release() {}

        override fun prepare(lineId: Long, text: String, style: Int, speed: Float?) {
            prepared += Triple(lineId, text, speed)
        }
    }

    private fun herEngine(voice: FakeHerVoice, endings: Endings, configure: (LLMConfig) -> LLMConfig = { it }): TextToSpeechEngine {
        ShadowTextToSpeech.addLanguageAvailability(Locale.getDefault())
        val engine = TextToSpeechEngine(
            context = context,
            settingsRepository = settingsWithElevenLabsKey { configure(it.copy(routePolicy = RoutePolicy.ENCRYPTED)) },
            client = client,
            elevenLabsBaseUrl = server.url("/").toString().trimEnd('/'),
            dispatcher = speechThread.asCoroutineDispatcher(),
            herVoiceMaker = { voice },
        )
        engine.onInit(TextToSpeech.SUCCESS)
        engine.onCompletionListener = { id -> endings.finished += id }
        engine.onInterruptedListener = { id -> endings.interrupted += id }
        return engine
    }

    private fun awaitGiven(voice: FakeHerVoice, count: Int) {
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            if (voice.given.size >= count) return
            Thread.sleep(5)
        }
        throw AssertionError("expected $count line(s) given to her voice, got ${voice.given}")
    }

    /** Lets the speech thread and the main thread run what they have. */
    private fun settle() {
        repeat(5) {
            speechThread.submit { }.get(5, TimeUnit.SECONDS)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    @Test
    fun `her own words go to her live voice, not the phone's, and end when she has said them`() {
        val endings = Endings()
        val voice = FakeHerVoice()
        val engine = herEngine(voice, endings)

        val first = engine.speakHers("un. the station, then.")
        val second = engine.speakHers("we can walk from there.")
        awaitGiven(voice, 2)
        assertEquals("the next line is with her voice while she says the first", listOf("un. the station, then.", "we can walk from there."), voice.given)
        assertEquals(emptyList<String>(), endings.finished)
        voice.finishAll()
        awaitDone(endings.finished, 2)
        assertEquals(listOf(first, second), endings.finished)
        assertEquals("the phone's own voice said nothing", null, shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance()).lastSpokenText)
        engine.destroy()
    }

    @Test
    fun `a line of the app's waits while her words are being said, and is then said to its end`() {
        val endings = Endings()
        val voice = FakeHerVoice()
        val engine = herEngine(voice, endings)

        val hers = engine.speakHers("hold on, let me look.")
        awaitGiven(voice, 1)
        val prompt = engine.speak("1 step: Open app. Say approve to run, or cancel.", utteranceId = "approval-prompt")
        settle()
        assertEquals("nothing over her voice", null, shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance()).lastSpokenText)
        voice.finishAll()
        awaitSpokenLocally("1 step: Open app. Say approve to run, or cancel.")
        awaitDone(endings.finished, 2)
        assertEquals(listOf(hers, prompt), endings.finished)
        engine.destroy()
    }

    @Test
    fun `a line her own voice cannot say is said by the phone's voice, in its turn`() {
        val endings = Endings()
        val voice = FakeHerVoice(canSay = { !it.startsWith("привет") })
        val engine = herEngine(voice, endings)

        val other = engine.speakHers("привет, как дела")
        val said = awaitSpokenLocally()
        assertTrue("the phone's voice said <$said>", said.orEmpty().contains("привет"))
        awaitDone(endings.finished, 1)
        val next = engine.speakHers("that is all I know of it.")
        awaitGiven(voice, 2)
        voice.finishAll()
        awaitDone(endings.finished, 2)
        assertEquals(listOf(other, next), endings.finished)
        assertEquals("one ending each", emptyList<String>(), endings.interrupted)
        engine.destroy()
    }

    @Test
    fun `with her own voice switched off, her words are said as they were before`() {
        val endings = Endings()
        val voice = FakeHerVoice()
        val engine = herEngine(voice, endings) { it.copy(personaOwnVoice = false) }

        val id = engine.speakHers("fine. you want pictures, i get it")
        awaitSpokenLocally("fine. you want pictures, i get it")
        awaitDone(endings.finished, 1)
        assertEquals(listOf(id), endings.finished)
        assertEquals(emptyList<String>(), voice.given)
        engine.destroy()
    }

    @Test
    fun `when he talks over her, her voice trails off instead of being cut, and nothing of hers waiting is said`() {
        val endings = Endings()
        val voice = FakeHerVoice()
        val engine = herEngine(voice, endings)
        val since = engine.speechGeneration()

        val saying = engine.speakHers("so I went down to the station and", since = since)
        awaitGiven(voice, 1)
        engine.trailOff()
        awaitDone(endings.interrupted, 1)
        assertEquals(1, voice.trailOffs)
        assertEquals("trailed off, not stopped", 0, voice.stops)
        // The rest of the reply she was writing belongs to the speech before the trail-off.
        val later = engine.speakHers("and then the train came.", since = since)
        awaitDone(endings.interrupted, 2)
        assertEquals(listOf(saying, later), endings.interrupted)
        assertEquals(1, voice.given.size)
        engine.destroy()
    }

    @Test
    fun `stop silences her voice at once`() {
        val endings = Endings()
        val voice = FakeHerVoice()
        val engine = herEngine(voice, endings)

        val a = engine.speakHers("one thing first.")
        val b = engine.speakHers("and another.")
        awaitGiven(voice, 2)
        engine.stop()
        awaitDone(endings.interrupted, 2)
        assertEquals(1, voice.stops)
        assertEquals(listOf(a, b), endings.interrupted)
        engine.destroy()
    }

    // ── Her mind's own lines, on the same speaker ────────────────────────────────────

    private val mindScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Her mind says [text] as its line [lineId]; the result comes once her voice is done with it. */
    private fun mindSays(engine: TextToSpeechEngine, lineId: Long, text: String): CompletableDeferred<SpokenResult> {
        val result = CompletableDeferred<SpokenResult>()
        mindScope.launch { result.complete(engine.herVoice.speak(lineId, text)) }
        return result
    }

    private fun <T> awaitResult(d: CompletableDeferred<T>): T = runBlocking { withTimeout(5_000) { d.await() } }

    @Test
    fun `an app line asked while her mind's line is being said waits for it, and is then said`() {
        val endings = Endings()
        val voice = FakeHerVoice()
        val engine = herEngine(voice, endings)

        val said = mindSays(engine, 1, "so I went down to the station.")
        awaitGiven(voice, 1)
        val prompt = engine.speak("1 step: Open app. Say approve to run, or cancel.", utteranceId = "approval-prompt")
        settle()
        assertEquals("nothing over her voice", null, shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance()).lastSpokenText)
        assertFalse(said.isCompleted)
        voice.finishAll()
        assertEquals(SpokenResult(1, "so I went down to the station.".length, finished = true, trailedOff = false), awaitResult(said))
        awaitSpokenLocally("1 step: Open app. Say approve to run, or cancel.")
        awaitDone(endings.finished, 1)
        assertEquals(listOf(prompt), endings.finished)
        engine.destroy()
    }

    @Test
    fun `her mind's line does not wait for an app clip - the clip is cut and says so, and her line is said at once`() {
        server.enqueue(mp3Response())
        val endings = Endings()
        val voice = FakeHerVoice()
        val engine = herEngine(voice, endings) { it.copy(routePolicy = RoutePolicy.ANY, privateMode = false) }

        val clip = engine.speak("checking your messages")
        awaitPlaying(1)
        val said = mindSays(engine, 1, "anyway.")
        // Her line goes to her voice while the clip still had its time to play: the clip was cut for it.
        awaitGiven(voice, 1)
        assertEquals(listOf("anyway."), voice.given.toList())
        awaitDone(endings.interrupted, 1)
        assertEquals(listOf(clip), endings.interrupted)
        assertEquals(emptyList<String>(), endings.finished)
        voice.finishAll()
        assertTrue(awaitResult(said).finished)
        engine.destroy()
    }

    @Test
    fun `the phone's own lines stop, waiting ones too, and her voice and her mind's line are left as they are`() {
        val endings = Endings()
        val voice = FakeHerVoice()
        val engine = herEngine(voice, endings)

        val said = mindSays(engine, 2, "so I went down to the station.")
        awaitGiven(voice, 1)
        val prompt = engine.speak("1 step: Open app. Say approve to run, or cancel.")
        settle()
        engine.stopPhoneLines()
        settle()
        // The phone's line that waited is dropped and says so; her line is still being said.
        assertEquals(listOf(prompt), endings.interrupted)
        assertEquals(0, voice.stops)
        assertFalse(said.isCompleted)
        voice.finishAll()
        assertTrue(awaitResult(said).finished)
        settle()
        assertEquals("the dropped line is never said", null, shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance()).lastSpokenText)
        // A line of the phone's asked for after it is said as ever.
        val later = engine.speak("Alarm set for 7:00")
        awaitSpokenLocally("Alarm set for 7:00")
        awaitDone(endings.finished, 1)
        assertEquals(listOf(later), endings.finished)
        engine.destroy()
    }

    @Test
    fun `her mind's line still waiting for the speaker when he stops her is never said, and she is told`() {
        val endings = Endings()
        val voice = FakeHerVoice()
        val engine = herEngine(voice, endings) { it.copy(routePolicy = RoutePolicy.ANY, privateMode = false) }
        val told = java.util.Collections.synchronizedList(mutableListOf<Percept>())
        engine.perceptSink = PerceptSink { told += it }

        // A run of her words in the chat's voice holds the speaker; her mind's line waits behind it.
        engine.speakHers("one thing first.")
        awaitGiven(voice, 1)
        val said = mindSays(engine, 7, "anyway.")
        settle()
        engine.stop()
        assertEquals(SpokenResult(7, 0, finished = false, trailedOff = false), awaitResult(said))
        settle()
        assertEquals(listOf("one thing first."), voice.given.toList())
        val spoke = told.filterIsInstance<SpokeAloud>().single()
        assertEquals(7L, spoke.lineId)
        assertEquals(0, spoke.heardUntilChar)
        assertFalse(spoke.finished)
        assertTrue("stamped on the wall clock her mind keeps", kotlin.math.abs(spoke.atMillis - System.currentTimeMillis()) < 60_000)
        engine.destroy()
    }

    @Test
    fun `her sink reaches her live voice, and the app's own lines are numbered below 0`() {
        val endings = Endings()
        val voice = FakeHerVoice()
        val engine = herEngine(voice, endings)
        val sink = PerceptSink { }
        engine.perceptSink = sink

        engine.speakHers("one thing first.")
        engine.speakHers("and another.")
        awaitGiven(voice, 2)
        assertTrue("her live voice tells her mind", voice.sink === sink)
        assertEquals(listOf(-1L, -2L), voice.ids.toList())
        voice.finishAll()
        awaitDone(endings.finished, 2)
        engine.destroy()
    }

    private fun told(engine: TextToSpeechEngine): MutableList<Percept> =
        java.util.Collections.synchronizedList(mutableListOf<Percept>()).also { told -> engine.perceptSink = PerceptSink { told += it } }

    private fun awaitTrue(what: String, done: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000
        while (!done()) {
            if (System.currentTimeMillis() > deadline) throw AssertionError("timed out waiting: $what")
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
    }

    @Test
    fun `with her own voice switched off, her mind's line is said by the phone's voice and she is told`() {
        val endings = Endings()
        val voice = FakeHerVoice()
        val engine = herEngine(voice, endings) { it.copy(personaOwnVoice = false) }
        val told = told(engine)
        val text = "fine. you want pictures, i get it"

        val said = mindSays(engine, 3, text)
        awaitSpokenLocally(text)
        assertEquals(SpokenResult(3, text.length, finished = true, trailedOff = false), awaitResult(said))
        settle()
        assertEquals("her own voice was not asked", emptyList<String>(), voice.given)
        val spoke = told.filterIsInstance<SpokeAloud>().single()
        assertEquals(SpokeAloud(spoke.atMillis, 3, text.length, finished = true, trailedOff = false), spoke)
        assertTrue("stamped on the wall clock her mind keeps", kotlin.math.abs(spoke.atMillis - System.currentTimeMillis()) < 60_000)
        assertEquals("her mind's line is told to her mind, not to the app's listeners", emptyList<String>(), endings.finished + endings.interrupted)
        engine.destroy()
    }

    @Test
    fun `her mind's line said by the phone's voice does not wait for a microphone the phone opened`() {
        val endings = Endings()
        val voice = FakeHerVoice()
        val engine = herEngine(voice, endings) { it.copy(personaOwnVoice = false) }
        told(engine)
        val text = "fine. go on then"
        // The phone opened its microphone for him (after his wake phrase): her line goes out all the same, as she wrote it.
        engine.holdForMic()
        val said = mindSays(engine, 4, text)
        awaitSpokenLocally(text)
        assertEquals(SpokenResult(4, text.length, finished = true, trailedOff = false), awaitResult(said))
        // A line of the phone's own still waits for the microphone to close.
        val app = engine.speak("Alarm set for 7:00")
        repeat(20) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertFalse(spokenLocally().contains("Alarm set for 7:00"))
        engine.releaseMic()
        awaitDone(endings.finished, 1)
        assertEquals(listOf(app), endings.finished)
        engine.destroy()
    }

    @Test
    fun `her mind's line her own voice cannot say is said by the phone's voice and she is told`() {
        val endings = Endings()
        val voice = FakeHerVoice(canSay = { !it.startsWith("привет") })
        val engine = herEngine(voice, endings)
        val told = told(engine)

        val said = mindSays(engine, 5, "привет, как дела")
        val spoken = awaitSpokenLocally()
        assertTrue("the phone's voice said <$spoken>", spoken.orEmpty().contains("привет"))
        assertEquals(SpokenResult(5, "привет, как дела".length, finished = true, trailedOff = false), awaitResult(said))
        assertEquals("her own voice was asked first", listOf("привет, как дела"), voice.given)
        assertEquals(listOf(5L to true), told.filterIsInstance<SpokeAloud>().map { it.lineId to it.finished })

        // Her next line, one her own voice can say, is hers again.
        val next = mindSays(engine, 6, "anyway.")
        awaitGiven(voice, 2)
        voice.finishAll()
        assertTrue(awaitResult(next).finished)
        engine.destroy()
    }

    @Test
    fun `her mind's line on the voice he set up is her speaking, and her trail-off cuts it and says so`() {
        server.enqueue(mp3Response())
        val endings = Endings()
        val voice = FakeHerVoice()
        val engine = herEngine(voice, endings) { it.copy(routePolicy = RoutePolicy.ANY, privateMode = false, personaOwnVoice = false) }
        val told = told(engine)
        val speaking = engine.herVoice.speaking

        val said = mindSays(engine, 8, "so I went down to the station and")
        awaitPlaying(1)
        awaitTrue("she is speaking while the clip of her line plays") { speaking.value }
        engine.herVoice.trailOff()
        assertEquals(SpokenResult(8, 0, finished = false, trailedOff = true), awaitResult(said))
        val spoke = told.filterIsInstance<SpokeAloud>().single()
        assertEquals(SpokeAloud(spoke.atMillis, 8, 0, finished = false, trailedOff = true), spoke)
        awaitTrue("she is quiet once it is cut") { !speaking.value }
        assertEquals("the clip is let go", emptyList<File>(), clipsInCache())

        // A line asked for after the trail-off is said as ever, on the same voice.
        server.enqueue(mp3Response())
        val after = engine.speak("Camera opened")
        awaitPlaying(2)
        shadowOf(Looper.getMainLooper()).idleFor(CLIP_MS.toLong() + 10, TimeUnit.MILLISECONDS)
        awaitDone(endings.finished, 1)
        assertEquals(listOf(after), endings.finished)
        engine.destroy()
    }

    @Test
    fun `her stop while the clip of her mind's line is on its way means it never plays, and she is told`() {
        server.enqueue(mp3Response().newBuilder().headersDelay(500, TimeUnit.MILLISECONDS).build())
        val endings = Endings()
        val voice = FakeHerVoice()
        val engine = herEngine(voice, endings) { it.copy(routePolicy = RoutePolicy.ANY, privateMode = false, personaOwnVoice = false) }
        val told = told(engine)

        val said = mindSays(engine, 2, "a long readout")
        assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
        engine.herVoice.stopNow()
        assertEquals(SpokenResult(2, 0, finished = false, trailedOff = false), awaitResult(said))
        // Long enough for the delayed clip to arrive and, if it were let, play.
        Thread.sleep(1000)
        settle()
        assertTrue("her stopped line must not start playing", synchronized(createdPlayers) { createdPlayers.isEmpty() })
        assertEquals("nor be said by the phone's voice", null, shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance()).lastSpokenText)
        assertEquals(listOf(Triple(2L, 0, false)), told.filterIsInstance<SpokeAloud>().map { Triple(it.lineId, it.heardUntilChar, it.trailedOff) })
        assertFalse(engine.herVoice.speaking.value)
        engine.destroy()
    }

    @Test
    fun `a ready line handed to her voice is made ahead on her own voice, at her speed`() {
        val voice = FakeHerVoice()
        val engine = herEngine(voice, Endings())

        val ahead = engine.herVoice as HerVoiceAhead
        ahead.prepare(9, "un. the station, then.")
        awaitTrue("her own voice is handed the line to make ahead") { voice.prepared.isNotEmpty() }
        val (id, text, speed) = voice.prepared.single()
        assertEquals(9L, id)
        assertEquals("un. the station, then.", text)
        assertNotNull("at the speed she will say it at", speed)
        engine.destroy()
    }

    @Test
    fun `nothing is made ahead while her own voice is switched off`() {
        val voice = FakeHerVoice()
        val engine = herEngine(voice, Endings()) { it.copy(personaOwnVoice = false) }

        (engine.herVoice as HerVoiceAhead).prepare(9, "un. the station, then.")
        settle()
        assertEquals(emptyList<Triple<Long, String, Float?>>(), voice.prepared.toList())
        engine.destroy()
    }

    /** Waits until [count] utterances were reported finished on the main thread. */
    private fun awaitDone(done: List<String>, count: Int) {
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (done.size >= count) return
            Thread.sleep(10)
        }
        throw AssertionError("expected $count utterance(s) to be reported finished, got $done")
    }

    /**
     * The text handed to the phone's own voice, once the speech thread and the main
     * thread get to it. With [expected], waits for that very line.
     */
    private fun awaitSpokenLocally(expected: String? = null): String? {
        val deadline = System.currentTimeMillis() + 5_000
        var spoken: String? = null
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            spoken = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance()).lastSpokenText
            if (spoken != null && (expected == null || spoken == expected)) return spoken
            Thread.sleep(10)
        }
        if (expected != null) throw AssertionError("expected the phone's own voice to say <$expected>, last said <$spoken>")
        return null
    }

    // An engine that speaks everything through ElevenLabs unless [configure] says
    // otherwise: a plain hosted route is allowed and private mode is off.
    private fun newEngine(
        configure: (LLMConfig) -> LLMConfig = { it.copy(routePolicy = RoutePolicy.ANY, privateMode = false) }
    ) = TextToSpeechEngine(
        context = context,
        settingsRepository = settingsWithElevenLabsKey(configure),
        client = client,
        elevenLabsBaseUrl = server.url("/").toString().trimEnd('/'),
        dispatcher = speechThread.asCoroutineDispatcher()
    )

    private fun clipsInCache(): List<File> =
        context.cacheDir.listFiles { file -> file.name.startsWith("elevenlabs_") }.orEmpty().toList()

    private fun mp3Response() = MockResponse.Builder()
        .code(200)
        .body(Buffer().write(ByteArray(64) { 1 }))
        .build()

    private fun settingsWithElevenLabsKey(configure: (LLMConfig) -> LLMConfig) = SettingsRepository(
        dataStore = PreferenceDataStoreFactory.create(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            produceFile = {
                Files.createTempDirectory("opendroid-tts-test").resolve("settings.preferences_pb").toFile()
            }
        ),
        providerCredentialStore = ElevenLabsOnlyCredentialStore(),
        runStartupMigration = false
    ).also { settings -> runBlocking { settings.updateConfig(configure) } }

    private class ElevenLabsOnlyCredentialStore : ProviderCredentialStore {
        override val recoveryState: StateFlow<ProviderCredentialRecoveryState> =
            MutableStateFlow(ProviderCredentialRecoveryState.Ready)

        override fun read(credential: ProviderCredentialId): CredentialStoreResult<String?> =
            CredentialStoreResult.Success(
                if (credential == ProviderCredentialId.ElevenLabsApiKey) "xi-test-key" else null
            )

        override fun readProviderApiKeys(): CredentialStoreResult<Map<String, String>> =
            CredentialStoreResult.Success(emptyMap())

        override fun write(credential: ProviderCredentialId, value: String): CredentialStoreResult<Unit> =
            CredentialStoreResult.Success(Unit)

        override fun remove(credential: ProviderCredentialId): CredentialStoreResult<Unit> =
            CredentialStoreResult.Success(Unit)

        override fun migrateLegacyCredentials(): CredentialStoreResult<Unit> =
            CredentialStoreResult.Success(Unit)

        override fun resetForReentry(): CredentialStoreResult<Unit> =
            CredentialStoreResult.Success(Unit)
    }

    private companion object {
        const val CLIP_MS = 50
    }
}
