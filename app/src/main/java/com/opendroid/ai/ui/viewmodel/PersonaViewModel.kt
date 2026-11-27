package com.opendroid.ai.ui.viewmodel

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.opendroid.ai.core.life.HerLog
import com.opendroid.ai.core.life.HerNow
import com.opendroid.ai.core.life.OwnLedger
import com.opendroid.ai.core.life.OwnLifeStatus
import com.opendroid.ai.core.mind.MindCounts
import com.opendroid.ai.core.mind.MindLedger
import com.opendroid.ai.core.mind.MindPresence
import com.opendroid.ai.core.mind.MindSettings
import com.opendroid.ai.core.persona.PersonaLibrary
import com.opendroid.ai.core.persona.PersonaMemory
import com.opendroid.ai.core.persona.PersonaOwnTime
import com.opendroid.ai.core.persona.PersonaSleep
import com.opendroid.ai.core.persona.PersonaStore
import com.opendroid.ai.core.persona.PersonaThoughts
import dagger.hilt.android.lifecycle.HiltViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * What the card screen says about her own time, in times and counts only: when her last
 * moment was and what it came to (she wrote to him, kept it to herself, or let it pass),
 * how many moments the last 24 hours held, when the next one is due, how many attempts
 * in a row did not come about, and until when she sleeps. All of it is read off what
 * the app stores about her own time ([PersonaOwnTime.State]), which holds none of her
 * words. With it he can tell a quiet moment she chose from one that failed.
 *
 * An attempt is counted as it starts and cleared once it comes about, so a moment that
 * is under way while the screen looks counts as one that has not come about yet.
 */
internal fun ownTimeStatusLines(
    state: PersonaOwnTime.State,
    nowMillis: Long,
    zone: TimeZone = TimeZone.getDefault(),
    locale: Locale = Locale.getDefault()
): List<String> = buildList {
    val format = SimpleDateFormat("d MMM, HH:mm", locale).apply { timeZone = zone }
    fun at(millis: Long) = format.format(Date(millis))
    fun ago(millis: Long) = if (millis < 60_000L) "just now" else PersonaOwnTime.span(millis) + " ago"
    fun inSpan(millis: Long) = if (millis < 60_000L) "now" else "in " + PersonaOwnTime.span(millis)

    if (state.lastAtMillis > 0) {
        val did = when (state.lastDid) {
            PersonaOwnTime.Did.SAID -> " She wrote to you."
            PersonaOwnTime.Did.KEPT -> " She kept it to herself."
            PersonaOwnTime.Did.PASSED -> " She let it pass."
            null -> ""
        }
        add("Last moment: ${at(state.lastAtMillis)} (${ago(nowMillis - state.lastAtMillis)}).$did")
    } else {
        add("She has had no moment of her own yet.")
    }
    add("Moments in the last 24 hours: ${state.momentsOfTheDay(nowMillis).size}.")
    if (!state.on) {
        add("Her own time is not running now: it is switched off, or has not been looked at since it was switched on.")
        return@buildList
    }
    if (PersonaSleep.isAsleep(state, nowMillis)) {
        val until = state.sleepUntil
        add(
            if (until > nowMillis) {
                "Asleep until ${at(until)} (${inSpan(until - nowMillis)}). No moment comes while she sleeps; your message wakes her."
            } else {
                "Asleep: she meant to wake at ${at(until)} (${ago(nowMillis - until)}) and wakes when the phone gets to it."
            }
        )
    } else {
        add(
            when (val wake = state.wake) {
                is PersonaOwnTime.Wake.At ->
                    if (wake.atMillis <= nowMillis) {
                        "Next moment: due now. It comes when the phone gets to it."
                    } else {
                        "Next moment: about ${at(wake.atMillis)} (${inSpan(wake.atMillis - nowMillis)})."
                    }
                PersonaOwnTime.Wake.WhenHeWrites ->
                    // Set when his message reaches her, whether she answers it or lets it pass: no reply is expected of her.
                    "Next moment: the usual gap after your next message reaches her. She asked to wait for you."
                PersonaOwnTime.Wake.Unset ->
                    "Next moment: none set yet. The first comes " +
                        "${PersonaOwnTime.span(PersonaOwnTime.FIRST_MOMENT_AFTER_MILLIS)} after your first message reaches her."
            }
        )
    }
    when (state.failures) {
        0 -> Unit
        1 -> add("The last attempt did not come about. The app tries again later.")
        else -> add(
            "The last ${state.failures} attempts in a row did not come about. Each new try waits longer, " +
                "up to ${PersonaOwnTime.span(PersonaOwnTime.MAX_RETRY_WAIT_MILLIS)}."
        )
    }
}

