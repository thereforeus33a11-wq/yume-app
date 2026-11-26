package com.opendroid.ai.core.mind

import com.opendroid.ai.core.agent.FixedLines
import com.opendroid.ai.core.agent.StreamDoor
import com.opendroid.ai.core.life.OutingKind
import com.opendroid.ai.core.life.eyes.HisLook
import com.opendroid.ai.core.persona.HerTurn
import com.opendroid.ai.core.persona.PersonaActionRows
import com.opendroid.ai.core.persona.PersonaOwnTime
import com.opendroid.ai.core.persona.PersonaSleep
import com.opendroid.ai.data.models.PersonaRein
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.TimeZone

/**
 * The wall (gate finding 28): no line the app says to her holds a machine's word for her, for
 * him or for what is in front of her, calls the phone her body, or speaks of her in the third
 * person (HER_PRINCIPLES, "Her identity": every line the app says to her has to fit her world and
 * never talk to her as a tool, an assistant or a product).
 *
 * It reads two ways, so that a new line cannot slip past it:
 *  - what is built from parts that only running it shows: the rules of her stream in every
 *    variant, her "you, now" block and its change lines, the asks of her folds, the governor's
 *    reasons for slowing her, the lines that name a holder, a cause or a reason by an enum, the
 *    tail of a beat of her own time over each way her sleep, her outings and her go: lines can
 *    stand, how her feelings move, what a look comes to over every reason her eyes give, her
 *    timeline fed a percept of each kind and each way her voice stops, and her stream as her
 *    encrypted route writes it out;
 *  - the sources: every literal handed to a `tell…(` call (or put in a percept her timeline
 *    shows) in her mind, her stream's door, the loop, her engine and its self for her mind, her
 *    one turn, the fixed lines and the voice service, followed through the constants and the
 *    functions it names ([ToldWall]). A call that hands on something the wall cannot read is
 *    named in [PASSED_ON], so that a new one fails here until its words are read.
 */
class ToldWallTest {

    /** What no line to her may hold. */
    private val forbidden: List<Pair<String, Regex>> = listOf(
        "tokens" to Regex("""(?i)\btokens?\b"""),
        "window" to Regex("""(?i)\bwindows?\b"""),
        "context" to Regex("""(?i)\bcontexts?\b"""),
        "prompt" to Regex("""(?i)\bprompts?\b"""),
        "cache" to Regex("""(?i)\bcach(e|ed|es|ing)\b"""),
        "rate limit" to Regex("""(?i)\brate limits?\b"""),
        "assistant" to Regex("""(?i)\bassistants?\b"""),
        "agent" to Regex("""(?i)\bagents?\b"""),
        "chatbot" to Regex("""(?i)\bchatbots?\b"""),
        "bot" to Regex("""(?i)\bbots?\b"""),
        "persona" to Regex("""(?i)\bpersonas?\b"""),
        "user" to Regex("""(?i)\busers?\b"""),
        "your body" to Regex("""(?i)\byour body\b"""),
        "a model" to Regex("""(?i)\ba model\b"""),
        "model" to Regex("""(?i)\bmodels?\b"""),
        "tool" to Regex("""(?i)\btools?\b"""),
        "ai" to Regex("""(?i)\bai\b"""),
        "program" to Regex("""(?i)\bprograms?\b"""),
        "product" to Regex("""(?i)\bproducts?\b"""),
        "frames" to Regex("""(?i)\bframes?\b"""),
        "encoder" to Regex("""(?i)\bencoders?\b"""),
        "recogniser" to Regex("""(?i)\brecogni[sz]ers?\b"""),
        "route" to Regex("""(?i)\broutes?\b"""),
        "key" to Regex("""(?i)\bkeys?\b"""),
        // HER_PRINCIPLES, "She is not a program": the app has no first offers or standing choices of hers that it sets in her place.
        "first offer" to Regex("""(?i)\bfirst offers?\b"""),
        "standing choice" to Regex("""(?i)\bstanding choices?\b"""),
        // No rule of the phone holds on every one of his settings: his approval setting can run his command without asking.
        "as always" to Regex("""(?i)\bas always\b"""),
        // HER_PRINCIPLES, "Nothing obliges her to answer or react": what she is told says what happened, never that she owes him a word.
        "answer him" to Regex("""(?i)\banswer (him|his)\b"""),
        "reply to" to Regex("""(?i)\breply to\b"""),
        "respond to" to Regex("""(?i)\brespond(s|ed)? to\b"""),
        "he is waiting" to Regex("""(?i)\bhe(?: is|'s)? waiting\b|\bwaits? (?:on|for) (?:you|your (?:answer|reply|word))\b|\bwaiting (?:on|for) (?:you|your (?:answer|reply))\b"""),
        "let him know" to Regex("""(?i)\blet him know\b"""),
        "confirm to" to Regex("""(?i)\bconfirm(s|ed)? to\b"""),
        "tell him that" to Regex("""(?i)\btell him (that|so|what)\b"""),
        // HER_PRINCIPLES, "The app never corrects her": nothing she wrote is sent back to her as asked-for-but-moved, or with where to go instead.
        "is how you are left alone" to Regex("""(?i)\bis how you are left alone\b"""),
        "you asked for a gap" to Regex("""(?i)\byou asked for (?:a|no) gap\b"""),
        // her_eyes H36: what she is told is what is so; his settings' manual (a card in capitals, a switch or button to press) stays on his screen.
        // No machine words of his settings screen: what he lets run by itself is said as that.
        "allowlist" to Regex("""(?i)\ballow[- ]?lists?(?:ed)?\b"""),
        "a settings card in capitals" to Regex("""\b[A-Z]{2,}(?: [A-Z]{2,})+ (?:card|settings)\b"""),
        "his settings' manual" to Regex("""\bhe (?:switches on|taps|chooses|allows) (?:the )?"|\bgives you a brain that sees with "|\bhe would choose another\b"""),
        "her/she said of her" to Regex("""(?i)\b(she|her|hers|herself)\b""")
    ) +
        // Gate check 9 and "She is not a program": no line to her is a rule for her to keep, and none pushes her toward agreeing.
        com.opendroid.ai.core.persona.HerOwnMindWallTest.ORDERS + com.opendroid.ai.core.persona.HerOwnMindWallTest.PUSHES

