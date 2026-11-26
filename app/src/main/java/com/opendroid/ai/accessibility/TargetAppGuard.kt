package com.opendroid.ai.accessibility

/**
 * True only when the app the message was handed to owns the active window. Without a
 * known target the answer is no: a label match in an unknown window could be anything,
 * including OpenDroid's own chat Send button.
 */
internal fun isTargetAppInFront(activePackage: CharSequence?, targetPackage: String?): Boolean =
    targetPackage != null && activePackage?.toString() == targetPackage

/** resolveActivity answers "android" when it would show the chooser, which is no target. */
internal fun resolveTargetPackage(resolvedPackage: String?, fallbackPackage: String?): String? =
    resolvedPackage?.takeUnless { it == "android" } ?: fallbackPackage

/**
 * True when the window in front is this app's own. That window shows the chat and her
 * notebook; read back as "the screen" they would land in a plan, in a model prompt or in
 * a message to someone else.
 */
internal fun isOwnWindowInFront(activePackage: CharSequence?, ownPackage: String): Boolean =
    activePackage?.toString() == ownPackage

/**
 * What a screen-reading action answers, as a failed step, instead of reading or
 * capturing this app's own window. Worded as a request ("please") on purpose: a failed
 * step's text is shown to the user as written only when it reads like guidance, and is
 * replaced by a vague "something didn't work" line otherwise.
 */
internal const val OWN_SCREEN_NOT_READ =
    "Not read: this app's own screen is in front, and it does not read or capture its own chat and notes. " +
        "Please open the app you want read, then ask again."
