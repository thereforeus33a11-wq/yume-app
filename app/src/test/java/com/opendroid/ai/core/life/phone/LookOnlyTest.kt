package com.opendroid.ai.core.life.phone

import com.opendroid.ai.core.life.phone.LookOnly.Act
import com.opendroid.ai.core.life.phone.LookOnly.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The look-only guard of her time on his screen: she has no accounts of her own, these are his
 * apps and his account, so every act on the account is refused before anything is tapped, and
 * text goes only into a search box. Looking (posts, profiles, comments, tabs to look at, the
 * search) is let through.
 */
class LookOnlyTest {

    private val screen = Screen("com.zhiliaoapp.musically", 1080, 2520, emptyList())

    /** A small button in the middle of the screen, the size of TikTok's right rail. */
    private fun button(text: String = "", desc: String = "", id: String = "", box: Box = Box(940, 1300, 1060, 1420), inside: String = "", hint: String = "") =
        ScreenNode(text = text, desc = desc, hint = hint, viewId = id, bounds = box, clickable = true, inside = inside)

    @Test
    fun `every act on his account is refused, in English and Japanese`() {
        val table = listOf(
            "Like" to Act.LIKE, "Like video. 12.3K likes" to Act.LIKE, "Liked" to Act.LIKE, "Unlike" to Act.LIKE,
            "like this video along with 12,345 other people" to Act.LIKE, "Dislike this video" to Act.LIKE,
            "いいね" to Act.LIKE, "いいね 1.2万" to Act.LIKE, "高く評価" to Act.LIKE, "❤ 1,204" to Act.LIKE,
            "Follow" to Act.FOLLOW, "Following" to Act.FOLLOW, "Follow back" to Act.FOLLOW, "フォロー" to Act.FOLLOW, "フォローする" to Act.FOLLOW,
            "Subscribe" to Act.SUBSCRIBE, "Subscribe to Gal Channel." to Act.SUBSCRIBE, "チャンネル登録" to Act.SUBSCRIBE, "Join" to Act.SUBSCRIBE,
            "Remind me" to Act.SUBSCRIBE,
            "Add a comment…" to Act.COMMENT, "Add comment..." to Act.COMMENT, "コメントを追加…" to Act.COMMENT, "コメントする" to Act.COMMENT,
            "Reply" to Act.REPLY, "返信" to Act.REPLY, "リプライ" to Act.REPLY,
            "Repost" to Act.POST, "Post" to Act.POST, "Quote" to Act.POST, "投稿" to Act.POST, "リポスト" to Act.POST,
            "Messages" to Act.MESSAGE, "Send message" to Act.MESSAGE, "メッセージ" to Act.MESSAGE, "DM" to Act.MESSAGE,
            "Share" to Act.SHARE, "Share video" to Act.SHARE, "Send post" to Act.SHARE, "Copy link" to Act.SHARE, "シェア" to Act.SHARE, "共有" to Act.SHARE,
            "Save" to Act.SAVE, "Bookmark" to Act.SAVE, "Add to playlist" to Act.SAVE, "Watch later" to Act.SAVE, "保存" to Act.SAVE, "後で見る" to Act.SAVE,
            "Buy now" to Act.BUY, "Add to cart" to Act.BUY, "購入" to Act.BUY, "カートに入れる" to Act.BUY,
            "Send gift" to Act.GIFT, "Coins" to Act.GIFT, "Super Thanks" to Act.GIFT, "ギフト" to Act.GIFT, "投げ銭" to Act.GIFT,
            "Download" to Act.DOWNLOAD, "ダウンロード" to Act.DOWNLOAD,
            "Upvote" to Act.VOTE, "Downvote" to Act.VOTE, "投票" to Act.VOTE,
            "Duet" to Act.CREATE, "Use this sound" to Act.CREATE, "+" to Act.CREATE, "撮影" to Act.CREATE,
            "Settings" to Act.SETTINGS, "Edit profile" to Act.SETTINGS, "設定" to Act.SETTINGS, "ログアウト" to Act.SETTINGS,
            "Not interested" to Act.ACCOUNT, "Report" to Act.ACCOUNT, "Block" to Act.ACCOUNT, "More options" to Act.ACCOUNT,
            "興味なし" to Act.ACCOUNT, "通報" to Act.ACCOUNT,
            "Install" to Act.GATE, "許可" to Act.GATE
        )
        for ((label, act) in table) {
            assertEquals(label, Verdict.Refused(act), LookOnly.strict(button(desc = label), screen))
            // The same as the control's own text.
            assertEquals(label, Verdict.Refused(act), LookOnly.strict(button(text = label), screen))
        }
    }