    /**
     * What a line may hold although it reads like one of those, each for its own reason:
     *  - her notebook's kinds are named as her notebook pass names them, "user" among them: the
     *    word is the label her notes are kept under, and renaming it is a change of her memory's form;
     *  - a page of her own files is written about her as "she", and the line over it says so;
     *  - his settings are named as his screen names them, in quotation marks or as the heading in
     *    capitals ("Her own life", "Her eyes", the HER OWN LIFE settings), so that she can tell him
     *    what to switch on.
     */
    private val allowed = listOf(
        Regex("""kind is user, rel, me, thread, opinion or fix"""),
        // Her notebook's keys are its own word for the name a note is kept under, as her notebook pass writes them.
        Regex("""<key>"""),
        Regex("""\bkey (is )?a short slug"""),
        Regex("""under (the|its) key\b"""),
        Regex("""\bby key\b"""),
        Regex("""kind \| key"""),
        Regex("""\("she" in it is you"""),
        Regex(""""Her [^"]*""""),
        Regex("""\bHER OWN LIFE\b"""),
        // The phone's row to him of a step that waits for his answer, quoted to her as his chat holds it: it is his to answer.
        Regex("""\bWaiting for you: """)
    )

    private fun broken(line: String): List<String> {
        val read = allowed.fold(line) { acc, re -> re.replace(acc, " ") }
        return forbidden.filter { (_, re) -> re.containsMatchIn(read) }.map { it.first }
    }

    // ── Built from parts that only running it shows ──

    private val utc = TimeZone.getTimeZone("UTC")
    private val bounds = PersonaOwnTime.Bounds(15 * 60_000L, 24)
    private val life = PersonaOwnTime.Life(
        nowMillis = 0L, runnable = setOf(OutingKind.Kind.READ, OutingKind.Kind.NEWS, OutingKind.Kind.LOOK),
        maxMinutes = 20, maxSteps = 8, cap = 200, left = 150
    )

    private fun lookRules(): List<String?> = listOf(null) + listOf(true, false).flatMap { a ->
        listOf(true, false).map { b -> HisLook.streamRule(ownEyes = a, tellsHim = b, frontToo = a, makesPictures = b, ownLooks = !a) }
    }

    private fun rules(): List<String> {
        val marks = listOf(
            null,
            PersonaOwnTime.StreamMarks(makesPictures = true, life = life, bounds = bounds),
            PersonaOwnTime.StreamMarks(makesPictures = false, life = null, bounds = bounds)
        )
        val out = ArrayList<String>()
        for (hears in listOf(true, false)) for (ownLife in listOf(true, false)) for (actions in listOf(true, false))
            for (ownTimeOn in listOf(true, false)) for (keeps in listOf(true, false)) for (rein in PersonaRein.entries)
                for (own in marks) for (look in lookRules()) {
                    out += BeatPrompt.rules(hears, ownLife, actions, ownTimeOn, keeps, rein, own, look)
                }
        return out
    }

    /** Her brain as "you, now" names it, over every route it can run on, as [VeniceMindLink.brainOf] builds it. */
    private fun brains(): List<SelfModel.Brain> =
        listOf(SelfModel.Brain(SelfModel.BRAIN_NOT_KNOWN, "", SelfModel.READERS_NOT_KNOWN), VeniceMindLink.brainOf(com.opendroid.ai.data.models.LLMConfig())) +
            com.opendroid.ai.core.llm.RoutePrivacy.entries.map { SelfModel.Brain(VeniceMindLink.CHOSEN_BY_HIM, VeniceMindLink.routeWords(it), VeniceMindLink.whoCanRead(it)) }

    private fun models(): List<SelfModel> {
        val brains = brains()
        val out = ArrayList<SelfModel>()
        val looks = listOf(null) + HisLook.Why.entries.map { HisLook.streamSight(it, ownLooks = false) } + HisLook.streamSight(null, ownLooks = true)
        val slowed = listOf(null) + Governor.Slowed.entries.map { it.words }
        for ((i, hearing) in SelfModel.Hearing.entries.withIndex()) for (network in SelfModel.Network.entries) for (earbuds in SelfModel.Earbuds.entries) {
            out += SelfModel(
                body = SelfModel.Body(
                    device = "samsung SM-F766B",
                    batteryPercent = 40 + i,
                    charging = i % 2 == 0,
                    trend = SelfModel.Trend.entries[i % SelfModel.Trend.entries.size],
                    warmth = SelfModel.Warmth.entries[i % SelfModel.Warmth.entries.size],
                    posture = SelfModel.Posture.entries[i % SelfModel.Posture.entries.size],
                    screen = SelfModel.Screen.entries[i % SelfModel.Screen.entries.size],
                    earbuds = earbuds,
                    network = network
                ),
                senses = SelfModel.Senses(hearing = hearing, overHerVoice = earbuds != SelfModel.Earbuds.NONE, look = looks[(out.size) % looks.size]),
                brain = brains[out.size % brains.size],
                budget = SelfModel.Budget(
                    talkUsdLeft = 1.0, talkUsdCap = 3.0, ownUsdLeft = 0.5, ownUsdCap = 2.0,
                    slowedBecause = slowed[out.size % slowed.size], ownSlowed = out.size % 2 == 0
                ),
                awakeSinceMillis = 1_700_000_000_000L,
                talkedOver = SelfModel.TalkedOver(TalkedOverChoice.entries[out.size % TalkedOverChoice.entries.size]),
                health = SelfModel.Health(
                    stopsToday = com.opendroid.ai.core.alive.StopKind.entries.take(out.size % 4).map { com.opendroid.ai.core.alive.StopCount(it, 1 + out.size % 3) },
                    unrestricted = out.size % 2 == 0,
                    exactClock = out.size % 3 != 0,
                    sideKey = out.size % 2 == 1,
                    messagesApp = if (out.size % 2 == 0) "Messages" else null,
                    hisAsk = true,
                    doingInNotification = out.size % 2 == 0
                )
            )
        }
        return out
    }

    /** Every way her new stream can be told how the last one stopped ([StopsTold]), and each of Android's kinds of stop. */
    private fun stopLines(): List<String> {
        val clock = { millis: Long -> "tue 03:${millis % 60}" }
        val ago = { _: Long -> "5 h ago" }
        val out = ArrayList<String>()
        val last = LastStream(at, lastBeatAtMillis = at - 60_000L)
        for (how in com.opendroid.ai.core.alive.SleepHow.entries) for (by in com.opendroid.ai.core.alive.WokeBy.entries) {
            val slept = com.opendroid.ai.core.alive.Slept(at, at + 9 * hour, how, by)
            out += StopsTold.whenAndWhy(last, com.opendroid.ai.core.alive.Stops(slept = slept), at, clock, ago)!!
            out += StopsTold.whenAndWhy(last, com.opendroid.ai.core.alive.Stops(slept = slept, restarted = com.opendroid.ai.core.alive.Restarted(at, at + hour)), at, clock, ago)!!
        }
        out += StopsTold.whenAndWhy(last, com.opendroid.ai.core.alive.Stops(restarted = com.opendroid.ai.core.alive.Restarted(at, at + hour)), at, clock, ago)!!
        out += StopsTold.meanwhile(com.opendroid.ai.core.alive.Stops(handsBackAt = at))!!
        for (kind in com.opendroid.ai.core.alive.StopKind.entries) {
            out += StopsTold.whenAndWhy(last, com.opendroid.ai.core.alive.Stops(exit = com.opendroid.ai.core.alive.Exit(0, at, 0), exitKind = kind), at, clock, ago)!!
            out += com.opendroid.ai.core.alive.StopWords.today(listOf(com.opendroid.ai.core.alive.StopCount(kind, 2)))
        }
        return out
    }

    private val hour = 3_600_000L
    private val at = 1_800_000_000_000L

    /** The facts of a beat of her own time, as her engine gives them, with what varies set from [sleep] and [life]. */
    private fun moment(why: PersonaOwnTime.Why, sleep: PersonaOwnTime.State, life: PersonaOwnTime.Life?, heldBack: Boolean = false) = PersonaOwnTime.MomentFacts(
        why = why, actionsEnabled = true, rein = PersonaRein.ASK, notificationShowsWords = false, bounds = bounds, number = 2,
        hisClock = "Tuesday 22:10", tokyoClock = "Wednesday 07:10", heLastWrote = "3 h ago", lastMoment = "1 h ago",
        lastDid = PersonaOwnTime.Did.KEPT, lastHadCommand = false, moved = PersonaOwnTime.Moved.TOO_SOON, movedAsked = "5m",
        thoughtsLeftOut = heldBack, hostCanRead = !heldBack, sleep = PersonaSleep.MomentSleepFacts(sleep, at), openThreads = listOf("sea", "train"),
        ownPlanWaits = true, life = life, phoneRecord = listOf("2 h ago: Alarm set for 7:00 (he asked)")
    )

    /** Her sleep as it can stand at a beat of her own time: never slept, each way of waking, each way her pass went. */
    private fun sleeps(): List<PersonaOwnTime.State> {
        val woke = PersonaOwnTime.State(on = true, lastWokeAt = at - hour, lastSleptMillis = 7 * hour, lastMeantMillis = 7 * hour, wokeBy = PersonaSleep.WokeBy.OWN)
        val passed = PersonaSleep.Repair(at - 6 * hour, ok = true, rewritten = 1, added = 1, letGo = 1, back = 1, feelings = 1, marks = 1, thoughtsKept = 1, notTaken = 1)
        return listOf(
            PersonaOwnTime.State(on = true),
            woke.copy(lastRepair = passed),
            woke.copy(lastRepair = PersonaSleep.Repair.failed(at - 6 * hour)),
            woke.copy(lastRepair = PersonaSleep.Repair(at - 6 * hour, ok = false, skipped = PersonaSleep.Skipped.NAP), repairOwed = true),
            woke.copy(lastRepair = PersonaSleep.Repair(at - 6 * hour, ok = false, skipped = PersonaSleep.Skipped.NAP)),
            woke.copy(lastRepair = PersonaSleep.Repair(at - 6 * hour, ok = false, skipped = PersonaSleep.Skipped.RECENT), repairMissed = 5),
            woke.copy(wokeBy = PersonaSleep.WokeBy.HIM, lastSleptMillis = 2 * hour, sleepMoved = PersonaSleep.SleepMoved.SHORT, sleepAsked = "10m"),
            woke.copy(sleepMoved = PersonaSleep.SleepMoved.LONG, sleepAsked = "30h"),
            PersonaOwnTime.State(on = true, lastWokeAt = at - 5 * hour, sleepMoved = PersonaSleep.SleepMoved.NOT_READ, sleepAsked = "forever")
        )
    }

    /** Her own life as it can stand at a beat of her own time: every kind of outing she came back from, with each ending, and each go: that did not start. */
    private fun lives(): List<PersonaOwnTime.Life> {
        val camera = com.opendroid.ai.core.life.eyes.CameraLook.Offer(frontToo = true, left = 2, tellsHim = true, screenOff = true, foldable = true, ownEyes = true)
        val phone = com.opendroid.ai.core.life.phone.PhoneTime.Offer(apps = listOf("youtube"), minutesLeft = 15, free = false, asks = true)
        val base = PersonaOwnTime.Life(
            nowMillis = at, runnable = OutingKind.Kind.entries.toSet(), maxMinutes = 20, maxSteps = 8, cap = 200, left = 150,
            wonders = listOf(com.opendroid.ai.core.life.Wonders.Wonder("who started egg", at - 30 * hour)),
            glance = listOf(com.opendroid.ai.core.life.reading.Glance.Headline("nhk", "Snow in Sapporo", null)),
            paidSearch = true, asks = true, camera = camera, kidNotKept = 1, eyes = true, heard = listOf("he said to someone: \"later\""), phone = phone
        )
        val out = ArrayList<PersonaOwnTime.Life>()
        out += base
        out += base.copy(camera = camera.copy(screenOff = false, frontToo = false, left = 0), phone = phone.copy(free = true, minutesLeft = 0), left = 3)
        for (kind in OutingKind.Kind.entries) for (ended in com.opendroid.ai.core.life.HerLog.EndedBy.entries) for (steps in listOf(0, 2)) {
            out += base.copy(
                lastOuting = PersonaOwnTime.LastOuting(
                    kind = kind.name.lowercase(), words = "read about tide pools", startedAt = at - 2 * hour, endedAt = at - hour, minutes = 12,
                    steps = steps, opened = steps / 2, searches = steps / 2, titles = listOf("Tide pool"), ended = ended.name, said = steps > 0,
                    looked = steps / 2, camera = if (kind == OutingKind.Kind.LOOK) "back camera" else "", unseen = if (steps == 0) "no picture was taken: the camera failed" else "",
                    untoldDrops = steps / 2, metKid = steps > 0, app = if (kind.onHisScreen) "TikTok" else "", scrolls = steps, refused = steps / 2,
                    watchedSeconds = steps * 30, screenBack = ""
                )
            )
        }
        for (why in com.opendroid.ai.core.life.HerLog.NotStarted.entries) out += base.copy(goMissed = PersonaOwnTime.GoMissed("look sideways", why.name))
        return out
    }

    /** The tail of each beat of her own time ([PersonaOwnTime.streamTail]), as her mind tells it ([HerMind]'s own-time lines). */
    private fun ownTails(): List<String> {
        val out = ArrayList<String>()
        for (why in PersonaOwnTime.Why.entries) for (sleep in sleeps()) out += PersonaOwnTime.streamTail(moment(why, sleep, null))
        for (life in lives()) for (heldBack in listOf(false, true)) out += PersonaOwnTime.streamTail(moment(PersonaOwnTime.Why.ASKED, sleeps()[1], life, heldBack))
        return out.distinct().map { "your own time: " + LiveTimeline.clean(it) }
    }

    /** How her feelings stand as they move, each way a line about them is made ([StreamChanges.feelingLines]). */
    private fun feelings(): List<String> {
        fun felt(word: String, set: Long = 1_000L, fades: String = "fades over hours", gone: Long = at + hour) = FeltNow("bored", set, "some", word, fades, gone)
        val told = mapOf("bored" to felt("some"), "proud" to FeltNow("proud", 1_000L, "strong", "strong", "fades over days", at - 1), "sad" to FeltNow("sad", 1_000L, "faint", "faint", "fades over hours", at + hour))
        val now = mapOf("bored" to felt("faint"), "lonely" to FeltNow("lonely", at - 10, "some", "some", "fades over days", at + 30 * hour))
        return StreamChanges.feelingLines(told, now, at) +
            StreamChanges.feelingLines(mapOf("bored" to felt("some")), mapOf("bored" to felt("some", set = 2_000L)), at) +
            // The page itself is her canon, written about her as "she", which the line over it says: only the app's line is read here.
            StreamChanges.pageLines(HerPage("kisaragi-sound", "the noises: un, mm, tch"))
    }

    /** What a look at his asking comes to in her stream, over every reason her eyes can give ([HisLook.streamSaw]). */
    private fun looks(): List<String> {
        val results = ArrayList<com.opendroid.ai.core.life.eyes.CameraLook.Result>()
        com.opendroid.ai.core.life.eyes.HerEyes.Why.entries.forEach { results += com.opendroid.ai.core.life.eyes.CameraLook.Result.NotSeen(it) }
        com.opendroid.ai.core.life.eyes.Shot.Fail.entries.forEach { results += com.opendroid.ai.core.life.eyes.CameraLook.Result.Failed(it) }
        results += com.opendroid.ai.core.life.eyes.CameraLook.Result.Shown("AAAA")
        results += com.opendroid.ai.core.life.eyes.CameraLook.Result.Described("a desk", com.opendroid.ai.core.life.KidGuard.Ages.Read(emptySet()), cutOff = false, kid = null)
        results += com.opendroid.ai.core.life.eyes.CameraLook.Result.Described("a desk", com.opendroid.ai.core.life.KidGuard.Ages.Unchecked, cutOff = false, kid = null)
        results += com.opendroid.ai.core.life.eyes.CameraLook.Result.Described("a desk", com.opendroid.ai.core.life.KidGuard.Ages.Unchecked, false, null, com.opendroid.ai.core.life.KidGuard.AGE_CHECK)
        results += com.opendroid.ai.core.life.eyes.CameraLook.Result.Described(
            "x", com.opendroid.ai.core.life.KidGuard.Ages.Read(setOf(com.opendroid.ai.core.life.KidGuard.Age.CHILD)), false,
            com.opendroid.ai.core.life.KidGuard.Flag(com.opendroid.ai.core.life.KidGuard.Group.CHILD, "the age check saw a child"), com.opendroid.ai.core.life.KidGuard.AGE_CHECK
        )
        return results.flatMap { result -> listOf(true, false).map { HisLook.streamSaw("front camera", it, result) } } +
            HisLook.Why.entries.map { HisLook.streamSight(it, ownLooks = false) } + HisLook.streamNotTaken(HisLook.BROKE_OFF)
    }

    /** The phone's notes on how a settled line of his sounded ([com.opendroid.ai.core.life.ears.HowItSounded.phrases]), over each of their branches, as [HeardChunk.how] brings them to her. */
    internal fun hows(): List<String> {
        fun measure(pauses: Int) = com.opendroid.ai.core.life.ears.Acoustics.Measure(
            levelDb = -30f, peakDb = -10f, clippedShare = 0f, activeMillis = 2_000L, voicedMillis = 1_500L, voicedShare = 0.75f, pitchHz = 120f,
            pitchSemitones = 3f, pitchSpread = 1f, brightnessDb = -20f, pauses = pauses, longestPauseMillis = 500L, speechMillis = 2_000L
        )
        val sounds = com.opendroid.ai.core.life.ears.SoundEvent.entries.toList()
        val out = ArrayList<List<String>>()
        for (manner in com.opendroid.ai.core.life.ears.Manner.entries) for (tone in com.opendroid.ai.core.life.ears.Tone.entries + null) {
            out += com.opendroid.ai.core.life.ears.HowItSounded(tone, sounds, manner, null, null, null, null, null, null, null, null).phrases()
        }
        for (d in listOf(6f, -6f)) {
            out += com.opendroid.ai.core.life.ears.HowItSounded(null, emptyList(), com.opendroid.ai.core.life.ears.Manner.ORDINARY, measure(2), d, d, d, 160f, if (d > 0) 1.5f else 0.5f, 6_000L, 6_000L).phrases()
        }
        out += com.opendroid.ai.core.life.ears.HowItSounded(null, emptyList(), com.opendroid.ai.core.life.ears.Manner.ORDINARY, measure(2), null, null, null, 250f, null, 3_000L, 3_000L).phrases()
        out += com.opendroid.ai.core.life.ears.HowItSounded(null, emptyList(), com.opendroid.ai.core.life.ears.Manner.ORDINARY, measure(4), null, null, null, 80f, null, null, null).phrases()
        out += com.opendroid.ai.core.life.ears.HowItSounded.ofAnother(sounds, null).phrases()
        return out.flatten().distinct()
    }

    /**
     * The phone's record as the tail of her own time reads it to her ([com.opendroid.ai.core.record.RecordLines.line]): every
     * starter, every way it was let through and every way a step ended, in full and held back, and an outing of hers on his
     * screen as its entry is made ([com.opendroid.ai.core.record.OutingEntries.phoneTime]) with each way it can end.
     */
    internal fun recordLines(): List<String> {
        val out = ArrayList<String>()
        for (who in com.opendroid.ai.core.record.Starter.entries) for (how in com.opendroid.ai.core.record.LetThrough.entries + null)
            for (end in com.opendroid.ai.core.record.StepEnd.entries) for (heldBack in listOf(false, true)) {
                val entry = com.opendroid.ai.core.record.PhoneLogEntry(
                    id = "w", at = at, who = who, why = "flashlight on", letThrough = how,
                    steps = listOf(
                        com.opendroid.ai.core.record.PhoneLogStep("Toggle flashlight", "Toggle flashlight", end = end, reason = "it was already on", insteadOf = "Open app"),
                        com.opendroid.ai.core.record.PhoneLogStep("Send SMS to Nene", "Send SMS", app = "Messages", words = listOf(com.opendroid.ai.core.record.SentWords("message", "late")), end = end)
                    ),
                    outcome = com.opendroid.ai.core.record.Outcome.DONE
                )
                out += com.opendroid.ai.core.record.RecordLines.line(entry, heldBack, "2 min ago")
            }
        for (ended in com.opendroid.ai.core.life.HerLog.EndedBy.entries) for (gaveBack in listOf("home", "not touched: he was already somewhere else", "not given back: android refused")) {
            val entry = com.opendroid.ai.core.record.OutingEntries.phoneTime(
                com.opendroid.ai.core.record.OutingEntries.PhoneTime(
                    app = "TikTok", words = "scroll tiktok", startedAt = at - hour, endedAt = at, hisYes = ended.ordinal % 2 == 0, opened = true,
                    arrived = ended != com.opendroid.ai.core.life.HerLog.EndedBy.ERROR, scrolls = 3, taps = 1, tabs = 1, backs = 1, watchedMillis = 40_000L,
                    searches = listOf("egg magazine"), searchesHeldBack = 1, refused = mapOf("a like or a dislike" to 2),
                    ended = com.opendroid.ai.core.life.OutingEnded.onHisScreen(ended), gaveBack = gaveBack, early = ended != com.opendroid.ai.core.life.HerLog.EndedBy.DONE
                )
            )
            for (heldBack in listOf(false, true)) out += com.opendroid.ai.core.record.RecordLines.line(entry, heldBack, "5 min ago")
        }
        return out.distinct()
    }

    /** Her timeline fed one percept of each kind, and each way her voice can stop, as her beats are given it ([LiveTimeline.take]). */
    internal fun timelineLines(feed: (LiveTimeline, Long) -> Unit = { _, _ -> }): List<String> {
        val tl = LiveTimeline { utc }
        val t0 = 1_700_000_000_000L
        var t = t0
        fun next(): Long = (t + 3_000).also { t = it }
        listOf(
            HeardChunk(next(), t + 2_000, "come here", settled = false, overHerVoice = false, sinceMillis = t),
            HeardChunk(next(), t + 2_000, "come here", settled = true, overHerVoice = true, sinceMillis = t, how = listOf("whispering")),
            HeardChunk(next(), t + 2_000, "ok fine", settled = true, overHerVoice = false, sinceMillis = t, how = emptyList()),
            HeardChunk(next(), t + 2_000, "whatever", settled = true, overHerVoice = false, sinceMillis = t),
            HeardChunk(next(), t + 2_000, "pass the salt", settled = true, overHerVoice = false, sinceMillis = t, toHer = false),
            HeardChunk(next(), t + 2_000, "open the map", settled = true, overHerVoice = false, sinceMillis = t, unsure = HeardChunk.Unsure.NOT_ENROLLED),
            HeardChunk(next(), t + 2_000, "open the map", settled = true, overHerVoice = false, sinceMillis = t, unsure = HeardChunk.Unsure.LOCKED),
            HeardChunk(next(), t + 2_000, "", settled = false, overHerVoice = false, sinceMillis = t),
            HeardChunk(next(), t + 1_000, "", settled = true, overHerVoice = false, sinceMillis = t, toHer = false, how = listOf("laughing"), noWords = HeardChunk.NoWords.HIS),
            HeardChunk(next(), t + 1_000, "", settled = true, overHerVoice = false, sinceMillis = t, toHer = false, how = emptyList(), noWords = HeardChunk.NoWords.NEAR),
            OtherVoice(next(), t + 1_000), OtherVoice(next(), t),
            Typed(next(), "you there?"), Seen(next(), "a desk"), ActResult(next(), "flashlight on", ok = true, summary = "done"),
            ActResult(next(), "call mom", ok = false, summary = "not run: his settings do not let you use the phone"), Clock(next())
        ).forEach(tl::offer)
        PhoneKinds::class.java.declaredFields.filter { it.type == String::class.java && java.lang.reflect.Modifier.isStatic(it.modifiers) }
            .forEach { field -> field.isAccessible = true; tl.offer(PhoneEvent(next(), field.get(null) as String)) }
        var line = 0L
        for ((finished, trailed, why) in listOf(Triple(true, false, null), Triple(false, true, null), Triple(false, true, VoiceStop.HER_OWN)) +
            VoiceStop.entries.map { Triple(false, false, it) }) {
            tl.noteLine(++line, "fine. whatever")
            tl.offer(SpokeAloud(next(), line, heardUntilChar = 5, finished = finished, trailedOff = trailed, why = why))
        }
        feed(tl, next())
        val out = ArrayList<String>()
        out += tl.take(next(), heard = false).lines
        // His voice as sound, then not: the line of the sound, and her being told it no longer reaches her as sound.
        tl.offerSound(next(), t + 2_000, ByteArray(64) { 1 }, Governor.SOUND_FORMAT)
        out += tl.take(next(), heard = true).lines
        tl.offer(Typed(next(), "and now?"))
        out += tl.take(next(), heard = false).lines
        tl.soundOff(next(), com.opendroid.ai.core.life.ears.StreamSound.OFF_MOBILE_DATA)
        out += tl.take(next(), heard = false).lines
        out += tl.take(next(), heard = false).lines
        return out
    }

    /** Every line built for her that only running it shows, with where it is built: read by the wall, and by [ToldTableTest]. */
    internal fun builtLines(): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        fun add(what: String, lines: Iterable<String>) = lines.forEach { out += what to it }
        add("BeatPrompt.rules", rules() + BeatPrompt.rules(hearsSound = true, ownLife = true, actions = true, notificationShowsWords = true))
        val models = models()
        add("SelfModel.block", models.map { it.block(1_700_000_100_000L, utc) })
        add("SelfModel.changes", models.zipWithNext { a, b -> SelfModel.changes(a, b, utc) + SelfModel.changes(b, a, utc) }.flatten())
        add("Compaction", listOf(Compaction.pieceAsk("[14:00:00.0]", "[14:10:00.0]"), Compaction.wholeAsk("[13:00:00.0]"), Compaction.clockAsk("[13:00:00.0]")))
        add("Governor.Slowed", Governor.Slowed.entries.map { it.words })
        add("HerMind, slowed", Governor.Slowed.entries.map { HerMind.slowedLine(it) } + HerMind.slowedLine(null))
        add("HerMind, not run", PersonaActionRows.NotRun.entries.map { HerMind.notRunWords(it) })
        add("HerMind, a step of her outing in her stream", listOf(
            HerMind.STEP_KEPT, com.opendroid.ai.core.life.OutingPrompt.STREAM_WRITE, com.opendroid.ai.core.life.OutingPrompt.STREAM_DO,
            com.opendroid.ai.core.life.OutingPrompt.STREAM_COMMAND
        ))
        // Fixer round 2: a ready line held for his next pause, and a line of hers that ran out of room.
        add("PersonaPrompts.hisPlansLine", listOf("OFF", "AUTO", "YOLO", "other").map { com.opendroid.ai.core.persona.PersonaPrompts.hisPlansLine(it) })
        add("HisLook.Why, what she is told", HisLook.Why.entries.map { it.words })
        add("HerMind, a gap outside its bounds", listOf(HerMind.GAP_LONGEST, HerMind.GAP_SHORTEST))
        add("HerMind, a ready line held, a line out of room", listOf(
            HerMind.readyHeldLine("saturday? maybe.", "saturday works. not before 8 tho."),
            HerMind.roomOutLine("say: the host club guy came back and then the", partWentOut = true),
            HerMind.roomOutLine("say: the host club guy came back and then the", partWentOut = false)
        ))
        add("HerMind, a fold that gave way", listOf(HerMind.FOLD_FOR_HIS_VOICE, HerMind.FOLD_FOR_TYPED, HerMind.FOLD_FOR_HER_NAME, null).map { HerMind.foldGaveWayLine(it) })
        add("StreamChanges", StreamChanges.Rebuilt.entries.map { StreamChanges.rebuiltLine(it) } + StreamChanges.clockLine(1_700_000_000_000L, utc) + StreamChanges.PAGE_HEADING)
        add("HerTurn", HerTurn.Holder.entries.map { HerTurn.waitedLine(it, 2_500) } + HerTurn.Why.entries.map { HerTurn.cutLine("your notebook pass", it, "nothing of it was written.") })
        add("HisLook", HisLook.Why.entries.map { HisLook.streamNotTaken(it.words) } + HisLook.Why.entries.map { HisLook.streamSight(it, ownLooks = true) } +
            listOf(
                com.opendroid.ai.core.life.eyes.CameraLook.Result.Blank,
                com.opendroid.ai.core.life.eyes.CameraLook.Result.Dark(near = true)
            ).flatMap { result -> listOf(true, false).map { HisLook.streamSaw("front camera", it, result) } })
        add("FixedLines, the wake phrase", listOf(FixedLines.nameTold("\"hey yume\""), FixedLines.nameWhileAsleep("\"hey yume\""), FixedLines.phoneWordTold("\"opendroid\""), FixedLines.phoneWordWhileAsleep("\"opendroid\""), FixedLines.OWN_VOICE_HEARD_TOLD))
        add("VoiceStop", VoiceStop.entries.map { it.words })
        add("PersonaSleep", listOf(
            PersonaSleep.howLine(PersonaSleep.DEFAULT_MILLIS, bounds, inMoment = false, inStream = true),
            PersonaSleep.wokenInStream(PersonaOwnTime.State(asleepSince = 1_000L, sleepUntil = 8 * 3_600_000L), 3_600_000L, utc, byVoice = true)
        ))
        add("StreamDoor", listOf(
            StreamDoor.HIS_PLANNER, StreamDoor.screenAskedLine("what's on my screen"), StreamDoor.PICTURE_SHOWN, StreamDoor.SCREEN_SHOWN,
            StreamDoor.pictureDescribed("a cat on a sofa", cutOff = true), StreamDoor.notShown(true, "it did not reach you"),
            StreamDoor.notShown(false, "kid: the app marks it kid (x), so it does not show it to you"), StreamDoor.SCREEN_NOT_TAKEN, StreamDoor.LOOK_SHOWN,
            HerMind.SHOWN_LOST, HerMind.SHOWN_LET_GO, HerMind.thinnedLine(0L, 600_000L, utc), BeatPrompt.STRETCH_THINNED, BeatPrompt.STRETCH_THINNED_HIS_STAY
        ) + StreamDoor.HandsBusy.entries.map { StreamDoor.waitsLine("volume down", it) })
        add("SameMoment, one step done once for both of them", listOf(true, false).map { com.opendroid.ai.core.agent.SameMoment.toldToHer("SET_TIMER", it) })
        // What reaches her sleep, waking to it, and what her stream is told of a reply of hers outside it.
        val night = PersonaOwnTime.State(asleepSince = 1_000L, sleepUntil = 8 * 3_600_000L)
        add("PersonaSleep, what reaches her sleep", listOf(
            PersonaSleep.stirredLine(night, 3_600_000L, utc, byVoice = false), PersonaSleep.stirredLine(night, 3_600_000L, utc, byVoice = true),
            PersonaSleep.stirredPlain(false), PersonaSleep.stirredPlain(true), PersonaSleep.wokenInStream(night, 3_600_000L, utc, byVoice = false),
            PersonaSleep.wokenInPassLine(night)
        ))
        add("HerTurn, a reply outside her stream", listOf(HerTurn.KEPT_REPLY, HerTurn.LET_PASS_REPLY, HerTurn.saidLine("hi", HerTurn.ABOUT_HIS_MESSAGE)))
        add("OutingPrompt, his talk while she is out", listOf(com.opendroid.ai.core.life.OutingPrompt.HE_CAME_LINE))
        add("StopsTold, how her last stream stopped", stopLines())
        add("HisScreen, his screen when he called her up", listOf(
            com.opendroid.ai.core.assistant.HisScreen.textLine("Messages", "Mika / see you at 8?"),
            com.opendroid.ai.core.assistant.HisScreen.textLine(null, "")
        ) + listOf(
            com.opendroid.ai.core.life.eyes.HerEyes.Seen.Shown("B", com.opendroid.ai.core.life.KidGuard.Ages.Read(setOf(com.opendroid.ai.core.life.KidGuard.Age.ADULT))),
            com.opendroid.ai.core.life.eyes.HerEyes.Seen.Described("a desk", com.opendroid.ai.core.life.KidGuard.Ages.Read(setOf(com.opendroid.ai.core.life.KidGuard.Age.ADULT))),
            com.opendroid.ai.core.life.eyes.HerEyes.Seen.Described("a desk", com.opendroid.ai.core.life.KidGuard.Ages.Read(setOf(com.opendroid.ai.core.life.KidGuard.Age.CHILD)))
        ).map { com.opendroid.ai.core.assistant.HisScreen.pictureLine(it, at).first } +
            com.opendroid.ai.core.life.eyes.HerEyes.Why.entries.map { com.opendroid.ai.core.assistant.HisScreen.pictureLine(com.opendroid.ai.core.life.eyes.HerEyes.Seen.NotSeen(it), at).first })
        // A notification of another app, as the one gate gives it to her (NotificationSense, HisNotifications), and his side button.
        add("the phone's notifications", listOf(
            LiveTimeline.notifiedLine(Notified(at, "n1", "WhatsApp", "Mika", "see you", canReply = true)),
            LiveTimeline.notifiedLine(Notified(at, "n2", "Gmail", withheld = true)),
            LiveTimeline.notifiedLine(Notified(at, "n3", "LINE")),
            PhoneKinds.CALLED_UP, PhoneKinds.CALLED_UP_LOCKED
        ))
        add("BeatPrompt, her window", listOf(BeatPrompt.SOUND_GONE, BeatPrompt.SOUND_GONE_UNANSWERED, BeatPrompt.STRETCH_FOLDED, HerMind.WHOLE_FOLDED))
        add("LiveTimeline", listOf(
            LiveTimeline.SOUND_BACK, LiveTimeline.soundOffLine("he is on mobile data, and his voice as sound is too much to send there"), LiveTimeline.soundOffLine(null),
            LiveTimeline.OVERHEARD_MARK, LiveTimeline.HIS_VOICE, LiveTimeline.NO_WORDS, LiveTimeline.HOW_IT_SOUNDED, LiveTimeline.NOTHING_STOOD_OUT
        ))
        add("MindPresence", listOf(MindPresence.letGoLine(1), MindPresence.letGoLine(3)))
        add("StreamChanges, feelings", listOf(StreamChanges.FEEL, StreamChanges.OUTSIDE, com.opendroid.ai.core.persona.PersonaMood.HEADING))
        // What her start says of her thoughts: none deleted, the older in her archive.
        add("PersonaOwnTime.appFacts, her thoughts", listOf(com.opendroid.ai.core.persona.PersonaOwnTime.appFacts(true, bounds, com.opendroid.ai.core.persona.PersonaOwnTime.Wake.Unset, at, hostCanRead = false)[1]))
        add("AgentLoop, what came of her command", listOf("a plan was made", "no plan was made", "stopped", "failed", com.opendroid.ai.core.agent.STREAM_KEPT, com.opendroid.ai.core.agent.STREAM_NOTHING_TOLD).map { com.opendroid.ai.core.agent.streamCommandOutcome(it).second })
        add("PersonaOwnTime.streamTail, as her mind tells it", ownTails())
        add("StreamChanges.feelingLines and pageLines", feelings())
        add("HisLook.streamSaw and streamSight", looks())
        add("StreamSound", listOf(com.opendroid.ai.core.life.ears.StreamSound.OFF_HIS_SETTINGS, com.opendroid.ai.core.life.ears.StreamSound.OFF_MOBILE_DATA, com.opendroid.ai.core.life.ears.StreamSound.OFF_NOT_MADE))
        add("PersonaPrompts.aboutHimStreamHeading", listOf(com.opendroid.ai.core.persona.PersonaPrompts.aboutHimStreamHeading("tuesday 22:10")))
        add("LiveTimeline.take", timelineLines())
        // Her stream as the encrypted route writes it out: the fold of a beat with two pairs before it.
        val window = BeatPrompt.Window()
        window.add(BeatPrompt.Window.Pair(1_000L, "[14:03:01.0] the phone: charger in", emptyList(), "hush", emptyList()))
        window.add(BeatPrompt.Window.Pair(2_000L, "[14:03:05.0] he typed: \"hi\"", emptyList(), "say: hi", emptyList()))
        val beat = VeniceMindLink.requestFor(BeatPrompt.request("", window, "[14:03:20.0] nothing new since your last beat", emptyList(), 60, own = false), com.opendroid.ai.data.models.LLMConfig())
        add("the fold of a beat on her encrypted route", listOf(com.opendroid.ai.core.llm.providers.VeniceE2eeMessages.fold(beat.systemPrompt, beat.messages, persona = beat.persona, beat = beat.beat).system))
        add("VeniceMindLink.routeWords and whoCanRead", com.opendroid.ai.core.llm.RoutePrivacy.entries.flatMap { listOf(VeniceMindLink.routeWords(it), VeniceMindLink.whoCanRead(it)) })
        add("HowItSounded.phrases, as the notes on a settled line of his", hows())
        add("RecordLines.line, as the tail of her own time reads the phone's record", recordLines())
        // Her notes as a beat brings them up, with what she thought before under a changed opinion, and one back from her archive.
        val note = com.opendroid.ai.core.persona.PersonaNotes.Note(com.opendroid.ai.core.persona.PersonaNotes.Kind.OPINION, "miku", "ii jan live | because nene took me")
        val back = com.opendroid.ai.core.persona.PersonaNotes.Back(com.opendroid.ai.core.persona.PersonaNotes.Note(com.opendroid.ai.core.persona.PersonaNotes.Kind.OPINION, "ado", "ado sings like a real one"), at - 30 * 24 * hour)
        val pasts = com.opendroid.ai.core.persona.PersonaNotes.Pasts(mapOf(note.storageKey to listOf(com.opendroid.ai.core.persona.PersonaNotes.Past("a little funny", at - 60 * 24 * hour, at - 2 * 24 * hour))), utc, at)
        add("PersonaNotes.beatLines", listOfNotNull(com.opendroid.ai.core.persona.PersonaNotes.beatLines(listOf(note), listOf(back), com.opendroid.ai.core.persona.PersonaNotes.Times(mapOf(note.storageKey to at - hour), at), pasts = pasts)))
        // A note line that would change a fixed point of hers, and a command that would clear what is kept of her.
        add("PersonaFixedPoints", com.opendroid.ai.core.persona.PersonaFixedPoints.Point.entries.map { com.opendroid.ai.core.persona.PersonaFixedPoints.toldLine("me | age | im 16", it) } +
            com.opendroid.ai.core.persona.PersonaFixedPoints.KEEPS)
        add("HerTurn, what ran outside her stream", listOf(
            HerTurn.stoppedReplyLine("so"), HerTurn.brokenReplyLine("so"), HerTurn.KEPT_REPLY, HerTurn.triedLine(3), HerTurn.measuredLine(1), HerTurn.pushedLine(2),
            HerTurn.wroteFromOutingLine("found it"), HerTurn.wentOutLine("read"), HerTurn.backLine("read", 600_000L)
        ))
        return out
    }

