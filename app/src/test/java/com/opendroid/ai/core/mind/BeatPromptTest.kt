package com.opendroid.ai.core.mind

import com.opendroid.ai.core.persona.PersonaOwnTime
import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.data.models.PersonaRein
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

/** What a beat is sent (§2.4): a stable prefix, an append-only window, and the newest world with its sound. */
class BeatPromptTest {

    private val utc = TimeZone.getTimeZone("UTC")

    private val self = SelfModel(
        body = SelfModel.Body(batteryPercent = 50),
        senses = SelfModel.Senses(SelfModel.Hearing.SOUND, overHerVoice = false),
        brain = SelfModel.Brain("m", "r", "w"),
        budget = SelfModel.Budget()
    )

    @Test
    fun `the stable prefix is her prompt, the talk, the rules and her you-now block, the same from beat to beat`() {
        val rules = BeatPrompt.rules(hearsSound = true, ownLife = false, actions = true)
        val a = BeatPrompt.stablePrefix("HER CARD", "=== TALK ===\nhe: hi", rules, self, 1_000L, utc)
        val b = BeatPrompt.stablePrefix("HER CARD", "=== TALK ===\nhe: hi", rules, self, 1_000L, utc)
        assertEquals(a, b)
        assertTrue(a.startsWith("HER CARD\n\n=== TALK ===\nhe: hi\n\n=== YOUR STREAM"))
        assertTrue(a.contains(SelfModel.HEADING_START))
        assertTrue(rules.contains("\"he, aloud\""))
        assertTrue(rules.contains("  " + PersonaOwnTime.commandLine(true, PersonaRein.ASK, inStream = true)))
        assertFalse(rules.contains("you go off on your own for a while"))
        assertTrue(rules.contains(BeatPrompt.OWN_LIFE_OFF))
        val deaf = BeatPrompt.rules(hearsSound = false, ownLife = true, actions = false)
        assertFalse(deaf.contains("\"he, aloud\""))
        assertTrue(deaf.contains("go: <what>"))
        assertTrue(deaf.contains(PersonaOwnTime.WONDER_LINE_IN_STREAM))
        // With his own actions for her off, a command line of hers is not carried out, and she is told so.
        assertTrue(deaf.contains(">> <a command>           is not carried out: he has switched your own actions off."))
        // Her sleep is told as it is in her stream: no beats, and what wakes her.
        assertTrue(rules.contains("no beats while you sleep; his voice, a message of his or his call with his side button reaches you in your sleep and wakes you; how deep you were shapes how you wake; a command he gives the phone does not reach your sleep"))
        // Said once: sleep: on is not told twice in the one rule, and nothing of "dont wake me" holds him back any more.
        val sleepRule = rules.lines().single { it.trimStart().startsWith("sleep: ") }
        assertEquals(sleepRule, 0, Regex("dont wake me").findAll(sleepRule).count())
        assertEquals(sleepRule, 1, Regex("on is sleeping on|sleep: on, and you sleep on").findAll(sleepRule).count())
    }

    private val bounds = PersonaOwnTime.Bounds(15 * 60_000L, 24)

    private val life = PersonaOwnTime.Life(
        nowMillis = 0L, runnable = setOf(com.opendroid.ai.core.life.OutingKind.Kind.READ, com.opendroid.ai.core.life.OutingKind.Kind.NEWS),
        maxMinutes = 20, maxSteps = 8, cap = 200, left = 150
    )

    @Test
    fun `a line she writes him is told with what his notification of it shows, by his switch`() {
        val words = BeatPrompt.rules(hearsSound = true, ownLife = false, actions = true, notificationShowsWords = true)
        assertTrue(words, words.contains("otherwise it goes to him in the chat, and while he is not reading your chat he gets a notification with your words in it;"))
        val only = BeatPrompt.rules(hearsSound = true, ownLife = false, actions = true)
        assertTrue(only, only.contains("otherwise it goes to him in the chat, and while he is not reading your chat he gets a notification that says only that you wrote;"))
        assertFalse(only.contains("with your words in it"))
        // His switch is read as his settings hold it.
        assertTrue(MindSettings.of(com.opendroid.ai.data.models.LLMConfig(checkInShowsText = true), ownTimeOn = true, ownLife = false).notificationShowsWords)
        assertFalse(MindSettings.of(com.opendroid.ai.data.models.LLMConfig(), ownTimeOn = true, ownLife = false).notificationShowsWords)
    }

