package com.opendroid.ai.core.voice

import android.content.Context
import android.os.Bundle
import android.os.Looper
import android.speech.SpeechRecognizer
import androidx.test.core.app.ApplicationProvider
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSpeechRecognizer

/**
 * The detector itself says whether the wake phrases are being heard, and the permanent
 * notification is worded from that. It is true only once a recogniser has listened, and
 * false again when the detector is stopped, when the microphone is refused, and on a
 * phone that has no recogniser: none of which shows in the settings.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WakeWordDetectorHearingTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    // The recognisers the detector was handed, one per round, in order.
    private val given = mutableListOf<SpeechRecognizer>()
    private var phoneHasRecognizer = true

    /** Stands in for the phone: hands out a recogniser, or none when the phone has none. */
    private val phone: (Context, Boolean) -> PreferredRecognizer.Handle? = { ctx, _ ->
        if (phoneHasRecognizer) {
            PreferredRecognizer.Handle(SpeechRecognizer.createSpeechRecognizer(ctx).also { given += it }, onDevice = false)
        } else {
            null
        }
    }

    // What the detector reported, in order.
    private val told = mutableListOf<Boolean>()

    private fun detector() = WakeWordDetector(context, phone).also { it.onHearingChanged = { hearing -> told += hearing } }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** A round has ended: the next one starts a second later. */
    private fun nextRound() = shadowOf(Looper.getMainLooper()).idleFor(1100, TimeUnit.MILLISECONDS)

    private fun ready() = shadowOf(given.last()).triggerOnReadyForSpeech(Bundle())

    private fun fails(error: Int) = shadowOf(given.last()).triggerOnError(error)

    private fun heard(text: String) = Bundle().apply {
        putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(text))
    }

    @After
    fun tearDown() {
        ShadowSpeechRecognizer.reset()
    }

    @Test
    fun `it hears only once a recogniser has listened, and stays so from one round to the next`() {
        val detector = detector()
        assertFalse(detector.isHearing)

        detector.startListening { }
        idle()
        // Started, and nothing has listened yet.
        assertFalse(detector.isHearing)
        assertEquals(emptyList<Boolean>(), told)

        ready()
        assertTrue(detector.isHearing)
        assertEquals(listOf(true), told)

        // Silence ends the round. The loop goes on, and so does the hearing.
        fails(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
        assertTrue(detector.isHearing)
        nextRound()
        assertEquals(2, given.size)
        ready()
        fails(SpeechRecognizer.ERROR_NO_MATCH)
        nextRound()
        assertTrue(detector.isHearing)
        // Told once, not once a round.
        assertEquals(listOf(true), told)
        detector.destroy()
    }

    @Test
    fun `a recogniser that reports silence without ever saying it was ready has listened all the same`() {
        val detector = detector()
        detector.startListening { }
        idle()

        fails(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)

        assertTrue(detector.isHearing)
        detector.destroy()
    }

    @Test
    fun `while the detector is stopped nothing is heard, and it says so at once`() {
        val detector = detector()
        var woken = 0
        // What the service does when the phrase is heard: it stops the detector to take the command down.
        detector.startListening {
            woken++
            detector.stopListening()
        }
        idle()
        ready()
        assertTrue(detector.isHearing)

        shadowOf(given.last()).triggerOnResults(heard(WakeWordMatcher.STOCK_PHRASES.first()))

        assertEquals(1, woken)
        assertFalse(detector.isHearing)
        assertEquals(listOf(true, false), told)

        // The command is done and the detector is started again: heard again once a round listens.
        detector.startListening { }
        idle()
        assertFalse(detector.isHearing)
        ready()
        assertTrue(detector.isHearing)
        assertEquals(listOf(true, false, true), told)
        detector.destroy()
    }

    @Test
    fun `without the microphone nothing is heard, and it is once he grants it, with no setting touched`() {
        val detector = detector()
        detector.startListening { }
        idle()

        // Every round ends at once: the recogniser may not use the microphone.
        repeat(3) {
            fails(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS)
            assertFalse(detector.isHearing)
            nextRound()
        }
        assertEquals(emptyList<Boolean>(), told)

        // He grants it on the permissions screen. The round that is running listens.
        ready()
        assertTrue(detector.isHearing)
        assertEquals(listOf(true), told)
        detector.destroy()
    }

    @Test
    fun `on a phone with no recogniser nothing is ever heard`() {
        phoneHasRecognizer = false
        val detector = detector()

        detector.startListening { }
        idle()
        repeat(3) { nextRound() }

        assertTrue(given.isEmpty())
        assertFalse(detector.isHearing)
        assertEquals(emptyList<Boolean>(), told)
        detector.destroy()
    }

    @Test
    fun `one round that stumbles between good ones is not the room going unheard, two in a row are`() {
        val detector = detector()
        detector.startListening { }
        idle()
        ready()
        fails(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
        nextRound()

        // The recogniser is busy once, on a restart.
        fails(SpeechRecognizer.ERROR_RECOGNIZER_BUSY)
        assertTrue(detector.isHearing)
        nextRound()
        ready()
        assertTrue(detector.isHearing)
        assertEquals(listOf(true), told)

        // Two rounds in a row that never listened: now it is not hearing, and says so.
        fails(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
        nextRound()
        fails(SpeechRecognizer.ERROR_AUDIO)
        nextRound()
        assertTrue(detector.isHearing)
        fails(SpeechRecognizer.ERROR_AUDIO)
        assertFalse(detector.isHearing)
        assertEquals(listOf(true, false), told)

        // And it hears again as soon as a round listens.
        nextRound()
        ready()
        assertTrue(detector.isHearing)
        assertEquals(listOf(true, false, true), told)
        detector.destroy()
    }

    @Test
    fun `a speech service that opens the microphone and then says it cannot work offline is not hearing, and the reason stays`() {
        // The detector is built without leave for the online recogniser, as the service
        // builds it under every policy but "Any model".
        val detector = detector()
        detector.startListening { }
        idle()

        // Round one: the service reports ready, and then answers the offline request.
        ready()
        fails(SpeechRecognizer.ERROR_NETWORK)
        assertTrue(detector.cannotHearOffline)
        // One such round could be a stumble. The second in a row is the room going unheard.
        nextRound()
        ready()
        fails(13)
        assertFalse(detector.isHearing)
        assertTrue(detector.cannotHearOffline)
        val settled = told.size

        // From then on nothing changes, round after round: "ready" proves nothing while
        // every round ends the same way, and the notification is not built again.
        repeat(4) { round ->
            nextRound()
            ready()
            assertFalse("round $round, ready", detector.isHearing)
            assertTrue("round $round, ready", detector.cannotHearOffline)
            fails(if (round % 2 == 0) SpeechRecognizer.ERROR_SERVER else 12)
            assertFalse("round $round", detector.isHearing)
            assertTrue("round $round", detector.cannotHearOffline)
        }
        assertEquals(settled, told.size)
        // What the permanent notification is worded from: not listening, and why.
        val shown = com.opendroid.ai.core.service.ServiceNotificationText.of(
            herName = "Yume",
            listening = detector.isHearing,
            phrases = detector.phrases,
            cannotHearOffline = detector.cannotHearOffline
        )
        assertEquals(com.opendroid.ai.core.service.ServiceNotificationText.WAKE_OFFLINE_UNAVAILABLE_LINE, shown.line)

        // The offline language is downloaded. Ready still proves nothing; a round that
        // listens to its end does, and the reason is gone with it.
        nextRound()
        ready()
        assertFalse(detector.isHearing)
        fails(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
        assertTrue(detector.isHearing)
        assertFalse(detector.cannotHearOffline)
        detector.destroy()
    }

    @Test
    fun `one such answer between good rounds is a stumble, and the next round that listens takes the reason back`() {
        val detector = detector()
        detector.startListening { }
        idle()
        ready()
        fails(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
        nextRound()

        ready()
        fails(SpeechRecognizer.ERROR_SERVER)
        assertTrue(detector.isHearing)
        assertTrue(detector.cannotHearOffline)

        nextRound()
        ready()
        // Not taken back by the microphone opening, only by a round that came to its end.
        assertTrue(detector.cannotHearOffline)
        fails(SpeechRecognizer.ERROR_NO_MATCH)
        assertTrue(detector.isHearing)
        assertFalse(detector.cannotHearOffline)

        // Words coming back take it back as well.
        nextRound()
        ready()
        fails(13)
        assertTrue(detector.cannotHearOffline)
        nextRound()
        shadowOf(given.last()).triggerOnResults(heard("nothing like the phrase"))
        assertTrue(detector.isHearing)
        assertFalse(detector.cannotHearOffline)
        detector.destroy()
    }

    @Test
    fun `a round that handed over words has heard the room, whatever error ends it`() {
        val detector = detector()
        detector.startListening { }
        idle()

        // Some speech services write the first words down on the phone and want the
        // network for the rest. The wake phrase is matched on those first words.
        repeat(3) { round ->
            ready()
            shadowOf(given.last()).triggerOnPartialResults(heard("nothing like the phrase"))
            fails(SpeechRecognizer.ERROR_NETWORK)
            assertTrue("round $round", detector.isHearing)
            assertFalse("round $round", detector.cannotHearOffline)
            nextRound()
        }
        // Told once that it hears, and nothing after that.
        assertEquals(listOf(true), told)

        // A partial result with no words in it says no more than "ready" does.
        ready()
        fails(13)
        nextRound()
        ready()
        fails(13)
        assertFalse(detector.isHearing)
        assertTrue(detector.cannotHearOffline)
        nextRound()
        shadowOf(given.last()).triggerOnPartialResults(heard(""))
        assertFalse(detector.isHearing)
        assertTrue(detector.cannotHearOffline)
        shadowOf(given.last()).triggerOnPartialResults(Bundle())
        assertFalse(detector.isHearing)
        assertTrue(detector.cannotHearOffline)
        detector.destroy()
    }

    @Test
    fun `a detector that is destroyed hears nothing and tells nobody any more`() {
        val detector = detector()
        detector.startListening { }
        idle()
        ready()
        assertEquals(listOf(true), told)

        detector.destroy()

        assertFalse(detector.isHearing)
        // The service it reported to is going away with it: no notification is posted after that.
        assertEquals(listOf(true), told)
    }
}