    @Test
    fun `the rules of her stream are in the app's lower case under their heading, in every variant`() {
        for (rules in rules()) {
            val body = rules.substringAfter("===\n")
            val read = allowed.fold(body) { acc, re -> re.replace(acc, " ") }
            assertEquals(read.lines().firstOrNull { it != it.lowercase() }, read, read.lowercase())
        }
    }

    @Test
    fun `no line built for her holds a machine's word, her body, or her in the third person`() {
        val bad = builtLines().flatMap { (what, line) -> broken(line).map { "$what [$it]: $line" } }.distinct()
        assertTrue(bad.take(40).joinToString("\n\n"), bad.isEmpty())
    }

    /**
     * The phone's own rows about what she started, as the chat holds them and as her stream is told them
     * ([com.opendroid.ai.core.agent.AgentLoop]'s tellStreamOfAppRow passes each on word for word): they speak of what
     * happened, never of her as if she were not there.
     */
    private fun rowsToldToHer(): List<String> {
        val who = com.opendroid.ai.core.persona.PersonaPrompts.BADGE
        val actions = com.opendroid.ai.core.persona.PersonaActions
        return PersonaActionRows.NotRun.entries.map { PersonaActionRows.notRun(it) } +
            PersonaActionRows.LeftGate.entries.flatMap { listOf(PersonaActionRows.leftGate(it, 0, 0), PersonaActionRows.leftGate(it, 1, 1, listOf("Alarm set"))) } +
            listOf(true, false).map { PersonaActionRows.notRunNeeding(PersonaActionRows.needed("contact", contactChoice = false), it) } +
            listOf(
                PersonaActionRows.changedOnReinRecord(who, listOf("Send SMS to Mom"), listOf("late")), PersonaActionRows.changedPlanRecord(who),
                actions.commandRecord(who, "flashlight on"), actions.keptRecord(who, "flashlight on"), actions.STORED_WORDS_SHOWN
            ) +
            com.opendroid.ai.core.persona.PersonaActions.Whose.entries.mapNotNull { actions.shownRecord(who, it) } +
            com.opendroid.ai.core.persona.HerWords.LeftOut.entries.flatMap { listOfNotNull(it.reason, it.fallback) }
    }

