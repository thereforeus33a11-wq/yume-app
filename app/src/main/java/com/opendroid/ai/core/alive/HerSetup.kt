package com.opendroid.ai.core.alive

/**
 * OS3, the one-time grants (OS_PLAN §1.2 L4, ALIVE 4.4): what he does in one session from his
 * computer, with the app's real package id ([pkg], read from the build), in order: what he does
 * first, the four commands, and what he does after. Only he runs them; the app runs no shell
 * command at all, and nothing her model writes is ever run as one (I15). Every grant is one
 * Android documents for a developer's computer; nothing goes around a security feature (I20).
 */
object HerSetup {

    data class Step(val text: String, val command: String? = null)

    /** Before the session, on the phone. */
    val FIRST = listOf(
        Step("Settings > About phone > Software information: tap Build number seven times, so that Developer options appear."),
        Step("Settings > Developer options: USB debugging on. Plug the phone into your computer and allow it there."),
        Step(
            "Settings > Security and privacy > Auto Blocker: off for the session. If Identity Check is on, One UI may ask for your " +
                "fingerprint or face first. Leave Auto Blocker's automatic turn-on after 30 minutes on: it comes back by itself, so " +
                "finish within those 30 minutes."
        ),
        Step("On your computer, check that the phone answers.", "adb devices")
    )

    /** The four grants, for the app with package [pkg]. */
    fun commands(pkg: String): List<Step> = listOf(
        Step(
            "Lets the app put her accessibility service back after an update dropped it, and only then (never after you or a security " +
                "feature turned it off, Force stop included). It gives back no role.",
            "adb shell pm grant $pkg android.permission.WRITE_SECURE_SETTINGS"
        ),
        Step("Lets the app run in the background whatever One UI's tidying says.", "adb shell cmd appops set $pkg RUN_ANY_IN_BACKGROUND allow"),
        Step("Keeps the app off the list Doze holds back.", "adb shell cmd deviceidle whitelist +$pkg"),
        Step(
            "Makes Yume the digital assistant: the side button, and her ears and eyes after a restart. The same as Settings > Apps > " +
                "Default apps > Digital assistant app > Yume.",
            "adb shell cmd role add-role-holder android.app.role.ASSISTANT $pkg"
        )
    )

    /** After the session. */
    val AFTER = listOf(
        Step("Unplug the phone. Auto Blocker comes back by itself after 30 minutes, or turn it back on now."),
        Step(
            "Settings > Developer options: off, unless you are taking Shizuku later. The grants stay; some banking apps refuse to run " +
                "while USB debugging is on."
        )
    )

    /** How to take each grant back, from his computer. */
    fun takeBack(pkg: String): List<String> = listOf(
        "adb shell pm revoke $pkg android.permission.WRITE_SECURE_SETTINGS",
        "adb shell cmd appops set $pkg RUN_ANY_IN_BACKGROUND default",
        "adb shell cmd deviceidle whitelist -$pkg",
        "adb shell cmd role remove-role-holder android.app.role.ASSISTANT $pkg"
    )

    /** Every command on the screen, for the test that holds them to the builders' wall. */
    fun allCommands(pkg: String): List<String> =
        (FIRST + commands(pkg) + AFTER).mapNotNull { it.command } + takeBack(pkg) + PhoneTidy.LIST.flatMap { listOf(it.remove, it.restore) } + PhoneTidy.LOOK_FIRST
}

/**
 * Her accessibility service, put back only when an update dropped it (OS_PLAN §1.2 L4, I20): the
 * app switches it back on by itself only where it was on at the app's last look and the app's
 * version or the phone's build changed since; at any other moment it went off by his choice or a
 * security feature's (Advanced Protection, Play Protect, Auto Blocker, his Force stop), and stays off.
 */
object AccessibilityKeeper {

    /**
     * The app's last look: whether the service was on, for which version of the app and which build
     * of the phone, and whether it may have gone off by him or a security feature since
     * ([turnedOffWhileRunning]: Android let go of it while the app ran, or a stop of his came).
     */
    data class Look(val on: Boolean, val version: Long, val build: String, val turnedOffWhileRunning: Boolean = false)

    enum class Do { NOTHING, PUT_BACK }

    /**
     * What to do now that the service is [onNow], at app [version] on phone [build], after [last].
     * Put back only where it was on at the last look, nothing turned it off while the app ran, the
     * app or the phone was updated since, the grant is held ([mayWrite]), and it is off now.
     */
    fun decide(last: Look?, onNow: Boolean, version: Long, build: String, mayWrite: Boolean): Do = when {
        onNow || last == null || !mayWrite -> Do.NOTHING
        !last.on || last.turnedOffWhileRunning -> Do.NOTHING
        last.version == version && last.build == build -> Do.NOTHING
        else -> Do.PUT_BACK
    }

    /** Android's list of enabled services ("a/b:c/d") with [component] added, never another taken out or written over. */
    fun withService(enabled: String?, component: String): String {
        val list = enabled.orEmpty().split(':').filter { it.isNotBlank() }
        return if (list.any { it.equals(component, ignoreCase = true) }) list.joinToString(":") else (list + component).joinToString(":")
    }

    /** Whether Android's list holds [component]. */
    fun holds(enabled: String?, component: String): Boolean =
        enabled.orEmpty().split(':').any { it.equals(component, ignoreCase = true) }
}
