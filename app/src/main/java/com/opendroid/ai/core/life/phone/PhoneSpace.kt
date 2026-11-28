package com.opendroid.ai.core.life.phone

import com.opendroid.ai.core.life.KidGuard
import com.opendroid.ai.core.life.OutgoingGuard
import com.opendroid.ai.core.life.OutingKind
import kotlin.math.ceil
import kotlin.math.max

/**
 * One of his apps on his screen, lent, while she is in it: what is in front of her ([screen]),
 * and what each of her verbs does there, carried out by code. She steers; the code's hands move
 * ([Hands]), the way she would ([HumanMotion]), and only where the look-only guard lets them
 * ([LookOnly]): every tap is put to it first, and text goes only into a search box, after
 * [OutgoingGuard] has seen her words. Her moves are marked on the [LendWatch], so that what they
 * cause is not taken for his hand.
 *
 * Kid protection comes first (§1.4): an item that says of itself that a child or a teen made it
 * is marked ([KidGuard.flag]); it is not opened, she does not watch it, and she is shown it as
 * one line. The frame of a screen with a kid in it marks the whole screen ([kidOfFrame]).
 *
 * Every tap goes one way ([tapOn]): the beat before it, then the screen read again; the node must
 * still be where it was and still pass the guard, and the press lands on it and on nothing else
 * inside it ([LookOnly.keepOff], [LookOnly.under]): a post is opened, never its like row.
 *
 * Each verb comes back as a [Did]: one line of what really happened, in the app's words, and
 * what it counts as. Other people's words stay in [screen]; a [Did] line names a label at most.
 */