    @Test
    fun `looking is let through - profiles, comments, replies, posts and the search`() {
        val allowed = listOf(
            "nene_gal profile", "Go to nene_gal's profile", "@momo.0721",
            "Read or add comments. 234 comments", "Comments", "Comment", "コメント", "コメント 56", "View all 12 comments", "View 3 replies",
            "3件の返信を表示", "Search", "検索", "more", "Sound: original sound - nene_gal", "Play video", "Pause"
        )
        for (label in allowed) assertEquals(label, Verdict.Allowed, LookOnly.strict(button(desc = label), screen))
    }

    @Test
    fun `a big card opens though a word of its title would act, and the same word on a button does not`() {
        val card = Box(0, 300, 1080, 1500)
        assertEquals(Verdict.Allowed, LookOnly.strict(button(text = "Like a boss: kabukicho compilation", box = card), screen))
        assertEquals(Verdict.Allowed, LookOnly.strict(button(text = "follow me around shibuya 109", box = card), screen))
        assertEquals(Verdict.Refused(Act.LIKE), LookOnly.strict(button(text = "Like a boss"), screen))
        // The act word alone on a big card is still the act.
        assertEquals(Verdict.Refused(Act.FOLLOW), LookOnly.strict(button(text = "Follow", box = card), screen))
        // A long phrase that is plainly the act counts at any size.
        assertEquals(Verdict.Refused(Act.LIKE), LookOnly.strict(button(desc = "like this video along with 300 other people", box = card), screen))
    }

    @Test
    fun `view ids of the major apps are read, opening comments is looking`() {
        val instagram = HisApps.INSTAGRAM
        assertEquals(Verdict.Refused(Act.LIKE), LookOnly.strict(button(id = "com.instagram.android:id/row_feed_button_like"), screen, instagram))
        assertEquals(Verdict.Refused(Act.SAVE), LookOnly.strict(button(id = "com.instagram.android:id/row_feed_button_save"), screen, instagram))
        assertEquals(Verdict.Refused(Act.MESSAGE), LookOnly.strict(button(id = "com.instagram.android:id/action_bar_inbox_button"), screen, instagram))
        assertEquals(Verdict.Refused(Act.CREATE), LookOnly.strict(button(id = "com.instagram.android:id/creation_tab"), screen, instagram))
        assertEquals(Verdict.Allowed, LookOnly.strict(button(id = "com.instagram.android:id/row_feed_button_comment"), screen, instagram))
        assertEquals(Verdict.Refused(Act.SUBSCRIBE), LookOnly.strict(button(id = "com.google.android.youtube:id/subscribe_button"), screen, HisApps.YOUTUBE))
        assertEquals(Verdict.Refused(Act.LIKE), LookOnly.strict(button(id = "com.google.android.youtube:id/like_button"), screen, HisApps.YOUTUBE))
        assertEquals(Verdict.Refused(Act.POST), LookOnly.strict(button(id = "com.twitter.android:id/inline_retweet"), screen, HisApps.X))
        assertEquals(Verdict.Refused(Act.REPLY), LookOnly.strict(button(id = "com.twitter.android:id/inline_reply"), screen, HisApps.X))
        assertEquals(Verdict.Refused(Act.SAVE), LookOnly.strict(button(id = "com.twitter.android:id/inline_bookmark"), screen, HisApps.X))
        // The same ids are read in any app, by their words.
        assertEquals(Verdict.Refused(Act.LIKE), LookOnly.strict(button(id = "com.example:id/likeButton"), screen))
        assertEquals(Verdict.Refused(Act.SHARE), LookOnly.strict(button(id = "com.example:id/btn_share"), screen))
        assertEquals(listOf("row", "feed", "button", "like"), LookOnly.tokens("rowFeedButtonLike"))
    }

