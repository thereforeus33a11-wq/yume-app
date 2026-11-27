package com.opendroid.ai.core.persona

/**
 * Her own voice, said again where it is not lost (1.0.19). Her card puts how she types, her grammar, her Japanese, who gets which
 * language, what never comes out of her mouth, and the last look before she sends, near the top of a very long
 * prompt, followed by thousands of characters of facts about the phone, her notes and her stream. A long prompt is read
 * best at its start and at its end, so the middle, and a voice put early, slips: a model drifts back to its own
 * plain, helpful register. This returns those sections of her card, word for word as they stand, to be put again at
 * the very end of her prompt, nearest to what she is about to write.
 *
 * Nothing is invented, shortened or reworded: the sections are cut from the card by their own headings, and a card that
 * has none of them gives nothing. The card itself is untouched. Pure.
 */
object PersonaVoice {

    const val HEADING = "=== YOUR VOICE, AGAIN (your own page's words, repeated here because this is the part that slips when a lot is going on) ==="

    /** A section of the card belongs to her voice when its heading holds one of these. */
    private val VOICE_HEADINGS = listOf("GO WRONG", "TYPE", "GRAMMAR", "JAPANESE", "LANGUAGE", "MOUTH", "SAME TWICE", "LAST LOOK", "TEXTURE", "VOICE")

    /** The most characters the repeat takes; sections past it are left out whole, never cut. */
    const val MAX_CHARS = 12_000

    /** The card's sections, each its heading and body, in the card's order. A heading is a line of capitals alone on it after a blank line. */
    fun sections(card: String): List<Pair<String, String>> {
        val lines = card.lines()
        val out = ArrayList<Pair<String, String>>()
        var heading: String? = null
        val body = StringBuilder()
        fun close() {
            heading?.let { out += it to body.toString().trim() }
            body.setLength(0)
        }
        lines.forEachIndexed { i, line ->
            val t = line.trim()
            val isHeading = t.length in 4..60 && t.none { it.isLowerCase() } && t.count { it.isLetter() } >= 4 && (i == 0 || lines[i - 1].isBlank())
            if (isHeading) {
                close()
                heading = t
            } else if (heading != null) {
                body.append(line).append('\n')
            }
        }
        close()
        return out
    }

    /** The voice sections of [card] as they stand, under [HEADING], with {{owner}} filled as the card is; empty when it has none. */
    fun reminder(card: String, ownerName: String): String {
        val chosen = sections(card).filter { (h, b) -> b.isNotBlank() && VOICE_HEADINGS.any { it in h } }
        if (chosen.isEmpty()) return ""
        val text = StringBuilder(HEADING).append('\n')
        for ((h, b) in chosen) {
            val piece = h + "\n" + b + "\n\n"
            if (text.length + piece.length > MAX_CHARS) break
            text.append(piece)
        }
        return PersonaPrompts.fillOwner(text.toString().trimEnd(), ownerName)
    }
}