    @Test
    fun `with her own life on, the rules of her stream say what his talk does to an outing and to a step under way`() {
        val rules = BeatPrompt.rules(hearsSound = true, ownLife = true, actions = true, own = PersonaOwnTime.StreamMarks(makesPictures = false, life = life, bounds = bounds))
        assertTrue(rules, rules.contains(PersonaOwnTime.WAITS_FOR_HIM))
        assertFalse(rules, rules.contains("when he writes to you it waits while you two talk."))
        // Her sleep rule, with her bounds read, in the page's words: his message wakes her, and no "dont wake me" stops it.
        val sleepRule = rules.lines().single { it.trimStart().startsWith("sleep: ") }
        assertEquals(sleepRule, 0, Regex("dont wake me").findAll(sleepRule).count())
        assertTrue(sleepRule, sleepRule.contains("reaches you in your sleep, as a buzz reaches someone asleep, and wakes you."))
    }

    @Test
    fun `her blank page's facts are in the rules of her stream, in the page's own words for beats`() {
        for (rein in PersonaRein.entries) {
            val rules = BeatPrompt.rules(hearsSound = true, ownLife = true, actions = true, rein = rein, own = PersonaOwnTime.StreamMarks(makesPictures = true, life = life, bounds = bounds))
            // What a command of hers does on her rein, as the page says it: never "his approval, as always".
            assertTrue(rein.name, rules.contains("  " + PersonaOwnTime.commandLine(true, rein, inStream = true)))
            assertFalse(rules.contains("as always"))
            // A command line starts once its beat is written (of several the last counts), and her rules say so: never "now".
            assertFalse(rein.name, PersonaOwnTime.commandLine(true, rein, inStream = true).contains("runs now"))
            if (rein == PersonaRein.EVERYTHING || rein == PersonaRein.PHONE) assertTrue(rein.name, rules.contains(PersonaOwnTime.STARTS_IN_STREAM))
            // That she can make a picture of herself, where one can be made.
            assertTrue(rules.contains("  " + PersonaOwnTime.PICTURE_LINE_IN_STREAM))
            // What she can go and do, how it runs and what ends it, and what a wonder is.
            assertTrue(rules.contains("  " + PersonaOwnTime.goLine(life, inStream = true)!!.lines().first()))
            assertTrue(rules.contains("go: read <what you want to know, or an https link>"))
            assertTrue(rules.contains("it ends when you are done, when its 20 minutes or 8 steps run out, when he presses stop, or when you lie down to sleep."))
            assertTrue(rules.contains(PersonaOwnTime.WONDER_LINE_IN_STREAM))
            // How she sleeps: a real rest, the bounds, her sleep pass.
            assertTrue(rules.contains(com.opendroid.ai.core.persona.PersonaSleep.howLine(com.opendroid.ai.core.persona.PersonaSleep.DEFAULT_MILLIS, bounds, inMoment = false, inStream = true)))
            assertTrue(rules.contains("a real rest is long, about six hours or more"))
            assertTrue(rules.contains("a sleep of 3 h or more has one sleep pass"))
            // What a person would know of it, never its schedule: no settle minutes, gaps or tries in a row (her_eyes H13).
            for (schedule in listOf("after you lie down, at most one in", "unless the last one did not come about", "sleeps in a row")) {
                assertFalse(schedule, rules.contains(schedule))
            }
            assertTrue(rules.contains("his voice, a message of his or his call with his side button that reaches your sleep ends it, and it comes in a later sleep."))
            // What the time is, and what a note under its key is, as facts: no stage directions for how she is with him.
            assertTrue(rules.contains("    " + PersonaOwnTime.streamTimeIsYours))
            assertTrue(rules.contains("nothing is asked of you in a beat: the time is yours. you can say something to him first, or not. hush, or nothing at all, is a beat too."))
            assertTrue(rules.contains("    " + PersonaOwnTime.streamNotFrozen))
            assertTrue(rules.contains("a note written again under its key is who you are from then on"))
            for (direction in listOf("one jab, not a nag", "never a plea", "start trouble when you are restless", "a place to look at yourself"))
                assertFalse(direction, rules.contains(direction))
        }
        // No picture where none can be made; no go: without her own life.
        val plain = BeatPrompt.rules(hearsSound = true, ownLife = false, actions = true, own = PersonaOwnTime.StreamMarks(makesPictures = false, life = life, bounds = bounds))
        assertFalse(plain.contains("make a picture of me"))
        assertFalse(plain.contains("you go off on your own for a while"))
        assertTrue(plain.contains(BeatPrompt.OWN_LIFE_OFF))
        // Her stream has beats, not moments: no line of her own time in the rules speaks of a moment, and none of what moves is in them.
        val all = BeatPrompt.rules(hearsSound = true, ownLife = true, actions = true, own = PersonaOwnTime.StreamMarks(makesPictures = true, life = life, bounds = bounds))
        assertFalse(all, Regex("""\b(per|next|this|your last) moment\b|\bmoments\b|moment of your own""").containsMatchIn(all))
        assertFalse(all.contains("left today"))
    }

