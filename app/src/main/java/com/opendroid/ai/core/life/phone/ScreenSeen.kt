package com.opendroid.ai.core.life.phone

/**
 * His screen as the app reads it for her phone-time outing, as plain data: no Android type is
 * in it, so everything that decides on it is a pure function a test can run. The accessibility
 * service fills it ([HisScreen]); her steps are shown it ([PhonePrompt]); the guard ([LookOnly])
 * and the motion ([HumanMotion]) read it.
 */

/** A rectangle on the screen, in pixels. */
data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f
    val area: Long get() = width.toLong() * height
    val empty: Boolean get() = width <= 0 || height <= 0

    /** Whether the point [x], [y] is on this box, its edges included. */
    fun contains(x: Double, y: Double): Boolean = x >= left && x <= right && y >= top && y <= bottom

    /** Whether all of [other] is on this box. */
    fun contains(other: Box): Boolean = other.left >= left && other.right <= right && other.top >= top && other.bottom <= bottom

    /** Whether this box and [other] share any of the screen. */
    fun overlaps(other: Box): Boolean = left < other.right && other.left < right && top < other.bottom && other.top < bottom
}

/**
 * One node of the app's window: what it says ([text]), what it is described as ([desc]), its
 * hint where it is a field, its view id ("com.instagram.android:id/row_feed_button_like"), its
 * class, where it is and what can be done with it. [inside] is the text of the nodes inside a
 * clickable one, joined and cut short: what a tap on it lands on.
 */
data class ScreenNode(
    val text: String = "",
    val desc: String = "",
    val hint: String = "",
    val viewId: String = "",
    val className: String = "",
    val bounds: Box,
    val clickable: Boolean = false,
    val editable: Boolean = false,
    val password: Boolean = false,
    val scrollable: Boolean = false,
    val selected: Boolean = false,
    val inside: String = "",
    /** 1.0.19: the node can be scrolled on to what comes next (its accessibility action is offered). */
    val canScrollForward: Boolean = false,
    /** 1.0.19: the node can be scrolled back to what came before. */
    val canScrollBackward: Boolean = false
) {
    /** What the node says of itself: its text, or its description, or its hint. */
    val label: String get() = text.trim().ifEmpty { desc.trim() }.ifEmpty { hint.trim() }

    /** Its label, or what is inside it where it says nothing itself. */
    val shownLabel: String get() = label.ifEmpty { inside.trim() }

    /** The end of its view id: "row_feed_button_like". */
    val idName: String get() = viewId.substringAfter(":id/", viewId).substringAfterLast('/')
}

/** A window on the screen, as the accessibility service lists them. */
data class WindowSeen(
    val type: Type,
    val packageName: String,
    val title: String = "",
    val bounds: Box,
    val active: Boolean = false,
    val focused: Boolean = false
) {
    enum class Type { APPLICATION, INPUT_METHOD, SYSTEM, ACCESSIBILITY_OVERLAY, SPLIT_SCREEN_DIVIDER, MAGNIFICATION, OTHER }
}

/**
 * What the screen showed at [atMillis]: the app in front ([packageName]), the screen's size, the
 * nodes of the app's window (at most [MAX_NODES], in reading order), and the windows on it.
 * [density] is the screen's pixels to a dp, or 0 where it was not read (then a phone's is assumed
 * from its width, [pxPerDp]).
 */