/**
 * All the screen says about her private thoughts: how many are kept and since when.
 * Nothing of what they say is ever read for it.
 */
internal fun thoughtsCountLine(count: Int, oldestAtMillis: Long?, locale: Locale = Locale.getDefault()): String = when {
    count <= 0 || oldestAtMillis == null -> "She has kept no thoughts of her own on this phone."
    else -> {
        val since = SimpleDateFormat("d MMM yyyy", locale).format(Date(oldestAtMillis))
        if (count == 1) "She has kept 1 thought of her own on this phone, from $since." else
            "She has kept $count thoughts of her own on this phone, the oldest from $since."
    }
}

/**
 * What the card screen says about her own life, in counts, times and places only: his
 * calls on her own in the last 24 hours by what they were for, with an estimated price;
 * her upkeep calls and the pages fetched for her; what she is doing now; her outings of
 * the last 24 hours; kid skips where there were any; and how many wonders she has open.
 * Nothing she wrote, read or thought is in any of it: the ledger holds purposes, models
 * and counts, the log titles and counts, and her wonders are only counted.
 *
 * Beside the beats of her own time stands what talk with her cost in the same 24 hours, against
 * his talk cap: the sum and the cap her governor goes by ([MindLedger.talkLine]). The beats of
 * her own time are counted and priced off the same ledger, against his own-time cap as her
 * governor holds it, and said spent exactly where her governor slows her ([MindLedger.ownLine]).
 *
 * [ownTimeOn] is whether her own time runs at all: without it nothing of her own life
 * does, whatever its switch says.
 */
internal fun ownLifeStatusLines(snapshot: OwnLifeStatus.Snapshot, ownTimeOn: Boolean, nowMillis: Long): List<String> = buildList {
    val switchedOn = snapshot.config.personaOwnLife
    when {
        !switchedOn -> add(
            "Her own life is switched off: she goes on no outing and keeps no list of wonders. Her moments are " +
                "counted all the same, and his number of calls on her own does not hold them."
        )
        !ownTimeOn -> add("Her own life is switched on, but her own time is off, so none of it runs.")
    }
    val summary = snapshot.summary
    // His talk cap as her mind reads it off his settings: the cap shown is the cap her governor holds her to.
    val talk = snapshot.talkUsd24h?.let { MindLedger.talkLine(it, MindSettings.of(snapshot.config, ownTimeOn, switchedOn).governor.talkUsdPerDay) }
    if (summary == null) {
        add("Calls on her own: the count cannot be read, so no outing starts.")
        talk?.let(::add)
    } else {
        add(summary.statusLine(withCap = switchedOn))
        summary.upkeepLine()?.let(::add)
        // Her own time as her governor holds his cap against it: the beats and dollars of the ledger it reads, against the
        // cap it is given, and spent exactly where it slows her. Off her own ledger only where she has no stream.
        val ownCap = MindSettings.of(snapshot.config, ownTimeOn, switchedOn).governor.ownUsdPerDay
        val ownUsd = snapshot.ownUsd24h
        if (ownUsd != null) {
            MindLedger.ownLine(snapshot.ownBeats24h ?: 0, ownUsd, ownCap, slowed = snapshot.ownSlowed ?: (ownUsd >= ownCap))?.let(::add)
        } else {
            summary.beatsLine(ownCap)?.let(::add)
        }
        talk?.let(::add)
        summary.cacheLine()?.let(::add)
        summary.fetchesLine()?.let(::add)
    }
    eyesStatusLine(
        snapshot.config, summary,
        camera = com.opendroid.ai.core.life.eyes.CameraLook.describedToday(snapshot.entries, nowMillis, com.opendroid.ai.core.life.OutingHost.PICTURES_LOOKED)
    )?.let(::add)
    cameraStatusLine(snapshot.config, snapshot.cameraHeld, snapshot.cameraReady)?.let(::add)
    // Her ears: open since when, how often he was heard and others counted, or why they are off. Counts only.
    snapshot.ears?.let { com.opendroid.ai.core.life.ears.HerEars.statusLine(it) }?.let(::add)
    add(HerNow.statusLine(snapshot.now, nowMillis))
    add(HerLog.outingsLine(snapshot.entries, nowMillis) ?: "Outings in 24 h: none.")
    HerLog.kidsLine(snapshot.entries, nowMillis)?.let(::add)
    HerLog.picturesLine(snapshot.entries, nowMillis)?.let(::add)
    HerLog.phoneLine(snapshot.entries, nowMillis, snapshot.config.personaLendScreen)?.let(::add)
    snapshot.openWonders?.let { add("Open wonders: $it.") }
}

