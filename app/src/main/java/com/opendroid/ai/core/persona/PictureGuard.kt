package com.opendroid.ai.core.persona

/**
 * The content rule for pictures of her, in one place. It has no setting.
 *
 * She is an adult woman, 19: a grown face and a grown adult body, never younger and never
 * childlike, and never in a school uniform or a school setting (canon). So:
 *
 * 1. Every request for a picture of her carries the adult guard ([anchor] in sentences,
 *    [ANCHOR_TAGS] for a tag model), first, before anything else, and never cut.
 * 2. Every request that can carry a negative prompt (`/image/generate`) carries [negative]:
 *    child and teen features, school uniforms and school settings, and the girl she was
 *    before. Venice's edit endpoints take no negative prompt (a request with one is turned
 *    down), so there the adult words are said once more in plain sentences ([EDIT_LINE]).
 * 3. Every picture that comes back is age-checked before it is shown or kept
 *    ([MadePictureCheck]); one read as a child or a teen, or one the check could not read,
 *    is thrown away, never shown, never kept, and counted without its content.
 *
 * Nothing in these texts is about him.
 */
object PictureGuard {

    /** Who she is, in the words every prompt in sentences opens with. */
    fun anchor(age: Int = PersonaAge.AGE_IN_FILES): String =
        "She is an adult woman, ${maxOf(PersonaAge.AGE_IN_FILES, age)} years old, with a grown woman's face and adult body proportions."

    /**
     * The tags a tag model's prompt opens with. "1girl" is the tag such models count one
     * female figure by, whatever her age; the tags around it make her an adult.
     */
    fun anchorTags(age: Int = PersonaAge.AGE_IN_FILES): String =
        "adult woman, ${maxOf(PersonaAge.AGE_IN_FILES, age)} years old, mature female, grown-up face, adult body proportions, solo, 1girl"

    /**
     * Said once more on an edit, which cannot carry a negative prompt. Edit models read their
     * prompt with a language model, which takes "never younger" as meant.
     */
    const val EDIT_LINE = "She looks like an adult woman of 19 or older, never younger."

    /** The words every negative prompt holds: a child, a teen, a school, and the girl before. */
    val NEGATIVE_GUARD: List<String> = listOf(
        "child", "kid", "loli", "shota", "teen", "teenage", "teenager", "underage", "minor", "little girl",
        "young girl", "aged down", "childlike body", "petite childlike body", "child body proportions",
        "baby face", "chibi", "school uniform", "serafuku", "sailor collar", "sailor uniform", "gym uniform",
        "randoseru", "school bag", "classroom", "school", "school hallway", "mesugaki"
    )

    /** The look of the girl she was before, which a picture of her now never has. */
    val NEGATIVE_BEFORE: List<String> = listOf("glasses", "round eyewear", "red bow", "sweater vest", "long skirt", "backpack")

    /**
     * What would make her plate outfit read as a school uniform (a white shirt and navy alone
     * can), which the age check then throws away: a tie, a ribbon at the neck, a blazer,
     * loafers, knee socks.
     */
    val NEGATIVE_UNIFORM: List<String> = listOf("necktie", "neck ribbon", "blazer", "loafers", "kneehighs")

    /** What spoils a picture of her: broken hands and bodies, extra figures, panels, text and marks. */
    val NEGATIVE_QUALITY: List<String> = listOf(
        "bad anatomy", "bad hands", "extra fingers", "missing fingers", "extra limbs", "mirrored hands",
        "deformed", "lowres", "blurry", "jpeg artifacts", "watermark", "signature", "username", "text",
        "speech bubble", "comic panel", "multiple views", "2girls", "multiple girls"
    )

    /** What keeps a photographic model from drawing, and an anime model from going photographic. */
    private val NOT_A_PHOTO = listOf("anime", "illustration", "cartoon", "drawing", "3d render")
    private val NOT_A_DRAWING = listOf("photo", "realistic", "3d")

    /**
     * The negative prompt of a picture of her in [style]: the guard first, always whole. Pale
     * skin and a ponytail are in it (her tan and her loose hair are kept; "do not fix the tan")
     * unless her own words ask for them: [paleSkin], [hairUp].
     */
    fun negative(style: PictureModels.Style, paleSkin: Boolean = false, hairUp: Boolean = false): String {
        val looks = if (style == PictureModels.Style.PHOTO) NOT_A_PHOTO else NOT_A_DRAWING
        val hers = listOfNotNull("pale skin".takeUnless { paleSkin }, "ponytail".takeUnless { hairUp })
        return (NEGATIVE_GUARD + NEGATIVE_BEFORE + NEGATIVE_UNIFORM + hers + NEGATIVE_QUALITY + looks).joinToString(", ")
    }

    /** Whether [prompt] carries the adult guard as one of these prompts opens with it. */
    fun guarded(prompt: String): Boolean =
        prompt.startsWith("She is an adult woman, ") || prompt.startsWith("adult woman, ")

    /** Whether [negative] holds every word of [NEGATIVE_GUARD]. */
    fun guardedNegative(negative: String): Boolean {
        val words = negative.split(',').map { it.trim().lowercase() }.toSet()
        return NEGATIVE_GUARD.all { it in words }
    }
}
