package com.opendroid.ai.core.alive

/**
 * What he asked the builders to leave alone (HER_PRINCIPLES, "His phone: free rein, except what
 * he named"): YouTube, YouTube Music, Google Maps, Gmail, his contacts, his default messaging app
 * and his images. It binds the builders and the app's own changes (the removal list, the setup
 * screen, the app's automatic changes), never her: what she does on his phone is hers, and she
 * is told of his ask as a plain fact ([com.opendroid.ai.core.mind.SelfModel.hisAsk]).
 *
 * Beside his list, what his phone needs to work and stay secure, which no builder's list touches
 * either ([PHONE_NEEDS]): Play services and the Play Store, the system UI, the keyboard he uses,
 * security, carrier and update services.
 */
object BuilderWall {

    /** His named apps, by package. His messages app is read at run time as well ([isHis]). */
    val HIS = mapOf(
        "com.google.android.youtube" to "YouTube",
        "com.google.android.apps.youtube.music" to "YouTube Music",
        "com.google.android.apps.maps" to "Google Maps",
        "com.google.android.gm" to "Gmail",
        // His contacts: the store they live in, and the apps that show them.
        "com.android.providers.contacts" to "his contacts (the store)",
        "com.samsung.android.providers.contacts" to "his contacts (Samsung's store)",
        "com.google.android.syncadapters.contacts" to "his contacts (Google's sync)",
        "com.samsung.android.app.contacts" to "Samsung Contacts",
        "com.google.android.contacts" to "Google Contacts",
        "com.android.contacts" to "Contacts",
        // His messages, whichever of the two he uses; the one holding the messages role is added at run time.
        "com.samsung.android.messaging" to "Samsung Messages",
        "com.google.android.apps.messaging" to "Google Messages",
        "com.android.providers.telephony" to "his messages (Phone and Messaging Storage, where his SMS and MMS are kept)",
        // His images: the galleries and the store they live in.
        "com.sec.android.gallery3d" to "Samsung Gallery",
        "com.google.android.apps.photos" to "Google Photos",
        "com.android.providers.media" to "his images (the media store)",
        "com.android.providers.media.module" to "his images (the media store)",
        "com.google.android.providers.media.module" to "his images (the media store)"
    )

    /** What the phone needs to work and stay secure: never on a builder's list. */
    val PHONE_NEEDS = mapOf(
        "com.google.android.gms" to "Google Play services",
        "com.android.vending" to "Google Play Store",
        "com.android.systemui" to "the system UI",
        "com.samsung.android.honeyboard" to "Samsung Keyboard",
        "com.google.android.inputmethod.latin" to "Gboard",
        "com.wssyncmldm" to "Software update",
        "com.samsung.android.app.updatecenter" to "App updates",
        "com.sec.android.soagent" to "Software update (agent)",
        "com.samsung.android.sm.devicesecurity" to "Device security",
        "com.samsung.android.lool" to "Device care",
        "com.samsung.android.knox.attestation" to "Knox",
        "com.samsung.android.spay" to "Samsung Wallet",
        "com.samsung.android.samsungpass" to "Samsung Pass",
        "com.samsung.android.authfw" to "Samsung authentication",
        "com.android.phone" to "the phone's calls",
        "com.sec.android.app.SecSetupWizard" to "setup",
        "com.android.settings" to "Settings"
    )

    /** Whether [pkg] is one he named: on the fixed list, his messages app now ([messagesApp]), or a part of one. */
    fun isHis(pkg: String, messagesApp: String?): Boolean =
        pkg in HIS || pkg == messagesApp || HIS.keys.any { pkg.startsWith("$it.") }

    /** Whether [pkg] is one the phone needs, his keyboard now ([keyboard]) among them. */
    fun phoneNeeds(pkg: String, keyboard: String?): Boolean = pkg in PHONE_NEEDS || pkg == keyboard

    /**
     * Whether a builder's list, or a change the app makes by itself, may touch [pkg]: never one he
     * named and never one the phone needs. Her own acts are not asked here.
     */
    fun buildersMayTouch(pkg: String, messagesApp: String?, keyboard: String?): Boolean =
        !isHis(pkg, messagesApp) && !phoneNeeds(pkg, keyboard)

    /** The keyboard's package from Android's setting for it ("pkg/.Service"). */
    fun keyboardPackage(defaultInputMethod: String?): String? = defaultInputMethod?.substringBefore('/')?.takeIf { it.isNotBlank() }
}
