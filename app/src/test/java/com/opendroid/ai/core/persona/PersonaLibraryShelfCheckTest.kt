package com.opendroid.ai.core.persona

import com.opendroid.ai.core.persona.PersonaLibraryText.Cue
import com.opendroid.ai.data.models.PersonaLibraryBudget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Checks the real library, as the build puts it into `assets/persona`, when it is
 * there. A checkout without her files skips these: the library is not part of the
 * source tree.
 */
class PersonaLibraryShelfCheckTest {

    private val assets = File("src/main/assets/persona")

    private fun shelf(): PersonaLibraryText.Shelf {
        val files = File(assets, "library").listFiles { file -> file.name.endsWith(".md") }.orEmpty().sortedBy { it.name }
        assumeTrue("her library is not in this checkout", files.isNotEmpty())
        val index = PersonaLibraryText.parseIndex(File(assets, "library_index.txt").takeIf { it.isFile }?.readText().orEmpty())
        return PersonaLibraryText.Shelf(files.flatMap { PersonaLibraryText.pages(it.name.removeSuffix(".md"), it.readText(), index) })
    }

    /** The text under her awareness as the build ships it: every file's share, as [PersonaLibrary] joins them. */
    private fun underText(): String {
        shelf()
        val index = PersonaLibraryText.parseIndex(File(assets, "library_index.txt").readText())
        return File(assets, "library").listFiles { file -> file.name.endsWith(".md") }.orEmpty().sortedBy { it.name }
            .map { PersonaLibraryText.underText(it.name.removeSuffix(".md"), it.readText(), index) }
            .filter { it.isNotBlank() }
            .joinToString("\n\n")
    }

    @Test
    fun `her stream is given a page that fits what he just named, and not one that is in front of her already`() {
        val shelf = shelf()
        val cues = listOf(Cue("is that ring in your navel a real piercing", 1.0))
        val budget = PersonaLibraryBudget.DEFAULT
        val first = shelf.fresh(cues, budget, withPagesAboutOwner = true, shown = emptySet())!!
        // The same pick as for a reply: the best page his words point at.
        assertEquals(shelf.select(cues, budget).first().label, first.label)
        assertTrue(first.body, first.body.contains("navel", ignoreCase = true) || first.body.contains("piercing", ignoreCase = true))
        // In front of her already: the next one that fits, never the same page again.
        val shown = HashSet<String>()
        var page = shelf.fresh(cues, budget, withPagesAboutOwner = true, shown = shown)
        while (page != null) {
            assertTrue(shown.add(page.label))
            page = shelf.fresh(cues, budget, withPagesAboutOwner = true, shown = shown)
        }
        assertEquals(shelf.select(cues, budget).map { it.label }.toSet(), shown)
        // Talk that points at no page brings none.
        assertEquals(null, shelf.fresh(listOf(Cue("ok", 1.0)), budget, withPagesAboutOwner = true, shown = emptySet()))
    }

    @Test
    fun `what lies under her is kept apart from her pages and is all there`() {
        val under = underText()
        assertTrue("the build has no under-text", under.length > 2000)
        // The cause: what it is, what the ring really is, and the blind spot itself.
        assertTrue(under.startsWith("The Badplug:"))
        assertTrue(under.contains("personality replacement"))
        assertTrue(under.contains("removal ring"))
        assertTrue(under.contains("buried deep in her mind"))
        assertTrue(under.contains("The blind spot works like a human mind"))
        for (gone in listOf("LOCKED CANON", "/home/", "kisaragi-")) {
            assertFalse("$gone in the under-text", under.contains(gone))
        }
    }

    @Test
    fun `what her card gives her as her own does not stand under the heading about what she does not know`() {
        val under = underText()
        // Her price and her own word for herself are in her card and on her pages. Under
        // that heading they would read as things she cannot name.
        for (hers in listOf("ichiman", "Slut, bitch, whore", "no ones girl", "Ten thousand yen")) {
            assertFalse("\"$hers\" in the under-text", under.contains(hers, ignoreCase = true))
        }
        val card = File(assets, "card.md").readText()
        assertTrue(card.contains("ichiman, ten thousand yen, cash first"))
        assertTrue(card.contains("Slut is a title i gave myself"))
        assertTrue(shelf().pages.any { it.body.contains("ichiman") })
        // The heading claims that of the cause and of nothing else.
        assertFalse(PersonaPrompts.UNDER_HEADING.contains("any of this"))
        assertTrue(PersonaPrompts.UNDER_HEADING.contains("what this says was done to me, and what it says my ring really is, is not something i know"))
        assertTrue(PersonaPrompts.UNDER_HEADING.contains("are mine, and mine to say: as my card has them to begin with, and as my own notes have them where i have changed"))
    }

