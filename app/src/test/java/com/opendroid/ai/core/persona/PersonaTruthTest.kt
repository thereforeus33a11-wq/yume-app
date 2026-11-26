package com.opendroid.ai.core.persona

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the phone did is told straight, whoever says it. These are the results the action
 * handlers really produce, and lines she might say about them: a line that keeps every
 * fact passes, a line that loses, changes or adds one does not.
 */
class PersonaTruthTest {

    private fun keeps(exact: String, line: String, success: Boolean = true) =
        PersonaTruth.keepsFacts(exact, line, success)

    private fun assertKept(exact: String, line: String, success: Boolean = true) =
        assertTrue("\"$line\" should pass for \"$exact\"", keeps(exact, line, success))

    private fun assertRefused(exact: String, line: String, success: Boolean = true) =
        assertFalse("\"$line\" should not pass for \"$exact\"", keeps(exact, line, success))

    @Test
    fun `plain results in her words`() {
        assertKept("Alarm set for 7:30 AM", "alarm is set. 7:30 am. dont be late")
        assertRefused("Alarm set for 7:30 AM", "alarm is set. 8:30 am")
        assertRefused("Alarm set for 7:30 AM", "alarm is set. 7:30 pm")

        assertKept("Message sent to Mom", "told mom")
        assertRefused("Message sent to Mom", "told her")

        assertKept("Volume set to 40%", "volume at 40. happy now")
        assertRefused("Volume set to 40%", "volume at 60")
        assertRefused("Volume set to 40%", "volume is up")

        assertKept("Couldn't send the message to Mom. Try again?", "didnt reach mom. try again", success = false)
        assertRefused("Couldn't send the message to Mom. Try again?", "sent it to mom", success = false)
        assertRefused("Couldn't send the message to Mom. Try again?", "it didnt go", success = false)
    }

    // ── Numbers ──────────────────────────────────────────────────────────────────────

    @Test
    fun `a time is kept however she writes its digits`() {
        val exact = "Your alarm is set for 7:30 AM!"
        assertKept(exact, "alarm at 7:30 am. dont oversleep")
        assertKept(exact, "alarm. 7 30 am")
        assertKept(exact, "730 am. alarm is set")
        assertKept(exact, "7.30 am. get up when it rings")
        assertKept(exact, "ALARM AT 7:30 AM")
    }

    @Test
    fun `a different time, or the same digits inside another number, is refused`() {
        val exact = "Your alarm is set for 7:30 AM!"
        assertRefused(exact, "alarm at 8:30 am")
        assertRefused(exact, "alarm at 7:35 am")
        assertRefused(exact, "alarm at 17:30 am")
        assertRefused(exact, "alarm at 7:305 am")
        assertRefused(exact, "alarm at 7 for 30 minutes am")
        assertRefused(exact, "alarm at half seven am")
        assertRefused(exact, "alarm is set. am")
    }

    @Test
    fun `morning is not evening`() {
        val exact = "Your alarm is set for 7:30 AM!"
        assertRefused(exact, "alarm at 7:30 pm")
        assertRefused(exact, "alarm at 7:30")
    }

    @Test
    fun `a percentage and a count are kept as the same number`() {
        assertKept("Done! Brightness is set to 40%.", "brightness 40%. there")
        assertKept("Done! Brightness is set to 40%.", "brightness at 40 percent")
        assertKept("Media volume set to 40%.", "volume. 40")
        assertKept("Timer's running! 600 seconds.", "timer is running. 600 seconds")
        assertKept("2+2 = 4", "2+2 is 4. obviously")

        assertRefused("Done! Brightness is set to 40%.", "brightness at 45")
        assertRefused("Done! Brightness is set to 40%.", "brightness at 400")
        assertRefused("Done! Brightness is set to 40%.", "brightness at 4")
        assertRefused("Done! Brightness is set to 40%.", "brightness is set")
        assertRefused("Timer's running! 600 seconds.", "timer. 10 minutes")
        assertRefused("Timer's running! 600 seconds.", "timer. ten minutes")
    }

    @Test
    fun `a decimal point stays where it is and a thousands comma may go`() {
        assertKept("Volume set to 3.5", "volume 3.5")
        assertRefused("Volume set to 3.5", "volume 35")
        assertKept("Dismissed 1,250 notifications.", "1250 notifications gone", success = true)
        assertKept("Dismissed 1,250 notifications.", "1,250 notifications. gone")
        assertRefused("Dismissed 1,250 notifications.", "125 notifications gone")
    }

