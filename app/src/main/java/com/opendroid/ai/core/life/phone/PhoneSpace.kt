package com.opendroid.ai.core.life.phone

import com.opendroid.ai.core.life.KidGuard
import com.opendroid.ai.core.life.OutgoingGuard
import com.opendroid.ai.core.life.OutingKind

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
    suspend fun begin(parsed: OutingKind.Parsed.Phone, energy: HumanMotion.Energy): Did {
        val now = clock()
        // Opening the app is no touch of hers on the screen: only what the app reports is hers.
        watch.herMove(now, now + OPEN_SETTLE_MILLIS)
        if (hands.findsByHand) {
            // 1.0.16: she finds it as a person does: home, its icon, else his app drawer, else the drawer's search.
            launched = true
            val how = openByHand(energy) ?: return Did("you could not find ${app.name} on his home screen, in his app drawer or in its search", left = true)
            watch.arrived()
            return Did("found ${app.name} $how and opened it")
        }
        if (!hands.open(packageName)) return Did("the app could not open ${app.name}", left = true)
        launched = true
        wait(motion.settle(energy) + OPEN_SETTLE_MILLIS)
        // A cold start takes a while: it is looked for once more before it counts as not opened.
        if (look()?.packageName !in app.packages) {
            wait(ARRIVE_MILLIS)
            if (look()?.packageName !in app.packages) return Did("${app.name} did not come to the front", left = true)
        }
        watch.arrived()
        val what = parsed.what?.takeIf { it.isNotBlank() && app.videos && parsed.phoneKind == OutingKind.Kind.WATCH }
        if (what != null) {
            val searched = search(what, energy)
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

    /** Carries out her verb, at [energy]. [PhoneVerb.Done] is the host's; it does nothing here. */
    suspend fun run(verb: PhoneVerb, energy: HumanMotion.Energy): Did = when (verb) {
        is PhoneVerb.Scroll -> scroll(verb, energy.nudged(verb.pace))
        is PhoneVerb.Open -> open(verb, energy.nudged(verb.pace))
        is PhoneVerb.Back -> back(energy.nudged(verb.pace))
        is PhoneVerb.Tab -> tab(verb.name, energy.nudged(verb.pace))
        is PhoneVerb.Search -> search(verb.words, energy)
        is PhoneVerb.Type -> type(verb.words, energy)
        is PhoneVerb.Watch -> watching(verb.seconds, energy)
        is PhoneVerb.Refused -> Did(LookOnly.told(verb.act), refused = verb.act)
        PhoneVerb.Done -> Did("you were done")
    }

    // ── The verbs ───────────────────────────────────────────────────────────────────────

    private suspend fun scroll(verb: PhoneVerb.Scroll, energy: HumanMotion.Energy): Did {
        val area = area() ?: return Did("the screen could not be read, so nothing was scrolled")
        val plan = motion.scroll(area, verb.down, app.shape, energy, verb.bit)
        if (!perform(plan)) return Did("your scroll was cut off: something else touched the screen", cut = true)
        wait(motion.settle(energy))
        look()
        val which = if (verb.down) "down" else "up"
        val how = if (verb.bit) " a bit" else ""
        return Did("scrolled $which$how", scrolled = true, quirks = plan.quirks)
    }

    private suspend fun open(verb: PhoneVerb.Open, energy: HumanMotion.Energy): Did {
        val now = screen ?: return Did("the screen could not be read, so nothing was tapped")
        if (opensLeft <= 0) return Did("you opened as much as an outing opens, so nothing was tapped")
        val shown = items
        val target = when {
            verb.n != null -> shown.getOrNull(verb.n - 1) ?: return Did("there is no item ${verb.n} on the screen, so nothing was tapped")
            verb.words != null -> named(verb.words, now) ?: return Did("nothing on the screen reads \"${verb.words}\", so nothing was tapped")
            else -> return Did("nothing was named, so nothing was tapped")
        }
        // The guard first, every time: a node her words found need not be one she was shown.
        (LookOnly.tap(target, now, app) as? LookOnly.Verdict.Refused)?.let { return Did(LookOnly.told(it.act), refused = it.act) }
        // An item that says it is a kid's, or anything on a screen her eyes found a kid on, is not opened.
        (kidOf(target) ?: frameKid)?.let { return Did(KidGuard.skipped(it), kidSkipped = it) }
        val label = target.shownLabel.ifBlank { "a picture or a video" }
        val tapped = tapOn(target, energy)
        if (tapped !is Tapped.Pressed) return tapped.did()
        opensLeft--
        depth++
        wait(motion.settle(energy) + OPEN_SETTLE_MILLIS)
        look()
        return Did("tapped \"${short(label)}\"", opened = short(label), quirks = tapped.quirks)
    }

    private suspend fun back(energy: HumanMotion.Energy): Did {
        // A back from the app's first screen would leave it: she is done in it.
        if (depth <= 0) return Did("you were on ${app.name}'s first screen, so a back left it", left = true)
        wait(motion.beat(energy))
        val now = clock()
        // Android's back is no touch on the screen: only what the app reports after it is hers.
        watch.herMove(now, now + BACK_MILLIS)
        if (!hands.back()) return Did("android's back did not go through")
        depth--
        wait(motion.settle(energy))
        look()
        return Did("went back", back = true)
    }

    private suspend fun tab(name: String, energy: HumanMotion.Energy): Did {
        val now = screen ?: return Did("the screen could not be read, so no tab was tapped")
        val wanted = LookOnly.normal(name)
        val bar = tabsOf(now)
        // Her words name the tab: its own name, or a part of it ("following" for "Following · 3 new"); never a tab whose name is a part of hers.
        val target = bar.firstOrNull { LookOnly.normal(it.shownLabel) == wanted }
            ?: bar.firstOrNull { wanted.length >= 2 && LookOnly.normal(it.shownLabel).contains(wanted) }
            ?: return Did("${app.name} shows no tab \"$name\" here, so nothing was tapped")
        (LookOnly.tap(target, now, app, asTab = true) as? LookOnly.Verdict.Refused)?.let { return Did(LookOnly.told(it.act), refused = it.act) }
        val tapped = tapOn(target, energy, asTab = true)
        if (tapped !is Tapped.Pressed) return tapped.did()
        // A tab is a first screen of its own.
        depth = 0
        wait(motion.settle(energy) + OPEN_SETTLE_MILLIS / 2)
        look()
        val label = short(target.shownLabel)
        return Did("went to the tab \"$label\"", tab = label, quirks = tapped.quirks)
    }

    private suspend fun search(words: String, energy: HumanMotion.Energy): Did {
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
            (LookOnly.tap(button, now, app) as? LookOnly.Verdict.Refused)?.let { return Did(LookOnly.told(it.act), refused = it.act) }
            val tapped = tapOn(button, energy)
            if (tapped !is Tapped.Pressed) return tapped.did()
            depth++
            wait(motion.settle(energy) + OPEN_SETTLE_MILLIS / 2)
            now = look() ?: return Did("the screen could not be read, so nothing was searched")
            field = now.nodes.firstOrNull { LookOnly.isSearchField(it) } ?: return Did("${app.name}'s search opened no box to type in")
        }
        (LookOnly.typing(field) as? LookOnly.Verdict.Refused)?.let { return Did(LookOnly.told(it.act), refused = it.act) }
        val tapped = tapOn(field, energy, field = true)
        if (tapped !is Tapped.Pressed) return tapped.did()
        field = tapped.node
        // About as long as her nails take to type it.
        wait(motion.typing(words.length, energy))
        val at = clock()
        // Her words go in by the accessibility service, not by a touch: only what the app reports is hers.
        watch.herMove(at, at + SEARCH_MILLIS)
        if (!hands.search(field, words)) return Did("${app.name}'s search box did not take the words")
        searchesLeft--
        wait(motion.settle(energy) + SEARCH_SETTLE_MILLIS)
        look()
        return Did("searched ${app.name} for \"${short(words)}\"", searched = words)
    }

    /** The box she last tapped, where her next words go. */
    private var lastField: Box? = null

    /**
     * Her words into a box on the screen (1.0.16): the one she last tapped, else the only one, else
     * the lowest (where a comment or a message box sits). Nothing is sent: a send is her own tap.
     * [OutgoingGuard] still sees her words first: details about him do not go out.
     */
    private suspend fun type(words: String, energy: HumanMotion.Energy): Did {
        OutgoingGuard.check(words, his)?.let {
            guardRefusals++
            return Did(OutgoingGuard.TOLD, guard = it)
        }
        val now = screen ?: return Did("the screen could not be read, so nothing was typed")
        val boxes = now.nodes.filter { it.editable && !LookOnly.settingsHis(it, now) }
        var field = boxes.firstOrNull { it.bounds == lastField } ?: boxes.singleOrNull() ?: boxes.maxByOrNull { it.bounds.bottom }
            ?: return Did("${app.name} shows no box to type in here: tap where you want to write first")
        (LookOnly.typing(field) as? LookOnly.Verdict.Refused)?.let { return Did(LookOnly.told(it.act), refused = it.act) }
        (LookOnly.tap(field, now, app) as? LookOnly.Verdict.Refused)?.let { return Did(LookOnly.told(it.act), refused = it.act) }
        val tapped = tapOn(field, energy, field = true)
        if (tapped !is Tapped.Pressed) return tapped.did()
        field = tapped.node
        lastField = field.bounds
        wait(motion.typing(words.length, energy))
        val at = clock()
        watch.herMove(at, at + SEARCH_MILLIS)
        if (!hands.type(field, words)) return Did("the box did not take your words")
        wait(motion.settle(energy))
        look()
        return Did("typed \"${short(words)}\"", typed = words)
    }

    /**
     * His home screen, then the app by its label the way a person finds it: its icon there, else
     * his app drawer (a swipe up) page by page, else the drawer's search box with its name typed.
     * Every touch is hers and marked; his touch ends it as any. Returns where it was found, or null.
     */
    private suspend fun openByHand(energy: HumanMotion.Energy): String? {
        val name = LookOnly.normal(app.name)
        fun icon(s: Screen?): ScreenNode? = s?.tappable?.firstOrNull { LookOnly.normal(it.shownLabel) == name }
            ?: s?.tappable?.firstOrNull { LookOnly.normal(it.shownLabel).startsWith(name) && name.length >= 3 }
        suspend fun tapIcon(node: ScreenNode, s: Screen): Boolean {
            val area = areaOf(s) ?: return false
            val touch = motion.press(area, node.bounds, energy) ?: return false
            if (!press(touch)) return false
            wait(motion.settle(energy) + OPEN_SETTLE_MILLIS)
            if (look()?.packageName in app.packages) return true
            wait(ARRIVE_MILLIS)
            return look()?.packageName in app.packages
        }
        var at = clock()
        watch.herMove(at, at + HOME_MILLIS)
        if (!hands.home()) return null
        wait(motion.settle(energy) + HOME_MILLIS)
        var s = hands.screen()
        icon(s)?.let { if (tapIcon(it, s!!)) return "on his home screen" }
        // His app drawer: a swipe up from the home screen.
        val area = s?.let(::areaOf) ?: return null
        if (!perform(motion.scroll(area, true, HisApps.Shape.FEED, energy))) return null
        wait(motion.settle(energy) + DRAWER_MILLIS)
        repeat(DRAWER_PAGES) {
            s = hands.screen()
            icon(s)?.let { if (tapIcon(it, s!!)) return "in his app drawer" else return null }
            if (it < DRAWER_PAGES - 1) {
                if (!perform(motion.scroll(area, true, HisApps.Shape.FEED, energy))) return null
                wait(motion.settle(energy))
            }
        }
        // The drawer's search: its box, or the button that opens one, then the name typed.
        var now = hands.screen() ?: return null
        var box = now.nodes.firstOrNull { it.editable && !LookOnly.settingsHis(it, now) }
        if (box == null) {
            val button = now.tappable.firstOrNull { LookOnly.isSearchButton(it) || LookOnly.normal(it.shownLabel).contains("search") } ?: return null
            val touch = motion.press(area, button.bounds, energy) ?: return null
            if (!press(touch)) return null
            wait(motion.settle(energy))
            now = hands.screen() ?: return null
            box = now.nodes.firstOrNull { it.editable && !LookOnly.settingsHis(it, now) } ?: return null
        }
        wait(motion.typing(app.name.length, energy))
        at = clock()
        watch.herMove(at, at + SEARCH_MILLIS)
        if (!hands.type(box, app.name)) return null
        wait(motion.settle(energy) + SEARCH_SETTLE_MILLIS)
        s = hands.screen()
        icon(s)?.let { if (tapIcon(it, s!!)) return "through his app drawer's search" }
        return null
    }

    private suspend fun watching(seconds: Int, energy: HumanMotion.Energy): Did {
        kidInFront?.let { return Did(KidGuard.skipped(it), kidSkipped = it) }
        val millis = motion.watch(seconds, energy)
        wait(millis)
        look()
        return Did("you stayed on it for ${(millis + 500) / 1_000} s", watchedMillis = millis)
    }

    // ── The hands ───────────────────────────────────────────────────────────────────────

    /** What a tap of hers came to. */
    private sealed class Tapped {
        /** Pressed on [node], as the screen was read right before the press. */
        data class Pressed(val node: ScreenNode, val quirks: Set<HumanMotion.Quirk>) : Tapped()
        data class Refused(val act: LookOnly.Act) : Tapped()

        /** Not pressed, and why, in the app's words. */
        data class NotPressed(val line: String) : Tapped()
        data object Cut : Tapped()

        fun did(): Did = when (this) {
            is Pressed -> Did("tapped")
            is Refused -> Did(LookOnly.told(act), refused = act)
            is NotPressed -> Did(line)
            Cut -> Did("your tap was cut off: something else touched the screen", cut = true)
        }
    }

    /**
     * One tap of hers on [target], the one way every tap is made: the beat before it, then the
     * screen read again (a feed moves while she looks), the node found where it was, put to the
     * guard again ([LookOnly.tap], or [LookOnly.typing] for a search [field]), the press drawn off
     * every other control inside it ([LookOnly.keepOff]), and the point checked to land on it
     * ([LookOnly.under]) before the finger goes down. Nothing is pressed where any of it fails.
     */
    private suspend fun tapOn(target: ScreenNode, energy: HumanMotion.Energy, asTab: Boolean = false, field: Boolean = false): Tapped {
        val lead = motion.lead(energy)
        for (move in lead.moves) if (move is HumanMotion.Move.Wait) wait(move.millis)
        val fresh = hands.screen() ?: return Tapped.NotPressed("the screen could not be read, so nothing was tapped")
        if (fresh.packageName.isNotBlank() && fresh.packageName !in app.packages) return Tapped.NotPressed("${app.name} was no longer in front, so nothing was tapped")
        val node = fresh.tappable.firstOrNull { it.bounds == target.bounds && same(it, target) }
            ?: fresh.nodes.firstOrNull { field && it.editable && it.bounds == target.bounds }
            ?: return Tapped.NotPressed("the screen moved before your tap, so nothing was tapped: look again")
        val verdict = if (field) LookOnly.typing(node) else LookOnly.tap(node, fresh, app, asTab)
        (verdict as? LookOnly.Verdict.Refused)?.let { return Tapped.Refused(it.act) }
        val keepOff = when (val off = LookOnly.keepOff(node, fresh, app)) {
            is LookOnly.KeepOff.Refused -> return Tapped.Refused(off.act)
            is LookOnly.KeepOff.Boxes -> off.boxes
        }
        val area = areaOf(fresh) ?: return Tapped.NotPressed("the screen could not be read, so nothing was tapped")
        val touch = motion.press(area, node.bounds, energy, keepOff)
            ?: return Tapped.NotPressed("every spot of it is under another button, so nothing was tapped")
        // The point itself: the smallest control under it must be what she tapped.
        val under = LookOnly.under(touch.start.x.toDouble(), touch.start.y.toDouble(), fresh)
        if (under != null && under != node && !under.bounds.contains(node.bounds)) {
            return Tapped.NotPressed("the spot under your finger was another button, so nothing was tapped")
        }
        if (!press(touch)) return Tapped.Cut
        return Tapped.Pressed(node, lead.quirks)
    }

    /** The same node as [b] on a screen read again: what it says, its id and its class. */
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

    /** The real tabs ([LookOnly.isTab]): the bottom bar, a row at the top with one selected, and tab widgets anywhere. */
    private fun tabsOf(now: Screen): List<ScreenNode> {
        val widgets = now.tappable.filter {
            LookOnly.isTab(it, now) && it.shownLabel.isNotBlank() && it.shownLabel.trim().length <= LookOnly.TAB_CHARS
        }
        return (now.tabs + LookOnly.tabRow(now) + widgets).distinctBy { it.bounds }
    }

    companion object {
        const val MAX_SEARCHES = 30
        const val MAX_OPENS = 200

        /** How long his home screen takes to come after Android's home. */
        const val HOME_MILLIS = 700L

        /** How long his app drawer takes to open. */
        const val DRAWER_MILLIS = 600L

        /** How many pages of his app drawer she looks through before she searches it. */
        const val DRAWER_PAGES = 4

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

        /** What an app reports while her words go into its search box is hers for this long. */
        const val SEARCH_MILLIS = 600L

        private fun short(text: String): String {
            val flat = text.replace(Regex("""\s+"""), " ").trim()
            return if (flat.length <= 80) flat else flat.take(79).trimEnd() + "…"
        }
    }
}