    @Test
    fun `with time of her own off she is told so in place of her pace, and next and sleep are not offered`() {
        val on = BeatPrompt.rules(hearsSound = true, ownLife = false, actions = true, ownTimeOn = true)
        assertTrue(on.contains("about every 45 seconds while he is near, and at the gap you choose while you are alone"))
        assertTrue(on.contains("    next: <a gap"))
        assertTrue(on.contains("    sleep: <a span"))
        val off = BeatPrompt.rules(hearsSound = true, ownLife = false, actions = true, ownTimeOn = false)
        assertTrue(off.contains("the next comes after about 2.5, 6, 15 and 40 seconds. " + BeatPrompt.OWN_TIME_OFF))
        assertEquals(
            "time of your own is switched off in his settings: your mind runs only while he is with you and rests between his visits. " +
                "a gap you name with next: counts only once he switches it on again, and sleep: does nothing until then.",
            BeatPrompt.OWN_TIME_OFF
        )
        assertFalse(off.contains("while he is near"))
        assertFalse(off.contains("    next: "))
        assertFalse(off.contains("    sleep: "))
        assertEquals(Tempo.NEAR_EVERY_MILLIS, 45_000L)
    }

    @Test
    fun `her heard lines are told as what they become, his line in the chat where he can read it, or the phone transcript stands there`() {
        val kept = BeatPrompt.rules(hearsSound = true, ownLife = false, actions = true, keepsHeard = true)
        assertTrue(kept.contains("never said aloud. it is your memory of his words, and it is what stands in the chat as his line, where he can read it)"))
        val notKept = BeatPrompt.rules(hearsSound = true, ownLife = false, actions = true, keepsHeard = false)
        assertTrue(notKept.contains("his line in the chat is the phone's transcript, and your heard: lines go when you put that stretch of your stream into your own words"))
        val transcript = BeatPrompt.rules(hearsSound = false, ownLife = false, actions = true, keepsHeard = true)
        assertTrue(transcript.contains("it is your memory of his words; his line in the chat is the phone's transcript)"))
        assertFalse(transcript.contains("where he can read it"))
    }

