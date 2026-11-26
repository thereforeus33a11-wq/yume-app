package com.opendroid.ai.core.service

import com.opendroid.ai.core.voice.PreferredRecognizer

/**
 * What the permanent notification of the service says.
 *
 * With the persona on it carries her name and says only what is true at that moment:
 * that the wake phrases are being listened for, naming the ones that really are, or
 * otherwise just that the app is running. A build that runs as stock keeps the stock
 * notification word for word, with one exception: while the wake word cannot be heard
 * because this build does not go on to the online recogniser, the stock line would
 * claim a listening that is not happening, and the reason is said in its place.
 */
internal object ServiceNotificationText {

    /** [line] is the one line a collapsed notification shows; [full] is what it shows when opened. */
    data class Text(val title: String, val line: String, val full: String = line)

    /** The stock notification. */
    val STOCK = Text("OpenDroid Active", "Listening for wake word 'OpenDroid'")

    private const val PHRASES_ON_ONE_LINE = 3

    /** The one line shown while the wake phrases cannot be heard without the network. */
    const val WAKE_OFFLINE_UNAVAILABLE_LINE =
        "Not listening for the wake phrases: this phone cannot turn speech into text offline in your language."

    /**
     * Before the settings have been read nothing is known about who talks or what is
     * heard, so the notification carries the app's name and no line at all. Her wording
     * would be wrong on a build that turns out to run as stock, and the stock line would
     * claim listening under her name.
     */
    fun starting(appName: String): Text = Text(appName, "")

    /**
     * [herName] is her name when she is the one who talks, and null when the app runs as
     * stock; it is handed in so that this file needs nothing from her own code.
     * [listening] is whether the wake phrases are being heard right now, as the detector
     * itself reports it, and [phrases] are the ones it matches against.
     * [cannotHearOffline] is the detector saying why it hears nothing: the phone cannot
     * turn speech into text offline and the online recogniser may not be used. The
     * notification then says so, and how the offline language is got, whoever talks:
     * stock used the online recogniser here, so its line about listening would be untrue.
     */
    fun of(herName: String?, listening: Boolean, phrases: List<String>, cannotHearOffline: Boolean = false): Text {
        return wake(herName, listening, phrases, cannotHearOffline)
    }

    /**
     * The line about her ears (OWN_LIFE_PLAN phase 3), as a fact about the phone, never as her
     * attention or her answer (HER_PRINCIPLES, "Nothing obliges her"): "The microphone is on for
     * her" while it is open, why while it is paused, and null while the ears are closed, when the
     * line about the wake phrases holds. Android requires the notification of an app that listens.
     */
    fun ears(herName: String, status: com.opendroid.ai.core.life.ears.HerEars.Status): String? = when (status.state) {
        com.opendroid.ai.core.life.ears.HerEars.State.OPEN -> EARS_OPEN
        com.opendroid.ai.core.life.ears.HerEars.State.PAUSED -> "The microphone for her is paused (${status.why ?: "for now"})"
        com.opendroid.ai.core.life.ears.HerEars.State.CLOSED -> null
    }

    /** The line while the microphone is open for her ears. */
    const val EARS_OPEN = "The microphone is on for her"

    private fun wake(herName: String?, listening: Boolean, phrases: List<String>, cannotHearOffline: Boolean): Text {
        if (!listening && cannotHearOffline && phrases.isNotEmpty()) {
            return Text(
                herName ?: STOCK.title,
                WAKE_OFFLINE_UNAVAILABLE_LINE,
                "$WAKE_OFFLINE_UNAVAILABLE_LINE ${PreferredRecognizer.OFFLINE_REMEDY}"
            )
        }
        if (herName == null) return STOCK
        if (!listening || phrases.isEmpty()) return Text(herName, "The app is running.")
        val quoted = phrases.map { "\"$it\"" }
        val more = quoted.size - PHRASES_ON_ONE_LINE
        // The phone's wake detector, never her listening for her name.
        val line = "The phone's microphone listens for " + quoted.take(PHRASES_ON_ONE_LINE).joinToString(", ") +
            if (more > 0) " and $more more" else ""
        return Text(herName, line, "The phone's microphone listens for the wake phrases " + quoted.joinToString(", ") + "; what follows one is taken down by the phone.")
    }
}