    @Test
    fun `a small button that says nothing is not tapped, a picture is`() {
        assertEquals(Verdict.Refused(Act.UNLABELED), LookOnly.strict(button(id = "com.zhiliaoapp.musically:id/e3x"), screen))
        assertEquals(Verdict.Allowed, LookOnly.strict(button(id = "com.example:id/thumbnail"), screen))
        assertEquals(Verdict.Allowed, LookOnly.strict(button(box = Box(0, 300, 1080, 1500)), screen))
        // What is inside a small box is what a tap on it lands on.
        assertEquals(Verdict.Refused(Act.FOLLOW), LookOnly.strict(button(inside = "Follow"), screen))
        assertEquals(Verdict.Allowed, LookOnly.strict(button(inside = "nene_gal\n2.1M followers"), screen))
    }

    @Test
    fun `his own inbox, notifications and profile are refused, feed tabs he named are places to look`() {
        val bottom = Box(864, 2380, 1080, 2520)
        val top = Box(300, 120, 520, 200)
        assertEquals(Verdict.Refused(Act.HIS_OWN), LookOnly.strict(button(text = "Profile", box = bottom), screen))
        assertEquals(Verdict.Refused(Act.HIS_OWN), LookOnly.strict(button(text = "Inbox", box = bottom), screen))
        assertEquals(Verdict.Refused(Act.HIS_OWN), LookOnly.strict(button(text = "You", box = bottom), screen))
        assertEquals(Verdict.Refused(Act.HIS_OWN), LookOnly.strict(button(text = "プロフィール", box = bottom), screen))
        assertEquals(Verdict.Refused(Act.HIS_OWN), LookOnly.strict(button(desc = "Notifications"), screen))
        assertEquals(Verdict.Refused(Act.HIS_OWN), LookOnly.strict(button(desc = "Profile", box = bottom), screen, asTab = true))
        // "You" in a post is nobody's tab.
        assertEquals(Verdict.Allowed, LookOnly.strict(button(text = "you"), screen))
        // TikTok's Following feed: a follow as a button, a place to look as the real tab she named. A real tab is one of
        // a row of tabs with one selected (changed on purpose: any short button at the top used to count as a tab).
        val following = button(text = "Following", box = top)
        val forYou = button(text = "For You", box = Box(560, 120, 780, 200)).copy(selected = true)
        val tabs = Screen("com.zhiliaoapp.musically", 1080, 2520, listOf(following, forYou))
        assertEquals(Verdict.Refused(Act.FOLLOW), LookOnly.strict(following, tabs))
        assertEquals(Verdict.Allowed, LookOnly.strict(following, tabs, asTab = true))
        assertEquals(Verdict.Allowed, LookOnly.strict(forYou, tabs, asTab = true))
        assertEquals(Verdict.Allowed, LookOnly.strict(button(text = "Home", box = Box(0, 2380, 216, 2520)), screen, asTab = true))
        // A tab widget by its class is a real tab wherever it is.
        assertEquals(Verdict.Allowed, LookOnly.strict(following.copy(className = "com.google.android.material.tabs.TabLayout\$TabView"), screen, asTab = true))
        // Alone at the top, it is no tab: the follow it says.
        assertEquals(Verdict.Refused(Act.FOLLOW), LookOnly.strict(following, screen, asTab = true))
    }