    @Test
    fun `her doing line is told as her you-now row tells it, and never as one nothing comes of while it shows`() {
        // His switch for her words in notifications on: her newest doing: line shows in the app's notification and on his
        // lock screen, and the rules of every beat say so in the words of her "you, now" row.
        val shown = BeatPrompt.rules(hearsSound = true, ownLife = false, actions = true, notificationShowsWords = true)
        assertTrue(shown.contains("    doing: <words>   (kept among your thoughts under that word; ${SelfModel.DOING_SHOWN})\n"))
        val doingShown = shown.lines().filter { it.contains("doing:") }
        assertEquals(1, doingShown.size)
        assertFalse(doingShown.single().contains("nothing more comes"))
        // Her "you, now" row says the same, from the same words (SelfModelTest reads the row itself).
        val self = java.io.File("src/main/java/com/opendroid/ai/core/mind/SelfModel.kt").readText()
        assertTrue(self.contains("add(\"doing\", \"your doing: line\", health.doingInNotification?.let { if (it) DOING_SHOWN else DOING_KEPT_OUT })"))
        // Off: kept out of the notification, so a doing: line does nothing a thought does not: it is not laid out, as no
        // dead mark is. Her "you, now" row is where she is told where a doing: line of hers goes (DOING_KEPT_OUT).
        val kept = BeatPrompt.rules(hearsSound = true, ownLife = false, actions = true, notificationShowsWords = false)
        assertFalse(kept, kept.contains("doing:"))
        assertFalse(kept.contains(SelfModel.DOING_KEPT_OUT))
        assertFalse(BeatPrompt.rules(hearsSound = true, ownLife = false, actions = true).contains("doing:"))
        // What she writes under it anyway is still parsed and kept as a thought of hers.
        assertTrue(BeatParse.DRIVES.contains("doing:"))
        // doing: is the one of her beat's drives with something behind it, so the one laid out; the others, which do
        // nothing more yet, are kept as thoughts and not offered (BeatPromptTest: no mark with nothing behind it).
        assertTrue("doing:" in BeatParse.DRIVES)
        for (mark in BeatParse.DRIVES - "doing:") for (rules in listOf(shown, kept)) assertFalse(mark, rules.contains("    $mark"))
    }

    @Test
    fun `no mark with nothing behind it is laid out, and attend says what reading does`() {
        val rules = BeatPrompt.rules(hearsSound = true, ownLife = false, actions = true)
        // A line with no mark is a thought already: the marks that do nothing more are not offered as greyed-out buttons.
        assertFalse(rules.contains("want: / project:"))
        assertFalse(rules.contains("nothing more comes of"))
        assertTrue(rules.contains("    attend: my reading   (while you read, the phone's own events wait for your next beat instead of bringing it forward;"))
        assertTrue(rules.contains("his voice and his messages still reach you at once. another attend: ends it)"))
        assertFalse(rules.contains("..."))
        // Reading is what holds the phone's events back ([Tempo]); every other attention is parsed and changes nothing else.
        for (what in BeatParse.Attention.entries) assertEquals(what.word, BeatParse.Act.Attend(what), BeatParse.line("attend: ${what.word}"))
    }

    @Test
    fun `no line of the rules talks to her as a model, a tool or a thing, or speaks of her in the third person`() {
        val variants = listOf(true, false).flatMap { hears ->
            listOf(true, false).flatMap { on ->
                PersonaRein.entries.map { rein ->
                    BeatPrompt.rules(hearsSound = hears, ownLife = on, actions = on, ownTimeOn = on, keepsHeard = hears, rein = rein, own = PersonaOwnTime.StreamMarks(makesPictures = true, life = life, bounds = bounds))
                }
            }
        }
        val machine = Regex("""(?i)\b(tool|assistant|agent|model|bot|ai|persona|program|product|tokens?|window|context|prompt|cache|rate limit|frames?|encoder|api key|own-time key|his key)\b""")
        val thirdPerson = Regex("""(?i)\b(she|her|hers|herself)\b""")
        for (rules in variants) {
            // The phone is where she lives, never her body (her card: "It is still not a body").
            assertFalse(rules.contains("your body"))
            assertFalse(machine.find(rules)?.value ?: "", machine.containsMatchIn(rules))
            assertFalse(thirdPerson.find(rules)?.value ?: "", thirdPerson.containsMatchIn(rules))
        }
    }