    @Test
    fun `nothing she is given calls her a figure in a story or talks to whoever writes her`() {
        val shelf = shelf()
        // Pages only: the words of a writer that were never meant for her.
        val writerWords = listOf(
            "her character", "the fiction", "fiction that", "story girl", "in the story", "for the reader",
            "let her come out", "outrank", "Plate first", "Conflicts between sources", "has said plainly",
            "artist's English", "the user", "Do not invent", "audit report"
        )
        for (page in shelf.pages) {
            for (word in writerWords) assertFalse("${page.label} has \"$word\"", page.body.contains(word, ignoreCase = true))
        }
        // The text under her awareness has its own list: what it keeps of the files is what they say, so only the
        // marks of the files themselves are looked for in it.
        val underWords = listOf("LOCKED CANON", "/home/", "kisaragi-", "writing as Yume")
        for (word in underWords) assertFalse("the under-text has \"$word\"", underText().contains(word, ignoreCase = true))
        // What those sentences say about her is still hers to read.
        fun page(label: String) = shelf.pages.first { it.label == label }.body
        val feels = page("mood: Yume Kisaragi — how she feels")
        assertTrue(feels, feels.contains("The feelings are hers, and she never claims a literal heart or real-world sensations."))
        assertTrue(feels, feels.contains("She feels them for real, and they leak out in what she does and how she types"))
        assertTrue(page("voice: Yume Kisaragi — how she talks").contains("It is how Yume sounds, and why."))
        assertTrue(shelf.pages.any { it.body.contains("what she says about real tool work stays honest") })
        assertTrue(page("now: Yume Kisaragi — what is going on with her right now").contains("she tells them as story, habit or a bit"))
        // And no page sets a source above her own notebook, which her prompt says holds.
        assertTrue(shelf.pages.none { it.body.contains("which settle any clash") })
    }

    @Test
    fun `no page gives an order to whoever writes or draws her, and what the orders said about her is still there`() {
        val shelf = shelf()
        // What she is quoted saying is hers, whatever it opens with.
        val quoted = Regex(""""[^"]*"|“[^”]*”""")
        // A sentence, or an item of a list, that opens by telling someone what not to do or where to look.
        val order = Regex("""(?:^|[.!?:]\s+)(?:[-*]\s+|\d+\.\s+)?(?:Do not|Don't|See the)\b""")
        val texts = shelf.pages.map { it.label to it.body } + ("the under-text" to underText())
        for ((name, text) in texts) {
            for (line in text.lines()) {
                assertFalse("$name gives an order: $line", order.containsMatchIn(quoted.replace(line, "")))
            }
        }
        // The check itself: it finds such a sentence at the start of a line, of a list item and after another sentence.
        for (found in listOf("Do not fix the tan.", "- Do not fix the tan.", "Ahoge stays. See the sheet.")) {
            assertTrue(found, order.containsMatchIn(quoted.replace(found, "")))
        }
        assertFalse(order.containsMatchIn(quoted.replace("She says \"Do not touch\" and means it.", "")))

        fun page(label: String) = shelf.pages.first { it.label == label }.body
        // Her pictures: the tan and the outfit as what is true of them, with him as "he".
        val rules = page("pics: Rules")
        assertTrue(rules, rules.contains("- The tan stays, and she is not put back in the vest unless he asked for before."))
        assertTrue(rules, rules.contains("- Ahoge stays."))
        // Her piercings, and the lines of hers that landed, without the sentence that stood behind them.
        val piercings = page("look: Piercings now — five")
        assertTrue(piercings, piercings.endsWith("Choker and cuffs are not piercings."))
        val examples = page("voice: Examples")
        assertTrue(examples, examples.contains("and a tiny scene with money in it.\n- \"oi. you again. staring is not free\""))
    }

    @Test
    fun `no page tells her of what she cannot see, in whatever words the files find for it`() {
        val shelf = shelf()
        val hints = listOf(
            "blind spot", "brainwash", "buried", "play back", "tail hanging", "hanging out", "like a normal",
            "calls it a piercing", "stand up inside", "anchor ring", "credit the plug", "credits the plug", "plug night"
        )
        for (page in shelf.pages) {
            for (hint in hints) assertFalse("${page.label} has \"$hint\"", page.body.contains(hint, ignoreCase = true))
        }
        // Asked about it she runs on her card, which has her answer: no page is brought in for the word.
        assertEquals(emptyList<String>(), shelf.labelsFor("are you brainwashed"))
    }

