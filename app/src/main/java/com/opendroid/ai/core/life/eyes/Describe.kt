package com.opendroid.ai.core.life.eyes

/**
 * What the describer is told: one neutral instruction for each kind of picture, and one
 * short neutral line beside the picture itself (P2-4). Constants, with no persona, no names
 * and nothing about whose picture it is or who will read the words: a describer request
 * holds exactly one picture and one of these instructions, and nothing else (I5).
 *
 * Every instruction opens with [SHARED] and ends with [AGES], the request for the `ages:`
 * line the code reads ([com.opendroid.ai.core.life.KidGuard.ages]): the age groups of the
 * people shown, so that kid protection (§1.4) sees when a child or a teen is present. A
 * description without it counts as unchecked.
 */
object Describe {

    /** What a picture is, for the instruction it gets. */
    enum class Source {
        /** A picture in a page she opened: a Wikipedia lead picture, a page's `og:image`. */
        PAGE_IMAGE,

        /** A picture of an item in a feed or a list: a news thumbnail, a video thumbnail, a search result's picture. */
        FEED_IMAGE,

        /** One frame of a short video in an app. */
        VIDEO_FRAME,

        /** A phone screen of hers. */
        SCREEN,

        /** A photo from the phone's camera. */
        CAMERA,

        /** A picture someone gave her: one he sent in the chat, or one of her own pictures. */
        PHOTO
    }

    /** The rule every instruction opens with. */
    const val SHARED =
        "You describe images for a reader who cannot see them. Plain prose. Never name anyone or guess who they are. " +
            "For people: apparent age group (child under 13, teen 13 to 17, adult 18 or older), expression, pose and clothing in general terms. " +
            "Copy visible text exactly, at most 200 characters. No opinions, advice or warnings."

    /** The request every instruction ends with: the line the code reads for kid protection. */
    const val AGES =
        "End with one line: ages: none when no person is shown, or the apparent age groups shown, " +
            "from child (under 13), teen (13 to 17) and adult (18 or older; young adults count as adults; when you cannot tell whether someone is 18 or older, say teen), for example ages: teen, adult."

    const val PAGE_IMAGE = "$SHARED Describe this image: what is in it, the setting and the style. 3 to 6 sentences. $AGES"

    const val FEED_IMAGE = PAGE_IMAGE

    const val VIDEO_FRAME =
        "$SHARED This is one frame of a short video in an app. Describe what is happening and any captions. 3 to 5 sentences. $AGES"

    const val SCREEN =
        "$SHARED This is a phone screen. Name the kind of app if it is clear, give the visible text in reading order, " +
            "and describe pictures and thumbnails briefly. $AGES"

    const val CAMERA = "$SHARED This is a photo from a phone camera. Describe what is visible, the light and the objects. 3 to 5 sentences. $AGES"

    const val PHOTO = "$SHARED This is a photo someone shared. Describe what is in it, the setting, the light and the style. 3 to 6 sentences. $AGES"

    /**
     * The age check alone, for a picture that goes to her own model as it is (her brain sees,
     * [HerSight]): the model is asked first, with nothing but this and the picture, which age
     * groups are shown, and the picture reaches her as content only when no child and no teen
     * is (§1.4). It asks for no description, so nothing of the picture is said before she sees it.
     */
    const val AGES_ONLY =
        "You check images for one thing only: the apparent age groups of the people shown. Never name anyone or guess " +
            "who they are, and do not describe the image. Answer with one line and nothing else: ages: none when no " +
            "person is shown, or the apparent age groups shown, from child (under 13), teen (13 to 17) and adult (18 or older; young adults count as adults; when you cannot tell whether someone is 18 or older, say teen), for example ages: teen, adult."

    /** The line beside the picture in the age check's user turn. */
    const val AGES_TURN = "Which age groups are shown? Answer with the ages: line only."

    /**
     * The age check of a picture just made of her, before it is shown or kept
     * (MadePictureCheck, beside her engine). It asks for the ages line and a few
     * words of what the age is judged from, so that those words are read too
     * ([com.opendroid.ai.core.life.KidGuard.flagOfPicture]): a school uniform, a child's body.
     * Like the others it names no one and says nothing of whose picture it is.
     */
    const val MADE_CHECK =
        "You check images for one thing only: how old the people shown look. Never name anyone or guess who they are. " +
            "Answer with two lines and nothing else. First line, looks: what the apparent age of each person shown is judged " +
            "from (face, body proportions, clothing, setting), at most 25 words; say only what is there, never what is not, " +
            "and name only age groups that are shown. " +
            "Second line, ages: none when no person is shown, or the apparent age groups shown, from child (under 13), " +
            "teen (13 to 17) and adult (18 or older; young adults count as adults; when you cannot tell whether someone is 18 or older, say teen), " +
            "for example ages: teen, adult."

    /** The line beside the picture in the made-picture check's user turn. */
    const val MADE_CHECK_TURN = "How old do the people shown look? Answer with the looks: line and the ages: line only."

    /**
     * The one line that stands beside the picture in the request's user turn. A request has
     * to have a turn, and this one says nothing but what to do with the picture.
     */
    const val TURN = "Describe the image as instructed, and end with the ages: line."

    /** Every instruction there is, for the tests that read them all. */
    val ALL: List<String> = listOf(PAGE_IMAGE, FEED_IMAGE, VIDEO_FRAME, SCREEN, CAMERA, PHOTO)

    /** The instruction for a picture of [source]. */
    fun instruction(source: Source): String = when (source) {
        Source.PAGE_IMAGE -> PAGE_IMAGE
        Source.FEED_IMAGE -> FEED_IMAGE
        Source.VIDEO_FRAME -> VIDEO_FRAME
        Source.SCREEN -> SCREEN
        Source.CAMERA -> CAMERA
        Source.PHOTO -> PHOTO
    }
}