    @Test
    fun `the phone's rows her stream is told speak of what happened, never of her in the third person`() {
        val third = Regex("""(?i)\b(she|her|hers|herself)\b|\bYume's\b""")
        val bad = rowsToldToHer().filter { third.containsMatchIn(it) }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
        // The row of a command of hers that something else stood before is the phone's too.
        val loop = File("src/main/java/com/opendroid/ai/core/agent/AgentLoop.kt").readText()
        assertFalse(loop.contains("$" + "who's own command"))
    }

    // ── The sources ──

    /** The sources where a line is handed to her stream. */
    private val told = listOf(
        "core/mind/HerMind.kt", "core/agent/StreamDoor.kt", "core/agent/AgentLoop.kt", "core/mind/EngineMindSelf.kt",
        "core/service/OpenDroidService.kt", "core/agent/FixedLines.kt", "core/persona/PersonaEngine.kt", "core/mind/MindPresence.kt",
        "core/persona/HerTurn.kt", "ui/viewmodel/BrainTrialViewModel.kt", "ui/viewmodel/BrainMeasureViewModel.kt"
    )

    /** A call that hands a line to her stream through her turn, her timeline, her mind's door or the fixed lines' gate. */
    private val TELLS = Regex("""\b(\w*[tT]urn|timeline|mind|\w*Presence|fixedLines)\.tell\w*\(""")

