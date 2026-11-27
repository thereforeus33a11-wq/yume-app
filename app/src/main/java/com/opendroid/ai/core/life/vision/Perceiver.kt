package com.opendroid.ai.core.life.vision

import com.opendroid.ai.core.life.phone.Box
import com.opendroid.ai.core.life.phone.PhoneTime
import com.opendroid.ai.core.life.phone.Screen
import com.opendroid.ai.core.life.phone.ScreenNode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One capture of his screen's window, held in memory only while it is the latest. */
interface Shot : AutoCloseable {
    val glance: Glance

    /** The picture of [region] (null: all of it) as a JPEG, its long side at most [maxLongSide] pixels; null when it cannot be made. */
    fun jpeg(region: Box?, maxLongSide: Int, quality: Int): ByteArray?
}

/** Reads the words off the picture of a screen, on the phone, where its node tree says too little (OCR). */
interface PixelReader {
    suspend fun read(shot: Shot): List<ScreenNode>
}

/** What a try at a capture came to. */
sealed class Capture {
    class Got(val shot: Shot) : Capture()

    /** The window is protected (or came back black): nothing of it is seen. */
    data object Hidden : Capture()

    /** No picture now, and why; [soon]: Android asked her to wait a moment, which is no fault. */
    data class None(val why: String, val soon: Boolean = false) : Capture()
}

/**
 * Her continuous sight (1.0.20). While an outing runs it looks at his screen on its own, a few times a second at most
 * (Android allows about one capture a second, and the gap is longer while nothing moves), keeps her
 * [VisualState] up to date, and holds the latest picture in memory so that a detail of it can be looked at when her
 * attention needs it. Her step reads the latest percept instead of waiting for a look of its own, and so what
 * changed while her model was thinking is known when it answers.
 *
 * It is a loop on a coroutine scope, with the capture, the node tree and the pause given in, so that it runs the same
 * under test. It stops when closed; every picture it holds is closed (and so zeroed) when the next replaces it.
 */