    @Test
    fun `a follow pill near the top is no tab, in Japanese either, and a view id that acts is never let through`() {
        // Japanese X, a post opened: the back button and the author's 「フォロー」 pill just under the toolbar, nothing selected.
        val back = button(desc = "戻る", box = Box(20, 120, 140, 240))
        val follow = button(text = "フォロー", box = Box(820, 300, 1040, 380))
        val post = Screen("com.twitter.android", 1080, 2520, listOf(back, follow))
        assertTrue(LookOnly.tabRow(post).isEmpty())
        assertFalse(LookOnly.isTab(follow, post))
        assertEquals(Verdict.Refused(Act.FOLLOW), LookOnly.strict(follow, post, HisApps.X, asTab = true))
        // Even in a real row of tabs, the bare 「フォロー」 is the Follow button's word, and no feed tab.
        val row = Screen(
            "com.twitter.android", 1080, 2520,
            listOf(button(text = "おすすめ", box = Box(0, 200, 540, 300)).copy(selected = true), button(text = "フォロー", box = Box(540, 200, 1080, 300)))
        )
        assertEquals(Verdict.Refused(Act.FOLLOW), LookOnly.strict(row.nodes[1], row, HisApps.X, asTab = true))
        assertEquals(Verdict.Allowed, LookOnly.strict(row.nodes[1].copy(text = "フォロー中"), row.copy(nodes = listOf(row.nodes[0], row.nodes[1].copy(text = "フォロー中"))), HisApps.X, asTab = true))
        // A feed tab whose view id names a follow is refused all the same.
        val idTab = following().copy(viewId = "com.example:id/follow_button")
        assertEquals(Verdict.Refused(Act.FOLLOW), LookOnly.strict(idTab, Screen("com.example", 1080, 2520, listOf(idTab, forYouTab())), asTab = true))
    }

    private fun following() = button(text = "Following", box = Box(300, 120, 520, 200))
    private fun forYouTab() = button(text = "For You", box = Box(560, 120, 780, 200)).copy(selected = true)

    @Test
    fun `each word of a button is read on its own, and a button that is only a count says nothing`() {
        // YouTube's like: its text is the count, its description is the like.
        assertEquals(Verdict.Refused(Act.LIKE), LookOnly.strict(button(text = "12K", desc = "like this video along with 12,345 other people"), screen))
        assertEquals(Verdict.Refused(Act.FOLLOW), LookOnly.strict(button(text = "nene_gal", desc = "Follow nene_gal"), screen))
        assertEquals(Verdict.Refused(Act.SAVE), LookOnly.strict(button(text = "1,204", hint = "Save"), screen))
        // A heart inside it with the count beside, as TikTok's comment hearts are.
        assertEquals(Verdict.Refused(Act.LIKE), LookOnly.strict(button(text = "38", inside = "38\nLike"), screen))
        // A small button whose words are only a count: nothing tells what it does.
        for (count in listOf("1.2K", "123", "1万", "3.4万", "12,345", "8件")) {
            assertEquals(count, Verdict.Refused(Act.UNLABELED), LookOnly.strict(button(text = count), screen))
            assertEquals(count, Verdict.Refused(Act.UNLABELED), LookOnly.strict(button(inside = count), screen))
        }
        // Unless its id says it is something to look at.
        assertEquals(Verdict.Allowed, LookOnly.strict(button(text = "1.2K", id = "com.example:id/video_thumbnail"), screen))
        // A count of comments is looking.
        assertEquals(Verdict.Allowed, LookOnly.strict(button(text = "234", desc = "Read or add comments. 234 comments"), screen))
        assertTrue(LookOnly.isCount("1.2k") && LookOnly.isCount("3.4万") && !LookOnly.isCount("12 comments"))
        // A count on a big card is its title's matter: a post opens.
        assertEquals(Verdict.Allowed, LookOnly.strict(button(text = "1.2K", box = Box(0, 300, 1080, 1500)), screen))
    }

