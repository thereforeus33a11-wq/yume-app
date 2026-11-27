package com.opendroid.ai.core.life.phone

import android.util.Log
import com.opendroid.ai.core.life.HerLog
import com.opendroid.ai.core.life.HerNow
import com.opendroid.ai.core.life.KidGuard
import com.opendroid.ai.core.life.OutgoingGuard
import com.opendroid.ai.core.life.OutingKind
import com.opendroid.ai.core.life.OutingPrompt
import com.opendroid.ai.core.life.OutingRules
import com.opendroid.ai.core.life.OutingStep
import com.opendroid.ai.core.life.OwnLedger
import com.opendroid.ai.core.life.OwnLife
import com.opendroid.ai.core.life.OwnPurpose
import com.opendroid.ai.core.life.eyes.Describe
import com.opendroid.ai.core.life.eyes.Eyes
import com.opendroid.ai.core.life.eyes.HerEyes
import com.opendroid.ai.core.record.OutingEntries
import com.opendroid.ai.core.record.PhoneRecorder
import com.opendroid.ai.core.persona.AffectModel
import com.opendroid.ai.core.life.vision.Change
import com.opendroid.ai.core.life.vision.Perceiver
import com.opendroid.ai.data.models.LLMConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.Random
import java.util.TimeZone

/**
 * One phone-time outing of hers on his screen, lent: one of his apps opened on his unlocked
 * screen, and the loop of look → step call → parse → carry out the verb, until she is done or
 * the screen is his again. It runs inside the host of her outings ([com.opendroid.ai.core.life.OutingHost]),
 * which started it and which Stop cancels.
 *
 * - Each step is one call of hers ([Mind.step]): she is shown a fresh look at the screen, a
 *   picture of the app's window through her eyes where they are open (her own sight where her
 *   brain sees, the describer otherwise; a protected screen is said to be one), and its labels.
 *   She answers with one `do:` of the closed set ([PhoneVerb]); the code's hands carry it out
 *   ([PhoneSpace]), moving as she would ([HumanMotion]), only where the look-only guard lets them
 *   ([LookOnly]).
 * - It ends the instant he takes the screen back ([LendWatch]): a touch, a tap, the screen off or
 *   locked, a call, a notification, another app; the job is cancelled at once, which cuts off any
 *   touch in flight. Before each step the rules of §1.1 for a lent screen are asked: his talk,
 *   her sleep, his switches, power, the ledger, three guard refusals end it. A screen that is his
 *   to answer (a sign-in, a payment, a permission) ends it too.
 * - When it ends, the screen is given back as it was (home, or his app), whenever her app was
 *   launched, however it ended: after a call only once the call is over; where a move of hers
 *   took the app away (a link to another app, a back out of it, a sign-in her tap opened) his
 *   screen is put back all the same. What she started playing is paused, then his sound is put
 *   back. On his yes in the shade, the shade is closed first.
 * - Her log ([HerLog]) gets counts, what she opened by
 *   its label and her search words, never what she thought or what the screen showed (I8). The
 *   phone's record gets the outing as hers in his app ([OutingEntries.phoneTime]).
 */
