package com.opendroid.ai.core.persona

import com.opendroid.ai.core.persona.PersonaPicture.Provenance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The list of her reference pictures that come with the app: what is read of it, what is put
 * in on a start, and that this build carries none.
 */
class HerRefsTest {

    private val a = "a".repeat(64)
    private val b = "b".repeat(64)

    private fun list(vararg entries: String) = """{"version": 1, "files": [${entries.joinToString(",")}]}"""

    private fun entry(file: String, kind: String = "ORIGINAL", sha: String = a, view: String = "full body, front", note: String = "round 7 render") =
        """{"file": "$file", "kind": "$kind", "view": "$view", "sha256": "$sha", "note": "$note"}"""

    @Test
    fun `an empty list, no list, or text that is no list puts nothing in`() {
        assertTrue(HerRefs.parse(null).isEmpty())
        assertTrue(HerRefs.parse("").isEmpty())
        assertTrue(HerRefs.parse("""{"version": 1, "files": []}""").isEmpty())
        assertTrue(HerRefs.parse("not json").isEmpty())
        assertTrue(HerRefs.parse("""["full_front.png"]""").isEmpty())
    }

    @Test
    fun `each entry is read with its kind, side, hash and note, and one that is not safe or not an original or master is skipped`() {
        val read = HerRefs.parse(
            list(
                entry("full_front.png", "ORIGINAL", a, "full body, front", "Yume, round 7; 2026-11-19"),
                entry("full_back.png", "master", b, "full body, back"),
                entry("../card.md", sha = "c".repeat(64)),
                entry("sub/full.png", sha = "d".repeat(64)),
                entry("made.png", kind = "DERIVED", sha = "e".repeat(64)),
                entry("no_hash.png", sha = "1234"),
                entry("again.png", sha = a),
                entry("notes.txt", sha = "f".repeat(64))
            )
        )
        assertEquals(listOf("full_front.png", "full_back.png"), read.map { it.file })
        assertEquals(listOf(Provenance.ORIGINAL, Provenance.MASTER), read.map { it.kind })
        assertEquals("full body, back", read[1].view)
        assertEquals("Yume, round 7; 2026-11-19", read[0].note)
        assertEquals(a, read[0].sha256)
    }

    @Test
    fun `the list as tools prepare_assets writes it is read whole`() {
        // Written by opendroid/tools/prepare_assets.sh from opendroid/her_refs, where APPROVED stands beside the renders.
        val written = """
            {
             "version": 1,
             "files": [
              {
               "file": "face_side.png",
               "kind": "ORIGINAL",
               "view": "face close-up, side (her right: lip ring and right ear hoop side)",
               "sha256": "2520311fbd3ed9ecbe776d13723800f29732870468b4f1f64ac9364bae3f5969",
               "bytes": 962023,
               "note": "Yume Kisaragi, adult woman (19), 3D model round 7, clothed in her round-7 outfit and accessories; 2026-11-19"
              },
              {
               "file": "full_front.png",
               "kind": "ORIGINAL",
               "view": "full body, front",
               "sha256": "2fc091b087a0db6ec47c8955dadcd1029e64abdd9331236e9fb5d6538d49260f",
               "bytes": 617235,
               "note": "Yume Kisaragi, adult woman (19), 3D model round 7, clothed in her round-7 outfit and accessories; 2026-11-19"
              }
             ]
            }
        """.trimIndent()
        val read = HerRefs.parse(written)
        assertEquals(listOf("face_side.png", "full_front.png"), read.map { it.file })
        assertEquals("face close-up, side (her right: lip ring and right ear hoop side)", read[0].view)
        assertTrue(read.all { it.kind == Provenance.ORIGINAL && it.note.endsWith("; 2026-11-19") })
        // The front render is a side a sheet is made from; the face is not.
        val pictures = read.mapIndexed { i, entry -> HerRefs.picture(entry, "p$i", "p$i.png", i.toLong()) }
        assertEquals(listOf(null, ReferenceSheets.Side.FRONT), pictures.map { ReferenceSheets.sideOf(it) })
    }

