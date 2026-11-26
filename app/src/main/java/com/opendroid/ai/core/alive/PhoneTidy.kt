package com.opendroid.ai.core.alive

/**
 * Freeing up his phone for her (OS3, L): a reviewed list of preinstalled apps on a Galaxy Z Flip 7
 * (SM-F766B, One UI 8.5) that cost her battery, memory or attention, mostly duplicate assistants
 * and their wake services, each with the command that removes it for his user only and the one
 * that brings it back. Only he runs them, from his computer session: the app runs none of them.
 *
 * Reviewed on 24 Nov 2026 against Universal Android Debloater (next generation)'s list, whose
 * rating for each is given ([rating]), and Samsung community threads. Neither is Samsung's own
 * word, and none was checked on his phone: [sure] says how sure each is, and [note] what may
 * break. A package his phone does not have answers "not installed for 0" and nothing happens.
 * The list never holds an app he named or one his phone needs ([BuilderWall]), and a test holds it.
 */
object PhoneTidy {

    enum class Sure(val words: String) {
        HIGH("well known as safe to remove"),
        MEDIUM("listed as safe, but untested on One UI 8.5: remove it last, and bring it back if anything misses it")
    }

    data class Entry(
        val pkg: String,
        val name: String,
        /** What it does, and what it costs her. */
        val why: String,
        val sure: Sure,
        /** Universal Android Debloater's rating for it. */
        val rating: String,
        /** What may stop working without it. */
        val note: String = ""
    ) {
        val remove: String get() = removeCommand(pkg)
        val restore: String get() = restoreCommand(pkg)
    }

    /** Removes [pkg] for his user only: the app stays on the phone's system partition, and a factory reset brings it back too. */
    fun removeCommand(pkg: String): String = "adb shell pm uninstall --user 0 $pkg"

    /** Brings [pkg] back for his user. */
    fun restoreCommand(pkg: String): String = "adb shell cmd package install-existing $pkg"

    /** First, on his computer: what is there to remove at all. */
    const val LOOK_FIRST = "adb shell pm list packages | grep -i -E \"bixby|wakeup|vision|spage|assistant|facebook|tips|suggestions|ipsgeofence\""

    val LIST = listOf(
        Entry(
            "com.samsung.android.bixby.wakeup", "Bixby voice wake-up",
            "Listens for \"Hi, Bixby\" all the time: a second wake word on the microphone her ears share, and battery.",
            Sure.HIGH, "Recommended"
        ),
        Entry(
            "com.samsung.android.voicewakeup", "Voice wake-up",
            "The engine behind Bixby's wake word: battery, and the microphone.",
            Sure.HIGH, "Recommended"
        ),
        Entry(
            "com.samsung.android.bixby.service", "Bixby Service",
            "Bixby's background service.",
            Sure.HIGH, "Recommended"
        ),
        Entry(
            "com.samsung.systemui.bixby2", "Bixby's screen",
            "What Bixby shows over his screen.",
            Sure.HIGH, "Recommended"
        ),
        Entry(
            "com.samsung.android.bixby.agent", "Bixby",
            "Samsung's own assistant: a second assistant beside her, with its own wake-up and background work.",
            Sure.MEDIUM, "Recommended",
            "One UI 8.5's new Bixby also changes settings from plain words; without it those go. Remove it only after Yume holds the " +
                "digital assistant seat and the side button, and check that Settings > Advanced features > Side button still opens."
        ),
        Entry(
            "com.samsung.android.visionintelligence", "Bixby Vision",
            "Camera recognition that runs on Bixby.",
            Sure.HIGH, "Recommended", "The camera's Bixby Vision mode goes."
        ),
        Entry(
            "com.samsung.android.bixbyvision.framework", "Bixby Vision framework",
            "What Bixby Vision runs on.",
            Sure.MEDIUM, "Recommended", "The camera's Bixby Vision mode goes; the camera itself is not known to need it."
        ),
        Entry(
            "com.samsung.android.app.spage", "Samsung Free",
            "The news and offers page left of his home screen (once Bixby Home): background network use and notifications.",
            Sure.HIGH, "Recommended"
        ),
        Entry(
            "com.google.android.apps.googleassistant", "Google Assistant (the old app)",
            "The old Assistant's shortcut app, a third assistant beside Gemini and her.",
            Sure.HIGH, "Recommended", "Gemini itself is not on this list: decision 8 keeps it in its app, off the side button."
        ),
        Entry(
            "com.samsung.android.smartsuggestions", "Smart suggestions",
            "Suggestions that pop up over his screen: attention, and background work.",
            Sure.HIGH, "Recommended"
        ),
        Entry(
            "com.samsung.android.app.tips", "Tips",
            "Tip notifications.",
            Sure.HIGH, "Recommended"
        ),
        Entry(
            "com.samsung.android.ipsgeofence", "Samsung Visit In",
            "Indoor location checks in the background.",
            Sure.HIGH, "Recommended"
        ),
        Entry(
            "com.facebook.appmanager", "Facebook App Manager",
            "Keeps preinstalled Facebook parts up to date in the background (only on phones that ship it).",
            Sure.HIGH, "Recommended", "If he uses the Facebook app, it updates from the Play Store instead."
        ),
        Entry(
            "com.facebook.services", "Facebook Services",
            "Facebook's background service (only on phones that ship it).",
            Sure.HIGH, "Recommended"
        ),
        Entry(
            "com.facebook.system", "Facebook App Installer",
            "An empty installer for the Facebook app (only on phones that ship it).",
            Sure.HIGH, "Recommended"
        )
    )

    /**
     * The list as the setup screen shows it on his phone now: each entry the builders' wall lets
     * through for his messages app ([messagesApp], the holder of the phone's messages role) and his
     * keyboard ([keyboard]) as the phone has them, and for each one it holds back, a plain line
     * that it is his and stays.
     */
    fun onHisPhone(messagesApp: String?, keyboard: String?): Pair<List<Entry>, List<String>> {
        val (shown, his) = LIST.partition { BuilderWall.buildersMayTouch(it.pkg, messagesApp, keyboard) }
        return shown to his.map { "${it.name} (${it.pkg}) is yours on this phone (your messages app or your keyboard), so it stays and is not on the list." }
    }

    /** Kept off the list on purpose, and why: so that nobody adds them later without reading this. */
    val NOT_ON_IT = mapOf(
        "com.google.android.apps.bard" to "Gemini: decision 8 keeps it in its app; it only leaves the side button when Yume takes the seat",
        "com.samsung.android.svoiceime" to "Samsung voice input: his keyboard's voice typing may need it",
        "com.samsung.android.app.routines" to "Modes and Routines: his own automations run on it",
        "com.samsung.android.game.gos" to "Game Optimizing Service: removal is reported to upset games and updates on some phones",
        "com.samsung.android.app.updatecenter" to "App updates: an update service",
        "com.samsung.android.calendar" to "Samsung Calendar: his calendar may live in it"
    )
}