    @Test
    fun `the streaming apps' lists and ratings are his account's - My List, Watchlist, a rating`() {
        val table = listOf(
            "My List" to Act.SAVE, "Add to My List" to Act.SAVE, "Remove from My List" to Act.SAVE, "Watchlist" to Act.SAVE,
            "Add to Watchlist" to Act.SAVE, "Crunchylist" to Act.SAVE, "Add to Crunchylist" to Act.SAVE, "Add to Liked Songs" to Act.SAVE,
            "Save to Your Library" to Act.SAVE, "Add to Close Friends list" to Act.SAVE, "Add to queue" to Act.SAVE,
            "マイリスト" to Act.SAVE, "マイリストに追加" to Act.SAVE, "ウォッチリスト" to Act.SAVE, "ウォッチリストに追加" to Act.SAVE,
            "Rate" to Act.LIKE, "Rate this" to Act.LIKE, "I like this" to Act.LIKE, "Love this!" to Act.LIKE, "Not for me" to Act.LIKE,
            "Thumbs up" to Act.LIKE, "Rate the show" to Act.LIKE, "評価する" to Act.LIKE, "大好き" to Act.LIKE, "好みではない" to Act.LIKE,
            "Mail" to Act.MESSAGE, "Email" to Act.MESSAGE, "メール" to Act.MESSAGE
        )
        for ((label, act) in table) {
            assertEquals(label, Verdict.Refused(act), LookOnly.strict(button(desc = label), screen, HisApps.NETFLIX))
            assertEquals(label, Verdict.Refused(act), LookOnly.strict(button(text = label), screen, HisApps.NETFLIX))
        }
        // Playing is looking, and a show's own title opens, as a post's does.
        assertEquals(Verdict.Allowed, LookOnly.strict(button(text = "Play"), screen, HisApps.NETFLIX))
        assertEquals(Verdict.Allowed, LookOnly.strict(button(text = "Episodes"), screen, HisApps.NETFLIX))
        assertEquals(Verdict.Allowed, LookOnly.strict(button(text = "rate this fit 1 to 10 lol", box = Box(0, 300, 1080, 1500)), screen))
    }

    @Test
    fun `a press keeps off the controls inside what she taps, and the point lands on what she tapped`() {
        // An X post row with its avatar and its action row inside it, in a list that holds the row.
        val list = ScreenNode(viewId = "com.twitter.android:id/list", bounds = Box(0, 200, 1080, 2400), clickable = true, scrollable = true)
        val row = ScreenNode(desc = "nene. @nene. 2h. keep it cute", bounds = Box(0, 600, 1080, 925), clickable = true)
        val avatar = ScreenNode(desc = "nene's profile", bounds = Box(30, 620, 145, 735), clickable = true)
        val like = ScreenNode(viewId = "com.twitter.android:id/inline_like", desc = "Like", bounds = Box(507, 820, 647, 921), clickable = true)
        val x = Screen("com.twitter.android", 1080, 2520, listOf(list, row, avatar, like))
        assertEquals(LookOnly.KeepOff.Boxes(listOf(avatar.bounds, like.bounds)), LookOnly.keepOff(row, x, HisApps.X))
        assertEquals(like, LookOnly.under(570.0, 860.0, x))
        assertEquals(row, LookOnly.under(540.0, 760.0, x))
        assertEquals(list, LookOnly.under(540.0, 2000.0, x))
        // A node with the very same bounds that acts makes the tap refused: either could get it.
        val twin = ScreenNode(desc = "Like", bounds = row.bounds, clickable = true)
        assertEquals(LookOnly.KeepOff.Refused(Act.LIKE), LookOnly.keepOff(row, x.copy(nodes = x.nodes + twin), HisApps.X))
    }

