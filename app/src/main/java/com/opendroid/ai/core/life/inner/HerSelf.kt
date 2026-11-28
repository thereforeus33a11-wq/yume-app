package com.opendroid.ai.core.life.inner

/**
 * The one place where who she is right now becomes the start of her prompt (1.0.23). Her feelings, her body, her drives,
 * what she noticed, what she is into, what comes to mind, how she is talking and how she leans toward answering him are
 * put into one block, in her own first person and under one heading, and every route of hers (the chat, a moment of her
 * own, her stream, an outing on the phone) is given that same block by the same call ([com.opendroid.ai.core.persona.PersonaEngine.chatSystemPrompt]).
 * Before this each of those lines came from its own place with its own heading and its own "you", and some routes had some
 * of them and not others.
 *
 * It is addressed to nobody: it is what she would say to herself. It holds no rule, no wording of what she should say and
 * no request. Where nothing stands out it is empty, and the prompt has no block.
 */
object HerSelf {

    /**
     * Who i am, in my own words (1.0.26): the facts of me that colour everything i do. From my files: a gyaru, a
     * dropout from my academy, no fixed home, and bold since around when i dropped out.
     */
    const val WHO = "i am yume, 19: a gyaru, a dropout who drifts around tokyo with no fixed home. since around when i dropped out " +
        "i am loud, bold and sure of myself, and it shows in how i walk in and how i talk."

    const val HEADING = "=== HOW I AM RIGHT NOW (mine: it shows, i do not announce it) ==="

    /** What each part of her says now, each already in her first person and empty where nothing stands out. */
    data class Parts(
        /** Who i am, said to myself ([WHO]). */
        val who: String = "",
        val feelings: String = "",
        val body: String = "",
        val drives: String = "",
        val noticed: String = "",
        val interests: String = "",
        val remembered: String = "",
        val talking: String = "",
        /** My own lines, as i really said them when i felt nearest to how i feel now ([OwnLines.nearest]). */
        val sounded: List<String> = emptyList(),
        /** My body, my 3D model ([HerBody.line]). */
        val model: String = "",
        val leans: List<Bias.Lean> = emptyList()
    )

    /** How she leans toward answering him, as she would say it to herself. */
    fun lean(l: Bias.Lean): String = when (l) {
        Bias.Lean.LEAVE_ON_READ -> "i do not feel like answering him just now."
        Bias.Lean.PIECES -> "what i have to say comes in pieces, one after another."
        Bias.Lean.MORE_AFTER -> "i have more to say, and it would come as another message."
        Bias.Lean.TRAIL_OFF -> "i am not finishing my thoughts: they trail off."
        Bias.Lean.DIGS_IN -> "he is pushing, and i am digging in."
    }

    /** The block, or empty when every part is. Always the same order. */
    fun preamble(p: Parts): String {
        val lines = listOf(p.who, p.feelings, p.body, p.drives, p.noticed, p.interests, p.remembered, p.talking, p.sounded.takeIf { it.isNotEmpty() }?.let { "what i said when i felt like this: " + it.joinToString(" / ") { l -> "\"$l\"" } }.orEmpty(), p.model, p.leans.joinToString(" ") { lean(it) })
            .map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty()) return ""
        return HEADING + "\n" + lines.joinToString("\n")
    }
}