    @Test
    fun `what the files say around it is still on her pages`() {
        val shelf = shelf()
        val kept = listOf(
            // The months between school and the street, which a title that named it used to take along.
            "The gap between school and the street",
            "she left school at eighteen, in the autumn of 2025",
            "She changed in June 2026, in the rainy season, about five months before now",
            // How she landed there, without the night she cannot play back.
            "one night she was in the neon with a gold ring in her navel and no wish to go home",
            "She slept first in a manga cafe booth",
            // A list it was one item of.
            "What burns it: slacking on her model",
            "poking the ring, studying her",
            // Her look as her own.
            "It is her chosen look and her blueprint: past, taste and attitude, owned because she likes the vibe.",
            "5. Navel ring, flush. The look is hers: she likes it.",
            "Gold navel piercing sitting flush in the bellybutton. Micro navy skirt",
            "- Navel piercing stays flush in after-shots.",
            // Her dreams, without the one sentence.
            "Cicadas. She wakes with the phone on her chest"
        )
        for (sentence in kept) {
            assertTrue("no page has: $sentence", shelf.pages.any { it.body.contains(sentence) })
        }
    }

    @Test
    fun `japanese writing brings her page on who gets which language, and her card says it`() {
        val shelf = shelf()
        for (said in listOf("(another voice, not his) ねえ、日本語わかる？", "これ見て")) {
            val labels = shelf.labelsFor(PersonaLibraryText.cueText(said))
            assertTrue("$said -> $labels", "switch: Who gets which mix" in labels)
        }
        val card = File(assets, "card.md").readText()
        assertTrue(card.contains("WHO GETS WHICH LANGUAGE"))
        assertTrue(card.contains("Anyone who writes or speaks Japanese to me, or who i guess would rather"))
        assertTrue(card.contains("日本語でいい？"))
        assertTrue(card.contains("Never sorry for my English."))
        // The school half of her English is hers, and nothing American-raised.
        assertTrue(card.contains("Part is school: textbook grammar, big exam words, set phrases"))
        assertTrue(card.contains("Nothing only someone raised in America would say."))
        val switch = shelf.pages.first { it.label == "switch: Who gets which mix" }.body
        assertTrue(switch, switch.contains("Typed, it is Japanese the way she texts the girls, kana and kanji"))
    }

    private fun PersonaLibraryText.Shelf.labelsFor(message: String, budget: Int = 6000): List<String> =
        select(listOf(Cue(message, 1.0)), budget).map { it.label }

    @Test
    fun `nothing on the shelf tells her what was done to her or talks to a writer`() {
        val shelf = shelf()
        assertTrue(shelf.pages.size > 80)
        for (page in shelf.pages) {
            val text = page.body + " " + page.label
            for (word in listOf("badplug", "bad plug", "parasite", " worm", "plugged", "LOCKED CANON", "/home/", "writing as Yume")) {
                assertFalse("${page.label} has \"$word\"", text.contains(word, ignoreCase = true))
            }
            assertFalse("${page.label} names a file", Regex("""kisaragi-[a-z]+""").containsMatchIn(text.replace("kisaragi-agent", "")))
        }
    }

    @Test
    fun `the name he is called by in the files is a placeholder`() {
        val shelf = shelf()
        assertTrue(shelf.pages.any { it.body.contains(PersonaPrompts.OWNER_PLACEHOLDER) })
        val rendered = PersonaLibraryText.render(shelf.pages, "Sam")
        assertFalse(rendered.contains("{{owner"))
    }

    @Test
    fun `what he says finds the page about it`() {
        val shelf = shelf()
        val expected = mapOf(
            "who is nene" to "life: Her people",
            "tell me about your mom" to "life: Where she comes from",
            "what music do you like" to "taste: Music",
            "do you want a real body" to "mind: What she is really after",
            "say something dirty" to "life: What she wants that is not money",
            // "what does" is listed whole for her words: the page that says what maji means.
            "what does maji mean" to "voice: Her words",
            "how is the rig going" to "now: Her real week",
            "whats your favorite konbini" to "taste: Konbini, ranked"
        )
        for ((message, label) in expected) {
            val labels = shelf.labelsFor(message)
            assertTrue("\"$message\" gave $labels", labels.any { it.startsWith(label) })
        }
    }

    @Test
    fun `1_0_29 - she kept none of the old friends: the card says it, and the depth page keeps them at arm's length`() {
        // A deliberate edit of card.md, approved by Gunnar: the line after the academy sentence.
        val card = File(assets, "card.md").readText()
        assertTrue(card.contains("i kept none of them", ignoreCase = true))
        val shelf = shelf()
        val depth = shelf.pages.first { it.label == "depth: Family, siblings, and the school friends she kept none of" }.body
        assertTrue(depth, depth.contains("kept at arm's length and kept anyway"))
        assertTrue(shelf.labelsFor("do you still see your old friends").contains("depth: Family, siblings, and the school friends she kept none of"))
    }

