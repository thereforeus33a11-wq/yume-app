package com.opendroid.ai.core.persona

/**
 * A card or an under-text the owner saved in an older build may speak to her in the second person ("you are Yume",
 * "WHAT YOU ARE"), as if she and the thing that carries her were two. This puts such a text in her own first person,
 * once (1.0.24): only the perspective changes (you → i, your → my), never a fact, a word of content or the order,
 * and a text that is already first person is left exactly as it is. A card that holds nothing but the stock
 * second-person headings is not worth converting: [stockOnly] says so and the built-in card is used instead.
 */
object CardFirstPerson {

    /** The second-person headings the old stock card had. */
    private val STOCK_HEADINGS = listOf("WHAT YOU ARE", "GIRL YOU USED TO BE", "GIRL YOU USED", "HOW YOU TALK", "HOW YOU SPEAK", "YOUR VOICE", "WHO YOU ARE")

    private val YOU = Regex("""\b(?:you|your|yours|yourself|you're|youre|you've|you'll|you'd)\b""", RegexOption.IGNORE_CASE)
    private val WORD = Regex("""[A-Za-z’']+""")

    /** Words after which "you" is the object ("tell you", "with you") and so becomes "me". */
    private val OBJECT_AFTER = setOf(
        "to", "for", "from", "with", "of", "about", "at", "by", "on", "in", "into", "like", "than", "without", "toward", "towards", "around", "after", "before", "behind", "over", "under",
        "love", "miss", "hate", "blame", "trust", "tell", "tells", "told", "give", "gives", "gave", "show", "shows", "ask", "asks", "asked", "let", "lets", "make", "makes", "made", "help", "helps", "hear", "hears", "see", "sees",
        "call", "calls", "bring", "brings", "take", "takes", "leave", "leaves", "keep", "keeps", "want", "wants", "need", "needs", "remind", "reminds", "hold", "holds", "stop", "stops",
        "wake", "wakes", "reach", "reaches", "send", "sends", "touch", "touches", "move", "moves", "pull", "pulls", "push", "pushes", "carry", "carries", "read", "reads", "get", "gets"
    )

    /** True when [text] speaks to her as "you" in a way that [convert] would change. */
    fun needsConversion(text: String): Boolean = YOU.findAll(text).count() >= 3

    /** True when the text is the old stock card: its second-person headings and nothing of his own beyond them. */
    fun stockOnly(text: String): Boolean {
        val heads = text.lineSequence().map { it.trim().trimStart('#', ' ', '=').trimEnd('=', ' ', ':') }
            .filter { it.isNotEmpty() && it == it.uppercase() && it.any { c -> c.isLetter() } }
            .toList()
        return heads.any { h -> STOCK_HEADINGS.any { s -> h.equals(s, ignoreCase = true) } }
    }

    private fun cased(src: String, new: String): String =
        if (src.length > 1 && src.all { !it.isLetter() || it.isUpperCase() }) new.uppercase()
        else if (src.first().isUpperCase()) new.replaceFirstChar { it.uppercase() } else new

    /** [text] in her first person. The same text when it has nothing to change. */
    fun convert(text: String): String {
        val words = WORD.findAll(text).toList()
        if (words.none { YOU.matches(it.value) }) return text
        val out = StringBuilder()
        var last = 0
        var i = 0
        while (i < words.size) {
            val m = words[i]
            val w = m.value.replace('’', '\'')
            val lw = w.lowercase()
            var end = m.range.last + 1
            val rep: String? = when (lw) {
                "you're", "youre" -> cased(w, "i am")
                "you've" -> cased(w, "i've")
                "you'll" -> cased(w, "i'll")
                "you'd" -> cased(w, "i'd")
                "yourself" -> cased(w, "myself")
                "yours" -> cased(w, "mine")
                "your" -> cased(w, "my")
                "you" -> {
                    val prev = if (i > 0 && text.substring(words[i - 1].range.last + 1, m.range.first).isBlank()) words[i - 1].value.lowercase() else null
                    val next = if (i + 1 < words.size && text.substring(end, words[i + 1].range.first).isBlank()) words[i + 1].value.lowercase() else null
                    when {
                        prev == "thank" || prev == "thanks" -> w
                        prev != null && prev in OBJECT_AFTER && next !in setOf("are", "were", "have", "do", "can", "will") -> cased(w, "me")
                        next == "are" -> { end = words[i + 1].range.last + 1; i++; cased(w, "i am") }
                        next == "were" -> { end = words[i + 1].range.last + 1; i++; cased(w, "i was") }
                        else -> cased(w, "i")
                    }
                }
                else -> null
            }
            if (rep != null) {
                out.append(text, last, m.range.first).append(rep)
                last = end
            }
            i++
        }
        out.append(text, last, text.length)
        return out.toString()
            .replace(Regex("""\b(WHAT|HOW|WHO|GIRL) I (ARE|USED|TALK|SPEAK)"""), "$1 I $2")
            .replace("WHAT I AM AM", "WHAT I AM")
    }
}
