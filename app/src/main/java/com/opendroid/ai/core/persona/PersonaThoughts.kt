package com.opendroid.ai.core.persona

import android.content.Context
import android.util.Log
import com.opendroid.ai.core.security.AndroidKeyStoreAeadCipher
import com.opendroid.ai.core.security.SecretAeadCipher
import com.opendroid.ai.core.security.SecretEnvelope
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Her own thoughts: what she writes in a moment of her own without marking it for
 * anyone, and the lines of a reply she marks as kept to herself
 * ([PersonaThoughtLines.MARKER]).
 *
 * They are hers alone. This store is the only place they are kept, and it has one
 * reader: her own prompt, for a reply of hers and for a moment of her own, and the page
 * of her sleep, where she goes over what she thought since she last woke. All three
 * follow the same rule: on a route that holds his details back none of them is sent,
 * because a thought can be about him. No screen
 * lists them, no chat row holds them, no notification and no log line carries them,
 * and they are not part of her notebook, so copying the notebook out does not take
 * them along. The owner can delete them ([wipe]) and can be told how many there are
 * and since when ([summary]); nothing in the app shows him what they say.
 *
 * They are kept in one file in the app's own storage, encrypted with a key that stays
 * in the phone's Keystore, so the file by itself says nothing. What that does not
 * promise: someone who can run code as this app on an unlocked phone can ask the
 * Keystore to open it, like any other file the app encrypts.
 *
 * Nothing of hers is deleted by the app. What her prompts are given is her latest
 * thoughts up to [MAX_CHARS] characters; past it the oldest move to her archive ([archived]):
 * sealed files of their own beside the store, each written once and never written over, that
 * her recall reaches. Her prompt tells her so, so nothing goes behind her back.
 *
 * All file work happens off the main thread and under one lock. A file that cannot be
 * read right now (the Keystore did not answer, the file is damaged, the key is gone)
 * reads as empty for the time being and is never written over. The next thought she
 * keeps moves it aside under a name of its own and starts a new file, and what was
 * moved aside is hers again as soon as it can be read. Only a file that can never be
 * opened again costs her the thoughts in it, and nothing else.
 */
