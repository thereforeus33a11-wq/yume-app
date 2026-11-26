package com.opendroid.ai.core.life.ears

import kotlin.math.sqrt

/**
 * His voice, as the speaker model hears it: the mean of the embeddings of the sentences he
 * read, made unit length, and the model it was made with (an embedding from another model
 * means nothing against it). Stored only sealed with the Keystore ([VoicePrintStore]).
 */
class VoicePrint(
    val modelId: String,
    val vector: FloatArray,
    /** How many takes it was made of. */
    val takes: Int,
    /** The cosine at and above which a voice is his. */
    val threshold: Float = DEFAULT_THRESHOLD,
    /** How he usually sounds (level, pitch, pace), first from his takes, then as the ears learn it; null when not known. */
    val usual: SoundUsual? = null,
) {
    /** The same print with [usual] as how he usually sounds. */
    fun withUsual(usual: SoundUsual?): VoicePrint = VoicePrint(modelId, vector, takes, threshold, usual)

    /** Whose [embedding] is, and how close it came. */
    fun judge(embedding: FloatArray): Pair<Voice, Float> {
        val s = VoiceMath.cosine(vector, embedding)
        return (if (s >= threshold) Voice.HIM else Voice.OTHER) to s
    }

    override fun toString(): String = "VoicePrint($modelId, ${vector.size} dims, $takes takes)"

    companion object {
        /**
         * Where his voice ends and another begins, for TitaNet-small. Measured on recorded
         * English speech run through this app's pipeline, against a print made of three
         * 5.5 s takes: the same speaker in another recording (narrowband, so a harder case
         * than his own phone) scored 0.66 whole and 0.46 to 0.53 in 1.2 s pieces; ten other
         * voices (her own voice among them) scored at most 0.24 whole and 0.28 in pieces of
         * 0.8 s and up. Acted feelings are harder: on RAVDESS (eight actors, one sentence, one
         * studio, each "enrolled" on four short neutral clips) strong anger or joy often fell
         * under 0.4 against the actor's own print, and voices of the same sex scored up to 0.69
         * against another's, so no lower bar is used for a raised voice. It is to be tuned on
         * the phone (OWN_LIFE_PLAN phase 3, D8).
         */
        const val DEFAULT_THRESHOLD = 0.4f
    }
}

/** The arithmetic of voiceprints. */
object VoiceMath {
    fun norm(v: FloatArray): Float {
        var s = 0.0
        for (x in v) s += x.toDouble() * x
        return sqrt(s).toFloat()
    }

    /** [v] made unit length; a zero vector stays zero. */
    fun unit(v: FloatArray): FloatArray {
        val n = norm(v)
        return if (n == 0f) v.copyOf() else FloatArray(v.size) { v[it] / n }
    }

    /** The cosine of the angle between [a] and [b]: 1 the same direction, 0 unrelated. */
    fun cosine(a: FloatArray, b: FloatArray): Float {
        require(a.size == b.size) { "embeddings of different sizes" }
        val na = norm(a)
        val nb = norm(b)
        if (na == 0f || nb == 0f) return 0f
        var dot = 0.0
        for (i in a.indices) dot += a[i].toDouble() * b[i]
        return (dot / (na * nb)).toFloat()
    }

    /** The mean direction of [vs]: each made unit length, averaged, and made unit length again. */
    fun meanDirection(vs: List<FloatArray>): FloatArray {
        require(vs.isNotEmpty())
        val sum = FloatArray(vs[0].size)
        for (v in vs) {
            val u = unit(v)
            for (i in sum.indices) sum[i] += u[i]
        }
        return unit(sum)
    }
}

/**
 * Enrolling his voice: he reads [sentences] ([SENTENCES]) aloud, one at a time (about 20 s in all), and
 * each take is checked before it counts:
 *
 *  - at least [MIN_TAKE_MILLIS] of speech was heard;
 *  - the phone's own recogniser heard most of the sentence ([MIN_SENTENCE_SHARE] of its
 *    words), so that it was the sentence, read by someone, and not the room;
 *  - from the second take on, the voice is the same as in the takes before
 *    ([MIN_CONSISTENCY]).
 *
 * After the third, [result] is his [VoicePrint]. Pure: the takes are recorded and turned
 * into embeddings by the engine ([SherpaPipeline.enrolTake]). Nothing of a take is kept but
 * its embedding, and only until the print is made.
 */
