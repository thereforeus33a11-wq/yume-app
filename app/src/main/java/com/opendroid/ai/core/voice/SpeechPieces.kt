package com.opendroid.ai.core.voice

/**
 * Cuts a long line into pieces the phone's own voice will take.
 *
 * Android's speech engine refuses a text longer than its limit outright: nothing is
 * heard, and the line would be over without a word of it having been said. A long reply
 * is therefore handed over in pieces, one behind the other. A piece ends where a
 * sentence ends when one ends in reach, else between two words, and only a single word
 * longer than a whole piece is cut inside.
 */
internal object SpeechPieces {

    /** The end of a sentence with the space behind it, or a line break. */
    private val SENTENCE_END = Regex("""[.!?…]+["'”’)\]]*\s|\n""")

    /** [text] in pieces of at most [maxChars] characters, in order, none of them empty. */
    fun split(text: String, maxChars: Int): List<String> {
        require(maxChars > 0) { "A piece needs room for at least one character." }
        val pieces = ArrayList<String>()
        var rest = text.trim()
        while (rest.length > maxChars) {
            val cut = cutPoint(rest, maxChars)
            pieces += rest.substring(0, cut).trim()
            rest = rest.substring(cut).trim()
        }
        pieces += rest
        return pieces.filter { it.isNotEmpty() }
    }

    /** How many characters of [text] make the next piece: always at least one and at most [maxChars]. */
    private fun cutPoint(text: String, maxChars: Int): Int {
        val window = text.substring(0, maxChars)
        SENTENCE_END.findAll(window).lastOrNull()?.let { return it.range.last + 1 }
        val space = window.indexOfLast(Char::isWhitespace)
        if (space > 0) return space
        // One unbroken run of characters. A pair that makes up one character stays together.
        return if (maxChars > 1 && Character.isHighSurrogate(window.last())) maxChars - 1 else maxChars
    }

    /**
     * Hands [pieces] to the engine through [speak], the first in place of whatever the
     * engine held and the others queued behind it, each under its id from [ids]. False
     * as soon as the engine refuses one: the line was then not said to its end.
     */
    fun queue(pieces: List<String>, ids: List<String>, speak: (text: String, flush: Boolean, id: String) -> Boolean): Boolean {
        for ((index, piece) in pieces.withIndex()) {
            if (!speak(piece, index == 0, ids[index])) return false
        }
        return true
    }

    /**
     * The utterance ids for the pieces of one line. The last piece carries [lineId], so
     * the line has ended when the engine reports that id; the ones before it get ids of
     * their own that no other line can have.
     */
    fun ids(lineId: String, pieces: Int): List<String> =
        List(pieces) { index -> if (index == pieces - 1) lineId else "$lineId$PIECE_MARK$index" }

    private const val PIECE_MARK = "#piece-"
}