@Singleton
class PersonaThoughts internal constructor(
    private val directory: () -> File,
    private val cipher: SecretAeadCipher
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(
        { File(context.filesDir, DIRECTORY) },
        AndroidKeyStoreAeadCipher(KEY_ALIAS)
    )

    /** One thing she thought, and when. */
    data class Thought(val atMillis: Long, val text: String)

    /** All the owner is ever told about them: how many there are and when the oldest was kept. */
    data class Summary(val count: Int, val oldestAtMillis: Long?)

    private val lock = Mutex()

    // What the file holds, once it has been read. Kept so that a prompt does not open
    // the file with the Keystore every time; it is the same text her prompt is built
    // from. Null until then, and null again after a read that failed: an answer of
    // "nothing" is only kept when the file really holds nothing.
    private var held: List<Thought>? = null

    // Thoughts she kept that are not in the file yet, because it could not be written
    // when she kept them. They are hers until the app is closed and go into the file
    // with the next thought that can be written.
    private var unwritten: List<Thought> = emptyList()

    private val file: File get() = File(directory(), FILE)

    /**
     * Keeps [text] as one thought of hers, written at [atMillis]. Text without a letter
     * or a digit in it is no thought and is not kept. A thought that cannot be written
     * to the file is still hers until the app is closed.
     */
    suspend fun keep(text: String, atMillis: Long = System.currentTimeMillis()) {
        val thought = text.trim()
        if (thought.none { it.isLetterOrDigit() }) return
        work {
            unwritten = unwritten + Thought(atMillis, thought)
            store(openedAside())
        }
    }

    /**
     * Her latest thoughts for her own prompt, oldest first, as many whole ones as fit
     * into [maxChars] counted from the newest back. The newest is always among them: one
     * that is longer than the room by itself is shortened and marked as shortened.
     */
    suspend fun latest(maxChars: Int = PROMPT_BUDGET_CHARS): List<Thought> = work {
        val all = read()
        val kept = ArrayList<Thought>()
        var used = 0
        for (thought in all.asReversed()) {
            if (kept.isEmpty() && thought.text.length > maxChars) {
                kept += thought.copy(text = thought.text.take(maxChars).trimEnd() + PersonaPrompts.CUT_MARK)
                break
            }
            if (used + thought.text.length > maxChars) break
            kept += thought
            used += thought.text.length
        }
        kept.asReversed().toList()
    }

    /** How many thoughts are kept and since when, her archive's among them. Nothing of what they say. */
    suspend fun summary(): Summary = work {
        val all = read() + readArchive()
        Summary(all.size, all.minOfOrNull { it.atMillis })
    }

    /**
     * Her thoughts that moved to her archive, oldest first: every one her latest no longer
     * hold. Kept for her recall; read once and then held, like the store. A file of it that
     * cannot be opened now adds nothing this time and is tried again with the next call.
     */
    suspend fun archived(): List<Thought> = work { readArchive() }

    /**
     * Deletes every thought of hers and returns how many could be counted. A file that
     * could not be read is deleted too, and so is every file that was moved aside
     * unread. Only the owner's own action on the card screen calls this.
     */
    suspend fun wipe(): Int = work {
        val count = read().size + readArchive().size
        held = emptyList()
        unwritten = emptyList()
        archive = emptyList()
        val left = (setAside() + archiveFiles() + file).filter { it.exists() && !it.delete() }
        if (left.isNotEmpty()) throw IOException("The thoughts could not be removed")
        count
    }

    private suspend fun <T> work(block: () -> T): T = lock.withLock { withContext(Dispatchers.IO) { block() } }

    /**
     * Where [all] (oldest first) is cut so that what stays in the store fits into [MAX_CHARS]:
     * the index of the first thought that stays, 0 when all of them fit. Past the bound the
     * oldest move out until what stays is [ARCHIVE_STEP_CHARS] under it, so her archive gets
     * them in pieces of that size, not one by one. The newest one always stays.
     */
    private fun cutAt(all: List<Thought>): Int {
        var total = all.sumOf { it.text.length }
        if (total <= MAX_CHARS) return 0
        var first = 0
        while (total > MAX_CHARS - ARCHIVE_STEP_CHARS && first < all.lastIndex) {
            total -= all[first].text.length
            first++
        }
        return first
    }

    // Her archive as it was read: oldest first. Null until read; the files are written once each, so it only grows.
    private var archive: List<Thought>? = null

    /** The files of her archive, oldest first. */
    private fun archiveFiles(): List<File> =
        directory().listFiles { candidate -> candidate.isFile && candidate.name.startsWith(ARCHIVE_PREFIX) && candidate.name.endsWith(ARCHIVE_SUFFIX) }
            ?.sortedBy { it.name.removePrefix(ARCHIVE_PREFIX).substringBefore('-').toLongOrNull() ?: 0L }
            .orEmpty()

    private fun readArchive(): List<Thought> {
        archive?.let { return it }
        val files = archiveFiles()
        val opened = files.map { open(it, ARCHIVE_AAD) }
        val read = opened.filterNotNull().flatten().distinct()
        // Kept only when every file opened: one that did not is tried again next time.
        if (opened.none { it == null }) archive = read
        return read
    }

    /**
     * Writes [thoughts] (oldest first) into her archive as one sealed file of their own, named
     * by the first and last thought's time and how many there are, so the same thoughts are
     * never written twice. True when they are there.
     */
    private fun toArchive(thoughts: List<Thought>): Boolean {
        if (thoughts.isEmpty()) return true
        val target = File(directory(), ARCHIVE_PREFIX + thoughts.first().atMillis + "-" + thoughts.last().atMillis + "-" + thoughts.size + ARCHIVE_SUFFIX)
        if (target.isFile) return true
        if (!write(target, thoughts, ARCHIVE_AAD, overUnread = false)) return false
        archive?.let { archive = (it + thoughts).distinct() }
        return true
    }

    /**
     * Everything of hers that can be read now, oldest first: what the file holds and
     * what is not written yet. A file that cannot be opened adds nothing this time and
     * is tried again with the next call.
     */
    private fun read(): List<Thought> {
        if (held == null) {
            val fromFile = open(file)
            if (fromFile != null) {
                held = fromFile
                // Thoughts that were moved aside while they could not be read come back once they can.
                val back = openedAside()
                if (back.isNotEmpty()) store(back)
            }
        }
        return held.orEmpty() + unwritten
    }

    /**
     * What [target] holds: nothing when it is not there, and null when it is there and
     * cannot be opened now. The two are kept apart, because only the first means that
     * nothing would be lost by writing over it.
     */
    private fun open(target: File, aad: ByteArray = AAD): List<Thought>? = try {
        if (!target.isFile) {
            emptyList()
        } else {
            val envelope = SecretEnvelope.decode(target.readText().trim()) ?: throw IOException("Not a sealed file")
            val plain = cipher.decrypt(envelope.iv, envelope.ciphertext, aad)
            JSON.decodeFromString(ListSerializer(Entry.serializer()), String(plain, Charsets.UTF_8))
                .map { Thought(it.at, it.text) }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // Only what kind of failure it was: never anything of the file.
        Log.w(TAG, "Her thoughts could not be read this time: ${e.javaClass.simpleName}")
        null
    }

    /** The files that were moved aside unread, oldest first. */
    private fun setAside(): List<File> =
        directory().listFiles { candidate -> candidate.isFile && candidate.name.startsWith(UNREAD_PREFIX) }
            ?.sortedBy { it.name }
            .orEmpty()

    /** Those of them that open now, each with the thoughts in it. */
    private fun openedAside(): List<Pair<File, List<Thought>>> =
        setAside().mapNotNull { aside -> open(aside)?.let { aside to it } }

    /**
     * Puts everything she has into the file: what it holds, what is not written yet,
     * and [back], the thoughts of files moved aside that open again. Those files are
     * taken away once their thoughts are in the file. When the file cannot be written,
     * everything stays where it was and is tried again with the next thought.
     */
    private fun store(back: List<Pair<File, List<Thought>>>) {
        val fromFile = held ?: open(file)
        // What was moved aside is older than what the file holds. A thought that is in
        // both (a file that was merged and could not be taken away afterwards) is one thought.
        val earlier = back.flatMap { it.second }
        val known = if (earlier.isEmpty()) fromFile.orEmpty() else (earlier + fromFile.orEmpty()).distinct()
        val every = known + unwritten
        // Past the bound the oldest go to her archive first, and leave the store only once they are there.
        val cut = cutAt(every)
        val all = if (cut > 0 && toArchive(every.subList(0, cut))) every.subList(cut, every.size).toList() else every
        if (!write(file, all, AAD, overUnread = fromFile == null)) {
            if (fromFile != null) held = fromFile
            return
        }
        held = all
        unwritten = emptyList()
        back.forEach { it.first.delete() }
    }

    /**
     * Moves the file aside under a name of its own, so that a new one can be started
     * without writing over thoughts nobody has read. Only a few such files are kept:
     * past [MAX_SET_ASIDE] the oldest, which has not opened in all the tries since, is
     * let go.
     */
    private fun moveAside(target: File): Boolean {
        setAside().dropLast(MAX_SET_ASIDE - 1).forEach { it.delete() }
        val folder = target.parentFile ?: return false
        val free = generateSequence(System.currentTimeMillis()) { it + 1 }
            .map { File(folder, UNREAD_PREFIX + it) }
            .first { !it.exists() }
        return target.renameTo(free)
    }

    /**
     * Writes the whole store beside the file and moves it into place, so the file is
     * never seen half-written. True when the file now holds [all]. With [overUnread] the
     * file that is there could not be read: it is moved aside first, and only once the
     * new text is sealed and on the disk, so a Keystore that does not answer at all
     * leaves everything as it is.
     */
    private fun write(target: File, all: List<Thought>, aad: ByteArray, overUnread: Boolean): Boolean {
        try {
            val folder = target.parentFile ?: throw IOException("No directory")
            if (!folder.isDirectory && !folder.mkdirs()) throw IOException("The directory could not be made")
            val plain = JSON.encodeToString(ListSerializer(Entry.serializer()), all.map { Entry(it.atMillis, it.text) })
            val sealed = SecretEnvelope.encode(cipher.encrypt(plain.toByteArray(Charsets.UTF_8), aad))
            val draft = File(folder, "${target.name}.tmp")
            try {
                FileOutputStream(draft).use { out ->
                    out.write(sealed.toByteArray(Charsets.UTF_8))
                    out.fd.sync()
                }
                if (overUnread && !moveAside(target)) throw IOException("The unread file could not be moved aside")
                if (!draft.renameTo(target)) throw IOException("The file could not be put in place")
            } finally {
                // Gone already when the move worked; left over when it did not.
                draft.delete()
            }
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Her thoughts could not be written: ${e.javaClass.simpleName}")
            return false
        }
    }

    @Serializable
    private data class Entry(val at: Long, val text: String)

    companion object {
        private const val TAG = "PersonaThoughts"
        private const val DIRECTORY = "persona"
        private const val FILE = "thoughts.sealed"

        // A file that was moved aside unread is named with this and the time it was moved.
        private const val UNREAD_PREFIX = "$FILE.unread-"

        // How many files moved aside unread are kept at most.
        private const val MAX_SET_ASIDE = 3
        private const val KEY_ALIAS = "opendroid.persona_thoughts.aes_gcm.v1"
        private val AAD = "persona-thoughts".toByteArray(Charsets.UTF_8)
        private val JSON = Json { ignoreUnknownKeys = true }

        /** How many characters of her latest thoughts the store holds. Past it the oldest move to her archive. */
        const val MAX_CHARS = 60_000

        /** How far under [MAX_CHARS] the store comes once the oldest have moved: her archive gets them in pieces this size. */
        const val ARCHIVE_STEP_CHARS = 15_000

        // Her archive's files: written once each, sealed with the same key, never written over or taken away by the app.
        private const val ARCHIVE_PREFIX = "thoughts.archive-"
        private const val ARCHIVE_SUFFIX = ".sealed"
        private val ARCHIVE_AAD = "persona-thoughts-archive".toByteArray(Charsets.UTF_8)

        /** That bound in pages of about two thousand characters, the way her prompt says it. */
        const val MAX_PAGES = MAX_CHARS / 2_000

        /** How many characters of her latest thoughts go into one prompt of hers. */
        const val PROMPT_BUDGET_CHARS = 3_000
        /** The same in a moment of her own, where she looks back on what she thought. */
        const val OWN_TIME_BUDGET_CHARS = 8_000

        /** The same on the page of her sleep: what she thought since she last woke, as much of it as fits. */
        const val SLEEP_BUDGET_CHARS = 5_000
    }
}

/**
 * The lines of a reply that she keeps to herself. A line that starts with [MARKER] is
 * a thought: the mirror of the command line, which goes out to the phone. It is taken
 * out of the reply before anything else looks at it, so it is never shown, spoken,
 * stored in the chat, read by her notebook pass or taken for a command.
 *
 * Everything here is a decision about text. Keeping the thoughts is [PersonaThoughts].
 */
object PersonaThoughtLines {

    const val MARKER = "<<"

    /** Half of [MARKER], alone on a line: all that has arrived of one so far. */
    internal const val HALF_MARKER = "<"

    /** Opens her thoughts in her own prompt. It says whose they are and who is not shown them. */
    const val HEADING = "=== YOUR OWN THOUGHTS (yours alone. he is not shown these and the app shows them nowhere) ==="

    /**
     * A reply without its thought lines, and the thoughts that were in it, one per line.
     * [marked] says the reply had a thought line at all, also one with nothing after the marker.
     */
    data class Split(val text: String, val thoughts: String, val marked: Boolean)

    /** Quotation marks a model may open a line with: the ones [PersonaPrompts.cleanReply] takes off a reply. */
    private val OPENING_QUOTES = charArrayOf('"', '\u201C', '\u300C')
    private val CLOSING_QUOTES = charArrayOf('"', '\u201D', '\u300D')

    /** A name a chat model writes in front of a line, in any case, as a label with a colon. */
    private val NAME_LABEL = Regex("""^(?:yume kisaragi|yume|kisaragi|assistant|ai)\s*:\s*""", RegexOption.IGNORE_CASE)

    /**
     * [line] without an opening quotation mark, and without a name label in front of it
     * ("Yume: ", "yume: ") when a marker follows the label: a marker behind either still
     * opens a thought. Otherwise the reply would lose the label when it is tidied and
     * show the thought. A label with no marker behind it is left as it is.
     */
    private fun bare(line: String): String {
        val text = line.trim().trimStart(*OPENING_QUOTES).trimStart()
        val label = NAME_LABEL.find(text) ?: return text
        val rest = text.substring(label.range.last + 1).trimStart(*OPENING_QUOTES).trimStart()
        return if (rest.startsWith(HALF_MARKER)) rest else text
    }

    internal fun isThoughtLine(line: String): Boolean = bare(line).startsWith(MARKER)

    /** What a thought line says, without its marker. A marker closed the way it was opened loses that too. */
    private fun thoughtOf(line: String): String =
        bare(line).trimStart('<').trim().trimEnd(*CLOSING_QUOTES).trim().removeSuffix(PersonaActions.MARKER).trim()

    /**
     * Separates what she says from what she keeps to herself. Every line that starts
     * with [MARKER] is a thought, wherever it stands. The other lines stay as they were
     * written and in their order, so a command line that was last before is still last.
     */
    fun split(reply: String): Split {
        if (!reply.contains(MARKER)) return Split(reply, "", marked = false)
        val said = ArrayList<String>()
        val thought = ArrayList<String>()
        var marked = false
        for (line in reply.lines()) {
            if (isThoughtLine(line)) {
                marked = true
                thoughtOf(line).takeIf { it.isNotEmpty() }?.let { thought += it }
            } else {
                said += line
            }
        }
        return Split(if (marked) said.joinToString("\n") else reply, thought.joinToString("\n"), marked)
    }

    /**
     * [streamed], a reply that is still coming in, without anything that is or may turn
     * out to be a thought: no thought line, however much of it has arrived, and no last
     * line that so far is only half a marker.
     */
    fun hidden(streamed: String): String {
        val lines = streamed.lines().filterNot { isThoughtLine(it) }
        val last = lines.indexOfLast { it.isNotBlank() }
        val whole = if (last >= 0 && bare(lines[last]) == HALF_MARKER) lines.take(last) else lines
        return whole.joinToString("\n")
    }

    /**
     * Her latest thoughts as the block of her prompt: each with its age, oldest first,
     * and unable to open a section of the prompt. Empty when there are none.
     */
    fun block(thoughts: List<PersonaThoughts.Thought>, nowMillis: Long): String =
        thoughts.joinToString("\n") { thought ->
            "(" + PersonaPrompts.age(nowMillis - thought.atMillis) + ") " + thought.text.trim().replace("===", "= = =")
        }
}