class Perceiver(
    private val shoot: suspend () -> Capture,
    private val read: suspend () -> Screen?,
    private val scope: CoroutineScope,
    private val clock: () -> Long,
    goal: Set<String> = emptySet(),
    private val pixels: PixelReader? = null,
    private val pause: suspend (Long) -> Unit = { delay(it) }
) : AutoCloseable {

    private val state = VisualState(goal)
    private val lock = Mutex()
    private var job: Job? = null
    private var shot: Shot? = null
    private var shotAt = 0L
    private var pixelNodes: List<ScreenNode> = emptyList()
    private var pixelShot: Shot? = null
    private var busy: Shot? = null
    @Volatile private var closed = false
    @Volatile private var percept: Percept? = null
    @Volatile private var hiddenAt = 0L
    @Volatile private var noneWhy: String? = null
    private var errors = 0

    /** How many looks it has taken. */
    @Volatile var looks = 0
        private set

    fun start() {
        if (job != null || closed) return
        job = scope.launch {
            while (isActive && !closed) {
                try {
                    tick()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    errors++
                }
                waitGap(gap())
            }
        }
    }

    @Volatile private var poked = false
    @Volatile private var lastTickAt = 0L

    /** The screen says something changed (an accessibility event): the next look comes sooner, but not within [MIN_GAP] of the last. */
    fun poke() {
        poked = true
    }

    /** Waits [gap] in slices, ending early when the screen is said to have changed and [MIN_GAP] has passed. */
    private suspend fun waitGap(gap: Long) {
        var left = gap
        while (left > 0 && !closed) {
            if (poked && clock() - lastTickAt >= MIN_GAP) break
            val slice = minOf(SLICE, left)
            pause(slice)
            left -= slice
        }
        poked = false
    }

    /** The milliseconds to the next look: shorter while the screen moves, longer while it is still, longer again after failures. */
    internal fun gap(): Long {
        if (errors > 0) return minOf(MAX_GAP, BASE_GAP shl minOf(errors, 3))
        val kind = percept?.change?.kind
        return when {
            kind == Change.Kind.SCROLLED || kind == Change.Kind.ANIMATING || kind == Change.Kind.CHANGED || kind == Change.Kind.CUT -> BUSY_GAP
            kind == Change.Kind.STILL && stillLooks >= 5 -> STILL_GAP
            else -> BASE_GAP
        }
    }

    private var stillLooks = 0

    /** One look: capture, node tree, percept. */
    suspend fun tick() {
        lock.withLock {
            if (closed) return
            when (val got = shoot()) {
                is Capture.Got -> {
                    errors = 0
                    hiddenAt = 0L
                    noneWhy = null
                    val screen = read()
                    val next = state.take(got.shot.glance, screen)
                    if (next.change.kind == Change.Kind.STILL) stillLooks++ else stillLooks = 0
                    shot?.let { old -> if (old !== pixelShot && old !== busy) old.close() }
                    shot = got.shot
                    shotAt = clock()
                    percept = next
                    looks++
                    lastTickAt = clock()
                }
                Capture.Hidden -> {
                    errors = 0
                    hiddenAt = clock()
                    percept = null
                    shot?.close()
                    shot = null
                }
                is Capture.None -> {
                    if (!got.soon) errors++
                    noneWhy = got.why
                }
            }
        }
    }

    /** The latest percept, or null before the first look or while the window is protected. */
    fun latest(): Percept? = percept

    /** The percept now: the latest one if it is no older than [maxAgeMillis], else a look is taken first. */
    suspend fun now(maxAgeMillis: Long = FRESH): Percept? {
        val p = percept
        if (p != null && clock() - p.atMillis <= maxAgeMillis) return p
        try {
            tick()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            errors++
        }
        return percept
    }

    /** Her eyes go to [x], [y] (where she tapped, where something opened). */
    fun attend(x: Float, y: Float, why: String) {
        state.attend(x, y, why)
    }

    /** What she was just looking at, oldest first. */
    fun moments(): List<Moment> = state.moments

    /** Her sight in words for a step, or an empty text before any look. [lastStepAt]: when her last step looked. */
    fun text(lastStepAt: Long): String {
        val p = percept ?: return ""
        return SightText.lines(p, state.moments, lastStepAt, clock())
    }

    /** Whether the window is one the app protects: nothing of it can be looked at. */
    fun hidden(): Boolean = hiddenAt > 0L

    /** The picture of [region] of the latest look as a [PhoneTime.Frame] (a JPEG of at most 1024 pixels), for the describer or her own model. */
    fun frame(region: Box? = null): PhoneTime.Frame {
        if (hidden()) return PhoneTime.Frame.Hidden
        val s = shot ?: return PhoneTime.Frame.None(noneWhy ?: "no picture of his screen has been taken yet")
        val bytes = s.jpeg(region, FRAME_LONG_SIDE, FRAME_QUALITY) ?: return PhoneTime.Frame.None("the picture could not be made")
        return PhoneTime.Frame.Taken(bytes)
    }

    /**
     * What the picture says where the node tree says too little: its text, read on the phone, as nodes at the places
     * they are. Once per look; empty where there is no reader, no picture or a protected window.
     */
    suspend fun pixelNodes(): List<ScreenNode> {
        val reader = pixels ?: return emptyList()
        val s = lock.withLock {
            val current = shot ?: return emptyList()
            if (current === pixelShot) return pixelNodes
            busy = current
            current
        }
        val read = try {
            reader.read(s)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
        lock.withLock {
            busy = null
            if (s !== shot) {
                // A newer look replaced it while it was being read: it was kept open for the reading and is closed now.
                if (s !== pixelShot) s.close()
            } else {
                val old = pixelShot
                pixelShot = s
                pixelNodes = read
                if (old != null && old !== s && old !== shot) old.close()
            }
        }
        return read
    }

    override fun close() {
        closed = true
        job?.cancel()
        // The pictures are closed where the loop is no longer inside a look.
        val s = shot
        val p = pixelShot
        shot = null
        pixelShot = null
        pixelNodes = emptyList()
        try { s?.close() } catch (e: Exception) { /* nothing held */ }
        if (p !== s) try { p?.close() } catch (e: Exception) { /* nothing held */ }
        percept = null
    }

    companion object {
        const val BASE_GAP = 1_000L
        const val MIN_GAP = 450L
        const val SLICE = 100L
        const val BUSY_GAP = 700L
        const val STILL_GAP = 1_600L
        const val MAX_GAP = 4_000L
        const val FRESH = 1_500L
        const val FRAME_LONG_SIDE = 1_024
        const val FRAME_QUALITY = 70
    }
}
