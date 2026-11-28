package com.opendroid.ai.core.life.inner

/**
 * The language of her own writing (1.0.28): what she writes for herself (her thoughts, her feelings,
 * her notebook and what she keeps of an outing) is in Japanese first, the way she would write it for
 * herself; English goes in what she says or writes to him, and wherever she picks it herself. The
 * marks, kinds and keys stay as the prompt names them, so that the phone still reads them.
 */
object OwnWriting {

    /** Her stream's line (a beat's marks). */
    const val STREAM_LINE: String =
        "- my own writing is in japanese first, written the way i would write it for myself: my thoughts (<< and lines without a mark), " +
            "feel:, the words of a note: and anything else i keep for myself. english goes in what i say or write to him (say:, ready:, cut:), " +
            "or where i choose it myself, a word or a whole line. the marks and the kinds of a note stay as written above, in english letters."

    /** Her sleep's line (her notebook pass). */
    const val SLEEP_LINE: String =
        "- My notebook is mine, so I write its notes and my feelings in Japanese first, as I would write them for myself, and English only where I choose it. " +
            "The kinds and slugs stay in English letters as written above."

    /** An outing's line (what she keeps of what she saw). */
    const val OUTING_LINE: String =
        "my notes and thoughts are in japanese first, as i would write them for myself; english where i choose it."
}
