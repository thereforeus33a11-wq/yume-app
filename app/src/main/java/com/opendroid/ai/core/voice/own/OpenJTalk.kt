package com.opendroid.ai.core.voice.own

import java.io.Closeable

/**
 * Open JTalk's text front end on the phone (libyumejtalk.so): Japanese text in,
 * full-context labels out, from the dictionary in [dictionaryDir]. The same steps and
 * the same dictionary that made her voice's training labels, so the phone reads her
 * text the way the voice learned it. Runs offline; nothing leaves the phone.
 */
class OpenJTalk private constructor(private var handle: Long) : Closeable {

    /** The labels for one sentence, or null if Open JTalk could not read it. */
    @Synchronized
    fun labels(sentence: String): List<String>? {
        check(handle != 0L) { "closed" }
        val safe = withLongKanaRunsBroken(sentence)
        if (safe.toByteArray(Charsets.UTF_8).size > MAX_SENTENCE_BYTES) return null
        return nativeLabels(handle, safe)?.toList()
    }

    @Synchronized
    override fun close() {
        if (handle != 0L) nativeClose(handle)
        handle = 0L
    }

    companion object {
        /** The native side refuses longer input; sentences are split before this. */
        const val MAX_SENTENCE_BYTES = 4096

        /** The longest run of katakana handed to Open JTalk without a break. */
        const val MAX_KANA_RUN = 100

        private val LONG_KANA_RUN = Regex("[ァ-ヺーｦ-ﾟ]{${MAX_KANA_RUN + 1},}")

        /**
         * [sentence] with every katakana run longer than [MAX_KANA_RUN] broken by a 、.
         * Open JTalk chains such a run (zzzz…, ッッッ…) back into one word and copies it
         * into a 1024-byte buffer of its own, which aborts the whole app. A 、 ends the
         * chain, and 100 kana are at most 300 bytes.
         */
        fun withLongKanaRunsBroken(sentence: String): String =
            LONG_KANA_RUN.replace(sentence) { run -> run.value.chunked(MAX_KANA_RUN).joinToString("、") }

        @Volatile private var loaded = false

        /** Loads the dictionary, or returns null if it cannot be read. */
        fun open(dictionaryDir: String): OpenJTalk? {
            if (!loaded) {
                synchronized(this) {
                    if (!loaded) {
                        System.loadLibrary("yumejtalk")
                        loaded = true
                    }
                }
            }
            val handle = nativeOpen(dictionaryDir)
            return if (handle == 0L) null else OpenJTalk(handle)
        }

        @JvmStatic private external fun nativeOpen(dicDir: String): Long
        @JvmStatic private external fun nativeLabels(handle: Long, text: String): Array<String>?
        @JvmStatic private external fun nativeClose(handle: Long)
    }
}
