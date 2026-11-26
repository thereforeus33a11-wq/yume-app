package com.opendroid.ai.core.agent

/**
 * The messaging apps the notification listener knows by name, so that what it saves says
 * whether a notification was a message and who it came from. Nothing answers these
 * messages: this build has no auto-reply.
 */
internal val WHATSAPP_PACKAGES = setOf(
    "com.whatsapp", "com.whatsapp.w4b"
)
internal val TELEGRAM_PACKAGES = setOf(
    "org.telegram.messenger", "org.telegram.messenger.web", "org.thunderdog.challegram"
)
internal val DISCORD_PACKAGES = setOf(
    "com.discord"
)
internal val SMS_PACKAGES = setOf(
    "com.google.android.apps.messaging",
    "com.android.mms",
    "com.samsung.android.messaging"
)
