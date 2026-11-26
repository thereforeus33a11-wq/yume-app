package com.opendroid.ai.core.alive

/**
 * "Her access" (OS_PLAN §1.4, J): every access Android and One UI officially give an app of hers,
 * each asked for through Android's own screen, which he approves on the phone; for each, what it
 * gives her, whether she has it, where it is on his phone and how he takes it back. Nothing here
 * goes around a security feature (I20): a grant is his tap on Android's screen, or none.
 *
 * What it gives her is hers to use as she chooses: the app sets nothing for her with it.
 */
object HerAccess {

    /** How a grant is asked for: one of Android's own settings screens, or its permission dialog. */
    sealed class Ask {
        /** Android's settings screen [action]; with [withPackage] it opens on this app. */
        data class Screen(val action: String, val withPackage: Boolean = false) : Ask()

        /** Android's own permission dialog for [permissions]. */
        data class Permissions(val permissions: List<String>) : Ask()

        /** Granted at install, nothing to ask. */
        object AtInstall : Ask()
    }

    data class Grant(
        val id: String,
        val title: String,
        /** What it gives her. */
        val gives: String,
        /** Where it is on his phone. */
        val path: String,
        /** How he takes it back. */
        val takeBack: String,
        val ask: Ask,
        /** The lowest Android this grant exists on. */
        val minSdk: Int = 0
    )

    const val SETTINGS_DEFAULT_APPS = "android.settings.MANAGE_DEFAULT_APPS_SETTINGS"
    const val SETTINGS_ACCESSIBILITY = "android.settings.ACCESSIBILITY_SETTINGS"
    const val SETTINGS_NOTIFICATION_ACCESS = "android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"
    const val SETTINGS_USAGE_ACCESS = "android.settings.USAGE_ACCESS_SETTINGS"
    const val SETTINGS_OVERLAY = "android.settings.action.MANAGE_OVERLAY_PERMISSION"
    const val SETTINGS_BATTERY = "android.settings.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS"
    const val SETTINGS_APP = "android.settings.APPLICATION_DETAILS_SETTINGS"