    @Test
    fun `1_0_18 - text goes into any box, including a password, except his lock in Settings`() {
        val search = ScreenNode(hint = "Search", bounds = Box(100, 120, 900, 220), clickable = true, editable = true)
        val searchById = ScreenNode(viewId = "com.zhiliaoapp.musically:id/search_edit_text", bounds = Box(100, 120, 900, 220), editable = true)
        val japanese = ScreenNode(hint = "検索", bounds = Box(100, 120, 900, 220), editable = true)
        val comment = ScreenNode(hint = "Add comment...", bounds = Box(0, 2300, 1080, 2400), clickable = true, editable = true)
        val message = ScreenNode(hint = "Message...", bounds = Box(0, 2300, 1080, 2400), editable = true)
        val password = ScreenNode(hint = "Password", bounds = Box(100, 900, 980, 1000), editable = true, password = true)
        for (field in listOf(search, searchById, japanese)) {
            assertTrue(LookOnly.isSearchField(field))
            assertEquals(Verdict.Allowed, LookOnly.typing(field))
            assertEquals(Verdict.Allowed, LookOnly.strict(field, screen))
        }
        // 1.0.28: a comment box, a message box: her words there are held as a draft for him (changed on purpose: hers to write in from 1.0.16).
        for (field in listOf(comment, message)) {
            assertFalse(LookOnly.isSearchField(field))
            assertEquals(Verdict.Refused(Act.TYPING), LookOnly.typing(field))
            assertEquals(Verdict.Allowed, LookOnly.tap(field, screen))
        }
        // 1.0.28: a password box is a sign-in, held for him (changed on purpose); his lock or security in Settings stays his.
        assertEquals(Verdict.Refused(Act.PASSWORD), LookOnly.typing(password))
        assertEquals(Verdict.Refused(Act.PASSWORD), LookOnly.tap(password, screen))
        assertEquals(Verdict.Refused(Act.CONSENT), LookOnly.typing(password, Screen("com.android.settings", 1080, 2520, listOf(password))))
        assertEquals(Verdict.Refused(Act.CONSENT), LookOnly.tap(password, Screen("com.android.settings", 1080, 2520, listOf(password))))
        assertEquals(Verdict.Refused(Act.TYPING), LookOnly.typing(button(desc = "Search")))
        assertTrue(LookOnly.isSearchButton(button(desc = "Search")))
        assertTrue(LookOnly.isSearchButton(button(id = "com.example:id/search_icon")))
        assertFalse(LookOnly.isSearchButton(button(desc = "Like")))
    }

    @Test
    fun `1_0_18 - a sign-in or a payment is not a gate, and the store and a permission screen still are`() {
        fun on(vararg nodes: ScreenNode, pkg: String = "com.zhiliaoapp.musically") = Screen(pkg, 1080, 2520, nodes.toList())
        val text = { t: String -> ScreenNode(text = t, bounds = Box(100, 900, 980, 1000)) }
        assertNull(LookOnly.gate(on(text("Log in to TikTok"))))
        assertNull(LookOnly.gate(on(ScreenNode(hint = "Password", bounds = Box(0, 0, 10, 10), editable = true, password = true))))
        assertNull(LookOnly.gate(on(text("ログイン"))))
        assertNull(LookOnly.gate(on(text("Verify you're human"))))
        assertNull(LookOnly.gate(on(text("Payment method"))))
        assertEquals(LookOnly.Gate.INSTALL, LookOnly.gate(on(pkg = "com.android.vending")))
        assertEquals(LookOnly.Gate.PERMISSION, LookOnly.gate(on(pkg = "com.google.android.permissioncontroller")))
        assertNull(LookOnly.gate(on(pkg = "com.google.android.gms")))
        // 1.0.16: his messages are no gate (changed on purpose): writing in them is hers to do or not.
        assertNull(LookOnly.gate(on(ScreenNode(hint = "Message...", bounds = Box(0, 2300, 1080, 2400), editable = true))))
        assertNull(LookOnly.gate(on(ScreenNode(text = "Messages", bounds = Box(300, 100, 700, 180)))))
        // His phone's Settings app is no gate either; a permission screen still is.
        assertNull(LookOnly.gate(on(text("Display"), pkg = "com.android.settings")))
        // A feed is a place to look: a caption that says "log in" is somebody's post, and comments are no messages.
        assertNull(LookOnly.gate(on(text("for you"), text("log in to my life lol, the cats know about kabukicho at 3 am #gyaru #shibuya"))))
        assertNull(LookOnly.gate(on(ScreenNode(hint = "Add comment...", bounds = Box(0, 2300, 1080, 2400), editable = true))))
        assertNull(LookOnly.gate(on(ScreenNode(desc = "Messages", bounds = Box(960, 100, 1060, 180), clickable = true))))
    }