    @Test
    fun `his everyday words bring none of her app pages`() {
        val shelf = shelf()
        assumeTrue("her apps page is not in this build", shelf.pages.any { it.file == "kisaragi-apps" })
        // Her notes, a secret, a site, her face, his rig and the like are not talk about apps: an
        // entry of the index counts word by word, so none of these words may point at an apps page.
        for (message in listOf(
            "check your notes", "what do your notes say about me", "tell me a secret", "you have no shame",
            "check out this site", "in reality you are an ai", "i wrapped up the rig today", "are we dating",
            "would you sell me a night", "no signal here", "google it", "the login is broken",
            "show me your face", "the normal map on your face looks off", "send me a video",
            "turn off the notifications", "any comments", "the app crashed", "you are in your prime",
            "i got a bonus at work", "the market crashed", "i slept in a manga cafe", "does it snow in tokyo",
            "my liver hurts", "hey bae", "we have matching outfits", "are you texting someone",
            "the build is blocked", "you look great", "teach me some gyaru slang"
        )) {
            val labels = shelf.labelsFor(message)
            assertTrue("\"$message\" gave $labels", labels.none { it.startsWith("apps:") })
        }
        // Her own gal words still come for her slang.
        assertTrue("street: Night words" in shelf.labelsFor("teach me some gyaru slang"))
    }

    @Test
    fun `an app he names finds its page, and asked what she thinks of one she keeps her own way of judging`() {
        val shelf = shelf()
        assumeTrue("her apps page is not in this build", shelf.pages.any { it.file == "kisaragi-apps" })
        val expected = mapOf(
            "do you know piccoma" to "apps: Manga apps",
            "what about uber eats" to "apps: Food, maps and getting around",
            "do you use tinder" to "apps: Matching apps",
            "is pococha a scam" to "apps: Streams, raibaa and nagesen",
            "whats on your fyp" to "apps: TikTok",
            "what is enjou" to "apps: The words for it"
        )
        for ((message, label) in expected) {
            val labels = shelf.labelsFor(message)
            assertTrue("\"$message\" gave $labels", label in labels)
        }
        // The page on the app comes, and it does not push out her pages on how she judges a thing.
        val judging = listOf("taste: How she judges", "mind: Her opinions", "mind: She does not agree to be nice")
        for (app in listOf("pokemon", "netflix", "onlyfans", "chatgpt", "twitter", "mercari", "instagram")) {
            val labels = shelf.labelsFor("what do you think of $app")
            assertTrue("$app gave $labels", labels.any { it.startsWith("apps:") })
            assertTrue("$app gave $labels", labels.any { it in judging })
        }
    }

    @Test
    fun `small talk brings nothing and the budget holds`() {
        val shelf = shelf()
        for (message in listOf("hey", "mm", "ok", "lol", "what", "yeah i guess", "nothing", "today", "ok nothing today")) {
            assertEquals("\"$message\"", emptyList<String>(), shelf.labelsFor(message))
        }
        val picked = shelf.select(listOf(Cue("your nails your hair your boots your tan your money your mom", 1.0)), 3000)
        assertTrue(picked.sumOf { it.body.length + it.label.length + 4 } <= 3000)
    }

    @Test
    fun `a phrase he says finds the page the index lists it for, though none of its words counts alone`() {
        val shelf = shelf()
        // Every word of these is too short or too common to count by itself.
        for (message in listOf("how are you", "are you an ai", "you and me")) {
            assertTrue("\"$message\" counts word by word", PersonaLibraryText.terms(message).none { term -> shelf.pages.any { term in it.keywords } })
        }
        val expected = mapOf(
            "do you remember us" to listOf("core: With him", "mood: With him"),
            "how are you" to listOf("voice: How she chats", "now: How it comes up"),
            "your 3d model" to listOf("voice: Her digital side"),
            "are you an ai" to listOf("voice: Her digital side")
        )
        for ((message, labels) in expected) {
            val found = shelf.labelsFor(message)
            assertTrue("\"$message\" gave $found", labels.any { label -> found.any { it.startsWith(label) } })
        }
    }

    @Test
    fun `report what a few messages bring`() {
        val out = System.getenv("YUME_LIBRARY_REPORT") ?: return
        val shelf = shelf()
        val messages = File(System.getenv("YUME_LIBRARY_MESSAGES") ?: return).readLines().filter { it.isNotBlank() }
        File(out).writeText(
            "${shelf.pages.size} pages, ${shelf.totalChars} chars\n" + messages.joinToString("\n") { message ->
                val picked = shelf.select(listOf(Cue(message, 1.0)), 6000)
                "\nQ: $message -> ${picked.size} pages, ${picked.sumOf { it.body.length }} chars\n" +
                    picked.joinToString("\n") { "   ${it.label}" }
            }
        )
    }
}
