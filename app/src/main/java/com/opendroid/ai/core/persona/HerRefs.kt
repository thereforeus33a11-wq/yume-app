package com.opendroid.ai.core.persona

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The reference pictures of her that come with the app: `assets/her_refs/`, a list
 * ([MANIFEST]) and the pictures it names, put there at build time from the repository's
 * `opendroid/her_refs/` by `tools/prepare_assets.sh`, and only where he has approved them
 * (an `APPROVED` file beside them). A build without them carries no list, or an empty one,
 * and then nothing is put in.
 *
 * On the first start of a build, the pictures the list names that this phone was never given
 * are put into her pictures ([PersonaPictures]) as they are, byte for byte, with the
 * provenance the list gives each ([PersonaPicture.Provenance.ORIGINAL] or
 * [PersonaPicture.Provenance.MASTER]) and its note. Each is remembered by its SHA-256
 * ([PersonaPictureRules.Index.seeded]), so a later start, or a later build with the same
 * picture in it, puts none in twice; one he removed stays removed; and what he changed about
 * one (taken out of the bases, approved) is never set back. A picture whose bytes do not
 * match the hash the list gives is not put in.
 *
 * The list of a build is the whole set that comes with it. Once a newer build has brought its
 * set, a picture of an earlier set that this list no longer names is retired: derived, so never
 * again a base, but still among her pictures for him to look at or remove ([retired]). Without
 * that, an earlier set would stay a base beside the newer one for good. What he set himself is
 * never changed, here either.
 *
 * The list, as `prepare_assets.sh` writes it:
 * ```
 * {"version": 1, "files": [{"file": "full_front.png", "kind": "ORIGINAL", "view": "full body, front",
 *   "sha256": "<64 hex>", "note": "<where it came from>"}]}
 * ```
 * Nothing here reads the network or sends anything anywhere.
 */
object HerRefs {

    /** The folder in the app's assets. */
    const val DIRECTORY = "her_refs"

    /** The list in it. */
    const val MANIFEST = "$DIRECTORY/manifest.json"

    /** One picture the list names. */
    data class Entry(
        /** The file's name in [DIRECTORY]: no folder, nothing outside it. */
        val file: String,
        /** What it is: an original or a master. A list never brings a derived picture. */
        val kind: PersonaPicture.Provenance,
        /** Which side of her it shows, as the list says it. */
        val view: String,
        /** The SHA-256 of its bytes, lower-case hex. */
        val sha256: String,
        /** Where it came from, for him. */
        val note: String
    )

    private val JSON = Json { ignoreUnknownKeys = true }

    /** A name the list may give: letters, digits, dots, dashes and underscores, ending in a picture's ending; never a folder. */
    private val FILE_NAME = Regex("""[A-Za-z0-9_-][A-Za-z0-9_.-]{0,99}\.(?:png|jpg|jpeg|webp)""", RegexOption.IGNORE_CASE)

    private val SHA256 = Regex("""[0-9a-f]{64}""")

    /** True for a SHA-256 in lower-case hex. */
    fun isSha256(text: String): Boolean = SHA256.matches(text)

    /** The most a view or a note is kept to. */
    const val MAX_TEXT_CHARS = 200

    /**
     * The entries of a list. Text that is not a list gives none. An entry without a usable
     * name, with a kind other than an original or a master, without a hash, or that repeats
     * a name or a hash, is skipped.
     */
    fun parse(text: String?): List<Entry> {
        if (text.isNullOrBlank()) return emptyList()
        val root = try {
            JSON.parseToJsonElement(text) as? JsonObject
        } catch (e: Exception) {
            null
        } ?: return emptyList()
        val names = HashSet<String>()
        val hashes = HashSet<String>()
        return (root["files"] as? JsonArray).orEmpty().mapNotNull { element ->
            val entry = element as? JsonObject ?: return@mapNotNull null
            val file = entry.string("file")?.trim().orEmpty()
            val kind = when (entry.string("kind")?.trim()?.uppercase()) {
                "ORIGINAL" -> PersonaPicture.Provenance.ORIGINAL
                "MASTER" -> PersonaPicture.Provenance.MASTER
                else -> null
            }
            val sha = entry.string("sha256")?.trim()?.lowercase().orEmpty()
            if (!FILE_NAME.matches(file) || kind == null || !isSha256(sha)) return@mapNotNull null
            if (!names.add(file.lowercase()) || !hashes.add(sha)) return@mapNotNull null
            Entry(file, kind, entry.text("view"), sha, entry.text("note"))
        }
    }

    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.text(key: String): String =
        string(key).orEmpty().replace(Regex("""\s+"""), " ").trim().take(MAX_TEXT_CHARS).trim()