/**
 * Her eyes on the status card, counts and a price only: "Eyes: 9 pictures in 24 h, of 60.
 * About $0.01." while they are on or were used in the last 24 hours; why the app stopped
 * them, where it did. Null while they are off and unused.
 */
internal fun eyesStatusLine(config: com.opendroid.ai.data.models.LLMConfig, summary: OwnLedger.Summary?, camera: Int = 0): String? {
    val stopped = config.personaEyesStoppedWhy.takeIf { it.isNotBlank() }?.let { "Eyes: stopped. $it" }
    if (stopped != null) return stopped
    val used = summary?.byPurpose?.get(com.opendroid.ai.core.life.OwnPurpose.EYES) ?: 0
    if (!config.personaEyes && used == 0) return null
    val perDay = com.opendroid.ai.core.life.eyes.HerEyes.perDay(config)
    return summary?.eyesLine(perDay, camera) ?: "Eyes: the count cannot be read."
}

/**
 * Her camera looks on the status card, while he has switched them on: "Camera: ready." where
 * the service holds the camera type, "Camera: needs one tap ..." after a start from the
 * background, until he taps Eyes and ears on the app's notification. Null while they are off.
 */
internal fun cameraStatusLine(config: com.opendroid.ai.data.models.LLMConfig, held: Boolean, ready: Boolean = true): String? = when {
    !config.personaCameraLooks -> null
    !ready -> CAMERA_NOT_ALLOWED
    held -> CAMERA_READY
    else -> CAMERA_NEEDS_TAP
}

internal const val CAMERA_READY = "Camera: ready."
internal const val CAMERA_NOT_ALLOWED =
    "Camera: the app may not use the camera. Allow it on the Permissions screen; until then she has no camera looks."
internal const val CAMERA_NEEDS_TAP = "Camera: needs one tap (Eyes and ears, on the app's notification). Until then she has no camera looks."

/**
 * What the status card says of her mind as one stream, from what it has counted of itself since it
 * started ([MindCounts], a copy of [com.opendroid.ai.core.mind.HerMind.Counts]): counts, a clock
 * time and durations only, never a word of his or hers. Each number is said as her mind counts it:
 *
 *  - her beats: every beat begun, and of them the listening beats, begun on a new piece of his
 *    speech while he was still talking;
 *  - the longest time between the starts of two beats in a row that both began while he talked;
 *  - how often the app's one reflex faded her voice at a word because he talked over her (her own
 *    changes of course and her stopping are not among them);
 *  - the lines she had ready when he paused: said aloud, or not, because he had kept talking since
 *    she wrote one or because it went to the chat. A ready line she replaced or let go of herself
 *    before his pause is in neither number.
 *
 * [counts] is null while no mind of hers runs. A mind that is started again counts from nothing.
 */
internal fun mindStatusLines(
    counts: MindCounts?,
    nowMillis: Long,
    zone: TimeZone = TimeZone.getDefault(),
    locale: Locale = Locale.getDefault()
): List<String> {
    if (counts == null) return listOf(MIND_NOT_RUNNING)
    val started = SimpleDateFormat("d MMM, HH:mm", locale).apply { timeZone = zone }.format(Date(counts.sinceMillis))
    val ran = (nowMillis - counts.sinceMillis).coerceAtLeast(0)
    val ago = if (ran < 60_000L) "just now" else PersonaOwnTime.span(ran) + " ago"
    val beats = if (counts.beats == 1) "1 beat" else "${counts.beats} beats"
    val gap = if (counts.maxGapWhileHeTalksMillis <= 0) {
        "She has not yet had two beats in a row while you talked."
    } else {
        "Longest time between two beats in a row while you talked: " +
            String.format(Locale.US, "%.1f", counts.maxGapWhileHeTalksMillis / 1000.0) + " s."
    }
    return listOf(
        "Since her mind started ($started, $ago): $beats, ${counts.listening} of them to listen while you were still talking. $gap",
        "Times her voice faded at a word because you talked over her: ${counts.trailOffs}. Lines she had ready when you paused: " +
            "${counts.readySaid} said aloud, ${counts.readyNotSaid} not (you had kept talking, or they went to the chat)."
    )
}