    @Test
    fun `a start puts in what the phone was never given, once, and nothing it holds already`() {
        val entries = HerRefs.parse(list(entry("full_front.png", sha = a), entry("full_back.png", sha = b, view = "full body, back")))
        val empty = PersonaPictureRules.Index()
        assertEquals(listOf("full_front.png", "full_back.png"), HerRefs.seeding(empty, entries).add.map { it.file })

        // After the first start both are remembered: the next start puts nothing in, even after he removed one.
        val first = PersonaPictureRules.withSeeded(empty, listOf(HerRefs.picture(entries[0], "x", "x.png", 1L)), listOf(a, b))
        assertTrue(HerRefs.seeding(first, entries).add.isEmpty())
        assertTrue(HerRefs.seeding(PersonaPictureRules.withRemoved(first, "x"), entries).add.isEmpty())

        // A picture he added himself with the same bytes is not put in twice; it is remembered as given.
        val his = PersonaPicture(id = "his", file = "his.png", kind = PersonaPicture.Kind.SELF, asGiven = true, sha256 = a)
        val seeding = HerRefs.seeding(PersonaPictureRules.Index(pictures = listOf(his)), entries)
        assertEquals(listOf("full_back.png"), seeding.add.map { it.file })
        assertEquals(listOf(a), seeding.known)
    }

    @Test
    fun `a bundled picture comes in as it is named in the list, as given, and in room of its own`() {
        val entry = HerRefs.parse(list(entry("face_front.png", "MASTER", a, "face close-up, front", "round 7"))).single()
        val picture = HerRefs.picture(entry, "id1", "id1.png", 5L)
        assertEquals(PersonaPicture.Origin.BUNDLED, picture.origin)
        assertEquals(Provenance.MASTER, picture.provenance)
        assertTrue(picture.asGiven)
        assertEquals("reference picture: face close-up, front", picture.caption)
        assertEquals(PersonaPicture.CaptionBy.APP, picture.captionBy)
        assertEquals("round 7", picture.note)
        assertTrue(PictureSources.mayBeSource(picture))
        // Reference pictures never take his room or hers.
        val his = (1..PersonaPictureRules.MAX_SELF).map { PersonaPicture(id = "h$it", file = "h$it.jpg", kind = PersonaPicture.Kind.SELF) }
        val full = PersonaPictureRules.Index(pictures = his)
        assertEquals(PersonaPictureRules.MAX_REFERENCES, PersonaPictureRules.referenceRoom(full))
        val seeded = PersonaPictureRules.withSeeded(full, listOf(picture), listOf(a))
        assertEquals(his.size + 1, PersonaPictureRules.parseIndex(PersonaPictureRules.encodeIndex(seeded)).pictures.size)
        assertEquals(listOf(a), PersonaPictureRules.parseIndex(PersonaPictureRules.encodeIndex(seeded)).seeded)
        // More than fit are not put in, and not remembered, so they can come in once there is room.
        val refs = (1..PersonaPictureRules.MAX_REFERENCES).map { picture.copy(id = "r$it", file = "r$it.png", sha256 = "%064d".format(it)) }
        val noRoom = PersonaPictureRules.Index(pictures = refs)
        assertTrue(HerRefs.seeding(noRoom, HerRefs.parse(list(entry("x.png", sha = b)))).add.isEmpty())
    }