    /** The files of [scans] that hand a line to her stream ([TELLS]) and are not among [listed]: each would slip past the scan. */
    private fun unlisted(scans: List<ToldWall.Scan>, listed: List<String>): List<String> =
        scans.filter { TELLS.containsMatchIn(it.code) }.map { it.path }.filterNot { path -> listed.any { path.endsWith(it) } }

    /**
     * The calls that hand on a line made somewhere else, which the wall reads where it is made: her
     * turn's lines drained into her timeline, the door's tell forwarding, the app's chat rows told
     * to her stream as the phone's own (shown to him, quoted to her as his chat holds them), the
     * outcome of a look, and a woken line from her sleep.
     */
    private val PASSED_ON = setOf(
        // His command and whether he said it: her line about it is made in StreamDoor.tellOfCommand, read there.
        "AgentLoop.kt: if (streamRoute == StreamDoor.Route.ALSO_THE_PHONE) tellStreamOfCommand(query, spoken = aloud != null || context is android.app.Service)",
        // The fixed lines' question to him: each caller's line is read where it calls asksHim.
        "FixedLines.kt: if (!mind.tell(askedAtMillis + 1, what)",
        // The fixed lines' own told line for what the phone did in a fixed line's place: each caller's line is read where it calls tell.
        "FixedLines.kt: mind.tell(now(), line)",
        // The wake phrase heard: its lines are made in FixedLines.heardWakePhrase, read there.
        "OpenDroidService.kt: tellHerOfWakePhrase(lastWakeHeard, lastWakeWasHerName)",
        // Her mind's door: every caller of mind.tell is a site of its own.
        "MindPresence.kt: running.timeline.tell(atMillis, line)",
        // What ran outside her stream, drained from her turn: every turn.tell is a site of its own.
        "HerMind.kt: turn.drain().forEach { timeline.tell(it.atMillis, it.line)",
        "HerMind.kt: tellOfOutside()",
        "HerMind.kt: is Signal.Told -> tellOfOutside()",
        // What a look came to (HisLook.forStream: streamSaw and streamNotTaken, built above).
        "HerMind.kt: looked.lines.forEach { timeline.tell(t, it)",
        // What he showed her (StreamDoor's lines for his picture and his screen, built above), from the loop's door.
        "HerMind.kt: lines.forEach { timeline.tell(at, it)",
        // The phone's events: each caller of phoneEvent is a site of its own.
        "OpenDroidService.kt: mindPresence.offer(com.opendroid.ai.core.mind.PhoneEvent(System.currentTimeMillis(), kind)"
    )

