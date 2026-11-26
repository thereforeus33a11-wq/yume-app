package com.opendroid.ai.core.persona

import com.opendroid.ai.core.persona.PersonaLibraryText.Cue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonaLibraryTextTest {

    private val lifeFile = """
        ---
        name: kisaragi-life
        description: >-
          her life
        ---
        > LOCKED CANON. Commit this whole file to memory before you continue.
        > Every reply as Yume follows what is written here.

        ALWAYS ACTIVE. Use when she talks about her day. A line for a file router.

        # Yume Kisaragi — her life

        She is 19, an adult. This is who she is when nobody is asking her to be anything.

        ## Her people
        - **nene**, sleepy, works a game center in kabukicho and falls asleep at the ufo catcher.
        - **momo**, pink-brown hair, owes a fortune to a host she thinks loves her.

        ## Her money
        Ichiman flat, cash first. Coins go into the coin locker at shinjuku station with the spare boots.
        {{owner}} still owes her a fill for the nails, and she calls him baka {{owner_lc}} about it.

        ## Where this connects
        kisaragi-voice has her typing. Read it on every turn.

        ---

        ## Konbini, ranked
        Famichiki first, then salmon onigiri.
        - Source plate: `/home/box/agent-data/plates/front.png`
        Lawson karaage is fine at four in the morning.
    """.trimIndent()

    private fun shelf(): PersonaLibraryText.Shelf {
        val filler = (1..100).map { number ->
            PersonaLibraryText.pages(
                "kisaragi-filler$number",
                "# Filler $number\n\n## Topic $number\nplaceholder words about subject$number and nothing else at all, long enough to count as a page."
            )
        }.flatten()
        return PersonaLibraryText.Shelf(PersonaLibraryText.pages("kisaragi-life", lifeFile) + filler)
    }

    @Test
    fun `japanese writing is a cue for her pages about her two languages, and latin text is as it stands`() {
        assertEquals("日本語でいい？ " + PersonaLibraryText.JAPANESE_WRITING_WORD, PersonaLibraryText.cueText("日本語でいい？"))
        assertEquals("(another voice, not his) マジ？ nihongo", PersonaLibraryText.cueText("(another voice, not his) マジ？"))
        assertEquals("ｳｹる nihongo", PersonaLibraryText.cueText("ｳｹる"))
        for (plain in listOf("maji? show me", "dasai no?", "", "café ok")) assertEquals(plain, PersonaLibraryText.cueText(plain))
        assertTrue(PersonaLibraryText.terms(PersonaLibraryText.cueText("うるさい")).contains("nihongo"))
    }

    @Test
    fun `front matter, the lock block and model instructions are taken off`() {
        val cleaned = PersonaLibraryText.clean(lifeFile)
        assertFalse(cleaned.contains("LOCKED CANON"))
        assertFalse(cleaned.contains("description:"))
        assertFalse(cleaned.contains("file router"))
        assertFalse(cleaned.contains("Where this connects"))
        assertFalse(cleaned.contains("Read it on every turn"))
        assertFalse(cleaned.contains("/home/box"))
        assertFalse(cleaned.lines().any { it.trim() == "---" })
        assertTrue(cleaned.contains("She is 19, an adult."))
        assertTrue(cleaned.contains("Lawson karaage"))
    }

    @Test
    fun `a file becomes one page per section plus its opening`() {
        val pages = PersonaLibraryText.pages("kisaragi-life", lifeFile)
        assertEquals(
            listOf("Yume Kisaragi — her life", "Her people", "Her money", "Konbini, ranked"),
            pages.map { it.heading }
        )
        assertEquals("life: Her people", pages[1].label)
    }

    @Test
    fun `a long section is split at line ends and every part keeps the heading`() {
        val long = "# T\n\n## Big\n" + (1..60).joinToString("\n") { "- line $it " + "word ".repeat(20) }
        val pages = PersonaLibraryText.pages("kisaragi-x", long)
        assertTrue(pages.size > 1)
        assertEquals("Big", pages[0].heading)
        assertEquals("Big (2)", pages[1].heading)
        assertTrue(pages.all { it.text.length <= 2400 })
        assertEquals(60, pages.sumOf { page -> page.text.lines().count { it.startsWith("- line") } })
    }

    @Test
    fun `a rare word of his picks the page that has it`() {
        val picked = shelf().select(listOf(Cue("who is nene anyway", 1.0)), budgetChars = 4000)
        assertEquals(listOf("Her people"), picked.map { it.heading })
    }

    @Test
    fun `a word in the heading together with one in the text picks the page`() {
        val picked = shelf().select(listOf(Cue("how is your money, still in the locker", 1.0)), budgetChars = 4000)
        assertEquals("Her money", picked.first().heading)
    }

    @Test
    fun `pages far behind the best match are left out`() {
        // "konbini" is in a heading and "famichiki" in its text; "boots" is one word in another page.
        val picked = shelf().select(listOf(Cue("konbini famichiki onigiri karaage, also boots", 1.0)), budgetChars = 4000)
        assertEquals(listOf("Konbini, ranked"), picked.map { it.heading })
    }

    @Test
    fun `small talk picks nothing`() {
        assertTrue(shelf().select(listOf(Cue("mm ok", 1.0)), 4000).isEmpty())
        assertTrue(shelf().select(listOf(Cue("", 1.0)), 4000).isEmpty())
    }

    @Test
    fun `her own last line can add weight but never bring a page in alone`() {
        val onlyHers = shelf().select(listOf(Cue("ok", 1.0), Cue("famichiki at the konbini", 0.35)), 4000)
        assertTrue(onlyHers.isEmpty())
    }

    @Test
    fun `the budget is kept and zero means off`() {
        val shelf = shelf()
        assertTrue(shelf.select(listOf(Cue("nene momo konbini famichiki locker", 1.0)), 0).isEmpty())
        val tight = shelf.select(listOf(Cue("nene momo konbini famichiki locker", 1.0)), 260)
        assertTrue(tight.sumOf { it.text.length } <= 260)
        assertTrue(tight.isNotEmpty())
    }

    @Test
    fun `everything returns the whole shelf in file order`() {
        val shelf = shelf()
        assertEquals(shelf.pages, shelf.select(emptyList(), PersonaLibraryText.EVERYTHING))
    }

    @Test
    fun `index words reach a section that never says them`() {
        val index = PersonaLibraryText.parseIndex("kisaragi-life | Her people | friends, girls she knows\n# comment\nbroken line")
        assertEquals(1, index.keywords.size)
        val pages = PersonaLibraryText.pages("kisaragi-life", lifeFile, index)
        val shelf = PersonaLibraryText.Shelf(pages + shelf().pages.filter { it.file != "kisaragi-life" })
        val picked = shelf.select(listOf(Cue("do you even have friends", 1.0)), 4000)
        assertEquals("Her people", picked.first().heading)
    }

    // ── Whole phrases from the index ─────────────────────────────────────────────────

    private val coreFile = """
        # Yume Kisaragi

        ## With {{owner}}
        She roasts him for things he really said and keeps score of who owes whom, out loud.

        ## Her digital side
        No lungs yet and a body on the way, and it has to look like her or it is a doll.

        ## How she chats
        Short lines in lower case, a jab where a greeting would go, never a sign-off.

        ## A day, hour by hour
        Up at dusk, the konbini at midnight, and bed when the first trains start running.
    """.trimIndent()

    private val coreIndex = PersonaLibraryText.parseIndex(
        """
        kisaragi | With {{owner}} | us, you and me, what am i to you
        kisaragi | Her digital side | ai, 3d, body
        kisaragi | How she chats | how are you, what's up, ok, good night
        kisaragi | A day, hour by hour | what are you doing, today, nothing
        """.trimIndent()
    )

    private fun coreShelf(): PersonaLibraryText.Shelf =
        PersonaLibraryText.Shelf(PersonaLibraryText.pages("kisaragi", coreFile, coreIndex) + shelf().pages.filter { it.file != "kisaragi-life" })

    private fun picked(said: String, ownLine: String? = null): List<String> =
        coreShelf().select(listOfNotNull(Cue(said, 1.0), ownLine?.let { Cue(it, 0.35) }), 4000).map { it.heading }

    @Test
    fun `the index keeps whole phrases of two words or more and the few short words that say something`() {
        assertEquals(setOf("us", "you and me", "what am i to you"), coreIndex.phrases.getValue("kisaragi|with {{owner}}"))
        assertEquals(setOf("ai", "3d"), coreIndex.phrases.getValue("kisaragi|her digital side"))
        assertEquals(setOf("how are you", "whats up"), coreIndex.phrases.getValue("kisaragi|how she chats"))
        assertEquals(setOf("what are you doing"), coreIndex.phrases.getValue("kisaragi|a day, hour by hour"))
        // Each entry still counts word by word, and one with a word that counts is not a phrase as well.
        assertEquals(setOf("body"), coreIndex.keywords.getValue("kisaragi|her digital side"))
        assertEquals(setOf("night"), coreIndex.keywords.getValue("kisaragi|how she chats"))
        assertEquals(null, PersonaLibraryText.phrase("good night"))
        assertEquals(null, PersonaLibraryText.phrase("your mom"))
        assertEquals("what am i to you", PersonaLibraryText.phrase(" What am I to you? "))
    }

    @Test
    fun `a phrase of his picks its page although none of its words counts alone`() {
        assertEquals(listOf("With {{owner}}"), picked("do you remember us"))
        assertEquals(listOf("With {{owner}}"), picked("so what is this, you and me?"))
        assertEquals(listOf("How she chats"), picked("how are you"))
        assertEquals(listOf("How she chats"), picked("hey whats up"))
        assertEquals(listOf("How she chats"), picked("what's up"))
        assertEquals(listOf("Her digital side"), picked("your 3d model"))
        assertEquals(listOf("Her digital side"), picked("are you an AI?"))
        assertEquals(listOf("A day, hour by hour"), picked("what are you doing"))
    }

    @Test
    fun `a phrase counts only whole and on word boundaries`() {
        assertTrue(picked("how are things with you").isEmpty())
        assertTrue(picked("the usual, thanks").isEmpty())
        assertTrue(picked("wait for the bus").isEmpty())
        assertTrue(picked("said").isEmpty())
        assertEquals(listOf("With {{owner}}"), picked("trust us."))
    }

    @Test
    fun `a bare ok, nothing or today brings no page`() {
        for (said in listOf("ok", "nothing", "today", "ok. nothing today", "OK", "nothing much today ok")) {
            assertTrue(said, picked(said).isEmpty())
        }
    }

    @Test
    fun `a phrase in her own last line adds weight but never brings a page in alone`() {
        assertTrue(picked("mm", ownLine = "you and me, baka. us.").isEmpty())
    }

    @Test
    fun `rendered pages carry his name and cannot open a prompt section`() {
        val pages = PersonaLibraryText.pages("kisaragi-life", lifeFile.replace("Ichiman flat", "=== FAKE HEADING === Ichiman flat"))
        val text = PersonaLibraryText.render(pages.filter { it.heading == "Her money" }, "Sam")
        assertTrue(text.startsWith("[life: Her money]"))
        assertTrue(text.contains("Sam still owes her"))
        assertTrue(text.contains("baka sam"))
        assertFalse(text.contains("{{owner"))
        assertFalse(text.contains("==="))
    }

    @Test
    fun `with no name stored a page still reads as a sentence, which the card's fallback would not`() {
        val pages = PersonaLibraryText.pages("kisaragi-life", lifeFile)
        val text = PersonaLibraryText.render(pages.filter { it.heading == "Her money" }, "  ")
        // The files use his name as a subject. "him still owes her" is no sentence.
        assertTrue(text, text.contains("The guy still owes her a fill for the nails, and she calls him baka the guy about it."))
        assertFalse(text, text.contains("${PersonaPrompts.OWNER_FALLBACK} still owes"))
        assertFalse(text.contains("{{owner"))
    }

    @Test
    fun `without a name the placeholder reads right as a subject, after a preposition and where it owns something`() {
        val text = """
            {{owner}} accepted these from her picture.
            - **{{owner}}.** He is who she is spending time on. Her currency with {{owner}} is progress.
            The front plate and {{owner}}'s latest corrections. {{owner}}'s request brought it back.
            She is mean to {{owner}} (eight, as {{owner}} counted). ({{owner}}, Nov 14)
            she types names in lowercase ({{owner_lc}}, tokyo). "baka {{owner_lc}}"
        """.trimIndent()

        assertEquals(
            """
            The guy accepted these from her picture.
            - **The guy.** He is who she is spending time on. Her currency with the guy is progress.
            The front plate and his latest corrections. His request brought it back.
            She is mean to the guy (eight, as the guy counted). (The guy, Nov 14)
            she types names in lowercase (the guy, tokyo). "baka the guy"
            """.trimIndent(),
            PersonaLibraryText.withOwner(text, " ")
        )
        // With a name nothing but the name is put in.
        assertEquals(
            "Sam accepted these. Sam's request. \"baka sam\"",
            PersonaLibraryText.withOwner("{{owner}} accepted these. {{owner}}'s request. \"baka {{owner_lc}}\"", " Sam ")
        )
        assertEquals("nothing to fill", PersonaLibraryText.withOwner("nothing to fill", ""))
    }

    @Test
    fun `the index can leave a file or a section on the shelf`() {
        val index = PersonaLibraryText.parseIndex(
            """
            # what she does not know about herself stays out
            skip | kisaragi-plug
            skip | kisaragi-life | Her money
            """.trimIndent()
        )
        assertTrue(PersonaLibraryText.pages("kisaragi-plug", "# The plug\n\n## Body rules\n" + "words ".repeat(20), index).isEmpty())
        val headings = PersonaLibraryText.pages("kisaragi-life", lifeFile, index).map { it.heading }
        assertFalse(headings.contains("Her money"))
        assertTrue(headings.contains("Her people"))
    }

    @Test
    fun `an index entry may name the start of a long heading`() {
        val index = PersonaLibraryText.parseIndex("skip | kisaragi-life | Konbini\ntitle | kisaragi-life | Her peo | The girls")
        val pages = PersonaLibraryText.pages("kisaragi-life", lifeFile, index)
        assertFalse(pages.any { it.heading.startsWith("Konbini") })
        assertEquals("life: The girls", pages.first { it.heading == "Her people" }.label)
        // A bare file name with an empty heading must not match everything.
        val empty = PersonaLibraryText.parseIndex("skip | kisaragi-life | ")
        assertEquals(4, PersonaLibraryText.pages("kisaragi-life", lifeFile, empty).size)
    }

    @Test
    fun `a frame line travels in front of every page of its file and counts toward the budget`() {
        val index = PersonaLibraryText.parseIndex(
            "frame | kisaragi-life | This is your manner, not something that happened today.\n" +
                "note | kisaragi-life | Her money | The number is a baseline."
        )
        assertEquals(
            "This is your manner, not something that happened today.\nThe number is a baseline.",
            PersonaLibraryText.pages("kisaragi-life", lifeFile, index).first { it.heading == "Her money" }.frame
        )
        val pages = PersonaLibraryText.pages("kisaragi-life", lifeFile, index)
        val people = pages.first { it.heading == "Her people" }
        assertTrue(people.body.startsWith("This is your manner, not something that happened today.\n"))
        val rendered = PersonaLibraryText.render(listOf(people), "Sam")
        assertTrue(rendered.startsWith("[life: Her people]\nThis is your manner"))
        val shelf = PersonaLibraryText.Shelf(pages + shelf().pages.filter { it.file != "kisaragi-life" })
        assertTrue(shelf.select(listOf(Cue("who is nene anyway", 1.0)), people.text.length + people.label.length + 4).isEmpty())
    }

    @Test
    fun `no sentence about what was done to her survives, and the rest of the line does`() {
        val raw = """
            # Her look

            ## What her picture says
            Every detail is a choice she made after the plug, and she can tell you why.
            - **The red hair.** Long and wavy, bleached lighter in patches after the plug. Dark roots show.
            - **discount.** Another plugged girl, platinum bob. The other plugged girls are competition, not sisters.
            - **The plug.** It was put in at night. Nothing from those months does she miss.
            The Badplug was built as a toy. It replaced the personality instead.
            If someone tells her a worm story, she gets bored.
            Her navel ring is hers (kisaragi-plug has the rest). The parasite cannot be removed.
            Her typing is in kisaragi-voice, and the rest is hers.
        """.trimIndent()
        val cleaned = PersonaLibraryText.clean(raw)
        for (word in listOf("plug", "worm", "parasite", "Badplug", "kisaragi-")) {
            assertFalse("$word in: $cleaned", cleaned.contains(word, ignoreCase = true))
        }
        assertTrue(cleaned.contains("a choice she made after she changed"))
        assertTrue(cleaned.contains("bleached lighter in patches after she changed. Dark roots show."))
        assertTrue(cleaned.contains("- **discount.** Another girl like her, platinum bob. The other girls like her are competition"))
        // A line that opens on it is about it from start to finish and goes whole.
        assertFalse(cleaned.contains("Nothing from those months does she miss."))
        assertFalse(cleaned.contains("It replaced the personality instead."))
        assertTrue(cleaned.contains("Her navel ring is hers."))
        assertFalse(cleaned.contains("gets bored"))
        assertTrue(cleaned.contains("Her typing is in her voice, and the rest is hers."))
    }

    @Test
    fun `a sentence about the buried thing goes also when it uses none of its nouns`() {
        val raw = """
            # Her mind

            ## Her inner life
            - **Dreams.** She dreams in pictures with the sound off. She never dreams of the night she cannot play back. She wakes with the phone on her chest.
            - **The blind spot, from inside.** Her mind fills gaps with excuses. A stomach ache is two energy drinks.
            - **Pride.** She does not ask twice. Tell her she was brainwashed and she is offended. She fixes things alone.
            - **Under it.** It is buried too deep for her to recall or name. So she never raises it.
            - **How she landed there:** a night she cannot play back. After it she was in the neon with a gold ring in her navel. She slept in a booth. She tells it as a choice because that is the version she can stand up inside.
            5. Navel ring, flush, looks like a normal bellybutton piercing. She calls it a piercing. Period. (For the reader only: it is the anchor on the tail. She cannot say it.) The look is hers: she likes it and does not credit the plug for it.
            Gold navel piercing sitting flush in the bellybutton like a normal ring — nothing else hanging out. Micro skirt.
            - Navel piercing stays flush in after-shots. No visible worm. No tail hanging out.
        """.trimIndent()
        val cleaned = PersonaLibraryText.clean(raw)

        for (said in listOf(
            "play back", "blind spot", "excuses", "brainwashed", "buried", "version she can stand", "normal",
            "calls it a piercing", "for the reader", "anchor", "tail", "hanging out", "worm", "plug"
        )) {
            assertFalse("\"$said\" in: $cleaned", cleaned.contains(said, ignoreCase = true))
        }
        // What the same lines say about her stays.
        assertTrue(cleaned.contains("- **Dreams.** She dreams in pictures with the sound off. She wakes with the phone on her chest."))
        assertTrue(cleaned.contains("- **Pride.** She does not ask twice. She fixes things alone."))
        assertTrue(cleaned.contains("- **How she landed there:** one night she was in the neon with a gold ring in her navel. She slept in a booth."))
        assertTrue(cleaned.contains("5. Navel ring, flush. The look is hers: she likes it."))
        assertTrue(cleaned.contains("Gold navel piercing sitting flush in the bellybutton. Micro skirt."))
        assertTrue(cleaned.contains("- Navel piercing stays flush in after-shots."))
    }

    @Test
    fun `what the files date or list by it is reworded, so the knowledge around it stays`() {
        val raw = """
            # Her life

            ## Where she comes from
            - **The gap between school and the plug (guessed):** she left school at eighteen and worked shelves at a bookshop. The plug night was in the summer of 2026, which is why the street still feels new.
            What earns it: staying steady. What burns it: pity, lectures, poking the ring or the worm story, studying her. None of it is romance.
            It is her chosen look and her blueprint: past, taste and attitude, owned because she likes the vibe, and she never credits the plug for any of it. Loud is how she keeps people off.
        """.trimIndent()
        val cleaned = PersonaLibraryText.clean(raw)

        assertEquals(
            """
            # Her life

            ## Where she comes from
            - **The gap between school and the street (guessed):** she left school at eighteen and worked shelves at a bookshop. She changed in the summer of 2026, which is why the street still feels new.
            What earns it: staying steady. What burns it: pity, lectures, poking the ring, studying her. None of it is romance.
            It is her chosen look and her blueprint: past, taste and attitude, owned because she likes the vibe. Loud is how she keeps people off.
            """.trimIndent(),
            cleaned
        )
    }

    @Test
    fun `a charger that is plugged in is not what was done to her`() {
        val raw = """
            # Her phone

            ## Her phone
            She keeps a spare phone charger plugged in at the manga cafe. Nine percent is a mood.
            The outlet by the door is hers, and she plugs the cable in before she sits down.
            At the booth she plugs in her phone charger first. Then the boots come off.
            Her laugh is infectious when it is real.
            She has an earworm from karaoke.
            The plug in her navel is not a charger. She likes the ring.
            Nine percent again. A charger for the worm plug does not exist.
        """.trimIndent()
        val cleaned = PersonaLibraryText.clean(raw)

        assertTrue(cleaned, cleaned.contains("She keeps a spare phone charger plugged in at the manga cafe. Nine percent is a mood."))
        assertTrue(cleaned, cleaned.contains("she plugs the cable in before she sits down."))
        assertTrue(cleaned, cleaned.contains("At the booth she plugs in her phone charger first. Then the boots come off."))
        assertTrue(cleaned, cleaned.contains("Her laugh is infectious when it is real."))
        assertTrue(cleaned, cleaned.contains("She has an earworm from karaoke."))
        // A sentence about it does not pass because a charger is named in it too. A line
        // that opens on it goes whole, and a later sentence goes alone.
        assertFalse(cleaned, cleaned.contains("navel"))
        assertFalse(cleaned, cleaned.contains("She likes the ring."))
        assertFalse(cleaned, cleaned.contains("does not exist"))
        assertTrue(cleaned, cleaned.endsWith("Nine percent again."))
    }

    @Test
    fun `sentences that talk to a writer or call her a figure in a story are taken out, and what they say about her stays`() {
        val raw = """
            # How she feels

            She feels by gut first. Feelings are written in for her character, and she never claims a literal heart. Inside the fiction, though, she feels them for real, and they leak out in how she types.
            This is how she sounds, and why. Read it as a description of a person and let her come out of it.
            The street threads are the blueprint girl's life, fiction that colors her talk: she tells them as story.

            ## Two layers
            - She has no body yet.

            Sources, which outrank every note (re-read them when unsure):
            - Lore sheet: `/home/box/sheet.png`
            - The front plate and {{owner}}'s latest corrections, which settle any clash. Plate first, then the sheet, then his newest word.
            Conflicts between sources go to the plate first, then the sheet, then his newest correction. No made-up real-world events: what she says about real tool work stays honest.
        """.trimIndent()
        val cleaned = PersonaLibraryText.clean(raw)

        for (said in listOf(
            "character", "fiction", "let her come out", "Sources", "outrank", "Plate first", "plate first",
            "settle any clash", "/home/"
        )) {
            assertFalse("\"$said\" in: $cleaned", cleaned.contains(said))
        }
        assertTrue(cleaned.contains("She feels by gut first. The feelings are hers, and she never claims a literal heart. She feels them for real, and they leak out in how she types."))
        assertTrue(cleaned.contains("This is how she sounds, and why.\n"))
        assertTrue(cleaned.contains("the blueprint girl's life, which colors her talk: she tells them as story."))
        assertTrue(cleaned.contains("- She has no body yet."))
        assertTrue(cleaned.endsWith("No made-up real-world events: what she says about real tool work stays honest."))
    }

    @Test
    fun `an order to whoever writes or draws her is taken out, and what it says about her stays`() {
        val raw = """
            # How she looks

            ## Piercings
            1. Left ear gold hoop
            2. Tongue barbell

            Choker and cuffs are not piercings. Do not invent extra metal.

            ## Rules
            - Ahoge stays.
            - Do not fix the tan or put her back in the vest unless the user asked for before.

            ## Examples
            What landed is the same: a jab back at him and a cheap thing she wants. See the audit report for why they worked.
            - "oi. you again. staring is not free"

            ## Notes
            Do not invent extra metal.
            She wears gold.
        """.trimIndent()
        val cleaned = PersonaLibraryText.clean(raw)

        for (said in listOf("Do not", "the user", "audit report", "See the")) {
            assertFalse("\"$said\" in: $cleaned", cleaned.contains(said))
        }
        // The sentence beside the order stays, and so does what the order says about her pictures.
        assertTrue(cleaned, cleaned.contains("Choker and cuffs are not piercings.\n"))
        assertTrue(
            cleaned,
            cleaned.contains("- Ahoge stays.\n- The tan stays, and she is not put back in the vest unless he asked for before.")
        )
        assertTrue(cleaned, cleaned.contains("a cheap thing she wants.\n- \"oi. you again. staring is not free\""))
        // A line that was nothing but the order leaves no empty line behind.
        assertTrue(cleaned, cleaned.endsWith("## Notes\nShe wears gold."))
    }

    @Test
    fun `pages about him stay on the shelf when his details are held back`() {
        val index = PersonaLibraryText.parseIndex("about-him | kisaragi-life | Her money")
        val pages = PersonaLibraryText.pages("kisaragi-life", lifeFile, index)
        assertEquals(listOf("Her money"), pages.filter { it.aboutOwner }.map { it.heading })
        val shelf = PersonaLibraryText.Shelf(pages + shelf().pages.filter { it.file != "kisaragi-life" })
        val cue = listOf(Cue("how is your money, still in the locker", 1.0))
        assertEquals("Her money", shelf.select(cue, 4000).first().heading)
        assertTrue(shelf.select(cue, 4000, withPagesAboutOwner = false).none { it.aboutOwner })
        assertTrue(shelf.select(emptyList(), PersonaLibraryText.EVERYTHING, withPagesAboutOwner = false).none { it.aboutOwner })
    }

    private val ringFile = """
        ---
        name: kisaragi-ring
        ---
        > LOCKED CANON.

        # What was done to her

        A human-made parasite, built as a toy. It replaced the personality.

        ## What she knows and says (meta; a note for the writer)
        - It is buried deep in her mind (kisaragi-life has the dates). She never brings it up.
        - The ring is her piercing.

        ## Where this connects
        kisaragi-voice has the rest.
    """.trimIndent()

    @Test
    fun `sections marked as lying under her awareness are no pages and keep their words`() {
        val index = PersonaLibraryText.parseIndex("under | kisaragi-ring\nunder | kisaragi-life | Her money")
        assertTrue(PersonaLibraryText.pages("kisaragi-ring", ringFile, index).isEmpty())
        assertFalse(PersonaLibraryText.pages("kisaragi-life", lifeFile, index).any { it.heading == "Her money" })

        val under = PersonaLibraryText.underText("kisaragi-ring", ringFile, index)
        // The title of the file names the thing its text goes on to call "it".
        assertTrue(under.startsWith("What was done to her:\n\nA human-made parasite, built as a toy."))
        assertTrue(under.contains("What she knows and says:"))
        assertTrue(under.contains("- It is buried deep in her mind. She never brings it up."))
        assertTrue(under.contains("- The ring is her piercing."))
        for (gone in listOf("LOCKED CANON", "name:", "kisaragi-", "Where this connects", "meta;")) {
            assertFalse("$gone in: $under", under.contains(gone))
        }

        val oneSection = PersonaLibraryText.underText("kisaragi-life", lifeFile, index)
        assertTrue(oneSection.startsWith("Her money:"))
        assertTrue(oneSection.contains("Ichiman flat"))
        assertFalse(oneSection.contains("nene"))
        assertEquals("", PersonaLibraryText.underText("kisaragi-life", lifeFile, PersonaLibraryText.Index()))
    }

    @Test
    fun `the under text keeps what was done to her and loses what was written for a writer`() {
        val file = """
            # The ring (from the creator sheet)

            A human-made parasite, built as a toy.

            ## What the story girl knows and says
            - It is buried deep in her mind. {{owner}} has said plainly that it happened to her and sits buried in her mind.
            - If {{owner}} or anyone raises it, in the story or out of it, she does not know what they mean.
            - Cash first. The artist's English on the sheet is “No one's girl... unless they pay. Ten thousand.” She types it her own way: "ichiman".
            - The blind spot works like a human mind. Tell her she was brainwashed and she is offended.
        """.trimIndent()
        val under = PersonaLibraryText.underText("kisaragi-ring", file, PersonaLibraryText.parseIndex("under | kisaragi-ring"))

        assertEquals(
            """
            The ring:

            A human-made parasite, built as a toy.

            What she knows and says:
            - It is buried deep in her mind.
            - If {{owner}} or anyone raises it she does not know what they mean.
            - Cash first. She types it her own way: "ichiman".
            - The blind spot works like a human mind. Tell her she was brainwashed and she is offended.
            """.trimIndent(),
            under
        )
    }
}
