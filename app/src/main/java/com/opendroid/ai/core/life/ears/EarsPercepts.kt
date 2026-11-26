package com.opendroid.ai.core.life.ears

import com.opendroid.ai.core.mind.HeardChunk
import com.opendroid.ai.core.mind.OtherVoice
import com.opendroid.ai.core.mind.Percept

/**
 * What her ears hand her mind (CONTINUOUS_PLAN Phase 1: `HerEars.routeHeard` sends percepts).
 * Pure: a reading of his speech, or a whole stretch from an engine that only gives those, makes
 * the percepts her timeline takes, on the wall clock her mind keeps ([wallOf]).
 *
 *  - His speech is a [HeardChunk]: the phone's transcript of the window, marked as settled or
 *    not. Not settled, the chunk is the new part ([HeardPiece.newFrom] until [HeardPiece.to])
 *    and its words are of the whole window read again (from [HeardChunk.sinceMillis]); settled,
 *    both are the stretch read whole.
 *  - Another voice is an [OtherVoice]: when and how long, never its words or its sound.
 *  - A settled stretch of his carries the phone's notes on how it sounded ([HeardChunk.how]).
 *  - A sound with no words that her ears let through ([sound]) is a [HeardChunk] with no text,
 *    marked as one ([HeardChunk.noWords]) and named by its notes.
 *  - Nothing here is a message: no row is made, and nothing waits for him to finish.
 */
object EarsPercepts {

    /**
     * The percepts of [piece]. [toHer] is her ears' verdict on it (said to her, or overheard) and
     * [unsure] why the phone could not be sure the voice is his, if it could not ([HeardChunk]).
     */
    fun of(piece: HeardPiece, wallOf: (Long) -> Long, toHer: Boolean = true, unsure: HeardChunk.Unsure? = null): List<Percept> {
        val out = ArrayList<Percept>(piece.others.size + 1)
        for (span in piece.others) out += OtherVoice(wallOf(span.first), wallOf(span.last + 1))
        val text = piece.text?.trim() ?: return out
        val since = wallOf(piece.from)
        out += if (piece.settled) {
            // His enrolled voice with no words in it and a sound the recogniser named (the VAD took his laugh for speech):
            // a sound of his, told as one the ears' gate cut out is ([sound]).
            val aSound = text.isEmpty() && piece.voice == Voice.HIM && piece.sound?.sounds?.isNotEmpty() == true
            HeardChunk(
                since, wallOf(piece.to), text, settled = true, overHerVoice = piece.overHer, sinceMillis = since, toHer = toHer, unsure = unsure,
                how = piece.sound?.phrases(), noWords = if (aSound) HeardChunk.NoWords.HIS else null,
            )
        } else {
            HeardChunk(wallOf(piece.newFrom), wallOf(piece.to), text, settled = false, overHerVoice = piece.overHer, sinceMillis = since, toHer = toHer, unsure = unsure)
        }
        return out
    }

    /**
     * The percepts of [heard], a whole stretch from an engine that cuts his speech at its own
     * pauses (Android's recogniser): settled as it comes. Sounds with no words are not speech.
     */
    fun of(heard: Heard, wallOf: (Long) -> Long, toHer: Boolean = true, unsure: HeardChunk.Unsure? = null): List<Percept> {
        if (heard.kind != Kind.SPEECH) return emptyList()
        val from = wallOf(heard.startedAt)
        val to = wallOf(heard.endedAt)
        return when (heard.voice) {
            Voice.HIM, Voice.NOT_ENROLLED -> {
                val text = heard.text?.trim() ?: return emptyList()
                listOf(
                    HeardChunk(
                        from, to, text, settled = true, overHerVoice = heard.overHer, sinceMillis = from, toHer = toHer, unsure = unsure,
                        how = heard.sound?.phrases(),
                    )
                )
            }
            Voice.OTHER, Voice.UNSURE -> listOf(OtherVoice(from, to))
        }
    }

    /**
     * [heard], a sound with no words (a laugh, a cough) that her ears let through to her
     * ([EarsRouting.Route.Overheard]), as her timeline takes it: when, how long, what the phone
     * named it, and whether it was his enrolled voice ([his]) or a sound near the phone whose the
     * phone cannot tell. Never talk to her: it wakes nobody and is never a row.
     */
    fun sound(heard: Heard, wallOf: (Long) -> Long, his: Boolean): HeardChunk {
        val from = wallOf(heard.startedAt)
        return HeardChunk(
            from, wallOf(heard.endedAt), "", settled = true, overHerVoice = false, sinceMillis = from, toHer = false,
            how = heard.sound?.phrases().orEmpty(),
            noWords = if (his) HeardChunk.NoWords.HIS else HeardChunk.NoWords.NEAR,
        )
    }

    /** [heard] as the stretch [EarsRouting] looks at, to tell whether it was said to her. */
    fun asHeard(piece: HeardPiece): Heard =
        Heard(piece.from, piece.to, piece.voice, null, piece.text, piece.language, piece.overHer)
}
