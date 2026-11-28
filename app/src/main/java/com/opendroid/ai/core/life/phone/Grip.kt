package com.opendroid.ai.core.life.phone

/** Which of her hands holds the phone. */
enum class Hand {
    LEFT, RIGHT;

    val other: Hand get() = if (this == LEFT) RIGHT else LEFT
}

/**
 * How she holds the phone, as a body does. She can use either hand and she has one she
 * leans on: her dominant hand ([DOMINANT], the one her files give the phone to: the left,
 * kisaragi-body). Its thumb is the primary one ([MotorModel] pivots from it). She changes
 * hands when the dominant one is busy (a can, a cigarette, a bag), when it is tired, or when
 * a wide open screen has a target on the other side that the other thumb takes
 * ([forTarget]); the fold of the phone changes how she holds it ([folded]: the small cover
 * screen is held in the dominant hand; open, the second hand supports it).
 */
object Grip {
    /** The hand she leans on, from her files. */
    val DOMINANT = Hand.LEFT

    /** The hand that holds the phone now. */
    @Volatile var hand: Hand = DOMINANT

    /** The phone is shut and she is on the small cover screen (null: not known, or not a folding phone). */
    @Volatile var folded: Boolean? = null

    /** Her dominant hand is holding something else. */
    @Volatile var dominantBusy: Boolean = false

    /** Tiredness at or above which she swaps hands to rest the dominant one. */
    const val TIRED_SWAP = 0.7

    /** The hand she takes the phone in, given how she is. */
    fun choose(dominant: Hand = DOMINANT, dominantBusy: Boolean, fatigue: Double): Hand =
        if (dominantBusy || fatigue >= TIRED_SWAP) dominant.other else dominant

    /** Settles [hand] from how she is now. */
    fun settle(fatigue: Double) {
        hand = choose(DOMINANT, dominantBusy, fatigue)
    }

    /** Whether she holds the phone with a second hand: open, the larger screen is supported by it. */
    fun twoHanded(folded: Boolean? = this.folded): Boolean = folded == false

    /**
     * The hand whose thumb takes a touch at horizontal [fraction] of the screen (0 left, 1
     * right): the holding hand's, except on a two-handed hold where the far half is the other
     * thumb's.
     */
    fun forTarget(fraction: Double, holding: Hand = hand, twoHanded: Boolean = twoHanded()): Hand {
        if (!twoHanded) return holding
        val onRight = fraction >= 0.5
        return if (onRight) Hand.RIGHT else Hand.LEFT
    }

    /** What she says of her hold, in the first person. */
    fun line(hand: Hand = this.hand): String =
        "i hold the phone low in my ${hand.name.lowercase()} hand, my thumb pivots at the bottom ${hand.name.lowercase()}"
}