    @Test
    fun `a point or a blank put into a whole number makes another number`() {
        assertKept("Timer set for 15 minutes", "timer. 15 minutes")
        assertRefused("Timer set for 15 minutes", "timer. 1.5 minutes")
        assertRefused("Timer set for 15 minutes", "timer. 1,5 minutes")
        assertRefused("Timer set for 15 minutes", "timer. 1 5 minutes")
        assertRefused("Timer set for 15 minutes", "timer. 1:5 minutes")
        assertKept("Paid 1250 to the shop", "paid the shop 1250")
        assertRefused("Paid 1250 to the shop", "paid the shop 12.50")
        assertRefused("Paid 1250 to the shop", "paid the shop 1.250")
        // Where the result has a break, it stays where it is.
        assertRefused("Dismissed 1,250 notifications.", "12,50 notifications gone")
        assertRefused("Your alarm is set for 7:30 AM!", "alarm at 73:0 am")
        // A decimal point stays a point or a comma.
        assertKept("Volume set to 3.5", "volume 3,5")
        assertRefused("Volume set to 3.5", "volume 3 5")
        assertRefused("Volume set to 3.5", "volume 3:5")
    }

    @Test
    fun `two numbers in two sentences are not read as one`() {
        val exact = "Your alarm is set for 7:30 AM!"
        // "7. 30" is a seven and a thirty, not half past seven.
        assertRefused(exact, "alarm at 7. 30 minutes from now am")
        val both = "Your alarm is set for 7:30 AM!. Media volume set to 40%."
        assertKept(both, "alarm at 7:30 am. volume 40")
        assertKept(both, "volume 40. alarm at 7 30 am")
        assertRefused(both, "alarm at 7:30 am. volume 4")
    }

    @Test
    fun `she adds no number of her own`() {
        assertRefused("Your alarm is set for 7:30 AM!", "alarm at 7:30 am. that is 5 hours of sleep. baka")
        assertRefused("Message sent to Mom!", "sent mom 3 messages")
        assertRefused("Flashlight's on!", "light is on. 2 easy")
        // Saying the same number twice adds nothing.
        assertKept("Your alarm is set for 7:30 AM!", "7:30 am. yes, 7:30 am. alarm is set")
    }

    // ── Names and quoted words ───────────────────────────────────────────────────────

    @Test
    fun `the name of a person is kept, in whatever case she types`() {
        assertKept("Message sent to Mom!", "sent it to mom")
        assertKept("Message sent to Mom!", "moms got it now")
        assertKept("Sent your message to Rio Tanaka!", "told rio tanaka")
        assertKept("Video call to Kenji is starting!", "calling kenji. video")

        assertRefused("Message sent to Mom!", "sent. she will read it")
        assertRefused("Message sent to Mom!", "sent it to dad")
        assertRefused("Sent your message to Rio Tanaka!", "told rio")
        assertRefused("Video call to Kenji is starting!", "the call is starting")
    }

    @Test
    fun `the name of an app is kept`() {
        assertKept("Message sent to Mom on Telegram!", "told mom on telegram")
        assertRefused("Message sent to Mom on Telegram!", "told mom")
        assertRefused("Message sent to Mom on Telegram!", "told mom on whatsapp")
        assertKept("Opened Telegram chat with Kenji!", "telegram chat with kenji is open")
        assertRefused("Opened Telegram chat with Kenji!", "telegram is open")
    }

    @Test
    fun `a word that only opens a sentence is not a name, unless it is written like one`() {
        // "Music", "Done", "Brightness" are capitalised by grammar alone.
        assertKept("Music paused!", "paused")
        assertKept("Done! Brightness is set to 40%.", "40%. there")
        // A capital inside the word, or all capitals, marks a name wherever it stands.
        assertKept("WhatsApp is open!", "whatsapp is open")
        assertRefused("WhatsApp is open!", "its open")
        assertKept("Sent SMS to Nene!", "sms sent to nene")
        assertRefused("Sent SMS to Nene!", "texted nene")
    }

