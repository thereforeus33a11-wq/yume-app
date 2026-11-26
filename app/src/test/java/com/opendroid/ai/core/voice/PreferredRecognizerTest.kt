package com.opendroid.ai.core.voice

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.os.Looper
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.test.core.app.ApplicationProvider
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.RoutePolicy
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSpeechRecognizer

/**
 * Speech is recognised on the phone itself where the phone can do it, and the default
 * recogniser is asked to work offline where it cannot. When that cannot be had either,
 * the listener goes on to the online recogniser only where the owner lets a company
 * read what he says; everywhere else it stops and says so in plain words.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PreferredRecognizerTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    // What each engine asked for (allowOnDevice) and what it was given, in order.
    private val asked = mutableListOf<Boolean>()
    private val given = mutableListOf<SpeechRecognizer>()

    @After
    fun tearDown() {
        ShadowSpeechRecognizer.reset()
        OpenMicrophones.forgetAll()
    }

    /** Stands in for the phone: hands out a recogniser and says whether it is the on-device one. */
    private fun phone(hasOnDevice: Boolean): (Context, Boolean) -> PreferredRecognizer.Handle? = { ctx, allowOnDevice ->
        asked += allowOnDevice
        val recognizer = SpeechRecognizer.createSpeechRecognizer(ctx)
        given += recognizer
        PreferredRecognizer.Handle(recognizer, onDevice = allowOnDevice && hasOnDevice)
    }

    private fun installDefaultRecognitionService() {
        val service = ComponentName("com.example.speech", "com.example.speech.Recognizer")
        shadowOf(context.packageManager).addServiceIfNotPresent(service)
        shadowOf(context.packageManager).addIntentFilterForService(service, IntentFilter(RecognitionService.SERVICE_INTERFACE))
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun heard(vararg text: String) = Bundle().apply {
        putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(*text))
    }

    // ── Which recogniser ─────────────────────────────────────────────────────────────

    @Test
    fun `the on-device recogniser is used when the phone has one`() {
        installDefaultRecognitionService()
        ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(true)

        assertTrue(PreferredRecognizer.isOnDeviceAvailable(context))
        val handle = PreferredRecognizer.create(context)
        assertNotNull(handle)
        assertTrue(handle!!.onDevice)
    }

    @Test
    fun `without one the default recogniser is used, and none at all gives null`() {
        ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(false)
        // The app's own recogniser, which her seat as the digital assistant brings (HerRecognitionService), is off here:
        // the phone of this test has none.
        context.packageManager.setComponentEnabledSetting(
            android.content.ComponentName(context, com.opendroid.ai.core.assistant.HerRecognitionService::class.java),
            android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED, 0
        )
        assertNull("no recognition service on the phone", PreferredRecognizer.create(context))

        installDefaultRecognitionService()
        val handle = PreferredRecognizer.create(context)
        assertNotNull(handle)
        assertFalse(handle!!.onDevice)
    }

    @Test
    fun `the default recogniser is used when the on-device one is ruled out`() {
        installDefaultRecognitionService()
        ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(true)

        assertFalse(PreferredRecognizer.create(context, allowOnDevice = false)!!.onDevice)
    }

    @Test
    @Config(sdk = [30])
    fun `before Android 12 there is no on-device recogniser to ask for`() {
        installDefaultRecognitionService()

        assertFalse(PreferredRecognizer.isOnDeviceAvailable(context))
        assertFalse(PreferredRecognizer.create(context)!!.onDevice)
    }

    @Test
    fun `the offline request is the platform's own extra`() {
        val intent = PreferredRecognizer.preferOffline(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH))
        assertTrue(intent.getBooleanExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false))
    }

    @Test
    fun `only the two language errors count as a missing language`() {
        assertTrue(PreferredRecognizer.isLanguageFailure(12))
        assertTrue(PreferredRecognizer.isLanguageFailure(13))
        for (other in listOf(
            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT,
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_SERVER, 0, 14
        )) {
            assertFalse("$other", PreferredRecognizer.isLanguageFailure(other))
        }
    }

    // ── The order of choices ─────────────────────────────────────────────────────────

    @Test
    fun `the on-device recogniser is not asked for offline work and the default one is`() {
        val choice = PreferredRecognizer.Choice()
        assertTrue(choice.allowOnDevice)
        assertFalse("it never leaves the phone, so there is nothing to ask", choice.asksOffline(onDevice = true))
        assertTrue(choice.asksOffline(onDevice = false))
    }

    @Test
    fun `each choice is given up once, in order, and only for the error that rules it out`() {
        // Where the online recogniser may be used: plain hosted models are allowed.
        val choice = PreferredRecognizer.Choice { true }

        // The on-device recogniser is kept through every error but a missing language.
        for (error in listOf(SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_SERVER)) {
            assertFalse("$error", choice.onError(onDevice = true, error = error))
        }
        assertTrue(choice.allowOnDevice)
        assertTrue(choice.onError(onDevice = true, error = 13))
        assertFalse(choice.allowOnDevice)
        assertTrue("the default recogniser is still asked to work offline", choice.asksOffline(onDevice = false))

        // The default recogniser without the language on the phone: asked again without the request.
        assertFalse(choice.onError(onDevice = false, error = SpeechRecognizer.ERROR_NO_MATCH))
        assertTrue(choice.asksOffline(onDevice = false))
        assertTrue(choice.onError(onDevice = false, error = 12))
        assertFalse(choice.asksOffline(onDevice = false))

        // Nothing is left to give up: the same error is now an ordinary one.
        assertFalse(choice.onError(onDevice = false, error = 12))
        assertFalse(choice.onError(onDevice = false, error = 13))
    }

    @Test
    fun `the online recogniser may be used only where plain hosted models are allowed`() {
        assertTrue(PreferredRecognizer.cloudAllowed(LLMConfig(routePolicy = RoutePolicy.ANY)))
        assertFalse(PreferredRecognizer.cloudAllowed(LLMConfig(routePolicy = RoutePolicy.ENCRYPTED)))
        assertFalse(PreferredRecognizer.cloudAllowed(LLMConfig(routePolicy = RoutePolicy.OWN_HARDWARE)))
        // As the build ships, and before the settings have been read.
        assertFalse(PreferredRecognizer.cloudAllowed(LLMConfig()))
        assertFalse(PreferredRecognizer.cloudAllowed(com.opendroid.ai.data.models.BuildDefaults.fresh()))
        assertFalse(PreferredRecognizer.cloudAllowed(null))
        // Private mode does not open it: the policy alone decides.
        assertFalse(PreferredRecognizer.cloudAllowed(LLMConfig(routePolicy = RoutePolicy.ENCRYPTED, privateMode = false)))
    }

    @Test
    fun `without leave for the online recogniser the offline request is never given up`() {
        // A listener built without settings is one that has no such leave.
        for (choice in listOf(PreferredRecognizer.Choice(), PreferredRecognizer.Choice { false })) {
            // The on-device recogniser without the language still hands over to the default one, asked offline.
            assertTrue(choice.onError(onDevice = true, error = 13))
            assertFalse(choice.allowOnDevice)
            assertTrue(choice.asksOffline(onDevice = false))

            for (error in listOf(12, 13, SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER)) {
                assertFalse("$error is not a step to take: it is reported", choice.onError(onDevice = false, error = error))
                assertTrue("$error: the next request still asks for offline work", choice.asksOffline(onDevice = false))
                assertTrue("$error says the phone cannot do it offline", choice.offlineUnavailable(onDevice = false, error = error))
            }
            // Silence, a busy recogniser and the like say nothing about offline work.
            for (error in listOf(
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT, SpeechRecognizer.ERROR_AUDIO,
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS
            )) {
                assertFalse("$error", choice.offlineUnavailable(onDevice = false, error = error))
            }
            // The on-device recogniser's own errors are never this one.
            assertFalse(choice.offlineUnavailable(onDevice = true, error = 13))
        }
        // Where the online recogniser may be used there is a next step, so nothing has failed for good.
        assertFalse(PreferredRecognizer.Choice { true }.offlineUnavailable(onDevice = false, error = 13))
    }

    @Test
    fun `a change of the setting holds for a listener that is already running`() {
        var allowed = true
        val choice = PreferredRecognizer.Choice { allowed }
        assertTrue(choice.onError(onDevice = false, error = 13))
        assertFalse("allowed: the request is dropped", choice.asksOffline(onDevice = false))

        // He goes back to a stricter policy while the service lives on.
        allowed = false
        assertTrue("the next request asks for offline work again", choice.asksOffline(onDevice = false))
        assertFalse(choice.onError(onDevice = false, error = 13))
        assertTrue(choice.offlineUnavailable(onDevice = false, error = 13))
    }

    @Test
    fun `what is reported says what the phone cannot do, how to get the language and why nothing else was tried`() {
        val said = PreferredRecognizer.OFFLINE_UNAVAILABLE
        assertTrue(said.startsWith("This phone cannot turn speech into text offline in your language"))
        assertTrue(said.contains("Download your language for offline speech recognition in the phone's settings"))
        assertTrue(said.contains("The online recogniser is not used, because \"Where a model may run\" under Privacy does not allow plain hosted models."))
        assertTrue(said.endsWith(PreferredRecognizer.OFFLINE_REMEDY))
        // It names the setting and does not tell him to loosen it.
        for (urging in listOf("switch to", "choose \"Any", "turn off", "allow plain hosted models to")) {
            assertFalse(urging, said.contains(urging, ignoreCase = true))
        }
    }

    @Test
    fun `a network or server error to an offline request is reported and ends the asking`() {
        for (error in listOf(SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER)) {
            val choice = PreferredRecognizer.Choice { true }
            assertFalse("$error is still reported, not swallowed", choice.onError(onDevice = false, error = error))
            assertFalse("$error", choice.asksOffline(onDevice = false))
            assertTrue("the on-device recogniser is not given up over it", choice.allowOnDevice)
        }
        for (error in listOf(
            SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT, SpeechRecognizer.ERROR_AUDIO,
            SpeechRecognizer.ERROR_CLIENT, SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS
        )) {
            val choice = PreferredRecognizer.Choice { true }
            assertFalse(choice.onError(onDevice = false, error = error))
            assertTrue("$error says nothing about offline work", choice.asksOffline(onDevice = false))
        }
    }

    // ── His words as he said them ────────────────────────────────────────────────────

    @Test
    fun `the recogniser is asked not to mask words, with the platform's own extra`() {
        val intent = PreferredRecognizer.unmasked(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH))
        assertTrue(intent.hasExtra(RecognizerIntent.EXTRA_MASK_OFFENSIVE_WORDS))
        assertFalse(intent.getBooleanExtra(RecognizerIntent.EXTRA_MASK_OFFENSIVE_WORDS, true))
    }

    @Test
    @Config(sdk = [32])
    fun `before Android 13 there is no such request to make`() {
        val intent = PreferredRecognizer.unmasked(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH))
        assertFalse(intent.hasExtra("android.speech.extra.MASK_OFFENSIVE_WORDS"))
    }

    @Test
    fun `voice input and the wake word listener both ask for unmasked words, whichever recogniser they are on`() {
        for (hasOnDevice in listOf(true, false)) {
            asked.clear()
            given.clear()
            val engine = SpeechRecognitionEngine(context, phone(hasOnDevice))
            engine.startListening(onResult = { }, onError = { })
            idle()
            val voice = shadowOf(given.single()).lastRecognizerIntent
            assertFalse("voice input, on-device $hasOnDevice", voice.getBooleanExtra(RecognizerIntent.EXTRA_MASK_OFFENSIVE_WORDS, true))

            asked.clear()
            given.clear()
            val detector = WakeWordDetector(context, phone(hasOnDevice))
            detector.startListening { }
            idle()
            val wake = shadowOf(given.single()).lastRecognizerIntent
            assertFalse("wake word, on-device $hasOnDevice", wake.getBooleanExtra(RecognizerIntent.EXTRA_MASK_OFFENSIVE_WORDS, true))
            detector.destroy()
            engine.destroy()
        }
    }

    // ── The open microphone is known to whoever speaks ───────────────────────────────

    @Test
    fun `a listen counts as an open microphone from its start to its result, error or cancelling`() {
        val engine = SpeechRecognitionEngine(context, phone(hasOnDevice = true))
        assertFalse(OpenMicrophones.open.value)

        engine.startListening(onResult = { }, onError = { })
        idle()
        assertTrue(OpenMicrophones.open.value)
        shadowOf(given.last()).triggerOnResults(heard("open maps"))
        assertFalse("a result closes it", OpenMicrophones.open.value)

        engine.startListening(onResult = { }, onError = { })
        idle()
        assertTrue(OpenMicrophones.open.value)
        shadowOf(given.last()).triggerOnError(SpeechRecognizer.ERROR_NO_MATCH)
        assertFalse("an error closes it", OpenMicrophones.open.value)

        engine.startListening(onResult = { }, onError = { })
        idle()
        engine.cancel()
        assertFalse("cancelling closes it", OpenMicrophones.open.value)

        engine.startListening(onResult = { }, onError = { })
        idle()
        engine.destroy()
        assertFalse("so does the screen that owned it going away", OpenMicrophones.open.value)
    }

    @Test
    fun `the microphone stays open while a listen moves on to the next recogniser`() {
        val engine = SpeechRecognitionEngine(context, phone(hasOnDevice = true))
        val errors = mutableListOf<String>()

        engine.startListening(onResult = { }, onError = { errors += it })
        idle()
        // The on-device recogniser lacks the language: the listen goes on with the default one.
        shadowOf(given[0]).triggerOnError(13)
        idle()
        assertTrue(errors.isEmpty())
        assertTrue("he is still being listened to", OpenMicrophones.open.value)

        shadowOf(given[1]).triggerOnResults(heard("open maps"))
        assertFalse(OpenMicrophones.open.value)
        engine.destroy()
    }

    // ── Voice input ──────────────────────────────────────────────────────────────────

    @Test
    fun `voice input uses the on-device recogniser, which needs no asking`() {
        val engine = SpeechRecognitionEngine(context, phone(hasOnDevice = true))
        val results = mutableListOf<String>()

        engine.startListening(onResult = { results += it }, onError = { })
        idle()

        assertEquals(listOf(true), asked)
        val intent = shadowOf(given.single()).lastRecognizerIntent
        assertFalse(intent.hasExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE))
        // What was asked for before is still asked for.
        assertEquals(RecognizerIntent.LANGUAGE_MODEL_FREE_FORM, intent.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL))
        assertTrue(intent.getBooleanExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false))
        assertEquals(3, intent.getIntExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 0))

        shadowOf(given.single()).triggerOnResults(heard("open maps"))
        assertEquals(listOf("open maps"), results)
    }

    @Test
    fun `without an on-device recogniser voice input asks the default one to work offline`() {
        val engine = SpeechRecognitionEngine(context, phone(hasOnDevice = false))
        val results = mutableListOf<String>()

        engine.startListening(onResult = { results += it }, onError = { })
        idle()

        val intent = shadowOf(given.single()).lastRecognizerIntent
        assertTrue(intent.getBooleanExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false))
        assertEquals(3, intent.getIntExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 0))

        shadowOf(given.single()).triggerOnResults(heard("open maps"))
        assertEquals(listOf("open maps"), results)
    }

    @Test
    fun `when the on-device recogniser lacks the language voice input goes on with the default one`() {
        val engine = SpeechRecognitionEngine(context, phone(hasOnDevice = true))
        val results = mutableListOf<String>()
        val errors = mutableListOf<String>()

        engine.startListening(onResult = { results += it }, onError = { errors += it })
        idle()
        shadowOf(given[0]).triggerOnError(13)
        idle()

        assertEquals("the second recogniser is the default one", listOf(true, false), asked)
        assertTrue(shadowOf(given[0]).isDestroyed)
        assertTrue("the switch is not reported as an error", errors.isEmpty())
        assertTrue(shadowOf(given[1]).lastRecognizerIntent.getBooleanExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false))

        shadowOf(given[1]).triggerOnResults(heard("open maps"))
        assertEquals(listOf("open maps"), results)
    }

    @Test
    fun `when the default recogniser cannot work offline voice input stops and says so in plain words`() {
        // A phone with no on-device recogniser and no speech pack for its language, under
        // the policy the build ships with.
        val engine = SpeechRecognitionEngine(context, phone(hasOnDevice = false))
        val results = mutableListOf<String>()
        val errors = mutableListOf<String>()

        engine.startListening(onResult = { results += it }, onError = { errors += it })
        idle()
        assertTrue(shadowOf(given[0]).lastRecognizerIntent.getBooleanExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false))
        shadowOf(given[0]).triggerOnError(13)
        idle()

        // No second recogniser, no request without the offline extra: what he says goes nowhere.
        assertEquals(1, given.size)
        assertEquals(listOf(PreferredRecognizer.OFFLINE_UNAVAILABLE), errors)
        assertTrue(results.isEmpty())
        assertFalse("the microphone is closed again", OpenMicrophones.open.value)

        // The next try asks for offline work again, and a speech service that answers
        // with a network error instead is told the same.
        engine.startListening(onResult = { results += it }, onError = { errors += it })
        idle()
        assertTrue(shadowOf(given[0]).lastRecognizerIntent.getBooleanExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false))
        shadowOf(given[0]).triggerOnError(SpeechRecognizer.ERROR_NETWORK)
        assertEquals(listOf(PreferredRecognizer.OFFLINE_UNAVAILABLE, PreferredRecognizer.OFFLINE_UNAVAILABLE), errors)

        engine.startListening(onResult = { results += it }, onError = { errors += it })
        idle()
        assertTrue(shadowOf(given[0]).lastRecognizerIntent.getBooleanExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false))
        // Once the language is on the phone the same request is answered.
        shadowOf(given[0]).triggerOnResults(heard("open maps"))
        assertEquals(listOf("open maps"), results)
        engine.destroy()
    }

    @Test
    fun `on a phone whose own recogniser lacks the language and that has no speech pack the second step is the last`() {
        val engine = SpeechRecognitionEngine(context, phone(hasOnDevice = true))
        val errors = mutableListOf<String>()

        engine.startListening(onResult = { }, onError = { errors += it })
        idle()
        shadowOf(given[0]).triggerOnError(12)
        idle()
        shadowOf(given[1]).triggerOnError(13)
        idle()

        assertEquals("on-device, then the default one asked offline, and no third", listOf(true, false), asked)
        assertTrue(shadowOf(given[1]).lastRecognizerIntent.getBooleanExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false))
        assertEquals(listOf(PreferredRecognizer.OFFLINE_UNAVAILABLE), errors)
        engine.destroy()
    }

    @Test
    fun `where plain hosted models are allowed voice input goes on with the online recogniser`() {
        // A phone with no on-device recogniser and no speech pack for its language.
        val engine = SpeechRecognitionEngine(context, phone(hasOnDevice = false), cloudAllowed = { true })
        val results = mutableListOf<String>()
        val errors = mutableListOf<String>()

        engine.startListening(onResult = { results += it }, onError = { errors += it })
        idle()
        assertTrue(shadowOf(given[0]).lastRecognizerIntent.getBooleanExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false))
        shadowOf(given[0]).triggerOnError(13)
        idle()

        assertTrue("giving up the offline request is not reported as an error", errors.isEmpty())
        assertEquals(2, given.size)
        val again = shadowOf(given[1]).lastRecognizerIntent
        assertFalse("the second request does not ask for offline work", again.hasExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE))
        assertEquals(3, again.getIntExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 0))

        shadowOf(given[1]).triggerOnResults(heard("open maps"))
        assertEquals(listOf("open maps"), results)

        // It stays that way for the next thing he says.
        engine.startListening(onResult = { results += it }, onError = { errors += it })
        idle()
        assertFalse(shadowOf(given[1]).lastRecognizerIntent.hasExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE))

        // With nothing left to give up, a missing language is an ordinary error.
        shadowOf(given[1]).triggerOnError(13)
        assertEquals(2, given.size)
        assertEquals(listOf("Unknown error (13)"), errors)
    }

    @Test
    fun `where that is allowed both steps are taken in turn on a phone whose own recogniser lacks the language and that has no speech pack`() {
        val engine = SpeechRecognitionEngine(context, phone(hasOnDevice = true), cloudAllowed = { true })
        val results = mutableListOf<String>()
        val errors = mutableListOf<String>()

        engine.startListening(onResult = { results += it }, onError = { errors += it })
        idle()
        shadowOf(given[0]).triggerOnError(12)
        idle()
        shadowOf(given[1]).triggerOnError(13)
        idle()

        assertEquals(listOf(true, false, false), asked)
        assertTrue(errors.isEmpty())
        assertFalse(shadowOf(given[0]).lastRecognizerIntent.hasExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE))
        assertTrue(shadowOf(given[1]).lastRecognizerIntent.getBooleanExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false))
        assertFalse(shadowOf(given[2]).lastRecognizerIntent.hasExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE))

        shadowOf(given[2]).triggerOnResults(heard("open maps"))
        assertEquals(listOf("open maps"), results)
    }

    @Test
    fun `where that is allowed a network error to an offline request is reported, and the next request does not ask`() {
        val engine = SpeechRecognitionEngine(context, phone(hasOnDevice = false), cloudAllowed = { true })
        val errors = mutableListOf<String>()

        engine.startListening(onResult = { }, onError = { errors += it })
        idle()
        shadowOf(given.single()).triggerOnError(SpeechRecognizer.ERROR_NETWORK)

        assertEquals(listOf("Network error"), errors)
        assertEquals("the recogniser is kept", 1, given.size)

        engine.startListening(onResult = { }, onError = { errors += it })
        idle()
        assertFalse(shadowOf(given.single()).lastRecognizerIntent.hasExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE))
    }

    @Test
    fun `any other error is reported as before and the recogniser is kept`() {
        val engine = SpeechRecognitionEngine(context, phone(hasOnDevice = true))
        val errors = mutableListOf<String>()

        engine.startListening(onResult = { }, onError = { errors += it })
        idle()
        shadowOf(given.single()).triggerOnError(SpeechRecognizer.ERROR_NO_MATCH)

        assertEquals(listOf("No speech match found"), errors)
        assertEquals(1, given.size)
    }

    @Test
    fun `a phone that cannot recognise speech still says so`() {
        val engine = SpeechRecognitionEngine(context, recognizers = { _, _ -> null })
        val errors = mutableListOf<String>()

        engine.startListening(onResult = { }, onError = { errors += it })

        assertEquals(listOf("Speech recognition not available on this device"), errors)
    }

    // ── Wake word ────────────────────────────────────────────────────────────────────

    @Test
    fun `the wake word listener uses the phone's own recogniser, which needs no asking`() {
        val detector = WakeWordDetector(context, phone(hasOnDevice = true))
        var woken = 0

        detector.startListening { woken++ }
        idle()

        assertEquals(listOf(true), asked)
        assertFalse(shadowOf(given.single()).lastRecognizerIntent.hasExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE))
        assertTrue(shadowOf(given.single()).lastRecognizerIntent.getBooleanExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false))

        shadowOf(given.single()).triggerOnResults(heard(WakeWordMatcher.STOCK_PHRASES.first()))
        assertEquals(1, woken)
        detector.destroy()
    }

    @Test
    fun `without an on-device recogniser the wake word listener asks the default one to work offline`() {
        val detector = WakeWordDetector(context, phone(hasOnDevice = false))
        var woken = 0

        detector.startListening { woken++ }
        idle()

        assertTrue(shadowOf(given.single()).lastRecognizerIntent.getBooleanExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false))

        shadowOf(given.single()).triggerOnResults(heard(WakeWordMatcher.STOCK_PHRASES.first()))
        assertEquals(1, woken)
        detector.destroy()
    }

    @Test
    fun `the wake word listener goes on with the default recogniser when the on-device one lacks the language`() {
        val detector = WakeWordDetector(context, phone(hasOnDevice = true))

        detector.startListening { }
        idle()
        shadowOf(given[0]).triggerOnError(12)
        // It restarts a second after an error.
        shadowOf(Looper.getMainLooper()).idleFor(1100, TimeUnit.MILLISECONDS)

        assertEquals(listOf(true, false), asked)
        assertTrue(shadowOf(given[1]).lastRecognizerIntent.getBooleanExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false))

        // Any other error restarts with the same choice.
        shadowOf(given[1]).triggerOnError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
        shadowOf(Looper.getMainLooper()).idleFor(1100, TimeUnit.MILLISECONDS)
        assertEquals(listOf(true, false, false), asked)
        assertTrue(shadowOf(given[2]).lastRecognizerIntent.getBooleanExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false))
        detector.destroy()
    }

    @Test
    fun `the wake word listener does not send the room to a speech service when the phone cannot hear offline`() {
        val detector = WakeWordDetector(context, phone(hasOnDevice = false))
        var woken = 0
        val told = mutableListOf<Boolean>()
        detector.onHearingChanged = { told += it }

        detector.startListening { woken++ }
        idle()
        assertFalse(detector.cannotHearOffline)
        shadowOf(given[0]).triggerOnError(13)
        // It is known at once, and whoever words the notification is told.
        assertTrue(detector.cannotHearOffline)
        assertEquals(listOf(false), told)

        // Round after round asks for offline work and nothing else.
        for (round in 1..3) {
            shadowOf(Looper.getMainLooper()).idleFor(1100, TimeUnit.MILLISECONDS)
            assertEquals(round + 1, given.size)
            assertTrue(
                "round $round",
                shadowOf(given[round]).lastRecognizerIntent.getBooleanExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false)
            )
            shadowOf(given[round]).triggerOnError(if (round == 2) SpeechRecognizer.ERROR_NETWORK else 13)
        }
        assertFalse(detector.isHearing)
        assertTrue(detector.cannotHearOffline)
        assertEquals(0, woken)

        // The language is downloaded: the next round listens, and the reason is gone.
        shadowOf(Looper.getMainLooper()).idleFor(1100, TimeUnit.MILLISECONDS)
        assertTrue(shadowOf(given.last()).lastRecognizerIntent.getBooleanExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false))
        shadowOf(given.last()).triggerOnResults(heard(WakeWordMatcher.STOCK_PHRASES.first()))
        assertEquals(1, woken)
        assertTrue(detector.isHearing)
        assertFalse(detector.cannotHearOffline)

        // Stopped, it has nothing to say about why it does not hear.
        shadowOf(Looper.getMainLooper()).idleFor(1100, TimeUnit.MILLISECONDS)
        shadowOf(given.last()).triggerOnError(13)
        assertTrue(detector.cannotHearOffline)
        detector.stopListening()
        assertFalse(detector.cannotHearOffline)
        detector.destroy()
    }

    @Test
    fun `where plain hosted models are allowed the wake word listener keeps hearing on a phone whose default recogniser cannot work offline`() {
        val detector = WakeWordDetector(context, phone(hasOnDevice = false), cloudAllowed = { true })
        var woken = 0

        detector.startListening { woken++ }
        idle()
        assertTrue(shadowOf(given[0]).lastRecognizerIntent.getBooleanExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false))
        shadowOf(given[0]).triggerOnError(13)
        shadowOf(Looper.getMainLooper()).idleFor(1100, TimeUnit.MILLISECONDS)

        // The next round asks the same recogniser without the offline request, and hears.
        assertEquals(2, given.size)
        assertFalse(shadowOf(given[1]).lastRecognizerIntent.hasExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE))
        shadowOf(given[1]).triggerOnResults(heard(WakeWordMatcher.STOCK_PHRASES.first()))
        assertEquals(1, woken)

        // And every round after it.
        shadowOf(Looper.getMainLooper()).idleFor(1100, TimeUnit.MILLISECONDS)
        assertFalse(shadowOf(given[2]).lastRecognizerIntent.hasExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE))
        assertFalse("there was a next step, so nothing is wrong", detector.cannotHearOffline)
        detector.destroy()
    }

    // ── Who decides ──────────────────────────────────────────────────────────────────

    @Test
    fun `every listener of the app is built with the setting, and none with leave of its own`() {
        val service = java.io.File("src/main/java/com/opendroid/ai/core/service/OpenDroidService.kt").readText()
        assertTrue(service.contains("val cloudSpeechAllowed = { PreferredRecognizer.cloudAllowed(lastConfig) }"))
        assertTrue(service.contains("WakeWordDetector(this, cloudAllowed = cloudSpeechAllowed)"))
        assertTrue(service.contains("SpeechRecognitionEngine(this, cloudAllowed = cloudSpeechAllowed)"))
        val chat = java.io.File("src/main/java/com/opendroid/ai/ui/screens/ChatScreen.kt").readText()
        assertTrue(chat.contains("SpeechRecognitionEngine(context, cloudAllowed = { PreferredRecognizer.cloudAllowed(configNow) })"))
        // Nothing else in the app makes a recogniser, and none is made without the setting.
        val makers = java.io.File("src/main/java/com/opendroid/ai").walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filter { file ->
                val text = file.readText()
                text.contains("SpeechRecognitionEngine(") || text.contains("WakeWordDetector(") ||
                    text.contains("createSpeechRecognizer(") || text.contains("RecognizerIntent.ACTION_")
            }
            .map { it.name }.toSet()
        assertEquals(
            setOf("OpenDroidService.kt", "ChatScreen.kt", "PreferredRecognizer.kt", "SpeechRecognitionEngine.kt", "WakeWordDetector.kt", "AndroidOnDeviceHearing.kt"),
            makers
        )
        // Her ears' fallback takes only the recogniser that stays on the phone, whatever the setting:
        // it never asks the default one to stay offline and never goes on to it.
        val ears = java.io.File("src/main/java/com/opendroid/ai/core/life/ears/AndroidOnDeviceHearing.kt").readText()
        assertTrue(ears.contains("PreferredRecognizer.create(context, allowOnDevice = true)"))
        assertTrue(ears.contains("if (handle == null || !handle.onDevice) {\n                handle?.recognizer?.destroy()"))
        assertFalse(ears.contains("createSpeechRecognizer("))
        assertFalse(ears.contains("preferOffline("))
        assertFalse(ears.contains("cloudAllowed"))
        for (file in listOf(service, chat)) {
            assertFalse(file.contains("SpeechRecognitionEngine(this)"))
            assertFalse(file.contains("SpeechRecognitionEngine(context)"))
            assertFalse(file.contains("WakeWordDetector(this)"))
            assertFalse(file.contains("cloudAllowed = { true }"))
        }
    }

    @Test
    fun `a listen that could not start offline is not left silent by the service`() {
        val service = java.io.File("src/main/java/com/opendroid/ai/core/service/OpenDroidService.kt").readText()
        assertTrue(service.contains("if (error == PreferredRecognizer.OFFLINE_UNAVAILABLE) textToSpeechEngine.speak(error)"))
        // Both listens of the service report it: the one for a request and the one for an answer.
        assertEquals(2, Regex("sayWhyNothingWasHeard\\(error\\)").findAll(service).count())
    }
}