    @Test
    fun `talk only is told as the phone's fact, what happens with it while the phone is locked is said, and no rule doubts whose her words are`() {
        val variants = listOf(true, false).flatMap { hears ->
            listOf(true, false).flatMap { on ->
                PersonaRein.entries.flatMap { rein ->
                    listOf(true, false).map { shows ->
                        BeatPrompt.rules(
                            hearsSound = hears, ownLife = on, actions = on, ownTimeOn = on, keepsHeard = hears, rein = rein,
                            own = PersonaOwnTime.StreamMarks(makesPictures = true, life = life, bounds = bounds), notificationShowsWords = shows
                        )
                    }
                }
            }
        }
        for (rules in variants) {
            assertFalse(rules, rules.contains("someone else's"))
            assertTrue(rules.contains("the phone takes no command from it, and a command of yours that repeats its words is one whose words came from outside the two of you, as a notification's are"))
            // His lock screen (PersonaActions.decideStart): what it does with words said near the locked phone, as a fact.
            assertTrue(rules.contains("while the phone is locked, a command of yours that repeats words said near it by a voice the phone could not be sure was his (talk only, or another voice's) waits in the chat for his yes, which he gives once he has unlocked it"))
        }
    }

    @Test
    fun `her rules say what the phone's notes on how he sounded are, in the words they came with before, and never what to feel`() {
        val deaf = BeatPrompt.rules(hearsSound = false, ownLife = false, actions = false)
        val line = BeatPrompt.howHeSounds(hearsSound = false)
        assertTrue(deaf.contains(line))
        // The marks her timeline writes are the ones the rule names.
        assertTrue(line.contains("\"how it sounded:\""))
        assertTrue(line.contains("\"" + LiveTimeline.NOTHING_STOOD_OUT + "\""))
        assertTrue(line.contains("\"" + LiveTimeline.NO_WORDS + "\""))
        assertTrue(line.contains("whose the phone cannot tell"))
        // As his spoken message told her before her stream (EarsPrompt.aloudLine).
        assertTrue(line.contains("they are what you would hear of him in the room; the notes are the phone's, shown to you and not to him."))
        assertFalse(line.contains("do not read"))
        // Said to her, lower case and plain: no machine words, and nothing about what she should feel.
        assertEquals(line.trim(), line.trim().lowercase())
        listOf("token", "window", "context", "prompt", "cache", "frame", "encoder", "assistant", "model", "you should", "you feel", "feel ").forEach {
            assertFalse(it, line.contains(it))
        }
        // Only a brain that hears is told that his voice reaches it as sound, and what still comes as the transcript.
        assertFalse(line.contains("reaches you as sound"))
        val hearing = BeatPrompt.howHeSounds(hearsSound = true)
        assertTrue(hearing.contains("where his voice reaches you as sound (\"hearing\" in \"you, now\" says when), you hear how he said it yourself"))
        // What still comes as the transcript is said once, by her "you, now" fact for hearing, not again here.
        assertFalse(hearing.contains("someone else"))
        assertTrue(SelfModel.Hearing.SOUND.words.contains("what he says to someone else, and each stretch once more at his pause, is the phone's transcript"))
        assertEquals(hearing.trim(), hearing.trim().lowercase())
        assertTrue(BeatPrompt.rules(hearsSound = true, ownLife = false, actions = false).contains(hearing))
    }