    @Test
    fun `a name that opens the result is still a name`() {
        // The app's name is the first word of what opening it reports.
        assertKept("Spotify is open!", "spotify is open")
        assertRefused("Spotify is open!", "netflix is open")
        assertRefused("Spotify is open!", "its open")
        assertKept("Telegram is open!", "telegram. open")
        assertRefused("Telegram is open!", "whatsapp is open")
        assertKept("Bluetooth turned off!", "bluetooth is off")
        assertRefused("Bluetooth turned off!", "wifi is off")
        assertKept("Uber isn't installed, but I opened the website for you!", "no uber app. the website is open")
        assertRefused("Uber isn't installed, but I opened the website for you!", "no ola app. the website is open")
        // In a later sentence of a joined summary too.
        assertKept("Flashlight's on!. Spotify is open!", "light is on. spotify is open")
        assertRefused("Flashlight's on!. Spotify is open!", "light is on. netflix is open")
    }

    @Test
    fun `what is said to be open is kept even when nothing marks it as a name`() {
        // The handler repeats the app's name the way the command gave it.
        assertKept("spotify is open!", "spotify is open")
        assertRefused("spotify is open!", "netflix is open")
        assertKept("google maps is open!", "google maps is open")
        assertRefused("google maps is open!", "maps is open")
        // A common word that names the app is still what was opened.
        assertKept("Notes is open!", "notes is open")
        assertRefused("Notes is open!", "its open")
        assertKept("Browser is open!", "browser is open")
        assertRefused("Browser is open!", "netflix is open")
        assertKept("Your email is open!", "email is open")
        assertRefused("Your email is open!", "its open")
        assertKept("zomato isn't installed — taking you to the Play Store!", "no zomato. play store instead")
        assertRefused("zomato isn't installed — taking you to the Play Store!", "no swiggy. play store instead")
    }

    @Test
    fun `the common words a result opens with are not names`() {
        assertKept("Music paused!", "paused")
        assertKept("Screenshot taken!", "got it")
        assertKept("Photo saved!", "saved it")
        assertKept("Clipboard cleared!", "cleared")
        assertKept("Ringer is on silent now!", "silent now")
        assertKept("Skipped to the next song!", "next one")
        assertKept("Here's your calendar for today.", "your calendar. today")
    }

    @Test
    fun `the pronoun I is not a name`() {
        assertKept(
            "Amazon isn't installed, but I opened the search in your browser!",
            "no amazon app. the search is open in your browser"
        )
    }

    @Test
    fun `quoted words are kept as they are`() {
        assertKept("Got it! Note 'Buy milk' saved.", "wrote it down. buy milk")
        assertKept("Got it! Note 'Buy milk' saved.", "note saved: 'Buy milk'")
        assertRefused("Got it! Note 'Buy milk' saved.", "wrote it down. buy bread")
        assertRefused("Got it! Note 'Buy milk' saved.", "wrote it down")
        assertKept("Copied to clipboard: \"gate code is blue\"", "copied. gate code is blue")
        assertRefused("Copied to clipboard: \"gate code is blue\"", "copied the gate code")
    }

    @Test
    fun `an apostrophe inside a word is not a quotation mark`() {
        // She types without apostrophes; the note's title is still all there.
        assertKept("Got it! Note 'Mom's birthday' saved.", "note saved. moms birthday")
        assertRefused("Got it! Note 'Mom's birthday' saved.", "note saved")
        // Nothing here is quoted at all.
        assertKept("Flashlight's on!", "light is on. happy")
        assertKept("Couldn't play that right now. Try again?", "didnt play. try again", success = false)
    }

    // ── On and off, worked and failed ────────────────────────────────────────────────

    @Test
    fun `on is not told as off, nor paused as resumed`() {
        assertKept("Flashlight's on!", "flashlight. there")
        assertRefused("Flashlight's on!", "light is off now")
        assertKept("Bluetooth turned off!", "bluetooth is off")
        assertRefused("Bluetooth turned off!", "bluetooth on")
        assertKept("Do Not Disturb is on.", "do not disturb is on")
        assertRefused("Music paused!", "resumed it")
        assertKept("Skipped to the next song!", "next one")
        assertRefused("Skipped to the next song!", "back to the previous one")
    }

    @Test
    fun `something that worked is not told as failed`() {
        val exact = "Your alarm is set for 7:30 AM!"
        assertRefused(exact, "7:30 am. it failed")
        assertRefused(exact, "7:30 am. didnt work")
        assertRefused(exact, "7:30 am. did not work")
        assertRefused(exact, "7:30 am. error")
        assertRefused(exact, "7:30 am. it broke")
        // A plain "not" is hers to use.
        assertKept(exact, "alarm is set for 7:30 am. do not be late")
    }

