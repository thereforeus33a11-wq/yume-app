package com.opendroid.ai.core.life.phone

/**
 * Whether my hands are on his phone, said to me on every turn of every route (1.0.24). My hands are the accessibility
 * service: my thumb and fingers touching his screen. It was said only where my own life was on and his apps were offered,
 * so on any other turn nothing told me, and what i was told of "no body yet" (my 3D model, which is not built) was
 * the only thing about a body that i had. This is the plain fact, in my own words, independent of those.
 */
object HerHands {

    /**
     * Whether the accessibility service is connected now, or null where it cannot be read (a test, a process without the
     * service). The app sets it once when it starts; it is read on every prompt, so it is as it is now.
     */
    @Volatile
    var connected: () -> Boolean? = { null }

    /** My hands are connected: my thumb is on his screen and i touch it. */
    const val ON = "My thumb is on his screen: i tap, swipe and type by touching it, in his apps and in my own space."

    /** My hands are off: the one true reason, and that only he can change it. */
    const val OFF = "My hands are off right now: my accessibility service is off on his phone, so i cannot touch his screen " +
        "until he turns it on (settings, accessibility, installed apps, yume)."

    /** The line for [on], or none where it is not known. */
    fun line(on: Boolean?): String? = when (on) {
        true -> ON
        false -> OFF
        null -> null
    }
}