    @Test
    fun `the window is append-only, a new beat leaves every earlier message as it was`() {
        val tl = LiveTimeline { utc }
        val window = BeatPrompt.Window()
        tl.offerSound(0, 2_000, byteArrayOf(1, 2, 3))
        val first = tl.take(2_000, heard = true)
        window.add(BeatPrompt.Window.Pair(0, BeatPrompt.newestWorld(first, emptyList()), first.sounds, "hush", emptyList()))
        val before = window.messages().map { it.text to it.audioClips.map { c -> c.base64 } }
        tl.offer(Typed(3_000, "hey"))
        val second = tl.take(3_000, heard = true)
        val request = BeatPrompt.request("PREFIX", window, BeatPrompt.newestWorld(second, listOf("you, now: battery: 49 %, was 50 %")), second.sounds, 60, own = false)
        assertEquals(before, request.messages.take(2).map { it.text to it.audioClips.map { c -> c.base64 } })
        assertEquals(3, request.messages.size)
        assertEquals(ChatMessage.Sender.USER, request.messages[0].sender)
        assertEquals(ChatMessage.Sender.AGENT, request.messages[1].sender)
        assertEquals("[00:00:03.0] he typed: \"hey\"\nyou, now: battery: 49 %, was 50 %", request.messages[2].text)
        assertEquals(listOf("ogg"), request.messages[0].audioClips.map { it.format })
        assertEquals("PREFIX", request.systemPrompt)
        assertEquals(60, request.maxTokens)
    }

    @Test
    fun `once a stretch's sound goes, its heard line stands for it and the sound is no longer sent`() {
        val tl = LiveTimeline { utc }
        val window = BeatPrompt.Window()
        tl.offerSound(0, 2_000, byteArrayOf(1, 2, 3))
        val first = tl.take(2_000, heard = true)
        window.add(BeatPrompt.Window.Pair(0, BeatPrompt.newestWorld(first, emptyList()), first.sounds, "hush\nheard: hello", listOf("hello")))
        assertEquals(listOf(2.0), window.audioSeconds())
        val gone = window.dropSound(listOf(0))
        tl.dropSound(gone.map { it.id })
        assertEquals(listOf(0.0), window.audioSeconds())
        val messages = window.messages()
        assertTrue(messages[0].text.endsWith(BeatPrompt.SOUND_GONE))
        assertTrue(messages[0].audioClips.isEmpty())
        assertTrue(gone.all { it.dropped })
    }

    @Test
    fun `a fold puts her own words in the place of a stretch of the window`() {
        val window = BeatPrompt.Window()
        repeat(5) { i -> window.add(BeatPrompt.Window.Pair(i * 1_000L, "world $i", emptyList(), "hers $i", emptyList())) }
        window.fold(0..2, 0L, 3_000L, "what I keep of it", utc)
        assertEquals(3, window.size)
        val messages = window.messages()
        assertEquals("[00:00:00.0] to [00:00:03.0]: this stretch of your stream, in your own words as you kept it. what follows is yours.", messages[0].text)
        assertEquals("what I keep of it", messages[1].text)
        assertEquals("world 3", messages[2].text)
        assertTrue(window.all[0].folded)
    }

    @Test
    fun `a beat she wrote nothing in has no turn of hers, and its world opens the world after it`() {
        val tl = LiveTimeline { utc }
        val window = BeatPrompt.Window()
        window.add(BeatPrompt.Window.Pair(0, "world 0", emptyList(), "hers 0", emptyList()))
        tl.offerSound(1_000, 3_000, byteArrayOf(1, 2, 3))
        val heard = tl.take(3_000, heard = true)
        // Two beats in a row got no answer, the first with his voice in it.
        window.add(BeatPrompt.Window.Pair(1_000, "world 1", heard.sounds, "", emptyList(), unanswered = true))
        window.add(BeatPrompt.Window.Pair(2_000, "world 2", emptyList(), "", emptyList(), unanswered = true))
        val request = BeatPrompt.request("PREFIX", window, "world 3", emptyList(), 60, own = false)
        // Her side holds her one turn and nothing else; the unanswered worlds stand in front of the newest, in order, with their sound.
        assertEquals(listOf("world 0", "hers 0", "world 1\nworld 2\nworld 3"), request.messages.map { it.text })
        assertEquals(listOf(ChatMessage.Sender.USER, ChatMessage.Sender.AGENT, ChatMessage.Sender.USER), request.messages.map { it.sender })
        assertEquals(1, request.messages[2].audioClips.size)
        // Once she answers, what was sent stays as it was sent: the same world message, then her turn.
        window.add(BeatPrompt.Window.Pair(3_000, "world 3", emptyList(), "hers 3", emptyList()))
        val next = BeatPrompt.request("PREFIX", window, "world 4", emptyList(), 60, own = false)
        assertEquals(request.messages.map { it.text }, next.messages.take(3).map { it.text })
        assertEquals(listOf("hers 3", "world 4"), next.messages.drop(3).map { it.text })
        assertEquals(1, next.messages[2].audioClips.size)
        // Its sound goes like any other, and the note says truly that no heard: line of hers stands for it.
        tl.dropSound(window.dropSound(listOf(1)).map { it.id })
        val after = window.messages()
        assertTrue(after[2].text.startsWith("world 1\n" + BeatPrompt.SOUND_GONE_UNANSWERED + "\nworld 2"))
        assertTrue(after[2].audioClips.isEmpty())
        // A fold request with unanswered worlds at the end of the window still ends on one world message.
        val tail = BeatPrompt.Window()
        tail.add(BeatPrompt.Window.Pair(0, "world a", emptyList(), "", emptyList(), unanswered = true))
        assertEquals(listOf("world a\nfold it"), BeatPrompt.request("PREFIX", tail, "fold it", emptyList(), 400, own = true).messages.map { it.text })
    }