class PhoneOuting(
    private val time: PhoneTime,
    private val mind: Mind,
    private val ledger: OwnLedger,
    private val log: HerLog,
    private val herNow: HerNow,
    private val life: OwnLife,
    private val power: () -> OutingRules.Snapshot,
    private val his: suspend () -> OutgoingGuard.His,
    private val recorder: PhoneRecorder,
    private val clock: () -> Long,
    private val wait: suspend (Long) -> Unit,
    private val scope: CoroutineScope,
    private val eyes: Eyes? = null,
    private val random: Random = Random()
) {
    /** What the loop asks of her: her settings, her state and one step. */
    interface Mind {
        suspend fun config(): LLMConfig
        fun lifeOn(config: LLMConfig): Boolean
        fun thoughtsShown(config: LLMConfig): Boolean
        suspend fun asleep(): Boolean

        /** One step of hers over [outing]'s text in [app], with [pictures] she sees herself; null when the call failed. */
        suspend fun step(outing: String, sayUsed: Boolean, nowMillis: Long, kid: Boolean, pictures: List<String>, app: String): OutingStep.Step?

        /** Her one line to him of the outing. */
        suspend fun said(line: String, atMillis: Long)

        /** Each step of hers is a beat of her one stream ([OutingHost.Mind.inStream]). */
        fun inStream(): Boolean = false

        /**
         * Her body at [nowMillis] as it moves her hand (1.0.19): sleep pressure from her sleep, and how keyed up or low
         * she is from her emotions. The outing adds what it knows itself: practice in the app and time pressure.
         */
        suspend fun body(nowMillis: Long): MotorModel.Body = MotorModel.Body(fatigue = MotorModel.fatigue(0L, MotorModel.SLEEP_NEED_HOURS.toLong() * 3_600_000L))

        /** Something on his screen mattered to her (1.0.19): a real miss, something found, a scroll refused, an outing that went nowhere. */
        fun happened(appraisal: AffectModel.Appraisal, nowMillis: Long) {}
    }

    /** What the outing came to, for her next moment. Labels are other people's words. */
    data class Came(
        val app: String,
        val steps: Int,
        val minutes: Int,
        val opened: List<String>,
        val taps: Int,
        val scrolls: Int,
        val searches: Int,
        val refused: Int,
        val watchedSeconds: Int,
        val looked: Int,
        val endedBy: HerLog.EndedBy,
        val said: Boolean,
        val untoldDrops: Int,
        val metKid: Boolean,
        /** How his screen was given back. */
        val screenBack: PhoneTime.GaveBack.How = PhoneTime.GaveBack.How.GIVEN
    )

    /**
     * Runs the outing for her `go:` [words] read as [parsed], started at [startedAt]; [hisYes] he
     * let her on the question his settings asked. [stoppedBy] is how the host was told to end it
     * (Stop), and [end] ends it from the watch: the host cancels the job. What it came to goes to
     * [back] once it is over, however it ended, a cancelled job too.
     */
    suspend fun run(
        words: String,
        parsed: OutingKind.Parsed.Phone,
        startedAt: Long,
        hisYes: Boolean,
        withHim: Boolean = false,
        stoppedBy: () -> HerLog.EndedBy?,
        end: (HerLog.EndedBy) -> Unit,
        back: suspend (Came) -> Unit
    ) {
        val installed = time.installed()
        val app = PhoneTime.appFor(parsed.app, installed) ?: parsed.app ?: HisApps.YOUTUBE
        val packageName = installed[app] ?: app.packages.first()
        val kind = parsed.phoneKind
        val logKind = logKindOf(kind)
        // The day's phone time left, read before this outing's own entry counts in it.
        val dayLeft = PhoneTime.MINUTES_PER_DAY - log.phoneMinutes(startedAt)
        val tally = HerLog.Tally()
        val stepsBefore = ledger.recorded(OwnPurpose.OUTING_STEP)
        val eyesBefore = ledger.recorded(OwnPurpose.EYES)
        fun callsSoFar() = tally.calls(ledger.recorded(OwnPurpose.OUTING_STEP) - stepsBefore + ledger.recorded(OwnPurpose.EYES) - eyesBefore)
        val id = log.start(logKind, app.name)
        herNow.doing(logKind, app.name, startedAt, "on his phone in ${app.name.lowercase()} (${OutingPrompt.fenced(words)})")
        tally.at(app.name)
        val motion = HumanMotion(random)
        val goal = PhoneGoal(words, kind)
        // What her hands know of this app: everything she has really done in it, in every outing before this one.
        val knownBefore = log.entries().filter { it.where == app.name }.sumOf { entry ->
            KNOWN_COUNTS.sumOf { key -> entry.counts[key] ?: 0 }
        }
        val watch = LendWatch(startedAt, tug = true)
        var endedBy = HerLog.EndedBy.DONE
        var steps = 0
        var sayUsed = false
        var activeMillis = 0L
        // Her app came to the front; [PhoneSpace.launched] is whether it was opened at all.
        var arrived = false
        var space: PhoneSpace? = null
        val labels = ArrayList<String>()
        var taps = 0
        var scrolls = 0
        var tabs = 0
        var backs = 0
        var watched = 0L
        val searches = ArrayList<String>()
        var heldBack = 0
        val refused = LinkedHashMap<String, Int>()
        var looked = 0
        var untoldDrops = 0
        var metKid = false
        val before = try {
            time.inFront()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            PhoneTime.Before.Unknown
        }
        val own = time.ownPackage
        val launchers = time.launchers()
        val keyboards = time.keyboards()
        // The packages of the app she is in: the one she opened, or the one he switched to and she followed (1.0.17).
        var current: Collection<String> = app.packages
        var watching: AutoCloseable? = null
        var sight: Perceiver? = null
        var quiet: AutoCloseable? = null
        try {
            // His yes was tapped in the shade, which a tap there does not close: closed first, so it is not taken for a notification over her app.
            if (hisYes && time.clearShade()) wait(SHADE_MILLIS)
            watching = time.watch(app.name) { signal ->
                watch.signal(signal, current, own, launchers, keyboards)?.let { end(it.endedBy) }
            }
            quiet = time.quiet()
            var config = mind.config()
            // 1.0.20: her continuous sight, where her eyes are on (his switch and his consent): it looks at his screen by itself
            // while she is on it, on the phone, and nothing leaves the phone by it.
            sight = eyes?.takeIf { it.sees(config) }?.let { time.sight(PhoneGoal.tokens(words), scope) }?.also { it.start() }
            val frames = eyes?.takeIf { it.open(config, clock()) }?.let { minOf(HerEyes.perOuting(config), MAX_FRAMES) } ?: 0
            var framesLeft = frames
            val ownEyes = frames > 0 && eyes?.ownEyes(config) == true
            val here = PhoneSpace(app, packageName, time.hands, motion, his(), watch, clock, wait)
            space = here
            val first = here.begin(parsed, mind.body(clock()).let { it.copy(familiarity = MotorModel.familiarity(knownBefore)) })
            arrived = !first.left
            took(first, tally, app)
            first.searched?.let { searches += it }
            first.guard?.let { heldBack++ }
            if (!arrived) {
                endedBy = HerLog.EndedBy.ERROR
                return
            }
            val history = ArrayList<String>()
            history += OutingPrompt.historyLine(0, "for your go: line the app " + first.line, null)
            // What she has learned in this app from the times before (1.0.21), kept on the phone.
            com.opendroid.ai.core.life.inner.InnerLife.current?.let { inner ->
                inner.busy(SightGate.load(0), "on his phone in ${app.name.lowercase()}")
                val learned = com.opendroid.ai.core.life.inner.Experience.lines(app.name.lowercase(), inner.app(packageName), words)
                if (learned.isNotBlank()) history += learned
            }
            var seenTalk = life.hisActivityAt.value
            var seenTugs = 0
            var seenSwitches = 0
            var tick = clock()
            var lastStepAt = startedAt
            while (true) {
                config = mind.config()
                watch.ending?.let {
                    endedBy = it.endedBy
                    return
                }
                endBefore(config, here)?.let {
                    endedBy = it
                    return
                }
                // 1.0.17: his talk or message ends nothing. It reaches her in her stream as it comes; whether she answers,
                // finishes first or lets it be is hers. She is told it came.
                if (life.talkGoingOn() || life.hisActivityAt.value > seenTalk) {
                    seenTalk = maxOf(life.hisActivityAt.value, clock())
                    history += OutingPrompt.historyLine(steps, "he wrote or talked to you since your last step: it is in your stream, and the outing goes on", null)
                }
                // 1.0.16, the tug of war: his finger was on the screen too since her last step. Told as it is; what she
                // does about it (keeps at it, gives way with do: done, says something to him) is hers.
                if (watch.tugs > seenTugs) {
                    val n = watch.tugs - seenTugs
                    seenTugs = watch.tugs
                    history += OutingPrompt.historyLine(
                        steps,
                        "his finger was on the screen too since your last step (" + (if (n == 1) "once" else "$n times") +
                            "): you both have it, and what you see may have moved under you",
                        null
                    )
                }
                val maxSteps = OwnLife.maxSteps(config)
                val maxMillis = maxMinutes(config, dayLeft) * MINUTE
                if (steps >= maxSteps) {
                    endedBy = HerLog.EndedBy.STEPS
                    break
                }
                if (activeMillis >= maxMillis) {
                    endedBy = HerLog.EndedBy.TIME
                    break
                }
                // 1.0.23: she puts the phone down when it stops holding her: bored, fed up or spent, with nothing she is into
                // here and nothing to show for it, and out of patience for the minutes it has taken. Her state decides, not dice.
                if (com.opendroid.ai.core.life.inner.InnerLife.current?.losesInterest(steps, activeMillis.toDouble() / MINUTE, words, minOf(1.0, goal.gains / 3.0)) == true) {
                    endedBy = HerLog.EndedBy.DONE
                    break
                }
                val screen = here.screen ?: here.look()
                if (screen != null) {
                    // Out of the app without a touch of his: a link of hers to another app, or his doing.
                    if (screen.packageName.isNotBlank() && screen.packageName !in current) {
                        // A switch of his that the phone already told ([watch]'s own listener) is not told again here: it is his
                        // doing, not a move of hers that took her out.
                        if (watch.switches == seenSwitches) {
                            watch.signal(LendWatch.Signal.Front(clock(), screen.packageName), current, own, launchers, keyboards)
                        }
                        // 1.0.17: he put another app in front: she is in it now, and goes on there or goes back, as she likes.
                        if (watch.ending == null && watch.switches > seenSwitches && screen.packageName != own &&
                            screen.packageName !in keyboards && LookOnly.gate(screen) == null
                        ) {
                            seenSwitches = watch.switches
                            val pkg = screen.packageName
                            val home = pkg in launchers
                            val to = HisApps.byPackage(pkg) ?: HisApps.ofLabel(if (home) "his home screen" else pkg.substringAfterLast('.'), pkg)
                            here.follow(to, pkg)
                            current = to.packages
                            history += OutingPrompt.historyLine(
                                steps,
                                "he switched the screen to " + (if (home) "his home screen" else to.name) + ": you are there now. " +
                                    "you can go on there, or go back (back, or open an app from his home screen)",
                                null
                            )
                        }
                    }
                    else seenSwitches = watch.switches
                    if (LookOnly.gate(screen) != null) {
                        watch.signal(LendWatch.Signal.Front(clock(), HisApps.GATE_PACKAGES.first()), current, own, launchers, keyboards)
                    }
                    watch.ending?.let {
                        endedBy = it.endedBy
                        break
                    }
                }
                // Her eyes. With her sight on, the screen is in front of her live (the percept, kept by the loop, about once a
                // second), and a picture goes to the describer or her model only where the sight says the node tree is not
                // enough, and then only the part worth looking at. Without it: one look per step, while looks are left.
                val pictures = ArrayList<String>()
                val wantsPicture = framesLeft > 0 && eyes?.open(config, clock()) == true
                var sightText = ""
                val seen: PhonePrompt.Seen = if (sight != null) {
                    val p = sight.now()
                    sightText = sight.text(lastStepAt)
                    // Through the gate (1.0.21): what changed on the screen is put in front of her only when it is salient and
                    // relevant enough to be noticed; otherwise it is absorbed or never reaches her. What her hands read off the
                    // screen to act on is not affected.
                    if (p != null && sightText.isNotBlank()) {
                        val gate = com.opendroid.ai.core.life.inner.InnerLife.current
                        if (gate != null && gate.gateSight(SightGate.percept(p), words, SightGate.load(steps), clock()).fate != com.opendroid.ai.core.life.inner.Attention.Fate.ATTENDED && steps > 0) sightText = ""
                    }
                    val worth = p == null || p.needsPixels || steps == 0 || p.change.kind == Change.Kind.CUT
                    when {
                        sight.hidden() -> {
                            tally.bump(HIDDEN_SCREENS)
                            PhonePrompt.Seen.Hidden
                        }
                        wantsPicture && worth -> {
                            val region = p?.region?.takeIf { it.area < p.width.toLong() * p.height * DETAIL_MAX_SHARE }
                            look(sight.frame(region), tally, pictures).also { (_, sent) -> if (sent) framesLeft-- }.first
                        }
                        else -> PhonePrompt.Seen.Live(
                            if (frames == 0) "your sight below is live, and no picture is sent anywhere on this outing"
                            else if (framesLeft <= 0) "your sight below is live; no pictures are left on this outing to look closer"
                            else "your sight below is live; the screen's own labels are enough, so no picture was sent"
                        )
                    }
                } else if (framesLeft > 0 && eyes?.open(config, clock()) == true) {
                    look(time.frame(packageName), tally, pictures).also { (_, sent) -> if (sent) framesLeft-- }.first
                } else {
                    PhonePrompt.Seen.NotSeen(if (frames > 0) "no looks are left on this outing" else "your eyes are not open on this outing")
                }
                if (seen is PhonePrompt.Seen.Yourself || seen is PhonePrompt.Seen.Described) looked++
                here.kidOfFrame((seen as? PhonePrompt.Seen.Kid)?.flag)
                val kid = here.kidInFront
                if (kid != null) {
                    metKid = true
                    tally.refused(KidGuard.category(kid))
                }
                val pressure = maxOf(steps.toDouble() / maxSteps.coerceAtLeast(1), activeMillis.toDouble() / maxMillis.coerceAtLeast(1))
                val body = mind.body(clock()).let {
                    it.copy(
                        familiarity = MotorModel.familiarity(knownBefore + taps + scrolls + tabs + backs + searches.size),
                        hurry = MotorModel.hurry(pressure)
                    )
                }
                val facts = PhonePrompt.Facts(
                    words = words,
                    app = app,
                    kind = kind,
                    step = steps + 1,
                    maxSteps = maxSteps,
                    minutesIn = (activeMillis / MINUTE).toInt(),
                    maxMinutes = (maxMillis / MINUTE).toInt(),
                    history = history,
                    sayUsed = sayUsed,
                    searchesLeft = here.searchesLeft,
                    body = body,
                    actionsInApp = knownBefore + taps + scrolls + tabs + backs + searches.size,
                    area = here.screen?.takeIf { it.width > 0 && it.height > 0 }?.let { HumanMotion.Area(it.width, it.height, it.density) },
                    goal = goal,
                    framesLeft = if (frames > 0) framesLeft else null,
                    ownEyes = ownEyes,
                    sight = sightText,
                    inStream = mind.inStream()
                )
                herNow.stepped()
                untoldDrops = 0
                val lookedAt = clock()
                lastStepAt = lookedAt
                val step = mind.step(PhonePrompt.text(facts, here, seen), sayUsed, lookedAt, kid != null, pictures, app.name)
                pictures.clear()
                val now = clock()
                activeMillis += now - tick
                tick = now
                callsSoFar()
                if (step == null) {
                    endedBy = HerLog.EndedBy.ERROR
                    break
                }
                // A beat his voice, his message or a call brought carried this step, and she wrote no do: line in it: she is
                // still on his screen as it was, and her next beat has it again. It was no step of hers there.
                if (step.next !is OutingStep.Next.StillThere) {
                    steps++
                    tally.step(step)
                }
                repeat(step.kidLinesDropped) { tally.refused(KidGuard.LINE_DROPPED) }
                untoldDrops = step.kidLinesDropped
                config = mind.config()
                if (!lendOn(config)) {
                    endedBy = HerLog.EndedBy.SWITCHED_OFF
                    break
                }
                if (mind.asleep()) {
                    endedBy = HerLog.EndedBy.ASLEEP
                    break
                }
                // 1.0.16: a say: line in any step goes to him: how often she writes him is hers.
                if (step.said.isNotEmpty()) {
                    mind.said(step.said, now)
                    sayUsed = true
                }
                val thought = step.thought.takeIf { mind.thoughtsShown(config) }
                val notKept = if (step.kidLinesDropped > 0) " " + KidGuard.NOT_KEPT else ""
                when (val reading = PhoneVerb.of(step.next)) {
                    PhoneVerb.Reading.Finished, PhoneVerb.Reading.CutOff -> {
                        endedBy = HerLog.EndedBy.DONE
                        break
                    }
                    // Nothing is done, and the same screen is in front of her next beat.
                    PhoneVerb.Reading.StillThere -> Unit
                    is PhoneVerb.Reading.Unread ->
                        history += OutingPrompt.historyLine(steps, "the app could not read your do: line, so nothing was done", thought) + notKept
                    is PhoneVerb.Reading.Verb -> {
                        // She reads what was on the screen before she moves: the time it takes, less the time she took to answer.
                        val (chars, japanese) = PhonePrompt.readingSize(here.screen)
                        val readFor = motion.reading(chars, japanese, body)
                        val spent = clock() - lookedAt
                        if (readFor > spent && reading.verb !is PhoneVerb.Refused) wait(readFor - spent)
                        // A scroll after scrolls that brought nothing is not made: she has to choose something else (PhoneGoal).
                        val did = if (goal.blocks(reading.verb)) PhoneSpace.Did(goal.told()) else here.run(reading.verb, body)
                        val gainsBefore = goal.gains
                        val wasBlocked = goal.blocks(reading.verb)
                        goal.after(did, here.screen)
                        // What this was to her: appraised as it is (a miss hinders, a gain helps, a refused scroll is an obstacle, a long fruitless scroll is dull).
                        val felt = when {
                            wasBlocked -> AffectModel.Appraisal(0.4, -0.4, 0.2, 0.6, agency = true)
                            did.misses > 0 -> AffectModel.Appraisal(0.3, -0.25 * minOf(did.misses, 3), 0.1, 0.8, agency = true)
                            goal.gains > gainsBefore -> AffectModel.Appraisal(0.4, 0.4, 0.1, 0.8, novelty = 0.5, agency = true)
                            goal.aimless == 2 && did.scrolled -> AffectModel.Appraisal(0.3, 0.0, 0.0, 0.5, novelty = 0.0)
                            else -> null
                        }
                        felt?.let { mind.happened(it, clock()) }
                        // Her eyes go where her finger went.
                        here.fingerAt?.let { sight?.attend(it.x, it.y, "where you touched") }
                        took(did, tally, app)
                        if (did.opened != null && did.tab == null) {
                            taps++
                            if (labels.size < MAX_LABELS) labels += did.opened
                        }
                        if (did.tab != null) tabs++
                        if (did.scrolled) scrolls++
                        if (did.back) backs++
                        watched += did.watchedMillis
                        did.searched?.let { searches += it }
                        // What this step taught her about the app: where a tap worked, and what failed.
                        com.opendroid.ai.core.life.inner.InnerLife.current?.let { inner ->
                            val opened = did.opened
                            if (opened != null && did.tab == null) {
                                val at = here.fingerAt
                                val w = sight?.now()?.width ?: 0
                                val h = sight?.now()?.height ?: 0
                                inner.learnedApp(packageName) { a ->
                                    com.opendroid.ai.core.life.inner.Experience.tapped(a, opened, if (at != null && w > 0) at.x.toDouble() / w else 0.5, if (at != null && h > 0) at.y.toDouble() / h else 0.5, did.misses == 0, clock())
                                }
                            }
                            if (did.misses > 0) inner.learnedApp(packageName) { a -> com.opendroid.ai.core.life.inner.Experience.failed(a, "tap") }
                        }
                        if (did.typed != null) tally.bump("typed")
                        did.guard?.let { heldBack++ }
                        did.refused?.let { refused[it.words] = (refused[it.words] ?: 0) + 1 }
                        history += OutingPrompt.historyLine(steps, did.line, thought) + notKept
                        if (did.cut) watch.signal(LendWatch.Signal.Cut(clock()), current, own, launchers, keyboards)
                        if (did.left) {
                            endedBy = HerLog.EndedBy.DONE
                            break
                        }
                    }
                }
                log.update(id, tally)
            }
            watch.ending?.let { endedBy = it.endedBy }
        } catch (e: CancellationException) {
            endedBy = watch.ending?.endedBy ?: stoppedBy() ?: HerLog.EndedBy.BROKE_OFF
            throw e
        } catch (e: Exception) {
            endedBy = HerLog.EndedBy.ERROR
            Log.w(TAG, "Her phone time broke off: ${e.javaClass.simpleName}")
        } finally {
            withContext(NonCancellable) {
                try {
                    watching?.close()
                } catch (e: Exception) {
                    Log.w(TAG, "The watch on his screen did not close: ${e.javaClass.simpleName}")
                }
                try {
                    sight?.close()
                } catch (e: Exception) {
                    Log.w(TAG, "Her sight did not close: ${e.javaClass.simpleName}")
                }
                // Her app was launched: the screen is given back, whatever ended it, the app still opening too.
                val launched = space?.launched == true
                val ending = watch.ending
                // What is in front got there by a move of hers, or her app may still come up: his screen is put back all the same.
                val hers = !arrived || ending == LendWatch.Ending.LEFT_APP || ending == LendWatch.Ending.NEEDS_HIM
                val gaveBack = if (launched) giveBack(before, packageName, endedBy, hers) else NOT_OPENED
                // What she started playing stops before his sound comes back: nothing of his played when she took the screen.
                if (launched && quiet != null) {
                    val paused = try {
                        time.pauseHerSound(always = endedBy == HerLog.EndedBy.CALL)
                    } catch (e: Exception) {
                        Log.w(TAG, "Her sound was not paused: ${e.javaClass.simpleName}")
                        false
                    }
                    if (paused) wait(PAUSE_MILLIS)
                }
                try {
                    quiet?.close()
                } catch (e: Exception) {
                    Log.w(TAG, "The sound was not put back: ${e.javaClass.simpleName}")
                }
                val endedAt = clock()
                callsSoFar()
                // What the outing was to her inner life: remembered, and what worked in this app is kept.
                com.opendroid.ai.core.life.inner.InnerLife.current?.let { inner ->
                    inner.free()
                    if (launched) {
                        inner.outingEnded(words, won = goal.gains > 0, steps = steps, now = endedAt)
                        inner.learnedApp(packageName) { a -> com.opendroid.ai.core.life.inner.Experience.walked(a, words, labels.joinToString(" > "), goal.gains > 0, endedAt) }
                    }
                }
                log.end(id, endedBy, tally)
                herNow.nothing()
                recorder.put(
                    OutingEntries.phoneTime(
                        OutingEntries.PhoneTime(
                            app = app.name,
                            words = words,
                            startedAt = startedAt,
                            endedAt = endedAt,
                            hisYes = hisYes,
                            opened = launched,
                            arrived = arrived,
                            scrolls = scrolls,
                            taps = taps,
                            tabs = tabs,
                            backs = backs,
                            watchedMillis = watched,
                            searches = searches.toList(),
                            searchesHeldBack = heldBack,
                            refused = refused.toMap(),
                            ended = com.opendroid.ai.core.life.OutingEnded.onHisScreen(endedBy),
                            gaveBack = gaveBack.words,
                            early = endedBy != HerLog.EndedBy.DONE
                        )
                    )
                )
                try {
                    back(came(app, steps, activeMillis, labels, taps, scrolls, searches.size, refused, watched, looked, endedBy, sayUsed, untoldDrops, metKid).copy(screenBack = gaveBack.how))
                } catch (e: Exception) {
                    Log.w(TAG, "Her coming back from his screen was not kept: ${e.javaClass.simpleName}")
                }
            }
        }
    }

    private fun came(
        app: HisApps.App, steps: Int, activeMillis: Long, labels: List<String>, taps: Int, scrolls: Int, searches: Int,
        refused: Map<String, Int>, watched: Long, looked: Int, endedBy: HerLog.EndedBy, said: Boolean, untoldDrops: Int, metKid: Boolean
    ) = Came(
        app = app.name,
        steps = steps,
        minutes = ((activeMillis + MINUTE / 2) / MINUTE).toInt(),
        opened = labels.toList(),
        taps = taps,
        scrolls = scrolls,
        searches = searches,
        refused = refused.values.sum(),
        watchedSeconds = ((watched + 500) / 1_000).toInt(),
        looked = looked,
        endedBy = endedBy,
        said = said,
        untoldDrops = untoldDrops,
        metKid = metKid
    )

    /** What a verb of hers is counted as. */
    private fun took(did: PhoneSpace.Did, tally: HerLog.Tally, app: HisApps.App) {
        did.opened?.let { if (did.tab == null) tally.opened(it, app.name) else tally.bump(TABS) }
        did.searched?.let { tally.searched(it) }
        if (did.scrolled) tally.bump(SCROLLS)
        if (did.back) tally.bump(BACKS)
        if (did.watchedMillis > 0) tally.bump(WATCHED_SECONDS, ((did.watchedMillis + 500) / 1_000).toInt())
        did.refused?.let { tally.refused(LOOK_ONLY_PREFIX + it.name) }
        did.guard?.let { tally.refused("guard:" + it.name) }
        did.kidSkipped?.let { tally.refused(KidGuard.category(it)) }
        did.quirks.forEach { tally.bump(QUIRK_PREFIX + it.name.lowercase()) }
    }

    /**
     * One look at the app's window through her eyes: the picture, then her own sight or the
     * describer, the age check first either way. What she is shown of it, and whether it went out
     * (a look used). A picture she sees herself goes into [pictures] for the step only (I6).
     */
    private suspend fun look(frame: PhoneTime.Frame, tally: HerLog.Tally, pictures: MutableList<String>): Pair<PhonePrompt.Seen, Boolean> {
        val eyes = eyes ?: return PhonePrompt.Seen.NotSeen("your eyes are not open") to false
        return when (frame) {
            PhoneTime.Frame.Hidden -> {
                tally.bump(HIDDEN_SCREENS)
                PhonePrompt.Seen.Hidden to false
            }
            is PhoneTime.Frame.None -> PhonePrompt.Seen.NotSeen(frame.why) to false
            is PhoneTime.Frame.Taken -> try {
                when (val seen = eyes.describe(frame.bytes, Describe.Source.SCREEN)) {
                    is HerEyes.Seen.Shown -> {
                        pictures += seen.jpegBase64
                        tally.bump(SCREENS_SEEN)
                        PhonePrompt.Seen.Yourself to true
                    }
                    is HerEyes.Seen.Described -> {
                        tally.bump(SCREENS_SEEN)
                        val flag = KidGuard.flagOfPicture(seen.words, seen.ages, clock(), seen.seer)
                        when {
                            flag != null -> PhonePrompt.Seen.Kid(flag)
                            seen.ages !is KidGuard.Ages.Read -> {
                                tally.refused(KidGuard.UNCHECKED)
                                PhonePrompt.Seen.Unchecked(seen.seer)
                            }
                            else -> PhonePrompt.Seen.Described(seen.words, seen.cutOff)
                        } to true
                    }
                    is HerEyes.Seen.NotSeen -> {
                        tally.refused(EYES_PREFIX + seen.why.name)
                        PhonePrompt.Seen.NotSeen(seen.why.words) to seen.why.sent
                    }
                }
            } finally {
                frame.bytes.fill(0)
            }
        }
    }

    /** His switches for a lent screen: her own life, and his screen lent to her. */
    private fun lendOn(config: LLMConfig): Boolean = mind.lifeOn(config) && config.personaLendScreen

    /** His longest outing, and no more than the phone time that was left today when it began ([dayLeft]). */
    private fun maxMinutes(config: LLMConfig, dayLeft: Int): Int = minOf(OwnLife.maxMinutes(config), dayLeft.coerceAtLeast(1))

    /**
     * What ends a lent screen before its next step (§1.1, the lent screen's column): her own life
     * or the lent screen switched off, she lying down, power, fewer than [OwnLedger.Start.STEP]
     * calls on her own left, three guard refusals.
     */
    private suspend fun endBefore(config: LLMConfig, space: PhoneSpace): HerLog.EndedBy? {
        val events = power().copy(
            asleep = mind.asleep(),
            callsLeft = ledger.left(OwnLife.capOf(config)),
            switchedOn = lendOn(config),
            guardRefusals = space.guardRefusals
        ).events()
        if (OutingRules.decide(OutingRules.Activity.LENT_SCREEN, events) < OutingRules.Rule.END) return null
        return when {
            OutingRules.Event.SWITCH_OFF in events -> HerLog.EndedBy.SWITCHED_OFF
            OutingRules.Event.ASLEEP in events -> HerLog.EndedBy.ASLEEP
            OutingRules.Event.GUARD_REFUSALS in events -> HerLog.EndedBy.GUARD
            OutingRules.Event.POWER_LOW in events -> HerLog.EndedBy.POWER
            OutingRules.Event.CALLS_LOW in events -> HerLog.EndedBy.BUDGET
            else -> HerLog.EndedBy.BROKE_OFF
        }
    }

    /**
     * Gives his screen back to how it was. A call is in front of a call's end: then the screen is
     * left alone until the call is over, and given back only if her app is still in front. Never
     * fails the caller; the words say how, for the record.
     */
    private suspend fun giveBack(before: PhoneTime.Before, packageName: String, endedBy: HerLog.EndedBy, hers: Boolean): PhoneTime.GaveBack {
        if (endedBy == HerLog.EndedBy.CALL) {
            scope.launch {
                val until = clock() + CALL_WAIT_MILLIS
                while (clock() < until) {
                    wait(CALL_LOOK_MILLIS)
                    val phone = time.phone()
                    if (!phone.inCall) {
                        // After the call, only her app in front is hers to take away: anything else is his by then.
                        if (phone.screenOn && phone.unlocked) time.giveBack(before, packageName, hers = false)
                        break
                    }
                }
            }
            return PhoneTime.GaveBack(PhoneTime.GaveBack.How.AFTER_CALL, "after the call")
        }
        return try {
            time.giveBack(before, packageName, hers)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "His screen was not given back: ${e.javaClass.simpleName}")
            PhoneTime.GaveBack(PhoneTime.GaveBack.How.FAILED, "not given back: it failed")
        }
    }

    companion object {
        private const val TAG = "PhoneOuting"
        private const val MINUTE = 60_000L

        /** The most pictures of his screen on one outing, whatever her eyes allow. */
        const val MAX_FRAMES = 8

        /** A region of the screen is looked at closely only where it is smaller than this share of it; else the whole window. */
        const val DETAIL_MAX_SHARE = 0.6

        /** The most labels of what she opened kept for her next moment and the log. */
        const val MAX_LABELS = 5

        /** How long the shade is let close before her app opens, after his yes in it. */
        const val SHADE_MILLIS = 450L

        /** How long a pause of her sound is let take before his volume is put back. */
        const val PAUSE_MILLIS = 400L

        private val NOT_OPENED = PhoneTime.GaveBack(PhoneTime.GaveBack.How.NOT_OPENED, "not touched: the app did not open")

        /** After a call, how long the screen waits to be given back, and how often it looks. */
        const val CALL_WAIT_MILLIS = 60 * 60_000L
        const val CALL_LOOK_MILLIS = 2_000L

        const val SCROLLS = "scrolls"

        /** What counts as something done in an app, for how well her hands know it: her log's counts of these (1.0.19). */
        val KNOWN_COUNTS = listOf(HerLog.Tally.OPENED, HerLog.Tally.SEARCHES, "scrolls", "tabs", "backs", "typed")
        const val TABS = "tabs"
        const val BACKS = "backs"
        const val WATCHED_SECONDS = "seconds watched"
        const val SCREENS_SEEN = "screens looked at"
        const val HIDDEN_SCREENS = "screens the app hid"
        const val LOOK_ONLY_PREFIX = HerLog.LOOK_ONLY_PREFIX
        const val QUIRK_PREFIX = "moves "
        const val EYES_PREFIX = "eyes:"

        fun logKindOf(kind: OutingKind.Kind): HerLog.Kind = when (kind) {
            OutingKind.Kind.SCROLL -> HerLog.Kind.SCROLL
            OutingKind.Kind.WATCH -> HerLog.Kind.WATCH
            else -> HerLog.Kind.BROWSE
        }

        /** Her clock in Tokyo at [millis], "23:40". */
        fun tokyo(millis: Long): String =
            SimpleDateFormat("HH:mm", Locale.ENGLISH).apply { timeZone = TimeZone.getTimeZone("Asia/Tokyo") }.format(Date(millis))
    }
}
