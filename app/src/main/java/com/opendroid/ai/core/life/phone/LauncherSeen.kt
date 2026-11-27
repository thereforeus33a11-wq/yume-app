package com.opendroid.ai.core.life.phone

/**
 * What the launcher's screens are, read from their node trees (1.0.20): a home screen of icons and a dock, an app drawer
 * with a search box, and where one app's icon is on either. Pure, so a One UI home and drawer can be built as plain
 * data and tested. A launcher draws its icons in many ways: a clickable view that holds the label in a child, a
 * clickable view that is described by the label, or a bare label under an icon that says nothing. All three are found,
 * and a label with a badge after it ("TikTok, 3 new notifications") is read as the app's name.
 */
object LauncherSeen {

    /** How a label matched an app's name; the better the lower. */
    enum class Match { EXACT, BADGE, PREFIX }

    /** The name an icon's [label] stands for: its first line, cut at a comma or a badge. */
    fun nameOf(label: String): String {
        val first = label.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty()
        return LookOnly.normal(first.substringBefore(',').substringBefore('、').substringBefore(" - ").replace(BADGE, ""))
            .trim()
    }

    /** How [label] names the app called [name] ([HisApps.App.name]), or null. */
    fun match(label: String, name: String): Match? {
        val wanted = LookOnly.normal(name)
        if (wanted.isEmpty()) return null
        val whole = LookOnly.normal(label)
        val short = nameOf(label)
        return when {
            whole == wanted || short == wanted -> if (whole == wanted) Match.EXACT else Match.BADGE
            wanted.length >= 3 && (short.startsWith("$wanted ") || short.startsWith(wanted) && short.length - wanted.length <= 6) -> Match.PREFIX
            else -> null
        }
    }

    /** The icon for [name] on [screen]: the best match among every node with that label, a bare label included. Null when none. */
    fun iconFor(screen: Screen, name: String): ScreenNode? {
        val candidates = screen.nodes.filter { node ->
            !node.editable && !node.bounds.empty && screen.onScreen(node.bounds) && node.bounds.area < screen.width.toLong() * screen.height / 4
        }.mapNotNull { node ->
            val label = node.shownLabel
            val how = if (label.isBlank()) null else match(label, name) ?: node.inside.takeIf { it.isNotBlank() }?.let { match(it, name) }
            how?.let { node to it }
        }
        val best = candidates.minWithOrNull(compareBy<Pair<ScreenNode, Match>>({ it.second }, { if (it.first.clickable) 0 else 1 }, { it.first.bounds.area }))?.first
        // A bare label is part of its icon's touch target: it is tapped as a node that can be.
        return best?.let { if (it.clickable) it else it.copy(clickable = true) }
    }

    /** The launcher's search box on [screen]: an editable field, or null. */
    fun searchBox(screen: Screen): ScreenNode? =
        screen.nodes.firstOrNull { it.editable && !it.password && !it.bounds.empty && screen.onScreen(it.bounds) }

    /** A button that opens the launcher's search or its apps screen: "Search", "Apps", a magnifier. */
    fun searchButton(screen: Screen): ScreenNode? = screen.tappable.firstOrNull { node ->
        val label = LookOnly.normal(node.shownLabel)
        LookOnly.isSearchButton(node) || label == "search" || label == "find" || label.startsWith("search ") && label.length <= 24 ||
            "search" in LookOnly.tokens(node.idName) || "finder" in LookOnly.tokens(node.idName)
    }

    /** A button that opens the apps screen, where a launcher draws one ("Apps"). */
    fun appsButton(screen: Screen): ScreenNode? = screen.tappable.firstOrNull { node ->
        val label = LookOnly.normal(node.shownLabel)
        label == "apps" || label == "all apps" || label == "app drawer" || label == "apps screen" || label == "apps list" ||
            LookOnly.tokens(node.idName).let { "drawer" in it || "allapps" in it || ("apps" in it && "button" in it) }
    }

    /**
     * Whether [screen] is an apps screen and not a home screen: a search box or search button, or a scrolling grid or
     * list, with many labelled things in it. A home screen has a page of icons and a dock, and nothing that scrolls on its own.
     */
    fun isDrawer(screen: Screen): Boolean {
        val labelled = screen.nodes.count { it.shownLabel.isNotBlank() && !it.bounds.empty && screen.onScreen(it.bounds) }
        val searchy = searchBox(screen) != null || searchButton(screen) != null
        val grid = screen.scroller?.let { screen.share(it) > 0.4 } == true
        return labelled >= DRAWER_LABELS && (grid || searchy && labelled >= DRAWER_LABELS * 2)
    }

    /** Whether the screen has so little in its node tree that her eyes must do the reading: fewer than [SPARSE] labelled nodes. */
    fun sparse(screen: Screen?): Boolean = screen == null || screen.nodes.count { it.shownLabel.isNotBlank() } < SPARSE

    private val BADGE = Regex("""\s*\(?\d+\+?\)?\s*$""")

    const val DRAWER_LABELS = 8
    const val SPARSE = 3
}