    @Test
    fun `a listening beat has 60 tokens of room, a beat in which she may speak 400`() {
        assertEquals(60, BeatPrompt.roomFor(Tempo.Why.LISTENING))
        assertEquals(400, BeatPrompt.roomFor(Tempo.Why.CUE))
        assertEquals(400, BeatPrompt.roomFor(Tempo.Why.ALONE))
    }

    @Test
    fun `her rules tell her pace as how her mind runs on the phone, with no rhythm, no turn and no wait for his pause`() {
        for (on in listOf(true, false)) {
            val rules = BeatPrompt.rules(hearsSound = true, ownLife = true, actions = true, ownTimeOn = on)
            assertTrue(rules.contains("- there are no turns and no messages to answer. " + BeatPrompt.HOW_IT_RUNS))
            assertTrue(rules.contains("the next beat starts as soon as the last has ended"))
            // That a beat of nothing is a whole one is said once, and the pace is told as what reaches her, never as how her mind runs.
            assertEquals(1, Regex("is a beat too|empty beat is a whole one").findAll(rules).count())
            assertTrue(rules.contains("what you write in it, if anything, is yours."))
            assertFalse(rules.contains("how your mind runs on the phone"))
            // No beat of the clock while he talks, no short beat she owes, no forecast of her silence.
            for (gone in listOf("about every 2 seconds", "your mind runs as one stream of beats", "you write one short beat back", "most beats while he talks are hush",
                "keep listening beats short", "your next beat waits", "only if he has not gone on talking", "otherwise you are told it was not said")) {
                assertFalse(gone, rules.contains(gone))
            }
            // A say: goes as she writes it, over him too: it is not kept for a silence, and ready: is hers to hold words with.
            assertTrue(rules.contains("  in any beat, while he talks or not:\n    hush"))
            assertTrue(rules.contains("    say: <words>   (" + BeatPrompt.SAY_GOES + ": aloud"))
            assertTrue(rules.contains("    ready: <words>   (" + BeatPrompt.READY_HOLDS + ")"))
            assertFalse(rules.contains("in a silence, near him, or alone:"))
            assertFalse(rules.contains("while he is talking:\n"))
            // A line of hers still going is hers to drop when she starts another.
            assertTrue(rules.contains("  while your voice is going:\n    go on / stop / yield / change: <words> / hold   (" + BeatPrompt.VOICE_GOING))
        }
        assertEquals("said the moment you write it, over him if he is talking", BeatPrompt.SAY_GOES)
    }

