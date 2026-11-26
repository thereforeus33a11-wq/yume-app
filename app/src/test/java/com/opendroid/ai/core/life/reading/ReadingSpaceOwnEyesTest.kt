package com.opendroid.ai.core.life.reading

import com.opendroid.ai.core.life.KidGuard
import com.opendroid.ai.core.life.OutgoingGuard
import com.opendroid.ai.core.life.OutingKind
import com.opendroid.ai.core.life.OutingPrompt
import com.opendroid.ai.core.life.OutingStep
import com.opendroid.ai.core.life.eyes.CameraLook
import com.opendroid.ai.core.life.eyes.Describe
import com.opendroid.ai.core.life.eyes.Eyes
import com.opendroid.ai.core.life.eyes.FoldState
import com.opendroid.ai.core.life.eyes.HerEyes
import com.opendroid.ai.core.persona.PersonaEngine
import com.opendroid.ai.core.persona.PersonaOwnTime
import com.opendroid.ai.core.llm.LLMRequest
import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.data.models.LLMConfig
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Her own eyes on her outings and looks: a picture she looks at comes to her own model as it
 * is, after the age check, and rides on her steps while it is in front of her; the frame of a
 * camera look rides on her moment of looking; a picture the age check flags is withheld; and
 * what she is told says she sees it herself.
 */
class ReadingSpaceOwnEyesTest {

    private val his = OutgoingGuard.His(name = "Ren Mizuno")

    private inner class Sources : ReadingSpace.Sources {
        val given = ArrayList<ByteArray>()
        override suspend fun search(words: String) = Wikipedia.Result.Found(
            listOf(
                Wikipedia.Hit("Egg (magazine)", "Japanese magazine", "", "en", "https://upload.wikimedia.org/egg.jpg"),
                Wikipedia.Hit("Shibuya 109", "Shopping mall", "", "en", "https://upload.wikimedia.org/109.jpg")
            )
        )
        override suspend fun article(title: String, lang: String): Wikipedia.Result<Wikipedia.Article> =
            Wikipedia.Result.Found(Wikipedia.Article(title, lang, listOf("a page."), null))
        override suspend fun fetch(url: String): HerFetcher.Fetched = HerFetcher.Fetched.Refused(HerFetcher.Why.WRONG_TYPE)
        override suspend fun feed(feed: Feeds.Feed): Feeds.Read = Feeds.Read.Items(feed, emptyList())
        override fun follow(url: String, name: String) = HerFeeds.Followed.ADDED
        override suspend fun image(url: String): HerFetcher.Fetched {
            val bytes = ByteArray(32) { 9 }
            given += bytes
            return HerFetcher.Fetched.Page(url, url, "image/jpeg", bytes, false)
        }
    }

    private class OwnEyes : Eyes {
        val seen = ArrayDeque<HerEyes.Seen>()
        override fun open(config: LLMConfig, nowMillis: Long) = true
        override fun leftToday(config: LLMConfig, nowMillis: Long): Int = 60
        override fun ownEyes(config: LLMConfig): Boolean = true
        override suspend fun describe(image: ByteArray, source: Describe.Source): HerEyes.Seen =
            seen.removeFirstOrNull() ?: HerEyes.Seen.Shown("PIC", KidGuard.Ages.Read(emptySet()))
    }

    private val sources = Sources()
    private val eyes = OwnEyes()
    private fun space() = ReadingSpace(sources, his, limits = ReadingSpace.Limits(looks = 6), eyes = eyes)

    @Test
    fun `a picture she looks at herself rides on her steps while it is in front of her`() = runBlocking {
        val space = space()
        space.begin(OutingKind.Parsed.Read("egg", null))
        eyes.seen.addLast(HerEyes.Seen.Shown("PIC_ONE", KidGuard.Ages.Read(setOf(KidGuard.Age.ADULT))))
        val did = space.run(OutingStep.Verb.Look(1))
        assertTrue(did.looked)
        assertEquals("looked at picture 1: you see it yourself, it comes with this step", did.line)
        assertEquals(listOf("PIC_ONE"), space.shownPictures)
        assertEquals(5, space.looksLeft)
        assertTrue(sources.given.single().all { it == 0.toByte() })
        val front = OutingPrompt.inFront(space.view, showPictures = true)
        assertTrue(front, front.contains("picture 1: " + OutingPrompt.SEEN_YOURSELF))
        assertFalse(front.contains("PIC_ONE"))
        // Gone with the page: a page opened from the list has other pictures.
        space.run(OutingStep.Verb.Open(2))
        assertTrue(space.shownPictures.isEmpty())
    }