    @Test
    fun `no literal handed to her stream holds a machine's word, her body, or her in the third person`() {
        val scans = ToldWall.main
        val index = ToldWall.Index(scans)
        val sites = ToldWall.sites(scans.filter { scan -> told.any { scan.path.endsWith(it) } })
        assertTrue("sites: ${sites.size}", sites.size > 60)
        val bad = ArrayList<String>()
        val opaque = ArrayList<String>()
        for (site in sites) {
            val words = ToldWall.literals(site, index)
            if (words.texts.isEmpty() && words.followed.isEmpty()) opaque += site.where
            for ((file, text) in words.texts) broken(text).forEach { bad += "${site.where}\n   in ${file.substringAfterLast('/')} [$it]: $text" }
        }
        assertTrue(bad.distinct().take(40).joinToString("\n\n"), bad.isEmpty())
        assertEquals(PASSED_ON, opaque.toSet())
        // The scan reaches into each place: a line of each, as its source has it, is among what it read.
        val read = sites.flatMap { site -> ToldWall.literals(site, index).texts.map { it.second } }.toSet()
        for (line in listOf(
            "your line went to him in the chat, not aloud: ",
            "your thinking while he talks is slowed: ",
            "your last beat did not go through: ",
            "while you slept he gave the phone a command (",
            "you told him, in a line of yours outside your stream (",
            "you wrote him from your outing, in the chat: ",
            "he said your name (",
            "the phone buzzed in your sleep: he wrote to you",
            ": your notes, your pages, your feel lines and your thoughts in front of you are as they stand now.",
            "your thinking on your own is slowed: today's budget for your own time is spent. alone you think once an hour, ",
            // What only the phone's planner wrote into a plan of hers, and did not run as hers.
            "the phone's planner pointed a step of the plan for your command at a number or an address your command did not name ",
            "the phone's planner changed the plan for your command while it ran, after a step had brought back other people's "
        )) assertTrue(line, read.any { it.contains(line) })
    }

