package com.opendroid.ai.core.alive

/**
 * OS0, "Her phone": the facts of his phone that decide how she lives in it, for him, each with a
 * plain hint and, where he can change it, the path on his phone. Read only: nothing here asks for
 * a role, a grant or a setting (I20). Pure, so that a test reads each line as he does.
 */
object HerPhoneCard {

    data class Facts(
        val release: String,
        val sdk: Int,
        /** Android's security patch level ("2026-08-01"); blank where the phone does not say. */
        val securityPatch: String,
        val unrestricted: Boolean?,
        val exactAlarms: Boolean?,
        val sideButton: Boolean?,
        /** Her stops in the last 24 hours, by kind. */
        val stops: List<StopCount>,
        /** Gemini Nano's status as ML Kit gives it ([NanoStatus]); null until it has answered. */
        val nano: NanoStatus? = null,
        /** The app's name in his settings. */
        val label: String = "Yume"
    )

    data class Row(val title: String, val value: String, val hint: String, val path: String? = null)

    /** Gemini Nano, as ML Kit's own status check answers (D58). */
    enum class NanoStatus(val words: String) {
        AVAILABLE("Available on this phone"),
        DOWNLOADABLE("Supported, not downloaded (this card downloads nothing)"),
        DOWNLOADING("Being downloaded"),
        UNAVAILABLE("Not supported on this phone"),
        UNKNOWN("ML Kit did not answer");

        companion object {
            /** ML Kit's FeatureStatus numbers: 0 unavailable, 1 downloadable, 2 downloading, 3 available. */
            fun of(code: Int?): NanoStatus = when (code) {
                0 -> UNAVAILABLE
                1 -> DOWNLOADABLE
                2 -> DOWNLOADING
                3 -> AVAILABLE
                else -> UNKNOWN
            }
        }
    }

    /** The patch level that her own screen later needs (OWN_LIFE Phase 6's gate). */
    const val PATCH_NEEDED = "2026-05-01"

    fun rows(f: Facts): List<Row> = buildList {
        add(Row("Android", "Android ${f.release} (API ${f.sdk})", "The Android version her app runs on.", "Settings > About phone > Software information"))
        add(
            Row(
                "Security patch",
                f.securityPatch.ifBlank { "not given by the phone" },
                if (f.securityPatch.isNotBlank() && f.securityPatch >= PATCH_NEEDED) {
                    "Recent enough for her own screen later (it needs $PATCH_NEEDED or newer)."
                } else {
                    "Her own screen later (Shizuku, OS7) needs $PATCH_NEEDED or newer."
                },
                "Settings > Software update"
            )
        )
        add(
            Row(
                "One UI",
                "not readable by an app",
                "Android gives apps no official way to read the One UI version, so the card does not guess it. Your phone shows it.",
                "Settings > About phone > Software information > One UI version"
            )
        )
        add(
            when (f.unrestricted) {
                true -> Row("Battery", "Unrestricted", "One UI may still close apps it thinks are idle: also add her to Never sleeping apps.", NEVER_SLEEPING)
                false -> Row(
                    "Battery", "Optimized or restricted",
                    "One UI may stop her while the phone sleeps, and her thinking stalls overnight. Set her to Unrestricted.",
                    "Settings > Apps > ${f.label} > Battery > Unrestricted; then $NEVER_SLEEPING"
                )
                null -> Row("Battery", "not known", "The phone did not answer.", "Settings > Apps > ${f.label} > Battery")
            }
        )
        add(
            when (f.exactAlarms) {
                true -> Row("Exact alarms", "Allowed", "Her clock and her heartbeat ring on time while the phone dozes (at most about every 9 minutes in deep Doze).")
                false -> Row("Exact alarms", "Not allowed", "Her clock rings late while the phone dozes.", "Settings > Apps > ${f.label} > Alarms and reminders")
                null -> Row("Exact alarms", "not known", "The phone did not answer.")
            }
        )
        add(
            when (f.sideButton) {
                true -> Row(
                    "Digital assistant (side button)", "She holds it",
                    "Pressing and holding the side button calls her up, and her ears and eyes open again after a restart without your tap.",
                    SIDE_BUTTON
                )
                false -> Row(
                    "Digital assistant (side button)", "Not hers",
                    "Only you can give it to her; the app never takes it. Then point the side button at it.",
                    "Settings > Apps > Default apps > Digital assistant app > ${f.label}; then $SIDE_BUTTON"
                )
                null -> Row("Digital assistant (side button)", "not known", "The phone did not answer.")
            }
        )
        val all = f.stops.sumOf { it.times }
        add(
            Row(
                "Her stops, last 24 h",
                if (all == 0) "none" else "$all: " + f.stops.joinToString(", ") { "${it.times} ${it.kind.his}" },
                "How often Android stopped her mind, as Android keeps it: numbers only. She is told each time she starts again."
            )
        )
        f.nano?.let {
            add(
                Row(
                    "Gemini Nano (Google's model on the phone)", it.words,
                    "For your information only (D58): it is a fixed Google model, never her, and it refuses to run from the background."
                )
            )
        }
    }

    const val NEVER_SLEEPING = "Settings > Battery > Background usage limits > Never sleeping apps > add Yume"
    const val SIDE_BUTTON = "Settings > Advanced features > Side button > Press and hold > Digital assistant"

    /** Her Stop, as the card says it to him. */
    const val STOP_TITLE = "Put her to sleep"
    const val STOP_HINT =
        "The app closes, and she sleeps until you open it again, press her button or call her up with the side button: nothing of hers starts " +
            "meanwhile, no microphone, camera, voice or thought, whatever alarm or restart comes. When she wakes she is told when " +
            "she slept and for how long. Stop in the phone's task manager and Force stop do the same."
}