class PhoneSpace(
    app: HisApps.App,
    /** The installed package of [app] that is opened. */
    packageName: String,
    private val hands: Hands,
    private val motion: HumanMotion,
    private val his: OutgoingGuard.His,
    private val watch: LendWatch,
    private val clock: () -> Long,
    private val wait: suspend (Long) -> Unit,
    private val limits: Limits = Limits()
) {
    /** The app she is in: the one she opened, or (1.0.17) the one he switched to and she followed ([follow]). */
    var app: HisApps.App = app
        private set

    var packageName: String = packageName
        private set

    /**
     * 1.0.17: he switched the screen to [newApp] ([newPackage]) while she was on it: she is in that app now, as
     * anyone holding the phone with him would be. Its screen is read afresh.
     */
    fun follow(newApp: HisApps.App, newPackage: String) {
        app = newApp
        packageName = newPackage
        screen = null
    }

    /** The code's hands on his screen: the accessibility service, behind a door a test replaces. */
    interface Hands {
        /** Opens [packageName] on his screen. */
        suspend fun open(packageName: String): Boolean

        /** What is in front now, or null when nothing can be read. */
        suspend fun screen(): Screen?

        /** Plays [touch] on the screen; false when it was cut off before it ended. */
        suspend fun touch(touch: HumanMotion.Touch): Boolean

        /** Android's back. */
        suspend fun back(): Boolean

        /** Her [words] into the search box [field], and the search run (the keyboard's search key). */
        suspend fun search(field: ScreenNode, words: String): Boolean

        /** Her [words] into the box [field], nothing sent: what is sent she sends herself with a tap. */
        suspend fun type(field: ScreenNode, words: String): Boolean = false

        /** Android's home: the way to his home screen, where she finds an app the way a person does. */
        suspend fun home(): Boolean = false

        /** True where [home] and the launcher can be used to find an app; false where only [open] works (a test's hands). */
        val findsByHand: Boolean get() = false
    }

    data class Limits(val searches: Int = MAX_SEARCHES, val opens: Int = MAX_OPENS)

    /** What a verb of hers came to. */
    data class Did(
        val line: String,
        /** What she opened, by its label (other people's words), or a tab by its name. */
        val opened: String? = null,
        val searched: String? = null,
        /** What she typed into a box (1.0.16). */
        val typed: String? = null,
        val tab: String? = null,
        val scrolled: Boolean = false,
        val back: Boolean = false,
        val watchedMillis: Long = 0L,
        /** A tap the look-only guard refused. */
        val refused: LookOnly.Act? = null,
        /** Her search words held back: they would carry something about him. */
        val guard: OutgoingGuard.Refusal? = null,
        val kidSkipped: KidGuard.Flag? = null,
        /** A move of hers was cut off: something else touched the screen. */
        val cut: Boolean = false,
        /** Whether the screen changed after the move (1.0.19), or null where it could not be read. */
        val moved: Boolean? = null,
        /** How many times her finger came down on nothing before it landed (1.0.19). */
        val misses: Int = 0,
        /** She left the app: a back on its first screen. */
        val left: Boolean = false,
        val quirks: Set<HumanMotion.Quirk> = emptySet()
    )

    /** What is in front of her now: the last screen read. */
    var screen: Screen? = null
        private set

    /** The frame of the screen marked a kid's, or null ([kidOfFrame]). */
    var frameKid: KidGuard.Flag? = null
        private set

    /** Her app was launched on his screen ([begin]): from here the screen is given back, however it ends. */
    @Volatile var launched = false
        private set

    /** How many screens in from the app's first she is: a back from the first leaves the app. */
    var depth = 0
        private set

    var searchesLeft = limits.searches
        private set

    var opensLeft = limits.opens
        private set

    /** Her search words held back in this outing ([OutgoingGuard]): three end it. */
    var guardRefusals = 0
        private set

    /** The items she can open now, numbered from one in the order she is shown them. */
    val items: List<ScreenNode>
        get() {
            val now = screen ?: return emptyList()
            val tabs = tabsOf(now).toSet()
            return now.tappable
                .filter { it !in tabs && !it.editable }
                .filter { LookOnly.tap(it, now, app) == LookOnly.Verdict.Allowed }
                .filter { it.shownLabel.isNotBlank() || now.share(it) >= LookOnly.BIG_SHARE }
                .sortedWith(compareBy<ScreenNode> { it.bounds.top / ROW_PIXELS }.thenBy { it.bounds.left })
                .distinctBy { it.bounds }
                .take(MAX_ITEMS)
        }

    /** The app's tabs now: its bottom bar, a row of tabs at its top, and its tab widgets. */
    val tabs: List<ScreenNode> get() = screen?.let(::tabsOf).orEmpty()

    /** The search box on the screen, or the button that opens one, or null. */
    val search: ScreenNode? get() = screen?.let { now -> now.nodes.firstOrNull { LookOnly.isSearchField(it) } ?: now.tappable.firstOrNull { LookOnly.isSearchButton(it) } }

    /** An item marked as a kid's by what it says of itself, by its number, or null. */
    fun kidOf(item: ScreenNode): KidGuard.Flag? = KidGuard.flag(item.shownLabel, nowMillis = clock())

    /**
     * Something on the screen is marked as a kid's: the frame of it, or what a text on it says of
     * itself (a caption, a bio, a name), or null.
     */
    val kidInFront: KidGuard.Flag?
        get() = frameKid ?: screen?.let { now ->
            now.nodes.asSequence().map { it.label }.filter { it.isNotBlank() }.firstNotNullOfOrNull { KidGuard.flag(it, nowMillis = clock()) }
        }

    /** What her eyes made of the screen now marks it a kid's ([flag]), or clears that. */
    fun kidOfFrame(flag: KidGuard.Flag?) {
        frameKid = flag
    }

    /** The first look of the outing: the app opened, and for a `watch` with words, those searched. */
    suspend fun begin(parsed: OutingKind.Parsed.Phone, body: MotorModel.Body): Did {
        val now = clock()
        trail.clear()
        trail += app.name
        // Opening the app is no touch of hers on the screen: only what the app reports is hers.
        watch.herMove(now, now + OPEN_SETTLE_MILLIS)
        if (hands.findsByHand) {
            // 1.0.16: she finds it as a person does: home, its icon, else his app drawer, else the drawer's search.
            launched = true
            val how = openByHand(body) ?: return Did("i could not bring ${app.name} up: not by its icon on his home screen, not in his apps screen or its search, and not by the phone's own launch", left = true)
            watch.arrived()
            return Did("opened ${app.name} $how")
        }
        if (!hands.open(packageName)) return Did("i could not open ${app.name}", left = true)
        launched = true
        wait(motion.settle(body) + OPEN_SETTLE_MILLIS)
        // A cold start takes a while: it is looked for once more before it counts as not opened.
        if (look()?.packageName !in app.packages) {
            wait(ARRIVE_MILLIS)
            if (look()?.packageName !in app.packages) return Did("${app.name} did not come to the front", left = true)
        }
        watch.arrived()
        val what = parsed.what?.takeIf { it.isNotBlank() && app.videos && parsed.phoneKind == OutingKind.Kind.WATCH }
        if (what != null) {
            val searched = search(what, body)
            return searched.copy(line = "opened ${app.name}, then: " + searched.line)
        }
        return Did("opened ${app.name}")
    }

    /** Reads the screen again; null when it cannot be read. A new screen clears what her eyes marked. */
    suspend fun look(): Screen? {
        val read = hands.screen()
        if (read != null) {
            screen = read
            frameKid = null
        }
        return read
    }

    /** Carries out her verb, with [body]: her pace word is a change of hurry. [PhoneVerb.Done] is the host's; it does nothing here. */
    suspend fun run(verb: PhoneVerb, body: MotorModel.Body): Did = when (verb) {
        is PhoneVerb.Scroll -> scroll(verb, paced(body, verb.pace))
        is PhoneVerb.Open -> open(verb, paced(body, verb.pace))
        is PhoneVerb.Back -> back(paced(body, verb.pace))
        is PhoneVerb.Tab -> tab(verb.name, paced(body, verb.pace))
        is PhoneVerb.Search -> search(verb.words, body)
        is PhoneVerb.Type -> type(verb.words, body)
        is PhoneVerb.Watch -> watching(verb.seconds, body)
        is PhoneVerb.Refused -> Did(LookOnly.told(verb.act), refused = verb.act)
        is PhoneVerb.Draft -> refusedDid(verb.act, about = trail.lastOrNull().orEmpty(), words = verb.words)
        PhoneVerb.Done -> Did("i was done")
    }

    /**
     * A refusal of the guard, as she is told it (1.0.28): what would act in public as him ([LookOnly.HELD]) is held as a
     * draft for him to approve, with what she had in front of her and her own words, and nothing of it is done.
     */
    /** What a tap that was not pressed came to: a refusal at the door is held as a draft where it would act as him. */
    private fun didOf(tapped: Tapped): Did =
        if (tapped is Tapped.Refused) refusedDid(tapped.act, about = trail.lastOrNull().orEmpty()) else tapped.did()

    private fun refusedDid(act: LookOnly.Act, about: String, words: String = ""): Did {
        if (act in LookOnly.HELD) {
            OutgoingGuard.check(words, his)?.let {
                guardRefusals++
                return Did(OutgoingGuard.TOLD, guard = it)
            }
            com.opendroid.ai.core.life.HerDrafts.hold(app.name, act.words, about, words)
        }
        return Did(LookOnly.told(act), refused = act)
    }

    /** Her own word for pace is a change of hurry: quick is more, slow is less. */
    private fun paced(body: MotorModel.Body, pace: PhoneVerb.Pace?): MotorModel.Body = when (pace) {
        null -> body
        PhoneVerb.Pace.QUICK -> body.hurried(PACE_HURRY)
        PhoneVerb.Pace.SLOW -> body.hurried(-PACE_HURRY)
    }

    // ── Where she is: the real screen, the way she came, how far down the list ──────────

    /** The screens she has come through in this app, from its first to the one she is on: her way, as a breadcrumb. */
    val breadcrumb: List<String> get() = trail.toList()

    private val trail = ArrayList<String>()

    /** How far she has scrolled down the list on this screen, in screens (a screen is the height of the display); negative is back above where she began. */
    var scrolledScreens = 0.0
        private set

    /** The last hand fact: what her finger did and what came of it, one plain line. */
    var lastHand: String? = null
        private set

    /** Where her finger is, or null before it has touched anything: the thumb's rest. */
    private var finger: HumanMotion.Point? = null

    // ── The verbs ───────────────────────────────────────────────────────────────────────

    /**
     * One scroll: the thumb's stroke ([HumanMotion.scroll]), then the screen read again. She judges it by what she sees: the
     * list moved on, or it did not. A swipe that did not move a page that should have turned she does again, slower.
     */
    private suspend fun scroll(verb: PhoneVerb.Scroll, body: MotorModel.Body): Did {
        val area = area() ?: return Did("the screen could not be read, so nothing was scrolled")
        val before = screen?.signature
        val quirks = HashSet<HumanMotion.Quirk>()
        var at = body
        var moved: Boolean? = null
        var facts = ""
        var screens = 0.0
        for (attempt in 1..SCROLL_TRIES) {
            val plan = motion.scroll(area, verb.down, app.shape, at, verb.bit)
            if (!perform(plan)) return Did("my scroll was cut off: something else touched the screen", cut = true)
            finger = plan.touches.lastOrNull()?.end
            quirks += plan.quirks
            wait(motion.settle(at))
            val read = look()
            moved = if (read == null || before == null) null else read.signature != before
            val stroke = plan.strokes.firstOrNull()
            if (stroke != null) {
                facts = "my thumb swiped ${mm(stroke.actualMm)} mm in ${stroke.millis} ms" +
                    (if (stroke.reachLimited) " (as far as it reaches from where i hold the phone)" else "")
                if (moved == true) screens += stroke.actualMm / (area.height / MotorModel.pxPerMm(area))
            }
            if (moved == false && HumanMotion.Quirk.SHORT in plan.quirks && attempt < SCROLL_TRIES) {
                facts += ", it fell short and the screen did not move, so i did it again, slower"
                at = at.hurried(-0.3)
                continue
            }
            break
        }
        if (moved == true) scrolledScreens += if (verb.down) screens else -screens
        val end = screen?.scroller?.let { if (verb.down) !it.canScrollForward else !it.canScrollBackward }
        val result = when {
            moved == true -> "the screen moved on"
            moved == false && end == true -> "the screen did not change: this list ends here"
            moved == false -> "the screen did not change"
            else -> "i could not read what came of it"
        }
        val which = if (verb.down) "down" else "up"
        val how = if (verb.bit) " a bit" else ""
        lastHand = "$facts; $result"
        return Did("scrolled $which$how; $facts; $result", scrolled = true, moved = moved, quirks = quirks)
    }

    private suspend fun open(verb: PhoneVerb.Open, body: MotorModel.Body): Did {
        val now = screen ?: return Did("the screen could not be read, so nothing was tapped")
        if (opensLeft <= 0) return Did("i opened as much as an outing opens, so nothing was tapped")
        val shown = items
        var byMemory = false
        val target = when {
            verb.n != null -> shown.getOrNull(verb.n - 1) ?: return Did("there is no item ${verb.n} on the screen, so nothing was tapped")
            verb.words != null -> named(verb.words, now)
                // 1.0.22: no label matched; where a tap on it worked here before, checked against what is there now.
                ?: remembered(verb.words, now)?.also { byMemory = true }
                ?: return Did("nothing on the screen reads \"${verb.words}\", so nothing was tapped")
            else -> return Did("nothing was named, so nothing was tapped")
        }
        // The guard first, every time: a node her words found need not be one she was shown.
        (LookOnly.tap(target, now, app) as? LookOnly.Verdict.Refused)?.let { return refusedDid(it.act, about = target.shownLabel) }
        // An item that says it is a kid's, or anything on a screen her eyes found a kid on, is not opened.
        (kidOf(target) ?: frameKid)?.let { return Did(KidGuard.skipped(it), kidSkipped = it) }
        val label = target.shownLabel.ifBlank { "a picture or a video" }
        val before = now.signature
        val tapped = tapOn(target, body)
        if (tapped !is Tapped.Pressed) return didOf(tapped)
        opensLeft--
        wait(motion.settle(body) + OPEN_SETTLE_MILLIS)
        val read = look()
        val changed = read?.let { it.signature != before }
        if (changed != false) {
            depth++
            trail += short(label)
            scrolledScreens = 0.0
        }
        val result = when (changed) {
            true -> "the screen changed"
            false -> "nothing on the screen changed"
            null -> "i could not read what came of it"
        }
        val memory = if (byMemory) "; no label said it, i went by where it was last time" else ""
        lastHand = "${tapped.hand}$memory; $result"
        return Did("tapped \"${short(label)}\"; ${tapped.hand}$memory; $result", opened = short(label), moved = changed, misses = tapped.misses, quirks = tapped.quirks)
    }

    private suspend fun back(body: MotorModel.Body): Did {
        // A back from the app's first screen would leave it: she is done in it.
        if (depth <= 0) return Did("i was on ${app.name}'s first screen, so a back left it", left = true)
        wait(motion.beat(body))
        val now = clock()
        val before = screen?.signature
        // Android's back is no touch on the screen: only what the app reports after it is hers.
        watch.herMove(now, now + BACK_MILLIS)
        if (!hands.back()) return Did("android's back did not go through")
        depth--
        if (trail.size > 1) trail.removeAt(trail.lastIndex)
        scrolledScreens = 0.0
        wait(motion.settle(body))
        val read = look()
        val changed = read?.let { it.signature != before }
        val result = if (changed == false) "; the screen did not change" else ""
        lastHand = "i went back$result"
        return Did("went back$result", back = true, moved = changed)
    }

    private suspend fun tab(name: String, body: MotorModel.Body): Did {
        val now = screen ?: return Did("the screen could not be read, so no tab was tapped")
        val wanted = LookOnly.normal(name)
        val bar = tabsOf(now)
        // Her words name the tab: its own name, or a part of it ("following" for "Following · 3 new"); never a tab whose name is a part of hers.
        val target = bar.firstOrNull { LookOnly.normal(it.shownLabel) == wanted }
            ?: bar.firstOrNull { wanted.length >= 2 && LookOnly.normal(it.shownLabel).contains(wanted) }
            ?: return Did("${app.name} shows no tab \"$name\" here, so nothing was tapped")
        (LookOnly.tap(target, now, app, asTab = true) as? LookOnly.Verdict.Refused)?.let { return refusedDid(it.act, about = target.shownLabel) }
        val before = now.signature
        val tapped = tapOn(target, body, asTab = true)
        if (tapped !is Tapped.Pressed) return didOf(tapped)
        // A tab is a first screen of its own.
        depth = 0
        wait(motion.settle(body) + OPEN_SETTLE_MILLIS / 2)
        val read = look()
        val label = short(target.shownLabel)
        trail.clear()
        trail += app.name
        trail += label
        scrolledScreens = 0.0
        val result = if (read != null && read.signature == before) "nothing on the screen changed" else "the screen changed"
        lastHand = "${tapped.hand}; $result"
        return Did("went to the tab \"$label\"; ${tapped.hand}; $result", tab = label, misses = tapped.misses, quirks = tapped.quirks)
    }

    private suspend fun search(words: String, body: MotorModel.Body): Did {
        if (searchesLeft <= 0) return Did("no searches are left on this outing, so nothing was searched")
        OutgoingGuard.check(words, his)?.let {
            guardRefusals++
            return Did(OutgoingGuard.TOLD, guard = it)
        }
        var now = screen ?: return Did("the screen could not be read, so nothing was searched")
        var field = now.nodes.firstOrNull { LookOnly.isSearchField(it) }
        if (field == null) {
            val button = now.tappable.firstOrNull { LookOnly.isSearchButton(it) }
                ?: return Did("${app.name} shows no search here: go to its first screen or its search tab first")
            (LookOnly.tap(button, now, app) as? LookOnly.Verdict.Refused)?.let { return refusedDid(it.act, about = button.shownLabel) }
            val tapped = tapOn(button, body)
            if (tapped !is Tapped.Pressed) return didOf(tapped)
            depth++
            trail += "search"
            wait(motion.settle(body) + OPEN_SETTLE_MILLIS / 2)
            now = look() ?: return Did("the screen could not be read, so nothing was searched")
            field = now.nodes.firstOrNull { LookOnly.isSearchField(it) } ?: return Did("${app.name}'s search opened no box to type in")
        }
        (LookOnly.typing(field) as? LookOnly.Verdict.Refused)?.let { return refusedDid(it.act, about = field.shownLabel) }
        val tapped = tapOn(field, body, field = true)
        if (tapped !is Tapped.Pressed) return didOf(tapped)
        field = tapped.node
        // The keyboard comes up: she looks for it, then types on its keys.
        wait(motion.settle(body))
        look()
        val typed = keys(field, words, body, search = true)
        if (!typed.ok) return Did("${app.name}'s search box did not take the words")
        searchesLeft--
        wait(motion.settle(body) + SEARCH_SETTLE_MILLIS)
        look()
        trail += "searched \"${short(words)}\""
        scrolledScreens = 0.0
        lastHand = typed.hand
        return Did("searched ${app.name} for \"${short(words)}\"; ${typed.hand}", searched = words)
    }

    /** Where her finger last came off the glass, or null before any touch (her eyes go there). */
    val fingerAt: HumanMotion.Point? get() = finger

    /** The box she last tapped, where her next words go. */
    private var lastField: Box? = null

    /**
     * Her words into a box on the screen (1.0.16): the one she last tapped, else the only one, else
     * the lowest (where a comment or a message box sits). Nothing is sent: a send is her own tap.
     * [OutgoingGuard] still sees her words first: details about him do not go out.
     */
    private suspend fun type(words: String, body: MotorModel.Body): Did {
        OutgoingGuard.check(words, his)?.let {
            guardRefusals++
            return Did(OutgoingGuard.TOLD, guard = it)
        }
        val now = screen ?: return Did("the screen could not be read, so nothing was typed")
        val boxes = now.nodes.filter { it.editable && !LookOnly.settingsHis(it, now) }
        var field = boxes.firstOrNull { it.bounds == lastField } ?: boxes.singleOrNull() ?: boxes.maxByOrNull { it.bounds.bottom }
            ?: return Did("${app.name} shows no box to type in here: tap where i want to write first")
        (LookOnly.typing(field) as? LookOnly.Verdict.Refused)?.let { return refusedDid(it.act, about = field.shownLabel) }
        (LookOnly.tap(field, now, app) as? LookOnly.Verdict.Refused)?.let { return refusedDid(it.act, about = field.shownLabel) }
        val tapped = tapOn(field, body, field = true)
        if (tapped !is Tapped.Pressed) return didOf(tapped)
        field = tapped.node
        lastField = field.bounds
        wait(motion.settle(body))
        look()
        val typed = keys(field, words, body, search = false)
        if (!typed.ok) return Did("the box did not take my words")
        wait(motion.settle(body))
        look()
        lastHand = typed.hand
        return Did("typed \"${short(words)}\"; ${typed.hand}", typed = words)
    }

    /** What typing came to: whether the box took it, what it ended up reading, and the plain fact of it. */
    private class Typed(val ok: Boolean, val hand: String)

    /**
     * Her [words] on the keyboard ([MotorModel.typing]): each press is a reach to a real key of the keyboard window, so
     * a wrong key is the thumb landing nearer its neighbour. The box shows the text as it stands after each press
     * (a wrong key too, and the backspaces that fix it), and ends reading [MotorModel.Typing.finalText]; for a
     * [search] the keyboard's search key is then pressed.
     */
    private suspend fun keys(field: ScreenNode, words: String, body: MotorModel.Body, search: Boolean): Typed {
        val s = screen
        val area = s?.let(::areaOf)
        val kb = s?.keyboard ?: area?.let { Box(0, (it.height * KEYBOARD_FALLBACK).toInt(), it.width, it.height) }
        val typing = if (area != null && kb != null) motion.typing(words, kb, area, body) else null
        val at = clock()
        // On the keyboard's real keys (1.0.21): each press a touch of hers on the key the thumb landed nearest, her typos
        // and her fixes real; she reads the box back. 1.0.22: capitals go through shift and digits and marks through the
        // symbols layer, each a press of its own. Only on a keyboard that was found, and not where the keys failed her
        // before in this app. Otherwise, or if the keys do not take, the text goes in as before (set text).
        val pkg = s?.packageName.orEmpty()
        val inner = com.opendroid.ai.core.life.inner.InnerLife.current
        val experience = inner?.app(pkg) ?: com.opendroid.ai.core.life.inner.Experience.App()
        val realKeys = typing != null && s?.keyboard != null &&
            words.all { MotorModel.layerOf(it) != null } && com.opendroid.ai.core.life.inner.Experience.tryRealKeys(experience)
        val byKeys = if (realKeys && typing != null) tapKeys(field, typing, body) else null
        if (realKeys) inner?.learnedApp(pkg) { a -> com.opendroid.ai.core.life.inner.Experience.typedOnKeys(a, byKeys != null) }
        // Her words go in by the accessibility service, not by a touch: only what the app reports is hers.
        if (byKeys == null) watch.herMove(at, at + (typing?.totalMillis ?: 0L) + SEARCH_MILLIS)
        if (typing != null && byKeys == null) {
            val step = max(1, ceil(typing.events.size / MAX_REPLAYS.toDouble()).toInt())
            // Each state of the box is shown as she goes; where the box will not take a half-written line she keeps typing
            // (the time passes) and the final text goes in at the end, which is what decides.
            var shows = true
            typing.events.forEachIndexed { i, e ->
                wait(e.delayMillis)
                if (shows && i < typing.events.lastIndex && i % step == 0 && e.text.isNotEmpty() && !hands.type(field, e.text)) shows = false
            }
        }
        val written = byKeys?.shown ?: typing?.finalText ?: words
        // Typed on the real keys, a box that shows it needs nothing more; a search then presses the keyboard's search key.
        val ok = if (byKeys != null && !search) true else if (search) hands.search(field, written) else hands.type(field, written)
        val fact = when {
            byKeys != null -> byKeys.fact
            typing == null -> "i typed it"
            typing.typos == 0 -> "i typed it on the keyboard, ${mm(typing.totalMillis / 1_000.0)} s, every key right"
            typing.finalText == words -> "i typed it on the keyboard, ${mm(typing.totalMillis / 1_000.0)} s: ${typing.typos} wrong key(s), i noticed and fixed them"
            else -> "i typed it on the keyboard, ${mm(typing.totalMillis / 1_000.0)} s: ${typing.typos} wrong key(s), and one is still in what it says: \"${short(typing.finalText)}\""
        }
        return Typed(ok, fact)
    }

    /**
     * Her typing as real touches on the keyboard ([MotorModel.Typing]): every press is a tap where the thumb landed (the wrong
     * key too, and the backspaces that fix it), timed by the same model. When it is over she reads the box back; what it shows
     * is what she typed (letter case is the keyboard's own: a keyboard that capitalises a sentence for her has done so, and a
     * shift she pressed on top of that is what a person would have done too). Returns null when a tap was not taken or the box shows something
     * else entirely, so the caller puts the text in the other way.
     */
    private class ByKeys(val shown: String, val fact: String)

    private suspend fun tapKeys(field: ScreenNode, typing: MotorModel.Typing, body: MotorModel.Body): ByKeys? {
        val start = clock()
        watch.herMove(start, start + typing.totalMillis + SEARCH_MILLIS)
        for (e in typing.events) {
            wait(e.delayMillis)
            val x = e.x ?: continue
            val y = e.y ?: continue
            val held = MotorModel.contactMillis(body)
            val tap = HumanMotion.Touch(listOf(HumanMotion.Part(listOf(HumanMotion.Point(x.toFloat(), y.toFloat()), HumanMotion.Point(x.toFloat() + 0.5f, y.toFloat() + 0.5f)), held)))
            if (!press(tap)) return null
        }
        wait(motion.settle(body))
        look()
        val shown = screen?.nodes?.firstOrNull { it.editable && it.bounds == field.bounds }?.text.orEmpty()
        val want = typing.finalText
        val matches = shown.trim().equals(want.trim(), ignoreCase = true)
        // Something else entirely (the keys went to another place): not taken. A near miss (its own autocorrect) is hers to leave.
        if (!matches && shown.length < want.length / 2) return null
        // A digit or a mark she typed through the symbols layer that is not in the box: the layer was not what she thought it was.
        fun marks(t: String) = t.count { !it.isLetter() && it != ' ' }
        if (!matches && marks(want) > 0 && marks(shown) != marks(want)) return null
        val fact = when {
            typing.typos == 0 -> "i typed it on the real keys, ${mm(typing.totalMillis / 1_000.0)} s, every key right"
            matches -> "i typed it on the real keys, ${mm(typing.totalMillis / 1_000.0)} s: ${typing.typos} wrong key(s), i noticed and fixed them"
            else -> "i typed it on the real keys, ${mm(typing.totalMillis / 1_000.0)} s, and the box reads \"${short(shown)}\""
        }
        return ByKeys(shown.ifBlank { want }, fact)
    }

    /**
     * His home screen, then the app by its label the way a person finds it: its icon there, else his apps screen (a
     * swipe up, or the button where a launcher draws one) page by page, else its search box with the name typed, and
     * where none of that finds it the phone's own launch, said plainly. Every touch is hers and marked; his touch ends
     * it as any. Returns how it came to open, or null only when even the launch did not bring it up (1.0.20: the
     * hunt used to end the outing there, on his home screen, after a few swipes up).
     */
    private suspend fun openByHand(body: MotorModel.Body): String? {
        val name = app.name
        suspend fun pressNode(node: ScreenNode, s: Screen): Boolean {
            val area = areaOf(s) ?: return false
            var at = body
            repeat(TAP_TRIES) {
                val pressed = motion.press(area, node.bounds, at, emptyList(), finger ?: MotorModel.rest(area)) { x, y -> blocked(x, y, node, s) } ?: return false
                if (!press(pressed.touch)) return false
                finger = pressed.touch.end
                if (pressed.aim.inside) return true
                at = at.hurried(-0.35)
                wait(MISS_LOOK_MILLIS)
            }
            return false
        }
        fun inApp(): Boolean = screen?.packageName?.let { it in app.packages } == true
        suspend fun arrivedNow(): Boolean {
            look()
            if (inApp()) return true
            wait(ARRIVE_MILLIS)
            look()
            return inApp()
        }
        suspend fun tapIcon(node: ScreenNode, s: Screen): Boolean {
            if (!pressNode(node, s)) return false
            wait(motion.settle(body) + OPEN_SETTLE_MILLIS)
            return arrivedNow()
        }
        // A screen that has settled: read again while it is empty or not there (a launcher draws late after the home key).
        suspend fun read(): Screen? {
            var s: Screen? = null
            repeat(READ_TRIES) {
                s = hands.screen()
                if (s != null && s!!.nodes.isNotEmpty()) return s
                wait(READ_RETRY_MILLIS)
            }
            return s ?: hands.screen()
        }
        suspend fun scan(from: Screen?, how: String): String? {
            var s = from
            repeat(DRAWER_PAGES) { page ->
                val icon = s?.let { LauncherSeen.iconFor(it, name) }
                if (icon != null && tapIcon(icon, s!!)) return how
                val here = s ?: return null
                if (page == DRAWER_PAGES - 1) return null
                val before = here.signature
                val area = areaOf(here) ?: return null
                if (!perform(motion.scroll(area, true, HisApps.Shape.FEED, body))) return null
                wait(motion.settle(body) + DRAWER_MILLIS)
                s = read()
                // The page did not move: the end of the list.
                if (s?.signature == before) return null
            }
            return null
        }
        // The phone's own launch: the app is brought up, and what happened is said as it is.
        suspend fun launch(why: String): String? {
            val at = clock()
            watch.herMove(at, at + OPEN_SETTLE_MILLIS)
            if (!hands.open(packageName)) return null
            wait(motion.settle(body) + OPEN_SETTLE_MILLIS)
            return if (arrivedNow()) "by the phone's own launch ($why)" else null
        }
        var at = clock()
        watch.herMove(at, at + HOME_MILLIS)
        if (!hands.home()) return launch("the home key did not go through")
        wait(motion.settle(body) + HOME_MILLIS)
        var s = read()
        s?.let { screen = it }
        // 1. Its icon on the home screen: by any node that says its name, a bare label under an icon too.
        s?.let { LauncherSeen.iconFor(it, name) }?.let { if (tapIcon(it, s!!)) return "on his home screen" }
        // 2. A button for the apps screen, where the launcher draws one.
        s?.let { LauncherSeen.appsButton(it) }?.let { button ->
            if (pressNode(button, s!!)) {
                wait(motion.settle(body) + DRAWER_MILLIS)
                scan(read(), "in his app drawer")?.let { return it }
                s = read()
            }
        }
        // 3. A swipe up from the home screen. If nothing on the screen changed, the launcher has no swipe for it: she knows that and does not repeat it.
        var drawer = s?.let { LauncherSeen.isDrawer(it) } == true
        val area = s?.let(::areaOf)
        if (area != null && !drawer) {
            val before = s!!.signature
            if (perform(motion.scroll(area, true, HisApps.Shape.FEED, body))) {
                wait(motion.settle(body) + DRAWER_MILLIS)
                val after = read()
                drawer = after != null && (after.signature != before)
                if (drawer) s = after
            }
        }
        if (drawer) scan(s, "in his app drawer")?.let { return it }
        // 4. The search of the apps screen: its box, or the button that opens one, then the name typed.
        var now = read()
        var box = now?.let { LauncherSeen.searchBox(it) }
        if (box == null && now != null) {
            LauncherSeen.searchButton(now)?.let { button ->
                if (pressNode(button, now!!)) {
                    wait(motion.settle(body))
                    now = read()
                    box = now?.let { LauncherSeen.searchBox(it) }
                }
            }
        }
        if (box != null && now != null) {
            screen = now
            if (keys(box!!, name, body, search = false).ok) {
                wait(motion.settle(body) + SEARCH_SETTLE_MILLIS)
                val found = read()
                found?.let { LauncherSeen.iconFor(it, name) }?.let { if (tapIcon(it, found)) return "through his app drawer's search" }
            }
        }
        // 5. Not found by hand: the phone's own launch.
        return launch("its icon was not found on his home screen or in his apps screen")
    }

    private suspend fun watching(seconds: Int, body: MotorModel.Body): Did {
        kidInFront?.let { return Did(KidGuard.skipped(it), kidSkipped = it) }
        val millis = motion.watch(seconds, body)
        wait(millis)
        look()
        return Did("i stayed on it for ${(millis + 500) / 1_000} s", watchedMillis = millis)
    }

    // ── The hands ───────────────────────────────────────────────────────────────────────

    /** What a tap of hers came to. */
    private sealed class Tapped {
        /** Pressed on [node], as the screen was read right before the press; [hand] what her finger did. */
        data class Pressed(val node: ScreenNode, val quirks: Set<HumanMotion.Quirk>, val hand: String, val misses: Int = 0) : Tapped()
        data class Refused(val act: LookOnly.Act) : Tapped()

        /** Not pressed, and why, in the app's words. */
        data class NotPressed(val line: String) : Tapped()
        data object Cut : Tapped()

        fun did(): Did = when (this) {
            is Pressed -> Did("tapped")
            is Refused -> Did(LookOnly.told(act), refused = act)
            is NotPressed -> Did(line)
            Cut -> Did("my tap was cut off: something else touched the screen", cut = true)
        }
    }

    /**
     * One tap of hers on [target], the one way every tap is made: she picks it among what is on the screen (a beat
     * that grows with how many things there are), then the screen is read again (a feed moves while she looks), the
     * node found where it was, put to the guard again ([LookOnly.tap], or [LookOnly.typing] for a search [field]),
     * and the finger aimed ([HumanMotion.press]): it is never let come down over another control, inside the target
     * or beside it ([LookOnly.keepOff], [LookOnly.under]). When it comes down on nothing, a real miss, she sees
     * that and aims again slower, up to [TAP_TRIES] times. Nothing is pressed where any of the guard fails.
     */
    private suspend fun tapOn(target: ScreenNode, body: MotorModel.Body, asTab: Boolean = false, field: Boolean = false): Tapped {
        var at = body
        var misses = 0
        var lastMiss = ""
        for (attempt in 1..TAP_TRIES) {
            val choices = if (attempt == 1) max(2, items.size + tabs.size) else 2
            for (move in motion.lead(at, choices).moves) if (move is HumanMotion.Move.Wait) wait(move.millis)
            val fresh = hands.screen() ?: return Tapped.NotPressed("the screen could not be read, so nothing was tapped")
            if (fresh.packageName.isNotBlank() && fresh.packageName !in app.packages) return Tapped.NotPressed("${app.name} was no longer in front, so nothing was tapped")
            val node = fresh.tappable.firstOrNull { it.bounds == target.bounds && same(it, target) }
                ?: fresh.nodes.firstOrNull { field && it.editable && it.bounds == target.bounds }
                ?: return Tapped.NotPressed("the screen moved before my tap, so nothing was tapped: look again")
            val verdict = if (field) LookOnly.typing(node) else LookOnly.tap(node, fresh, app, asTab)
            (verdict as? LookOnly.Verdict.Refused)?.let { return Tapped.Refused(it.act) }
            val keepOff = when (val off = LookOnly.keepOff(node, fresh, app)) {
                is LookOnly.KeepOff.Refused -> return Tapped.Refused(off.act)
                is LookOnly.KeepOff.Boxes -> off.boxes
            }
            val area = areaOf(fresh) ?: return Tapped.NotPressed("the screen could not be read, so nothing was tapped")
            val pressed = motion.press(area, node.bounds, at, keepOff, finger ?: MotorModel.rest(area)) { x, y -> blocked(x, y, node, fresh) }
                ?: return Tapped.NotPressed("every spot of it is under another button, so nothing was tapped")
            val touch = pressed.touch
            // The point itself: the smallest control under it must be what she tapped, or nothing.
            if (blocked(touch.start.x.toDouble(), touch.start.y.toDouble(), node, fresh)) {
                return Tapped.NotPressed("the spot under my finger was another button, so nothing was tapped")
            }
            if (!press(touch)) return Tapped.Cut
            finger = touch.end
            if (pressed.aim.inside) {
                val after = if (misses > 0) ", after $misses miss${if (misses > 1) "es" else ""} (i slowed down)" else ""
                return Tapped.Pressed(node, pressed.quirks, handFact(pressed.aim) + after, misses)
            }
            // A real miss: the finger came down on nothing. She sees the screen did not answer, and aims again, slower.
            misses++
            lastMiss = handFact(pressed.aim)
            wait(MISS_LOOK_MILLIS)
            at = at.hurried(-0.35)
        }
        return Tapped.NotPressed("my finger missed it $misses times and i stopped: $lastMiss")
    }

    /** Whether a touch at [x], [y] must not come down: it would land on a control that is not [node], or inside a control that holds it only where it is [node]'s own. */
    private fun blocked(x: Double, y: Double, node: ScreenNode, screen: Screen): Boolean {
        val under = LookOnly.under(x, y, screen)
        return if (node.bounds.contains(x, y)) under != null && under != node && !under.bounds.contains(node.bounds) else under != null
    }

    /** The plain fact of where a finger came down on a target. */
    private fun handFact(aim: MotorModel.Aim): String {
        val width = mm(aim.widthMm)
        val off = kotlin.math.sqrt(aim.dxMm * aim.dxMm + aim.dyMm * aim.dyMm)
        val moves = if (aim.submovements > 1) ", after ${aim.submovements - 1} adjustment${if (aim.submovements > 2) "s" else ""}" else ""
        val shift = if (aim.regrip) ", having shifted my hand to reach it" else ""
        return if (aim.inside) "my finger came down ${mm(off)} mm from the middle of a $width mm wide target, on it$moves$shift"
        else "my finger came down ${mm(off)} mm from the middle of a $width mm wide target, outside it, on nothing$moves$shift"
    }

    private fun mm(v: Double): String = String.format(java.util.Locale.US, "%.1f", v)

    private fun same(a: ScreenNode, b: ScreenNode): Boolean =
        a.text == b.text && a.desc == b.desc && a.viewId == b.viewId && a.className == b.className

    /** Plays [plan]: its waits, and each touch marked on the watch as hers. False when a touch was cut off. */
    private suspend fun perform(plan: HumanMotion.Plan): Boolean {
        for (move in plan.moves) {
            when (move) {
                is HumanMotion.Move.Wait -> wait(move.millis)
                is HumanMotion.Move.Press -> if (!press(move.touch)) return false
            }
        }
        return true
    }

    /**
     * One touch of hers, marked on the watch first: the finger going down is hers for a moment
     * ([LendWatch.herPress]), what the app reports for the touch and a while after it is hers too.
     */
    private suspend fun press(touch: HumanMotion.Touch): Boolean {
        val at = clock()
        watch.herPress(at)
        watch.herMove(at, at + touch.durationMillis)
        return hands.touch(touch)
    }

    private fun area(): HumanMotion.Area? = screen?.let(::areaOf)

    private fun areaOf(screen: Screen): HumanMotion.Area? =
        screen.takeIf { it.width > 0 && it.height > 0 }?.let { HumanMotion.Area(it.width, it.height, it.density) }

    /** The item her [words] name: a label that is them, or holds them, or most of their words. */
    private fun named(words: String, now: Screen): ScreenNode? {
        val wanted = LookOnly.normal(words).removePrefix("the ").trim()
        if (wanted.isEmpty()) return null
        val candidates = items.ifEmpty { now.tappable }
        candidates.firstOrNull { LookOnly.normal(it.shownLabel) == wanted }?.let { return it }
        candidates.firstOrNull { LookOnly.normal(it.shownLabel).contains(wanted) }?.let { return it }
        val parts = wanted.split(' ').filter { it.length >= 2 }.toSet()
        if (parts.isEmpty()) return null
        return candidates
            .map { it to parts.count { part -> LookOnly.normal(it.shownLabel).contains(part) } }
            .filter { it.second * 2 >= parts.size && it.second > 0 }
            .maxByOrNull { it.second }
            ?.first
    }

    /**
     * What she remembers of where a tap on [words] worked in this app ([com.opendroid.ai.core.life.inner.Experience.whereWas]),
     * for when no label on the screen is them: the control that is under that place now, if it can stand for what she means.
     * Checked against the current screen: nothing there, or a control that says it is something else, is not it. It is then
     * tapped like any other, under the same guards.
     */
    private fun remembered(words: String, now: Screen): ScreenNode? {
        val spot = com.opendroid.ai.core.life.inner.InnerLife.current?.app(now.packageName)
            ?.let { com.opendroid.ai.core.life.inner.Experience.whereWas(it, words, clock()) }
        return byMemory(spot, words, now.width, now.height, items.ifEmpty { now.tappable })
    }

    /** The real tabs ([LookOnly.isTab]): the bottom bar, a row at the top with one selected, and tab widgets anywhere. */
    private fun tabsOf(now: Screen): List<ScreenNode> {
        val widgets = now.tappable.filter {
            LookOnly.isTab(it, now) && it.shownLabel.isNotBlank() && it.shownLabel.trim().length <= LookOnly.TAB_CHARS
        }
        return (now.tabs + LookOnly.tabRow(now) + widgets).distinctBy { it.bounds }
    }

    companion object {

        /**
         * The control that stands where [spot] (shares of the screen) was remembered, among [candidates]: the smallest that
         * holds the point, if it says nothing of itself (an icon) or says [words]; a control that says something else is not
         * what she remembers, and nor is an empty place.
         */
        internal fun byMemory(spot: Pair<Double, Double>?, words: String, width: Int, height: Int, candidates: List<ScreenNode>): ScreenNode? {
            if (spot == null || width <= 0 || height <= 0) return null
            val x = spot.first * width
            val y = spot.second * height
            val there = candidates.filter { it.bounds.contains(x, y) }.minByOrNull { it.bounds.area } ?: return null
            val shown = LookOnly.normal(there.shownLabel)
            val wanted = LookOnly.normal(words).removePrefix("the ").trim()
            return there.takeIf { shown.isEmpty() || (wanted.isNotEmpty() && (shown.contains(wanted) || wanted.contains(shown))) }
        }
        const val MAX_SEARCHES = 30
        const val MAX_OPENS = 200

        /** How long his home screen takes to come after Android's home. */
        const val HOME_MILLIS = 700L

        /** How long his app drawer takes to open. */
        const val DRAWER_MILLIS = 600L

        /** How many pages of his app drawer she looks through before she searches it. */
        const val DRAWER_PAGES = 4

        /** Reads of a launcher's screen while it is empty, and how long between them. */
        const val READ_TRIES = 3
        const val READ_RETRY_MILLIS = 450L

        /** The most items she is shown to open at once. */
        const val MAX_ITEMS = 24

        /** Items are read in rows of this many pixels, then left to right. */
        private const val ROW_PIXELS = 24


        /** How long an app takes to show what a tap opened. */
        const val OPEN_SETTLE_MILLIS = 900L

        /** How much longer an app that has not come to the front yet is waited for. */
        const val ARRIVE_MILLIS = 2_500L

        /** How long a search takes to come back. */
        const val SEARCH_SETTLE_MILLIS = 1_200L

        /** What an app reports after Android's back is hers for this long. */
        const val BACK_MILLIS = 400L

        /** How many times she aims a tap before she stops (a miss is landing on nothing), and a scroll before she leaves it. */
        const val TAP_TRIES = 3
        const val SCROLL_TRIES = 2

        /** How long she looks at the screen after a touch that landed on nothing. */
        const val MISS_LOOK_MILLIS = 300L

        /** Her word for pace moves her hurry by this much. */
        const val PACE_HURRY = 0.25

        /** Where the keyboard is taken to start, as a share of the screen's height, where its window was not read. */
        const val KEYBOARD_FALLBACK = 0.6

        /** The most intermediate states of a text typed that are put in the box (the rest are waited through). */
        const val MAX_REPLAYS = 80

        /** What an app reports while her words go into its search box is hers for this long. */
        const val SEARCH_MILLIS = 600L

        private fun short(text: String): String {
            val flat = text.replace(Regex("""\s+"""), " ").trim()
            return if (flat.length <= 80) flat else flat.take(79).trimEnd() + "…"
        }
    }
}