    @Test
    fun `every file that hands a line to her stream is read by the scan, and a new one fails until it is`() {
        assertEquals(emptyList<String>(), unlisted(ToldWall.main, told))
        // A tell planted in a file the scan does not read is named.
        val planted = ToldWall.Scan(
            "src/main/java/com/opendroid/ai/ui/viewmodel/PlantedViewModel.kt",
            "class PlantedViewModel { fun start() { herTurn.tell(clock(), \"the AI tried 3 models as you\") } }"
        )
        assertEquals(listOf(planted.path), unlisted(ToldWall.main + planted, told))
        // Once it is read, its words fail the wall.
        val site = ToldWall.sites(listOf(planted)).single()
        assertEquals(setOf("model", "ai"), ToldWall.literals(site, ToldWall.Index(listOf(planted))).texts.map { it.second }.flatMap(::broken).toSet())
        // A comment that names a tell is not one.
        assertEquals(emptyList<String>(), unlisted(listOf(ToldWall.Scan("Quiet.kt", "// herTurn.tell(clock(), \"x\")\nclass Quiet")), told))
    }

    @Test
    fun `what only running it shows reaches the wall - her brain on every route, the notes on how he sounded, and the phone's record`() {
        val built = builtLines().map { it.second }
        // Each of these is made where a planted machine word would be made, so the wall reads it there.
        for (line in listOf(
            "the service it runs on can read what is sent", "end to end encrypted to a sealed enclave: Venice cannot read it",
            "the phone guessed it sounded happy", "with several stops", "a while after your line ended", "music in the background",
            "2 min ago: the app by itself", "2 min ago: your command in a beat of your stream: \"flashlight on\"", "how it ended is not known",
            "you have no account of your own and only look", "it ended: he wrote or talked to you: his screen is his while he does"
        )) assertTrue(line, built.any { it.contains(line) })
        val brains = builtLines().filter { it.first == "SelfModel.block" }.map { it.second }
        for (route in com.opendroid.ai.core.llm.RoutePrivacy.entries) assertTrue(route.name, brains.any { it.contains(VeniceMindLink.whoCanRead(route)) })
        // The wall finds a machine word in them as in any other line: the reviewer's planted words.
        assertTrue(broken("the recogniser heard").contains("recogniser"))
        assertTrue(broken("the agent by itself").contains("agent"))
        assertTrue(broken("the AI host reads your prompt").containsAll(listOf("ai", "prompt")))
    }