    /** What a start does with the list: the entries to put in, and the hashes of those already on the phone. */
    class Seeding(val add: List<Entry>, val known: List<String>)

    /**
     * Which of [entries] go into [index]: those it was never given ([PersonaPictureRules.Index.seeded])
     * and holds no picture of (by hash: he may have added the same file himself), as many as
     * there is room for. A picture already there by its hash is remembered as given, so it is
     * not put in after he removes it.
     */
    fun seeding(index: PersonaPictureRules.Index, entries: List<Entry>): Seeding {
        val seeded = index.seeded.toSet()
        val held = index.pictures.map { it.sha256 }.filter { it.isNotEmpty() }.toSet()
        val fresh = entries.filter { it.sha256 !in seeded }
        val known = fresh.filter { it.sha256 in held }.map { it.sha256 }
        val add = fresh.filter { it.sha256 !in held }.take(PersonaPictureRules.referenceRoom(index))
        return Seeding(add, known)
    }

    /**
     * [index] with what came with the app brought in line with [entries], the list of the build
     * it is on: a bundled picture the list names has the kind the list gives it, and one it no
     * longer names is derived. A picture whose provenance he set himself
     * ([PersonaPicture.provenanceByOwner]) is left as he set it. Only a list whose set has come
     * onto the phone (at least one of its pictures is there, by hash) does this: a build with no
     * list, an empty one, or one none of whose pictures could be put in changes nothing, so a
     * build that brings nothing never leaves him without his bases.
     */
    fun retired(index: PersonaPictureRules.Index, entries: List<Entry>): PersonaPictureRules.Index {
        val kinds = entries.associate { it.sha256 to it.kind }
        val arrived = index.pictures.any { it.kind == PersonaPicture.Kind.SELF && it.sha256.isNotEmpty() && it.sha256 in kinds }
        if (!arrived) return index
        val pictures = index.pictures.map { picture ->
            if (picture.origin != PersonaPicture.Origin.BUNDLED || picture.made || picture.provenanceByOwner) return@map picture
            val kind = kinds[picture.sha256] ?: PersonaPicture.Provenance.DERIVED
            if (picture.provenance == kind) picture else picture.copy(provenance = kind)
        }
        return if (pictures == index.pictures) index else index.copy(pictures = pictures)
    }

    /** The caption a bundled picture is kept with: which side of her it shows. */
    fun caption(entry: Entry): String =
        PersonaPictureRules.fitCaption("reference picture" + entry.view.trimEnd('.').takeIf { it.isNotEmpty() }?.let { ": $it" }.orEmpty())

    /** [entry] as a picture of her in the store, kept as given in [file] at [addedAt]. */
    fun picture(entry: Entry, id: String, file: String, addedAt: Long): PersonaPicture = PersonaPicture(
        id = id,
        file = file,
        kind = PersonaPicture.Kind.SELF,
        caption = caption(entry),
        captionBy = PersonaPicture.CaptionBy.APP,
        addedAt = addedAt,
        made = false,
        origin = PersonaPicture.Origin.BUNDLED,
        provenance = entry.kind,
        asGiven = true,
        view = entry.view,
        sha256 = entry.sha256,
        note = entry.note
    )
}