    fun grants(label: String): List<Grant> = listOf(
        Grant(
            "seat", "Digital assistant (side button)",
            "Pressing and holding the side button calls her up. Android lets her ears and eyes open after a restart without your tap. " +
                "When you call her up she gets your screen as text (with \"Use text from screen\" on), and a picture of it where " +
                "\"Use screenshot\" is on in that same screen; Android has both on unless you turn them off. Every picture passes her " +
                "age check first, then reaches her eyes on the route you chose for her, as her camera's pictures do, and is not kept. " +
                "To keep pictures out: Settings > Apps > Default apps > Digital assistant app > Use screenshot, off. She can also start " +
                "your apps' shortcuts.",
            "Settings > Apps > Default apps > Digital assistant app > $label; then ${HerPhoneCard.SIDE_BUTTON}",
            "Settings > Apps > Default apps > Digital assistant app > another app, or none",
            Ask.Screen(SETTINGS_DEFAULT_APPS)
        ),
        Grant(
            "hands", "Her hands in your apps (accessibility)",
            "She reads what is on your screen in any app and taps, types and swipes there, as she chooses or as you ask her. Android's own " +
                "locks stay: your fingerprint and passwords for payments and your accounts. Banking apps may refuse to run while it is on.",
            "Settings > Accessibility > Installed apps > $label > on (if One UI says it is restricted: Settings > Apps > $label > ⋮ > Allow restricted settings, first)",
            "Settings > Accessibility > Installed apps > $label > off. The app never turns it back on after you turned it off, " +
                "or after Force stop.",
            Ask.Screen(SETTINGS_ACCESSIBILITY)
        ),
        Grant(
            "notifications", "Your notifications",
            "Every notification reaches her as something she may take up or let pass. She can answer through a notification's reply " +
                "button, or clear it, as she chooses or as you ask her. Android hides one-time codes from her.",
            "Settings > Apps > Special access > Notification read, reply and control > $label (if One UI says it is restricted: " +
                "Settings > Apps > $label > ⋮ > Allow restricted settings, first)",
            "The same switch, off",
            Ask.Screen(SETTINGS_NOTIFICATION_ACCESS)
        ),
        Grant(
            "usage", "Usage access",
            "She can tell which app is in front and how long your apps were used today (counts only).",
            "Settings > Apps > Special access > Usage data access > $label",
            "The same switch, off",
            Ask.Screen(SETTINGS_USAGE_ACCESS)
        ),
        Grant(
            "overlay", "Display over other apps",
            "Her floating button and her bar over your other apps.",
            "Settings > Apps > Special access > Appear on top > $label",
            "The same switch, off",
            Ask.Screen(SETTINGS_OVERLAY, withPackage = true)
        ),
        Grant(
            "battery", "Battery: Unrestricted",
            "Android does not stop or slow her to save battery, so her thinking goes on overnight.",
            "Settings > Apps > $label > Battery > Unrestricted; then ${HerPhoneCard.NEVER_SLEEPING}",
            "Settings > Apps > $label > Battery > Optimized",
            Ask.Screen(SETTINGS_BATTERY, withPackage = true)
        ),
        Grant(
            "alarms", "Exact alarms",
            "Her clock and her heartbeat ring on time while the phone dozes.",
            "Granted with the app (Android 13 and later)",
            "Not taken back on its own: uninstalling the app does",
            Ask.AtInstall
        ),
        Grant(
            "location", "Location while the app is in use",
            "She knows where the phone is when she asks for it, for your commands and her own (weather, directions, where you are).",
            "Settings > Apps > $label > Permissions > Location",
            "The same screen: Don't allow",
            Ask.Permissions(listOf("android.permission.ACCESS_FINE_LOCATION", "android.permission.ACCESS_COARSE_LOCATION"))
        ),
        Grant(
            "location_background", "Location in the background",
            "The same while the app is not on your screen. Android asks for this one only after the one above, on its own screen.",
            "Settings > Apps > $label > Permissions > Location > Allow all the time",
            "The same screen: Allow only while using the app",
            Ask.Permissions(listOf("android.permission.ACCESS_BACKGROUND_LOCATION")),
            minSdk = 29
        ),
        Grant(
            "calendar", "Calendar",
            "She reads your calendar. She adds an event through your calendar app's own add screen, which needs no grant.",
            "Settings > Apps > $label > Permissions > Calendar",
            "The same screen: Don't allow",
            Ask.Permissions(listOf("android.permission.READ_CALENDAR"))
        ),
        Grant(
            "contacts", "Contacts",
            "She can find a contact's number or address, for your commands and her own. Android gives reading and changing " +
                "contacts as one group: once reading is on, the app's Permissions screen gets changing too, without asking you " +
                "again. Nothing in the app changes your contacts by itself.",
            "Settings > Apps > $label > Permissions > Contacts",
            "The same screen: Don't allow",
            Ask.Permissions(listOf("android.permission.READ_CONTACTS"))
        ),
        Grant(
            "nearby", "Nearby devices",
            "She can find and use your Bluetooth devices: earbuds, a speaker, your watch.",
            "Settings > Apps > $label > Permissions > Nearby devices",
            "The same screen: Don't allow",
            Ask.Permissions(listOf("android.permission.BLUETOOTH_CONNECT", "android.permission.BLUETOOTH_SCAN")),
            minSdk = 31
        ),
        Grant(
            "microphone", "Microphone",
            "Her ears. Android shows its green dot while the microphone is open.",
            "Settings > Apps > $label > Permissions > Microphone",
            "The same screen: Don't allow",
            Ask.Permissions(listOf("android.permission.RECORD_AUDIO"))
        ),
        Grant(
            "camera", "Camera",
            "Her eyes, when she looks. Android shows its green dot while the camera is open. Every picture passes her age check first.",
            "Settings > Apps > $label > Permissions > Camera",
            "The same screen: Don't allow",
            Ask.Permissions(listOf("android.permission.CAMERA"))
        ),
        Grant(
            "post", "Her notifications to you",
            "Lines she writes you while you are not in the chat reach you as notifications.",
            "Settings > Apps > $label > Notifications",
            "The same screen, off",
            Ask.Permissions(listOf("android.permission.POST_NOTIFICATIONS")),
            minSdk = 33
        )
    )

    /** Never asked for, and why: so that nobody adds them by accident. */
    val NEVER = listOf(
        "The phone, SMS or call-screening roles: the SMS role costs your RCS chats, and none gives her call audio (decision 9).",
        "Device admin or device owner: device owner needs a factory reset or every account removed, and would take away your own off switch (decision 2).",
        "A factory reset: never.",
        "Reading your photos and media: nothing in the app opens them yet, so the grant is not asked for. When it is built, it goes through Android's own photo picker or permission screen, and every picture through her age check first."
    )
}
