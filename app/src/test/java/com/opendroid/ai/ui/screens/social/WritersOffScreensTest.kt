package com.opendroid.ai.ui.screens.social

import com.opendroid.ai.social.domain.model.CommentReplyStatus
import com.opendroid.ai.social.domain.model.SocialComment
import com.opendroid.ai.social.domain.model.SocialPlatform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * While she is on, the Social screens say that posts and replies are written by him or by
 * her, in place of the composer's writing controls, the reply drafts and the campaign
 * generator; and a writer refused on a tap says the same, rather than failing quietly.
 */
class WritersOffScreensTest {

    private val main = File("src/main/java/com/opendroid/ai")
    private fun source(path: String) = File(main, path).readText()

    @Test
    fun `the social screen hands whether she is on to the three tabs that write`() {
        val screen = source("ui/screens/SocialScreen.kt")
        assertTrue(screen.contains("val writersOff by viewModel.writersOff.collectAsState()"))
        assertEquals(3, Regex("""writersOff = writersOff""").findAll(screen).count())
    }

    @Test
    fun `each of those tabs shows the notice in place of its writer`() {
        val content = source("ui/screens/social/SocialContentTab.kt")
        assertTrue(content.contains("if (writersOff) {\n                        WritersOffNotice()"))
        // Shorten, Expand, Add CTA and Make Excited are writers; taking hashtags out is not.
        assertEquals(4, Regex("""if \(!writersOff\) item \{""").findAll(content).count())

        val comments = source("ui/screens/social/SocialCommentsTab.kt")
        assertTrue(comments.contains("WritersOffNotice()"))
        assertTrue(comments.contains("if (writersOff) {\n                                // Nothing drafts a reply while she is on"))

        val campaigns = source("ui/screens/social/SocialCampaignsTab.kt")
        assertTrue(campaigns.contains("item { WritersOffNotice() }"))
        assertTrue(campaigns.contains("if (showCreateDialog && !writersOff) {"))
    }

    @Test
    fun `while she is on, a reply the engine drafted earlier is not offered as his`() {
        val drafted = SocialComment(
            id = "c1",
            platformCommentId = "x-1",
            postId = null,
            platform = SocialPlatform.X,
            authorName = "Aoi",
            content = "When is the next release?",
            suggestedReply = "Thanks! OpenDroid v1.1 is coming soon",
            replyStatus = CommentReplyStatus.SUGGESTED
        )

        // She is on: the box under "Your Reply" starts empty, and the card does not read as suggested.
        assertEquals("", CommentReplyBox.startingText(drafted, writersOff = true))
        assertEquals(CommentReplyStatus.NONE, CommentReplyBox.shownStatus(drafted.replyStatus, writersOff = true))
        assertEquals(CommentReplyStatus.REPLIED, CommentReplyBox.shownStatus(CommentReplyStatus.REPLIED, writersOff = true))
        // She is off: the card is stock, the draft in the box.
        assertEquals("Thanks! OpenDroid v1.1 is coming soon", CommentReplyBox.startingText(drafted, writersOff = false))
        assertEquals(CommentReplyStatus.SUGGESTED, CommentReplyBox.shownStatus(drafted.replyStatus, writersOff = false))

        // The card asks for both, and starts again when she is found to be on after it was drawn.
        val comments = source("ui/screens/social/SocialCommentsTab.kt")
        assertTrue(comments.contains("var replyText by remember(comment.id, writersOff) {\n        mutableStateOf(CommentReplyBox.startingText(comment, writersOff))"))
        assertTrue(comments.contains("CommentStatusBadge(CommentReplyBox.shownStatus(comment.replyStatus, writersOff))"))
        assertFalse(comments.contains("mutableStateOf(comment.suggestedReply"))
    }

    @Test
    fun `a refused writer is told on the screen with the plain line`() {
        val viewModel = source("ui/viewmodel/SocialViewModel.kt")
        assertEquals(3, Regex("""_statusMessage\.value = SocialWriters\.REFUSAL""").findAll(viewModel).count())
        for (writer in listOf("contentComposer.shorten(", "contentComposer.expand(", "contentComposer.changeTone(", "contentComposer.addCta(", "commentReplyEngine.generateReply(")) {
            assertTrue(writer, viewModel.contains("written { $writer"))
        }
    }
}