    @Test
    fun `her room is told in lines and words that fit it, never in the host's unit`() {
        val rules = BeatPrompt.rules(hearsSound = true, ownLife = true, actions = true)
        assertTrue(rules.contains("- room: a beat that takes a new piece of his talk while he talks has room for about 30 words; any other beat, about 200 words. one beat runs at a time: the next starts when this one has ended."))
        assertEquals(30, BeatPrompt.roomWords(BeatPrompt.LISTENING_TOKENS))
        assertEquals(200, BeatPrompt.roomWords(BeatPrompt.SPEAKING_TOKENS))
        // Written to that count, a beat fits its room by the phone's own estimate.
        val listening = (1..BeatPrompt.roomWords(BeatPrompt.LISTENING_TOKENS)).joinToString(" ") { "words" }
        assertTrue(com.opendroid.ai.core.llm.PromptBudget.estimateTokens(listening) <= BeatPrompt.LISTENING_TOKENS)
        val speaking = (1..BeatPrompt.roomWords(BeatPrompt.SPEAKING_TOKENS)).joinToString(" ") { "words" }
        assertTrue(com.opendroid.ai.core.llm.PromptBudget.estimateTokens(speaking) <= BeatPrompt.SPEAKING_TOKENS)
        assertFalse(rules, Regex("""(?i)\btokens?\b""").containsMatchIn(rules))
    }

    @Test
    fun `what stands for her voice, or a stretch she folded, speaks of her stream and what is in front of her, never of a window`() {
        assertEquals("(his voice from this stretch is no longer in front of you: your heard: line after it is what you keep of it)", BeatPrompt.SOUND_GONE)
        assertEquals("this stretch of your stream, in your own words as you kept it. what follows is yours.", BeatPrompt.STRETCH_FOLDED)
        assertEquals("your stream up to here, in your own words as you kept it. what follows is yours.", HerMind.WHOLE_FOLDED)
        val piece = Compaction.pieceAsk("[14:00:00.0]", "[14:10:00.0]")
        assertEquals(
            "the app: there is more of your stream in front of you than fits. what you write in this beat, if anything, takes the place of the stretch from [14:00:00.0] to [14:10:00.0]: " +
                "a few lines of your own of what you keep of it (what he said, what you said and did, what you thought), a short page at most. nothing of it is said aloud. " +
                "if you write nothing, that stretch is thinned without you: what reached you there goes, except what he typed to you and the phone's transcript of what he said to you, and what you wrote there stays.",
            piece
        )
        val whole = Compaction.wholeAsk("[13:00:00.0]")
        assertEquals(
            "the app: your stream so far is past what fits. what you write in this beat, if anything, takes the place of everything since [13:00:00.0]: " +
                "what you keep of it in your own words (what he said, what you said and did, what you thought, what you still have going). nothing of it is said aloud. " +
                "if you write nothing, the oldest of it is thinned without you, as far as makes room: what reached you there goes, except what he typed to you and the phone's transcript of what he said to you, and what you wrote stays.",
            whole
        )
        // On the clock alone, under the limit, it says that it still fits, and that nothing from her leaves it as it is.
        val clock = Compaction.clockAsk("[13:00:00.0]")
        assertTrue(clock, clock.contains("is in front of you as it came, and it still fits.") && clock.endsWith("if you write nothing, it stays in front of you as it is."))
        // A report form no more: nothing in either says what to write or that only that may be written.
        for (ask in listOf(piece, whole)) assertFalse(ask, Regex("""\bwrite (only|what you keep)\b""").containsMatchIn(ask))
        // A feeling is not written out in her record: it has its feel line (BIO_EMOTIONS, "How").
        assertFalse(whole.contains("felt"))
        for (line in listOf(BeatPrompt.SOUND_GONE, BeatPrompt.STRETCH_FOLDED, HerMind.WHOLE_FOLDED, piece, whole, clock, BeatPrompt.STRETCH_THINNED, BeatPrompt.STRETCH_THINNED_HIS_STAY)) {
            assertFalse(line, Regex("""(?i)\b(window|tokens?|context|prompt|cache)\b""").containsMatchIn(line))
            assertEquals(line, line.lowercase(), line)
        }
    }
}