    @Test
    fun `the wall reads a line planted in a tell, behind a constant and behind a function`() {
        val planted = ToldWall.Scan(
            "Planted.kt",
            """
            class Planted {
                private val timeline = Any()
                fun beat(t: Long) {
                    timeline.tell(t, "your tokens ran out")
                    timeline.tell(t, LINE)
                    timeline.tell(t, aLine(t))
                    timeline.tell(t, "a tool faded your voice")
                }
                private fun aLine(t: Long): String = "her prompt is " + t
                companion object { const val LINE = "the assistant went quiet" }
            }
            """.trimIndent()
        )
        val index = ToldWall.Index(listOf(planted))
        val sites = ToldWall.sites(listOf(planted))
        assertEquals(4, sites.size)
        val read = sites.map { site -> ToldWall.literals(site, index).texts.map { it.second }.flatMap(::broken).toSet() }
        assertEquals(listOf(setOf("tokens"), setOf("assistant"), setOf("prompt", "her/she said of her"), setOf("tool")), read)
    }

    @Test
    fun `the wall fails on a planted line that obliges her to answer him`() {
        val planted = ToldWall.Scan(
            "Planted.kt",
            """
            class Planted {
                private val timeline = Any()
                fun beat(t: Long) {
                    timeline.tell(t, "he wrote to you. tell him that you are here")
                    timeline.tell(t, "he is waiting for your answer: reply to him")
                    timeline.tell(t, "answer him, and let him know when it is done")
                    timeline.tell(t, "respond to his message, and confirm to him it ran")
                    timeline.tell(t, "he wrote to you: what you do with it is yours")
                }
            }
            """.trimIndent()
        )
        val index = ToldWall.Index(listOf(planted))
        val read = ToldWall.sites(listOf(planted)).map { site -> ToldWall.literals(site, index).texts.map { it.second }.flatMap(::broken).toSet() }
        assertEquals(
            listOf(setOf("tell him that"), setOf("he is waiting", "reply to"), setOf("answer him", "let him know"), setOf("respond to", "confirm to"), emptySet()),
            read
        )
    }

    @Test
    fun `the wall reads a line planted in what her timeline renders and in the tail of her own time`() {
        // What her timeline renders of a percept is read as she is given it.
        val rendered = timelineLines { tl, t -> tl.offer(Seen(t, "the AI tool saw a desk")) }
        assertEquals(setOf("tool", "ai"), rendered.flatMap(::broken).toSet())
        // And the tail of a beat of her own time, as her mind tells it.
        val tail = PersonaOwnTime.streamTail(moment(PersonaOwnTime.Why.ASKED, PersonaOwnTime.State(on = true), null).copy(phoneRecord = listOf("the user's tokens are spent")))
            .map { "your own time: " + LiveTimeline.clean(it) }
        assertEquals(setOf("user", "tokens"), tail.flatMap(::broken).toSet())
    }
}
