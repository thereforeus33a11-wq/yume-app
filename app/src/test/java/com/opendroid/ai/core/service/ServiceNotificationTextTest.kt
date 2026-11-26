package com.opendroid.ai.core.service

import com.opendroid.ai.core.voice.WakeWordMatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The permanent notification carries her name when she is the one who talks, and then
 * it says only what is true: which wake phrases are listened for while they are, and
 * otherwise that the app is running. A build that runs as stock keeps the stock text.
 */
class ServiceNotificationTextTest {

    @Test
    fun `a build that runs as stock keeps the stock notification word for word`() {
        val stock = ServiceNotificationText.of(herName = null, listening = true, phrases = WakeWordMatcher.STOCK_PHRASES)
        assertEquals("OpenDroid Active", stock.title)
        assertEquals("Listening for wake word 'OpenDroid'", stock.line)
        assertEquals(stock, ServiceNotificationText.of(herName = null, listening = false, phrases = emptyList()))
    }

    @Test
    fun `with her on it is titled with her name and names the phrases that are really listened for`() {
        val phrases = WakeWordMatcher.resolve("", personaEnabled = true)
        val text = ServiceNotificationText.of(herName = "Yume", listening = true, phrases = phrases)

        assertEquals("Yume", text.title)
        assertEquals("The phone's microphone listens for \"hey yume\", \"hey yumi\", \"hey yumei\" and ${phrases.size - 3} more", text.line)
        // Opened, the notification names every one of them.
        for (phrase in phrases) assertTrue(phrase, text.full.contains("\"$phrase\""))
        assertFalse(text.title.contains("OpenDroid"))
        assertFalse(text.line.contains("OpenDroid"))
    }

    @Test
    fun `the owner's own phrases are named along with the built-in ones they are added to`() {
        val heard = WakeWordMatcher.resolve("oi kisaragi, wake up", personaEnabled = true)
        val text = ServiceNotificationText.of(herName = "Yume", listening = true, phrases = heard)
        // His phrases never take a built-in one away, so both are listened for and both are named.
        assertTrue(text.full.contains("\"oi kisaragi\""))
        assertTrue(text.full.contains("\"wake up\""))
        assertTrue(text.full.contains("\"hey yume\""))
        assertTrue(text.line, text.line.endsWith(" and ${heard.size - 3} more"))
    }

    @Test
    fun `when nothing is listened for it says only that the app is running`() {
        val phrases = WakeWordMatcher.resolve("", personaEnabled = true)
        // The floating button is on, a command is being taken down, the microphone is
        // not granted or the phone has no recogniser: the detector says it hears nothing.
        val idle = ServiceNotificationText.of(herName = "Yume", listening = false, phrases = phrases)
        assertEquals("Yume", idle.title)
        assertEquals("The app is running.", idle.line)
        assertEquals(idle.line, idle.full)
        assertFalse(idle.full.contains("hey yume"))
        // No phrases means there is nothing it could be listening for.
        assertEquals("The app is running.", ServiceNotificationText.of("Yume", listening = true, phrases = emptyList()).line)
    }

    @Test
    fun `the service words it from what the detector hears, and builds it again when that or her card changes`() {
        val service = java.io.File("src/main/java/com/opendroid/ai/core/service/OpenDroidService.kt").readText()
        val build = service.substringAfter("private fun createNotification(): Notification {")
            .substringBefore("private fun refreshNotification()")
        // Not worked out from the settings and the permission as they stood at some earlier moment.
        assertTrue(build.contains("listening = detector?.isHearing == true"))
        assertFalse(build.contains("RECORD_AUDIO"))
        assertFalse(build.contains("showFloatingButton"))
        // Built again whenever the detector starts or stops hearing: a command being taken
        // down, the microphone granted later, a phone with no recogniser.
        assertTrue(service.contains("wakeWordDetector.onHearingChanged = { refreshNotification() }"))
        // And whenever a card is saved or removed, which touches no setting.
        assertTrue(service.contains("settingsRepository.llmConfig.combine(persona.active) { config, _ -> config }.collectLatest { config ->"))
    }

    @Test
    fun `before the settings are read it carries the app's name and claims nothing`() {
        val text = ServiceNotificationText.starting("OpenDroid")
        assertEquals("OpenDroid", text.title)
        // No line at all: neither her wording on a build that will run as stock, nor
        // the stock line about listening under her name.
        assertEquals("", text.line)
        assertEquals("", text.full)
    }

    @Test
    fun `a build that runs as stock says so too when the wake word cannot be heard offline`() {
        // Stock went on to the online recogniser here and this build does not. Left as
        // "Listening for wake word 'OpenDroid'", the notification would claim a listening
        // that is not happening, and nothing else would tell him why saying it does nothing.
        val phrases = WakeWordMatcher.STOCK_PHRASES
        val text = ServiceNotificationText.of(herName = null, listening = false, phrases = phrases, cannotHearOffline = true)

        assertEquals("OpenDroid Active", text.title)
        assertEquals(ServiceNotificationText.WAKE_OFFLINE_UNAVAILABLE_LINE, text.line)
        assertTrue(text.full.startsWith(text.line))
        assertTrue(text.full.endsWith(com.opendroid.ai.core.voice.PreferredRecognizer.OFFLINE_REMEDY))
        assertFalse(text.full.contains("Listening for"))

        // In every other case the stock notification stands word for word: while a round
        // listens, and while nothing is listened for and no such reason was reported.
        assertEquals(
            ServiceNotificationText.STOCK,
            ServiceNotificationText.of(herName = null, listening = true, phrases = phrases, cannotHearOffline = true)
        )
        assertEquals(
            ServiceNotificationText.STOCK,
            ServiceNotificationText.of(herName = null, listening = false, phrases = phrases, cannotHearOffline = false)
        )
        assertEquals(
            ServiceNotificationText.STOCK,
            ServiceNotificationText.of(herName = null, listening = false, phrases = emptyList(), cannotHearOffline = true)
        )
    }

    @Test
    fun `when the wake phrases go unheard because the phone cannot hear offline it says so and how to change that`() {
        val phrases = WakeWordMatcher.resolve("", personaEnabled = true)
        val text = ServiceNotificationText.of(herName = "Yume", listening = false, phrases = phrases, cannotHearOffline = true)

        assertEquals("Yume", text.title)
        assertEquals(
            "Not listening for the wake phrases: this phone cannot turn speech into text offline in your language.",
            text.line
        )
        // Opened, it says how the offline language is got and why the online recogniser is not used.
        assertTrue(text.full.startsWith(text.line))
        assertTrue(text.full.endsWith(com.opendroid.ai.core.voice.PreferredRecognizer.OFFLINE_REMEDY))
        assertFalse(text.full.contains("Listening for"))

        // Once a round has listened again the reason is gone, whatever was reported before.
        val heard = ServiceNotificationText.of(herName = "Yume", listening = true, phrases = phrases, cannotHearOffline = true)
        assertTrue(heard.line.startsWith("The phone's microphone listens for \"hey yume\""))
        // With nothing to listen for there is nothing that goes unheard.
        assertEquals("The app is running.", ServiceNotificationText.of("Yume", false, emptyList(), cannotHearOffline = true).line)
        // The service hands over what the detector says.
        val service = java.io.File("src/main/java/com/opendroid/ai/core/service/OpenDroidService.kt").readText()
        assertTrue(service.contains("cannotHearOffline = detector?.cannotHearOffline == true"))
    }
}
