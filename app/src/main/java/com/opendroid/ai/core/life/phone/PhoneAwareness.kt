package com.opendroid.ai.core.life.phone

import kotlin.math.roundToInt

/**
 * What she knows of her own hands and of the screen in front of them (1.0.19), said to her as plain facts: her
 * body as it moves her thumb ([bodyLines]), where each thing on the screen is, how they sit with one another, how
 * far down the list she is and the way she came ([layoutLines]). All of it is read from the real accessibility tree,
 * the real size of the screen and her real state; none of it is chosen for effect. Pure.
 */
object PhoneAwareness {

    /** The words for a body fact, from the thresholds below. */
    fun tiredWords(fatigue: Double): String = when {
        fatigue < 0.25 -> "rested"
        fatigue < 0.5 -> "a bit tired"
        fatigue < 0.75 -> "tired"
        else -> "worn out"
    }

    fun hurryWords(hurry: Double): String = when {
        hurry < 0.15 -> "in no rush"
        hurry < 0.35 -> "some of this outing's time is gone"
        else -> "running short of this outing's time"
    }

    fun knowWords(actions: Int): String = when {
        actions < 10 -> "this app is new to my hands"
        actions < 60 -> "i know my way around this app a little"
        else -> "my thumb knows this app"
    }

    /**
     * Her body for the step: how tired she is (her sleep pressure), how much of the outing's time is gone, how well
     * she knows the app (what she has really done in it), how keyed up or low she feels, and what her thumb can reach on
     * this screen; and what these do to a hand, so she can read her own misses.
     */
    fun bodyLines(body: MotorModel.Body, area: HumanMotion.Area?, minutesIn: Int, actionsInApp: Int): String = buildString {
        append("my hands: i am ").append(tiredWords(body.fatigue)).append(", ").append(hurryWords(body.hurry))
        append(", and ").append(knowWords(actionsInApp)).append(" ($minutesIn min in).")
        if (body.arousal >= 0.35) append(" i feel keyed up: it shows in my hands.")
        if (body.lowMood >= 0.35) append(" i feel low: i move slower.")
        append(" tired hands are slower and land further from what they aim at; a rush makes them quicker and less exact; what i know makes them surer.")
        if (area != null) {
            val s = MotorModel.pxPerMm(area)
            append(" the screen is ${(area.width / s).roundToInt()} x ${(area.height / s).roundToInt()} mm.")
            append(" ").append(Grip.line()).append(" and reaches about ${MotorModel.REACH_MM.roundToInt()} mm without shifting my hand (i use either hand; ").append(Grip.DOMINANT.name.lowercase()).append(" is the one i lean on, and i swap when it is busy or tired):")
            append(" the top and the far left of the screen need a shift, which is slower and less exact.")
        }
        append('\n')
    }

    /** Where [box] is on a screen of [area], as she would say it: "upper left", and whether the thumb reaches it as held. */
    fun zone(box: Box, area: HumanMotion.Area): String {
        val col = when {
            box.centerX < area.width / 3f -> "left"
            box.centerX > area.width * 2f / 3f -> "right"
            else -> "centre"
        }
        val row = when {
            box.centerY < area.height / 3f -> "upper"
            box.centerY > area.height * 2f / 3f -> "lower"
            else -> "middle"
        }
        val place = if (row == "middle" && col == "centre") "middle" else "$row $col"
        val reach = if (MotorModel.needsRegrip(area, HumanMotion.Point(box.centerX, box.centerY))) "needs a shift of my hand" else "in reach"
        return "$place, $reach"
    }

    /**
     * How the items sit on the screen, how far down its list she is, whether it goes on, and the way she came: from the
     * node tree, her scroll since the screen began and her own steps.
     */
    fun layoutLines(space: PhoneSpace, screen: Screen, items: List<ScreenNode>, area: HumanMotion.Area?): String = buildString {
        if (items.size >= 2) {
            val rows = ArrayList<MutableList<Int>>()
            items.forEachIndexed { i, item ->
                val last = rows.lastOrNull()
                val ref = last?.firstOrNull()?.let { items[it] }
                if (ref != null && kotlin.math.abs(ref.bounds.centerY - item.bounds.centerY) < 0.5f * minOf(ref.bounds.height, item.bounds.height).coerceAtLeast(1)) last.add(i) else rows += mutableListOf(i)
            }
            val wide = rows.filter { it.size > 1 }
            if (wide.isEmpty()) {
                append("layout: the items are stacked top to bottom, [1] at the top.")
            } else {
                append("layout: ${rows.size} rows; side by side: ")
                append(wide.joinToString("; ") { row -> row.joinToString(" ") { "[${it + 1}]" } + " in a row" })
                append('.')
            }
            append('\n')
        }
        space.search?.let { s -> if (area != null) append("search is at the ").append(zone(s.bounds, area)).append(".\n") }
        val trail = space.breadcrumb
        if (trail.size > 1) append("i came: ").append(trail.joinToString(" > ") { cut(it) }).append(".\n")
        val scroller = screen.scroller
        if (scroller != null) {
            val screens = space.scrolledScreens
            val where = when {
                screens >= 0.35 -> "i have scrolled down about ${"%.1f".format(java.util.Locale.US, screens)} screens from where this list began"
                screens <= -0.35 -> "i am above where i started in this list"
                else -> "i am at the start of this list"
            }
            val more = buildList {
                if (scroller.canScrollForward) add("it goes on") else add("it ends here")
                if (scroller.canScrollBackward) add("there is more above")
            }.joinToString(", ")
            append("this screen scrolls: $where; $more.\n")
        } else {
            append("nothing on this screen scrolls: it is a page, not a list.\n")
        }
    }

    private fun cut(s: String): String = if (s.length <= 28) s else s.take(27) + "…"
}