class VoiceEnrolment(
    private val modelId: String,
    /** What he reads, in order. */
    val sentences: List<String> = SENTENCES,
) {

    /** What came of one take. */
    sealed class Take {
        /** It counts. [next] is the sentence to read next, or null when all are read. */
        data class Kept(val next: String?) : Take()

        /** It does not count; [why] says what to do, and the same sentence is read again. */
        data class Again(val why: String) : Take()
    }

    private val kept = ArrayList<FloatArray>()
    private val measures = ArrayList<Pair<Acoustics.Measure, Int>>()

    /** Which sentence is to be read now (0-based); [sentences].size when all are read. */
    val step: Int get() = kept.size

    /** The sentence to read now, or null when all are read. */
    val sentence: String? get() = sentences.getOrNull(kept.size)

    /**
     * One take of [sentence]: the embedding of what was heard, how much speech that was, what
     * the recogniser wrote down (null when it wrote nothing), and the phone's measures of it
     * ([measure]), which begin his usual ([SoundUsual]).
     */
    fun take(embedding: FloatArray?, speechMillis: Long, transcript: String?, measure: Acoustics.Measure? = null): Take {
        val wanted = sentence ?: return Take.Kept(null)
        if (embedding == null || speechMillis < MIN_TAKE_MILLIS) return Take.Again(TOO_LITTLE)
        if (sentenceShare(wanted, transcript.orEmpty()) < MIN_SENTENCE_SHARE) return Take.Again(NOT_THE_SENTENCE)
        if (kept.isNotEmpty() && VoiceMath.cosine(VoiceMath.meanDirection(kept), embedding) < MIN_CONSISTENCY) {
            return Take.Again(NOT_THE_SAME_VOICE)
        }
        kept += embedding.copyOf()
        // What he read is counted as the sentence, not as the recogniser wrote it.
        if (measure != null) measures += measure to HearingRules.words(wanted)
        return Take.Kept(sentence)
    }

    /** His voiceprint, once every sentence was read, with how he sounded reading them; null before. */
    fun result(): VoicePrint? =
        if (kept.size < sentences.size) null else VoicePrint(modelId, VoiceMath.meanDirection(kept), kept.size, usual = SoundUsual.fromTakes(measures))

    /** Starts over, and forgets the takes so far. */
    fun restart() {
        for (v in kept) v.fill(0f)
        kept.clear()
        measures.clear()
    }

    companion object {
        /**
         * What he reads: plain English, about 6 s each, with a range of sounds. The last one
         * says her name, as he will when he talks to her.
         */
        val SENTENCES = listOf(
            "The quick brown fox jumps over the lazy dog, and the dog does not seem to mind it at all.",
            "On a cold morning I like a hot cup of coffee before I check my messages and head out the door.",
            "Yume, tell me what you read about today, and what you thought of it while you were reading.",
        )

        /** Less speech than this in a take is too little to know a voice by. */
        const val MIN_TAKE_MILLIS = 2_500L

        /** How much of the sentence the recogniser must have heard. */
        const val MIN_SENTENCE_SHARE = 0.5

        /** How close a take's voice must be to the takes before it. */
        const val MIN_CONSISTENCY = 0.45f

        const val TOO_LITTLE = "The phone heard too little. Read the sentence again, a little closer to the phone."
        const val NOT_THE_SENTENCE = "The phone did not hear the sentence. Read it again, as it is written."
        const val NOT_THE_SAME_VOICE = "That did not sound like the same voice as before. Read it again, with nobody else talking."

        /** How much of [sentence]'s words are in [heard]. */
        fun sentenceShare(sentence: String, heard: String): Double {
            val want = HearingRules.tokens(sentence).toSet()
            if (want.isEmpty()) return 0.0
            val got = HearingRules.tokens(heard).toSet()
            return want.count { it in got }.toDouble() / want.size
        }
    }
}