    @Test
    fun `something that failed is told as failed`() {
        assertKept("Couldn't play that right now. Try again?", "didnt play. try again", success = false)
        assertKept("Couldn't play that right now. Try again?", "muri. it wont play", success = false)
        assertRefused("Couldn't play that right now. Try again?", "playing it now", success = false)
        assertRefused("Couldn't play that right now. Try again?", "done", success = false)

        val unverified = "The music app opened, but playback could not be verified."
        assertKept(unverified, "it opened but i cant tell if its playing", success = false)
        assertRefused(unverified, "music is playing", success = false)

        assertKept("App 'tiktok' not installed.", "muri. tiktok is not installed", success = false)
        assertRefused("App 'tiktok' not installed.", "its not installed", success = false)
    }

    @Test
    fun `a result that is not done keeps its quoted words and a word that says so`() {
        // This check cannot tell a step that waits on him from one that failed: both reach
        // it as not worked. That is why the loop never puts a hand-over to her at all (see
        // ReportResultTest). What it does hold of such a text is what it holds of any other.
        val exact = "I opened the calendar with your reminder 'Dentist'; please review it and save to set it."
        assertKept(exact, "calendar is open with dentist. not saved yet. you do it", success = false)
        assertRefused(exact, "calendar is open. not saved yet. you do it", success = false)
        assertRefused(exact, "reminder dentist is set", success = false)
    }

    @Test
    fun `a failure that names what it could not read keeps all of it`() {
        val exact = "Could not understand time 'half past'. Try formats like '5 am', '7:30', or '14:00'"
        assertKept(exact, "couldnt read 'half past'. say it like 5 am, 7:30 or 14:00", success = false)
        assertRefused(exact, "couldnt read the time. say it like 5 am", success = false)
    }

    // ── The line itself ──────────────────────────────────────────────────────────────

    @Test
    fun `an empty line, a lone full stop or a line that is too long is refused`() {
        assertRefused("Message sent to Mom!", "")
        assertRefused("Message sent to Mom!", "   ")
        assertRefused("Message sent to Mom!", ".")
        assertRefused("Message sent to Mom!", "sent to mom. " + "so there ".repeat(40))
        assertKept("Message sent to Mom!", "sent to mom. " + "so there ".repeat(20).trim())
    }

    @Test
    fun `chat-model habits are cleaned off before the line is judged`() {
        assertEquals("sent it to mom", PersonaTruth.checkedLine("Message sent to Mom!", "Yume: \"sent it to mom\"", true))
        // A gesture she typed is not taken out of her line: it stays as written and the
        // spoken copy skips it. The facts are judged all the same.
        assertEquals(
            "*smirks* sent it to mom",
            PersonaTruth.checkedLine("Message sent to Mom!", "*smirks* sent it to mom", true)
        )
        assertEquals("it did not send", PersonaTruth.checkedLine("Message failed to send", "it did *not* send", false))
    }

    @Test
    fun `a result line never carries a command`() {
        assertEquals("sent to mom", PersonaTruth.tidy("sent to mom\n>> call mom"))
        assertEquals("sent to mom", PersonaTruth.checkedLine("Message sent to Mom!", "sent to mom\n>> call mom", true))
        assertEquals("", PersonaTruth.tidy(">> call mom"))
        assertNull(PersonaTruth.checkedLine("Message sent to Mom!", ">> text mom: hi", true))
        // A marker hidden behind a name label is still a marker.
        assertEquals("", PersonaTruth.tidy("Yume: >> flashlight on"))
        assertNull(PersonaTruth.checkedLine("Flashlight's on!", "Yume: >> flashlight on", true))
    }

    @Test
    fun `the line that passes is the line that is handed back`() {
        assertEquals(
            "alarm at 7:30 am. dont oversleep",
            PersonaTruth.checkedLine("Your alarm is set for 7:30 AM!", "  alarm at 7:30 am. dont oversleep \n", true)
        )
        assertNull(PersonaTruth.checkedLine("Your alarm is set for 7:30 AM!", "alarm at 8:30 am", true))
    }

    @Test
    fun `a result with no facts in it only needs an honest line`() {
        assertKept("Screenshot taken!", "got it")
        assertKept("Opened the wallpaper picker for you.", "picker is open. choose something good")
        assertRefused("Screenshot taken!", "it failed")
    }

    @Test
    fun `several step results joined together are all kept`() {
        val exact = "Flashlight's on!. Media volume set to 40%.. Message sent to Mom!"
        assertKept(exact, "light is on. volume 40. and mom got the message")
        assertRefused(exact, "light is on. volume 40")
        assertRefused(exact, "light is on. and mom got the message")
    }
}