data class Screen(
    val packageName: String,
    val width: Int,
    val height: Int,
    val nodes: List<ScreenNode>,
    val windows: List<WindowSeen> = emptyList(),
    val atMillis: Long = 0L,
    val density: Float = 0f
) {
    /** Pixels to a dp: the screen's own, or a phone's about 411 dp wide. */
    val pxPerDp: Double get() = if (density > 0f) density.toDouble() else (width / PHONE_DP_WIDE).coerceAtLeast(1.0)

    /** The nodes she could tap: clickable, on screen, with something to go by. */
    val tappable: List<ScreenNode>
        get() = nodes.filter { it.clickable && !it.bounds.empty && onScreen(it.bounds) }

    /** The bottom bar: tappable nodes in the lowest [BOTTOM_BAR] of the screen, as tabs are. */
    fun inBottomBar(node: ScreenNode): Boolean = node.bounds.top >= height * (1 - BOTTOM_BAR) && node.bounds.height < height * BOTTOM_BAR

    /** The keyboard's window, where one is up (1.0.19): the keys she types on. */
    val keyboard: Box?
        get() = windows.firstOrNull { it.type == WindowSeen.Type.INPUT_METHOD && !it.bounds.empty }?.bounds

    /** The scrolling list she is in: the largest node that can scroll, or null (1.0.19). */
    val scroller: ScreenNode?
        get() = nodes.filter { it.scrollable && !it.bounds.empty }.maxByOrNull { it.bounds.area }

    /**
     * What this screen is, in one number (1.0.19): the app, and the words and places of the first nodes. It differs
     * when the screen moved on (a list scrolled, a page opened) and holds when nothing changed; she judges what her hand did by it.
     */
    val signature: Int
        get() = nodes.take(SIGNATURE_NODES).fold(packageName.hashCode()) { h, n ->
            31 * (31 * (31 * h + n.label.hashCode()) + n.bounds.top / SIGNATURE_BAND) + n.bounds.left / SIGNATURE_BAND
        }

    /** The tabs of the app's bottom bar, left to right: at least three in a row, each with a label. */
    val tabs: List<ScreenNode>
        get() {
            val bar = tappable.filter { inBottomBar(it) && it.shownLabel.isNotBlank() }.sortedBy { it.bounds.left }
            return if (bar.size >= 3) bar else emptyList()
        }

    /** Whether [box] is on the screen at all. */
    fun onScreen(box: Box): Boolean = box.right > 0 && box.bottom > 0 && box.left < width && box.top < height

    /** How much of the screen [node] covers, 0 to 1. */
    fun share(node: ScreenNode): Double = if (width <= 0 || height <= 0) 0.0 else node.bounds.area.toDouble() / (width.toLong() * height)

    /** The text on the screen that is not a control: captions, posts, comments. Other people's words. */
    val reading: List<String>
        get() = nodes.filter { !it.clickable && !it.editable && it.label.isNotBlank() }.map { it.label.trim() }.distinct()

    companion object {
        /**
         * The most nodes read of a screen. More than she is shown ([PhoneSpace.MAX_ITEMS], the
         * words capped at [PhonePrompt.MAX_READING_CHARS]): the controls inside a card must be
         * known for a press to keep off them ([LookOnly.keepOff]).
         */
        const val MAX_NODES = 160

        /** How many nodes a screen's signature reads, and the size of the bands (px) their places are put in. */
        const val SIGNATURE_NODES = 60
        const val SIGNATURE_BAND = 24

        /** How wide a phone is in dp, about, where its density was not read. */
        const val PHONE_DP_WIDE = 411.0

        /** The share of the screen's height at its bottom where an app's tabs sit. */
        const val BOTTOM_BAR = 0.13
    }
}

/** What is in front, read off the windows on the screen. Pure. */
object Fronts {

    /** A system window this tall or more (a heads-up, the shade, a dialog) covers the app: the bars are not. */
    const val SYSTEM_OVER_SHARE = 0.10

    /**
     * The app in front among [windows] (the active or focused application window, else the top
     * one), leaving this app's own ([ownPackage]) aside, and whether a system window other than
     * the status and navigation bars covers part of a screen [screenHeight] tall.
     */
    fun of(windows: List<WindowSeen>, screenWidth: Int, screenHeight: Int, ownPackage: String): Pair<String, Boolean> {
        val apps = windows.filter { it.type == WindowSeen.Type.APPLICATION && it.packageName != ownPackage }
        val front = (apps.firstOrNull { it.active || it.focused } ?: apps.firstOrNull())?.packageName.orEmpty()
        val over = windows.any { window ->
            window.type == WindowSeen.Type.SYSTEM &&
                window.bounds.height >= screenHeight * SYSTEM_OVER_SHARE &&
                window.bounds.width >= screenWidth / 2
        }
        return front to over
    }
}

/**
 * How a picture of her app's window may be taken, or why none is: only of the app's window alone
 * (Android 14 and later), never of the whole display, which holds the status bar, the bar that
 * tells him she is on his screen, and a heads-up or the shade with his messages in it. Never
 * while a system window other than the bars is over the app. Pure.
 */
object FrameRoute {
    /** Android 14, the first that takes a picture of one window alone. */
    const val WINDOW_ALONE_SDK = 34

    sealed class Route {
        /** A picture of the app's window [windowId], and of nothing else. */
        data class Window(val windowId: Int) : Route()

        /** No picture, and why, in the app's words. */
        data class None(val why: String) : Route()
    }

    /** [windowId] is her app's window, or null when it was not found; [systemOver] a system window covers the app. */
    fun of(sdk: Int, windowId: Int?, systemOver: Boolean): Route = when {
        sdk < WINDOW_ALONE_SDK -> Route.None("this android cannot take a picture of the app's window alone, and the app takes none of the whole screen")
        systemOver -> Route.None("a notification or the shade is over the app, so the app takes no picture")
        windowId == null -> Route.None("the app's window could not be found alone, so the app takes no picture")
        else -> Route.Window(windowId)
    }
}

/** Whether a picture of a window is what a protected window (FLAG_SECURE) gives: all but black. Pure. */
object FrameCheck {
    /** Under this mean brightness, 0 to 255, with almost no spread, a frame is black. */
    const val BLACK_MEAN = 8.0
    const val BLACK_SPREAD = 12

    /** [luma] are brightness samples of the frame, 0 to 255. */
    fun hidden(luma: IntArray): Boolean {
        if (luma.isEmpty()) return false
        return luma.average() < BLACK_MEAN && (luma.max() - luma.min()) < BLACK_SPREAD
    }
}