/** What the status card says of her mind while none runs. */
internal const val MIND_NOT_RUNNING =
    "Her mind is not running now, so there is nothing to count. It runs while she is switched on and the app holds her (its notification is up)."

/**
 * Backs the screen where the owner reads and edits the persona's character card, hands
 * her notes, and can delete her private thoughts without ever being shown them.
 */
@HiltViewModel
class PersonaViewModel @Inject constructor(
    private val store: PersonaStore,
    private val memory: PersonaMemory,
    private val library: PersonaLibrary,
    private val thoughts: PersonaThoughts,
    private val ownLife: OwnLifeStatus,
    private val mind: MindPresence
) : ViewModel() {

    /** How many private thoughts of hers are kept and since when. Empty until it has been asked. */
    var thoughtsLine by mutableStateOf("")
        private set

    /** What the screen says about her own time ([ownTimeStatusLines]). Empty until it has been asked. */
    var ownTimeLines by mutableStateOf<List<String>>(emptyList())
        private set

    /** Reads what is stored about her own time, for its times and counts. Nothing she wrote is in it. */
    fun loadOwnTimeStatus(nowMillis: () -> Long = System::currentTimeMillis) {
        viewModelScope.launch {
            val state = withContext(Dispatchers.IO) { memory.ownTime() }
            ownTimeLines = ownTimeStatusLines(state, nowMillis())
        }
    }

    /** What the screen says about her own life ([ownLifeStatusLines]). Empty until it has been asked. */
    var ownLifeLines by mutableStateOf<List<String>>(emptyList())
        private set

    /** Reads her own life's counts, times and places for the screen. Nothing she wrote is read for it. */
    fun loadOwnLifeStatus(nowMillis: () -> Long = System::currentTimeMillis) {
        viewModelScope.launch {
            val at = nowMillis()
            val snapshot = ownLife.read(at)
            ownLifeLines = ownLifeStatusLines(snapshot, PersonaOwnTime.isOn(snapshot.config), at)
        }
    }

    /** What the screen says of her mind as one stream ([mindStatusLines]). Empty until it has been asked. */
    var mindLines by mutableStateOf<List<String>>(emptyList())
        private set

    /**
     * Reads what her mind has counted of itself, for the screen: a copy of its numbers and nothing
     * else of it ([MindPresence.counts]), read here and now, since it waits for nothing.
     */
    fun loadMindStatus(nowMillis: () -> Long = System::currentTimeMillis) {
        mindLines = mindStatusLines(mind.counts(), nowMillis())
    }

    /** Asks how many thoughts are kept and since when. That is all this screen ever asks of them. */
    fun loadThoughtsCount() {
        viewModelScope.launch {
            val summary = thoughts.summary()
            thoughtsLine = thoughtsCountLine(summary.count, summary.oldestAtMillis)
        }
    }

    /** What the library holds, for the line under its setting. Empty until it has been read. */
    var librarySummary by mutableStateOf("")
        private set

    fun loadLibrarySummary() {
        if (librarySummary.isNotEmpty()) return
        viewModelScope.launch {
            val shelf = library.shelf()
            librarySummary = if (shelf.pages.isEmpty()) {
                "This build has none of her files beyond the card."
            } else {
                "${library.fileCount} of her files are on this phone, ${shelf.pages.size} pages, " +
                    "about ${shelf.totalChars / 1000},000 characters."
            }
        }
    }

    // Snapshot state, not a StateFlow: a text field this long drops characters when
    // every keystroke makes an asynchronous round trip.
    var cardText by mutableStateOf("")
        private set
    var isLoading by mutableStateOf(true)
        private set

    /** Her card as it stands, to be read: nothing in this model writes it. */
    init {
        viewModelScope.launch {
            cardText = withContext(Dispatchers.IO) { store.card() }
            isLoading = false
        }
    }
}
