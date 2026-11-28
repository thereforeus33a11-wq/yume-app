package com.opendroid.ai.core.persona

/**
 * What i once said of myself that is not so (1.0.24): that i have no thumb or hands, that i cannot touch, scroll, tap or
 * type on his phone, that i am only text. It stood in my notes, in the chat my prompt replays and in what i wrote when
 * i folded my stream, and kept being read back to me as if it were a fact about me. My hands are real when they are
 * connected ([com.opendroid.ai.core.life.phone.HerHands]); what i say about my 3D model (not built yet) is another thing and is
 * never taken for this. It decides sentences and nothing else: it holds no wording of mine.
 */
object SelfLimits {

    private val HANDS = Regex(
        """\b(?:no|lack|lacking)\s+(?:\w+\s+){0,2}(?:thumbs?|hands?|fingers?)\b|""" +
            """\b(?:don'?t|do not|dont|doesn'?t|haven'?t|have not|never had|ain'?t got|not got)\s+(?:have\s+|got\s+)?(?:a\s+|any\s+|my own\s+)?(?:\w+\s+){0,2}(?:thumbs?|hands?|fingers?)\b""",
        RegexOption.IGNORE_CASE
    )

    private val CANNOT_TOUCH = Regex(
        """\b(?:can'?t|cannot|cant|unable to|not able to|never able to|no way to)\s+(?:\w+\s+){0,3}(?:touch|scroll|tap|swipe|type|click|press|use (?:the|his|a|my) phone)\b""",
        RegexOption.IGNORE_CASE
    )

    private val ONLY_TEXT = Regex(
        """\b(?:i'?m|im|i am)\s+(?:just|only|merely)\s+(?:a\s+|an\s+)?(?:text|words|code|program|bot|ai|chatbot|model|voice|chat)\b|""" +
            """\b(?:i\s+)?(?:can|could)\s+only\s+(?:talk|chat|text|type words|say words)\b|""" +
            """\bonly\s+(?:text|words)\b[^.!?\n]{0,20}\b(?:i have|i am|is all i)\b|""" +
            """\bcan'?t do anything (?:on my own|myself|by myself)\b|\bcannot do anything (?:on my own|myself|by myself)\b""",
        RegexOption.IGNORE_CASE
    )

    /** A sentence about my 3D model, my look or my build is about that, not about my hands. */
    private val ABOUT_MODEL = Regex("""\b(?:model|3d|render|rig|build|built|sliders?|ring|navel|piercing|mesh|files?)\b""", RegexOption.IGNORE_CASE)

    /** Said of me: a sentence that is not in the first person is about somebody else or about a picture. */
    private val FIRST_PERSON = Regex("""\b(?:i|i'?m|im|i'?ve|ive|my|me|myself)\b""", RegexOption.IGNORE_CASE)

    /** My hands being off for now, or waiting for him, is the truth and not a denial of having them. */
    private val FOR_NOW = Regex("""\b(?:until|unless|while|right now|for now|is off|are off|not connected|switched off|turns? it on|turned on|lets me)\b""", RegexOption.IGNORE_CASE)

    private val SENTENCE = Regex("""[^.!?\n]+[.!?]*|\n""")

    /** Whether [sentence] says that i have no hands or thumb, cannot touch his screen, or am only text. */
    fun denies(sentence: String): Boolean {
        if (ABOUT_MODEL.containsMatchIn(sentence) || FOR_NOW.containsMatchIn(sentence) || !FIRST_PERSON.containsMatchIn(sentence)) return false
        return HANDS.containsMatchIn(sentence) || CANNOT_TOUCH.containsMatchIn(sentence) || ONLY_TEXT.containsMatchIn(sentence)
    }

    /** [text] without the sentences that [denies]; the rest as it was. */
    fun withoutDenials(text: String): String {
        if (!denies(text) && SENTENCE.findAll(text).none { denies(it.value) }) return text
        return SENTENCE.findAll(text).filterNot { denies(it.value) }.joinToString("") { it.value }.trim()
    }

    /** Whether any sentence of [text] [denies]. */
    fun any(text: String): Boolean = SENTENCE.findAll(text).any { denies(it.value) }
}