    @Test
    fun `once a newer set has come, an earlier one the list no longer names is retired, and what he set himself stands`() {
        val c = "c".repeat(64)
        val d = "d".repeat(64)
        val setA = HerRefs.parse(list(entry("full_front.png", sha = a), entry("full_back.png", "MASTER", b, "full body, back")))
        val setB = HerRefs.parse(list(entry("full_front.png", sha = c), entry("full_back.png", sha = d, view = "full body, back")))
        val first = PersonaPictureRules.withSeeded(
            PersonaPictureRules.Index(), setA.mapIndexed { i, e -> HerRefs.picture(e, "a$i", "a$i.png", 1L + i) }, setA.map { it.sha256 }
        )
        // The same build again changes nothing.
        assertEquals(first, HerRefs.retired(first, setA))
        // He approves the older front himself; then a build brings set B.
        val approved = PersonaPictureRules.withProvenance(first, "a0", Provenance.MASTER)!!
        assertTrue(approved.pictures.first().provenanceByOwner)
        val withB = PersonaPictureRules.withSeeded(approved, setB.mapIndexed { i, e -> HerRefs.picture(e, "b$i", "b$i.png", 10L + i) }, setB.map { it.sha256 })
        val after = HerRefs.retired(withB, setB)
        assertEquals(
            listOf("a0 MASTER", "a1 DERIVED", "b0 ORIGINAL", "b1 ORIGINAL"),
            after.pictures.map { "${it.id} ${it.provenance}" }
        )
        assertEquals(PictureSources.RETIRED_LINE, PictureSources.line(after.pictures[1]))
        assertEquals("Master · approved by you", PictureSources.line(after.pictures[0]))
        // The newer set is what is matched to; his approved one only after it.
        assertEquals(listOf("b0", "a0"), PersonaSelfPictures.references(after.pictures).map { it.id })
        // A build that lists A again gives its pictures the list's kind back, his own choice still standing.
        val back = HerRefs.retired(after, setA)
        assertEquals(listOf("a0 MASTER", "a1 MASTER", "b0 DERIVED", "b1 DERIVED"), back.pictures.map { "${it.id} ${it.provenance}" })
    }

    @Test
    fun `a build that brings no set of its own retires nothing`() {
        val setA = HerRefs.parse(list(entry("full_front.png", sha = a)))
        val index = PersonaPictureRules.withSeeded(PersonaPictureRules.Index(), listOf(HerRefs.picture(setA.single(), "a0", "a0.png", 1L)), listOf(a))
        // No list, an empty one, or one none of whose pictures came onto the phone (their bytes did not match, or there was no room).
        assertEquals(index, HerRefs.retired(index, emptyList()))
        assertEquals(index, HerRefs.retired(index, HerRefs.parse(list())))
        assertEquals(index, HerRefs.retired(index, HerRefs.parse(list(entry("other.png", sha = b)))))
        // A picture he added, one she made and a sheet are never touched by a list.
        val others = index.copy(
            pictures = index.pictures + listOf(
                PersonaPicture(id = "his", file = "his.png", kind = PersonaPicture.Kind.SELF, sha256 = "e".repeat(64)),
                PersonaPicture(id = "hers", file = "hers.jpg", kind = PersonaPicture.Kind.SELF, made = true),
                PersonaPicture(id = "sheet", file = "s.png", kind = PersonaPicture.Kind.SELF, origin = PersonaPicture.Origin.SHEET, provenance = Provenance.MASTER, provenanceByOwner = true)
            )
        )
        val retired = HerRefs.retired(others, HerRefs.parse(list(entry("his.png", sha = "e".repeat(64)))))
        assertEquals(listOf("a0 DERIVED", "his ORIGINAL", "hers DERIVED", "sheet MASTER"), retired.pictures.map { "${it.id} ${it.provenance}" })
        // Who set a provenance is kept across a restart.
        assertTrue(PersonaPictureRules.parseIndex(PersonaPictureRules.encodeIndex(others)).pictures.last().provenanceByOwner)
        assertFalse(PersonaPictureRules.parseIndex(PersonaPictureRules.encodeIndex(others)).pictures.first().provenanceByOwner)
    }

    @Test
    fun `the app tree never commits bundled reference pictures, which come in at build time only where he approved them`() {
        // This build carries none (the owner's decision): finished renders are added later, by tools/prepare_assets.sh.
        assertTrue(File("../.gitignore").readText().contains("/app/src/main/assets/her_refs/"))
        // Whatever list a build carries is read by the same rules, and every file it names is beside it.
        val manifest = File("src/main/assets/her_refs/manifest.json")
        if (manifest.isFile) {
            for (entry in HerRefs.parse(manifest.readText())) assertTrue(entry.file, File(manifest.parentFile, entry.file).isFile)
        }
    }
}