    @Test
    fun `what she is told of a refusal names the act and why`() {
        val told = LookOnly.told(Act.CONSENT)
        assertTrue(told.startsWith("not tapped: that would be a permission, his screen lock or security, or wiping or uninstalling something"))
        assertTrue(told.contains("permissions, his lock and what cannot be undone are his to answer himself"))
        assertTrue(LookOnly.told(Act.GATE).contains("permissions, his lock and what cannot be undone are his to answer himself"))
    }

    @Test
    fun `1_0_28 - a like, a buy and a sign-in are held as drafts - a permission, his lock, a reset and an uninstall stay his`() {
        val screen = Screen("com.zhiliaoapp.musically", 1080, 2520, emptyList())
        // 1.0.28 (changed on purpose: hers to tap from 1.0.16 to 1.0.27): each acts in public as him, so it is refused and held.
        for (label in listOf("Like", "Follow", "Reply", "Post", "Send", "Share", "Save")) {
            val verdict = LookOnly.tap(ScreenNode(desc = label, bounds = Box(900, 1200, 1000, 1300), clickable = true), screen)
            assertTrue(label, verdict is Verdict.Refused && verdict.act in LookOnly.HELD)
            assertTrue(label, LookOnly.told((verdict as Verdict.Refused).act).contains("i hold it as a draft for him to approve"))
        }
        val buy = LookOnly.tap(ScreenNode(text = "Buy now", bounds = Box(100, 1200, 400, 1300), clickable = true), screen)
        assertTrue(buy is Verdict.Refused && buy.act in LookOnly.HELD)
        assertEquals(Verdict.Refused(Act.SIGN_UP), LookOnly.tap(ScreenNode(text = "Log in", bounds = Box(100, 1400, 400, 1500), clickable = true), screen))
        assertEquals(Verdict.Refused(Act.SIGN_UP), LookOnly.tap(ScreenNode(text = "Create account", bounds = Box(100, 1400, 400, 1500), clickable = true), screen))
        assertEquals(Verdict.Refused(Act.SIGN_UP), LookOnly.tap(ScreenNode(text = "新規登録", bounds = Box(100, 1400, 400, 1500), clickable = true), screen))
        // Looking stays hers.
        assertEquals(Verdict.Allowed, LookOnly.tap(ScreenNode(text = "Comments", bounds = Box(100, 1400, 400, 1500), clickable = true), screen))
        val settings = Screen("com.android.settings", 1080, 2520, emptyList())
        assertEquals(Verdict.Allowed, LookOnly.tap(ScreenNode(text = "Display", bounds = Box(0, 400, 1080, 500), clickable = true), settings))
        assertEquals(Verdict.Allowed, LookOnly.tap(ScreenNode(text = "Sounds and vibration", bounds = Box(0, 500, 1080, 600), clickable = true), settings))
        for (label in listOf("App permissions", "Accessibility", "Screen lock", "Factory data reset", "Uninstall", "Developer options", "Clear storage")) {
            assertEquals(label, Verdict.Refused(Act.CONSENT), LookOnly.tap(ScreenNode(text = label, bounds = Box(0, 600, 1080, 700), clickable = true), settings))
        }
    }
}