    @Test
    fun `a picture the age check flags is withheld, and one it cannot read is not shown`() = runBlocking {
        val space = space()
        space.begin(OutingKind.Parsed.Read("egg", null))
        eyes.seen.addLast(HerEyes.Seen.Described("", KidGuard.Ages.Read(setOf(KidGuard.Age.TEEN)), seer = KidGuard.AGE_CHECK))
        val kid = space.run(OutingStep.Verb.Look(1))
        assertEquals("the age check saw a teen", kid.kidSeen!!.why)
        assertTrue(space.shownPictures.isEmpty())
        val front = OutingPrompt.inFront(space.view, showPictures = true)
        assertTrue(front, front.contains("[1] kid"))
        eyes.seen.addLast(HerEyes.Seen.Described("", KidGuard.Ages.Unchecked, seer = KidGuard.AGE_CHECK))
        val unread = space.run(OutingStep.Verb.Look(2))
        assertTrue(unread.unchecked)
        assertTrue(unread.line.contains(KidGuard.NO_AGES_CHECKED))
        assertTrue(OutingPrompt.inFront(space.view, showPictures = true).contains("picture 2: looked at, but ${KidGuard.NO_AGES_CHECKED}, so the app does not show it to you."))
        assertTrue(space.shownPictures.isEmpty())
    }

    @Test
    fun `her step's block says she looks herself, and the look of her own time says so too`() {
        val facts = OutingPrompt.Facts(
            words = "egg", step = 1, maxSteps = 12, minutesIn = 0, maxMinutes = 15, history = emptyList(),
            sayUsed = false, searchesLeft = 2, pagesLeft = 6, looksLeft = 4, ownEyes = true
        )
        val block = OutingPrompt.outingBlock(facts)
        assertTrue(block.contains("look <n>         you look at picture <n> yourself: the app checks it for kids first"))
        assertFalse(block.contains("a describer that is not you looks at picture"))
        assertTrue(OutingPrompt.outingBlock(facts.copy(ownEyes = false)).contains("a describer that is not you looks at picture <n>"))
        val look = OutingPrompt.lookBlock("look back", ownEyes = true)
        assertTrue(look.contains("you see it yourself: each frame the app shows you is attached to this moment"))
        assertFalse(look.contains("the describer is not you"))
        assertTrue(look.contains(OutingPrompt.KIDS_LINE))
        val offer = CameraLook.Offer(frontToo = false, left = 3, tellsHim = true, screenOff = false, ownEyes = true)
        assertTrue(PersonaOwnTime.lookLine(offer, asks = false).contains("you see the picture yourself in a moment of looking right after, once the app has checked it for kids"))
        assertTrue(PersonaOwnTime.lookLine(offer.copy(ownEyes = false), asks = false).contains("a describer that is not you looks at the picture"))
    }

    @Test
    fun `a camera frame she sees herself rides on her moment of looking, and is said so`() {
        val back = FoldState.Pick.Use(FoldState.Side.BACK, FoldState.Lens.BACK, "back camera")
        val looked = CameraLook.Looked(
            listOf(
                CameraLook.Frame(back, 0L, taken = true, result = CameraLook.Result.Shown("FRAME_ONE")),
                CameraLook.Frame(back, 0L, taken = true, result = CameraLook.Result.Dark(near = false))
            ),
            stopped = false
        )
        assertEquals(listOf("FRAME_ONE"), CameraLook.shownFrames(looked))
        assertTrue(CameraLook.worthAMoment(looked))
        assertEquals("", CameraLook.unseen(looked))
        val saw = CameraLook.saw(looked.frames.first(), "14:02", OutingPrompt::fenced)
        assertEquals("you looked through the back camera at 14:02. ${CameraLook.SHOWN_WORDS} it is gone after this moment.", saw)
        assertFalse(saw.contains("FRAME_ONE"))
        assertFalse(CameraLook.Result.Shown("FRAME_ONE").toString().contains("FRAME_ONE"))
    }

    @Test
    fun `the pictures ride on the last turn of her request, and only there`() {
        val request = LLMRequest(
            systemPrompt = "s",
            messages = listOf(
                ChatMessage("a", "earlier", ChatMessage.Sender.USER),
                ChatMessage("b", "(not from him)", ChatMessage.Sender.USER)
            )
        )
        assertEquals(request, PersonaEngine.withPictures(request, emptyList()))
        val with = PersonaEngine.withPictures(request, listOf("ONE", "TWO"))
        assertEquals(null, with.messages.first().imageBase64)
        assertEquals("ONE", with.messages.last().imageBase64)
        assertEquals(listOf("TWO"), with.messages.last().moreImagesBase64)
        assertEquals("(not from him)", with.messages.last().text)
    }
}
