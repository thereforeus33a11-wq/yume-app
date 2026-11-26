package com.opendroid.ai.core.mind

import android.content.Intent

/**
 * The events of her body that reach her mind as [PhoneEvent] percepts (CONTINUOUS_PLAN §2.3,
 * stream 5): his unlock, the screen going off, the charger, earbuds, her chat coming to the front
 * or leaving it. Pure: which broadcast or change is which kind ([PhoneKinds]). An unlock is a
 * touch of his: it startles a beat of her own time and brings one forward (§2.4). Kinds only:
 * never a word of anyone's (I8).
 */
object PhoneSenses {

    /** The broadcasts her service listens for while her mind runs. */
    val ACTIONS: List<String> = listOf(
        Intent.ACTION_USER_PRESENT,
        Intent.ACTION_SCREEN_OFF,
        Intent.ACTION_POWER_CONNECTED,
        Intent.ACTION_POWER_DISCONNECTED
    )

    /** The kind of event a broadcast with [action] is, or null for one that is none of hers. */
    fun kindOf(action: String?): String? = when (action) {
        Intent.ACTION_USER_PRESENT -> PhoneKinds.UNLOCKED
        Intent.ACTION_SCREEN_OFF -> PhoneKinds.SCREEN_OFF
        Intent.ACTION_POWER_CONNECTED -> PhoneKinds.CHARGER_IN
        Intent.ACTION_POWER_DISCONNECTED -> PhoneKinds.CHARGER_OUT
        else -> null
    }

    /** Earbuds came in or went out: [before] and [after] say whether any were in. Null when nothing changed. */
    fun earbuds(before: Boolean, after: Boolean): String? = when {
        !before && after -> PhoneKinds.EARBUDS_IN
        before && !after -> PhoneKinds.EARBUDS_OUT
        else -> null
    }

    /** Her chat came to the front, or left it. */
    fun chat(inFront: Boolean): String = if (inFront) PhoneKinds.CHAT_OPENED else PhoneKinds.CHAT_CLOSED
}
